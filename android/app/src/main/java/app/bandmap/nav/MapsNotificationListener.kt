package app.bandmap.nav

import android.app.Notification
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.util.Base64
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import app.bandmap.map.IndexedPng
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Đọc thông báo dẫn đường của Google Maps và chuyển thành chỉ dẫn gửi lên band.
 * Google Maps khi dẫn đường hiện thông báo liên tục: title = "200 m" hoặc "Rẽ phải vào …",
 * text = tên đường / chỉ dẫn, subText = "12 phút · 3,4 km · 21:05". Cấu trúc thay đổi theo phiên bản
 * nên chỉ lấy chuỗi, không cố phân tích sâu; icon lớn là mũi tên rẽ → thu về ICON_PX px, PNG 16 mức xám, base64.
 *
 * Người dùng phải bật quyền truy cập thông báo cho BandMap (Cài đặt → Thông báo → Truy cập thông báo).
 */
class MapsNotificationListener : NotificationListenerService() {
    override fun onListenerConnected() { bound = true; Log.i(NavService.TAG, "listener Maps đã gắn") }
    override fun onListenerDisconnected() { bound = false; Log.i(NavService.TAG, "listener Maps bị gỡ") }
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName != MAPS_PKG) {
            // chỉ báo "có thông báo" để NavService gọi BandMap trên band về sau đó; không đọc nội dung
            if (sbn.packageName != packageName && !sbn.isOngoing) NavService.onPhoneNotification?.invoke()
            return
        }
        val ex = sbn.notification.extras
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
        val text = ex.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""
        val sub = ex.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString() ?: ""
        val big = ex.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString() ?: ""
        // Android 16 "thông báo đang diễn ra": shortCriticalText (chữ ngắn trên thanh trạng thái, thường là khoảng cách), infoText
        val short = ex.getCharSequence("android.shortCriticalText")?.toString() ?: ""
        val info = ex.getCharSequence(Notification.EXTRA_INFO_TEXT)?.toString() ?: ""
        val prog = ex.getInt(Notification.EXTRA_PROGRESS, 0); val progMax = ex.getInt(Notification.EXTRA_PROGRESS_MAX, 0)
        // Maps đổi cấu trúc theo phiên bản: ghi lại toàn bộ để đối chiếu khi band hiện sai
        val views = runCatching { viewTexts(sbn.notification) }.getOrDefault(emptyList())
        Log.i(NavService.TAG, "maps: title=[$title] text=[$text] sub=[$sub] big=[$big] short=[$short] info=[$info] prog=$prog/$progMax ongoing=${sbn.isOngoing} largeIcon=${sbn.notification.getLargeIcon() != null} views=$views keys=${ex.keySet().joinToString(",")}")
        if (title.isBlank() && text.isBlank() && views.isEmpty()) return
        // Tự bật dịch vụ khi Google Maps bắt đầu dẫn đường (thông báo ongoing), nếu người dùng cho phép
        if (sbn.isOngoing && !NavService.running && Settings(this).autoStart) {
            runCatching { startForegroundService(Intent(this, NavService::class.java)) }
                .onFailure { android.util.Log.w(NavService.TAG, "không tự bật được dịch vụ: $it") }
        }
        val icon = runCatching { iconPng(sbn.notification) }.getOrNull()
        // giữ lại tin mới nhất: dịch vụ vừa được bật (từ nền) sẽ phát lại khi band sẵn sàng, không mất chỉ dẫn đầu
        lastNav = Intent(ACTION_NAV).setPackage(packageName)
            .putExtra("title", title).putExtra("text", text).putExtra("sub", sub).putExtra("big", big).putExtra("short", short).putExtra("info", info).putExtra("views", views.toTypedArray())
            .putExtra("progress", prog).putExtra("progressMax", progMax).putExtra("ongoing", sbn.isOngoing).putExtra("icon", icon)
        lastNavAt = System.currentTimeMillis()
        sendBroadcast(Intent(ACTION_NAV).setPackage(packageName)
            .putExtra("title", title).putExtra("text", text).putExtra("sub", sub).putExtra("big", big).putExtra("short", short).putExtra("info", info).putExtra("views", views.toTypedArray())
            .putExtra("progress", ex.getInt(Notification.EXTRA_PROGRESS, 0)).putExtra("progressMax", ex.getInt(Notification.EXTRA_PROGRESS_MAX, 0))
            .putExtra("ongoing", sbn.isOngoing).putExtra("icon", icon))
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.packageName != MAPS_PKG) return
        lastNav = null
        sendBroadcast(Intent(ACTION_NAV).setPackage(packageName).putExtra("removed", true))
    }

    /** Dựng giao diện tuỳ chỉnh của thông báo (Maps dùng RemoteViews riêng) để đọc chữ và ảnh bên trong. */
    private fun inflate(n: Notification): View? {
        val rv = n.bigContentView ?: n.contentView
            ?: runCatching { Notification.Builder.recoverBuilder(this, n).createBigContentView() }.getOrNull()
            ?: runCatching { Notification.Builder.recoverBuilder(this, n).createContentView() }.getOrNull()
            ?: return null
        return runCatching { rv.apply(this, FrameLayout(this)) }.getOrNull()
    }

    private fun walk(v: View, f: (View) -> Unit) { f(v); if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i), f) }

    /** Các dòng chữ trong giao diện tuỳ chỉnh (khi extras trống hoặc thiếu khoảng cách). */
    private fun viewTexts(n: Notification): List<String> {
        val root = inflate(n) ?: return emptyList()
        val out = ArrayList<String>()
        walk(root) { if (it is TextView) { val t = it.text?.toString()?.trim().orEmpty(); if (t.isNotEmpty() && t !in out) out.add(t) } }
        return out
    }

    /** Ảnh lớn nhất trong giao diện tuỳ chỉnh (mũi tên rẽ), khi thông báo không có largeIcon. */
    private fun iconFromViews(n: Notification): Drawable? {
        val root = inflate(n) ?: return null
        var best: Drawable? = null; var area = 0
        walk(root) { v ->
            if (v is ImageView) { val d = v.drawable ?: return@walk; val a = d.intrinsicWidth * d.intrinsicHeight; if (a > area) { area = a; best = d } }
        }
        return best
    }

    /** Mũi tên rẽ (largeIcon hoặc ảnh trong giao diện tuỳ chỉnh) → PNG 16 mức xám, mũi tên trắng nền đen, base64 (~1 KB). */
    private fun iconPng(n: Notification): String? {
        val d = n.getLargeIcon()?.loadDrawable(this) ?: iconFromViews(n) ?: return null
        val bmp = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, ICON_PX, ICON_PX); d.draw(Canvas(bmp))
        val px = IntArray(ICON_PX * ICON_PX); bmp.getPixels(px, 0, ICON_PX, 0, 0, ICON_PX, ICON_PX)
        val opaque = px.count { (it ushr 24) > 40 }
        val out = IntArray(px.size)
        if (opaque > px.size * 7 / 10) {
            // ảnh đặc (mũi tên trắng trên ô xanh của Maps): điểm sáng → trắng, nền màu → đen
            for (i in px.indices) { val p = px[i]; val l = ((p shr 16 and 255) * 299 + (p shr 8 and 255) * 587 + (p and 255) * 114) / 1000; out[i] = if (l > 150) -1 else 0xFF000000.toInt() }
        } else {
            // hình trên nền trong suốt (mũi tên tối hoặc trắng): lấy theo độ đục, bỏ màu gốc
            for (i in px.indices) { val a = px[i] ushr 24; out[i] = 0xFF000000.toInt() or (a shl 16) or (a shl 8) or a }
        }
        return Base64.encodeToString(IndexedPng.encode(IndexedPng.toGray(out, 1f), ICON_PX, ICON_PX), Base64.NO_WRAP)
    }

    companion object {
        /** Hệ thống đã gắn dịch vụ chưa. HyperOS từ chối gắn khi BandMap chưa được "Tự khởi chạy" (log "MIUILOG- Reject service"). */
        @Volatile var bound = false
        /** Chỉ dẫn Maps mới nhất (cùng tiến trình với NavService) và lúc nhận. */
        @Volatile var lastNav: Intent? = null
        @Volatile var lastNavAt = 0L
        const val ICON_PX = 110
        const val MAPS_PKG = "com.google.android.apps.maps"
        const val ACTION_NAV = "app.bandmap.NAV_UPDATE"
    }
}
