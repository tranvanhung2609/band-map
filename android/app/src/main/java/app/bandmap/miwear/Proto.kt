package app.bandmap.miwear

import java.io.ByteArrayOutputStream

/**
 * Bộ mã hoá/giải mã protobuf tối thiểu (wire format), đủ cho giao thức Mi Wear:
 * varint (0), fixed64 (1), length-delimited (2), fixed32 (5).
 * Không cần file .proto hay thư viện ngoài.
 */
class ProtoWriter {
    private val out = ByteArrayOutputStream()

    fun varint(field: Int, value: Long): ProtoWriter { tag(field, 0); writeVarint(value); return this }
    fun varint(field: Int, value: Int) = varint(field, value.toLong() and 0xFFFFFFFFL)
    fun bool(field: Int, value: Boolean) = varint(field, if (value) 1L else 0L)
    fun bytes(field: Int, value: ByteArray): ProtoWriter { tag(field, 2); writeVarint(value.size.toLong()); out.write(value); return this }
    fun string(field: Int, value: String) = bytes(field, value.toByteArray(Charsets.UTF_8))
    fun message(field: Int, inner: ProtoWriter) = bytes(field, inner.toByteArray())
    fun message(field: Int, build: ProtoWriter.() -> Unit) = message(field, ProtoWriter().apply(build))
    fun float(field: Int, value: Float): ProtoWriter {
        tag(field, 5)
        val bits = java.lang.Float.floatToIntBits(value)
        for (i in 0 until 4) out.write((bits ushr (8 * i)) and 0xFF)
        return this
    }

    fun toByteArray(): ByteArray = out.toByteArray()

    private fun tag(field: Int, wire: Int) = writeVarint(((field shl 3) or wire).toLong())
    private fun writeVarint(v0: Long) {
        var v = v0
        while (true) {
            if (v and 0x7F.toLong().inv() == 0L) { out.write(v.toInt()); return }
            out.write(((v and 0x7F) or 0x80).toInt()); v = v ushr 7
        }
    }
}

class ProtoField(val number: Int, val wire: Int, val varint: Long, val bytes: ByteArray?) {
    fun asMessage(): ProtoMessage = ProtoMessage.parse(bytes ?: ByteArray(0))
    fun asString(): String = String(bytes ?: ByteArray(0), Charsets.UTF_8)
}

class ProtoMessage(val fields: List<ProtoField>) {
    fun varint(n: Int): Long? = fields.firstOrNull { it.number == n && it.wire == 0 }?.varint
    fun int(n: Int): Int? = varint(n)?.toInt()
    fun bytes(n: Int): ByteArray? = fields.firstOrNull { it.number == n && it.wire == 2 }?.bytes
    fun string(n: Int): String? = bytes(n)?.let { String(it, Charsets.UTF_8) }
    fun message(n: Int): ProtoMessage? = bytes(n)?.let { parse(it) }
    fun messages(n: Int): List<ProtoMessage> = fields.filter { it.number == n && it.wire == 2 }.map { parse(it.bytes!!) }
    fun has(n: Int) = fields.any { it.number == n }

    override fun toString(): String = fields.joinToString(" ") { f ->
        when (f.wire) {
            0 -> "${f.number}:${f.varint}"
            2 -> "${f.number}:<${f.bytes!!.size}B>"
            else -> "${f.number}:w${f.wire}"
        }
    }

    companion object {
        fun parse(data: ByteArray): ProtoMessage {
            val list = ArrayList<ProtoField>()
            var p = 0
            fun readVarint(): Long {
                var shift = 0; var r = 0L
                while (true) {
                    if (p >= data.size) throw IllegalArgumentException("PROTO_TRUNCATED")
                    val b = data[p++].toInt() and 0xFF
                    r = r or ((b and 0x7F).toLong() shl shift)
                    if (b and 0x80 == 0) return r
                    shift += 7
                    if (shift > 63) throw IllegalArgumentException("PROTO_VARINT_INVALID")
                }
            }
            while (p < data.size) {
                val tag = readVarint()
                val number = (tag ushr 3).toInt(); val wire = (tag and 7).toInt()
                if (number == 0) throw IllegalArgumentException("PROTO_TAG_INVALID")
                when (wire) {
                    0 -> list.add(ProtoField(number, 0, readVarint(), null))
                    1 -> { if (p + 8 > data.size) throw IllegalArgumentException("PROTO_TRUNCATED"); p += 8; list.add(ProtoField(number, 1, 0, null)) }
                    2 -> {
                        val len = readVarint()
                        if (len < 0 || len > data.size - p) throw IllegalArgumentException("PROTO_LENGTH_INVALID")
                        list.add(ProtoField(number, 2, 0, data.copyOfRange(p, p + len.toInt()))); p += len.toInt()
                    }
                    5 -> { if (p + 4 > data.size) throw IllegalArgumentException("PROTO_TRUNCATED"); p += 4; list.add(ProtoField(number, 5, 0, null)) }
                    else -> throw IllegalArgumentException("PROTO_WIRE_UNSUPPORTED_$wire")
                }
            }
            return ProtoMessage(list)
        }
    }
}
