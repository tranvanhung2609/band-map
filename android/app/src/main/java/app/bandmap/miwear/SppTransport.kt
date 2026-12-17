package app.bandmap.miwear

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothSocket
import android.os.Handler
import android.os.Looper
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Bluetooth Classic (RFCOMM / SPP). Đây là kiểu kết nối Gadgetbridge dùng cho Xiaomi Smart Band 10.
 * Bắt đầu bằng khung v1 hỏi phiên bản; nếu band trả về >= 2 thì chuyển sang khung v2 (a5a5, có ACK).
 */
@SuppressLint("MissingPermission")
class SppTransport(
    private val adapter: BluetoothAdapter,
    private val mac: String,
    crypto: CryptoProvider,
    listener: TransportListener,
) : Transport(crypto, listener) {
    override val name = "SPP"
    private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    private val main = Handler(Looper.getMainLooper())

    private var socket: BluetoothSocket? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null
    private val closed = AtomicBoolean(false)
    private val rx = ByteArrayOutputStream()

    @Volatile private var v2 = false
    private var linkReady = false
    private val frameSerial = AtomicInteger(0)
    private val encCounter = AtomicInteger(0)
    private val seq = AtomicInteger(0)
    private val writeLock = Any()

    // cửa sổ gửi v2: giữ khung chưa ACK để gửi lại
    private class Sent(val seq: Int, val frame: ByteArray)
    private val unacked = ArrayDeque<Sent>()
    private var timeoutsWithoutAck = 0
    private val resendRunnable = Runnable { onResendTimeout() }

    override fun connect() {
        Thread({
            try {
                val dev = adapter.getRemoteDevice(mac)
                if (dev.bondState != android.bluetooth.BluetoothDevice.BOND_BONDED) {
                    throw IOException("SPP_BOND_REQUIRED: band chưa ghép với điện thoại này")
                }
                // Cần BLUETOOTH_SCAN, mà cài mới chỉ xin BLUETOOTH_CONNECT. App không quét Bluetooth Classic nên thiếu quyền thì bỏ qua
                try { adapter.cancelDiscovery() } catch (e: SecurityException) { log("bỏ qua cancelDiscovery: thiếu BLUETOOTH_SCAN") }
                val s = try {
                    dev.createRfcommSocketToServiceRecord(SPP_UUID).also { it.connect() }
                } catch (e: IOException) {
                    log("secure RFCOMM lỗi (${e.message}), thử insecure")
                    dev.createInsecureRfcommSocketToServiceRecord(SPP_UUID).also { it.connect() }
                }
                socket = s; input = s.inputStream; output = s.outputStream
                log("RFCOMM đã nối")
                // hỏi phiên bản giao thức (khung v1, kênh Version, cần trả lời)
                rawWrite(FrameSppV1.encode(FrameSppV1.CH_VERSION, true, FrameSppV1.OP_READ, 0, FrameSppV1.DT_PLAIN, ByteArray(0)))
                main.postDelayed({ if (!linkReady && !v2) { log("không nhận được phiên bản, dùng v1"); ready() } }, 5000)
                readLoop()
            } catch (e: Exception) {
                fail("SPP_CONNECT_FAILED: ${e.message}")
            }
        }, "bandmap-spp").start()
    }

    private fun readLoop() {
        val buf = ByteArray(4096)
        val inp = input ?: return
        while (!closed.get()) {
            val n = try { inp.read(buf) } catch (e: IOException) { -1 }
            if (n < 0) { fail("SPP_STREAM_CLOSED"); return }
            synchronized(rx) { rx.write(buf, 0, n) }
            processBuffer()
        }
    }

    private fun processBuffer() {
        while (true) {
            val state = synchronized(rx) { rx.toByteArray() }
            if (state.isEmpty()) return
            val consumed: Int = try {
                if (v2) {
                    val r = FrameV2.decode(state) ?: return
                    handleV2(r.first); r.second
                } else {
                    val r = FrameSppV1.decode(state) ?: return
                    handleV1(r.first); r.second
                }
            } catch (e: IllegalArgumentException) {
                // khung hỏng: bỏ tới preamble kế tiếp
                val first = if (v2) FrameV2.PREAMBLE[0] else FrameSppV1.PREAMBLE[0]
                var next = -1
                for (i in 1 until state.size) if (state[i] == first) { next = i; break }
                log("khung hỏng ${e.message}, bỏ ${if (next < 0) state.size else next} byte")
                if (next < 0) state.size else next
            }
            synchronized(rx) {
                val all = rx.toByteArray(); rx.reset()
                if (consumed < all.size) rx.write(all, consumed, all.size - consumed)
            }
        }
    }

    private fun handleV1(p: FrameSppV1.Packet) {
        when (p.channel) {
            FrameSppV1.CH_VERSION -> {
                log("phiên bản SPP: ${MiWearCrypto.hex(p.payload)}")
                if (p.payload.isNotEmpty() && p.payload[0] >= 2) {
                    v2 = true
                    log("chuyển sang khung v2 (a5a5), gửi session config")
                    rawWrite(FrameV2.sessionConfigRequest())
                } else ready()
            }
            FrameSppV1.CH_PROTO_RX, FrameSppV1.CH_PROTO_TX -> {
                val plain = if (p.dataType == FrameSppV1.DT_ENCRYPTED && crypto.authenticated) crypto.decryptCcm(p.payload) else p.payload
                listener.onCommandBytes(plain)
            }
            else -> log("bỏ qua kênh v1 ${p.channel} (${p.payload.size}B)")
        }
    }

    private fun handleV2(f: FrameV2.Frame) {
        when (f.type) {
            FrameV2.TYPE_SESSION_CONFIG -> { log("session config từ band, opcode=${f.payload.firstOrNull()}"); ready() }
            FrameV2.TYPE_DATA -> {
                if (f.payload.size >= 2) {
                    val ch = f.payload[0].toInt() and 0xF
                    val op = f.payload[1].toInt() and 0xFF
                    val body = f.payload.copyOfRange(2, f.payload.size)
                    val plain = if (op == FrameV2.OP_ENCRYPTED) crypto.decryptCtr(body) else body
                    when (ch) {
                        FrameV2.CH_PROTOBUF -> listener.onCommandBytes(plain)
                        else -> log("bỏ qua kênh v2 $ch (${plain.size}B)")
                    }
                }
                rawWrite(FrameV2.ack(f.seq))
            }
            FrameV2.TYPE_ACK -> { log("ACK seq=${f.seq}"); onAck(f.seq) }
            FrameV2.TYPE_NACK -> { onAck((f.seq - 1) and 0xFF); log("NACK, band chờ gói ${f.seq}, gửi lại"); resendUnacked() }
            else -> log("khung v2 lạ type=${f.type}")
        }
    }

    private fun ready() {
        if (linkReady) return
        linkReady = true
        main.post { listener.onLinkReady() }
    }

    override fun sendCommand(bytes: ByteArray, isAuth: Boolean) {
        if (v2) {
            val op = if (isAuth || !crypto.authenticated) FrameV2.OP_PLAIN else FrameV2.OP_ENCRYPTED
            val body = if (op == FrameV2.OP_ENCRYPTED) crypto.encryptCtr(bytes) else bytes
            sendV2Data(byteArrayOf(FrameV2.CH_PROTOBUF.toByte(), op.toByte()) + body)
        } else {
            val payload: ByteArray; val dt: Int
            if (isAuth || !crypto.authenticated) { payload = bytes; dt = FrameSppV1.DT_AUTH }
            else {
                val c = encCounter.incrementAndGet()
                payload = byteArrayOf((c and 0xFF).toByte(), ((c shr 8) and 0xFF).toByte()) + crypto.encryptCcm(bytes, c)
                dt = FrameSppV1.DT_ENCRYPTED
            }
            rawWrite(FrameSppV1.encode(FrameSppV1.CH_PROTO_TX, false, FrameSppV1.OP_SEND, frameSerial.getAndIncrement(), dt, payload))
        }
    }

    override fun sendData(bytes: ByteArray) {
        if (v2) sendV2Data(byteArrayOf(FrameV2.CH_DATA.toByte(), FrameV2.OP_PLAIN.toByte()) + bytes)
        else rawWrite(FrameSppV1.encode(FrameSppV1.CH_MASS, false, FrameSppV1.OP_SEND, frameSerial.getAndIncrement(), FrameSppV1.DT_ENCRYPTED, crypto.encryptCcm(bytes, 0)))
    }

    private fun sendV2Data(payload: ByteArray) {
        val s = seq.getAndIncrement() and 0xFF
        val frame = FrameV2.encode(FrameV2.TYPE_DATA, s, payload)
        synchronized(unacked) { unacked.addLast(Sent(s, frame)); while (unacked.size > 128) unacked.removeFirst() }
        rawWrite(frame)
        armResend()
    }

    private fun onAck(s: Int) {
        var released = 0
        synchronized(unacked) {
            if (unacked.any { it.seq == s }) {
                while (true) { val f = unacked.removeFirst(); released++; if (f.seq == s) break }
            }
        }
        if (released > 0) {
            timeoutsWithoutAck = 0
            main.removeCallbacks(resendRunnable)
            if (synchronized(unacked) { unacked.isNotEmpty() }) armResend()
        }
    }

    private fun armResend() { main.removeCallbacks(resendRunnable); main.postDelayed(resendRunnable, 10_000) }

    private fun onResendTimeout() {
        if (synchronized(unacked) { unacked.isEmpty() }) { timeoutsWithoutAck = 0; return }
        if (++timeoutsWithoutAck >= 3) { fail("L1_ACK_TIMEOUT"); return }
        log("không có ACK sau 10 s, gửi lại ${unacked.size} khung")
        resendUnacked()
    }

    private fun resendUnacked() {
        val frames = synchronized(unacked) { unacked.map { it.frame } }
        frames.forEach { rawWrite(it) }
        armResend()
    }

    private fun rawWrite(b: ByteArray) {
        try { synchronized(writeLock) { output?.write(b); output?.flush() } }
        catch (e: IOException) { fail("SPP_WRITE_FAILED: ${e.message}") }
    }

    private fun fail(reason: String) {
        if (closed.getAndSet(true)) return
        try { socket?.close() } catch (_: IOException) {}
        main.removeCallbacksAndMessages(null)
        main.post { listener.onDisconnected(reason) }
    }

    override fun close() { fail("đóng theo yêu cầu") }
}
