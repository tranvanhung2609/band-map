package app.bandmap.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import app.bandmap.DirectLinkActivity
import app.bandmap.MainActivity
import app.bandmap.R
import app.bandmap.XmsProbeActivity
import app.bandmap.nav.NavService
import app.bandmap.nav.Settings

/**
 * Kết nối: thiết bị + trạng thái, xem trước, ô "App trên band" và "Thiết bị",
 * nhóm thao tác (kiểm tra kết nối, cài/cập nhật app lên band, nạp nhật ký), hướng dẫn, công cụ kỹ thuật.
 */
class ConnectFragment : Fragment(R.layout.fragment_connect), MainActivity.Refreshable {
    private lateinit var st: Settings
    private lateinit var tileFw: Tile
    private lateinit var tileDid: Tile
    private lateinit var install: GroupItem
    private lateinit var key: GroupItem
    private lateinit var lastLog: Row
    private val receiver = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { refreshLive() } }

    override fun onViewCreated(v: View, s: Bundle?) {
        val ctx = requireContext(); st = Settings(ctx)
        tileFw = Tile(v.findViewById(R.id.tile_fw), R.drawable.ic_download, R.color.accent, "App trên band") { BandSetup.install(ctx) }
        tileDid = Tile(v.findViewById(R.id.tile_did), R.drawable.ic_watch, R.color.purple, "Thiết bị") { editDid() }
        v.findViewById<View>(R.id.change_device).setOnClickListener { editDid() }
        val g = Group(v.findViewById(R.id.actions))
        g.item(R.drawable.ic_link, "Kiểm tra kết nối") { BandSetup.ping(ctx) }
        install = g.item(R.drawable.ic_download, "Cài / cập nhật app lên band") { BandSetup.install(ctx) }
        key = g.item(R.drawable.ic_file, "Lấy nhật ký từ Mi Fitness") { LogGuideSheet.show(ctx) }
        g.item(R.drawable.ic_watch, "Thiết bị hỗ trợ", "Band 10") {
            Sheet(ctx, "Thiết bị hỗ trợ", "Xiaomi Smart Band 10 (212×520), kết nối qua Mi Fitness.\n\nCác band / đồng hồ Xiaomi khác chạy Vela có thể dùng được nhưng chưa thử.", R.drawable.ic_watch, R.color.purple).primary("Đóng").show()
        }
        g.item(R.drawable.ic_help, "Hướng dẫn kết nối") {
            Sheet(ctx, "Hướng dẫn kết nối", icon = R.drawable.ic_help)
                .step(1, "Lấy nhật ký từ Mi Fitness để có khoá ghép nối. Chỉ làm một lần, hoặc khi band được ghép lại.")
                .step(2, "Cài app lên band. Điện thoại nối thẳng tới band khoảng một phút, Mi Fitness tạm mất kết nối rồi tự nối lại.")
                .step(3, "Bấm Kiểm tra kết nối: BandMap phải tự mở trên band.")
                .step(4, "Về Trang chủ, chọn điểm đến và bắt đầu.")
                .secondary("Đóng").primary("Lấy nhật ký") { LogGuideSheet.show(ctx) }.show()
        }
        val tech = v.findViewById<LinearLayout>(R.id.tech)
        tech.addView(Kit.section(ctx, "Kỹ thuật"))
        Row(tech, R.drawable.ic_bluetooth, R.color.muted, "Nối trực tiếp (thủ công)", "Liệt kê app, gửi tin thử") { startActivity(Intent(ctx, DirectLinkActivity::class.java)) }
        Row(tech, R.drawable.ic_search, R.color.muted, "Thăm dò XMS", "Kiểm tra dịch vụ Mi Fitness") { startActivity(Intent(ctx, XmsProbeActivity::class.java)) }
        lastLog = Row(tech, R.drawable.ic_list, R.color.muted, "Nhật ký gần nhất", "—")
        refreshUi()
    }

    override fun onResume() {
        super.onResume()
        requireContext().registerReceiver(receiver, IntentFilter(NavService.ACTION_LOG).apply { addAction(NavService.ACTION_STATE) }, if (Build.VERSION.SDK_INT >= 33) Context.RECEIVER_NOT_EXPORTED else 0)
        refreshUi()
    }
    override fun onPause() { runCatching { requireContext().unregisterReceiver(receiver) }; super.onPause() }

    override fun refreshUi() {
        val ctx = context ?: return
        val up = BandApp.updatable(ctx); val none = BandApp.installed(ctx) == null
        tileFw.set(subtitle = BandApp.status(ctx), color = if (up || none) R.color.orange else R.color.muted)
        tileDid.set(subtitle = "Mã ${st.did}")
        install.value(if (up) "Có bản mới" else BandApp.bundled(ctx)?.name ?: "", if (up) R.color.orange else R.color.muted)
        val ok = BandSetup.hasKey(ctx)
        key.value(if (ok) "Đã có khoá" else "Chưa có khoá", if (ok) R.color.muted else R.color.orange)
        refreshLive()
    }

    /** Phần đổi liên tục theo dịch vụ: trạng thái nối, màn band, dòng nhật ký. */
    private fun refreshLive() {
        val v = view ?: return; val ctx = requireContext()
        val bad = NavService.running && NavService.sigMismatch
        val ready = NavService.running && NavService.bandReady && !bad
        v.findViewById<TextView>(R.id.dev_state).text = if (bad) "Cần cài lại app trên band" else if (ready) "Sẵn sàng" else if (NavService.running) "Đang nối Mi Fitness…" else "Chưa chạy dịch vụ"
        v.findViewById<View>(R.id.dev_dot).backgroundTintList = android.content.res.ColorStateList.valueOf(ctx.getColor(if (ready) R.color.green else if (NavService.running) R.color.orange else R.color.muted))
        v.findViewById<BandPreviewView>(R.id.preview).apply { settings = st; mapMode = st.mode == "map" && NavService.state.navigating && NavService.state.internal && NavService.lastFrame != null /* theo Google Maps band chỉ dạng chữ */; frame = NavService.lastFrame; progress = NavService.progress; state = BandPreviewView.live() }
        lastLog.subtitle(NavService.lastLog.ifBlank { "Chưa có" })
    }

    private fun editDid() {
        val ctx = requireContext()
        val sh = Sheet(ctx, "Mã thiết bị (did)", "Số định danh của band trong Mi Fitness. Chỉ đổi khi dùng band khác.", R.drawable.ic_watch, R.color.purple)
        val e = sh.input(st.did, InputType.TYPE_CLASS_NUMBER, "Ví dụ ${NavService.DEFAULT_DID}")
        sh.secondary("Huỷ").primary("Lưu", close = false) {
            val d = e.text.toString().trim()
            if (d.length < 6) { e.error = "Mã gồm ít nhất 6 chữ số"; return@primary }
            sh.dismiss(); st.did = d; refreshUi(); Kit.toast(ctx, "Đã lưu mã thiết bị")
        }.show()
    }
}
