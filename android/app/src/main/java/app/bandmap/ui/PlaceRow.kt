package app.bandmap.ui

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import app.bandmap.R
import app.bandmap.nav.Geo
import org.json.JSONArray

/** Icon + màu theo loại địa điểm ([Geo.kindOf]). */
object PlaceIcon {
    fun of(kind: String): Pair<Int, Int> = when (kind) {
        "fuel" -> R.drawable.ic_fuel to R.color.orange
        "charge" -> R.drawable.ic_bolt to R.color.green
        "swap" -> R.drawable.ic_battery to R.color.teal
        "cafe" -> R.drawable.ic_cafe to R.color.orange
        "food" -> R.drawable.ic_food to R.color.orange
        "health" -> R.drawable.ic_hospital to R.color.red
        "school" -> R.drawable.ic_school to R.color.purple
        "bank" -> R.drawable.ic_bank to R.color.teal
        "bus" -> R.drawable.ic_bus to R.color.accent
        "shop" -> R.drawable.ic_shop to R.color.pink
        "parking" -> R.drawable.ic_car to R.color.accent
        "hotel" -> R.drawable.ic_hotel to R.color.purple
        "park" -> R.drawable.ic_park to R.color.green
        "sight" -> R.drawable.ic_flag to R.color.pink
        "road" -> R.drawable.ic_road to R.color.muted
        else -> R.drawable.ic_place to R.color.accent
    }
}

/** Một dòng địa điểm: icon, tên, địa chỉ, khoảng cách và nút phụ (xoá khỏi gần đây / bỏ lưu). */
fun placeRow(parent: LinearLayout, p: Geo.Place, icon: Pair<Int, Int>, here: DoubleArray?, action: Int = 0, actionColor: Int = R.color.muted, actionLabel: String = "", onAction: () -> Unit = {}, onClick: () -> Unit): View {
    val v = LayoutInflater.from(parent.context).inflate(R.layout.row_place, parent, false)
    Kit.circle(v.findViewById(R.id.icon), icon.first, icon.second)
    v.findViewById<TextView>(R.id.title).text = p.name
    v.findViewById<TextView>(R.id.subtitle).apply { text = p.address; visibility = if (p.address.isBlank()) View.GONE else View.VISIBLE }
    v.findViewById<TextView>(R.id.value).text = here?.let { Geo.fmtDist(Geo.distM(it[0], it[1], p.lat, p.lon)) } ?: ""
    if (action != 0) v.findViewById<ImageView>(R.id.action).apply { visibility = View.VISIBLE; setImageResource(action); imageTintList = android.content.res.ColorStateList.valueOf(context.getColor(actionColor)); contentDescription = actionLabel; setOnClickListener { Kit.tick(it); onAction() } }
    v.setOnClickListener { onClick() }
    parent.addView(v)
    return v
}

/** Danh sách địa điểm lưu trong prefs "nav": "recent" (tự nhớ, tối đa 8) và "fav" (người dùng gắn sao). */
class PlaceStore(ctx: Context, private val key: String, private val max: Int) {
    private val prefs = ctx.getSharedPreferences("nav", 0)
    fun all(): List<Geo.Place> = runCatching { val a = JSONArray(prefs.getString(key, "[]")); (0 until a.length()).map { Geo.Place.from(a.getJSONObject(it)) } }.getOrDefault(emptyList())
    private fun same(a: Geo.Place, b: Geo.Place) = Geo.distM(a.lat, a.lon, b.lat, b.lon) < 5
    fun has(p: Geo.Place) = all().any { same(it, p) }
    fun add(p: Geo.Place) = save(listOf(p) + all().filterNot { same(it, p) })
    fun remove(p: Geo.Place) = save(all().filterNot { same(it, p) })
    private fun save(l: List<Geo.Place>) = prefs.edit().putString(key, JSONArray(l.take(max).map { it.toJson() }).toString()).apply()
}
