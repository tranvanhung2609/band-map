package app.bandmap.nav

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.Base64
import android.util.Log
import app.bandmap.MainActivity
import app.bandmap.map.MapRenderer
import app.bandmap.xms.XmsClient
import org.json.JSONObject

/**
 * Dịch vụ nền của BandMap: chuyển tiếp chỉ dẫn đọc từ thông báo Google Maps lên band qua Mi Fitness (dạng
 * chữ). Tuỳ chọn (--ez map true) còn vẽ bản đồ từ GPS và gửi ảnh. Chạy foreground để không bị giết.
 *
 * Giao thức tới RPK (JSON, xem rpk/src/pages/index/index.ux):
 *   nav:   {type:'nav', ins, dist, street, eta, prog?, vib?, icon?, lim?, cam?}  lim = giới hạn tốc độ (OSM maxspeed), cam = "350 m" tới camera phía trước  icon = PNG 16 mức xám base64 (mũi tên rẽ), chỉ gửi khi đổi;
 *          prog = tiến độ 0..1 (tính từ quãng đường còn lại trong eta), vib = 1 → band rung (sắp tới chỗ rẽ)
 *   steps: {type:'steps', l:[{i:'right', t:'Rẽ phải', d:'78 m'}, …]}  các bước tiếp theo (tuyến OSRM), tối đa 5, khi đổi
 *   spd:   {type:'spd', v}                            tốc độ km/h từ GPS điện thoại (≥ 3 s/lần, chỉ khi đang dẫn đường)
 *   cfg:   {type:'cfg', scale, clock, eta, speed}     cấu hình hiển thị (Settings)
 *   frame: {type:'frame', id, n, i, w, h, len, d}        d = base64 PNG, chia mảnh ≤ CHUNK ký tự (chỉ khi chế độ bản đồ)
 */
