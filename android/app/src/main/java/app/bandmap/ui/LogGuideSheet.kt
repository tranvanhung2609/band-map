package app.bandmap.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.PathParser
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import app.bandmap.MainActivity
import app.bandmap.R
import kotlin.math.PI
import kotlin.math.sin

/**
 * Bảng "Lấy nhật ký từ Mi Fitness": 5 trang vuốt ngang, mỗi trang là một màn điện thoại vẽ bằng
 * Canvas có vòng xanh + bàn tay chỉ chỗ bấm, chấm trang, hai nút chữ. Trang cuối chỉ còn "Chọn tệp nhật ký".
 */
object LogGuideSheet {
    private val STEPS = listOf("Mở Mi Fitness, chọn Hồ sơ", "Chọn Giới thiệu ứng dụng này", "Chạm nhanh vào logo khoảng 6 lần", "Bấm OK để lưu nhật ký", "Quay lại đây, chọn tệp mới nhất")
    private const val BLUE = 0xFF4A8CFF.toInt()

    fun show(ctx: Context) {
        val sheet = Sheet(ctx, "Lấy nhật ký từ Mi Fitness").closeButton()
        // khung máy cao 382 dp; màn thấp thì thu lại để các nút vẫn nằm trong bảng
        val artH = (ctx.resources.configuration.screenHeightDp * 0.9f - 270f).coerceIn(260f, 382f)
        val pager = ViewPager2(ctx)
        val arts = HashSet<StepArt>()
        pager.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = STEPS.size
            override fun onCreateViewHolder(p: ViewGroup, t: Int): RecyclerView.ViewHolder {
                val page = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT) }
                page.addView(StepArt(ctx).also { arts += it }, LinearLayout.LayoutParams(ctx.dp((artH * StepArt.W / StepArt.H).toInt()), ctx.dp(artH.toInt())))
                val cap = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                cap.addView(TextView(ctx).apply { setTextColor(Color.BLACK); textSize = 13f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER; includeFontPadding = false; background = ctx.getDrawable(R.drawable.circle); backgroundTintList = ColorStateList.valueOf(BLUE) }, LinearLayout.LayoutParams(ctx.dp(23), ctx.dp(23)))
                cap.addView(TextView(ctx).apply { setTextColor(0xFFE8E8EA.toInt()); textSize = 16f; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); setPadding(ctx.dp(8), 0, 0, 0) })
                page.addView(cap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ctx.dp(24)).apply { topMargin = ctx.dp(12) })
                return object : RecyclerView.ViewHolder(page) {}
            }
            override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) {
                val l = h.itemView as LinearLayout
                (l.getChildAt(0) as StepArt).apply { step = i; contentDescription = "Minh hoạ bước ${i + 1}"; playing = i == pager.currentItem }
                val cap = l.getChildAt(1) as LinearLayout
                (cap.getChildAt(0) as TextView).text = "${i + 1}"; (cap.getChildAt(1) as TextView).text = STEPS[i]
            }
        }
        sheet.view(pager, ctx.dp(artH.toInt() + 38))
        val dots = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        repeat(STEPS.size) { dots.addView(View(ctx).apply { background = ctx.getDrawable(R.drawable.circle) }, LinearLayout.LayoutParams(ctx.dp(8), ctx.dp(8)).apply { marginStart = ctx.dp(4); marginEnd = ctx.dp(4) }) }
        sheet.view(dots)
        sheet.link("Chọn tệp nhật ký") { (Kit.activity(ctx) as? MainActivity)?.pickLog() }
        val open = sheet.link("Mở Mi Fitness", close = false) { Kit.openMiFitness(ctx) }
        fun select(i: Int) {
            for (k in 0 until dots.childCount) dots.getChildAt(k).backgroundTintList = ColorStateList.valueOf(if (k == i) BLUE else 0xFF48484A.toInt())
            open.visibility = if (i == STEPS.lastIndex) View.GONE else View.VISIBLE
            arts.forEach { it.playing = it.step == i }
        }
        select(0); pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() { override fun onPageSelected(p: Int) = select(p) })
        sheet.show()
    }

    /**
     * Một màn minh hoạ, toạ độ trong khung 590×1050 điểm.
     * Khi [playing], bàn tay nhấc ra, quay lại rồi chạm vào vòng xanh (bước 3 chạm 6 lần, nhãn đếm ×1…×6); lúc nghỉ giống hệt hình tĩnh.
     */
    class StepArt(ctx: Context) : View(ctx) {
        companion object {
            const val W = 590f; const val H = 1050f
            private const val MOVE = 800f; private const val TAP = 260f; private const val REST = 1500f
            private val INK = 0xFF1A1A1A.toInt(); private val LINE = 0xFFE3E3E9.toInt(); private val FRAME = 0xFFCDD1D8.toInt()
            private val ORANGE = 0xFFFF5F2E.toInt(); private val RING = 0xFF2F7BFF.toInt(); private val PAGE = 0xFFF5F5F8.toInt(); private val ICON = 0xFFC8CAD2.toInt()
            private val LIST = intArrayOf(0xFF2D9CF4.toInt(), 0xFF8583FF.toInt(), 0xFF10D3B8.toInt(), 0xFF27D36A.toInt(), 0xFF3ACB75.toInt(), 0xFFFFBB0A.toInt(), 0xFF8583FF.toInt())
            private val LIST_W = intArrayOf(197, 230, 213, 172, 189, 131, 197)
            /** Đầu ngón trỏ ở từng bước. */
            private val TIP = arrayOf(507f to 977f, 527f to 750f, 353f to 400f, 510f to 952f, 257f to 931f)
            private val HAND: Path = PathParser.createPathFromPathData("M6 14V4a2 2 0 0 1 4 0v5a2 2 0 0 1 4 0v.5a2 2 0 0 1 4 0V11a2 2 0 1 1 4 0v3a8 8 0 0 1-8 8h-2c-2.8 0-4.5-.86-5.99-2.34l-3.6-3.6a2 2 0 0 1 2.83-2.82z")
        }

        var step = 0; set(v) { if (field != v) { field = v; restart() } }
        var playing = false; set(v) { if (field != v) { field = v; restart() } }
        private val taps get() = if (step == 2) 6 else 1
        private var t = 0f          // ms trong chu kỳ; 0 = tư thế nghỉ
        private var anim: ValueAnimator? = null
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val tp = Paint(Paint.ANTI_ALIAS_FLAG)
        private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        private val r = RectF()
        private val screen = Path().apply { addRoundRect(RectF(0f, 0f, W, H), 58f, 58f, Path.Direction.CW) }

        private fun restart() {
            anim?.cancel(); anim = null; t = 0f
            if (playing && isAttachedToWindow && ValueAnimator.areAnimatorsEnabled()) {
                val total = MOVE + taps * TAP + REST
                anim = ValueAnimator.ofFloat(0f, total).apply { duration = total.toLong(); startDelay = 500; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator(); addUpdateListener { t = it.animatedValue as Float; invalidate() }; start() }
            }
            invalidate()
        }
        override fun onAttachedToWindow() { super.onAttachedToWindow(); restart() }
        override fun onDetachedFromWindow() { anim?.cancel(); anim = null; super.onDetachedFromWindow() }

        // ---- nét vẽ ----
        private fun Canvas.box(l: Float, t: Float, w: Float, h: Float, rad: Float, color: Int) { p.style = Paint.Style.FILL; p.color = color; r.set(l, t, l + w, t + h); drawRoundRect(r, rad, rad, p) }
        private fun Canvas.edge(l: Float, t: Float, w: Float, h: Float, rad: Float, color: Int, sw: Float) { p.style = Paint.Style.STROKE; p.strokeWidth = sw; p.color = color; r.set(l + sw / 2, t + sw / 2, l + w - sw / 2, t + h - sw / 2); drawRoundRect(r, rad - sw / 2, rad - sw / 2, p) }
        private fun Canvas.dot(x: Float, y: Float, rad: Float, color: Int) { p.style = Paint.Style.FILL; p.color = color; drawCircle(x, y, rad, p) }
        private fun Canvas.hoop(x: Float, y: Float, rad: Float, sw: Float, color: Int) { p.style = Paint.Style.STROKE; p.strokeWidth = sw; p.color = color; drawCircle(x, y, rad, p) }
        private fun Canvas.bar(x: Float, y: Float, w: Float, h: Float = 16f, color: Int = LINE) = box(x, y, w, h, h / 2, color)
        private fun Canvas.label(s: String, x: Float, y: Float, size: Float, color: Int = INK, bold: Boolean = false, center: Boolean = false, max: Float = 0f) {
            tp.color = color; tp.textSize = size; tp.typeface = if (bold) medium else Typeface.DEFAULT; tp.textAlign = if (center) Paint.Align.CENTER else Paint.Align.LEFT
            if (max > 0) tp.measureText(s).let { if (it > max) tp.textSize = size * max / it }
            drawText(s, x, y, tp)
        }
        /** Vùng cần bấm: nền xanh nhạt (đậm lên lúc chạm) + viền xanh. */
        private fun Canvas.target(l: Float, t: Float, w: Float, h: Float, rad: Float) { box(l, t, w, h, rad, Color.WHITE); box(l, t, w, h, rad, alpha(RING, 0.12f + 0.16f * press())); edge(l, t, w, h, rad, RING, 5f) }
        private fun alpha(c: Int, a: Float) = (c and 0xFFFFFF) or ((a.coerceIn(0f, 1f) * 255).toInt() shl 24)
        private fun Canvas.person(x: Float, y: Float, color: Int) {
            hoop(x, y - 9f, 9f, 4f, color)
            p.strokeCap = Paint.Cap.ROUND; r.set(x - 15f, y + 5f, x + 15f, y + 35f); drawArc(r, 180f, 180f, false, p); p.strokeCap = Paint.Cap.BUTT
        }
        private fun Canvas.file(x: Float, y: Float, color: Int) {
            box(x, y, 62f, 62f, 13f, color)
            p.style = Paint.Style.STROKE; p.strokeWidth = 3.5f; p.color = Color.WHITE; p.strokeJoin = Paint.Join.ROUND; p.strokeCap = Paint.Cap.ROUND
            drawPath(doc.apply { rewind(); moveTo(x + 35f, y + 17f); lineTo(x + 22f, y + 17f); quadTo(x + 19f, y + 17f, x + 19f, y + 20f); lineTo(x + 19f, y + 42f); quadTo(x + 19f, y + 45f, x + 22f, y + 45f); lineTo(x + 40f, y + 45f); quadTo(x + 43f, y + 45f, x + 43f, y + 42f); lineTo(x + 43f, y + 25f); close(); moveTo(x + 35f, y + 17f); lineTo(x + 35f, y + 25f); lineTo(x + 43f, y + 25f) }, p)
            drawLine(x + 25f, y + 32f, x + 37f, y + 32f, p); drawLine(x + 25f, y + 38f, x + 37f, y + 38f, p); p.strokeCap = Paint.Cap.BUTT
        }
        private val doc = Path()

        // ---- nhịp bàn tay ----
        private fun press(): Float { val q = t - MOVE; return if (q <= 0 || q >= taps * TAP) 0f else sin((q % TAP) / TAP * PI).toFloat() }
        private fun count(): Int { val q = t - MOVE; return if (t <= 0f || q >= taps * TAP) taps else if (q < 0) 1 else (q / TAP).toInt() + 1 }
        private fun away() = if (t <= 0f || t >= MOVE) 0f else sin(t / MOVE * PI).toFloat()

        private fun hand(c: Canvas) {
            val (x, y) = TIP[step]
            // gợn sóng toả ra từ đầu ngón sau mỗi lần chạm
            val q = t - MOVE - TAP / 2
            if (q > 0) { val k = if (q < (taps - 1) * TAP) (q % TAP) / TAP else (q - (taps - 1) * TAP) / 520f; if (k < 1f) c.hoop(x, y + 6f, 12f + 48f * k, 6f, alpha(RING, 0.55f * (1 - k))) }
            val a = away(); val s = 3.1f * (1f - 0.14f * press())
            c.save(); c.translate(x + 26f * a, y + 34f * a); c.scale(s, s); c.translate(-8f, -2f)
            p.style = Paint.Style.FILL; p.color = Color.WHITE; c.drawPath(HAND, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 1.5f; p.strokeJoin = Paint.Join.ROUND; p.color = INK; c.drawPath(HAND, p)
            c.restore()
        }

        // ---- năm màn ----
        override fun onDraw(c: Canvas) {
            c.scale(width / W, height / H)
            c.save(); c.clipPath(screen)
            c.drawColor(if (step < 2) PAGE else Color.WHITE)
            when (step) { 0 -> home(c); 1 -> profile(c); 2 -> about(c, true); 3 -> { about(c, false); saved(c) }; else -> files(c) }
            c.label("9:41", 46f, 49f, 25f); c.box(502f, 23f, 43f, 21f, 6f, INK)
            hand(c)
            c.restore()
            c.edge(0f, 0f, W, H, 58f, FRAME, 4f)
        }

        private fun home(c: Canvas) {
            c.bar(26f, 95f, 181f, 33f, FRAME)
            c.box(26f, 148f, 539f, 312f, 34f, Color.WHITE)
            c.hoop(296f, 304f, 104f, 22f, ORANGE); c.hoop(296f, 304f, 75f, 22f, 0xFFFFBB0A.toInt()); c.hoop(296f, 304f, 45f, 22f, 0xFF2D9CF4.toInt())
            for (x in floatArrayOf(26f, 305f)) { c.box(x, 480f, 260f, 197f, 34f, Color.WHITE); c.bar(x + 26f, 506f, 115f, 20f); c.bar(x + 26f, 542f, 164f) }
            c.box(0f, 892f, W, 160f, 0f, Color.WHITE)
            c.dot(84f, 940f, 20f, ORANGE); c.box(178f, 921f, 39f, 39f, 12f, ICON); c.box(290f, 921f, 39f, 39f, 12f, ICON)
            for (x in floatArrayOf(56f, 169f, 281f)) c.bar(x, 973f, 56f, 13f)
            c.target(394f, 905f, 141f, 96f, 29f); c.person(464.5f, 938f, 0xFF85858F.toInt()); c.label("Hồ sơ", 464.5f, 985f, 21f, center = true)
        }

        private fun profile(c: Canvas) {
            c.dot(68f, 134f, 42.5f, FRAME); c.bar(131f, 109f, 148f, 23f, FRAME); c.bar(131f, 145f, 213f)
            c.box(26f, 200f, 539f, 585f, 34f, Color.WHITE)
            for (i in LIST.indices) { val y = 247f + i * 69f; c.dot(71f, y, 19.5f, LIST[i]); c.bar(111f, y - 8f, LIST_W[i].toFloat()) }
            c.target(36f, 696f, 519f, 73f, 26f); c.dot(73f, 732f, 19.5f, 0xFF3DB2FF.toInt()); c.label("i", 73f, 741f, 24f, Color.WHITE, true, true); c.label("Giới thiệu ứng dụng này", 112f, 742f, 28f, bold = true, max = 380f)
            c.box(0f, 912f, W, 140f, 0f, Color.WHITE)
            c.dot(88f, 950f, 19.5f, ICON); c.box(186f, 931f, 39f, 39f, 12f, ICON); c.box(302f, 931f, 39f, 39f, 12f, ICON)
            for (x in floatArrayOf(60f, 177f, 293f)) c.bar(x, 983f, 56f, 13f)
            c.person(470f, 948f, ORANGE); c.label("Hồ sơ", 470f, 995f, 21f, ORANGE, center = true)
        }

        private fun about(c: Canvas, marked: Boolean) {
            p.style = Paint.Style.STROKE; p.strokeWidth = 3.5f; p.color = INK; p.strokeCap = Paint.Cap.ROUND
            c.drawLine(48f, 110f, 74f, 110f, p); c.drawLine(48f, 110f, 60f, 98f, p); c.drawLine(48f, 110f, 60f, 122f, p); p.strokeCap = Paint.Cap.BUTT
            c.label("Giới thiệu ứng dụng này", 40f, 203f, 42f, max = 500f)
            val up = if (marked) 0f else -10f
            if (marked) c.target(210f, 251f, 171f, 171f, 48f)
            c.box(220f, 261f + up, 151f, 151f, 38f, Color.WHITE); c.edge(220f, 261f + up, 151f, 151f, 38f, LINE, 2f); c.hoop(296f, 337f + up, 39.5f, 23f, ORANGE)
            if (marked) { c.box(346f, 231f, 78f, 58f, 29f, RING); c.label("×${count()}", 385f, 271f, 31f, Color.WHITE, true, true) }
            c.label("Mi Fitness", 296f, 490f + 2 * up, 31f, center = true); c.bar(205f, 513f + 2 * up, 181f)
            for ((i, w) in floatArrayOf(213f, 263f, 205f, 361f).withIndex()) c.bar(39f, 585f + i * 63f + 2 * up, w, 19f)
        }

        private fun saved(c: Canvas) {
            c.drawColor(0x59000000)
            c.box(20f, 701f, 551f, 329f, 48f, Color.WHITE)
            c.label("Tập tin nhật ký được chuyển đến /", 53f, 764f, 26f, max = 480f); c.label("storage/emulated/0/Download/", 53f, 799f, 26f); c.label("wearablelog", 53f, 834f, 26f)
            c.box(53f, 885f, 234f, 79f, 26f, 0xFFF0F0F0.toInt()); c.label("Huỷ", 170f, 934f, 26f, center = true)
            c.target(303f, 875f, 235f, 99f, 36f); c.box(313f, 885f, 215f, 79f, 26f, ORANGE); c.label("OK", 420f, 934f, 26f, Color.WHITE, true, true)
        }

        private fun files(c: Canvas) {
            c.label("wearablelog", 30f, 133f, 39f, bold = true)
            for (x in floatArrayOf(30f, 171f, 312f)) c.bar(x, 167f, 128f, 36f)
            for (y in floatArrayOf(236f, 481f)) for (x in floatArrayOf(40f, 315f)) { c.edge(x, y, 235f, 202f, 16f, LINE, 3f); c.file(x + 87f, y + 37f, ICON); c.bar(x + 20f, y + 131f, 151f, 20f); c.bar(x + 20f, y + 167f, 105f, 15f) }
            c.target(30f, 716f, 255f, 237f, 26f); c.box(41f, 727f, 234f, 216f, 17f, Color.WHITE); c.edge(41f, 727f, 234f, 216f, 17f, LINE, 2f)
            c.file(127f, 763f, 0xFF2D9CF4.toInt()); c.label("1792…zip", 60f, 884f, 26f, bold = true); c.bar(60f, 908f, 105f, 15f)
        }
    }
}
