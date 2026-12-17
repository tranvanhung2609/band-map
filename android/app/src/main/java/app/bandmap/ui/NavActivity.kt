package app.bandmap.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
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
import app.bandmap.nav.TurnArrow

/**
 * Màn dẫn đường trên điện thoại: bản đồ xoay theo hướng đi, thẻ rẽ (mũi tên, khoảng cách, chỉ dẫn),
 * "Tiếp theo", biển giới hạn + tốc độ, thanh dưới Giờ đến · Thời gian · Quãng đường, X để dừng.
 * Dữ liệu lấy từ NavService (dẫn đường nội bộ), cập nhật qua ACTION_STATE.
 */
class NavActivity : AppCompatActivity() {
    private lateinit var map: GlMap
    private var routeKey = 0
    private var stepsOpen = false
    private var arrival: Sheet? = null
    private val receiver = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { render() } }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_nav)
        map = findViewById(R.id.map)
        map.centerY = 0.68f; map.zoom = 17f; map.tilt = 45.0; map.rotateWithUser = true; map.follow = true
        val top = findViewById<View>(R.id.top); val bottom = findViewById<View>(R.id.bottom)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { _, ins ->
            val b = ins.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            (top.layoutParams as android.widget.FrameLayout.LayoutParams).topMargin = dp(12) + b.top
            (bottom.layoutParams as android.widget.FrameLayout.LayoutParams).bottomMargin = dp(12) + b.bottom
            WindowInsetsCompat.CONSUMED
        }
        findViewById<View>(R.id.recenter).setOnClickListener { map.zoom = 17f; map.follow = true }
        map.onFollowChanged = { f -> findViewById<View>(R.id.recenter).alpha = if (f) 0.5f else 1f }
        findViewById<View>(R.id.stop).setOnClickListener {
            Sheet.confirmStop(this) { stopAndLeave() }
        }
        findViewById<View>(R.id.expand).setOnClickListener { toggleSteps() }
        bottom.setOnClickListener { toggleSteps() }
    }

    private fun toggleSteps() {
        stepsOpen = !stepsOpen; Kit.tick(map)
        android.transition.TransitionManager.beginDelayedTransition(findViewById(R.id.root), android.transition.AutoTransition().setOrdering(android.transition.TransitionSet.ORDERING_TOGETHER).setDuration(200).excludeTarget(map, true).excludeChildren(map, true))
        findViewById<View>(R.id.expand).animate().rotation(if (stepsOpen) 0f else 180f).setDuration(200).start(); render()
    }

    private fun stopAndLeave() { startService(Intent(this, NavService::class.java).putExtra("stopNav", true)); finish() }

    /** Tới nơi: bảng kết thúc; dịch vụ tự dừng sau 15 s nên màn này giữ lại tới khi người dùng đóng. */
    private fun showArrival(name: String) {
        if (arrival != null) return
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        arrival = Sheet(this, "Đã đến nơi", name.ifBlank { "Bạn đã tới điểm đến." }, R.drawable.ic_flag, R.color.green)
            .primary("Kết thúc").onClose { if (!isFinishing) stopAndLeave() }.show()
    }

    override fun onStart() { super.onStart(); map.onStart() }
    override fun onStop() { map.onStop(); super.onStop() }
    override fun onDestroy() { arrival?.dismiss(); map.onDestroy(); super.onDestroy() }
    override fun onLowMemory() { super.onLowMemory(); map.onLowMemory() }
    override fun onResume() {
        super.onResume(); map.onResume()
        registerReceiver(receiver, IntentFilter(NavService.ACTION_STATE).apply { addAction(NavService.ACTION_LOG) }, if (Build.VERSION.SDK_INT >= 33) Context.RECEIVER_NOT_EXPORTED else 0)
        render()
    }
    override fun onPause() { map.onPause(); runCatching { unregisterReceiver(receiver) }; super.onPause() }

    private fun render() {
        val st = NavService.state
        if (arrival != null) return   // đã tới nơi: giữ nguyên màn cho tới khi đóng bảng
        if (!NavService.running || (!st.internal && st.destName.isBlank())) { finish(); return }
        // tuyến / điểm đến
        val pts = NavService.routePts
        val key = (pts?.size ?: 0) * 31 + (NavService.destLatLon?.hashCode() ?: 0)
        if (key != routeKey) { routeKey = key; map.routes = pts?.let { listOf(Triple(it, 0, true)) } ?: emptyList(); map.dest = NavService.destLatLon }
        if (st.lat != 0.0) map.setUser(st.lat, st.lon, st.bearing) else NavService.lastLatLon?.let { map.setUser(it[0], it[1], null) }
        // thẻ rẽ
        val arrow = findViewById<ImageView>(R.id.arrow)
        arrow.setImageBitmap(TurnArrow.bitmap(st.turnIcon.ifBlank { "straight" }, dp(64), 0xFFFFFFFF.toInt()))
        findViewById<TextView>(R.id.dist).apply { text = st.dist; visibility = if (st.dist.isBlank()) View.GONE else View.VISIBLE }
        findViewById<TextView>(R.id.ins).text = if (st.arrived) "Đã đến nơi" else if (st.offRoute) "Đang tìm lại tuyến…" else st.ins.ifBlank { "Đang định vị…" }
        val next = findViewById<View>(R.id.next_row)
        if (st.nextIns.isNotBlank() && !st.arrived) { next.visibility = View.VISIBLE; findViewById<ImageView>(R.id.next_arrow).setImageBitmap(TurnArrow.bitmap(st.nextIcon.ifBlank { "straight" }, dp(26), 0xFFFFFFFF.toInt())); findViewById<TextView>(R.id.next_text).text = "${st.nextDist}  ${st.nextIns}" } else next.visibility = View.GONE
        // tốc độ / biển / camera
        val lim = findViewById<TextView>(R.id.lim); if (st.lim > 0) { lim.visibility = View.VISIBLE; lim.text = st.lim.toString() } else lim.visibility = View.GONE
        findViewById<TextView>(R.id.speed).text = speedText(if (st.speed >= 0) st.speed else 0)
        val cam = findViewById<TextView>(R.id.cam); if (st.cam.isNotBlank()) { cam.visibility = View.VISIBLE; cam.text = "Camera ${st.cam}" } else cam.visibility = View.GONE
        // thanh dưới
        findViewById<TextView>(R.id.b_arrive).text = st.arriveAt.ifBlank { "--:--" }
        findViewById<TextView>(R.id.b_time).text = if (st.remainS > 0) Geo.fmtDur(st.remainS) else "-"
        findViewById<TextView>(R.id.b_dist).text = if (st.remainM > 0) Geo.fmtDist(st.remainM) else "-"
        if (st.arrived) { showArrival(st.destName); return }
        // danh sách bước (mở bằng mũi tên)
        val box = findViewById<LinearLayout>(R.id.steps)
        box.visibility = if (stepsOpen) View.VISIBLE else View.GONE
        if (stepsOpen) {
            box.removeAllViews()
            val total = NavService.steps.lastOrNull()?.atM ?: 0.0
            val along = total - st.remainM
            NavService.steps.filter { it.atM - along >= -30 }.take(8).forEach { s ->
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(dp(4), dp(8), dp(4), dp(8)) }
                row.addView(ImageView(this).apply { setImageBitmap(TurnArrow.bitmap(s.icon, dp(28), 0xFFFFFFFF.toInt())) }, LinearLayout.LayoutParams(dp(28), dp(28)))
                row.addView(TextView(this).apply { text = s.text; setTextColor(0xFFFFFFFF.toInt()); textSize = 15f; setPadding(dp(12), 0, dp(8), 0); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(TextView(this).apply { text = Geo.fmtDist(Math.max(0.0, s.atM - along)); setTextColor(0xFF9A9AA0.toInt()); textSize = 14f })
                box.addView(row)
            }
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
