package app.bandmap.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings as SysSettings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import app.bandmap.R
import app.bandmap.miwear.RpkInstaller
import com.google.android.material.card.MaterialCardView
import com.google.android.material.progressindicator.CircularProgressIndicator

fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

/** Mảnh giao diện dùng chung để mọi màn cùng một kiểu: icon tròn, nhãn nhóm, thẻ, trạng thái trống / đang tải, thông báo nhanh, hiệu ứng. */
object Kit {
    private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    fun activity(c: Context): Activity? { var x: Context? = c; while (x is ContextWrapper) { if (x is Activity) return x; x = x.baseContext }; return null }

    /** Icon trắng trong vòng tròn màu. */
    fun iconCircle(ctx: Context, icon: Int, color: Int, sizeDp: Int = 40) = ImageView(ctx).apply { circle(this, icon, color); val p = ctx.dp(sizeDp * 23 / 100); setPadding(p, p, p, p) }
    fun circle(iv: ImageView, icon: Int, color: Int) {
        iv.setImageResource(icon); iv.imageTintList = ColorStateList.valueOf(-1)
        iv.background = iv.context.getDrawable(R.drawable.circle)!!.mutate().also { DrawableCompat.setTint(it, iv.context.getColor(color)) }
    }

    fun section(ctx: Context, t: String) = TextView(ctx).apply { text = t; setTextColor(ctx.getColor(R.color.muted)); textSize = 14f; setPadding(ctx.dp(8), ctx.dp(6), 0, ctx.dp(10)) }

