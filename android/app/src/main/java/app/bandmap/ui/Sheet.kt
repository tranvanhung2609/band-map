package app.bandmap.ui

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import app.bandmap.R
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.google.android.material.progressindicator.LinearProgressIndicator

/**
 * Bảng dưới dùng chung cho mọi popup của app (chọn một, bật/tắt, danh sách thao tác, xác nhận, nhập chữ, tiến trình),
 * để hộp thoại nào cũng cùng một kiểu: tay kéo, icon tròn màu, tiêu đề, nội dung cuộn, hàng nút dưới cùng.
 *
 *   Sheet(ctx, "Cỡ chữ", icon = R.drawable.ic_text).choice("Nhỏ", checked = true) { … }.show()
 */
class Sheet(private val ctx: Context, title: String, message: String? = null, icon: Int = 0, color: Int = R.color.accent) {
    private val dialog = BottomSheetDialog(ctx)
    private val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; background = ctx.getDrawable(R.drawable.bg_sheet) }
    private val iconBox = LinearLayout(ctx)
    private val titleView = TextView(ctx).apply { setTextColor(WHITE); textSize = 20f; typeface = Typeface.DEFAULT_BOLD }
    private val messageView = TextView(ctx).apply { setTextColor(ctx.getColor(R.color.muted)); textSize = 15f; setLineSpacing(ctx.dp(3).toFloat(), 1f) }
    private val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val foot = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; visibility = View.GONE }
    private val onClosed = ArrayList<() -> Unit>()
    private val handle = View(ctx).apply { setBackgroundResource(R.drawable.bg_handle) }
    private val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

    init {
        val side = ctx.dp(20)
        root.addView(handle, LinearLayout.LayoutParams(ctx.dp(36), ctx.dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = ctx.dp(10) })
        head.setPadding(side, ctx.dp(16), side, 0)
        head.addView(iconBox); head.addView(titleView, LinearLayout.LayoutParams(0, WRAP, 1f))
        root.addView(head)
        val inner = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(side, ctx.dp(10), side, ctx.dp(4)) }
        inner.addView(messageView); inner.addView(body)
        root.addView(NestedScrollView(ctx).apply { addView(inner); overScrollMode = View.OVER_SCROLL_NEVER }, LinearLayout.LayoutParams(MATCH, WRAP, 1f))
        foot.setPadding(side, ctx.dp(12), side, 0); root.addView(foot)
        title(title); message(message); icon(icon, color)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, ins ->
            val b = ins.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()).bottom
            v.setPadding(0, 0, 0, b + ctx.dp(18)); ins
        }
        root.setPadding(0, 0, 0, ctx.dp(18))
        dialog.setContentView(root)
        dialog.setOnDismissListener { onClosed.forEach { it() } }
        dialog.behavior.skipCollapsed = true
        dialog.behavior.maxHeight = (ctx.resources.displayMetrics.heightPixels * 0.9f).toInt()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }

    // ---- nội dung ----
    fun title(t: String) = apply { titleView.text = t }
    fun message(t: String?) = apply { messageView.text = t ?: ""; messageView.visibility = if (t.isNullOrBlank()) View.GONE else View.VISIBLE }
    fun icon(icon: Int, color: Int = R.color.accent) = apply {
        iconBox.removeAllViews()
        if (icon != 0) iconBox.addView(Kit.iconCircle(ctx, icon, color, 42), LinearLayout.LayoutParams(ctx.dp(42), ctx.dp(42)).apply { marginEnd = ctx.dp(14) })
    }
    fun clear() = apply { body.removeAllViews(); foot.removeAllViews(); foot.visibility = View.GONE }
    fun view(v: View, height: Int = WRAP) = apply { body.addView(v, LinearLayout.LayoutParams(MATCH, height).apply { topMargin = ctx.dp(8) }) }

    /** Dòng chọn một: đang chọn có dấu tích xanh; bấm → đánh dấu, gọi [f] rồi đóng. */
    fun choice(text: String, sub: String = "", icon: Int = 0, checked: Boolean, f: () -> Unit) = apply {
        val mark = ImageView(ctx).apply { setImageResource(R.drawable.ic_check); imageTintList = tint(ctx.getColor(R.color.accent)); alpha = if (checked) 1f else 0f }
        lateinit var row: LinearLayout
        row = row(icon, 0, text, sub, mark, 24) {
            Kit.tick(row)
            for (i in 0 until body.childCount) (body.getChildAt(i).tag as? ImageView)?.alpha = 0f
            mark.alpha = 1f; mark.scaleX = 0.5f; mark.scaleY = 0.5f
            mark.animate().scaleX(1f).scaleY(1f).setDuration(140).withEndAction { dismiss() }.start()
            f()
        }
        row.tag = mark; row.isSelected = checked
        row.contentDescription = text + if (checked) ", đang chọn" else ""
    }

    /** Dòng bật/tắt: áp dụng ngay khi gạt. */
    fun toggle(icon: Int, color: Int, text: String, sub: String = "", checked: Boolean, f: (Boolean) -> Unit) = apply {
        val sw = MaterialSwitch(ctx).apply { isChecked = checked; setOnCheckedChangeListener { v, on -> Kit.tick(v); f(on) } }
        row(icon, color, text, sub, sw, 0) { sw.toggle() }
    }

    /** Dòng thao tác có mũi tên (hoặc chữ trạng thái [value]); bấm → đóng bảng rồi chạy [f]. */
    fun action(icon: Int, color: Int, text: String, sub: String = "", value: String = "", valueColor: Int = R.color.muted, f: () -> Unit) = apply {
        val end: View = if (value.isNotBlank()) TextView(ctx).apply { this.text = value; textSize = 14f; setTextColor(ctx.getColor(valueColor)) }
            else ImageView(ctx).apply { setImageResource(R.drawable.ic_chevron); imageTintList = tint(ctx.getColor(R.color.muted)) }
        row(icon, color, text, sub, end, if (value.isNotBlank()) 0 else 22) { dismiss(); f() }
    }

    /** Một bước hướng dẫn đánh số. */
    fun step(n: Int, text: String) = apply {
        val l = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ctx.dp(8), 0, ctx.dp(8)) }
        l.addView(TextView(ctx).apply { this.text = "$n"; setTextColor(WHITE); textSize = 13f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER; setBackgroundResource(R.drawable.circle) }, LinearLayout.LayoutParams(ctx.dp(24), ctx.dp(24)))
        l.addView(TextView(ctx).apply { this.text = text; setTextColor(0xFFE5E5EA.toInt()); textSize = 15f; setLineSpacing(ctx.dp(2).toFloat(), 1f) }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginStart = ctx.dp(12) })
        body.addView(l)
    }

    /** Ô nhập chữ; trả về EditText để đọc giá trị. */
    fun input(value: String, type: Int, hint: String = ""): EditText {
        val e = EditText(ctx).apply { setText(value); setSelection(text.length); this.hint = hint; inputType = type; setTextColor(WHITE); setHintTextColor(ctx.getColor(R.color.muted)); textSize = 17f; setBackgroundResource(R.drawable.bg_search); setPadding(ctx.dp(16), 0, ctx.dp(16), 0) }
        body.addView(e, LinearLayout.LayoutParams(MATCH, ctx.dp(52)).apply { topMargin = ctx.dp(10) })
        return e
    }

    /** Thanh tiến trình không xác định (không có phần trăm thật thì không bịa số). */
    fun progress() = apply {
        body.addView(LinearProgressIndicator(ctx).apply { isIndeterminate = true; trackCornerRadius = ctx.dp(3); trackThickness = ctx.dp(6); setIndicatorColor(ctx.getColor(R.color.accent)); trackColor = 0xFF3A3A3C.toInt() },
            LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = ctx.dp(18); bottomMargin = ctx.dp(14) })
    }


    /** Vòng tròn tiến độ lớn, số % ở giữa và một dòng phụ bên dưới (tải bản cập nhật). [Ring.set] cập nhật 0..1. */
    inner class Ring(private val bar: CircularProgressIndicator, private val pct: TextView, private val sub: TextView) {
        fun set(p: Float, text: String? = null) {
            if (bar.isIndeterminate) { bar.isIndeterminate = false }
            bar.setProgressCompat((p * 1000).toInt().coerceIn(0, 1000), true); pct.text = "${(p * 100).toInt()} %"
            if (text != null) sub.text = text
        }
        fun done(text: String) { bar.setProgressCompat(1000, true); pct.text = "✓"; sub.text = text }
    }
    fun ring(sub: String): Ring {
        val box = android.widget.FrameLayout(ctx)
        val bar = CircularProgressIndicator(ctx).apply { isIndeterminate = true; max = 1000; indicatorSize = ctx.dp(132); trackThickness = ctx.dp(9); trackCornerRadius = ctx.dp(5); setIndicatorColor(ctx.getColor(R.color.accent)); trackColor = 0xFF3A3A3C.toInt() }
        val pct = TextView(ctx).apply { text = "…"; setTextColor(WHITE); textSize = 28f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER }
        box.addView(bar, android.widget.FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
        box.addView(pct, android.widget.FrameLayout.LayoutParams(ctx.dp(132), ctx.dp(132), Gravity.CENTER))
        body.addView(box, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = ctx.dp(22) })
        val s = TextView(ctx).apply { text = sub; setTextColor(ctx.getColor(R.color.muted)); textSize = 14f; gravity = Gravity.CENTER }
        body.addView(s, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = ctx.dp(16); bottomMargin = ctx.dp(10) })
        return Ring(bar, pct, s)
    }

    // ---- nút ----
    fun primary(t: String, close: Boolean = true, f: () -> Unit = {}) = button(t, R.drawable.bg_primary, true, close, f)
    fun danger(t: String, close: Boolean = true, f: () -> Unit = {}) = button(t, R.drawable.bg_danger, true, close, f)
    fun secondary(t: String, close: Boolean = true, f: () -> Unit = {}) = button(t, R.drawable.bg_secondary, false, close, f)
    private fun button(t: String, bg: Int, bold: Boolean, close: Boolean, f: () -> Unit) = apply {
        foot.visibility = View.VISIBLE
        foot.addView(TextView(ctx).apply {
            text = t; setTextColor(WHITE); textSize = 16f; gravity = Gravity.CENTER; maxLines = 2; if (bold) typeface = Typeface.DEFAULT_BOLD
            setBackgroundResource(bg); setPadding(ctx.dp(8), 0, ctx.dp(8), 0); setOnClickListener { if (close) dismiss(); f() }
        }, LinearLayout.LayoutParams(0, ctx.dp(52), 1f).apply { if (foot.childCount > 0) marginStart = ctx.dp(10) })
    }

    /** Kiểu bảng hướng dẫn: nút X tròn ở góc phải thay cho tay kéo. */
    fun closeButton() = apply {
        handle.visibility = View.GONE; titleView.textSize = 22f; titleView.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        head.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_close); imageTintList = tint(WHITE); setBackgroundResource(R.drawable.circle); backgroundTintList = tint(0xFF3A3A3C.toInt())
            setPadding(ctx.dp(13), ctx.dp(13), ctx.dp(13), ctx.dp(13)); contentDescription = "Đóng"; setOnClickListener { dismiss() }
        }, LinearLayout.LayoutParams(ctx.dp(48), ctx.dp(48)))
    }

    /** Nút chữ xanh dồn về bên phải (trả về để ẩn/hiện theo trang). */
    fun link(t: String, close: Boolean = true, f: () -> Unit): TextView {
        foot.visibility = View.VISIBLE; foot.gravity = Gravity.END
        val ripple = android.util.TypedValue().also { ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }
        return TextView(ctx).apply {
            text = t; setTextColor(0xFF4A8CFF.toInt()); textSize = 16f; gravity = Gravity.CENTER; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setBackgroundResource(ripple.resourceId); setPadding(ctx.dp(12), 0, ctx.dp(12), 0); setOnClickListener { if (close) dismiss(); f() }
            foot.addView(this, LinearLayout.LayoutParams(WRAP, ctx.dp(48)))
        }
    }

    // ---- vòng đời ----
    fun locked(on: Boolean) = apply { dialog.setCancelable(!on); dialog.behavior.isDraggable = !on }
    fun keepScreenOn() = apply { dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    fun onClose(f: () -> Unit) = apply { onClosed += f }
    val isShowing get() = dialog.isShowing
    fun show() = apply { dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED; runCatching { dialog.show(); edgeToEdge() } }

    /** Nền bảng phủ tới mép dưới màn hình (sau thanh điều hướng); phần chừa do listener ở root lo. */
    private fun edgeToEdge() {
        dialog.window?.let { androidx.core.view.WindowCompat.setDecorFitsSystemWindows(it, false) }
        for (id in intArrayOf(com.google.android.material.R.id.container, com.google.android.material.R.id.coordinator)) dialog.findViewById<View>(id)?.apply { fitsSystemWindows = false; setPadding(0, 0, 0, 0) }
        ViewCompat.requestApplyInsets(root)
    }
    fun dismiss() { runCatching { dialog.dismiss() } }

    private fun row(icon: Int, color: Int, text: String, sub: String, end: View, endDp: Int, onClick: () -> Unit): LinearLayout {
        val l = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = ctx.dp(58)
            setBackgroundResource(R.drawable.bg_sheet_row); setPadding(ctx.dp(14), ctx.dp(8), ctx.dp(14), ctx.dp(8)); setOnClickListener { onClick() }
        }
        if (icon != 0) {
            val iv = if (color != 0) Kit.iconCircle(ctx, icon, color, 36) else ImageView(ctx).apply { setImageResource(icon); imageTintList = tint(WHITE); setPadding(ctx.dp(7), ctx.dp(7), ctx.dp(7), ctx.dp(7)) }
            l.addView(iv, LinearLayout.LayoutParams(ctx.dp(36), ctx.dp(36)).apply { marginEnd = ctx.dp(12) })
        }
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(ctx).apply { this.text = text; setTextColor(WHITE); textSize = 16f })
        if (sub.isNotBlank()) col.addView(TextView(ctx).apply { this.text = sub; setTextColor(ctx.getColor(R.color.muted)); textSize = 13f })
        l.addView(col, LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginEnd = ctx.dp(10) })
        l.addView(end, if (endDp > 0) LinearLayout.LayoutParams(ctx.dp(endDp), ctx.dp(endDp)) else LinearLayout.LayoutParams(WRAP, WRAP))
        body.addView(l, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = ctx.dp(8) })
        return l
    }

    private fun tint(c: Int) = android.content.res.ColorStateList.valueOf(c)

    companion object {
        private const val WHITE = -1
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

        /** Hỏi lại trước khi dừng dẫn đường (Trang chủ và màn dẫn đường dùng chung). */
        fun confirmStop(ctx: Context, onStop: () -> Unit) =
            Sheet(ctx, "Dừng chỉ dẫn?", "Tuyến đường và chỉ dẫn trên band sẽ được xoá.", R.drawable.ic_stop, R.color.red)
                .secondary("Tiếp tục đi").danger("Dừng", f = onStop).show()
    }
}
