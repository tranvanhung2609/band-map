package app.bandmap.ui

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import app.bandmap.R
import app.bandmap.nav.NavService
import app.bandmap.nav.Settings

/** Trang chủ: trạng thái, xem trước band, ô Tuỳ chỉnh giao diện / Band, Google Maps, dịch vụ, quyền, "Chạy ổn định". */
class HomeFragment : Fragment(R.layout.fragment_home), app.bandmap.MainActivity.Refreshable {
    private lateinit var preview: BandPreviewView
    private lateinit var pill: View
    private lateinit var nowText: TextView
    private lateinit var segment: Segment
    private var livePulse: android.animation.ObjectAnimator? = null
    private lateinit var hereText: TextView
    private lateinit var tileBand: Tile
    private lateinit var tileNotif: Tile
    private lateinit var stableSub: TextView
    private lateinit var battVal: TextView
    private lateinit var autoVal: TextView
    private lateinit var notifVal: TextView
    private lateinit var locVal: TextView
    private val receiver = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { refresh() } }
    private var mapKey = ""

    override fun onViewCreated(v: View, s: Bundle?) {
        val ctx = requireContext()
        preview = v.findViewById(R.id.preview); pill = v.findViewById(R.id.status_pill); nowText = v.findViewById(R.id.now_text);
        Tile(v.findViewById(R.id.tile_ui), R.drawable.ic_palette, R.color.orange, "Tuỳ chỉnh giao diện") {
            (requireActivity() as app.bandmap.MainActivity).push(UiSettingsFragment())
        }
        tileBand = Tile(v.findViewById(R.id.tile_band), R.drawable.ic_apps, R.color.purple, "Ứng dụng trên band", "—") {
            (requireActivity() as app.bandmap.MainActivity).push(AppsFragment())
        }
        Tile(v.findViewById(R.id.tile_service), R.drawable.ic_phone, R.color.green, "Cuộc gọi và tin nhắn", "") { (requireActivity() as app.bandmap.MainActivity).push(CallsFragment()) }
        tileNotif = Tile(v.findViewById(R.id.tile_notif), R.drawable.ic_map, R.color.accent, "Điều hướng dạng chữ bằng Google Maps", "") { googleMapsDialog() }
        v.findViewById<View>(R.id.open_maps).setOnClickListener { startActivity(Intent(ctx, DestinationActivity::class.java)) }
        // ---- trạng thái đang dẫn đường (khi đã chọn điểm đến) ----
        val st = Settings(ctx)
        segment = Segment(v.findViewById(R.id.seg), v.findViewById(R.id.seg_thumb), v.findViewById(R.id.seg_text), v.findViewById(R.id.seg_map), st.mode == "map") { st.mode = if (it) "map" else "text"; refresh() }
        pill.setOnClickListener { if (!Sys.locOk(ctx)) Sys.location(this) else (requireActivity() as app.bandmap.MainActivity).selectTab(app.bandmap.MainActivity.TAB_CONNECT) }
        v.findViewById<View>(R.id.stop_nav).setOnClickListener {
            Sheet.confirmStop(ctx) { ctx.startService(Intent(ctx, NavService::class.java).putExtra("stopNav", true).putExtra("clearDest", true)); v.postDelayed({ refresh() }, 400) }
        }
        v.findViewById<View>(R.id.open_nav).setOnClickListener { if (NavService.state.internal) startActivity(Intent(ctx, NavActivity::class.java)) else Kit.openGoogleMaps(ctx) }
        v.findViewById<GlMap>(R.id.route_map).interactive = false
        hereText = v.findViewById(R.id.here_text)
        locate()
        // Chạy ổn định: mô tả, Bỏ qua tối ưu pin, Tự khởi chạy (xác nhận tay), Truy cập thông báo, Quyền vị trí
        stableSub = v.findViewById(R.id.stable_sub)
        val body = v.findViewById<LinearLayout>(R.id.stable_body)
        buildStable(body)
        v.findViewById<View>(R.id.stable_head).setOnClickListener {
            val open = body.visibility != View.VISIBLE
            android.transition.TransitionManager.beginDelayedTransition(v.findViewById(R.id.idle_root), android.transition.AutoTransition().setDuration(200).excludeTarget(GlMap::class.java, true))
            body.visibility = if (open) View.VISIBLE else View.GONE
            v.findViewById<View>(R.id.stable_arrow).animate().rotation(if (open) 180f else 0f).setDuration(200).start()
        }
    }

    /** Vị trí gần nhất (mọi provider) → địa chỉ ngắn (Nominatim) ở thread nền; cache theo toạ độ làm tròn ~100 m. */
    private fun locate() {
        val ctx = context ?: return
        if (ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) { hereText.text = "chưa cấp quyền vị trí"; return }
        val lm = ctx.getSystemService(android.location.LocationManager::class.java)
        val loc = runCatching { lm.allProviders.mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time } }.getOrNull()
        if (loc == null) { hereText.text = "chưa có vị trí, hãy bật GPS"; return }
        val key = "%.3f,%.3f".format(loc.latitude, loc.longitude)
        val prefs = ctx.getSharedPreferences("nav", 0)
        prefs.getString("addr:$key", null)?.let { hereText.text = it; return }
        hereText.text = "%.5f, %.5f".format(loc.latitude, loc.longitude)
        Thread {
            val a = runCatching { app.bandmap.nav.Geo.reverse(loc.latitude, loc.longitude) }.getOrNull() ?: return@Thread
            prefs.edit().putString("addr:$key", a).apply()
            hereText.post { if (isAdded) hereText.text = a }
        }.start()
    }

    private fun renderNav(st: app.bandmap.nav.NavState) {
        val v = view ?: return; val ctx = requireContext()
        // theo Google Maps: không có tuyến để vẽ, band chỉ dạng chữ → ẩn thẻ bản đồ và công tắc Chữ/Bản đồ, chỉ còn thẻ LIVE
        val gm = !st.internal
        v.findViewById<View>(R.id.route_card).visibility = if (gm) View.GONE else View.VISIBLE
        v.findViewById<View>(R.id.seg_row).visibility = if (gm) View.GONE else View.VISIBLE
        v.findViewById<View>(R.id.maps_note).visibility = if (gm) View.VISIBLE else View.GONE
        v.findViewById<TextView>(R.id.dest_name).text = st.destName.ifBlank { "Theo Google Maps" } + (NavService.routeInfo.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")
        v.findViewById<TextView>(R.id.route_src).text = if (st.internal) "BandMap" else "Google Maps"
        v.findViewById<TextView>(R.id.speed_box).text = speedText(if (st.speed >= 0) st.speed else -1)
        v.findViewById<TextView>(R.id.lim_sign).apply { visibility = if (st.lim > 0) View.VISIBLE else View.GONE; text = st.lim.toString() }
        // dòng phụ: bước kế (trong app) hoặc tên đường (Google Maps tách "Rẽ phải" / "Đ. A1")
        v.findViewById<TextView>(R.id.next_text).apply {
            // như band: tên đường (nếu khác chỉ dẫn) rồi bước kế
            val street = st.street.takeIf { it.isNotBlank() && it != st.ins } ?: ""
            val next = if (st.nextIns.isNotBlank()) "Sau đó: ${st.nextIns} · ${st.nextDist}" else ""
            val t = listOf(street, next).filter { it.isNotBlank() }.joinToString("\n")
            visibility = if (t.isNotBlank()) View.VISIBLE else View.GONE; text = t
            textSize = 16f; setTextColor(if (street.isNotBlank()) 0xFFFFFFFF.toInt() else ctx.getColor(R.color.muted))
        }
        v.findViewById<TextView>(R.id.big_dist).apply { text = st.dist; visibility = if (st.dist.isBlank()) View.GONE else View.VISIBLE }
        v.findViewById<TextView>(R.id.big_ins).text = if (st.arrived) "Đã đến nơi" else st.ins.ifBlank { if (st.navigating) "Đang định vị…" else "Sẵn sàng dẫn đường" }
        v.findViewById<TextView>(R.id.big_eta).text = st.eta   // cùng dòng với band: "3' · 1,1 km · 07:45"
        v.findViewById<TextView>(R.id.synced).text = if (NavService.sigMismatch) "Band không nhận: cài lại app lên band ở tab Kết nối" else if (NavService.bandReady) "Đã đồng bộ với band" else "Đang nối Mi Fitness…"
        if (livePulse == null) livePulse = android.animation.ObjectAnimator.ofFloat(v.findViewById<View>(R.id.live_dot), "alpha", 1f, 0.2f).apply { duration = 800; repeatCount = -1; repeatMode = android.animation.ValueAnimator.REVERSE; start() }
        val arrow = v.findViewById<android.widget.ImageView>(R.id.big_arrow)
        val icon = st.icon
        if (st.internal) { arrow.imageTintList = null; arrow.setImageBitmap(app.bandmap.nav.TurnArrow.bitmap(st.turnIcon.ifBlank { "straight" }, 360, ctx.getColor(R.color.accent))) }
        else if (icon != null) runCatching { val d = android.util.Base64.decode(icon, android.util.Base64.DEFAULT); android.graphics.BitmapFactory.decodeByteArray(d, 0, d.size) }.getOrNull()?.let { bmp ->
            // icon trắng trên nền đen → tô xanh (độ sáng làm alpha)
            val w = bmp.width; val h = bmp.height; val px = IntArray(w * h); bmp.getPixels(px, 0, w, 0, 0, w, h)
            for (i in px.indices) { val l = px[i] and 255; px[i] = (l shl 24) or 0xFFFFFF }
            arrow.setImageBitmap(android.graphics.Bitmap.createBitmap(px, w, h, android.graphics.Bitmap.Config.ARGB_8888)); arrow.imageTintList = android.content.res.ColorStateList.valueOf(ctx.getColor(R.color.accent))
        } else { arrow.setImageResource(R.drawable.ic_navigate); arrow.imageTintList = android.content.res.ColorStateList.valueOf(ctx.getColor(R.color.accent)) }
        if (gm) return
        // bản đồ tuyến (MapLibre, không tương tác) — cùng kiểu với màn chọn điểm và band
        val gl = v.findViewById<GlMap>(R.id.route_map)
        val here = NavService.lastLatLon
        if (here != null) gl.setUser(here[0], here[1], if (st.internal && st.lat != 0.0) st.bearing else null)
        val key = "%d,%s".format(NavService.routePts?.size ?: 0, NavService.destLatLon?.contentToString())
        if (key != mapKey) {
            mapKey = key
            gl.routes = NavService.routePts?.let { listOf(Triple(it, 0, true)) } ?: emptyList(); gl.dest = NavService.destLatLon
            val pts = (NavService.routePts ?: emptyList()) + listOfNotNull(here, NavService.destLatLon)
            if (pts.size >= 2) gl.fit(pts, dp(24)) else if (here != null) { gl.lat = here[0]; gl.lon = here[1]; gl.zoom = 15f; gl.jump() }
        }
    }

    /** Khối "Chạy ổn định": tiêu đề + trạng thái phải, giải thích, nút xám / nút xanh. */
    private fun buildStable(body: LinearLayout) {
        val ctx = requireContext()
        fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
        fun text(t: String, size: Float = 15f, color: Int = R.color.muted, bold: Boolean = false) = TextView(ctx).apply { this.text = t; textSize = size; setTextColor(ctx.getColor(color)); if (bold) typeface = android.graphics.Typeface.DEFAULT_BOLD; setPadding(dp(16), dp(6), dp(16), dp(6)) }
        fun divider() = View(ctx).apply { setBackgroundColor(0x22FFFFFF); layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1).apply { setMargins(dp(16), dp(10), dp(16), dp(10)) } }
        fun button(t: String, primary: Boolean, onClick: () -> Unit) = TextView(ctx).apply {
            text = t; textSize = 16f; setTextColor(0xFFFFFFFF.toInt()); gravity = android.view.Gravity.CENTER; if (primary) typeface = android.graphics.Typeface.DEFAULT_BOLD
            background = ctx.getDrawable(if (primary) R.drawable.bg_primary else R.drawable.bg_secondary); setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52)).apply { setMargins(dp(16), dp(6), dp(16), dp(6)) }
        }
        fun section(title: String, onClick: (() -> Unit)? = null): TextView {
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; minimumHeight = dp(44); setPadding(dp(16), dp(4), dp(16), dp(4)); if (onClick != null) setBackgroundResource(android.util.TypedValue().also { ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }.resourceId); if (onClick != null) setOnClickListener { onClick() } }
            row.addView(TextView(ctx).apply { text = title; textSize = 17f; setTextColor(0xFFFFFFFF.toInt()) }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val value = TextView(ctx).apply { textSize = 15f; setTextColor(ctx.getColor(R.color.muted)) }
            row.addView(value); body.addView(row); return value
        }
        body.addView(text("Những cài đặt này giúp điện thoại giữ kết nối với band khi màn hình tắt. Đây là khuyến nghị, không khoá điều hướng.", 15f))
        battVal = section("Bỏ qua tối ưu pin") { Sys.battery(ctx) }
        body.addView(divider())
        autoVal = section("Tự khởi chạy")
        body.addView(text("Android không cho ứng dụng đọc trạng thái này. Hãy bật Tự khởi chạy, Khởi chạy liên kết và Chạy nền cho BandMap, rồi xác nhận bên dưới.", 14f))
        body.addView(button("Mở cài đặt tự khởi chạy", false) { Sys.autostart(ctx) })
        body.addView(button("Tôi đã bật đủ 3 mục", true) { ctx.getSharedPreferences("nav", 0).edit().putBoolean("autostartOk", true).apply(); refresh(); Kit.toast(ctx, "Đã ghi nhận") })
        body.addView(divider())
        notifVal = section("Truy cập thông báo") { Sys.notif(ctx) }
        body.addView(text("Dùng khi dẫn đường bằng Google Maps: BandMap chỉ đọc thông báo dẫn đường để dựng chỉ dẫn gửi lên band, nội dung không rời khỏi điện thoại. Dẫn đường trong BandMap không cần quyền này.", 14f))
        body.addView(button("Mở quyền truy cập thông báo", false) { Sys.notif(ctx) })
        body.addView(divider())
        locVal = section("Quyền vị trí") { Sys.location(this) }
        body.addView(text("Cần để dẫn đường trong BandMap, tốc độ và giới hạn tốc độ.", 14f))
        body.addView(View(ctx).apply { layoutParams = LinearLayout.LayoutParams(1, dp(8)) })
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun gl(): GlMap? = view?.findViewById(R.id.route_map)
    override fun onStart() { super.onStart(); gl()?.onStart() }
    override fun onStop() { gl()?.onStop(); super.onStop() }
    override fun onDestroyView() { livePulse?.cancel(); livePulse = null; gl()?.onDestroy(); super.onDestroyView() }
    override fun onLowMemory() { super.onLowMemory(); gl()?.onLowMemory() }

    /** Liên kết Google Maps: cần quyền đọc thông báo; khi bật, dẫn đường trong Google Maps tự chuyển lên band (dịch vụ tự bật). */
    private fun googleMapsDialog() {
        val ctx = requireContext(); val st = Settings(ctx)
        if (!Sys.notifOk(ctx)) {
            Sheet(ctx, "Theo Google Maps", "Khi bạn dẫn đường trong Google Maps, BandMap đọc thông báo chỉ dẫn rồi gửi lên band. Cần cấp quyền Truy cập thông báo; nội dung không rời khỏi điện thoại.", R.drawable.ic_map)
                .secondary("Để sau").primary("Cấp quyền") { Sys.notif(ctx) }.show()
            return
        }
        val sheet = Sheet(ctx, "Điều hướng dạng chữ bằng Google Maps", "Bấm Bắt đầu trong Google Maps, chỉ dẫn từng chặng sẽ hiện trên band dạng chữ (mũi tên, chỉ dẫn, tốc độ, giờ đến). Muốn xem bản đồ trên band, hãy chọn điểm đến trong BandMap.", R.drawable.ic_map)
            .toggle(R.drawable.ic_auto, R.color.green, "Tự chuyển lên band", "Bật dịch vụ khi Google Maps dẫn đường", st.autoStart) { st.autoStart = it; refresh() }
            .action(R.drawable.ic_bell, R.color.red, "Quyền truy cập thông báo", value = "Đã cấp", valueColor = R.color.green) { Sys.notif(ctx) }
        // HyperOS chỉ gắn dịch vụ đọc thông báo khi app được "Tự khởi chạy"; chưa gắn thì Google Maps không tới band được
        if (!app.bandmap.nav.MapsNotificationListener.bound) sheet.action(R.drawable.ic_auto, R.color.red, "Chưa gắn được dịch vụ đọc thông báo", "Bật Tự khởi chạy cho BandMap rồi tắt/bật lại quyền thông báo", value = "Sửa", valueColor = R.color.red) { Sys.autostart(ctx) }
        sheet.secondary("Đóng").primary("Mở Google Maps") { Kit.openGoogleMaps(ctx) }.show()
    }

    override fun onResume() {
        super.onResume(); gl()?.onResume()
        requireContext().registerReceiver(receiver, IntentFilter(NavService.ACTION_LOG).apply { addAction(NavService.ACTION_STATE) }, if (Build.VERSION.SDK_INT >= 33) Context.RECEIVER_NOT_EXPORTED else 0)
        refresh()
    }
    override fun onPause() { gl()?.onPause(); runCatching { requireContext().unregisterReceiver(receiver) }; super.onPause() }
    override fun onRequestPermissionsResult(rc: Int, p: Array<out String>, g: IntArray) = refresh()

    override fun refreshUi() = refresh()

    private fun refresh() {
        val ctx = context ?: return
        val running = NavService.running
        val mapsOk = Sys.notifOk(ctx); val locOk = Sys.locOk(ctx); val battOk = Sys.battOk(ctx)
        val st = NavService.state
        val navMode = running && (st.navigating || st.destName.isNotBlank())
        // đổi giữa màn chờ và màn đang dẫn đường: mờ dần thay vì nhảy
        val navRoot = view?.findViewById<View>(R.id.nav_root); val idleRoot = view?.findViewById<View>(R.id.idle_root)
        if (navRoot != null && idleRoot != null && (navRoot.visibility == View.VISIBLE) != navMode) {
            // thẻ LIVE xếp trên, phần tìm điểm đến / xem trước band / các ô vẫn giữ bên dưới
            navRoot.visibility = if (navMode) View.VISIBLE else View.GONE; idleRoot.visibility = View.VISIBLE
            Kit.fadeIn(if (navMode) navRoot else idleRoot)
        }
        // đang chỉ dẫn dạng chữ: thẻ LIVE đã đủ, bỏ ảnh band; dạng bản đồ: giữ ảnh band để thấy đúng bản đồ band đang hiện
        val bandMap = running && st.navigating && st.internal && Settings(ctx).mode == "map" && NavService.lastFrame != null
        view?.findViewById<View>(R.id.band_block)?.visibility = if (navMode && !bandMap) View.GONE else View.VISIBLE
        if (navMode) renderNav(st)
        view?.findViewById<TextView>(R.id.status_text)?.text = when { !locOk -> "Cần cấp quyền"; running && NavService.sigMismatch -> "Cần cài lại app band"; running && st.navigating -> "Đang dẫn đường"; running && NavService.bandReady -> "Sẵn sàng"; running -> "Đang nối…"; else -> "Chưa nối" }
        view?.findViewById<View>(R.id.status_dot)?.backgroundTintList = android.content.res.ColorStateList.valueOf(ctx.getColor(when { !locOk -> R.color.red; running && NavService.sigMismatch -> R.color.orange; running && st.navigating -> R.color.accent; running && NavService.bandReady -> R.color.green; running -> R.color.orange; else -> R.color.muted }))
        segment.set(Settings(ctx).mode == "map")
        tileBand.set(subtitle = BandApp.status(ctx), color = if (BandApp.installed(ctx) == null || BandApp.updatable(ctx)) R.color.orange else R.color.muted)
        tileNotif.set(subtitle = if (!mapsOk) "Cần quyền đọc thông báo" else if (Settings(ctx).autoStart) "Tự chuyển lên band" else "Đang tắt", color = if (mapsOk) R.color.muted else R.color.orange)
        val autoOk = Sys.autostartOk(ctx)
        fun mark(t: TextView, ok: Boolean, yes: String, no: String) { t.text = if (ok) yes else no; t.setTextColor(ctx.getColor(if (ok) R.color.muted else R.color.orange)) }
        mark(battVal, battOk, "Đã bật", "Chưa bật"); mark(autoVal, autoOk, "Đã xác nhận", "Chưa xác nhận"); mark(notifVal, mapsOk, "Đã cấp", "Chưa cấp"); mark(locVal, locOk, "Đã cấp", "Chưa cấp")
        stableSub.text = if (battOk && locOk && mapsOk && autoOk) "Đã thiết lập" else "Còn ${listOf(battOk, locOk, mapsOk, autoOk).count { !it }} mục cần thiết lập"
        val stt = Settings(ctx)
        preview.settings = stt; preview.mapMode = bandMap; preview.frame = NavService.lastFrame; preview.progress = NavService.progress; preview.state = BandPreviewView.live()
        nowText.text = if (running && st.navigating) listOf(st.dist, st.ins, st.street, st.eta).filter { it.isNotBlank() }.joinToString(" · ") else if (running) "${NavService.IDLE_INS} · ${NavService.IDLE_SUB}" else "Dịch vụ chưa chạy"
    }
}
