package app.bandmap.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.Base64
import android.view.View
import app.bandmap.nav.NavState
import app.bandmap.nav.Settings

/**
 * Vẽ mô phỏng màn hình band 212×520 theo đúng bố cục RPK (chế độ chữ và chế độ bản đồ).
 * Dùng ở Trang chủ / Kết nối (trạng thái thật) và Cài đặt (dữ liệu mẫu, đổi theo cài đặt).
 */
class BandPreviewView(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    var state: NavState = SAMPLE
        set(v) { field = v; iconBmp = null; invalidate() }
    var settings: Settings? = null
    var mapMode = false
    /** Ảnh bản đồ thật band đang hiện; null thì vẽ bản đồ mẫu (màn Tuỳ chỉnh giao diện). */
    var frame: Bitmap? = null
    var progress = 0.3f
    private var iconBmp: Bitmap? = null
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

    /** Giờ trên màn band phải chạy theo giờ thật. */
    private val ticker = object : Runnable { override fun run() { invalidate(); postDelayed(this, 10_000) } }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); postDelayed(ticker, 10_000) }
    override fun onDetachedFromWindow() { removeCallbacks(ticker); super.onDetachedFromWindow() }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val k = minOf(w / 236f, h / 544f)
        val bw = 236f * k; val bh = 544f * k
        val left = (w - bw) / 2; val top = (h - bh) / 2
        // dây đeo (có gân ngang) + thân band xám + viền sáng mảnh + màn hình đen
        p.style = Paint.Style.FILL; p.color = 0xFF1A1A1C.toInt()
        if (top >= 20 * k) {   // khung vừa khít band thì bỏ dây, kẻo lộ bốn góc xám bị cắt
            c.drawRoundRect(RectF(left + 26 * k, top - 60 * k, left + bw - 26 * k, top + bh + 60 * k), 18 * k, 18 * k, p)
            p.color = 0xFF262628.toInt()
            for (i in 1..3) { c.drawRect(left + 34 * k, top - 60 * k + i * 14 * k, left + bw - 34 * k, top - 60 * k + i * 14 * k + 4 * k, p); c.drawRect(left + 34 * k, top + bh + 60 * k - i * 14 * k, left + bw - 34 * k, top + bh + 60 * k - i * 14 * k + 4 * k, p) }
        }
        p.color = 0xFF2C2C2E.toInt(); c.drawRoundRect(RectF(left, top, left + bw, top + bh), bw / 2, bw / 2, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 2 * k; p.color = 0xFF4A4A4C.toInt(); c.drawRoundRect(RectF(left + k, top + k, left + bw - k, top + bh - k), bw / 2, bw / 2, p)
        p.style = Paint.Style.FILL
        val sl = left + 12 * k; val st = top + 12 * k; val sw = 212 * k; val sh = 520 * k
        p.color = Color.BLACK
        c.drawRoundRect(RectF(sl, st, sl + sw, st + sh), sw / 2, sw / 2, p)
        c.save(); c.translate(sl, st); c.scale(k, k)
        c.clipPath(Path().apply { addRoundRect(RectF(0f, 0f, 212f, 520f), 106f, 106f, Path.Direction.CW) })
        if (mapMode) drawMapMode(c) else drawText(c)
        c.restore()
    }

    // ---------- chế độ bản đồ: bản đồ tối, đường xanh, mũi tên, ô tốc độ, panel dưới ----------
    private fun drawMapMode(c: Canvas) {
        val s = settings
        frame?.let { c.drawBitmap(it, null, RectF(0f, 0f, 212f, 520f), p.apply { style = Paint.Style.FILL; color = Color.WHITE }) } ?: drawSampleMap(c)
        drawMapOverlay(c, s)
    }

    private fun drawSampleMap(c: Canvas) {
        // nền bản đồ: khối nhà xám đậm, đường xám sáng
        p.style = Paint.Style.FILL; p.color = 0xFF2A2A2C.toInt(); c.drawRect(0f, 0f, 212f, 520f, p)
        p.color = 0xFF4A4A4C.toInt(); p.style = Paint.Style.STROKE; p.strokeWidth = 16f
        for (x in listOf(40f, 106f, 172f)) c.drawLine(x, 0f, x, 520f, p)
        for (y in listOf(70f, 150f, 230f, 310f)) c.drawLine(0f, y, 212f, y, p)
        p.color = 0xFF343436.toInt(); p.style = Paint.Style.FILL
        for (x in listOf(10f, 60f, 125f, 185f)) for (y in listOf(10f, 90f, 170f, 250f, 330f)) c.drawRoundRect(RectF(x, y, x + 36f, y + 46f), 4f, 4f, p)
        // tuyến: đi lên rồi rẽ phải ở y=150
        p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
        val route = Path().apply { moveTo(106f, 520f); lineTo(106f, 150f); lineTo(212f, 150f) }
        p.color = 0xFF0B4FA8.toInt(); p.strokeWidth = 16f; c.drawPath(route, p)
        p.color = 0xFF2F8BFF.toInt(); p.strokeWidth = 10f; c.drawPath(route, p)
        // vị trí hiện tại
        p.style = Paint.Style.FILL; p.color = Color.WHITE; c.drawCircle(106f, 290f, 18f, p)
        p.color = 0xFF2F8BFF.toInt(); c.drawPath(Path().apply { moveTo(106f, 276f); lineTo(117f, 300f); lineTo(106f, 294f); lineTo(95f, 300f); close() }, p)
    }

    /** Lớp chữ đè lên bản đồ, cùng số đo với .mapwrap trong RPK. */
    private fun drawMapOverlay(c: Canvas, s: Settings?) {
        p.style = Paint.Style.FILL
        // giờ, biển giới hạn, ô tốc độ xanh (vị trí như RPK)
        if (s?.showClock != false) { p.color = Color.BLACK; c.drawRoundRect(RectF(66f, 10f, 146f, 38f), 14f, 14f, p); text(c, clock(), 106f, 31f, 18f, Color.WHITE) }
        if (s?.showSpeed != false) {
            drawLimit(c, 38f, 111f, 25f, if (state.lim > 0) state.lim.toString() else "--", state.lim > 0)
            p.color = 0xFF0A84FF.toInt(); c.drawCircle(38f, 169f, 25f, p)
            text(c, Math.max(0, state.speed).toString(), 38f, 173f, 20f, Color.WHITE, true); text(c, "km/h", 38f, 185f, 9f, Color.WHITE)
        }
        // panel dưới
        p.color = 0xB3000000.toInt(); c.drawRect(0f, 380f, 212f, 520f, p)
        // mũi tên + khoảng cách căn giữa thành một cụm như .row
        tp.textSize = 36f; tp.typeface = Typeface.DEFAULT_BOLD
        val dw = minOf(tp.measureText(state.dist), 130f); val x0 = 106f - (46f + 6f + dw) / 2
        arrow(c, RectF(x0, 386f, x0 + 46f, 432f))
        text(c, state.dist, x0 + 52f + dw / 2, 422f, 36f, Color.WHITE, true, 130f)
        text(c, state.street.ifBlank { state.ins }, 106f, 456f, 19f, Color.WHITE, false, 180f)
        if (s?.showEta != false && state.eta.isNotBlank()) etaLine(c, 480f, 15f, 156f)
        p.color = 0xFF3A3A3C.toInt(); c.drawRoundRect(RectF(56f, 490f, 156f, 494f), 2f, 2f, p)
        p.color = 0xFF34C759.toInt(); c.drawRoundRect(RectF(56f, 490f, 56f + 100f * progress, 494f), 2f, 2f, p)
    }

    // ---------- chế độ chữ: cùng số đo với .main trong rpk/src/pages/index/index.ux (212×520) ----------
    private fun drawText(c: Canvas) {
        val s = settings; val scale = s?.scale ?: 1f
        var off = if (s?.showClock != false) 0f else -60f   // ẩn giờ: band dồn nội dung lên
        if (off == 0f) text(c, clock(), 106f, 54f, 20f, Color.WHITE)
        if (!state.navigating && state.dist.isBlank()) {
            logo?.let { it.setBounds(74, (76 + off).toInt(), 138, (140 + off).toInt()); it.draw(c) }
            // màn chờ: "Đã kết nối" xanh ngọc đậm + dòng phụ
            val idle = state.ins.ifBlank { app.bandmap.nav.NavService.IDLE_INS }
            text(c, idle, 106f, 188f + off, 22f, if (idle == app.bandmap.nav.NavService.IDLE_INS) 0xFF34D1C4.toInt() else Color.WHITE, true)
            lines(state.street.ifBlank { if (idle == app.bandmap.nav.NavService.IDLE_INS) app.bandmap.nav.NavService.IDLE_SUB else "" }, 17f, false, 190f, 2).forEachIndexed { i, t -> text(c, t, 106f, 220f + off + i * 22f, 17f, Color.WHITE) }
            return
        }
        arrow(c, RectF(61f, 63f + off, 151f, 153f + off))
        // chưa có khoảng cách (Google Maps còn xa chỗ rẽ): bỏ ô 58 px, chỉ dẫn dồn lên như band
        if (state.dist.isNotBlank()) text(c, state.dist, 106f, 203f + off, 52f * scale, Color.WHITE, true) else off -= 58f
        val gm = state.navigating && !state.internal   // theo Google Maps: chỉ dẫn xanh, không biển khi chưa biết giới hạn
        lines(state.ins, 22f * scale, true, 206f, 2).forEachIndexed { i, t -> text(c, t, 106f, 237f + off + i * 30f, 22f * scale, if (gm) 0xFF4A9EFF.toInt() else Color.WHITE, true, 206f) }
        if (state.street != state.ins) text(c, state.street, 106f, 301f + off, 18f * scale, 0xFFBBBBBB.toInt())
        var y = 306f + off
        if (s?.showSpeed != false) {
            y += 16f
            if (gm && state.lim <= 0) { text(c, Math.max(0, state.speed).toString(), 106f, y + 32f, 30f, Color.WHITE, true); text(c, "km/h", 106f, y + 49f, 12f, Color.WHITE) }
            else {
                if (state.lim > 0) drawLimit(c, 53f, y + 29f, 27f, state.lim.toString()) else drawLimit(c, 53f, y + 29f, 27f, "--", false)
                text(c, Math.max(0, state.speed).toString(), 160f, y + 32f, 30f, Color.WHITE, true); text(c, "km/h", 160f, y + 49f, 12f, Color.WHITE)
            }
            y += 58f
        }
        if (s?.showEta != false && state.eta.isNotBlank()) {
            y += 12f
            etaLine(c, y + 19f, 18f, 202f)
            y += 26f
        }
        y += 10f
        p.style = Paint.Style.FILL
        p.color = 0xFF3A3A3C.toInt(); c.drawRoundRect(RectF(20f, y, 192f, y + 4f), 2f, 2f, p)
        p.color = 0xFF34C759.toInt(); c.drawRoundRect(RectF(20f, y, 20f + 172f * progress, y + 4f), 2f, 2f, p)
        y += 4f
        // bước kế tiếp: viên thuốc xám, mũi tên nhỏ + "Sau đó: …" (như .next trong RPK)
        if (state.nextIns.isNotBlank()) {
            y += 8f
            p.color = 0xFF1C1C1E.toInt(); c.drawRoundRect(RectF(6f, y, 206f, y + 34f), 17f, 17f, p)
            tp.textSize = 15f; tp.typeface = Typeface.DEFAULT
            var t = "Sau đó: " + state.nextIns
            while (tp.measureText(t) > 150f && t.length > 3) t = t.dropLast(2)
            if (!t.endsWith(state.nextIns)) t = t.dropLast(1) + "…"
            val w = tp.measureText(t) + 30f; val x0 = 106f - w / 2
            c.save(); c.translate(x0, y + 5f); c.scale(0.24f, 0.24f); app.bandmap.nav.TurnArrow.draw(c, state.nextIcon.ifBlank { "straight" }, Color.WHITE); c.restore()
            tp.textAlign = Paint.Align.LEFT; tp.color = 0xFFD0D0D0.toInt(); c.drawText(t, x0 + 30f, y + 22f, tp); tp.textAlign = Paint.Align.CENTER
            y += 34f
        }
        y += 16f
        p.color = 0xFF8E8E93.toInt(); p.style = Paint.Style.STROKE; p.strokeWidth = 2.5f; p.strokeCap = Paint.Cap.ROUND
        c.drawPath(Path().apply { moveTo(98f, y); lineTo(106f, y + 8f); lineTo(114f, y) }, p); p.style = Paint.Style.FILL
    }

    /** "18' · 18,1 km · 11:45": phần thời gian xanh, còn lại trắng; dài quá thì thu chữ chứ không cắt. */
    private fun etaLine(c: Canvas, y: Float, size: Float, maxW: Float) {
        val i = state.eta.indexOf('·')
        val a = if (i > 0) state.eta.substring(0, i).trim() else state.eta
        val b = if (i > 0) " " + state.eta.substring(i).trim() else ""
        tp.typeface = Typeface.DEFAULT_BOLD; tp.textSize = size
        while (tp.measureText(a + b) > maxW && tp.textSize > 10f) tp.textSize -= 0.5f
        val wa = tp.measureText(a); val x0 = 106f - (wa + tp.measureText(b)) / 2
        tp.textAlign = Paint.Align.LEFT
        tp.color = 0xFF34C759.toInt(); c.drawText(a, x0, y, tp)
        tp.color = Color.WHITE; c.drawText(b, x0 + wa, y, tp)
        tp.textAlign = Paint.Align.CENTER
    }

    private val logo by lazy { context.getDrawable(app.bandmap.R.drawable.ic_logo) }
    private fun clock(): String = java.util.Calendar.getInstance().let { "%02d:%02d".format(it.get(java.util.Calendar.HOUR_OF_DAY), it.get(java.util.Calendar.MINUTE)) }

    /** Mũi tên: ảnh đã gửi lên band nếu có, không thì vẽ theo tên bước rẽ. */
    private fun arrow(c: Canvas, r: RectF) {
        val b = icon()
        if (b != null) { p.style = Paint.Style.FILL; p.color = Color.WHITE; c.drawBitmap(b, null, r, p); return }
        c.save(); c.translate(r.left, r.top); c.scale(r.width() / 100f, r.height() / 100f); app.bandmap.nav.TurnArrow.draw(c, state.turnIcon.ifBlank { "straight" }, Color.WHITE); c.restore()
    }

    /** Ngắt theo từ, tối đa [max] dòng (dòng cuối để text() tự cắt bằng …). */
    private fun lines(s: String, size: Float, bold: Boolean, w: Float, max: Int): List<String> {
        tp.textSize = size; tp.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        val out = ArrayList<String>(); var cur = ""
        for (word in s.split(' ')) { val t = if (cur.isEmpty()) word else "$cur $word"; if (cur.isEmpty() || out.size == max - 1 || tp.measureText(t) <= w) cur = t else { out += cur; cur = word } }
        return out + cur
    }

    private fun drawLimit(c: Canvas, cx: Float, cy: Float, r: Float, t: String, on: Boolean = true) {
        p.style = Paint.Style.FILL; p.color = if (on) Color.WHITE else 0xFF2C2C2E.toInt(); c.drawCircle(cx, cy, r, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = r * 0.22f; p.color = if (on) 0xFFE53935.toInt() else 0xFF5A5A5E.toInt(); c.drawCircle(cx, cy, r - p.strokeWidth / 2, p)
        p.style = Paint.Style.FILL
        text(c, t, cx, cy + r * 0.35f, r * 0.85f, if (on) Color.BLACK else 0xFF8E8E93.toInt(), true)
    }

    private fun icon(): Bitmap? {
        iconBmp?.let { return it }
        val b64 = state.icon ?: return null
        return runCatching { val d = Base64.decode(b64, Base64.DEFAULT); BitmapFactory.decodeByteArray(d, 0, d.size) }.getOrNull()?.also { iconBmp = it }
    }

    private fun text(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int, bold: Boolean = false, maxW: Float = 200f) {
        if (s.isBlank()) return
        tp.textSize = size; tp.color = color; tp.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        var t = s
        while (tp.measureText(t) > maxW && t.length > 3) t = t.dropLast(2)
        if (t != s) t = t.dropLast(1) + "…"
        c.drawText(t, x, y, tp)
    }

    companion object {
        val SAMPLE = NavState(ins = "Rẽ phải vào Láng Hạ", dist = "120 m", street = "Thái Hà", eta = "1h2' · 18,4 km · 14:45", speed = 34, lim = 50, turnIcon = "right", nextIns = "Rẽ trái vào Giảng Võ", nextIcon = "left", nextDist = "400 m")
        /** Đúng những gì band đang hiện: chỉ dẫn khi đang đi, không thì màn chờ. */
        fun live(): NavState { val s = app.bandmap.nav.NavService.state; return if (app.bandmap.nav.NavService.running && s.navigating) s else NavState(ins = app.bandmap.nav.NavService.IDLE_INS, street = app.bandmap.nav.NavService.IDLE_SUB) }
    }
}
