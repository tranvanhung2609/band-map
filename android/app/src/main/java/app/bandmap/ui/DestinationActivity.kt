package app.bandmap.ui

import android.content.Intent
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import app.bandmap.R
import app.bandmap.nav.Geo
import app.bandmap.nav.NavService
import app.bandmap.nav.Settings
import java.util.Calendar

/**
 * Chọn điểm đến: bản đồ toàn màn + "Tìm địa điểm" + chip (Trạm xăng / Trạm sạc / Đổi pin);
 * chọn xong → xem trước tuyến (phương tiện, tuyến thay thế, giờ đến) → Bắt đầu
 * = luôn truyền lên Mi Band (NavService dẫn đường nội bộ bằng OSRM) và mở màn NavActivity trên điện thoại.
 */
class DestinationActivity : AppCompatActivity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var map: GlMap
    private lateinit var results: LinearLayout
    private lateinit var hint: TextView
    private lateinit var query: EditText
    private lateinit var resultsPanel: View
    private lateinit var searchPanel: View
    private lateinit var previewPanel: View
    private lateinit var fromTo: View
    private lateinit var speedBox: TextView
    private lateinit var busy: View
    private var here: DoubleArray? = null
    private var pendingSearch: Runnable? = null
    private var place: Geo.Place? = null
    private var profile = "driving"
    private var routes: List<Geo.Route> = emptyList()
    private var sel = 0
    private val modeMin = HashMap<String, String>()
    private var reqId = 0
    private var nearbyPlaces: List<Geo.Place> = emptyList()
    private var searchId = 0
    private val recent by lazy { PlaceStore(this, "recent", 8) }
    private val fav by lazy { PlaceStore(this, "fav", 30) }
    private val lm by lazy { getSystemService(LocationManager::class.java) }
    private val locListener = LocationListener { l -> onLoc(l) }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_destination)
        map = findViewById(R.id.map); results = findViewById(R.id.results); hint = findViewById(R.id.hint); query = findViewById(R.id.query)
        resultsPanel = findViewById(R.id.results_panel); searchPanel = findViewById(R.id.search_panel); previewPanel = findViewById(R.id.preview_panel)
        fromTo = findViewById(R.id.fromto); speedBox = findViewById(R.id.speed_box); busy = findViewById(R.id.busy)
        val back = findViewById<View>(R.id.back); val locate = findViewById<View>(R.id.locate)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { _, ins ->
            val b = ins.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val kb = ins.getInsets(WindowInsetsCompat.Type.ime()).bottom
            (back.layoutParams as android.widget.FrameLayout.LayoutParams).topMargin = dp(12) + b.top
            (fromTo.layoutParams as android.widget.FrameLayout.LayoutParams).topMargin = dp(12) + b.top
            (speedBox.layoutParams as android.widget.FrameLayout.LayoutParams).topMargin = dp(130) + b.top
            (locate.layoutParams as android.widget.FrameLayout.LayoutParams).topMargin = dp(200) + b.top
            searchPanel.setPadding(dp(16), dp(16), dp(16), dp(16) + b.bottom)
            (previewPanel.layoutParams as android.widget.FrameLayout.LayoutParams).bottomMargin = dp(12) + b.bottom
            resultsPanel.setPadding(dp(16), dp(12) + b.top, dp(16), maxOf(b.bottom, kb))
            WindowInsetsCompat.CONSUMED
        }
        back.setOnClickListener { onBack() }
        locate.setOnClickListener { map.zoom = maxOf(map.zoom, 16f); map.follow = true }
        findViewById<View>(R.id.search_bar).setOnClickListener { openSearch() }
        findViewById<View>(R.id.results_back).setOnClickListener { closeSearch() }
        findViewById<View>(R.id.query_clear).setOnClickListener { query.setText(""); showKeyboard() }
        query.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(e: Editable) { pendingSearch?.let { main.removeCallbacks(it) }; val q = e.toString().trim(); findViewById<View>(R.id.query_clear).visibility = if (e.isEmpty()) View.INVISIBLE else View.VISIBLE; if (q.length < 2) { showRecent(); return }; pendingSearch = Runnable { search(q) }.also { main.postDelayed(it, 600) } }
            override fun beforeTextChanged(p0: CharSequence?, p1: Int, p2: Int, p3: Int) {}
            override fun onTextChanged(p0: CharSequence?, p1: Int, p2: Int, p3: Int) {}
        })
        query.setOnEditorActionListener { _, _, _ -> pendingSearch?.let { main.removeCallbacks(it) }; query.text.toString().trim().let { if (it.length >= 2) search(it) }; hideKeyboard(); true }
        // chip địa điểm quanh đây
        val chips = findViewById<LinearLayout>(R.id.chips)
        listOf(Triple("Trạm xăng", "fuel", R.drawable.ic_fuel), Triple("Trạm sạc", "charge", R.drawable.ic_bolt), Triple("Đổi pin", "swap", R.drawable.ic_battery)).forEach { (t, k, ic) ->
            chips.addView(chip(t, ic) { nearby(t, k) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(42)).apply { marginEnd = dp(10) })
        }
        // xem trước
        findViewById<View>(R.id.to_clear).setOnClickListener { closePreview() }
        findViewById<View>(R.id.p_close).setOnClickListener { closePreview() }
        findViewById<View>(R.id.p_gmaps).setOnClickListener {
            place?.let { p ->
                val ok = Sys.notifOk(this)
                Sheet(this, "Dẫn đường bằng Google Maps?", "Google Maps sẽ dẫn đường tới ${p.name}, BandMap chuyển chỉ dẫn lên band." + (if (ok) "" else "\n\nCần cấp quyền Truy cập thông báo trước, nếu không band sẽ không có chỉ dẫn."), R.drawable.ic_map)
                    .secondary("Huỷ").apply { if (ok) primary("Mở Google Maps") { viaGoogleMaps(p) } else primary("Cấp quyền") { Sys.notif(this@DestinationActivity) } }.show()
            }
        }
        findViewById<View>(R.id.p_star).setOnClickListener { v ->
            val p = place ?: return@setOnClickListener
            val on = !fav.has(p); if (on) fav.add(p) else fav.remove(p)
            Kit.tick(v); renderStar(); v.scaleX = 0.7f; v.scaleY = 0.7f
            v.animate().scaleX(1f).scaleY(1f).setDuration(260).setInterpolator(android.view.animation.OvershootInterpolator(3f)).start()
        }
        findViewById<View>(R.id.p_start).setOnClickListener { start() }
        val st = Settings(this)
        fun bandLabel() { val m = st.mode == "map"; findViewById<TextView>(R.id.p_band_text).text = if (m) "Band: Bản đồ" else "Band: Chữ"; findViewById<ImageView>(R.id.p_band_icon).setImageResource(if (m) R.drawable.ic_map else R.drawable.ic_text) }
        bandLabel(); findViewById<View>(R.id.p_band).setOnClickListener { st.mode = if (st.mode == "map") "text" else "map"; Kit.tick(it); bandLabel() }
        map.onLongTap = { la, lo -> pickPoint(la, lo) }
        map.onMarker = { i -> nearbyPlaces.getOrNull(i)?.let { pick(it) } }
        map.onFollowChanged = { f -> locate.alpha = if (f) 1f else 0.7f }
        // vị trí ban đầu
        val last = runCatching { lm.allProviders.mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time } }.getOrNull()
        if (last != null) { here = doubleArrayOf(last.latitude, last.longitude); map.setUser(last.latitude, last.longitude, null); map.lat = last.latitude; map.lon = last.longitude; map.zoom = 16f; map.jump(); map.follow = true }
        intent?.getStringExtra("pickName")?.let { n -> pick(Geo.Place(n, intent.getStringExtra("pickAddr") ?: "", intent.getDoubleExtra("pickLat", 0.0), intent.getDoubleExtra("pickLon", 0.0))) }
    }

    override fun onStart() { super.onStart(); map.onStart() }
    override fun onStop() { map.onStop(); super.onStop() }
    override fun onDestroy() { map.onDestroy(); super.onDestroy() }
    override fun onLowMemory() { super.onLowMemory(); map.onLowMemory() }
    override fun onResume() {
        super.onResume(); map.onResume()
        runCatching { lm.allProviders.filter { it != LocationManager.PASSIVE_PROVIDER }.forEach { lm.requestLocationUpdates(it, 1000L, 1f, locListener, Looper.getMainLooper()) } }
    }
    override fun onPause() { map.onPause(); runCatching { lm.removeUpdates(locListener) }; super.onPause() }

    private fun onLoc(l: Location) {
        val first = here == null
        here = doubleArrayOf(l.latitude, l.longitude)
        map.setUser(l.latitude, l.longitude, if (l.hasBearing() && l.hasSpeed() && l.speed > 1f) l.bearing else null)
        if (first) { map.lat = l.latitude; map.lon = l.longitude; map.zoom = 16f; map.jump(); map.follow = place == null; if (place != null && routes.isEmpty()) fetchRoutes() }
        speedBox.text = speedText(if (l.hasSpeed()) Math.round(l.speed * 3.6f) else 0)
    }

    // ---- tìm ----
    private fun openSearch() {
        if (resultsPanel.visibility != View.VISIBLE) { resultsPanel.visibility = View.VISIBLE; resultsPanel.translationY = 0f; Kit.fadeIn(resultsPanel) }
        if (query.text.isEmpty()) showRecent() else query.setText("")
        showKeyboard()
    }
    private fun closeSearch() { hideKeyboard(); searchId++; Kit.slideOut(resultsPanel, 24) }
    private fun showKeyboard() { query.requestFocus(); getSystemService(InputMethodManager::class.java).showSoftInput(query, 0) }
    private fun hideKeyboard() { getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(query.windowToken, 0) }

    private fun hint(t: String) { hint.text = t; hint.visibility = if (t.isBlank()) View.GONE else View.VISIBLE }
    private fun show(v: View) { results.removeAllViews(); results.addView(v) }

    /** Chưa gõ gì: địa điểm đã lưu (sao) rồi tới gần đây, mỗi dòng xoá được. */
    private fun showRecent() {
        searchId++; results.removeAllViews(); hint("")
        val favs = fav.all(); val rec = recent.all().filterNot { fav.has(it) }
        if (favs.isEmpty() && rec.isEmpty()) { show(Kit.empty(this, R.drawable.ic_search, "Bạn muốn đi đâu?", "Nhập tên địa điểm hoặc địa chỉ. Cũng có thể nhấn giữ một điểm trên bản đồ để đi tới đó.")); return }
        if (favs.isNotEmpty()) results.addView(Kit.section(this, "Đã lưu"))
        favs.forEach { p -> placeRow(results, p, R.drawable.ic_star to R.color.orange, here, R.drawable.ic_close, actionLabel = "Bỏ lưu ${p.name}", onAction = { fav.remove(p); showRecent() }) { pick(p) } }
        if (rec.isNotEmpty()) results.addView(Kit.section(this, "Gần đây"))
        rec.forEach { p -> placeRow(results, p, if (p.kind.isBlank()) R.drawable.ic_clock to R.color.muted else PlaceIcon.of(p.kind), here, R.drawable.ic_close, actionLabel = "Xoá ${p.name} khỏi gần đây", onAction = { recent.remove(p); showRecent() }) { pick(p) } }
    }

    private fun search(q: String) {
        val id = ++searchId; hint(""); show(Kit.loading(this, "Đang tìm \"$q\"…"))
        val h = here
        Thread {
            val r = runCatching { Geo.search(q, h?.get(0), h?.get(1)) }
            main.post { if (id != searchId || isDestroyed) return@post
                r.onSuccess { list ->
                    if (list.isEmpty()) return@onSuccess show(Kit.empty(this, R.drawable.ic_search, "Không tìm thấy", "Không có kết quả cho \"$q\". Thử tên ngắn hơn hoặc thêm tên quận, thành phố."))
                    results.removeAllViews(); hint("${list.size} kết quả")
                    list.forEach { p -> placeRow(results, p, PlaceIcon.of(p.kind), here) { pick(p) } }
                }.onFailure { show(Kit.empty(this, R.drawable.ic_warning, "Chưa tìm được", netError(it), "Thử lại") { search(q) }) }
            }
        }.start()
    }

    /** Chip Trạm xăng / Trạm sạc / Đổi pin: Overpass quanh 6 km, hiện danh sách + ghim lên bản đồ (chạm ghim để chọn). */
    private fun nearby(title: String, kind: String) {
        val h = here ?: return Kit.error(this, "Chưa có vị trí, hãy bật GPS")
        resultsPanel.visibility = View.VISIBLE; resultsPanel.translationY = 0f; resultsPanel.alpha = 1f; query.setText(""); hideKeyboard()
        val id = ++searchId; hint(""); show(Kit.loading(this, "Đang tìm ${title.lowercase()} quanh đây…"))
        Thread {
            val r = runCatching { Geo.nearby(h[0], h[1], kind) }
            main.post {
                if (id != searchId || isDestroyed) return@post
                r.onSuccess { list ->
                    nearbyPlaces = list; map.markers = list.map { doubleArrayOf(it.lat, it.lon) }
                    if (list.isEmpty()) return@onSuccess show(Kit.empty(this, PlaceIcon.of(kind).first, "Không thấy ${title.lowercase()}", "Trong 6 km quanh đây chưa có dữ liệu trên OpenStreetMap."))
                    results.removeAllViews(); hint("${list.size} ${title.lowercase()} gần nhất")
                    results.addView(chip("Xem trên bản đồ", R.drawable.ic_map) { closeSearch(); map.follow = false; map.fit(list.take(12).map { doubleArrayOf(it.lat, it.lon) } + listOf(h), dp(48), padBottomPx = searchPanel.height + dp(24), padTopPx = dp(120)) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(42)).apply { topMargin = dp(4); bottomMargin = dp(8) })
                    list.forEach { p -> placeRow(results, p, PlaceIcon.of(p.kind), h) { pick(p) } }
                }.onFailure { show(Kit.empty(this, R.drawable.ic_warning, "Chưa tìm được", netError(it), "Thử lại") { nearby(title, kind) }) }
            }
        }.start()
    }

    private fun netError(e: Throwable) = if (e is java.net.UnknownHostException || e is java.net.ConnectException) "Không có kết nối mạng." else "Máy chủ bản đồ đang bận, thử lại sau ít phút."

    /** Nhấn giữ trên bản đồ: chọn điểm đó, tên lấy từ địa chỉ gần nhất. */
    private fun pickPoint(la: Double, lo: Double) {
        if (resultsPanel.visibility == View.VISIBLE) return
        val p = Geo.Place("Điểm đã chọn", "%.5f, %.5f".format(java.util.Locale.US, la, lo), la, lo); pick(p)
        Thread {
            val a = runCatching { Geo.reverse(la, lo) }.getOrNull()?.takeIf { it.isNotBlank() } ?: return@Thread
            main.post { if (place === p) { place = Geo.Place(a.substringBefore(","), a.substringAfter(",", "").trim(), la, lo); renderPlace() } }
        }.start()
    }

    // ---- xem trước tuyến ----
    private fun pick(p: Geo.Place) {
        place = p; closeSearch(); map.markers = emptyList(); nearbyPlaces = emptyList(); map.dest = doubleArrayOf(p.lat, p.lon); map.follow = false
        Kit.slideOut(searchPanel); Kit.slideIn(previewPanel, 80); Kit.slideIn(fromTo, -40); Kit.slideIn(speedBox, 0)
        renderPlace()
        routes = emptyList(); sel = 0; modeMin.clear(); renderModes(); renderAlts()
        fetchRoutes()
        // thời gian của các phương tiện khác (nền, lần lượt)
        val h = here ?: return
        Thread { for ((k, _) in Geo.PROFILES) { if (k == profile) continue; if (k == "moto") continue; val d = runCatching { Geo.routes(h[0], h[1], p.lat, p.lon, k, false)[0].durationS }.getOrNull() ?: continue; main.post { if (place?.lat == p.lat && place?.lon == p.lon) { modeMin[k] = Geo.fmtDur(d); renderModes() } } } }.start()
    }

    private fun renderPlace() {
        val p = place ?: return
        findViewById<TextView>(R.id.to_name).text = p.name; findViewById<TextView>(R.id.p_name).text = p.name
        findViewById<TextView>(R.id.p_addr).apply { text = p.address; visibility = if (p.address.isBlank()) View.GONE else View.VISIBLE }
        renderStar()
    }
    private fun renderStar() {
        val on = place?.let { fav.has(it) } == true
        findViewById<ImageView>(R.id.p_star).apply { setImageResource(if (on) R.drawable.ic_star else R.drawable.ic_star_border); imageTintList = android.content.res.ColorStateList.valueOf(if (on) getColor(R.color.orange) else -1); contentDescription = if (on) "Bỏ lưu địa điểm" else "Lưu địa điểm" }
    }

    /** Dòng trạng thái dưới danh sách tuyến; có [retry] thì bấm để thử lại. */
    private fun status(t: String, retry: Boolean = false) = findViewById<TextView>(R.id.p_eta).run {
        text = t; setTextColor(getColor(if (retry) R.color.orange else R.color.muted)); if (retry) setOnClickListener { fetchRoutes() } else { setOnClickListener(null); isClickable = false }
    }

    private fun fetchRoutes() {
        val p = place ?: return; val id = ++reqId
        routes = emptyList(); sel = 0; map.routes = emptyList(); renderAlts()
        val h = here ?: return status("Đang chờ vị trí GPS…")
        busy.visibility = View.VISIBLE
        val prof = if (profile == "moto") "driving" else profile
        Thread {
            val r = runCatching { Geo.routes(h[0], h[1], p.lat, p.lon, prof, true) }
            main.post {
                if (id != reqId || isDestroyed) return@post
                busy.visibility = View.GONE
                r.onSuccess { list ->
                    routes = list; sel = 0
                    modeMin[profile] = Geo.fmtDur(list[0].durationS); if (profile == "driving") modeMin["moto"] = modeMin[profile]!!
                    renderModes(); renderAlts(); previewPanel.post { if (id == reqId) renderMap() }   // chờ bảng cao đúng (đã thêm thẻ tuyến) rồi mới canh bản đồ
                }.onFailure { status(if (it is java.net.UnknownHostException) "Không có mạng. Chạm để thử lại" else "Chưa tìm được tuyến. Chạm để thử lại", retry = true) }
            }
        }.start()
    }

    private fun renderModes() {
        val box = findViewById<LinearLayout>(R.id.modes); box.removeAllViews()
        val icons = mapOf("driving" to R.drawable.ic_car, "moto" to R.drawable.ic_moto, "bike" to R.drawable.ic_bike, "foot" to R.drawable.ic_walk)
        for ((k, _) in Geo.PROFILES) {
            val c = chip(modeMin[k] ?: "…", icons[k]!!, compact = true) { if (profile != k) { profile = k; Kit.tick(box); fetchRoutes(); renderModes() } }
            c.isSelected = k == profile; c.contentDescription = Geo.PROFILES.first { it.first == k }.second
            box.addView(c, LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(6) })
        }
    }

    private fun renderAlts() {
        val box = findViewById<LinearLayout>(R.id.alts); box.removeAllViews()
        routes.forEachIndexed { i, r ->
            val v = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = getDrawable(R.drawable.bg_chip); isSelected = i == sel; setPadding(dp(14), dp(10), dp(14), dp(10)); minimumWidth = dp(110) }
            v.addView(TextView(this).apply { text = Geo.fmtDur(r.durationS); setTextColor(if (i == sel) getColor(R.color.accent) else 0xFFFFFFFF.toInt()); textSize = 18f; typeface = android.graphics.Typeface.DEFAULT_BOLD })
            val sub = TextView(this).apply { setTextColor(0xFF9A9AA0.toInt()); textSize = 13f }
            sub.text = Geo.fmtDist(r.distanceM) + (if (i == 0) "  " else "") ; if (i == 0) sub.append(android.text.SpannableString("Nhanh nhất").apply { setSpan(android.text.style.ForegroundColorSpan(getColor(R.color.green)), 0, length, 0) })
            v.addView(sub)
            v.setOnClickListener { if (sel != i) { Kit.tick(v); sel = i; renderAlts(); renderMap() } }
            box.addView(v, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(10) })
        }
        routes.getOrNull(sel)?.let { r -> val c = Calendar.getInstance().apply { add(Calendar.SECOND, r.durationS.toInt()) }; status("Dự kiến đến lúc %02d:%02d · %s".format(c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), Geo.fmtDist(r.distanceM))) } ?: status("Đang tìm tuyến…")
        findViewById<View>(R.id.p_start).alpha = if (routes.isEmpty()) 0.45f else 1f
    }

    private fun renderMap() {
        map.routes = routes.mapIndexed { i, r -> Triple(r.points, 0, i == sel) }
        val r = routes.getOrNull(sel) ?: return
        // chừa chỗ cho thẻ từ→đến ở trên và bảng xem trước ở dưới
        map.fit(r.points + listOfNotNull(here), dp(40), padBottomPx = previewPanel.height + dp(40), padTopPx = fromTo.bottom + dp(70))
    }

    private fun closePreview() {
        place = null; reqId++; busy.visibility = View.GONE; routes = emptyList(); map.routes = emptyList(); map.dest = null
        Kit.slideOut(previewPanel, 80); Kit.slideOut(fromTo, -40); Kit.slideOut(speedBox, 0); Kit.slideIn(searchPanel)
        map.follow = true
    }

    /** Bắt đầu: trao tuyến cho NavService (dẫn đường nội bộ), mở màn dẫn đường. */
    private fun start() {
        val p = place ?: return; val r = routes.getOrNull(sel) ?: return Kit.error(this, "Chưa có tuyến, đợi một chút")
        recent.add(p)
        NavService.pendingRoute = r
        startForegroundService(Intent(this, NavService::class.java).putExtra("destLat", p.lat).putExtra("destLon", p.lon).putExtra("destName", p.name).putExtra("startNav", true).putExtra("profile", if (profile == "moto") "driving" else profile))
        startActivity(Intent(this, NavActivity::class.java))   // màn dẫn đường trên điện thoại, band nhận chỉ dẫn song song
        finish()
    }

    /** Cách cũ: Google Maps dẫn đường, BandMap đọc thông báo. */
    private fun viaGoogleMaps(p: Geo.Place) {
        recent.add(p)
        startForegroundService(Intent(this, NavService::class.java).putExtra("destLat", p.lat).putExtra("destLon", p.lon).putExtra("destName", p.name))
        val nav = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${p.lat},${p.lon}&mode=d")).setPackage("com.google.android.apps.maps")
        runCatching { startActivity(nav) }.onFailure { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:${p.lat},${p.lon}?q=${p.lat},${p.lon}(${Uri.encode(p.name)})"))) }
        finish()
    }

    private fun onBack() { when { resultsPanel.visibility == View.VISIBLE -> closeSearch(); place != null -> closePreview(); else -> finish() } }
    @Deprecated("Deprecated in Java") override fun onBackPressed() { if (resultsPanel.visibility == View.VISIBLE || place != null) onBack() else super.onBackPressed() }

    private fun chip(text: String, icon: Int, compact: Boolean = false, onClick: () -> Unit): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; background = getDrawable(R.drawable.bg_chip); setPadding(dp(if (compact) 6 else 14), 0, dp(if (compact) 8 else 16), 0)
        addView(ImageView(context).apply { setImageResource(icon); imageTintList = android.content.res.ColorStateList.valueOf(0xFFFFFFFF.toInt()) }, LinearLayout.LayoutParams(dp(20), dp(20)))
        addView(TextView(context).apply { this.text = text; setTextColor(0xFFFFFFFF.toInt()); textSize = if (compact) 14f else 15f; setPadding(dp(6), 0, 0, 0); isSingleLine = true })
        setOnClickListener { onClick() }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
