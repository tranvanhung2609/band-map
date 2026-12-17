package app.bandmap.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.graphics.drawable.DrawableCompat
import app.bandmap.R
import com.google.android.material.materialswitch.MaterialSwitch

/** Một dòng thẻ (icon tròn màu, tiêu đề, phụ đề). */
class Row(parent: ViewGroup, icon: Int, color: Int, title: String, subtitle: String = "", onClick: (() -> Unit)? = null) {
    val view: View = LayoutInflater.from(parent.context).inflate(R.layout.row_card, parent, false)
    private val sub = view.findViewById<TextView>(R.id.subtitle)
    private val chevron = view.findViewById<ImageView>(R.id.chevron)
    val toggle: MaterialSwitch = view.findViewById(R.id.toggle)

    init {
        view.findViewById<TextView>(R.id.title).text = title
        sub.text = subtitle; sub.visibility = if (subtitle.isBlank()) View.GONE else View.VISIBLE
        val iv = view.findViewById<ImageView>(R.id.icon); iv.setImageResource(icon)
        iv.background = DrawableCompat.wrap(iv.background.mutate()).also { DrawableCompat.setTint(it, parent.context.getColor(color)) }
        if (onClick != null) view.setOnClickListener { onClick() } else { view.isClickable = false; chevron.visibility = View.GONE }
        parent.addView(view)
    }

    fun subtitle(s: String) { sub.text = s; sub.visibility = if (s.isBlank()) View.GONE else View.VISIBLE }

    /** Dòng bật/tắt: ẩn mũi tên, hiện công tắc; bấm cả dòng cũng đổi. */
    fun asSwitch(checked: Boolean, onChange: (Boolean) -> Unit): Row {
        chevron.visibility = View.GONE; toggle.visibility = View.VISIBLE; toggle.isChecked = checked
        toggle.setOnCheckedChangeListener { _, v -> onChange(v) }
        view.setOnClickListener { toggle.toggle() }; view.isClickable = true
        return this
    }
}
