package app.bandmap.nav

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.Base64
import app.bandmap.map.IndexedPng
import kotlin.math.cos
import kotlin.math.sin

/**
 * Vẽ mũi tên rẽ theo tên bước (right, left, slight_*, sharp_*, straight, uturn, roundabout, arrive) bằng Canvas,
 * dùng cho màn hình điện thoại (màu xanh) và cho band (PNG 16 mức xám base64, trắng trên nền đen, như icon Google Maps).
 */
object TurnArrow {
    /** Bitmap px×px, nền trong suốt (hoặc `bg`), nét màu `color`. */
    fun bitmap(name: String, px: Int, color: Int = Color.WHITE, bg: Int = Color.TRANSPARENT): Bitmap {
        val b = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val c = Canvas(b); c.drawColor(bg)
        val s = px / 100f
        c.scale(s, s)
        draw(c, name, color)
        return b
    }

    /** PNG 16 mức xám 110 px, base64, để gửi trong tin `nav` (≈ 300–450 byte). */
    fun png16(name: String, px: Int = 110): String {
        val b = bitmap(name, px, Color.WHITE, Color.BLACK)
        val arr = IntArray(px * px); b.getPixels(arr, 0, px, 0, 0, px, px); b.recycle()
        return Base64.encodeToString(IndexedPng.encode(IndexedPng.toGray(arr, 1f), px, px), Base64.NO_WRAP)
    }

    /** Vẽ trong hộp 100×100. */
    fun draw(c: Canvas, name: String, color: Int) {
        val st = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; strokeWidth = 13f; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.FILL }
        val mirror = name.endsWith("left")
        if (mirror) { c.save(); c.scale(-1f, 1f, 50f, 50f) }
        when (name.removePrefix("slight_").removePrefix("sharp_").let { if (name.startsWith("slight")) "slight" else if (name.startsWith("sharp")) "sharp" else it }) {
            "straight" -> { c.drawLine(50f, 90f, 50f, 34f, st); head(c, 50f, 14f, 0f, fill) }
            "slight" -> { c.drawPath(Path().apply { moveTo(44f, 90f); lineTo(44f, 56f); lineTo(64f, 36f) }, st); head(c, 78f, 22f, 45f, fill) }
            "sharp" -> { c.drawPath(Path().apply { moveTo(40f, 90f); lineTo(40f, 36f); lineTo(60f, 56f) }, st); head(c, 74f, 70f, 135f, fill) }
            "uturn" -> { c.drawPath(Path().apply { moveTo(68f, 90f); lineTo(68f, 44f); arcTo(RectF(32f, 24f, 68f, 64f), 0f, -180f); lineTo(32f, 58f) }, st); head(c, 32f, 78f, 180f, fill) }
            "roundabout" -> {
                c.drawCircle(50f, 56f, 20f, st.apply { strokeWidth = 11f })
                c.drawLine(50f, 92f, 50f, 78f, st)
                c.drawLine(64f, 42f, 74f, 32f, st); head(c, 84f, 22f, 45f, fill)
            }
            "arrive" -> {
                c.drawLine(34f, 92f, 34f, 18f, st.apply { strokeWidth = 11f })
                c.drawRect(34f, 18f, 80f, 50f, fill)
                val dark = Paint(fill).apply { this.color = Color.BLACK and 0x00FFFFFF or (0x80 shl 24) }
                for (i in 0 until 4) for (j in 0 until 3) if ((i + j) % 2 == 0) c.drawRect(34f + i * 11.5f, 18f + j * 10.67f, 34f + (i + 1) * 11.5f, 18f + (j + 1) * 10.67f, dark)
            }
            else -> { c.drawPath(Path().apply { moveTo(36f, 90f); lineTo(36f, 42f); lineTo(64f, 42f) }, st); head(c, 86f, 42f, 90f, fill) }   // right
        }
        if (mirror) c.restore()
    }

    /** Đầu mũi tên: đỉnh (x,y), hướng `deg` (0 = lên, 90 = phải). */
    private fun head(c: Canvas, x: Float, y: Float, deg: Float, p: Paint) {
        val r = Math.toRadians(deg.toDouble()); val dx = sin(r).toFloat(); val dy = -cos(r).toFloat()
        val px = -dy; val py = dx; val len = 24f; val half = 15f
        val path = Path().apply { moveTo(x, y); lineTo(x - dx * len + px * half, y - dy * len + py * half); lineTo(x - dx * len - px * half, y - dy * len - py * half); close() }
        c.drawPath(path, p)
    }
}
