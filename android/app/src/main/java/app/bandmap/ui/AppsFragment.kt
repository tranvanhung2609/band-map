package app.bandmap.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.drawable.DrawableCompat
import androidx.fragment.app.Fragment
import app.bandmap.MainActivity
import app.bandmap.R
import app.bandmap.miwear.BandLink
import app.bandmap.miwear.Cmd
import app.bandmap.miwear.MiWearCrypto
import app.bandmap.miwear.MiWearSession
import com.google.android.material.card.MaterialCardView
import org.json.JSONArray
import org.json.JSONObject

/**
 * "Ứng dụng trên band": thẻ mỗi app bên thứ ba trên band với icon, phiên bản và nút xoá, nút "Làm mới".
 * Danh sách lấy qua nối thẳng SPP (20/0), xoá bằng 20/3; kết quả cuối được cache trong prefs để mở lại thấy ngay.
 */
class AppsFragment : Fragment(R.layout.fragment_list), MainActivity.Refreshable {
    private lateinit var list: LinearLayout
    private var busy = false
    private var shown: List<Cmd.RpkInfo> = emptyList()

    override fun onViewCreated(v: View, s: Bundle?) {
        header(v, "Ứng dụng trên band", back = true)
        list = v.findViewById(R.id.list)
        shown = cached(); refresh()
    }

    override fun refreshUi() { shown = cached(); render() }

    private fun prefs(c: Context) = c.getSharedPreferences("nav", 0)
    private fun cached(): List<Cmd.RpkInfo> = runCatching {
        val a = JSONArray(prefs(requireContext()).getString("bandApps", "[]"))
        (0 until a.length()).map { i -> val o = a.getJSONObject(i); Cmd.RpkInfo(o.getString("id"), o.optString("sha").takeIf { it.length % 2 == 0 && it.isNotEmpty() }?.let { MiWearCrypto.unhex(it) }, o.optString("name").ifBlank { null }, o.optInt("v", -1).takeIf { it >= 0 }) }
    }.getOrDefault(emptyList())

    private fun cache(c: Context, l: List<Cmd.RpkInfo>) {
        val a = JSONArray(); l.forEach { a.put(JSONObject().put("id", it.id).put("sha", it.sha?.let { b -> MiWearCrypto.hex(b) } ?: "").put("name", it.name ?: "").put("v", it.version ?: -1)) }
        prefs(c).edit().putString("bandApps", a.toString()).apply()
        val ours = l.firstOrNull { it.id == BandApp.PKG }
        if (ours == null) BandApp.setInstalled(c, null) else ours.version?.let { BandApp.setInstalled(c, "v$it") }
    }

