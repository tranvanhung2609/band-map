package app.bandmap.miwear

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import app.bandmap.log.DeviceCreds

/**
 * Phiên nối thẳng tới band dùng một lần (SPP): nạp khoá đã lưu, xác thực, chạy việc rồi ngắt.
 * Dùng cho màn "Ứng dụng trên đồng hồ" (liệt kê / xoá app). Mi Fitness tự nối lại sau khi ngắt.
 */
object BandLink {
    private fun prefs(ctx: Context): android.content.SharedPreferences {
        val mk = MasterKey.Builder(ctx).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        return EncryptedSharedPreferences.create(ctx, "creds", mk, EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV, EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
    }

    /** Lưu khoá lấy từ nhật ký (mã hoá). */
    fun save(ctx: Context, c: DeviceCreds) { check(prefs(ctx).edit().putString("mac", c.mac).putString("key", c.encryptKey).putString("did", c.did).putString("model", c.model).putString("name", c.name).commit()) }

    fun creds(ctx: Context): DeviceCreds? = runCatching {
        val p = prefs(ctx)
        val mac = p.getString("mac", null); val key = p.getString("key", null)
        if (mac == null || key == null) null else DeviceCreds(mac, key, p.getString("did", null), p.getString("model", null), p.getString("name", null))
    }.getOrNull()

    /**
     * Nối, gọi [work] khi đã xác thực (work tự gọi done() khi xong để ngắt), báo [onEnd] với lỗi nếu có.
     * Thử lại [retries] lần vì Mi Fitness có thể đang giữ kênh.
     */
    fun run(ctx: Context, log: (String) -> Unit, retries: Int = 2, onEnd: (String?) -> Unit, work: (MiWearSession, done: () -> Unit) -> Unit) {
        val main = Handler(Looper.getMainLooper())
        val end = { e: String? -> main.post { onEnd(e) }; Unit }   // luôn báo ở main thread
        val c = creds(ctx)
        if (c == null) { end("Chưa có khoá ghép nối: nạp nhật ký Mi Fitness ở tab Kết nối trước."); return }
        var left = retries; var finished = false; var closing = false
        fun attempt() {
            val s = MiWearSession(ctx, c, LinkKind.SPP, log)
            s.onAuthenticated = { work(s) { closing = true; s.close(); if (!finished) { finished = true; end(null) } } }
            s.onClosed = { r ->
                if (!finished && !closing) {
                    if (left > 0 && r != "AUTH_KEY_REJECTED") { left--; log("nối lại sau 1 s (còn $left)"); main.postDelayed({ attempt() }, 1000) }
                    else { finished = true; end("Không nối được band: $r") }
                }
            }
            s.connect()
        }
        attempt()
    }
}
