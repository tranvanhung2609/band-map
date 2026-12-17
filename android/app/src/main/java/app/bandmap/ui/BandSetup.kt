package app.bandmap.ui

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import app.bandmap.MainActivity
import app.bandmap.R
import app.bandmap.log.LogImporter
import app.bandmap.miwear.BandLink
import app.bandmap.miwear.RpkInstaller
import app.bandmap.nav.NavService

/** Các bước thiết lập band ngay trong app: nạp nhật ký Mi Fitness (khoá ghép nối) và cài app BandMap lên band, có bảng tiến trình và kết quả. */
object BandSetup {
    private const val TAG = "BandMap"
    private val main = Handler(Looper.getMainLooper())

    fun hasKey(ctx: Context) = BandLink.creds(ctx) != null
    private fun btGranted(ctx: Context) = Build.VERSION.SDK_INT < 31 || ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    // ---- nạp nhật ký ----
    fun importLog(act: MainActivity, uri: Uri) {
        val sheet = Sheet(act, "Đang đọc nhật ký…", "Tìm khoá ghép nối trong tệp. Dữ liệu chỉ xử lí trên điện thoại.", R.drawable.ic_file).progress().locked(true).show()
        Thread {
            val r = runCatching { act.contentResolver.openInputStream(uri)!!.use { LogImporter.fromAny(it) } }
            // MAC phải khớp thiết bị Bluetooth đã ghép; không có thì lấy MAC hay gặp nhất trong log
            val bonded = if (btGranted(act)) runCatching { (act.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter.bondedDevices.map { it.address.uppercase() }.toSet() }.getOrDefault(emptySet()) else emptySet()
            val res = r.getOrNull()
            val mac = res?.macCandidates?.let { l -> l.firstOrNull { it.first in bonded } ?: l.firstOrNull() }?.first
            val creds = mac?.let { res.toCreds(it) }
            val saved = creds != null && runCatching { BandLink.save(act, creds) }.onFailure { Log.w(TAG, "lưu khoá lỗi: $it") }.isSuccess
            main.post {
                if (act.isDestroyed) return@post
                sheet.dismiss()
                when {
                    saved -> Sheet(act, "Đã lấy được khoá ghép nối", "Khoá được mã hoá và chỉ lưu trong BandMap." + (if (mac !in bonded) "\n\nĐịa chỉ band trong nhật ký chưa thấy ở danh sách Bluetooth đã ghép, kết nối có thể không thành công." else "") + "\n\nBước tiếp theo: cài app BandMap lên band.", R.drawable.ic_check, R.color.green)
                        .secondary("Để sau").primary("Cài lên band") { install(act) }.show()
                    else -> Sheet(act, if (r.isFailure) "Không đọc được tệp" else "Không tìm thấy khoá",
                        if (r.isFailure) "Hãy chọn đúng tệp .zip mới nhất trong Download/wearablelog." else "Mở Mi Fitness, kéo xuống để đồng bộ với band, rồi lưu nhật ký mới và chọn lại tệp mới nhất.", R.drawable.ic_warning, R.color.orange)
                        .secondary("Đóng").primary("Chọn tệp khác") { act.pickLog() }.show()
                }
                act.refreshCurrent()
            }
        }.start()
    }

    // ---- cài app lên band ----
    fun install(ctx: Context) {
        val b = BandApp.bundled(ctx)
        if (b == null) { Sheet(ctx, "Thiếu gói cài", "Bản BandMap này chưa kèm app cho band.", R.drawable.ic_warning, R.color.orange).primary("Đóng").show(); return }
        if (!hasKey(ctx)) {
            Sheet(ctx, "Cần khoá ghép nối", "Để cài app lên band, BandMap cần khoá ghép nối có trong nhật ký Mi Fitness. Chỉ phải lấy một lần.", R.drawable.ic_lock, R.color.orange)
                .secondary("Để sau").primary("Xem cách lấy") { LogGuideSheet.show(ctx) }.show()
            return
        }
        if (!btGranted(ctx)) { Sheet(ctx, "Cần quyền Bluetooth", "Cho phép BandMap dùng Thiết bị ở gần để nối tới band.", R.drawable.ic_bluetooth, R.color.orange).secondary("Để sau").primary("Mở cài đặt") { Sys.appInfo(ctx) }.show(); return }
        val old = BandApp.installed(ctx)
        if (NavService.state.navigating) { Sheet(ctx, "Đang dẫn đường", "Cài app sẽ làm band mất kết nối khoảng một phút. Hãy dừng dẫn đường trước.", R.drawable.ic_warning, R.color.orange).primary("Đã hiểu").show(); return }
        Sheet(ctx, if (old == null) "Cài BandMap ${b.name} lên band" else if (BandApp.updatable(ctx)) "Cập nhật app trên band" else "Cài lại app trên band",
            (if (old != null) "Trên band: $old   →   bản mới: ${b.name}\n\n" else "") + "Điện thoại nối thẳng tới band trong khoảng một phút. Mi Fitness tạm mất kết nối rồi tự nối lại.", R.drawable.ic_download)
            .secondary("Huỷ").primary(if (BandApp.updatable(ctx)) "Cập nhật" else "Cài") { runInstall(ctx) }.show()
    }

    private fun runInstall(ctx: Context) {
        val sheet = Sheet(ctx, "Đang cài lên band", "Đang nối band…", R.drawable.ic_watch).progress().locked(true).keepScreenOn().show()
        var attempt = 0; var installed: String? = null; var error: String? = null
        val log = { m: String -> Log.i(TAG, "[cài] $m"); Unit }
        val bytes = ctx.assets.open("bandmap.rpk").use { it.readBytes() }
        // kênh có thể đứt giữa chừng: BandLink tự nối lại, band cho gửi tiếp từ chỗ dở; kết quả của lần nối cũ bị bỏ qua (attempt)
        BandLink.run(ctx, log, retries = 4, onEnd = { err ->
            attempt++
            sheet.dismiss()
            val ver = installed
            if (ver != null) {
                BandApp.setInstalled(ctx, ver)
                Sheet(ctx, "Đã cài BandMap $ver", "Mi Fitness sẽ tự nối lại với band sau khoảng một phút, rồi bạn có thể bắt đầu dẫn đường.", R.drawable.ic_check, R.color.green).primary("Xong").show()
            } else Sheet(ctx, "Chưa cài được", explain(err ?: error ?: ""), R.drawable.ic_warning, R.color.orange).secondary("Đóng").primary("Thử lại") { runInstall(ctx) }.show()
            (Kit.activity(ctx) as? MainActivity)?.refreshCurrent()
        }) { s, done ->
            val mine = ++attempt
            sheet.message(if (mine == 1) "Đã nối band. Đang gửi gói cài, hãy để band gần điện thoại…" else "Kết nối bị ngắt, đang gửi tiếp…")
            RpkInstaller(s, log).install(bytes, onProgress = {}) { r ->
                if (mine != attempt) return@install
                r.onSuccess { m -> installed = "v" + (m.versionName ?: m.versionCode) }.onFailure { error = it.message }
                done()
            }
        }
    }

    /** Mã lỗi nội bộ → lời giải thích có việc để làm; mã gốc để cuối cho dễ tra. */
    fun explain(err: String): String = when {
        "AUTH_KEY_REJECTED" in err -> "Khoá ghép nối không còn đúng (band đã ghép lại). Hãy lấy nhật ký Mi Fitness mới ở tab Kết nối."
        "BLUETOOTH_DISABLED" in err -> "Bluetooth đang tắt. Bật Bluetooth rồi thử lại."
        "khoá ghép nối" in err -> err
        "REJECTED" in err -> "Band từ chối gói cài. Kiểm tra pin và bộ nhớ của band rồi thử lại.\n\nMã: $err"
        else -> "Không giữ được kết nối với band. Đưa band lại gần, vuốt tắt Mi Fitness rồi thử lại." + if (err.isNotBlank()) "\n\nMã: $err" else ""
    }

    /** Mở app trên band qua Mi Fitness để kiểm tra kết nối. */
    fun ping(ctx: Context) {
        if (!Sys.locOk(ctx)) return Kit.error(ctx, "Cần quyền vị trí để chạy dịch vụ kết nối")
        val i = Intent(ctx, NavService::class.java)
        if (NavService.running) ctx.startService(i.putExtra("launch", true)) else ctx.startForegroundService(i)
        Kit.toast(ctx, "Đang mở BandMap trên band…", R.drawable.ic_watch, R.color.accent)
    }
}