    /** [error] = lỗi lần lấy gần nhất; danh sách cũ (nếu có) vẫn hiện để không mất thông tin. */
    private fun render(error: String? = null) {
        val ctx = context ?: return; if (view == null) return
        while (list.childCount > 1) list.removeViewAt(1)
        shown.forEach { list.addView(card(ctx, it), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ctx.dp(12) }) }
        when {
            busy && shown.isEmpty() -> list.addView(Kit.loading(ctx, "Đang lấy danh sách từ band…"))
            shown.isEmpty() && error != null && !BandSetup.hasKey(ctx) -> list.addView(Kit.empty(ctx, R.drawable.ic_lock, "Cần khoá ghép nối", "Lấy nhật ký Mi Fitness một lần để BandMap nối được tới band.", "Xem cách lấy") { LogGuideSheet.show(ctx) })
            shown.isEmpty() && error != null -> list.addView(Kit.empty(ctx, R.drawable.ic_bluetooth, "Không nối được band", BandSetup.explain(error), "Thử lại") { refresh() })
            shown.isEmpty() -> list.addView(Kit.empty(ctx, R.drawable.ic_apps, "Chưa có ứng dụng nào", "Band chưa cài ứng dụng ngoài.", "Cài BandMap") { BandSetup.install(ctx) })
            else -> {
                val line = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
                line.addView(TextView(ctx).apply { text = if (busy) "Đang cập nhật từ band…" else if (error != null) "Đang hiện danh sách đã lưu. " + BandSetup.explain(error) else "Mi Fitness tự nối lại với band sau khoảng một phút."; setTextColor(ctx.getColor(if (error != null) R.color.orange else R.color.muted)); textSize = 13f; gravity = Gravity.CENTER; setPadding(ctx.dp(12), ctx.dp(6), ctx.dp(12), ctx.dp(12)) })
                if (!busy) line.addView(TextView(ctx).apply { text = "Làm mới"; setTextColor(-1); textSize = 15f; gravity = Gravity.CENTER; setBackgroundResource(R.drawable.bg_secondary); setPadding(ctx.dp(28), 0, ctx.dp(28), 0); setOnClickListener { refresh() } }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, ctx.dp(44)))
                list.addView(line)
            }
        }
    }

    private fun card(ctx: Context, a: Cmd.RpkInfo): View {
        val ours = a.id == BandApp.PKG
        val card = MaterialCardView(ctx).apply { radius = ctx.dp(22).toFloat(); setCardBackgroundColor(ctx.getColor(R.color.card)); cardElevation = 0f; strokeWidth = 0 }
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(ctx.dp(16), ctx.dp(14), ctx.dp(10), ctx.dp(14)) }
        val name = a.name?.ifBlank { null } ?: a.id
        row.addView(appIcon(ctx, a.id, name), LinearLayout.LayoutParams(ctx.dp(44), ctx.dp(44)).apply { marginEnd = ctx.dp(14) })
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(ctx).apply { text = name; setTextColor(-1); textSize = 16f; typeface = Typeface.DEFAULT_BOLD; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
        val b = BandApp.bundled(ctx); val old = ours && b != null && a.version != null && a.version < b.code
        col.addView(TextView(ctx).apply { text = if (a.version != null) "Phiên bản ${a.version}" + (if (old) " · có bản ${b!!.code}" else "") else a.id; setTextColor(ctx.getColor(if (old) R.color.orange else R.color.muted)); textSize = 13f })
        row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (old) row.addView(TextView(ctx).apply { text = "Cập nhật"; setTextColor(-1); textSize = 14f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER; setBackgroundResource(R.drawable.bg_primary); setPadding(ctx.dp(14), 0, ctx.dp(14), 0); setOnClickListener { if (busy) Kit.error(ctx, "Đang nối band, đợi một chút") else BandSetup.install(ctx) } }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, ctx.dp(36)))
        row.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_delete); imageTintList = android.content.res.ColorStateList.valueOf(ctx.getColor(R.color.red)); alpha = if (busy) 0.4f else 1f; contentDescription = "Gỡ $name"
            val o = android.util.TypedValue(); ctx.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, o, true); setBackgroundResource(o.resourceId)
            setPadding(ctx.dp(10), ctx.dp(10), ctx.dp(10), ctx.dp(10)); setOnClickListener { if (busy) Kit.error(ctx, "Đang nối band, đợi một chút") else confirmDelete(a, name) }
        }, LinearLayout.LayoutParams(ctx.dp(44), ctx.dp(44)))
        card.addView(row); return card
    }

    /** App trên band trùng tên gói với app điện thoại (quy ước interconnect) → lấy icon của app đó; không có thì vẽ chữ cái đầu. */
    private fun appIcon(ctx: Context, id: String, name: String): View {
        if (id == BandApp.PKG) return ImageView(ctx).apply { setImageResource(R.drawable.ic_logo) }
        val d: Drawable? = runCatching { ctx.packageManager.getApplicationIcon(id) }.getOrNull()
        if (d != null) return ImageView(ctx).apply { setImageDrawable(d) }
        val colors = intArrayOf(R.color.purple, R.color.orange, R.color.teal, R.color.pink, R.color.green)
        return TextView(ctx).apply {
            text = name.trim().take(1).uppercase(); setTextColor(-1); textSize = 19f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            background = ctx.getDrawable(R.drawable.circle)!!.mutate().also { DrawableCompat.setTint(it, ctx.getColor(colors[Math.floorMod(id.hashCode(), colors.size)])) }
        }
    }

    private fun log(m: String) { Log.i("BandMap", "[apps] $m") }
    private fun requestList(s: MiWearSession, cb: (Result<List<Cmd.RpkInfo>>) -> Unit) =
        s.request(Cmd.rpkList(), 10_000, matcher = { c -> if (c.type == Cmd.TYPE_RPK && c.subtype == Cmd.RPK_LIST) Cmd.parseRpkList(c) else null }, cb = cb)

    private fun refresh() {
        if (busy) return; val ctx = requireContext().applicationContext
        busy = true; render()
        var fail: String? = null
        BandLink.run(ctx, ::log, onEnd = { err -> busy = false; render(err ?: fail) }) { s, done ->
            requestList(s) { r ->
                r.onSuccess { l -> log(l.joinToString("; ")); cache(ctx, l); shown = l }.onFailure { fail = it.message ?: "TIMEOUT" }
                done()
            }
        }
    }

    private fun confirmDelete(a: Cmd.RpkInfo, name: String) {
        Sheet(requireContext(), "Gỡ $name?", if (a.id == BandApp.PKG) "Band sẽ không hiện được chỉ dẫn cho tới khi cài lại ở tab Kết nối." else "Ứng dụng sẽ bị xoá khỏi band. Muốn dùng lại phải cài từ ứng dụng gốc.", R.drawable.ic_delete, R.color.red)
            .secondary("Huỷ").danger("Gỡ") { delete(a, name) }.show()
    }

    private fun delete(a: Cmd.RpkInfo, name: String) {
        if (busy) return; val ctx = requireContext().applicationContext
        busy = true; render()
        var gone = false; var fail: String? = null
        BandLink.run(ctx, ::log, onEnd = { err ->
            busy = false; val e = err ?: fail; render(e)
            context?.let { if (gone) Kit.toast(it, "Đã gỡ $name") else Kit.error(it, if (e != null) "Chưa gỡ được, kiểm tra kết nối band" else "Band chưa gỡ $name, hãy thử lại") }
        }) { s, done ->
            s.send(Cmd.rpkDelete(a.id, a.sha ?: ByteArray(0)))
            Handler(Looper.getMainLooper()).postDelayed({
                requestList(s) { r ->
                    r.onSuccess { l -> cache(ctx, l); shown = l; gone = l.none { it.id == a.id } }.onFailure { fail = it.message ?: "TIMEOUT" }
                    done()
                }
            }, 1500)
        }
    }
}
