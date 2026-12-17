package app.bandmap.miwear

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayDeque
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.min

/**
 * BLE GATT, giao thức "v1" (service fe95, characteristic 0051/0052/0053/0055) với cơ chế chia chunk
 * và ACK như Gadgetbridge XiaomiCharacteristicV1. Dự phòng cho trường hợp Band 10 không mở SPP.
 */
@SuppressLint("MissingPermission")
class GattTransport(
    private val ctx: Context,
    private val adapter: BluetoothAdapter,
    private val mac: String,
    crypto: CryptoProvider,
    listener: TransportListener,
) : Transport(crypto, listener) {
    override val name = "GATT"
    private val main = Handler(Looper.getMainLooper())

    private val SERVICE: UUID = UUID.fromString("0000fe95-0000-1000-8000-00805f9b34fb")
    private val CH_CMD_READ: UUID = UUID.fromString("00000051-0000-1000-8000-00805f9b34fb")   // band -> phone
    private val CH_CMD_WRITE: UUID = UUID.fromString("00000052-0000-1000-8000-00805f9b34fb")  // phone -> band
    private val CH_ACTIVITY: UUID = UUID.fromString("00000053-0000-1000-8000-00805f9b34fb")
    private val CH_UPLOAD: UUID = UUID.fromString("00000055-0000-1000-8000-00805f9b34fb")
    private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    private var gatt: BluetoothGatt? = null
    private var maxWrite = 244
    private var closed = false

    // hàng đợi thao tác GATT: mỗi lúc một thao tác
    private val ops = ArrayDeque<() -> Boolean>()
    private var opBusy = false
    private fun enqueue(op: () -> Boolean) { synchronized(ops) { ops.addLast(op) }; pump() }
    private fun pump() {
        synchronized(ops) {
            if (opBusy) return
            val op = ops.pollFirst() ?: return
            opBusy = true
            if (!op()) { opBusy = false; main.post { pump() } }
        }
    }
    private fun opDone() { synchronized(ops) { opBusy = false }; pump() }

    private lateinit var cmdRead: V1Channel
    private lateinit var cmdWrite: V1Channel
    private var upload: V1Channel? = null
    private val channels = HashMap<UUID, V1Channel>()

    override fun connect() {
        val dev: BluetoothDevice = adapter.getRemoteDevice(mac)
        log("connectGatt …${mac.takeLast(5)}")
        gatt = dev.connectGatt(ctx, false, callback, BluetoothDevice.TRANSPORT_LE)
    }

    override fun close() {
        closed = true
        main.removeCallbacksAndMessages(null)
        try { gatt?.disconnect(); gatt?.close() } catch (_: Exception) {}
        gatt = null
    }

    private fun fail(reason: String) {
        if (closed) return
        close()
        main.post { listener.onDisconnected(reason) }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) { log("đã nối, discoverServices"); g.discoverServices() }
            else if (newState == BluetoothProfile.STATE_DISCONNECTED) fail("GATT_DISCONNECTED_$status")
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val svc = g.getService(SERVICE) ?: return fail("GATT_FE95_UNAVAILABLE")
            val r = svc.getCharacteristic(CH_CMD_READ) ?: return fail("GATT_CHARACTERISTIC_MISSING_0051")
            val w = svc.getCharacteristic(CH_CMD_WRITE) ?: return fail("GATT_CHARACTERISTIC_MISSING_0052")
            val u = svc.getCharacteristic(CH_UPLOAD)
            val a = svc.getCharacteristic(CH_ACTIVITY)
            cmdRead = V1Channel(r, true) { listener.onCommandBytes(it) }
            cmdWrite = V1Channel(w, true, null)
            upload = u?.let { V1Channel(it, false, null) }
            listOf(cmdRead, cmdWrite).forEach { channels[it.ch.uuid] = it }
            upload?.let { channels[it.ch.uuid] = it }
            log("có fe95, 0051/0052${if (u != null) "/0055" else ""}${if (a != null) "/0053" else ""}")
            enqueue { g.requestMtu(512) }
            listOfNotNull(w, r, a, u).forEach { c -> enqueue { enableNotify(g, c) } }
            enqueue { main.post { listener.onLinkReady() }; false }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) { maxWrite = mtu - 3; log("MTU $mtu") }
            opDone()
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) { opDone() }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) log("ghi ${c.uuid.toString().take(8)} lỗi $status")
            opDone()
        }

        @Deprecated("API 33 có bản mới, nhưng bản này vẫn được gọi trên mọi phiên bản")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION") val v = c.value ?: return
            channels[c.uuid]?.onNotify(v) ?: log("notify lạ ${c.uuid}")
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            channels[c.uuid]?.onNotify(value) ?: log("notify lạ ${c.uuid}")
        }
    }

    private fun enableNotify(g: BluetoothGatt, c: BluetoothGattCharacteristic): Boolean {
        if (!g.setCharacteristicNotification(c, true)) return false
        val d = c.getDescriptor(CCCD) ?: return false
        @Suppress("DEPRECATION")
        return if (android.os.Build.VERSION.SDK_INT >= 33) g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothGatt.GATT_SUCCESS
        else { d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE; g.writeDescriptor(d) }
    }

    private fun writeRaw(c: BluetoothGattCharacteristic, data: ByteArray) {
        enqueue {
            val g = gatt ?: return@enqueue false
            val type = if (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            @Suppress("DEPRECATION")
            if (android.os.Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, data, type) == BluetoothGatt.GATT_SUCCESS
            else { c.writeType = type; c.value = data; g.writeCharacteristic(c) }
        }
    }

    override fun sendCommand(bytes: ByteArray, isAuth: Boolean) = cmdWrite.write(bytes, !isAuth && crypto.authenticated)
    override fun sendData(bytes: ByteArray) {
        val u = upload ?: run { log("GATT_RPK_UPLOAD_UNAVAILABLE: không có 0055"); return }
        u.write(bytes, crypto.authenticated)
    }

    /**
     * Một characteristic theo giao thức chunk v1:
     *  [chunk=0][type]...: type 0 = bắt đầu chunk (encrypted?, số chunk), 1 = ack chunk (sub 0 end, 1 start, 2 nack, 5 thiếu),
     *  2 = lệnh đơn (encrypted?, payload), 3 = ack lệnh đơn. [chunk>0][data] = mảnh.
     */
    private inner class V1Channel(val ch: BluetoothGattCharacteristic, private val incrementNonce: Boolean, private val onPayload: ((ByteArray) -> Unit)?) {
        private var encIndex = 1
        private val queue = ArrayDeque<Pair<ByteArray, Boolean>>()
        private var current: ByteArray? = null
        private var waitingAck = false
        private var sendingChunked = false
        private var chunkPayloadSize = 0
        private var numChunks = 0
        private val received = HashMap<Int, ByteArray>()

        fun write(plain: ByteArray, encrypt: Boolean) { synchronized(queue) { queue.addLast(plain to encrypt) }; sendNext() }

        private fun sendNext() {
            val item: Pair<ByteArray, Boolean>
            synchronized(queue) {
                if (waitingAck || sendingChunked) return
                item = queue.pollFirst() ?: return
            }
            val (plain, encrypt) = item
            var data = plain
            var idx = 0
            if (encrypt) { idx = if (incrementNonce) encIndex else 0; data = crypto.encryptCcm(plain, idx) }
            chunkPayloadSize = maxWrite - 2
            val chunked = !encrypt || data.size + 6 > maxWrite
            if (chunked) {
                if (encrypt && incrementNonce) { data = ByteBuffer.allocate(2 + data.size).order(ByteOrder.LITTLE_ENDIAN).putShort(idx.toShort()).put(data).array(); encIndex++ }
                current = data; sendingChunked = true
                val n = ceil(data.size / chunkPayloadSize.toFloat()).toInt()
                writeRaw(ch, ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN).putShort(0).put(0).put(if (encrypt) 1 else 0).putShort(n.toShort()).array())
            } else {
                val bb = ByteBuffer.allocate(6 + data.size).order(ByteOrder.LITTLE_ENDIAN).putShort(0).put(2).put(1)
                bb.putShort(if (incrementNonce) (encIndex++).toShort() else 0)
                bb.put(data)
                current = data; waitingAck = true
                writeRaw(ch, bb.array())
            }
        }

        private fun sendChunk(i: Int) {
            val p = current ?: return
            val s = i * chunkPayloadSize; val e = min(s + chunkPayloadSize, p.size)
            writeRaw(ch, ByteBuffer.allocate(2 + e - s).order(ByteOrder.LITTLE_ENDIAN).putShort((i + 1).toShort()).put(p, s, e - s).array())
        }

        private fun finishSend() { current = null; waitingAck = false; sendingChunked = false; sendNext() }

        fun onNotify(v: ByteArray) {
            val bb = ByteBuffer.wrap(v).order(ByteOrder.LITTLE_ENDIAN)
            val chunk = bb.short.toInt() and 0xFFFF
            if (chunk != 0) {
                if (chunk > numChunks) return
                received[chunk] = v.copyOfRange(2, v.size)
                if (received.size == numChunks) {
                    writeRaw(ch, byteArrayOf(0, 0, 1, 0)) // chunk end ack
                    val out = ByteArrayOutputStream()
                    for (i in 1..numChunks) out.write(received[i] ?: ByteArray(0))
                    numChunks = 0; received.clear()
                    deliver(out.toByteArray(), encrypted = true)
                }
                return
            }
            when (bb.get().toInt()) {
                0 -> { bb.get(); numChunks = bb.short.toInt() and 0xFFFF; received.clear(); writeRaw(ch, byteArrayOf(0, 0, 1, 1)) }
                1 -> when (bb.get().toInt()) {
                    0 -> finishSend()
                    1 -> { val p = current ?: return; var i = 0; while (i * chunkPayloadSize < p.size) { sendChunk(i); i++ } }
                    2 -> { log("NACK chunk"); finishSend() }
                    5 -> { val missing = ArrayList<Int>(); while (bb.remaining() >= 2) missing.add(bb.short.toInt() and 0xFFFF); if (missing.isEmpty()) finishSend() else missing.forEach { sendChunk(it - 1) } }
                }
                2 -> {
                    writeRaw(ch, byteArrayOf(0, 0, 3, 0)) // ack
                    val enc = bb.get().toInt() == 1
                    deliver(v.copyOfRange(4, v.size), enc)
                }
                3 -> { val r = bb.get().toInt(); if (r != 0) log("NACK lệnh đơn $r"); finishSend() }
            }
        }

        private fun deliver(data: ByteArray, encrypted: Boolean) {
            val cb = onPayload ?: return
            val plain = if (encrypted && crypto.authenticated) try { crypto.decryptCcm(data) } catch (e: Exception) { log("giải mã lỗi ${e.message}"); return } else data
            cb(plain)
        }
    }
}
