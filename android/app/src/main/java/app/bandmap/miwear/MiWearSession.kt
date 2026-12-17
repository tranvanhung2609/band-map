package app.bandmap.miwear

import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.os.Handler
import android.os.Looper
import app.bandmap.log.DeviceCreds
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList

enum class LinkKind { SPP, GATT }

/**
 * Phiên nối thẳng tới band: giữ khoá, làm bắt tay xác thực, mã hoá/giải mã gói,
 * phát lệnh nhận được cho người nghe. Mọi callback chạy trên main thread.
 */
class MiWearSession(
    private val ctx: Context,
    private val creds: DeviceCreds,
    private val kind: LinkKind,
    private val log: (String) -> Unit,
) : CryptoProvider, TransportListener {
    private val main = Handler(Looper.getMainLooper())
    private val secret = creds.keyBytes()
    private val appNonce = ByteArray(16).also { SecureRandom().nextBytes(it) }
    private var keys: SessionKeys? = null
    @Volatile override var authenticated = false; private set

    var onAuthenticated: (() -> Unit)? = null
    var onClosed: ((String) -> Unit)? = null
    val listeners = CopyOnWriteArrayList<(Command) -> Unit>()

    private var transport: Transport? = null
    val transportName get() = transport?.name ?: "-"

    fun connect() {
        val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager).adapter
            ?: return fail("BLUETOOTH_UNAVAILABLE")
        if (!adapter.isEnabled) return fail("BLUETOOTH_DISABLED")
        if (!BluetoothAdapter.checkBluetoothAddress(creds.mac)) return fail("BLE_ADDRESS_INVALID")
        transport = when (kind) {
            LinkKind.SPP -> SppTransport(adapter, creds.mac, this, this)
            LinkKind.GATT -> GattTransport(ctx, adapter, creds.mac, this, this)
        }
        log("nối ${kind} tới ${creds.masked()}")
        transport!!.connect()
    }

    fun close() { main.removeCallbacks(keepAlive); transport?.close(); transport = null }

    /** Lệnh vô hại giữ kênh thức (Gadgetbridge gọi là "wake link"). */
    private val keepAlive = object : Runnable {
        override fun run() {
            if (transport != null && authenticated) { send(Cmd.simple(Cmd.TYPE_SYSTEM, 1)); main.postDelayed(this, KEEPALIVE_MS) }
        }
    }
    private fun scheduleKeepAlive() { main.removeCallbacks(keepAlive); main.postDelayed(keepAlive, KEEPALIVE_MS) }
    companion object { const val KEEPALIVE_MS = 15_000L }

    // ---- gửi ----
    fun send(cmd: ByteArray) {
        val t = transport ?: return log("chưa nối")
        val c = runCatching { Command.parse(cmd) }.getOrNull()
        log("TX ${c?.let { "type=${it.type} subtype=${it.subtype}" } ?: "?"} ${cmd.size}B ${if (cmd.size <= 96 && c?.type != Cmd.TYPE_AUTH) MiWearCrypto.hex(cmd) else ""}")
        t.sendCommand(cmd, isAuth = c?.type == Cmd.TYPE_AUTH)
    }

    fun sendData(chunk: ByteArray) { transport?.sendData(chunk) }

    /** Gửi và chờ lệnh trả lời khớp [matcher]; hết giờ thì báo lỗi. */
    fun <T : Any> request(cmd: ByteArray, timeoutMs: Long = 10_000, matcher: (Command) -> T?, cb: (Result<T>) -> Unit) {
        var done = false
        lateinit var l: (Command) -> Unit
        val timeout = Runnable { if (!done) { done = true; listeners.remove(l); cb(Result.failure(IllegalStateException("TIMEOUT"))) } }
        l = { c -> if (!done) { val r = runCatching { matcher(c) }.getOrNull(); if (r != null) { done = true; main.removeCallbacks(timeout); listeners.remove(l); cb(Result.success(r)) } } }
        listeners.add(l)
        main.postDelayed(timeout, timeoutMs)
        send(cmd)
    }

    // ---- TransportListener ----
    override fun onLog(msg: String) = main.post { log(msg) }.let {}

    override fun onLinkReady() {
        log("kênh sẵn sàng, gửi nonce (auth 1/26)")
        authenticated = false; keys = null
        // deviceId chỉ dành cho đồng hồ Wear OS; Band 10 nhận deviceId sẽ trả status thay vì nonce (đã thử: 0801101a1a021804)
        send(Cmd.authNonce(appNonce, null))
    }

    override fun onCommandBytes(plain: ByteArray) {
        val c = try { Command.parse(plain) } catch (e: Exception) { main.post { log("RX không đọc được: ${e.message} ${MiWearCrypto.hex(plain).take(40)}") }; return }
        main.post {
            log("RX $c body=[${c.body}] ${if (plain.size <= 96) MiWearCrypto.hex(plain) else ""}")
            if (c.type == Cmd.TYPE_AUTH) handleAuth(c) else listeners.forEach { it(c) }
        }
    }

    override fun onDisconnected(reason: String) { fail(reason) }

    private fun fail(reason: String) { log("ngắt: $reason"); main.removeCallbacks(keepAlive); authenticated = false; transport = null; onClosed?.invoke(reason) }

    // ---- bắt tay ----
    private fun handleAuth(c: Command) {
        when (c.subtype) {
            Cmd.AUTH_NONCE -> {
                val (watchNonce, watchHmac) = Cmd.parseDeviceVerify(c) ?: return log("WATCH_NONCE_MISSING")
                if (watchNonce.size != 16) return log("WATCH_NONCE_INVALID")
                val k = MiWearCrypto.deriveKeys(secret, appNonce, watchNonce)
                val expect = MiWearCrypto.hmacSha256(k.decryptKey, watchNonce + appNonce)
                if (!expect.contentEquals(watchHmac)) {
                    log("AUTH_KEY_REJECTED: HMAC của band không khớp. encryptKey sai hoặc band đã ghép lại.")
                    close(); fail("AUTH_KEY_REJECTED"); return
                }
                keys = k
                val encNonces = MiWearCrypto.hmacSha256(k.encryptKey, appNonce + watchNonce)
                val encInfo = MiWearCrypto.ccmEncrypt(k.encryptKey, MiWearCrypto.packetNonce(k.encryptNonce, 0), Cmd.companionDevice())
                send(Cmd.authConfirm(encNonces, encInfo))
            }
            Cmd.AUTH_CONFIRM -> {
                if (keys == null) return log("AUTH_ORDER_INVALID")
                authenticated = true
                log("✔ xác thực xong, kênh đã mã hoá")
                // Band tự cắt kênh ~2 s sau auth nếu điện thoại im lặng: gửi loạt lệnh khởi tạo như Mi Fitness/Gadgetbridge
                send(Cmd.simple(Cmd.TYPE_SYSTEM, 2))   // device info
                send(Cmd.simple(Cmd.TYPE_SYSTEM, 78))  // device state
                send(Cmd.simple(Cmd.TYPE_SYSTEM, 1))   // battery
                scheduleKeepAlive()
                onAuthenticated?.invoke()
            }
            Cmd.AUTH_SEND_USERID -> log("band trả lời userId, status=${c.body.message(3)?.int(8)}")
            else -> log("auth subtype lạ ${c.subtype}")
        }
    }

    // ---- CryptoProvider ----
    override fun encryptCcm(plain: ByteArray, counter: Int): ByteArray {
        val k = keys ?: throw IllegalStateException("AUTH_KEYS_UNAVAILABLE")
        return MiWearCrypto.ccmEncrypt(k.encryptKey, MiWearCrypto.packetNonce(k.encryptNonce, counter), plain)
    }

    override fun decryptCcm(cipher: ByteArray): ByteArray {
        val k = keys ?: throw IllegalStateException("AUTH_KEYS_UNAVAILABLE")
        if (cipher.size > 6) {
            val ctr = ByteBuffer.wrap(cipher, 0, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
            runCatching { MiWearCrypto.ccmDecrypt(k.decryptKey, MiWearCrypto.packetNonce(k.decryptNonce, ctr), cipher.copyOfRange(2, cipher.size)) }
                .onSuccess { return it }
        }
        return MiWearCrypto.ccmDecrypt(k.decryptKey, MiWearCrypto.packetNonce(k.decryptNonce, 0), cipher)
    }

    override fun encryptCtr(plain: ByteArray) = MiWearCrypto.ctr((keys ?: throw IllegalStateException("AUTH_KEYS_UNAVAILABLE")).encryptKey, plain, true)
    override fun decryptCtr(cipher: ByteArray) = MiWearCrypto.ctr((keys ?: throw IllegalStateException("AUTH_KEYS_UNAVAILABLE")).decryptKey, cipher, false)
}