    /** Thẻ bo góc chứa một nhóm dòng, thêm vào [parent]. */
    fun group(parent: LinearLayout, gapDp: Int = 20): Group {
        val ctx = parent.context
        val c = MaterialCardView(ctx).apply { radius = ctx.dp(22).toFloat(); setCardBackgroundColor(ctx.getColor(R.color.card)); cardElevation = 0f; strokeWidth = 0 }
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(0, ctx.dp(4), 0, ctx.dp(4)) }
        c.addView(col); parent.addView(c, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = ctx.dp(gapDp) })
        return Group(col, big = true)
    }

    /** Trạng thái trống / lỗi: icon lớn mờ, tiêu đề, giải thích, nút thử lại (tuỳ chọn). */
    fun empty(ctx: Context, icon: Int, title: String, sub: String = "", action: String = "", onAction: () -> Unit = {}): View = column(ctx).apply {
        addView(ImageView(ctx).apply { setImageResource(icon); imageTintList = ColorStateList.valueOf(ctx.getColor(R.color.muted)); setBackgroundResource(R.drawable.circle); backgroundTintList = ColorStateList.valueOf(ctx.getColor(R.color.card)); val p = ctx.dp(18); setPadding(p, p, p, p) }, LinearLayout.LayoutParams(ctx.dp(68), ctx.dp(68)))
        addView(TextView(ctx).apply { text = title; setTextColor(-1); textSize = 17f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER }, lp(ctx, 14))
        if (sub.isNotBlank()) addView(TextView(ctx).apply { text = sub; setTextColor(ctx.getColor(R.color.muted)); textSize = 14f; gravity = Gravity.CENTER; setLineSpacing(ctx.dp(2).toFloat(), 1f) }, lp(ctx, 6))
        if (action.isNotBlank()) addView(TextView(ctx).apply { text = action; setTextColor(-1); textSize = 15f; gravity = Gravity.CENTER; setBackgroundResource(R.drawable.bg_secondary); setPadding(ctx.dp(24), 0, ctx.dp(24), 0); setOnClickListener { onAction() } }, LinearLayout.LayoutParams(WRAP, ctx.dp(44)).apply { topMargin = ctx.dp(18) })
        fadeIn(this)
    }

    fun loading(ctx: Context, text: String): View = column(ctx).apply {
        addView(CircularProgressIndicator(ctx).apply { isIndeterminate = true; indicatorSize = ctx.dp(40); trackThickness = ctx.dp(4); setIndicatorColor(ctx.getColor(R.color.accent)) })
        addView(TextView(ctx).apply { this.text = text; setTextColor(ctx.getColor(R.color.muted)); textSize = 15f; gravity = Gravity.CENTER }, lp(ctx, 14))
        fadeIn(this)
    }

    private fun column(ctx: Context) = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(ctx.dp(24), ctx.dp(40), ctx.dp(24), ctx.dp(28)) }
    private fun lp(ctx: Context, top: Int) = LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = ctx.dp(top) }

    // ---- hiệu ứng ----
    fun tick(v: View) { v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
    fun fadeIn(v: View) { v.alpha = 0f; v.animate().alpha(1f).setDuration(180).start() }
    /** Hiện bằng cách trượt lên nhẹ. */
    fun slideIn(v: View, fromDp: Int = 48) {
        v.animate().cancel()
        if (v.visibility != View.VISIBLE) { v.alpha = 0f; v.translationY = v.context.dp(fromDp).toFloat(); v.visibility = View.VISIBLE }
        v.animate().alpha(1f).translationY(0f).setDuration(240).setInterpolator(DecelerateInterpolator(1.6f)).withEndAction(null).start()
    }
    fun slideOut(v: View, toDp: Int = 48) {
        v.animate().cancel()
        if (v.visibility != View.VISIBLE) return
        v.animate().alpha(0f).translationY(v.context.dp(toDp).toFloat()).setDuration(170).withEndAction { v.visibility = View.GONE }.start()
    }

    /** Thông báo nhanh dạng viên thuốc có icon, thay cho Toast / Snackbar. */
    fun toast(ctx: Context, text: String, icon: Int = R.drawable.ic_check, color: Int = R.color.green) {
        val act = activity(ctx) ?: return
        if (act.isFinishing || act.isDestroyed) return
        val host = act.findViewById<FrameLayout>(android.R.id.content) ?: return
        host.findViewWithTag<View>(TOAST)?.let { host.removeView(it) }
        val v = LinearLayout(act).apply { tag = TOAST; orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setBackgroundResource(R.drawable.bg_toast); setPadding(ctx.dp(12), ctx.dp(10), ctx.dp(18), ctx.dp(10)); elevation = ctx.dp(8).toFloat() }
        v.addView(iconCircle(act, icon, color, 26), LinearLayout.LayoutParams(ctx.dp(26), ctx.dp(26)))
        v.addView(TextView(act).apply { this.text = text; setTextColor(-1); textSize = 14f; maxLines = 3; setPadding(ctx.dp(10), 0, 0, 0) })
        val bottom = ViewCompat.getRootWindowInsets(host)?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())?.bottom ?: 0
        host.addView(v, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = bottom + ctx.dp(84); marginStart = ctx.dp(24); marginEnd = ctx.dp(24) })
        v.alpha = 0f; v.translationY = ctx.dp(24).toFloat()
        v.animate().alpha(1f).translationY(0f).setDuration(220).setInterpolator(DecelerateInterpolator()).start()
        v.announceForAccessibility(text)
        v.postDelayed({ v.animate().alpha(0f).translationY(ctx.dp(24).toFloat()).setDuration(200).withEndAction { (v.parent as? ViewGroup)?.removeView(v) }.start() }, 2600L + text.length * 20L)
    }
    fun error(ctx: Context, text: String) = toast(ctx, text, R.drawable.ic_warning, R.color.orange)
    private const val TOAST = "bandmap-toast"

    fun openMiFitness(ctx: Context) = openApp(ctx, "com.xiaomi.wearable", "Chưa cài Mi Fitness")
    fun openGoogleMaps(ctx: Context) = openApp(ctx, "com.google.android.apps.maps", "Chưa cài Google Maps")
    private fun openApp(ctx: Context, pkg: String, missing: String) {
        val i = ctx.packageManager.getLaunchIntentForPackage(pkg) ?: return error(ctx, missing)
        runCatching { ctx.startActivity(i) }.onFailure { error(ctx, missing) }
    }
}

/** Tiêu đề màn danh sách; màn con có nút lùi. */
fun Fragment.header(v: View, title: String, back: Boolean) {
    v.findViewById<TextView>(R.id.heading).text = title
    v.findViewById<View>(R.id.back).apply { visibility = if (back) View.VISIBLE else View.GONE; setOnClickListener { parentFragmentManager.popBackStack() } }
}