class NavService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var worker: Handler
    private lateinit var xms: XmsClient
    private lateinit var renderer: MapRenderer
    private var lastLoc: Location? = null
    private var lastSentAt = 0L
    private var frameId = 0
    private var zoom = 16
    private var busy = false
    /** Gửi ảnh bản đồ hay không; mặc định tắt, band chỉ hiện chữ. */
    private var sendMap = false
    private var lastLaunchAt = 0L
    private lateinit var settings: Settings
    private var navigating = false
    private var totalM = 0.0
    private var lastSpd = -1
    private var lastSpdAt = 0L
    private var lastVibIns = ""
    /** Điểm đến do người dùng chọn trong app (tuỳ chọn): vẽ tuyến OSRM lên khung bản đồ, hiện "Đi tới …" khi chưa có chỉ dẫn. */
    private var dest: Geo.Place? = null
    private var routeFetched = false
    /** Giới hạn tốc độ / camera từ OSM (Overpass), hỏi lại khi đi > 150 m hoặc > 40 s. */
    private var road: Geo.RoadInfo? = null
    private var roadAt: Location? = null
    private var roadAtMs = 0L
    private var roadBusy = false
    private var lastNavArgs: Array<String>? = null
    private var routeSteps: List<Geo.Step> = emptyList()
    private var routeCum: DoubleArray = DoubleArray(0)
    private var lastSteps = ""
    private var lastStepsAt = 0L
    /** Dẫn đường nội bộ theo tuyến OSRM (chọn điểm đến trong app): null = chỉ đọc Google Maps. */
    private var engine: NavEngine? = null
    private var profile = "driving"
    private var wantInternal = false
    private var rerouting = false
    private var curIcon = ""
    private var arrivedAt = 0L
    private val idleStop = Runnable { if (!navigating && dest == null) { log("không dùng, tắt dịch vụ"); stopSelf() } else main.postDelayed(idleStopRef, IDLE_MS) }
    private val idleStopRef: Runnable get() = idleStop
    private val settingsReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val wasMap = sendMap; applySettings()
            if (xms.isBound) xms.send(settings.toBandJson().toString().toByteArray())
            // chuyển sang bản đồ: gửi khung ngay, không chờ nhịp 6 s; sang chữ: gửi lại chỉ dẫn (band đã bỏ ảnh theo cfg.mode)
            if (sendMap && !wasMap && bandReady) { lastSentAt = 0; busy = false; requestFrame(force = true) }
            if (!sendMap) lastFrame = null
            if (!sendMap && wasMap) { lastNav = ""; resendNav() }
        }
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        worker = Handler(HandlerThread("bandmap-render").apply { start() }.looper)
        renderer = MapRenderer(this) { log(it) }
        settings = Settings(this)
        applySettings()
        xms = XmsClient(this, WEAR_PKG) { log(it) }
        xms.did = settings.did
        xms.onStatus = { st -> if (st.isSuccess) sigMismatch = false else if ("SIGNATURE" in st.describe()) sigMismatch = true }
        xms.onReady = { launchWear { bandReady = true; log("band sẵn sàng"); xms.send(settings.toBandJson().toString().toByteArray()); if (engine != null) { lastIconKey = ""; curIcon = ""; lastNav = ""; lastLoc?.let { tick(it) } } else replayMaps() ?: sendNav(IDLE_INS, "", IDLE_SUB, ""); if (sendMap) requestFrame(force = true) } }
        foreground("Đang nối Mi Fitness…")
        registerReceiver(navReceiver, IntentFilter(MapsNotificationListener.ACTION_NAV), if (Build.VERSION.SDK_INT >= 33) Context.RECEIVER_NOT_EXPORTED else 0)
        registerReceiver(settingsReceiver, IntentFilter(Settings.ACTION_CHANGED), if (Build.VERSION.SDK_INT >= 33) Context.RECEIVER_NOT_EXPORTED else 0)
        startLocation()
        xms.bind()
        running = true
        onPhoneNotification = { main.post { notifAt = System.currentTimeMillis() } }
        main.postDelayed(keepAlive, WAKE_CHECK_MS)
    }

    /** Đã chạy được kiểu "vị trí" chưa (Android 14+ cấm bật kiểu này từ nền, ví dụ khi Google Maps tự bật dịch vụ). */
    private var fgLocation = false

    /**
     * Lên foreground: thử kiểu vị trí; bị từ chối (bật từ nền) thì dùng kiểu thiết bị kết nối để không sập,
     * rồi nâng lên kiểu vị trí khi app ra màn hình (ensureLocationFgs).
     */
    private fun foreground(text: String) {
        val n = buildNotification(text)
        if (Build.VERSION.SDK_INT < 29) { startForeground(1, n); fgLocation = true; return }
        try { startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION); fgLocation = true }
        catch (e: SecurityException) {
            log("bật từ nền: chưa được dùng vị trí, chạy kiểu thiết bị kết nối")
            startForeground(1, n, if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0)
        }
    }

    /** App vừa ra màn hình: nếu đang chạy kiểu thiết bị kết nối thì nâng lên kiểu vị trí và bắt đầu nhận vị trí. */
    private fun ensureLocationFgs() {
        if (fgLocation) return
        foreground(state.let { listOf(it.dist, it.ins).filter { x -> x.isNotBlank() }.joinToString(" · ").ifBlank { "Sẵn sàng dẫn đường" } })
        if (fgLocation) startLocation()
    }

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        if (i?.getBooleanExtra("appVisible", false) == true) ensureLocationFgs()
        i?.getIntExtra("zoom", -1)?.takeIf { it in 10..19 }?.let { zoom = it }
        if (i?.hasExtra("map") == true) sendMap = i.getBooleanExtra("map", false)   // ghi đè tạm (adb)
        if (i?.getBooleanExtra("launch", false) == true && xms.isBound) launchWear { log("đã mở lại app trên band") }
        if (i?.hasExtra("destLat") == true) {
            dest = Geo.Place(i.getStringExtra("destName") ?: "Điểm đến", "", i.getDoubleExtra("destLat", 0.0), i.getDoubleExtra("destLon", 0.0))
            routeFetched = false; renderer.dest = doubleArrayOf(dest!!.lat, dest!!.lon); renderer.route = null
            log("điểm đến: ${dest!!.name}"); state = state.copy(destName = dest!!.name); destLatLon = doubleArrayOf(dest!!.lat, dest!!.lon); routePts = null
            if (bandReady) sendNav("Đi tới ${dest!!.name}", "", "", "")
            if (!(i.getBooleanExtra("startNav", false) && pendingRoute != null)) fetchRoute()
        }
        if (i?.getBooleanExtra("clearDest", false) == true) { dest = null; renderer.dest = null; renderer.route = null; destLatLon = null; routePts = null; state = state.copy(destName = "") }
        // Bắt đầu dẫn đường nội bộ (màn xem trước tuyến): tuyến đã chọn nằm ở pendingRoute (cùng tiến trình), thiếu thì tự tìm
        if (i?.getBooleanExtra("startNav", false) == true) {
            profile = i.getStringExtra("profile") ?: "driving"; wantInternal = true
            val r = pendingRoute; pendingRoute = null
            if (r != null) { routeFetched = true; applyRoute(r) } else { routeFetched = false; fetchRoute() }
        }
        if (i?.getBooleanExtra("stopNav", false) == true) { if (engine == null && navigating) stopMaps() else stopNav("Đã dừng") }
        // app ẩn → nếu không dẫn đường thì tự tắt sau IDLE_MS (tiết kiệm pin); app hiện → huỷ hẹn
        if (i?.hasExtra("appVisible") == true) { main.removeCallbacks(idleStop); if (!i.getBooleanExtra("appVisible", true)) main.postDelayed(idleStop, IDLE_MS) }
        // Thử chỉ dẫn không cần Google Maps: --es navIns "Rẽ phải vào Láng Hạ" --es navDist "350 m" --es navStreet "Láng Hạ"
        if (i?.hasExtra("navIns") == true) {
            val ins = i.getStringExtra("navIns") ?: ""; val dist = i.getStringExtra("navDist") ?: ""; val street = i.getStringExtra("navStreet") ?: ""
            log("chỉ dẫn thử: $dist · $ins · $street")
            if (xms.isBound) sendNav(ins, dist, street, i.getStringExtra("navEta") ?: "")
        }
        // Thử không cần GPS: --ed lat 21.0285 --ed lon 105.8542
        if (i?.hasExtra("lat") == true) {
            lastLoc = Location("manual").apply { latitude = i.getDoubleExtra("lat", 0.0); longitude = i.getDoubleExtra("lon", 0.0); time = System.currentTimeMillis() }
            log("vị trí thử ${lastLoc!!.latitude}, ${lastLoc!!.longitude}")
            val l = lastLoc!!
            worker.post { val db = RoadDb.get(this); log(if (db != null && db.covers(l.latitude, l.longitude)) "đường (offline): " + (db.lookup(l.latitude, l.longitude, null)?.let { "${it.roadName} · tối đa ${it.maxspeed} · ${it.cameras.size} camera" } ?: "không có đường gần") else "ngoài vùng dữ liệu offline") }
            if (xms.isBound && sendMap) requestFrame(force = true)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false; onPhoneNotification = null; lastFrame = null
        main.removeCallbacks(keepAlive)
        runCatching { unregisterReceiver(navReceiver) }
        runCatching { unregisterReceiver(settingsReceiver) }
        bandReady = false; navigating = false; state = NavState()
        runCatching { (getSystemService(LOCATION_SERVICE) as LocationManager).removeUpdates(locListener) }
        xms.unbind()
        worker.looper.quitSafely()
        super.onDestroy()
    }

    // ---- GPS ----
    private val locListener = LocationListener { loc -> val first = lastLoc == null; lastLoc = loc; lastLatLon = doubleArrayOf(loc.latitude, loc.longitude); tick(loc); onRoad(loc); sendSteps(); if (first || !routeFetched) fetchRoute(); onSpeed(loc); if (sendMap && (navigating || dest != null)) requestFrame(force = false) }

    /** Nhận tuyến (mới hoặc tìm lại): vẽ, danh sách bước, và nếu dẫn đường nội bộ thì khởi động bộ dẫn. */
    private fun applyRoute(r: Geo.Route) {
        renderer.route = r.points; routePts = r.points; routeInfo = "${Geo.fmtDist(r.distanceM)} · ${Geo.fmtDur(r.durationS)}"
        routeSteps = r.steps; steps = r.steps; routeCum = cumulative(r.points); lastSteps = ""
        if (wantInternal) { engine = NavEngine(r); navigating = true; totalM = 0.0; lastVibIns = ""; curIcon = ""; arrivedAt = 0L; log("dẫn đường nội bộ: ${r.steps.size} bước, ${Geo.fmtDist(r.distanceM)}") }
        state = state.copy(internal = engine != null, navigating = navigating)
        main.post { sendSteps(force = true); lastLoc?.let { tick(it) } }
        if (sendMap) requestFrame(force = true)
    }

    /** Một nhịp dẫn đường nội bộ theo vị trí mới: chỉ dẫn → band + trạng thái cho màn hình điện thoại. */
    private fun tick(loc: Location) {
        val e = engine ?: return
        val g = e.update(loc.latitude, loc.longitude, if (loc.hasAccuracy()) loc.accuracy else 999f)
        if (g.offRoute && !rerouting) { rerouting = true; log("lệch tuyến ${Math.round(g.offM)} m → tìm lại"); reroute(loc); }
        val eta = "${Geo.fmtDur(g.remainS)} · ${Geo.fmtDist(g.remainM)} · ${g.arriveAt}"
        // cập nhật mũi tên / bước kế vào state TRƯỚC khi sendNav dựng thông báo, nếu không thông báo vẽ mũi tên của bước trước
        val iconChanged = g.icon != state.turnIcon
        state = state.copy(internal = true, nextIns = g.nextIns, nextIcon = g.nextIcon, nextDist = if (g.nextIns.isBlank()) "" else Geo.fmtDist(g.nextDistM),
            remainM = g.remainM, remainS = g.remainS, arriveAt = g.arriveAt, lat = loc.latitude, lon = loc.longitude, speed = if (loc.hasSpeed()) Math.round(loc.speed * 3.6f) else state.speed,
            bearing = if (loc.hasBearing() && loc.hasSpeed() && loc.speed > 1f) loc.bearing else state.bearing, offRoute = g.offRoute, turnIcon = g.icon, arrived = g.arrived)
        if (g.arrived) {
            if (arrivedAt == 0L) { arrivedAt = System.currentTimeMillis(); sendNav("Đã đến nơi", "", dest?.name ?: "", "", TurnArrow.png16("arrive"), vib = true); main.postDelayed({ if (engine === e) stopNav("Đã đến nơi") }, 15_000) }
        } else {
            val icon = if (g.icon != curIcon) { curIcon = g.icon; TurnArrow.png16(g.icon) } else null
            sendNav(g.ins, Geo.fmtDist(g.distM), g.street, eta, icon)
            // sendNav bỏ qua khi chữ không đổi; mũi tên đổi mà chữ y nguyên thì vẫn phải vẽ lại thông báo
            if (iconChanged) updateNotification(listOf(Geo.fmtDist(g.distM), g.ins).joinToString(" · "))
        }
        sendBroadcast(Intent(ACTION_STATE).setPackage(packageName))
    }

    private fun reroute(loc: Location) {
        val d = dest ?: return
        worker.post {
            runCatching { Geo.routes(loc.latitude, loc.longitude, d.lat, d.lon, profile, false)[0] }
                .onSuccess { r -> main.post { applyRoute(r); rerouting = false } }
                .onFailure { log("tìm lại tuyến lỗi: ${it.message}"); main.postDelayed({ rerouting = false }, 10_000) }
        }
    }

    /** Dừng dẫn đường nội bộ, xoá tuyến / điểm đến, báo band. */
    private fun stopNav(msg: String) {
        lastFrame = null
        engine = null; wantInternal = false; navigating = false; totalM = 0.0; lastVibIns = ""; lastIconKey = ""; curIcon = ""
        dest = null; renderer.dest = null; renderer.route = null; destLatLon = null; routePts = null; routeSteps = emptyList(); steps = emptyList(); lastSteps = ""; routeInfo = ""
        state = NavState(); updateNotification("Sẵn sàng dẫn đường")
        if (bandReady) { sendNav(msg, "", "", ""); xms.send("""{"type":"steps","l":[]}""".toByteArray()); main.postDelayed({ if (!navigating && engine == null) sendNav(IDLE_INS, "", IDLE_SUB, "") }, 4000) }
        sendBroadcast(Intent(ACTION_STATE).setPackage(packageName))
    }

    /** Lấy tuyến OSRM một lần khi đã có vị trí; lỗi thì bỏ qua (bản đồ vẫn vẽ, chỉ không có đường). */
    private fun fetchRoute() {
        val d = dest ?: return; val loc = lastLoc ?: return
        if (routeFetched) return
        routeFetched = true
        worker.post {
            runCatching { Geo.routes(loc.latitude, loc.longitude, d.lat, d.lon, profile, false)[0] }
                .onSuccess { r -> main.post { applyRoute(r) }; log("tuyến ${Geo.fmtDist(r.distanceM)}, ${Geo.fmtDur(r.durationS)}, ${r.points.size} điểm") }
                .onFailure { log("không lấy được tuyến: ${it.message}"); routeFetched = false }
        }
    }

    /** Quãng đường tích luỹ dọc tuyến (m) cho từng điểm. */
    private fun cumulative(pts: List<DoubleArray>): DoubleArray {
        val out = DoubleArray(pts.size); for (i in 1 until pts.size) out[i] = out[i - 1] + Geo.distM(pts[i - 1][0], pts[i - 1][1], pts[i][0], pts[i][1]); return out
    }

    /** Các bước tiếp theo tính từ vị trí hiện tại (điểm tuyến gần nhất) → band. */
    private fun sendSteps(force: Boolean = false) {
        val loc = lastLoc ?: return
        if (routeSteps.isEmpty() || routeCum.isEmpty() || !bandReady) return
        val now = System.currentTimeMillis()
        if (!force && now - lastStepsAt < 5000) return
        val pts = routePts ?: return
        var best = 0; var bd = Double.MAX_VALUE
        for (i in pts.indices) { val d = Geo.distM(loc.latitude, loc.longitude, pts[i][0], pts[i][1]); if (d < bd) { bd = d; best = i } }
        val here = routeCum[best]
        val arr = org.json.JSONArray()
        for (st in routeSteps) {
            val rem = st.atM - here
            if (rem < -30) continue
            val d = Math.max(0.0, rem)
            val ds = if (d >= 1000) "${Math.round(d / 100) / 10.0} km" else "${(Math.round(d / 10) * 10).toInt()} m"
            arr.put(JSONObject().put("i", st.icon).put("t", st.text.take(40)).put("d", ds))
            if (arr.length() >= 5) break
        }
        val msg = JSONObject().put("type", "steps").put("l", arr).toString()
        if (msg == lastSteps) return
        lastSteps = msg; lastStepsAt = now
        if (msg.toByteArray().size <= MAX_MSG_BYTES) xms.send(msg.toByteArray())
    }

    /** Hỏi OSM giới hạn tốc độ + camera quanh vị trí (chỉ khi đang dẫn đường), rồi cập nhật band nếu đổi. */
    private fun onRoad(loc: Location) {
        if (!navigating || !settings.showSpeed) return
        val now = System.currentTimeMillis()
        val local = RoadDb.get(this)?.covers(loc.latitude, loc.longitude) == true
        val need = roadAt == null || roadAt!!.distanceTo(loc) > (if (local) 40f else 150f) || now - roadAtMs > (if (local) 10_000 else 40_000)
        if (need && !roadBusy) {
            roadBusy = true; roadAt = loc; roadAtMs = now
            val street = state.street.ifBlank { state.ins }
            worker.post {
                // trong vùng có dữ liệu ngoại tuyến (Hà Nội) tra tại chỗ, ngoài vùng hỏi Overpass
                val db = RoadDb.get(this)
                val br = if (loc.hasBearing() && loc.hasSpeed() && loc.speed > 1f) loc.bearing else null
                runCatching { if (db != null && db.covers(loc.latitude, loc.longitude)) (db.lookup(loc.latitude, loc.longitude, br) ?: Geo.RoadInfo(null, null, db.cams)) else Geo.road(loc.latitude, loc.longitude, street) }
                    .onSuccess { r -> road = r; log("đường: ${r.roadName ?: "?"} · tối đa ${r.maxspeed ?: "?"} · ${r.cameras.size} camera gần") ; main.post { resendNav() } }
                    .onFailure { log("OSM lỗi: ${it.message}") }
                roadBusy = false
            }
        } else if (road?.cameras?.isNotEmpty() == true) main.post { resendNav() }
    }

    /** Camera gần nhất phía trước (trong ±50° hướng đi, ≤ 1500 m) → "350 m"; null nếu không có. */
    private fun cameraAhead(): String? {
        val r = road ?: return null; val loc = lastLoc ?: return null
        if (r.cameras.isEmpty() || !loc.hasBearing()) return null
        val best = r.cameras.map { c -> Geo.distM(loc.latitude, loc.longitude, c[0], c[1]) to Geo.bearing(loc.latitude, loc.longitude, c[0], c[1]) }
            .filter { (d, b) -> d <= 1500 && Math.abs(((b - loc.bearing + 540) % 360) - 180) <= 50 }.minByOrNull { it.first } ?: return null
        val d = best.first
        return if (d >= 1000) "${Math.round(d / 100) / 10.0} km" else "${(Math.round(d / 10) * 10).toInt()} m"
    }

    private fun resendNav() { lastNavArgs?.let { a -> sendNav(a[0], a[1], a[2], a[3]) } }

    private fun applySettings() { sendMap = settings.mode == "map"; zoom = settings.zoom }

    /** Tốc độ hiện tại ("34 km/h"): gửi khi đang dẫn đường, đổi ≥ 2 km/h và cách lần trước ≥ 3 s. */
    private fun onSpeed(loc: Location) {
        if (!navigating || !settings.showSpeed || !bandReady || xms.pending > 2) return
        val v = if (loc.hasSpeed()) Math.round(loc.speed * 3.6f) else return
        val now = System.currentTimeMillis()
        if (Math.abs(v - lastSpd) < 2 || now - lastSpdAt < SPEED_INTERVAL_MS) return
        lastSpd = v; lastSpdAt = now
        xms.send(JSONObject().put("type", "spd").put("v", v).toString().toByteArray())
        state = state.copy(speed = v)
    }

    private fun startLocation() {
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        try {
            // FUSED (Android 12+) cho vị trí nhanh cả trong nhà; GPS khi di chuyển; lấy sẵn vị trí gần nhất của mọi provider
            val providers = buildList { if (Build.VERSION.SDK_INT >= 31) add(LocationManager.FUSED_PROVIDER); add(LocationManager.GPS_PROVIDER); add(LocationManager.NETWORK_PROVIDER) }.filter { lm.isProviderEnabled(it) }
            for (p in providers) runCatching { lm.requestLocationUpdates(p, 1000L, 3f, locListener, Looper.getMainLooper()) }
            lastLoc = providers.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
            log("vị trí: ${providers.joinToString()}${lastLoc?.let { " · gần nhất ${Math.round(it.latitude * 1e4) / 1e4}, ${Math.round(it.longitude * 1e4) / 1e4}" } ?: ""}")
        } catch (e: SecurityException) { log("chưa có quyền vị trí") }
    }

    // ---- khung bản đồ ----
    /** Giới hạn tần suất: tối đa một khung mỗi MIN_INTERVAL_MS, và không xếp hàng khi Mi Fitness còn đang gửi. */
    private fun requestFrame(force: Boolean) {
        // chỉ khi dẫn đường nội bộ hoặc đang xem trước điểm đến; màn chờ và theo Google Maps không có khung (band chỉ dạng chữ)
        if (engine == null && destLatLon == null) return
        if (engine == null && navigating) return
        val loc = lastLoc ?: return
        val now = System.currentTimeMillis()
        if (!force && now - lastSentAt < MIN_INTERVAL_MS) return
        if (busy || xms.pending > 0) return
        busy = true; lastSentAt = now
        val bearing = if (loc.hasBearing() && loc.hasSpeed() && loc.speed > 1.5f) loc.bearing else null
        // MapLibre chụp ở main thread (cùng kiểu bản đồ tối như điện thoại), nén/gửi ở worker
        app.bandmap.map.BandSnap.render(this, loc.latitude, loc.longitude, zoom, FRAME_W, FRAME_H, bearing, routePts, destLatLon) { png ->
            if (png == null) { busy = false; return@render }
            worker.post {
                try {
                    val b64 = Base64.encodeToString(png, Base64.NO_WRAP)
                    val id = ++frameId
                    val n = (b64.length + CHUNK - 1) / CHUNK
                    log("khung #$id PNG ${png.size} B, $n mảnh, zoom $zoom")
                    if (png.size > MAX_FRAME_BYTES) { log("khung quá lớn, bỏ"); busy = false; return@post }
                    for (i in 0 until n) {
                        val part = b64.substring(i * CHUNK, minOf(b64.length, (i + 1) * CHUNK))
                        val msg = JSONObject().put("type", "frame").put("id", id).put("n", n).put("i", i).put("w", FRAME_W).put("h", FRAME_H).put("len", png.size).put("d", part).toString()
                        check(msg.toByteArray().size <= MAX_MSG_BYTES) { "tin vượt $MAX_MSG_BYTES byte" }
                        val last = i == n - 1
                        xms.send(msg.toByteArray()) { ok -> if (last) { busy = false; if (!ok) log("khung #$id gửi lỗi") else frameSent(png) } }
                    }
                    main.post { updateNotification("Đang gửi bản đồ · khung #$id") }
                } catch (e: Exception) { log("gửi khung lỗi $e"); busy = false }
            }
        }
    }

    /** Khung vừa tới band: giữ lại để app vẽ đúng ảnh band đang hiện. */
    private fun frameSent(png: ByteArray) {
        if (!sendMap || (engine == null && destLatLon == null)) return
        lastFrame = android.graphics.BitmapFactory.decodeByteArray(png, 0, png.size)
        sendBroadcast(Intent(ACTION_STATE).setPackage(packageName))
    }

    // ---- giữ app trên band luôn hiện khi dẫn đường ----
    /** Lúc điện thoại vừa có thông báo thường (band cũng hiện thông báo đó, xong là về mặt đồng hồ rồi ngủ). */
    private var notifAt = 0L
    private val keepAlive = object : Runnable {
        override fun run() {
            main.postDelayed(this, WAKE_CHECK_MS)
            val now = System.currentTimeMillis()
            // chờ người dùng đọc xong thông báo rồi mới gọi BandMap về
            val afterNotif = notifAt in (lastLaunchAt + 1)..(now - NOTIF_READ_MS)
            if (afterNotif || (now - lastLaunchAt >= KEEP_ALIVE_MS && now - notifAt >= NOTIF_READ_MS)) wakeBand()
        }
    }

    /** Mở lại app trên band và gửi lại toàn bộ (app có thể vừa bị đóng, mất mũi tên và ảnh bản đồ). Không cần GPS đổi vị trí. */
    private fun wakeBand() {
        if (!navigating || !bandReady || !settings.keepOn || xms.pending > 0) return
        // đang đổ chuông / đang gọi: để yên màn cuộc gọi trên band
        if (getSystemService(android.media.AudioManager::class.java).mode != android.media.AudioManager.MODE_NORMAL) return
        launchWear {
            val c = settings.toBandJson(); if (engine == null) c.put("mode", "text")
            xms.send(c.toString().toByteArray())
            lastNav = ""; lastIconKey = ""; resendNav()
            lastSteps = ""; sendSteps(force = true)
            if (sendMap) requestFrame(force = true)
        }
    }

    // ---- chỉ dẫn từ Google Maps ----
    private val navReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (engine != null) return   // đang dẫn đường nội bộ: bỏ qua Google Maps
            if (i.getBooleanExtra("removed", false)) { stopMaps(); return }
            if (mapsStopped && !i.getBooleanExtra("ongoing", true)) return
            var title = i.getStringExtra("title") ?: ""; var text = i.getStringExtra("text") ?: ""; var sub = i.getStringExtra("sub") ?: ""
            val views = i.getStringArrayExtra("views")?.toList().orEmpty()
            // Google Maps: tuỳ phiên bản, title là khoảng cách ("350 m") và text là chỉ dẫn, hoặc title là chỉ dẫn ("Rẽ trái về hướng Đ. A1"),
            // text là khoảng cách, subText "12 phút · 3,4 km · 21:05" / "Đến nơi lúc 7:04". Khi extras trống thì lấy chữ trong giao diện tuỳ chỉnh.
            if (title.isBlank() && text.isBlank() && views.isNotEmpty()) {
                title = views.firstOrNull { DIST_RE.containsMatchIn(it) } ?: views[0]
                text = views.firstOrNull { it != title && !ETA_RE.containsMatchIn(it) } ?: ""
                if (sub.isBlank()) sub = views.firstOrNull { ETA_RE.containsMatchIn(it) } ?: ""
            }
            val icon = i.getStringExtra("icon")
            if (!navigating) startMaps()
            navigating = true
            // Maps 2025: title = "90 m · Rẽ phải vào Đ. A1" (gộp) hoặc chỉ "Rẽ trái về hướng Đ. A1" khi còn xa; subText = "Đến nơi lúc 7:29"
            val pm = i.getIntExtra("progressMax", 0); val pv = i.getIntExtra("progress", 0)
            mapsProg = if (pm > 0) pv.toDouble() / pm else null
            // progressMax của Maps là tổng mét của tuyến, progress là mét đã đi → quãng còn lại ghép vào dòng giờ đến: "3 phút · 1,1 km · 07:45"
            val remainM = if (pm > 0) (pm - pv).coerceAtLeast(0) else -1
            val etaTxt = mapsEta(sub, remainM)
            val parts = title.split(" · ", "·").map { it.trim() }.filter { it.isNotEmpty() }
            val dIdx = parts.indexOfFirst { DIST_RE.containsMatchIn(it) }
            // tách "Rẽ phải vào Đ. A1" → chỉ dẫn "Rẽ phải" (xanh trên band) + đường "Đ. A1"; "Hướng về X" → "Đi thẳng" + X
            fun go(insRaw: String, dist: String, streetRaw: String) { val (ins, st) = splitMaps(insRaw, streetRaw); sendNav(ins, dist, st, etaTxt, icon) }
            when {
                dIdx >= 0 && parts.size > 1 -> go(parts.filterIndexed { k, _ -> k != dIdx }.joinToString(" "), parts[dIdx], text)
                DIST_RE.containsMatchIn(title) -> go(text, title, "")
                DIST_RE.containsMatchIn(text) -> go(title, text, "")
                else -> {
                    // không có ô khoảng cách trong tiêu đề: thử shortCriticalText / infoText, rồi tìm giữa câu; không thấy thì để trống, band vẫn ở bố cục dẫn đường nhờ cờ on
                    val short = i.getStringExtra("short") ?: ""; val info = i.getStringExtra("info") ?: ""
                    val m = DIST_RE.find(short) ?: DIST_RE.find(info) ?: DIST_ANY.find(title) ?: DIST_ANY.find(text)
                    val street = if (text.isNotBlank() && !ETA_RE.containsMatchIn(text)) text else ""
                    go(title, m?.value?.trim() ?: "", street)
                }
            }
        }
    }

    /** Dịch vụ vừa bật vì Google Maps bắt đầu dẫn đường: phát lại chỉ dẫn mới nhất (trong 2 phút) thay vì "Sẵn sàng". Trả null nếu không có. */
    private fun replayMaps(): Unit? {
        val li = MapsNotificationListener.lastNav ?: return null
        if (System.currentTimeMillis() - MapsNotificationListener.lastNavAt > 120_000) return null
        navReceiver.onReceive(this, li); return Unit
    }

    /** Người dùng bấm Dừng khi đang theo Google Maps: im lặng tới khi Maps bắt đầu phiên mới (thông báo bị gỡ rồi đăng lại). */
    private var mapsStopped = false

    /** Google Maps bắt đầu: band chỉ hiện dạng chữ (Maps không cho tuyến để vẽ bản đồ), tắt khung bản đồ tạm thời. */
    private fun startMaps() {
        mapsStopped = false
        if (settings.mode == "map" && bandReady) xms.send(settings.toBandJson().put("mode", "text").toString().toByteArray())
        log("theo Google Maps: dạng chữ")
    }

    /** Google Maps dừng (thông báo bị gỡ / bấm Dừng): báo band rồi về màn chờ, trả lại chế độ bản đồ nếu người dùng chọn. */
    private fun stopMaps() {
        val was = navigating; lastFrame = null
        lastIconKey = ""; navigating = false; mapsProg = null; totalM = 0.0; lastVibIns = ""; mapsStopped = true
        dest = null; renderer.dest = null; renderer.route = null; destLatLon = null; routePts = null; routeSteps = emptyList(); lastSteps = ""
        state = NavState()
        if (was && bandReady) { sendNav("Đã dừng", "", "", ""); xms.send("""{"type":"steps","l":[]}""".toByteArray()); main.postDelayed({ if (!navigating && engine == null) sendNav(IDLE_INS, "", IDLE_SUB, "") }, 4000) }
        if (settings.mode == "map" && bandReady) xms.send(settings.toBandJson().toString().toByteArray())
        updateNotification("Sẵn sàng dẫn đường")
        sendBroadcast(Intent(ACTION_STATE).setPackage(packageName))
    }

    /** "Rẽ phải vào Đ. A1" → ("Rẽ phải", "Đ. A1"); "Hướng về Đ. A1" / "Đi về hướng Đông Bắc" → ("Đi thẳng", …). Không khớp thì giữ nguyên. */
    private fun splitMaps(ins: String, street: String): Pair<String, String> {
        if (street.isNotBlank()) return ins to street
        val m = MAPS_SPLIT.find(ins.trim()) ?: return ins to ""
        val verb = m.groupValues[1].trim(); val sep = m.groupValues[2].lowercase(); var rest = m.groupValues[3].trim()
        val head = verb.isBlank() || verb.equals("Hướng", true) || verb.equals("Đi", true) || verb.startsWith("Hướng ", true)
        // "về hướng Đông Bắc": phần sau là phương hướng, không phải tên đường → giữ chữ "Hướng"
        if (sep == "về hướng" && COMPASS.containsMatchIn(rest)) rest = "Hướng $rest"
        return (if (head) "Đi thẳng" else verb) to rest
    }

    /** Tiến độ Google Maps báo (progress/progressMax), null khi không có. */
    private var mapsProg: Double? = null

    /** "Đến nơi lúc 7:29" → "12 phút · 07:29" (cùng dạng với dẫn đường nội bộ, band tô xanh phần phút). */
    private fun mapsEta(sub: String, remainM: Int = -1): String {
        val rem = if (remainM >= 0) " · " + Geo.fmtDist(remainM.toDouble()) else ""
        val m = Regex("""(\d{1,2}):(\d{2})""").find(sub) ?: return sub
        if (!sub.contains("Đến nơi") && !sub.contains("phút")) return sub
        if (sub.contains("phút")) return shortDur(sub)
        val h = m.groupValues[1].toInt(); val mi = m.groupValues[2].toInt()
        val now = java.util.Calendar.getInstance()
        var diff = (h * 60 + mi) - (now.get(java.util.Calendar.HOUR_OF_DAY) * 60 + now.get(java.util.Calendar.MINUTE))
        if (diff < -60) diff += 24 * 60
        if (diff < 0) diff = 0
        return "${Geo.fmtMin(diff.toLong())}$rem · %02d:%02d".format(h, mi)
    }

    /** "1 giờ 2 phút" / "18 phút" trong câu của Maps → "1h2'" / "18'". */
    private fun shortDur(s: String) = s.replace(Regex("""(\d+)\s*(?:giờ|h)\s*(\d+)\s*phút""")) { "${it.groupValues[1]}h${it.groupValues[2]}'" }
        .replace(Regex("""(\d+)\s*phút"""), "$1'").replace(Regex("""(\d+)\s*giờ"""), "$1h")

    private var lastNav = ""
    private var lastIconKey = ""
    /** "350 m" / "3,4 km" → mét; null nếu không phải khoảng cách. */
    private fun meters(s: String): Double? {
        val m = DIST_RE.find(s) ?: return null
        val v = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        return if (m.groupValues[2] == "km") v * 1000 else v
    }

    /** Gửi chỉ dẫn; icon mũi tên (PNG base64) chỉ kèm khi khác lần trước để mỗi tin đều nhỏ. */
    private fun sendNav(ins: String, dist: String, street: String, eta: String, icon: String? = null, vib: Boolean = false) {
        lastNavArgs = arrayOf(ins, dist, street, eta)
        val o = JSONObject().put("type", "nav").put("ins", ins).put("dist", dist).put("street", street).put("eta", eta)
        if (navigating) o.put("on", 1)
        if (navigating && engine == null) o.put("src", "g")   // theo Google Maps: band tô chỉ dẫn xanh, ẩn biển khi chưa biết giới hạn   // đang dẫn đường dù chưa có khoảng cách (Maps còn xa chỗ rẽ): band giữ bố cục dẫn đường, giữ sáng
        val lim = if (navigating && settings.showSpeed) road?.maxspeed else null
        val cam = if (navigating && settings.showSpeed) cameraAhead() else null
        if (lim != null) o.put("lim", lim)
        if (cam != null) o.put("cam", cam)
        // tiến độ: quãng đường còn lại (trong eta) so với lúc bắt đầu
        val remain = eta.split("·").mapNotNull { meters(it.trim()) }.firstOrNull()
        if (remain != null) { if (remain > totalM) totalM = remain; if (totalM > 0) o.put("prog", Math.round((1 - remain / totalM) * 100) / 100.0) }
        else mapsProg?.let { o.put("prog", Math.round(it * 100) / 100.0) }
        lastProg = o.optDouble("prog", 0.0); progress = lastProg.toFloat()
        // rung khi sắp tới chỗ rẽ, mỗi chỗ rẽ một lần
        val distM = meters(dist)
        val vibM = settings.vibrateM
        if (vib || (vibM > 0 && distM != null && distM <= vibM && ins.isNotBlank() && ins != lastVibIns)) { lastVibIns = ins; o.put("vib", 1) }
        val key = o.toString()
        // Gọi launchWearApp định kỳ để app trên band không bị tắt, khi lâu rồi chưa gọi.
        // Lúc đó app trên band có thể vừa mở lại (mất icon đã nhận) nên gửi kèm icon hiện tại.
        val now = System.currentTimeMillis()
        val relaunch = now - lastLaunchAt > RELAUNCH_MS
        val curIcon = icon ?: state.icon
        val iconChanged = curIcon != null && (curIcon != lastIconKey || relaunch)
        if (key == lastNav && !iconChanged) return
        lastNav = key
        if (iconChanged) { lastIconKey = curIcon!!; o.put("icon", curIcon) }
        val msg = o.toString().toByteArray()
        if (msg.size > MAX_MSG_BYTES) { log("tin nav quá lớn ${msg.size} B, bỏ icon"); o.remove("icon"); lastIconKey = "" }
        state = state.copy(ins = ins, dist = dist, street = street, eta = eta, icon = curIcon, navigating = navigating, lim = lim ?: 0, cam = cam ?: "")
        // gửi lỗi (Mi Fitness đang nối lại…) → lần sau gửi lại cả icon, band không bị thiếu mũi tên
        val onSent: (Boolean) -> Unit = { ok -> if (!ok) { lastNav = ""; lastIconKey = "" } }
        if (relaunch) launchWear { xms.send(o.toString().toByteArray(), onSent) } else xms.send(o.toString().toByteArray(), onSent)
        updateNotification(listOf(dist, ins).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "Sẵn sàng dẫn đường" })
        log("nav: ${listOf(dist, ins, street).filter { it.isNotBlank() }.joinToString(" · ")}")
    }

    private fun launchWear(then: () -> Unit) { lastLaunchAt = System.currentTimeMillis(); xms.launchWearApp { then() } }

    // ---- thông báo foreground ----
    private fun buildNotification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) nm.createNotificationChannel(NotificationChannel(CHANNEL, "BandMap", NotificationManager.IMPORTANCE_LOW))
        // đang dẫn đường (trong app hoặc theo Google Maps): chạm mở màn dẫn đường / Google Maps, nút Dừng, thanh tiến độ, mũi tên lớn
        val on = engine != null
        val nav = on || navigating
        val st = state
        val open = if (on || !nav) Intent(this, MainActivity::class.java).apply { if (on) putExtra("openNav", true); addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP) }
            else Intent(Intent.ACTION_VIEW, android.net.Uri.parse("google.navigation:q=")).setPackage(MapsNotificationListener.MAPS_PKG).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(this, if (on) 1 else if (nav) 3 else 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = Notification.Builder(this, CHANNEL).setSmallIcon(app.bandmap.R.drawable.ic_navigate).setColor(getColor(app.bandmap.R.color.accent))
            .setContentIntent(pi).setOngoing(true).setOnlyAlertOnce(true).setCategory(if (nav) Notification.CATEGORY_NAVIGATION else Notification.CATEGORY_SERVICE)
        if (nav && st.ins.isNotBlank()) {
            b.setContentTitle(listOf(st.dist, st.ins).filter { it.isNotBlank() }.joinToString(" · "))
            b.setContentText(st.street.ifBlank { st.eta }.ifBlank { text })
            if (st.eta.isNotBlank() && st.street.isNotBlank()) b.setSubText(st.eta)
            b.setProgress(100, (lastProg * 100).toInt().coerceIn(0, 100), false)
            val big = if (on) TurnArrow.bitmap(st.turnIcon.ifBlank { "straight" }, 192, 0xFFFFFFFF.toInt(), getColor(app.bandmap.R.color.accent))
                else st.icon?.let { runCatching { val d = android.util.Base64.decode(it, android.util.Base64.DEFAULT); android.graphics.BitmapFactory.decodeByteArray(d, 0, d.size) }.getOrNull() }
            if (big != null) b.setLargeIcon(big)
        } else b.setContentTitle(if (on) "Đang dẫn đường" + (dest?.name?.let { " tới $it" } ?: "") else "BandMap").setContentText(text)
        if (nav) b.addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, app.bandmap.R.drawable.ic_stop), "Dừng",
            PendingIntent.getService(this, 2, Intent(this, NavService::class.java).putExtra("stopNav", true), PendingIntent.FLAG_IMMUTABLE)).build())
        return b.build()
    }
    /** Tiến độ gần nhất (0..1) để vẽ thanh trên thông báo. */
    private var lastProg = 0.0
    private fun updateNotification(text: String) = getSystemService(NotificationManager::class.java).notify(1, buildNotification(text))

    private fun log(s: String) { Log.i(TAG, s); lastLog = s; sendBroadcast(Intent(ACTION_LOG).setPackage(packageName).putExtra("msg", s)) }

    companion object {
        const val TAG = "BandMapNav"
        const val ACTION_LOG = "app.bandmap.NAV_LOG"
        /** Phát mỗi nhịp dẫn đường nội bộ (màn hình điện thoại cập nhật). */
        const val ACTION_STATE = "app.bandmap.NAV_STATE"
        /** Tuyến đã chọn ở màn xem trước, trao cho dịch vụ khi startNav (cùng tiến trình). */
        @Volatile var pendingRoute: Geo.Route? = null
        const val WEAR_PKG = "app.bandmap"
        const val DEFAULT_DID = "2127930555"
        const val CHANNEL = "nav"
        /** Khung bản đồ 212 × 400 (PNG 16 mức xám) phủ gần hết màn hình, panel chỉ dẫn 120 px ở dưới. */
        const val FRAME_W = 212
        const val FRAME_H = 520
        /** Giới hạn an toàn: mỗi tin ≤ 4096 byte, mảnh base64 2400 ký tự, khung ≤ 48 KB. */
        const val MAX_MSG_BYTES = 4096
        const val CHUNK = 2400
        const val MAX_FRAME_BYTES = 49152
        const val MIN_INTERVAL_MS = 6000L
        /** Gọi lại launchWearApp nếu quá lâu, để app trên band mở lại khi bị người dùng thoát. */
        const val RELAUNCH_MS = 60_000L
        /** Đang dẫn đường: gọi lại app trên band mỗi 30 s dù đứng yên; có thông báo chen vào thì sau 8 s. */
        const val KEEP_ALIVE_MS = 30_000L
        const val NOTIF_READ_MS = 8_000L
        const val WAKE_CHECK_MS = 2_000L
        const val SPEED_INTERVAL_MS = 3000L
        /** App ẩn và không dẫn đường lâu hơn mức này → dịch vụ tự tắt. */
        const val IDLE_MS = 3 * 60_000L
        val DIST_RE = Regex("""^\s*([\d.,]+)\s*(m|km)\b""")
        /** Khoảng cách nằm giữa câu ("Trong 150 m rẽ trái"). */
        val DIST_ANY = Regex("""(?<![\w.,])([\d.,]+)\s*(m|km)\b""")
        /** Dòng thời gian đến: "12 phút · 3,4 km · 21:05" hoặc "Đến nơi lúc 7:04". */
        val ETA_RE = Regex("""\d{1,2}:\d{2}|phút|Đến nơi""")
        /** Tách động từ và tên đường trong câu của Maps: "<động từ> (vào|về hướng|về|lên|theo|tới|đến) <đường>". */
        val MAPS_SPLIT = Regex("""^(.*?)\s*\b(vào|về hướng|về|lên|theo|tới|đến|đi theo)\s+(.+)$""", RegexOption.IGNORE_CASE)
        val COMPASS = Regex("""^(Bắc|Nam|Đông|Tây)(\s+(Bắc|Nam|Đông|Tây))?$""", RegexOption.IGNORE_CASE)
        /** Màn chờ trên band. */
        const val IDLE_INS = "Đã kết nối"
        const val IDLE_SUB = "Chọn điểm đến trên điện thoại"
        @Volatile var running = false
        @Volatile var bandReady = false
        /** Mi Fitness từ chối vì app trên band ký khác chứng chỉ với APK (vừa đổi khoá ký): phải cài lại app trên band (cài đè được). */
        @Volatile var sigMismatch = false
        @Volatile var lastLog = ""
        /** Tiến độ 0..1 đang hiện trên band. */
        @Volatile var progress = 0f
        /** Ảnh bản đồ band đang hiện (khung cuối đã gửi xong); null = band đang ở dạng chữ. */
        @Volatile var lastFrame: android.graphics.Bitmap? = null
        /** MapsNotificationListener gọi khi điện thoại có thông báo mới (không đọc nội dung). */
        @Volatile var onPhoneNotification: (() -> Unit)? = null
        /** Trạng thái dẫn đường gần nhất, để màn hình chính xem trước. */
        @Volatile var state = NavState()
        /** Tuyến / điểm đến / vị trí gần nhất cho bản đồ xem trước trên điện thoại. */
        @Volatile var routePts: List<DoubleArray>? = null
        @Volatile var destLatLon: DoubleArray? = null
        @Volatile var routeInfo = ""
        /** Các bước rẽ của tuyến hiện tại (màn dẫn đường trên điện thoại). */
        @Volatile var steps: List<Geo.Step> = emptyList()
        @Volatile var lastLatLon: DoubleArray? = null
    }
}

/** Những gì đang hiện trên band (bản sao phía điện thoại). */
data class NavState(val ins: String = "", val dist: String = "", val street: String = "", val eta: String = "",
                    val icon: String? = null, val speed: Int = -1, val navigating: Boolean = false, val destName: String = "",
                    val lim: Int = 0, val cam: String = "",
                    /** Dẫn đường nội bộ (tuyến OSRM): bước tiếp theo, còn lại, vị trí để màn hình điện thoại vẽ. */
                    val internal: Boolean = false, val turnIcon: String = "", val nextIns: String = "", val nextIcon: String = "", val nextDist: String = "",
                    val remainM: Double = 0.0, val remainS: Double = 0.0, val arriveAt: String = "",
                    val lat: Double = 0.0, val lon: Double = 0.0, val bearing: Float = 0f, val offRoute: Boolean = false, val arrived: Boolean = false)
