package app.bandmap.ui

import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import app.bandmap.R

/**
 * "Cuộc gọi và tin nhắn Xiaomi": trên Band 10 việc báo cuộc gọi / tin nhắn do Mi Fitness đảm nhận,
 * màn này chỉ dẫn tới đúng chỗ bật và kiểm tra, không làm lại.
 */
class CallsFragment : Fragment(R.layout.fragment_list) {
    override fun onViewCreated(v: View, s: Bundle?) {
        val ctx = requireContext()
        header(v, "Cuộc gọi và tin nhắn", back = true)
        val list = v.findViewById<LinearLayout>(R.id.list)
        list.addView(TextView(ctx).apply { text = "Band 10 nhận cuộc gọi và tin nhắn qua Mi Fitness. Các mục dưới mở đúng chỗ để bật và kiểm tra."; setTextColor(ctx.getColor(R.color.muted)); textSize = 14f; setPadding(ctx.dp(8), 0, ctx.dp(8), ctx.dp(16)) })
        list.addView(Kit.section(ctx, "Ứng dụng"))
        Kit.group(list).apply {
            item(R.drawable.ic_phone, "Cuộc gọi & tin nhắn", "Mi Fitness", R.color.green) { Kit.openMiFitness(ctx) }
            item(R.drawable.ic_bell, "Chọn ứng dụng báo lên band", "Mi Fitness", R.color.accent) { Kit.openMiFitness(ctx) }
        }
        list.addView(Kit.section(ctx, "Thiết bị nhận"))
        Kit.group(list).apply {
            item(R.drawable.ic_watch, "Thiết bị", "Xiaomi Smart Band 10", R.color.purple)
            item(R.drawable.ic_bluetooth, "Cài đặt Bluetooth", "", R.color.teal) { Sys.bluetooth(ctx) }
        }
        list.addView(Kit.section(ctx, "Trợ giúp"))
        Kit.group(list).item(R.drawable.ic_help, "Không thấy cuộc gọi hoặc tên?", "", R.color.orange) {
            Sheet(ctx, "Kiểm tra trong Mi Fitness", icon = R.drawable.ic_help, color = R.color.orange)
                .step(1, "Thiết bị → Thông báo ứng dụng: bật Điện thoại và các ứng dụng nhắn tin.")
                .step(2, "Cho Mi Fitness quyền Danh bạ và Nhật ký cuộc gọi để hiện tên người gọi.")
                .step(3, "Bỏ tối ưu pin cho Mi Fitness để thông báo không bị trễ.")
                .secondary("Đóng").primary("Mở Mi Fitness") { Kit.openMiFitness(ctx) }.show()
        }
    }
}
