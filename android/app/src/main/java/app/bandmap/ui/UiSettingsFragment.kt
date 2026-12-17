package app.bandmap.ui

import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import app.bandmap.MainActivity
import app.bandmap.R
import app.bandmap.nav.Settings

/** Cài đặt "Tuỳ chỉnh giao diện": Chữ / Bản đồ với xem trước mẫu và các mục bên phải. */
class UiSettingsFragment : Fragment(R.layout.fragment_settings) {
    private lateinit var st: Settings
    private lateinit var preview: BandPreviewView
    private lateinit var rowsBox: LinearLayout
    private val rows = mutableMapOf<String, Row>()
    private lateinit var segment: Segment

    override fun onViewCreated(v: View, s: Bundle?) {
        val ctx = requireContext(); st = Settings(ctx)
        v.findViewById<View>(R.id.back).setOnClickListener { parentFragmentManager.popBackStack() }
        v.findViewById<View>(R.id.device).setOnClickListener { (activity as? MainActivity)?.selectTab(MainActivity.TAB_CONNECT) }
        preview = v.findViewById(R.id.preview); preview.settings = st
        rowsBox = v.findViewById(R.id.rows)
        segment = Segment(v.findViewById(R.id.seg), v.findViewById(R.id.seg_thumb), v.findViewById(R.id.seg_text), v.findViewById(R.id.seg_map), st.mode == "map") { st.mode = if (it) "map" else "text"; buildRows() }
        v.findViewById<View>(R.id.reset).setOnClickListener {
            Sheet(ctx, "Khôi phục mặc định?", "Kiểu hiển thị, cỡ chữ, rung và các thông tin trên band trở về như ban đầu.", R.drawable.ic_refresh, R.color.orange)
                .secondary("Huỷ").primary("Khôi phục") { st.reset(); segment.set(st.mode == "map"); buildRows(); Kit.toast(ctx, "Đã về mặc định") }.show()
        }
        buildRows()
    }

    /** Danh sách mục theo chế độ (Bản đồ có thêm mục "Bản đồ" ở đầu). */
    private fun buildRows() {
        rowsBox.removeAllViews(); rows.clear()
        val ctx = requireContext()
        if (st.mode == "map") rows["zoom"] = Row(rowsBox, R.drawable.ic_map, R.color.accent, "Bản đồ", "") { choose(R.drawable.ic_map, R.color.accent, "Mức phóng bản đồ", listOf("Xa (15)", "Vừa (16)", "Gần (17)", "Rất gần (18)"), st.zoom - 15) { st.zoom = 15 + it; render() } }
        rows["size"] = Row(rowsBox, R.drawable.ic_text, R.color.orange, "Cỡ chữ", "") { choose(R.drawable.ic_text, R.color.orange, "Cỡ chữ", listOf("Nhỏ", "Mặc định", "Lớn"), st.size) { st.size = it; render() } }
        rows["info"] = Row(rowsBox, R.drawable.ic_clock, R.color.teal, "Thông tin", "") {
            Sheet(ctx, "Thông tin hiển thị", icon = R.drawable.ic_clock, color = R.color.teal)
                .toggle(R.drawable.ic_clock, R.color.teal, "Giờ", "Đồng hồ ở đầu màn hình", st.showClock) { st.showClock = it; render() }
                .toggle(R.drawable.ic_flag, R.color.green, "Giờ đến · còn lại", "Thời gian và quãng đường tới đích", st.showEta) { st.showEta = it; render() }
                .primary("Xong").show()
        }
        rows["speed"] = Row(rowsBox, R.drawable.ic_speed, R.color.red, "Tốc độ", "") { choose(R.drawable.ic_speed, R.color.red, "Tốc độ", listOf("Tắt", "Tốc độ và biển giới hạn"), if (st.showSpeed) 1 else 0) { st.showSpeed = it == 1; render() } }
        rows["screen"] = Row(rowsBox, R.drawable.ic_brightness, R.color.orange, "Độ sáng", "") { choose(R.drawable.ic_brightness, R.color.orange, "Màn hình band", listOf("Theo cài đặt band", "Luôn sáng khi dẫn đường"), if (st.keepOn) 1 else 0) { st.keepOn = it == 1; render() } }
        rows["vib"] = Row(rowsBox, R.drawable.ic_vibrate, R.color.pink, "Rung", "") { choose(R.drawable.ic_vibrate, R.color.pink, "Rung trước chỗ rẽ", listOf("Tắt", "Còn 100 m", "Còn 200 m", "Còn 500 m"), listOf(0, 100, 200, 500).indexOf(st.vibrateM)) { st.vibrateM = listOf(0, 100, 200, 500)[it]; render() } }
        rows["auto"] = Row(rowsBox, R.drawable.ic_auto, R.color.green, "Tự bật", "") { choose(R.drawable.ic_auto, R.color.green, "Tự chuyển lên band", listOf("Thủ công", "Khi Google Maps dẫn đường"), if (st.autoStart) 1 else 0) { st.autoStart = it == 1; render() } }
        render()
    }

    private fun render() {
        rows["zoom"]?.subtitle(listOf("Xa", "Vừa", "Gần", "Rất gần").getOrElse(st.zoom - 15) { "Vừa" } + " · Tối")
        rows["size"]?.subtitle(listOf("Nhỏ", "Mặc định", "Lớn")[st.size])
        rows["info"]?.subtitle(listOf("Giờ".takeIf { st.showClock }, "Giờ đến".takeIf { st.showEta }).filterNotNull().joinToString(" · ").ifBlank { "Tắt" })
        rows["speed"]?.subtitle(if (st.showSpeed) "Đang hiện" else "Tắt")
        rows["screen"]?.subtitle(if (st.keepOn) "Luôn sáng khi dẫn đường" else "Theo cài đặt band")
        rows["vib"]?.subtitle(if (st.vibrateM == 0) "Tắt" else "Rẽ ${st.vibrateM} m")
        rows["auto"]?.subtitle(if (st.autoStart) "Khi Google Maps dẫn đường" else "Thủ công")
        preview.settings = st; preview.mapMode = st.mode == "map"; preview.state = BandPreviewView.SAMPLE
    }

    private fun choose(icon: Int, color: Int, title: String, items: List<String>, current: Int, f: (Int) -> Unit) {
        val s = Sheet(requireContext(), title, icon = icon, color = color)
        items.forEachIndexed { i, t -> s.choice(t, checked = i == current.coerceAtLeast(0)) { f(i) } }
        s.show()
    }
}
