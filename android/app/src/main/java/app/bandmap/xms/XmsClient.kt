package app.bandmap.xms

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.xiaomi.xms.wearable.IWearableInterface
import com.xiaomi.xms.wearable.Status
import com.xiaomi.xms.wearable.auth.IPermissionCallback
import com.xiaomi.xms.wearable.auth.Permission
import com.xiaomi.xms.wearable.message.IMessageCallback
import com.xiaomi.xms.wearable.node.INodeCallback
import com.xiaomi.xms.wearable.node.IWearAppLaunchedCallback
import com.xiaomi.xms.wearable.node.Node
import java.util.ArrayDeque

/**
 * Kênh điện thoại → band qua Mi Fitness (dịch vụ XMS). Trên Band 10 kênh này chỉ đi một chiều
 * (Mi Fitness bỏ mọi gói type 20 từ band), nhưng ổn định và không tranh kênh SPP.
 *
 * Dùng: `ready { ... }` bind + xin quyền + tìm band; `send(bytes)` xếp hàng, gửi tuần tự (mỗi tin chờ onMessageSent
 * rồi mới gửi tin kế) vì Mi Fitness gửi qua một kênh Bluetooth duy nhất.
 */
class XmsClient(private val ctx: Context, private val wearPkg: String, private val log: (String) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private var svc: IWearableInterface? = null
    /** did của band; lấy từ getConnectedNodes, nếu Mi Fitness trả rỗng thì dùng did đã lưu (từ log Mi Fitness). */
    var did: String? = null
    val isBound get() = svc != null
    private val queue = ArrayDeque<Pair<ByteArray, ((Boolean) -> Unit)?>>()
    private var sending = false
    var onReady: (() -> Unit)? = null
    /** Kết quả thật của mỗi lần gửi / mở app, để màn hình không báo "đã đồng bộ" khi Mi Fitness từ chối. */
    var onStatus: ((Status) -> Unit)? = null

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(n: ComponentName, b: IBinder) {
            svc = IWearableInterface.Stub.asInterface(b)
            log("XMS: đã nối Mi Fitness, api=${runCatching { svc?.serviceApiLevel }.getOrNull()}")
            requestPermissionThenNodes()
        }
        override fun onServiceDisconnected(n: ComponentName) { svc = null; log("XMS: mất kết nối Mi Fitness") }
    }

    fun bind(): Boolean {
        val i = Intent("com.xiaomi.wearable.XMS_WEARABLE_SERVICE").setPackage("com.xiaomi.wearable")
        val ok = ctx.bindService(i, conn, Context.BIND_AUTO_CREATE)
        if (!ok) log("XMS: bindService thất bại (Mi Fitness chưa cài?)")
        return ok
    }

    fun unbind() { runCatching { ctx.unbindService(conn) }; svc = null }

    private fun requestPermissionThenNodes() {
        val s = svc ?: return
        val d = did ?: ""
        try {
            s.requestPermission(d, arrayOf(Permission.DEVICE_MANAGER), object : IPermissionCallback.Stub() {
                override fun onPermissionGranted(g: Array<Permission>) { log("XMS: quyền ✔"); main.post { nodes() } }
                override fun onFailure(st: Status) { log("XMS: quyền ✘ ${st.describe()}"); main.post { nodes() } }
            })
        } catch (e: Exception) { log("XMS: requestPermission lỗi $e"); nodes() }
    }

    private fun nodes() {
        val s = svc ?: return
        try {
            s.getConnectedNodes(object : INodeCallback.Stub() {
                override fun onNodesConnected(l: MutableList<Node>) {
                    if (l.isNotEmpty()) { did = l.first().id; log("XMS: band ${l.first().name} (${did})") }
                    else log("XMS: getConnectedNodes rỗng, dùng did đã lưu: $did")
                    main.post { onReady?.invoke() }
                }
                override fun onFailure(st: Status) { log("XMS: getConnectedNodes ✘ ${st.describe()}"); main.post { onReady?.invoke() } }
            })
        } catch (e: Exception) { log("XMS: nodes lỗi $e"); onReady?.invoke() }
    }

    fun launchWearApp(cb: ((Boolean) -> Unit)? = null) {
        val s = svc ?: return log("XMS: chưa nối").also { cb?.invoke(false) }
        val d = did ?: return log("XMS: chưa có did").also { cb?.invoke(false) }
        try {
            s.launchWearApp(d, wearPkg, object : IWearAppLaunchedCallback.Stub() {
                override fun onWearAppLaunched(st: Status) { log("XMS: mở app trên band: ${st.describe()}"); main.post { onStatus?.invoke(st); cb?.invoke(st.isSuccess) } }
            })
        } catch (e: Exception) { log("XMS: launch lỗi $e"); cb?.invoke(false) }
    }

    /** Xếp hàng một tin; cb(true) khi Mi Fitness báo đã gửi. */
    fun send(bytes: ByteArray, cb: ((Boolean) -> Unit)? = null) {
        main.post { queue.add(bytes to cb); pump() }
    }

    val pending get() = queue.size

    private fun pump() {
        if (sending) return
        val (bytes, cb) = queue.poll() ?: return
        val s = svc; val d = did
        if (s == null || d == null) { log("XMS: bỏ tin, chưa sẵn sàng"); cb?.invoke(false); return }
        sending = true
        val timeout = Runnable { log("XMS: gửi quá hạn 8 s"); sending = false; cb?.invoke(false); pump() }
        main.postDelayed(timeout, 8000)
        try {
            s.sendMessage(d, bytes, object : IMessageCallback.Stub() {
                override fun onMessageSent(st: Status) {
                    main.post {
                        main.removeCallbacks(timeout)
                        if (!st.isSuccess) log("XMS: gửi ✘ ${st.describe()}")
                        onStatus?.invoke(st); sending = false; cb?.invoke(st.isSuccess); pump()
                    }
                }
            })
        } catch (e: Exception) {
            main.removeCallbacks(timeout); log("XMS: sendMessage lỗi $e"); sending = false; cb?.invoke(false); pump()
        }
    }
}
