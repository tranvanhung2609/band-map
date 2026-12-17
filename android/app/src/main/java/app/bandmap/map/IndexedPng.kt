package app.bandmap.map

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * Bộ ghi PNG "indexed" 4 bit (16 màu) viết tay, vì `Bitmap.compress(PNG)` của Android luôn ghi RGBA 32 bit
 * (ảnh 240×240 ra 60–100 KB). Với bảng 16 mức xám, một khung bản đồ 240×240 chỉ còn ~4–8 KB.
 */
object IndexedPng {
    /** 16 mức xám 0x00, 0x0F, 0x1D, … 0xFF. */
    val GRAY16: IntArray = intArrayOf(0x000000, 0x0F0F0F, 0x1D1D1D, 0x2C2C2C, 0x3A3A3A, 0x4D4D4D, 0x5F5F5F, 0x727272,
        0x858585, 0x989898, 0xAAAAAA, 0xBDBDBD, 0xCECECE, 0xDEDEDE, 0xEFEFEF, 0xFFFFFF)

    /**
     * @param argb pixel ARGB (alpha bỏ qua), width*height phần tử
     * @param palette ≤ 16 màu RGB; mỗi pixel lấy màu gần nhất (khoảng cách RGB bình phương)
     */
    fun encode(argb: IntArray, width: Int, height: Int, palette: IntArray = GRAY16): ByteArray {
        require(palette.size in 2..16) { "palette 2..16" }
        require(argb.size == width * height)
        val cache = HashMap<Int, Int>()
        fun index(c: Int): Int = cache.getOrPut(c and 0xFFFFFF) {
            var best = 0; var bestD = Int.MAX_VALUE
            val r = (c shr 16) and 255; val g = (c shr 8) and 255; val b = c and 255
            for (i in palette.indices) {
                val p = palette[i]
                val dr = r - ((p shr 16) and 255); val dg = g - ((p shr 8) and 255); val db = b - (p and 255)
                val d = dr * dr + dg * dg + db * db
                if (d < bestD) { bestD = d; best = i }
            }
            best
        }
        // Dữ liệu ảnh: mỗi dòng = 1 byte filter (0) + ceil(width/2) byte (2 pixel/byte)
        val rowBytes = (width + 1) / 2
        val raw = ByteArray(height * (1 + rowBytes))
        var o = 0
        for (y in 0 until height) {
            raw[o++] = 0
            var x = 0
            while (x < width) {
                val hi = index(argb[y * width + x])
                val lo = if (x + 1 < width) index(argb[y * width + x + 1]) else 0
                raw[o++] = ((hi shl 4) or lo).toByte()
                x += 2
            }
        }
        val out = ByteArrayOutputStream(raw.size / 4 + 128)
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        chunk(out, "IHDR", ByteArrayOutputStream().apply {
            writeInt(width); writeInt(height); write(4) /* bit depth */; write(3) /* indexed */; write(0); write(0); write(0)
        }.toByteArray())
        chunk(out, "PLTE", ByteArray(palette.size * 3).also { p -> palette.forEachIndexed { i, c -> p[i * 3] = (c shr 16).toByte(); p[i * 3 + 1] = (c shr 8).toByte(); p[i * 3 + 2] = c.toByte() } })
        chunk(out, "IDAT", deflate(raw))
        chunk(out, "IEND", ByteArray(0))
        return out.toByteArray()
    }

    /** Chuyển ARGB sang mức xám (luminance) rồi kéo tương phản nhẹ để nét đường nổi hơn trên màn hình nhỏ. */
    fun toGray(argb: IntArray, contrast: Float = 1.25f, invert: Boolean = false): IntArray = IntArray(argb.size) { i ->
        val c = argb[i]
        val l = (0.299f * ((c shr 16) and 255) + 0.587f * ((c shr 8) and 255) + 0.114f * (c and 255))
        var v = ((l - 128f) * contrast + 128f).toInt().coerceIn(0, 255)
        // bản đồ tối (hợp OLED): nền OSM sáng → tối, đường/chữ → sáng; nén dải để không chói
        if (invert) v = (255 - v) * 200 / 255
        (0xFF shl 24) or (v shl 16) or (v shl 8) or v
    }

    private fun deflate(data: ByteArray): ByteArray {
        val d = Deflater(Deflater.BEST_COMPRESSION); d.setInput(data); d.finish()
        val buf = ByteArray(8192); val out = ByteArrayOutputStream()
        while (!d.finished()) { val n = d.deflate(buf); out.write(buf, 0, n) }
        d.end(); return out.toByteArray()
    }

    private fun chunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
        val t = type.toByteArray(Charsets.US_ASCII)
        out.writeInt(data.size); out.write(t); out.write(data)
        val crc = CRC32(); crc.update(t); crc.update(data)
        out.writeInt(crc.value.toInt())
    }

    private fun ByteArrayOutputStream.writeInt(v: Int) { write(v ushr 24); write(v ushr 16); write(v ushr 8); write(v) }
}
