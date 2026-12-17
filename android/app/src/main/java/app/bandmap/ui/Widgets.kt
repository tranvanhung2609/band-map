package app.bandmap.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.graphics.drawable.DrawableCompat
import app.bandmap.R
import com.google.android.material.materialswitch.MaterialSwitch

/** Ô vuông (icon tròn màu, tiêu đề, phụ đề) cạnh hình band. */
class Tile(root: View, icon: Int, color: Int, title: String, subtitle: String = "", onClick: (() -> Unit)? = null) {
    private val t = root.findViewById<TextView>(R.id.title)
    private val s = root.findViewById<TextView>(R.id.subtitle)
    init {
        t.text = title; s.text = subtitle
        val iv = root.findViewById<ImageView>(R.id.icon); iv.setImageResource(icon)
        iv.background = DrawableCompat.wrap(iv.background.mutate()).also { DrawableCompat.setTint(it, root.context.getColor(color)) }
        if (onClick != null) root.setOnClickListener { onClick() } else { root.isClickable = false; root.findViewById<View>(R.id.chevron).visibility = View.INVISIBLE }
    }
    fun set(title: String? = null, subtitle: String? = null, color: Int = R.color.muted) { title?.let { t.text = it }; subtitle?.let { s.text = it; s.setTextColor(s.context.getColor(color)) } }
}

/** Nhóm dòng trong một thẻ (icon xanh + chữ + giá trị/mũi tên/công tắc), kẻ mảnh giữa các dòng. */
class Group(private val parent: ViewGroup, private val big: Boolean = false) {
    fun item(icon: Int, title: String, value: String = "", color: Int = 0, onClick: (() -> Unit)? = null): GroupItem {
        if (parent.childCount > 0) parent.addView(View(parent.context).apply {
            setBackgroundColor(0x1AFFFFFF); layoutParams = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { marginStart = dp(if (big) 68 else 52); marginEnd = dp(16) }
        })
        val v = LayoutInflater.from(parent.context).inflate(R.layout.group_item, parent, false)
        val iv = v.findViewById<ImageView>(R.id.icon); iv.setImageResource(icon)
        if (big) {   // icon tròn màu 40 dp, chữ 16 sp (nhóm Cài đặt)
            iv.layoutParams = iv.layoutParams.apply { width = dp(40); height = dp(40) }; iv.setPadding(dp(9), dp(9), dp(9), dp(9))
            iv.background = parent.context.getDrawable(R.drawable.circle)?.mutate()?.also { DrawableCompat.setTint(it, parent.context.getColor(if (color != 0) color else R.color.accent)) }
            iv.imageTintList = android.content.res.ColorStateList.valueOf(0xFFFFFFFF.toInt())
            v.findViewById<TextView>(R.id.title).textSize = 16f
            v.setPadding(dp(14), dp(14), dp(12), dp(14))
        }
        v.findViewById<TextView>(R.id.title).text = title
        parent.addView(v)
        return GroupItem(v).also { it.value(value); if (onClick != null) v.setOnClickListener { onClick() } else { v.isClickable = false; it.chevron.visibility = View.GONE } }
    }
    private fun dp(v: Int) = (v * parent.resources.displayMetrics.density).toInt()
}

class GroupItem(val view: View) {
    private val value = view.findViewById<TextView>(R.id.value)
    val chevron: ImageView = view.findViewById(R.id.chevron)
    val toggle: MaterialSwitch = view.findViewById(R.id.toggle)
    fun value(s: String, color: Int = R.color.muted) { value.setTextColor(value.context.getColor(color)); value.text = s; value.visibility = if (s.isBlank()) View.GONE else View.VISIBLE }
    fun asSwitch(checked: Boolean, onChange: (Boolean) -> Unit): GroupItem {
        chevron.visibility = View.GONE; toggle.visibility = View.VISIBLE; toggle.isChecked = checked
        toggle.setOnCheckedChangeListener { _, v -> onChange(v) }
        view.setOnClickListener { toggle.toggle() }; view.isClickable = true
        return this
    }
}


/** Ô tốc độ: số to đậm, "km/h" nhỏ ở dưới (-1 = "--"). */
fun speedText(v: Int): CharSequence {
    val n = if (v < 0) "--" else v.toString()
    val sp = android.text.SpannableString("$n\nkm/h")
    sp.setSpan(android.text.style.RelativeSizeSpan(2.1f), 0, n.length, 0)
    sp.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, n.length, 0)
    return sp
}
