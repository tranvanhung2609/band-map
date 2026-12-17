package app.bandmap.ui

import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import androidx.fragment.app.Fragment
import app.bandmap.MainActivity
import app.bandmap.R
import app.bandmap.nav.Settings

/** Tab Cài đặt: danh sách nhóm; mỗi dòng hiện luôn giá trị đang dùng, bấm mở bảng dưới (Sheet) hoặc màn con. */
class SettingsFragment : Fragment(R.layout.fragment_list), MainActivity.Refreshable {
    private lateinit var st: Settings
    private lateinit var guide: GroupItem
    private lateinit var look: GroupItem
    private lateinit var keep: GroupItem
    private lateinit var apps: GroupItem
    private lateinit var update: GroupItem

    override fun onViewCreated(v: View, s: Bundle?) {
        val ctx = requireContext(); st = Settings(ctx)
        header(v, "Cài đặt", back = false)
        val list = v.findViewById<LinearLayout>(R.id.list)

        list.addView(Kit.section(ctx, "Thiết bị & điều hướng"))
        val g1 = Kit.group(list)
        guide = g1.item(R.drawable.ic_navigate, "Chỉ dẫn trên đường", color = R.color.accent) { guideSheet() }
        look = g1.item(R.drawable.ic_palette, "Tuỳ chỉnh giao diện", color = R.color.orange) { main().push(UiSettingsFragment()) }
        keep = g1.item(R.drawable.ic_shield, "Duy trì kết nối", color = R.color.teal) { keepSheet() }

        list.addView(Kit.section(ctx, "Ứng dụng & dữ liệu"))
        val g2 = Kit.group(list)
        apps = g2.item(R.drawable.ic_apps, "Ứng dụng trên band", color = R.color.green) { main().push(AppsFragment()) }
        g2.item(R.drawable.ic_lock, "Quyền riêng tư & dữ liệu", color = R.color.purple) { privacySheet() }
        g2.item(R.drawable.ic_help, "Hỗ trợ", color = R.color.pink) {
            Sheet(ctx, "Cách dùng", icon = R.drawable.ic_help, color = R.color.pink)
                .step(1, "Tab Kết nối: lấy nhật ký Mi Fitness rồi cài app lên band. Chỉ làm một lần.")
                .step(2, "Trang chủ: chạm \"Bạn muốn đi đâu?\", tìm địa điểm hoặc nhấn giữ trên bản đồ.")
                .step(3, "Chọn phương tiện và tuyến, bấm Bắt đầu. Chỉ dẫn hiện đồng thời trên điện thoại và band.")
                .step(4, "Muốn dùng Google Maps: cấp quyền Truy cập thông báo, rồi dẫn đường trong Google Maps như bình thường.")
                .step(5, "Đổi kiểu Chữ / Bản đồ trên band ở Tuỳ chỉnh giao diện.")
                .primary("Đã hiểu").show()
        }
        update = g2.item(R.drawable.ic_download, "Cập nhật ứng dụng", version(), R.color.accent) { AppUpdater.run(ctx) }
        g2.item(R.drawable.ic_info, "Giới thiệu ứng dụng", version(), R.color.muted) {
            Sheet(ctx, "BandMap ${version()}", "Đưa chỉ dẫn đường đi lên Xiaomi Smart Band 10 qua Mi Fitness. Không tài khoản, không thu thập dữ liệu.\n\nApp trên band: ${BandApp.installed(ctx) ?: "chưa cài"}\nBản đồ: OpenStreetMap, VersaTiles, MapLibre\nTìm địa điểm: Nominatim, Overpass\nTuyến đường: OSRM", R.drawable.ic_info, R.color.muted)
                .primary("Đóng").show()
        }
        refreshUi()
    }

    override fun onResume() { super.onResume(); refreshUi() }
    override fun onRequestPermissionsResult(rc: Int, p: Array<out String>, g: IntArray) = refreshUi()

    override fun refreshUi() {
        val ctx = context ?: return
        guide.value(if (st.vibrateM > 0) "Rung ${st.vibrateM} m" else "Không rung")
        look.value(if (st.mode == "map") "Bản đồ" else "Chữ")
        val ok = Sys.battOk(ctx) && Sys.autostartOk(ctx)
        keep.value(if (ok) "Đã thiết lập" else "Cần thiết lập", if (ok) R.color.muted else R.color.orange)
        val up = BandApp.updatable(ctx)
        apps.value(if (up) "Có bản mới" else BandApp.installed(ctx) ?: "", if (up) R.color.orange else R.color.muted)
        val av = AppUpdater.available(ctx)
        update.value(if (av != null) "Có bản $av" else version(), if (av != null) R.color.orange else R.color.muted)
    }

