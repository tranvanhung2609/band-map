package app.bandmap.ui

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.FileProvider
import app.bandmap.MainActivity
import app.bandmap.R
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Cập nhật app từ GitHub Releases (bản do CI build khi đẩy tag v*).
 *
 *  • Mở app: có bản mới → popup "Có bản X" (Để sau / Cập nhật) + dòng Cài đặt chuyển màu cam.
 *  • Không mở app: lịch nền 6 giờ một lần, có bản mới → thông báo; bấm vào mở bảng cập nhật.
 *  • Bấm → bảng dưới có vòng tròn tiến độ tải; tải xong giao APK cho trình cài hệ thống (người dùng xác nhận một lần).
 *  • Hệ thống thay app xong gửi MY_PACKAGE_REPLACED → [Replaced] mở lại BandMap (hoặc thông báo "bấm để mở" nếu HyperOS chặn
 *    mở từ nền); cài đặt và khoá band giữ nguyên vì cùng chữ ký. Nếu app trên band cũ hơn gói kèm theo thì gợi ý cập nhật band.
 *  • Kho riêng tư thì cần token GitHub (prefs "nav", khoá ghToken); kho công khai không cần.
 */
object AppUpdater {
    private const val REPO = "tranvanhung2609/band-map"
    private const val API = "https://api.github.com/repos/$REPO/releases/latest"
    private const val CHANNEL = "update"
    private const val NOTIF_ID = 7
    private const val CHECK_EVERY = 6 * 3600_000L
    private const val OPEN_EVERY = 15 * 60_000L
    private const val SNOOZE = 12 * 3600_000L
    private const val JOB_ID = 71
    private val main = Handler(Looper.getMainLooper())

    class Release(val tag: String, val version: String, val notes: String, val apkUrl: String, val apkName: String, val size: Long)

