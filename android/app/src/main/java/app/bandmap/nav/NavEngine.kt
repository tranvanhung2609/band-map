package app.bandmap.nav

import java.util.Calendar

/**
 * Bộ dẫn đường nội bộ (không cần Google Maps): chiếu vị trí GPS lên tuyến OSRM, tính bước rẽ sắp tới,
 * khoảng cách tới chỗ rẽ, đường đang đi, quãng đường / thời gian còn lại, lệch tuyến và tới đích.
 */
class NavEngine(val route: Geo.Route) {
    private val pts = route.points
    /** Quãng đường tích luỹ (m) tới từng điểm tuyến. */
    val cum: DoubleArray = DoubleArray(pts.size).also { for (i in 1 until pts.size) it[i] = it[i - 1] + Geo.distM(pts[i - 1][0], pts[i - 1][1], pts[i][0], pts[i][1]) }
    val totalM: Double get() = if (cum.isEmpty()) 0.0 else cum.last()
    /** Bước rẽ sắp tới (chỉ tiến, không lùi). */
    var stepIdx = 0; private set
    private var offCount = 0
    private var lastAlong = 0.0

    data class Guidance(
        val ins: String, val icon: String, val distM: Double, val street: String,
        val nextIns: String, val nextIcon: String, val nextDistM: Double,
        val remainM: Double, val remainS: Double, val arriveAt: String,
        val along: Double, val offM: Double, val offRoute: Boolean, val arrived: Boolean,
        val snapLat: Double, val snapLon: Double)

    /** Chiếu (lat, lon) lên đoạn gần nhất của tuyến → (quãng đường dọc tuyến, độ lệch m, lat, lon điểm chiếu). */
    fun project(lat: Double, lon: Double): DoubleArray {
        if (pts.size < 2) return doubleArrayOf(0.0, 0.0, lat, lon)
        val kx = 111320.0 * Math.cos(Math.toRadians(lat)); val ky = 110540.0
        var bestD = Double.MAX_VALUE; var bestAlong = 0.0; var bl = lat; var bo = lon
        for (i in 0 until pts.size - 1) {
            val ax = (pts[i][1] - lon) * kx; val ay = (pts[i][0] - lat) * ky
            val bx = (pts[i + 1][1] - lon) * kx; val by = (pts[i + 1][0] - lat) * ky
            val dx = bx - ax; val dy = by - ay; val len2 = dx * dx + dy * dy
            val t = if (len2 < 1e-6) 0.0 else ((-ax * dx - ay * dy) / len2).coerceIn(0.0, 1.0)
            val px = ax + t * dx; val py = ay + t * dy
            val d = Math.sqrt(px * px + py * py)
            if (d < bestD) { bestD = d; bestAlong = cum[i] + t * (cum[i + 1] - cum[i]); bl = pts[i][0] + t * (pts[i + 1][0] - pts[i][0]); bo = pts[i][1] + t * (pts[i + 1][1] - pts[i][1]) }
        }
        return doubleArrayOf(bestAlong, bestD, bl, bo)
    }

    /** Cập nhật theo vị trí mới. accuracyM lớn (> 60) thì không tính lệch tuyến. */
    fun update(lat: Double, lon: Double, accuracyM: Float): Guidance {
        val p = project(lat, lon)
        var along = p[0]; val off = p[1]
        // không cho lùi quá 30 m (GPS nhảy), trừ khi đang ở đầu
        if (along < lastAlong - 30 && lastAlong > 50) along = lastAlong
        lastAlong = along
        val steps = route.steps
        // qua chỗ rẽ (còn < 8 m hoặc đã vượt) → bước tiếp
        while (stepIdx < steps.size - 1 && along >= steps[stepIdx].atM - 8) stepIdx++
        val cur = steps.getOrNull(stepIdx)
        val nxt = steps.getOrNull(stepIdx + 1)
        val distTo = Math.max(0.0, (cur?.atM ?: totalM) - along)
        // đường đang đi = bước OSRM có atM ≤ along gần nhất có tên
        val road = route.roads.lastOrNull { it.first <= along + 1 && it.second.isNotBlank() }?.second
            ?: route.roads.firstOrNull { it.second.isNotBlank() }?.second?.replace(";", "/") ?: ""
        val remainM = Math.max(0.0, totalM - along)
        val remainS = if (totalM > 0) route.durationS * remainM / totalM else 0.0
        val cal = Calendar.getInstance().apply { add(Calendar.SECOND, remainS.toInt()) }
        val arriveAt = "%02d:%02d".format(cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE))
        val bad = accuracyM <= 60f && off > 45
        offCount = if (bad) offCount + 1 else 0
        val arrived = remainM < 20 || (cur != null && cur.icon == "arrive" && distTo < 25 && stepIdx == steps.size - 1)
        return Guidance(
            ins = cur?.text ?: "Đích", icon = cur?.icon ?: "arrive", distM = distTo, street = road,
            nextIns = nxt?.text ?: "", nextIcon = nxt?.icon ?: "", nextDistM = nxt?.let { Math.max(0.0, it.atM - along) } ?: 0.0,
            remainM = remainM, remainS = remainS, arriveAt = arriveAt, along = along, offM = off, offRoute = offCount >= 3, arrived = arrived,
            snapLat = p[2], snapLon = p[3])
    }
}