    private fun guideSheet() {
        Sheet(requireContext(), "Chỉ dẫn trên đường", icon = R.drawable.ic_navigate)
            .toggle(R.drawable.ic_vibrate, R.color.pink, "Rung khi sắp rẽ", "Khoảng cách chỉnh ở Tuỳ chỉnh giao diện", st.vibrateM > 0) { st.vibrateM = if (it) 200 else 0 }
            .toggle(R.drawable.ic_speed, R.color.red, "Tốc độ và biển giới hạn", "Hiện trên band khi đang đi", st.showSpeed) { st.showSpeed = it }
            .toggle(R.drawable.ic_brightness, R.color.orange, "Giữ màn hình band sáng", "Tốn pin band hơn", st.keepOn) { st.keepOn = it }
            .toggle(R.drawable.ic_map, R.color.green, "Theo Google Maps", "Tự chuyển lên band khi Google Maps dẫn đường", st.autoStart) { st.autoStart = it }
            .primary("Xong").onClose { refreshUi() }.show()
    }

    private fun keepSheet() {
        val ctx = requireContext()
        fun state(ok: Boolean, yes: String, no: String) = if (ok) yes to R.color.green else no to R.color.orange
        val b = state(Sys.battOk(ctx), "Đã bật", "Chưa bật"); val a = state(Sys.autostartOk(ctx), "Đã xác nhận", "Chưa xác nhận")
        Sheet(ctx, "Duy trì kết nối", "Giữ BandMap chạy khi màn hình điện thoại tắt.", R.drawable.ic_shield, R.color.teal)
            .action(R.drawable.ic_battery, R.color.green, "Bỏ qua tối ưu pin", value = b.first, valueColor = b.second) { Sys.battery(ctx) }
            .action(R.drawable.ic_auto, R.color.accent, "Tự khởi chạy", "Xác nhận ở Trang chủ, mục Chạy ổn định", a.first, a.second) { Sys.autostart(ctx) }
            .action(R.drawable.ic_info, R.color.muted, "Thông tin ứng dụng") { Sys.appInfo(ctx) }.show()
    }

    private fun privacySheet() {
        val ctx = requireContext()
        fun perm(ok: Boolean) = if (ok) "Đã cấp" else "Chưa cấp"
        fun c(ok: Boolean) = if (ok) R.color.green else R.color.orange
        Sheet(ctx, "Quyền riêng tư & dữ liệu", "Điểm đến và khoá ghép nối chỉ lưu trên điện thoại này. Khi tìm đường, toạ độ được gửi tới các dịch vụ bản đồ OpenStreetMap / OSRM.", R.drawable.ic_lock, R.color.purple)
            .action(R.drawable.ic_bell, R.color.red, "Truy cập thông báo", "Chỉ đọc thông báo Google Maps", perm(Sys.notifOk(ctx)), c(Sys.notifOk(ctx))) { Sys.notif(ctx) }
            .action(R.drawable.ic_locate, R.color.accent, "Vị trí", "Dẫn đường và tốc độ", perm(Sys.locOk(ctx)), c(Sys.locOk(ctx))) { Sys.location(this) }
            .action(R.drawable.ic_delete, R.color.red, "Xoá lịch sử", "Điểm đến gần đây và bộ nhớ đệm bản đồ") { clearSheet() }.show()
    }

    private fun clearSheet() {
        val ctx = requireContext()
        Sheet(ctx, "Xoá lịch sử?", "Xoá các điểm đến gần đây và bộ nhớ đệm bản đồ. Địa điểm đã lưu (dấu sao) được giữ lại.", R.drawable.ic_delete, R.color.red)
            .secondary("Huỷ").danger("Xoá") {
                val p = ctx.getSharedPreferences("nav", 0)
                p.edit().apply { remove("recent"); p.all.keys.filter { it.startsWith("addr:") }.forEach { remove(it) } }.apply()
                val dir = java.io.File(ctx.cacheDir, "tiles"); Thread { dir.deleteRecursively() }.start()
                Kit.toast(ctx, "Đã xoá lịch sử")
            }.show()
    }

    private fun version() = requireContext().let { it.packageManager.getPackageInfo(it.packageName, 0).versionName ?: "" }
    private fun main() = requireActivity() as MainActivity
}
