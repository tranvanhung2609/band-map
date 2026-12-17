package app.bandmap

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import app.bandmap.nav.NavService
import app.bandmap.ui.ConnectFragment
import app.bandmap.ui.HomeFragment
import app.bandmap.ui.SettingsFragment
import app.bandmap.ui.TabBar

/**
 * Màn hình chính: 3 tab Trang chủ / Kết nối / Cài đặt, vẽ tràn viền;
 * phần khoét camera / tai thỏ / island và thanh điều hướng được chừa bằng inset.
 * Điều khiển bằng adb: am start -f 0x10008000 -n app.bandmap/.MainActivity --ez autoStart true [--es navIns ... --es navDist ...]
 */
class MainActivity : AppCompatActivity() {
    private val tabs = listOf(
        TabBar.Tab(TAB_HOME, R.drawable.ic_home, "Trang chủ"),
        TabBar.Tab(TAB_CONNECT, R.drawable.ic_link, "Kết nối"),
        TabBar.Tab(TAB_SETTINGS, R.drawable.ic_settings, "Cài đặt"))
    private lateinit var tabBar: TabBar
    /** Chọn tệp nhật ký Mi Fitness (.zip) → nạp khoá ghép nối ngay trong app. */
    private val logPicker = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) app.bandmap.ui.BandSetup.importLog(this, uri) }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        // tràn viền: nội dung vẽ dưới thanh trạng thái / vùng khoét, rồi chừa inset
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT; window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 28) window.attributes.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        setContentView(R.layout.activity_main)
        val container = findViewById<View>(R.id.container)
        val card = findViewById<View>(R.id.tab_card)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { _, ins ->
            val bars = ins.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            container.setPadding(bars.left, bars.top, bars.right, bars.bottom + dp(76))
            (card.layoutParams as android.widget.FrameLayout.LayoutParams).apply { bottomMargin = bars.bottom + dp(10); leftMargin = dp(28) + bars.left; rightMargin = dp(28) + bars.right }
            card.requestLayout()
            WindowInsetsCompat.CONSUMED
        }
        tabBar = findViewById(R.id.tab_bar)
        tabBar.setTabs(tabs)
        tabBar.onSelect = { id, old -> show(id, old) }
        if (s == null) tabBar.select(TAB_HOME, animate = false) else tabBar.restore(s.getInt("tab", TAB_HOME))
        ensurePermissions()
        if (intent?.getBooleanExtra("autoStart", false) == true) start(intent)
        if (intent?.hasExtra("openDest") == true) startActivity(Intent(this, app.bandmap.ui.DestinationActivity::class.java).putExtras(intent))   // thử bằng adb
        if (s == null && intent?.hasExtra("openNav") == true) startActivity(Intent(this, app.bandmap.ui.NavActivity::class.java))
        if (s == null) afterLaunch()
    }

    /** Vừa cập nhật xong hoặc vừa bấm thông báo cập nhật: lần hiện này không mở thêm popup. */
    private var skipCheck = false

    /** Sau khi mở: báo nếu vừa cập nhật xong (và gợi ý cập nhật app trên band nếu gói kèm theo mới hơn), mở bảng cập nhật khi bấm thông báo. Kiểm tra bản mới nằm ở onStart. */
    private fun afterLaunch() {
        app.bandmap.ui.AppUpdater.cancelNotification(this); app.bandmap.ui.AppUpdater.schedule(this)
        val from = app.bandmap.ui.AppUpdater.justUpdated(this)
        when {
            from != null -> {
                skipCheck = true
                app.bandmap.ui.Kit.toast(this, "Đã cập nhật BandMap $from → ${app.bandmap.ui.AppUpdater.current(this)}")
                if (app.bandmap.ui.BandApp.updatable(this)) findViewById<View>(R.id.root).postDelayed({ if (!isDestroyed) app.bandmap.ui.BandSetup.install(this) }, 1500)
            }
            intent?.getBooleanExtra("update", false) == true -> { skipCheck = true; app.bandmap.ui.AppUpdater.run(this) }
        }
    }

    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); o.putInt("tab", tabBar.selected) }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent); setIntent(intent)
        if (intent.getBooleanExtra("autoStart", false)) start(intent)
        if (intent.hasExtra("openDest")) startActivity(Intent(this, app.bandmap.ui.DestinationActivity::class.java).putExtras(intent))
        if (intent.hasExtra("openNav")) startActivity(Intent(this, app.bandmap.ui.NavActivity::class.java))
        if (intent.getBooleanExtra("update", false)) { skipCheck = true; app.bandmap.ui.AppUpdater.cancelNotification(this); app.bandmap.ui.AppUpdater.run(this) }
    }

    /** Chuyển tab từ fragment khác (ô "Tuỳ chỉnh giao diện", "Band"). */
    fun selectTab(id: Int) = tabBar.select(id)

    fun pickLog() { runCatching { logPicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "text/plain", "application/octet-stream")) }.onFailure { app.bandmap.ui.Kit.error(this, "Không mở được trình chọn tệp") } }

    /** Làm tươi màn đang hiện sau khi thiết lập đổi (nạp khoá, cài app, đổi thiết bị). */
    fun refreshCurrent() { (supportFragmentManager.findFragmentById(R.id.container) as? Refreshable)?.takeIf { (it as Fragment).view != null }?.refreshUi() }
    interface Refreshable { fun refreshUi() }

    /** Mở màn con trong tab (có nút lùi / vuốt lùi), thanh tab vẫn hiện. */
    fun push(f: Fragment) {
        supportFragmentManager.beginTransaction().setCustomAnimations(R.anim.slide_in_right, R.anim.slide_out_left, R.anim.slide_in_left, R.anim.slide_out_right)
            .replace(R.id.container, f).addToBackStack(null).commit()
    }

    private fun show(id: Int, old: Int) {
        supportFragmentManager.popBackStack(null, androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE)
        val f: Fragment = when (id) { TAB_CONNECT -> ConnectFragment(); TAB_SETTINGS -> SettingsFragment(); else -> HomeFragment() }
        val forward = id > old
        val tr = supportFragmentManager.beginTransaction()
        if (old >= 0) tr.setCustomAnimations(if (forward) R.anim.slide_in_right else R.anim.slide_in_left, if (forward) R.anim.slide_out_left else R.anim.slide_out_right)
        tr.replace(R.id.container, f).commit()
    }

    /** Dịch vụ nền tự chạy khi mở app (nối Mi Fitness, "Sẵn sàng"); khi app ẩn và không dẫn đường, dịch vụ tự tắt sau vài phút. */
    override fun onStart() {
        super.onStart(); ensureService(true)
        if (skipCheck) skipCheck = false else app.bandmap.ui.AppUpdater.checkOnOpen(this) { refreshCurrent() }
    }
    override fun onStop() { super.onStop(); if (NavService.running) runCatching { startService(Intent(this, NavService::class.java).putExtra("appVisible", false)) } }
    private fun ensureService(visible: Boolean) {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        runCatching { startForegroundService(Intent(this, NavService::class.java).putExtra("appVisible", visible)) }
    }
    override fun onRequestPermissionsResult(rc: Int, p: Array<out String>, g: IntArray) { super.onRequestPermissionsResult(rc, p, g); ensureService(true) }

    private fun start(src: Intent?) {
        val i = Intent(this, NavService::class.java)
        src?.extras?.let { i.putExtras(it) }
        startForegroundService(i)
    }

    private fun ensurePermissions() {
        val need = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.BLUETOOTH_CONNECT)
        if (Build.VERSION.SDK_INT >= 33) need += Manifest.permission.POST_NOTIFICATIONS
        val missing = need.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object { const val TAB_HOME = 0; const val TAB_CONNECT = 1; const val TAB_SETTINGS = 2 }
}
