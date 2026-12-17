package app.bandmap.map

import android.content.Context

/**
 * Kiểu bản đồ tối cho màn điện thoại (chọn điểm đến, xem trước, dẫn đường):
 * nền #202020, đường xám dày viền tối, quốc lộ hồng gạch, cao tốc vàng nâu, tên đường trắng viền đen.
 * Sinh bởi data/make_style.py từ kiểu VersaTiles colorful-dark (dữ liệu OSM); đóng gói sẵn trong assets.
 */
object MapStyle {
    /** URI kiểu cho MapLibre (đọc thẳng từ assets, không cần mạng để nạp kiểu; tile vẫn tải từ VersaTiles). */
    fun uri(ctx: Context): String = "asset://map-dark.json"
}
