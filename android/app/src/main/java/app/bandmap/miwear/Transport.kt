package app.bandmap.miwear

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Kênh logic của giao thức Mi Wear, độc lập với lớp vật lý. */
enum class Channel { Version, Auth, Command, Data, Activity, Unknown }

/** Phần mật mã mà lớp vận chuyển cần; do [MiWearSession] cung cấp. */
interface CryptoProvider {
    val authenticated: Boolean
    /** AES-CCM với counter tăng dần (lệnh) hoặc 0 (dữ liệu lớn). */
    fun encryptCcm(plain: ByteArray, counter: Int): ByteArray
    /** Thử giải mã: nếu 2 byte đầu là counter thì dùng, nếu không thì counter 0 trên toàn bộ. */
    fun decryptCcm(cipher: ByteArray): ByteArray
    fun encryptCtr(plain: ByteArray): ByteArray
    fun decryptCtr(cipher: ByteArray): ByteArray
}

interface TransportListener {
    fun onLog(msg: String)
    /** Lớp vật lý đã sẵn sàng; phiên nên bắt đầu bắt tay xác thực. */
    fun onLinkReady()
    /** Một lệnh protobuf (đã giải mã) đến từ band. */
    fun onCommandBytes(plain: ByteArray)
    fun onDisconnected(reason: String)
}

abstract class Transport(protected val crypto: CryptoProvider, protected val listener: TransportListener) {
    abstract val name: String
    abstract fun connect()
    abstract fun close()
    /** Gửi lệnh protobuf. [isAuth] = lệnh bắt tay, luôn đi dạng rõ. */
    abstract fun sendCommand(bytes: ByteArray, isAuth: Boolean)
    /** Gửi một phần dữ liệu lớn (kênh Data / mass). */
    abstract fun sendData(bytes: ByteArray)
    protected fun log(s: String) = listener.onLog("[$name] $s")
}

/** Khung "L1 / SPP v2": a5 a5 | type(4 bit) | seq | len(2) | crc16(2) | payload. */
object FrameV2 {
    val PREAMBLE = byteArrayOf(0xA5.toByte(), 0xA5.toByte())
    const val TYPE_NACK = 0
    const val TYPE_ACK = 1
    const val TYPE_SESSION_CONFIG = 2
    const val TYPE_DATA = 3
    const val CH_PROTOBUF = 1
    const val CH_DATA = 2
    const val CH_ACTIVITY = 5
    const val OP_PLAIN = 1
    const val OP_ENCRYPTED = 2
    const val OPCODE_START_SESSION_REQUEST = 1

    fun crc16(payload: ByteArray): Int {
        var crc = 0
        for (b in payload) for (j in 0 until 8) {
            crc = crc shl 1
            if ((((crc shr 16) and 1) xor ((b.toInt() shr j) and 1)) == 1) crc = crc xor 0x8005
        }
        return Integer.reverse(crc) ushr 16
    }

    fun encode(type: Int, seq: Int, payload: ByteArray): ByteArray =
        ByteBuffer.allocate(8 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
            .put(PREAMBLE).put((type and 0xF).toByte()).put((seq and 0xFF).toByte())
            .putShort(payload.size.toShort()).putShort(crc16(payload).toShort()).put(payload).array()

    fun sessionConfigRequest(): ByteArray = encode(TYPE_SESSION_CONFIG, 0, byteArrayOf(
        OPCODE_START_SESSION_REQUEST.toByte(),
        1, 0x03, 0x00, 0x01, 0x00, 0x00,          // version
        2, 0x02, 0x00, 0x00, 0xFC.toByte(),       // max packet size
        3, 0x02, 0x00, 0x20, 0x00,                // tx window
        4, 0x02, 0x00, 0x10, 0x27,                // send timeout
    ))

    fun ack(seq: Int) = encode(TYPE_ACK, seq, ByteArray(0))

    class Frame(val type: Int, val seq: Int, val payload: ByteArray)

    /** Trả về (frame, số byte tiêu thụ) hoặc null nếu thiếu dữ liệu; ném nếu khung hỏng. */
    fun decode(buf: ByteArray): Pair<Frame, Int>? {
        if (buf.size < 8) return null
        if (buf[0] != PREAMBLE[0] || buf[1] != PREAMBLE[1]) throw IllegalArgumentException("L1_MAGIC_INVALID")
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
        bb.position(2)
        val type = bb.get().toInt() and 0xF
        val seq = bb.get().toInt() and 0xFF
        val len = bb.short.toInt() and 0xFFFF
        val crc = bb.short.toInt() and 0xFFFF
        if (buf.size < 8 + len) return null
        val payload = buf.copyOfRange(8, 8 + len)
        if (crc16(payload) != crc) throw IllegalArgumentException("L1_CRC_INVALID")
        return Frame(type, seq, payload) to (8 + len)
    }
}

/** Khung SPP v1: ba dc fe | ch | flags | len(2) | op | serial | dataType | payload | ef */
object FrameSppV1 {
    val PREAMBLE = byteArrayOf(0xBA.toByte(), 0xDC.toByte(), 0xFE.toByte())
    const val EPILOGUE = 0xEF.toByte()
    const val CH_VERSION = 0
    const val CH_PROTO_RX = 1
    const val CH_PROTO_TX = 2
    const val CH_FITNESS = 3
    const val CH_MASS = 5
    const val DT_PLAIN = 0
    const val DT_ENCRYPTED = 1
    const val DT_AUTH = 2
    const val OP_READ = 0
    const val OP_SEND = 2

    class Packet(val channel: Int, val flag: Boolean, val needsResponse: Boolean, val opCode: Int, val serial: Int, val dataType: Int, val payload: ByteArray)

    fun encode(channel: Int, needsResponse: Boolean, opCode: Int, serial: Int, dataType: Int, payload: ByteArray): ByteArray =
        ByteBuffer.allocate(11 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
            .put(PREAMBLE).put((channel and 0xF).toByte())
            .put((0x80 or (if (needsResponse) 0x40 else 0)).toByte())
            .putShort((payload.size + 3).toShort())
            .put(opCode.toByte()).put(serial.toByte()).put(dataType.toByte())
            .put(payload).put(EPILOGUE).array()

    fun decode(buf: ByteArray): Pair<Packet, Int>? {
        if (buf.size < 11) return null
        if (buf[0] != PREAMBLE[0] || buf[1] != PREAMBLE[1] || buf[2] != PREAMBLE[2]) throw IllegalArgumentException("SPP_HEADER_INVALID")
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
        bb.position(3)
        val ch = bb.get().toInt() and 0xFF
        val flags = bb.get().toInt() and 0xFF
        val plen = (bb.short.toInt() and 0xFFFF) - 3
        if (plen < 0) throw IllegalArgumentException("SPP_HEADER_INVALID")
        if (buf.size < 11 + plen) return null
        val op = bb.get().toInt() and 0xFF
        val serial = bb.get().toInt() and 0xFF
        val dt = bb.get().toInt() and 0xFF
        val payload = buf.copyOfRange(10, 10 + plen)
        if (buf[10 + plen] != EPILOGUE) throw IllegalArgumentException("SPP_HEADER_INVALID")
        return Packet(ch and 0xF, flags and 0x80 != 0, flags and 0x40 != 0, op, serial, dt, payload) to (11 + plen)
    }
}
