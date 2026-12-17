package app.bandmap.ui

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.animation.OvershootInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import app.bandmap.R

/** Thanh tab 3 mục: mục đang chọn có nền viên thuốc + màu nhấn, đổi mục có hiệu ứng nảy nhẹ. */
class TabBar(ctx: Context, attrs: AttributeSet? = null) : LinearLayout(ctx, attrs) {
    data class Tab(val id: Int, val icon: Int, val label: String)
    private val items = mutableListOf<Pair<Tab, LinearLayout>>()
    var selected: Int = -1; private set
    var onSelect: ((Int, Int) -> Unit)? = null   // (id mới, id cũ)

    init { orientation = HORIZONTAL }

    fun setTabs(tabs: List<Tab>) {
        removeAllViews(); items.clear()
        for (t in tabs) {
            val v = LinearLayout(context).apply {
                orientation = VERTICAL; gravity = Gravity.CENTER
                layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { marginStart = dp(3); marginEnd = dp(3) }
                addView(ImageView(context).apply { setImageResource(t.icon) }, LayoutParams(dp(20), dp(20)).apply { gravity = Gravity.CENTER_HORIZONTAL })
                addView(TextView(context).apply { text = t.label; textSize = 10f; gravity = Gravity.CENTER; includeFontPadding = false; maxLines = 1 },
                    LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(2) })
                setOnClickListener { select(t.id) }
            }
            addView(v); items += t to v
        }
        paint()
    }

    /** Sau khi hệ thống dựng lại màn (xoay, đổi cỡ chữ): chỉ tô lại tab, fragment đã được khôi phục. */
    fun restore(id: Int) { selected = id; paint() }

    fun select(id: Int, animate: Boolean = true) {
        if (id == selected) return
        val old = selected; selected = id
        paint()
        if (animate) Kit.tick(this)
        if (animate) items.firstOrNull { it.first.id == id }?.second?.let { v ->
            v.scaleX = 0.9f; v.scaleY = 0.9f
            v.animate().scaleX(1f).scaleY(1f).setDuration(260).setInterpolator(OvershootInterpolator(2.5f)).start()
        }
        onSelect?.invoke(id, old)
    }

    private fun paint() {
        for ((t, v) in items) {
            val on = t.id == selected
            val color = context.getColor(if (on) R.color.accent else R.color.muted)
            v.background = if (on) context.getDrawable(R.drawable.bg_pill) else null
            (v.getChildAt(0) as ImageView).setColorFilter(color)
            (v.getChildAt(1) as TextView).apply { setTextColor(color); typeface = if (on) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT }
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
