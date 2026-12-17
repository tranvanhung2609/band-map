package app.bandmap

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.xiaomi.xms.wearable.IWearableInterface
import com.xiaomi.xms.wearable.Status
import com.xiaomi.xms.wearable.auth.IPermissionCallback
import com.xiaomi.xms.wearable.auth.Permission
import com.xiaomi.xms.wearable.message.IMessageCallback
import com.xiaomi.xms.wearable.message.IMessageListener
import com.xiaomi.xms.wearable.node.INodeCallback
import com.xiaomi.xms.wearable.node.IWearAppInstalledCallback
import com.xiaomi.xms.wearable.node.IWearAppLaunchedCallback
import com.xiaomi.xms.wearable.node.Node

/**
 * Bước thăm dò: app tự bind dịch vụ XMS của Mi Fitness và thử lần lượt
 * quyền → danh sách band → app trên band đã cài chưa → mở app → gửi tin.
 * Mỗi bước in nguyên mã Status để biết Mi Fitness chấp nhận app này tới đâu.
 */
class XmsProbeActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var out: TextView
    private var svc: IWearableInterface? = null
    private var did: String? = "2127930555" // id band của bạn (lấy từ log Mi Fitness); getConnectedNodes sẽ ghi đè nếu thấy
    /** Package của quick app trên band. Phải khớp với package trong manifest RPK. */
    private val wearPkg = "app.bandmap"

    private fun log(s: String) { android.util.Log.i("BandMapXms", s); ui.post { out.append(s + "\n") } }

    /** Thử tự động qua adb: am start -n app.bandmap/.MainActivity --ez autoXms true */
    private fun autoXms() {
        if (intent?.getBooleanExtra("autoXms", false) != true) return
        log("[adb] luồng XMS tự động")
        bind()
        ui.postDelayed({ perm() }, 2000)
        ui.postDelayed({ nodes() }, 4000)
        ui.postDelayed({ installed() }, 7000)
        ui.postDelayed({ listen() }, 9000)
        ui.postDelayed({ launch() }, 11000)
        ui.postDelayed({ send() }, 14000)
        ui.postDelayed({ send() }, 18000)
    }

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(n: ComponentName, b: IBinder) {
            svc = IWearableInterface.Stub.asInterface(b)
            log("✔ Đã nối XMS, api level = ${runCatching { svc?.serviceApiLevel }.getOrNull()}")
        }
        override fun onServiceDisconnected(n: ComponentName) { svc = null; log("✘ Mất kết nối XMS") }
    }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 48, 24, 24) }
        fun btn(t: String, f: () -> Unit) = root.addView(Button(this).apply { text = t; setOnClickListener { run { f() } } })
        btn("→ Đường trực tiếp: nạp log Mi Fitness, nối SPP/GATT, cài RPK") { startActivity(Intent(this, DirectLinkActivity::class.java)) }
        btn("1. Nối Mi Fitness (XMS)") { bind() }
        btn("2. Danh sách band") { nodes() }
        btn("3. Xin quyền data_manager") { perm() }
        btn("4. App trên band đã cài chưa?") { installed() }
        btn("5. Mở app trên band") { launch() }
        btn("6. Gửi tin thử") { send() }
        btn("7. Lắng nghe tin từ band") { listen() }
        out = TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 12f }
        root.addView(ScrollView(this).apply { addView(out) })
        setContentView(root)
        autoXms()
    }

    private fun guard(f: (IWearableInterface, String) -> Unit) {
        val s = svc ?: return log("Chưa nối XMS (bấm 1)")
        val d = did ?: return log("Chưa có band (bấm 2)")
        try { f(s, d) } catch (e: Exception) { log("Lỗi: $e") }
    }

    private fun bind() {
        val i = Intent("com.xiaomi.wearable.XMS_WEARABLE_SERVICE").setPackage("com.xiaomi.wearable")
        log("bindService → ${bindService(i, conn, Context.BIND_AUTO_CREATE)}")
    }

    private fun nodes() {
        val s = svc ?: return log("Chưa nối XMS (bấm 1)")
        s.getConnectedNodes(object : INodeCallback.Stub() {
            override fun onNodesConnected(l: MutableList<Node>) {
                log("Band: " + l.joinToString { "${it.name} (${it.id})" })
                l.firstOrNull()?.id?.let { did = it }
            }
            override fun onFailure(st: Status) = log("getConnectedNodes ✘ ${st.describe()}")
        })
    }

    private fun perm() = guard { s, d ->
        s.requestPermission(d, arrayOf(Permission.DEVICE_MANAGER), object : IPermissionCallback.Stub() {
            override fun onPermissionGranted(g: Array<Permission>) = log("Quyền ✔ " + g.joinToString { it.name })
            override fun onFailure(st: Status) = log("Quyền ✘ ${st.describe()}")
        })
    }

    private fun installed() = guard { s, d ->
        s.isWearAppInstalled(d, object : IWearAppInstalledCallback.Stub() {
            override fun onWearAppInstalled(b: Boolean) = log("App '$wearPkg' trên band: ${if (b) "ĐÃ CÀI" else "chưa cài"}")
            override fun onFailure(st: Status) = log("isWearAppInstalled ✘ ${st.describe()}")
        })
    }

    private fun launch() = guard { s, d ->
        s.launchWearApp(d, wearPkg, object : IWearAppLaunchedCallback.Stub() {
            override fun onWearAppLaunched(st: Status) = log("Mở app: ${st.describe()}")
        })
    }

    private fun send() = guard { s, d ->
        val msg = """{"type":"hello","t":${System.currentTimeMillis()}}""".toByteArray()
        s.sendMessage(d, msg, object : IMessageCallback.Stub() {
            override fun onMessageSent(st: Status) = log("Gửi: ${st.describe()}")
        })
    }

    private fun listen() = guard { s, d ->
        s.addListener(d, object : IMessageListener.Stub() {
            override fun onMessageReceived(from: String, data: ByteArray) = log("◀ ${String(data)}")
        }, object : IMessageCallback.Stub() {
            override fun onMessageSent(st: Status) = log("addListener: ${st.describe()}")
        })
    }

    override fun onDestroy() { runCatching { unbindService(conn) }; super.onDestroy() }
}
