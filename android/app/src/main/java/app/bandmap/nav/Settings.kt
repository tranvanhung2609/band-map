package app.bandmap.nav

import android.content.Context
import android.content.Intent
import org.json.JSONObject

/**
 * Cài đặt người dùng (SharedPreferences "settings"), dùng chung cho màn hình Cài đặt, NavService và bản xem trước.
 * Mỗi lần đổi gọi [save] → phát [ACTION_CHANGED] để NavService đẩy cấu hình mới lên band ({type:'cfg'}).
 */
class Settings(ctx: Context) {
    private val p = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val app = ctx.applicationContext

    /** "text" = chữ (mặc định), "map" = ảnh bản đồ + chỉ dẫn gọn. */
    var mode: String get() = p.getString("mode", "text")!!; set(v) = put { putString("mode", v) }
    /** Cỡ chữ: 0 nhỏ, 1 mặc định, 2 lớn. */
    var size: Int get() = p.getInt("size", 1); set(v) = put { putInt("size", v) }
    var showClock: Boolean get() = p.getBoolean("clock", true); set(v) = put { putBoolean("clock", v) }
    var showEta: Boolean get() = p.getBoolean("eta", true); set(v) = put { putBoolean("eta", v) }
    /** Giữ màn hình band sáng khi đang dẫn đường. */
    var keepOn: Boolean get() = p.getBoolean("keepOn", true); set(v) = put { putBoolean("keepOn", v) }
    var showSpeed: Boolean get() = p.getBoolean("speed", true); set(v) = put { putBoolean("speed", v) }
    /** Rung khi còn ≤ N m tới chỗ rẽ; 0 = tắt. */
    var vibrateM: Int get() = p.getInt("vib", 200); set(v) = put { putInt("vib", v) }
    /** Tự bật dịch vụ khi Google Maps bắt đầu dẫn đường. */
    var autoStart: Boolean get() = p.getBoolean("auto", true); set(v) = put { putBoolean("auto", v) }
    var zoom: Int get() = p.getInt("zoom", 16); set(v) = put { putInt("zoom", v) }
    /** did của band (Mi Fitness getConnectedNodes thường rỗng nên phải lưu). */
    var did: String get() = p.getString("did", NavService.DEFAULT_DID)!!; set(v) = put { putString("did", v) }

    val scale: Float get() = when (size) { 0 -> 0.85f; 2 -> 1.15f; else -> 1f }

    /** Cấu hình gửi lên band; RPK áp dụng ngay. */
    fun toBandJson(): JSONObject = JSONObject().put("type", "cfg").put("scale", scale.toDouble())
        .put("clock", showClock).put("eta", showEta).put("speed", showSpeed).put("keepOn", keepOn).put("mode", mode)

    /** Về mặc định phần hiển thị; giữ mã thiết bị (did) để không mất kết nối với band. */
    fun reset() { val d = did; put { clear(); putString("did", d) } }

    private fun put(f: android.content.SharedPreferences.Editor.() -> Unit) {
        p.edit().apply(f).apply()
        app.sendBroadcast(Intent(ACTION_CHANGED).setPackage(app.packageName))
    }

    companion object { const val ACTION_CHANGED = "app.bandmap.SETTINGS_CHANGED" }
}