    fun current(ctx: Context): String = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "0" }.getOrDefault("0")
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("nav", 0)
    private fun token(ctx: Context): String = prefs(ctx).getString("ghToken", "") ?: ""
    /** Bản mới đã biết từ lần kiểm tra gần nhất (để dòng Cài đặt hiện "Có bản X" ngay, không cần mạng). */
    fun available(ctx: Context): String? = prefs(ctx).getString("updAvail", null)?.takeIf { compare(it, current(ctx)) > 0 }

    /** So "1.2.10" với "1.2.9" theo từng số. Dương khi a mới hơn b. */
    fun compare(a: String, b: String): Int {
        val pa = a.trimStart('v').split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val pb = b.trimStart('v').split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(pa.size, pb.size)) { val d = (pa.getOrNull(i) ?: 0) - (pb.getOrNull(i) ?: 0); if (d != 0) return d }
        return 0
    }

    private fun open(ctx: Context, url: String, accept: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 30000; c.instanceFollowRedirects = true
        c.setRequestProperty("Accept", accept); c.setRequestProperty("User-Agent", "BandMap")
        token(ctx).takeIf { it.isNotBlank() }?.let { c.setRequestProperty("Authorization", "Bearer $it") }
        return c
    }

    /** Hỏi GitHub bản mới nhất (luồng nền). Lỗi → message tiếng Việt. */
    fun fetchLatest(ctx: Context, cb: (Release?, String?) -> Unit) {
        Thread {
            val r = runCatching {
                val c = open(ctx, API, "application/vnd.github+json")
                val code = c.responseCode
                if (code == 404) error("Không tìm thấy bản phát hành (kho riêng tư cần token GitHub, hoặc chưa có Release nào)")
                if (code == 401 || code == 403) error("GitHub từ chối (mã $code): kiểm tra token")
                if (code != 200) error("GitHub trả mã $code")
                val j = JSONObject(c.inputStream.bufferedReader().readText())
                val assets = j.optJSONArray("assets")
                var apk: JSONObject? = null
                if (assets != null) for (i in 0 until assets.length()) { val a = assets.getJSONObject(i); if (a.optString("name").endsWith(".apk")) { apk = a; break } }
                val a = apk ?: error("Bản ${j.optString("tag_name")} chưa có tệp APK (CI chưa build xong?)")
                Release(j.optString("tag_name"), j.optString("tag_name").trimStart('v'), j.optString("body"), a.optString("url"), a.optString("name"), a.optLong("size"))
            }
            r.onSuccess { rel -> prefs(ctx).edit().putString("updAvail", if (compare(rel.version, current(ctx)) > 0) rel.version else null)
                .putLong("updCheckAt", System.currentTimeMillis()).apply() }   // chỉ tính khi hỏi được; mất mạng thì lần mở sau hỏi lại
            main.post { r.fold({ cb(it, null) }, { cb(null, it.message ?: it.toString()) }) }
        }.start()
    }

    /** Tải APK về cache (API asset với Accept octet-stream để kho riêng tư cũng tải được), báo tiến độ 0..1. */
    fun download(ctx: Context, rel: Release, progress: (Float) -> Unit, done: (File?, String?) -> Unit) {
        Thread {
            val out = File(ctx.cacheDir, "update.apk")
            val r = runCatching {
                val c = open(ctx, rel.apkUrl, "application/octet-stream")
                if (c.responseCode != 200) error("Tải lỗi, mã ${c.responseCode}")
                val total = if (c.contentLengthLong > 0) c.contentLengthLong else rel.size
                c.inputStream.use { inp -> out.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024); var got = 0L; var last = 0L
                    while (true) { val n = inp.read(buf); if (n < 0) break; o.write(buf, 0, n); got += n
                        if (total > 0 && got - last > 128 * 1024) { last = got; val p = got.toFloat() / total; main.post { progress(p) } } }
                } }
                if (out.length() < 1_000_000) error("Tệp tải về quá nhỏ (${out.length()} B)")
                out
            }
            main.post { r.fold({ done(it, null) }, { out.delete(); done(null, it.message ?: it.toString()) }) }
        }.start()
    }

    /** Giao APK cho trình cài hệ thống; Android 8+ cần quyền "Cài ứng dụng không rõ nguồn" cho BandMap (hệ thống tự hỏi). Trả về false khi còn thiếu quyền. */
    fun install(ctx: Context, apk: File): Boolean {
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            ctx.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return false
        }
        prefs(ctx).edit().putString("updFrom", current(ctx)).apply()      // để bản mới biết vừa được cập nhật
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", apk)
        ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
        return true
    }

    /** Kho riêng tư: nhập token GitHub (fine-grained, chỉ quyền đọc Contents của kho). Lưu trong prefs, không rời máy ngoài gọi api.github.com. */
    fun tokenSheet(ctx: Context) {
        val sh = Sheet(ctx, "Token GitHub", "Chỉ cần khi kho band-map ở chế độ riêng tư. Tạo ở GitHub → Settings → Developer settings → Fine-grained tokens, chỉ cấp quyền đọc Contents cho kho này.", R.drawable.ic_lock)
        val e = sh.input(token(ctx), android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD, "github_pat_…")
        sh.secondary("Huỷ").primary("Lưu") {
            prefs(ctx).edit().putString("ghToken", e.text.toString().trim()).apply()
            Kit.toast(ctx, if (e.text.isBlank()) "Đã xoá token" else "Đã lưu token"); run(ctx)
        }.show()
    }

    /** Luồng đầy đủ trong một bảng dưới: kiểm tra → "Có bản X" → vòng tròn tiến độ tải → trình cài hệ thống. */
    fun run(ctx: Context) {
        val sh = Sheet(ctx, "Cập nhật ứng dụng", "Đang kiểm tra bản mới trên GitHub…", R.drawable.ic_download).progress().show()
        popup = sh
        fetchLatest(ctx) { rel, err ->
            if (!sh.isShowing) return@fetchLatest
            sh.clear()
            if (rel == null) { sh.message(err).secondary("Token GitHub") { tokenSheet(ctx) }.primary("Thử lại") { run(ctx) }; return@fetchLatest }
            val cur = current(ctx)
            val newer = compare(rel.version, cur) > 0
            val mb = if (rel.size > 0) " · %.0f MB".format(rel.size / 1048576.0) else ""
            sh.message((if (newer) "Có bản ${rel.version} (đang dùng $cur)$mb" else "Bạn đang dùng bản mới nhất ($cur). Bản trên GitHub: ${rel.version}$mb") +
                notes(rel))
            sh.secondary("Đóng").primary(if (newer) "Tải và cài" else "Cài lại bản này", close = false) { downloadAndInstall(ctx, sh, rel) }
        }
    }

    private fun downloadAndInstall(ctx: Context, sh: Sheet, rel: Release) {
        sh.clear().message(null).title("Đang tải bản ${rel.version}").locked(true).keepScreenOn()
        val ring = sh.ring("Đang kết nối tới GitHub…")
        val mb = if (rel.size > 0) "%.0f MB".format(rel.size / 1048576.0) else rel.apkName
        download(ctx, rel, { p -> ring.set(p, "Đang tải $mb · không tắt màn hình") }) { f, e ->
            sh.locked(false)
            if (f == null) { sh.clear().title("Cập nhật ứng dụng").message("Tải lỗi: $e").secondary("Đóng").primary("Thử lại") { run(ctx) }; return@download }
            ring.done("Đã tải xong. Xác nhận cài đặt, app sẽ tự mở lại.")
            sh.title("Cài bản ${rel.version}")
            if (!install(ctx, f)) {
                ring.done("Cho phép BandMap cài ứng dụng rồi bấm Cài đặt.")
                sh.primary("Cài đặt", close = false) { if (install(ctx, f)) sh.dismiss() }
            } else sh.secondary("Đóng").primary("Cài lại", close = false) { install(ctx, f) }
        }
    }

    // ---- tự kiểm tra + thông báo ----

    private var popup: Sheet? = null

    /**
     * Gọi mỗi lần app ra màn hình: hỏi GitHub (cách nhau ≥ 15 phút; đang biết có bản mới thì hỏi luôn), có bản mới → popup "Có bản X".
     * Bấm "Để sau" thì bản đó im 12 giờ. Đang dẫn đường thì không chen popup vào.
     */
    fun checkOnOpen(act: MainActivity, onResult: () -> Unit) {
        val p = prefs(act)
        if (popup?.isShowing == true || app.bandmap.nav.NavService.state.navigating) return
        if (available(act) == null && System.currentTimeMillis() - p.getLong("updCheckAt", 0) < OPEN_EVERY) return
        fetchLatest(act.applicationContext) { rel, err ->
            if (rel == null) { Log.i("BandMap", "[cập nhật] kiểm tra lỗi: $err"); return@fetchLatest }
            if (act.isDestroyed) return@fetchLatest
            onResult()
            val newer = compare(rel.version, current(act)) > 0
            Log.i("BandMap", "[cập nhật] GitHub ${rel.version}, đang dùng ${current(act)}${if (newer) " → có bản mới" else ""}")
            val snoozed = p.getString("updSnooze", "") == rel.version && System.currentTimeMillis() - p.getLong("updSnoozeAt", 0) < SNOOZE
            val visible = act.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
            if (newer && !snoozed && visible && popup?.isShowing != true && !app.bandmap.nav.NavService.state.navigating) showPopup(act, rel)
        }
    }

    private fun showPopup(ctx: Context, rel: Release) {
        cancelNotification(ctx)
        val mb = if (rel.size > 0) " · %.0f MB".format(rel.size / 1048576.0) else ""
        val sh = Sheet(ctx, "Có bản BandMap ${rel.version}", "Đang dùng ${current(ctx)}$mb. Cài đặt và khoá band được giữ nguyên." + notes(rel), R.drawable.ic_download)
        sh.secondary("Để sau") { prefs(ctx).edit().putString("updSnooze", rel.version).putLong("updSnoozeAt", System.currentTimeMillis()).apply() }
            .primary("Cập nhật", close = false) { downloadAndInstall(ctx, sh, rel) }
        popup = sh.show()
    }

    /** Ghi chú phát hành, bỏ dòng liên kết GitHub tự sinh. */
    private fun notes(rel: Release) = rel.notes.lines().filter { it.isNotBlank() && "Full Changelog" !in it }.joinToString("\n").take(400).let { if (it.isBlank()) "" else "\n\n$it" }

    /** Đặt lịch kiểm tra nền 6 giờ một lần (khi có mạng), kể cả lúc không mở app. */
    fun schedule(ctx: Context) {
        val js = ctx.getSystemService(JobScheduler::class.java)
        if (js.getPendingJob(JOB_ID) != null) return
        runCatching { js.schedule(JobInfo.Builder(JOB_ID, ComponentName(ctx, CheckJob::class.java)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPeriodic(CHECK_EVERY).setPersisted(true).build()) }
            .onFailure { Log.w("BandMap", "[cập nhật] không đặt được lịch: $it") }
    }

    /** Kiểm tra nền: có bản mới → thông báo (mỗi phiên bản một lần), bấm vào mở bảng cập nhật. */
    class CheckJob : JobService() {
        override fun onStartJob(params: JobParameters): Boolean {
            val ctx = applicationContext; val p = prefs(ctx)
            fetchLatest(ctx) { rel, err ->
                if (rel == null) Log.i("BandMap", "[cập nhật] kiểm tra nền lỗi: $err")
                else if (compare(rel.version, current(ctx)) > 0 && p.getString("updNotified", "") != rel.version) {
                    p.edit().putString("updNotified", rel.version).apply(); notify(ctx, rel)
                }
                jobFinished(params, false)
            }
            return true
        }
        override fun onStopJob(params: JobParameters) = false
    }

    private fun nm(ctx: Context) = (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).also {
        if (it.getNotificationChannel(CHANNEL) == null) it.createNotificationChannel(NotificationChannel(CHANNEL, "Cập nhật BandMap", NotificationManager.IMPORTANCE_DEFAULT))
    }

    private fun notify(ctx: Context, rel: Release) {
        val open = PendingIntent.getActivity(ctx, 11, Intent(ctx, MainActivity::class.java).putExtra("update", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(ctx, CHANNEL).setSmallIcon(R.drawable.ic_download).setColor(ctx.getColor(R.color.accent))
            .setContentTitle("Có bản BandMap ${rel.version}").setContentText("Bấm để tải và cài")
            .setContentIntent(open).setAutoCancel(true).build()
        runCatching { nm(ctx).notify(NOTIF_ID, n) }
    }
    fun cancelNotification(ctx: Context) = runCatching { nm(ctx).cancel(NOTIF_ID) }

    /** Bản mới vừa khởi động lần đầu sau khi cập nhật? Dọn APK tạm, trả về bản cũ để báo "Đã cập nhật từ X lên Y". */
    fun justUpdated(ctx: Context): String? {
        val p = prefs(ctx); val from = p.getString("updFrom", null) ?: return null
        if (from == current(ctx)) return null              // người dùng huỷ cài → giữ cờ, chờ lần sau
        p.edit().remove("updFrom").remove("updAvail").apply()
        File(ctx.cacheDir, "update.apk").delete()
        return from
    }

    /** Hệ thống gửi MY_PACKAGE_REPLACED cho bản mới ngay sau khi cài xong → mở lại app. HyperOS có thể chặn mở màn hình từ nền, nên kèm thông báo "bấm để mở". */
    class Replaced : BroadcastReceiver() {
        override fun onReceive(ctx: Context, i: Intent) {
            if (i.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
            if (prefs(ctx).getString("updFrom", null) == null) return        // cài bằng adb/tay thì thôi, không tự bật
            val open = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val n = Notification.Builder(ctx, CHANNEL).setSmallIcon(R.drawable.ic_check).setColor(ctx.getColor(R.color.green))
                .setContentTitle("BandMap đã cập nhật lên ${current(ctx)}").setContentText("Bấm để mở lại")
                .setContentIntent(PendingIntent.getActivity(ctx, 12, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)).setAutoCancel(true).build()
            runCatching { nm(ctx).notify(NOTIF_ID, n) }
            runCatching { ctx.startActivity(open) }.onFailure { Log.i("BandMap", "[cập nhật] không mở được từ nền: $it") }
        }
    }
}