/** Bộ chọn Chữ | Bản đồ: con trượt luôn đúng bề rộng kể cả khi khung chứa đang ẩn lúc tạo màn. */
class Segment(private val seg: View, private val thumb: View, left: TextView, right: TextView, private var onRight: Boolean, private val onPick: (Boolean) -> Unit) {
    private val labels = listOf(left, right)
    init {
        seg.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ -> if (r - l != or - ol) seg.post { place(false) } }
        seg.post { place(false) }
        left.setOnClickListener { pick(false) }; right.setOnClickListener { pick(true) }
    }
    private fun pick(r: Boolean) { if (r != onRight) { Kit.tick(seg); set(r); onPick(r) } }
    fun set(r: Boolean) { if (r != onRight) { onRight = r; place(true) } }
    private fun place(anim: Boolean) {
        labels.forEachIndexed { i, t -> val on = (i == 1) == onRight; t.setTextColor(if (on) -1 else t.context.getColor(R.color.muted)); t.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT; t.isSelected = on }
        val half = seg.width / 2; if (half == 0) return
        if (thumb.layoutParams.width != half) { thumb.layoutParams = thumb.layoutParams.apply { width = half } }
        val x = if (onRight) half.toFloat() else 0f
        if (anim) thumb.animate().translationX(x).setDuration(220).setInterpolator(DecelerateInterpolator()).start() else { thumb.animate().cancel(); thumb.translationX = x }
    }
}

/** Trạng thái quyền / cài đặt hệ thống và lối mở nhanh, dùng chung cho Trang chủ và Cài đặt. */
object Sys {
    private fun pkg(c: Context) = Uri.parse("package:${c.packageName}")
    private fun go(c: Context, i: Intent, fallback: Intent? = null) {
        runCatching { c.startActivity(i) }.onFailure { if (fallback != null) go(c, fallback) else Kit.error(c, "Máy này không có màn cài đặt đó") }
    }
    fun notifOk(c: Context) = SysSettings.Secure.getString(c.contentResolver, "enabled_notification_listeners")?.contains(c.packageName) == true
    fun locOk(c: Context) = c.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
    fun battOk(c: Context) = c.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(c.packageName)
    fun autostartOk(c: Context) = c.getSharedPreferences("nav", 0).getBoolean("autostartOk", false)

    fun appInfo(c: Context) = go(c, Intent(SysSettings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg(c)))
    fun notif(c: Context) = go(c, Intent(SysSettings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    fun bluetooth(c: Context) = go(c, Intent(SysSettings.ACTION_BLUETOOTH_SETTINGS))
    fun autostart(c: Context) = go(c, Intent("miui.intent.action.OP_AUTO_START").addCategory(Intent.CATEGORY_DEFAULT), Intent(SysSettings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg(c)))
    /** Đã bỏ tối ưu rồi thì mở danh sách hệ thống để xem / đổi lại. */
    fun battery(c: Context) = if (battOk(c)) go(c, Intent(SysSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        else go(c, Intent(SysSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg(c)), Intent(SysSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    /** Xin quyền vị trí; hệ thống không hỏi nữa (đã từ chối hẳn) thì mở Thông tin ứng dụng. */
    fun location(f: Fragment) {
        val c = f.requireContext(); val p = c.getSharedPreferences("nav", 0); val perm = android.Manifest.permission.ACCESS_FINE_LOCATION
        if (locOk(c) || (p.getBoolean("askedLoc", false) && !f.shouldShowRequestPermissionRationale(perm))) return appInfo(c)
        p.edit().putBoolean("askedLoc", true).apply(); f.requestPermissions(arrayOf(perm), 1)
    }
}

/** App BandMap phía band: bản đóng gói trong APK so với bản đã cài (ghi nhận lần cài / liệt kê gần nhất, "v0.9.3" hoặc "v18"). */
object BandApp {
    const val PKG = "app.bandmap"
    class Bundled(val code: Int, val name: String)
    private var cache: Bundled? = null
    fun bundled(c: Context): Bundled? = cache ?: runCatching { RpkInstaller.parse(c.assets.open("bandmap.rpk").use { it.readBytes() }).let { Bundled(it.versionCode, "v" + (it.versionName ?: it.versionCode)) } }.getOrNull()?.also { cache = it }
    private fun raw(c: Context) = c.getSharedPreferences("nav", 0).getString("installedRpk", null)
    private fun current(c: Context) = bundled(c)?.let { b -> raw(c).let { it == b.name || it == "v${b.code}" } } == true
    /** Tên bản đã cài để hiển thị; null = chưa biết. */
    fun installed(c: Context): String? = if (current(c)) bundled(c)!!.name else raw(c)
    fun updatable(c: Context) = raw(c) != null && bundled(c) != null && !current(c)
    fun setInstalled(c: Context, v: String?) = c.getSharedPreferences("nav", 0).edit().apply { if (v == null) remove("installedRpk") else putString("installedRpk", v) }.apply()
    fun status(c: Context): String = when { raw(c) == null -> "Chưa cài lên band"; updatable(c) -> "Có bản mới ${bundled(c)!!.name}"; else -> "BandMap ${installed(c)} trên band" }
}
