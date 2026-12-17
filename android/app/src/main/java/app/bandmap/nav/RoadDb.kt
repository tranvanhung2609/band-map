package app.bandmap.nav

import android.content.Context
import org.json.JSONObject

/**
 * Giới hạn tốc độ + camera ngoại tuyến (OpenStreetMap, xuất một lần bằng data/fetch_hanoi.py → assets/hanoi_roads.json).
 * Máy chủ Overpass công cộng hay quá tải nên trong vùng có dữ liệu (Hà Nội) tra tại chỗ, ngoài vùng mới hỏi Overpass.
 * Tra: đoạn đường gần nhất trong 25 m, ưu tiên cùng hướng đi (±35° hoặc ngược chiều) để không bắt nhầm đường cắt ngang.
 */
class RoadDb private constructor(private val bbox: DoubleArray, private val ways: List<Way>, val cams: List<DoubleArray>) {
    class Way(val speed: Int, val name: String, val pts: DoubleArray)
    /** Lưới 0,005° (~550 m) → chỉ số way. */
    private val grid = HashMap<Long, MutableList<Int>>()
    init {
        ways.forEachIndexed { i, w ->
            var k = 0
            while (k + 3 < w.pts.size) { cellsOnSegment(w.pts[k], w.pts[k + 1], w.pts[k + 2], w.pts[k + 3]).forEach { grid.getOrPut(it) { ArrayList() }.add(i) }; k += 2 }
        }
    }
    private fun cell(lat: Double, lon: Double): Long = (Math.floor(lat / 0.005).toLong() shl 32) or (Math.floor(lon / 0.005).toLong() and 0xffffffffL)
    private fun cellsOnSegment(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Set<Long> {
        val s = HashSet<Long>(); val n = 1 + (Math.max(Math.abs(bLat - aLat), Math.abs(bLon - aLon)) / 0.004).toInt()
        for (i in 0..n) { val t = i.toDouble() / n; s += cell(aLat + (bLat - aLat) * t, aLon + (bLon - aLon) * t) }
        return s
    }

    fun covers(lat: Double, lon: Double) = lat in bbox[0]..bbox[2] && lon in bbox[1]..bbox[3]

    /** Đường gần nhất ≤ 25 m; bearing (độ, null = bỏ qua hướng). */
    fun lookup(lat: Double, lon: Double, bearing: Float?): Geo.RoadInfo? {
        val kx = 111320.0 * Math.cos(Math.toRadians(lat)); val ky = 110540.0
        val cands = HashSet<Int>()
        for (dl in -1..1) for (dn in -1..1) grid[cell(lat + dl * 0.005, lon + dn * 0.005)]?.let { cands.addAll(it) }
        var best: Way? = null; var bestD = 25.0
        for (i in cands) {
            val w = ways[i]; var k = 0
            while (k + 3 < w.pts.size) {
                val ax = (w.pts[k + 1] - lon) * kx; val ay = (w.pts[k] - lat) * ky; val bx = (w.pts[k + 3] - lon) * kx; val by = (w.pts[k + 2] - lat) * ky
                val dx = bx - ax; val dy = by - ay; val len2 = dx * dx + dy * dy
                val t = if (len2 < 1e-6) 0.0 else ((-ax * dx - ay * dy) / len2).coerceIn(0.0, 1.0)
                val px = ax + t * dx; val py = ay + t * dy; var d = Math.sqrt(px * px + py * py)
                if (bearing != null && len2 > 1e-6) {
                    val segB = (Math.toDegrees(Math.atan2(dx, dy)) + 360) % 360
                    val diff = Math.abs(((segB - bearing + 540) % 360) - 180).let { Math.min(it, 180 - it) }   // 0 = cùng/ngược chiều, 90 = cắt ngang
                    if (diff > 35) d += 15   // đường cắt ngang bị phạt 15 m
                }
                if (d < bestD) { bestD = d; best = w }
                k += 2
            }
        }
        val b = best ?: return null
        return Geo.RoadInfo(b.speed, b.name, cams)
    }

    companion object {
        @Volatile private var inst: RoadDb? = null
        /** Nạp lần đầu (vài trăm ms) trong thread nền; null nếu không có asset. */
        fun get(ctx: Context): RoadDb? {
            inst?.let { return it }
            synchronized(this) {
                inst?.let { return it }
                return runCatching {
                    val txt = ctx.assets.open("hanoi_roads.json").use { it.readBytes().toString(Charsets.UTF_8) }   // aapt tự giải nén .gz nên để JSON thường
                    val o = JSONObject(txt)
                    val bb = o.getJSONArray("bbox").let { DoubleArray(4) { i -> it.getDouble(i) } }
                    val ws = o.getJSONArray("ways"); val list = ArrayList<Way>(ws.length())
                    for (i in 0 until ws.length()) { val w = ws.getJSONObject(i); val p = w.getJSONArray("p"); list += Way(w.getInt("s"), w.optString("n"), DoubleArray(p.length()) { j -> p.getDouble(j) }) }
                    val cs = o.getJSONArray("cams"); val cams = (0 until cs.length()).map { i -> val c = cs.getJSONArray(i); doubleArrayOf(c.getDouble(0), c.getDouble(1)) }
                    RoadDb(bb, list, cams).also { inst = it }
                }.onFailure { android.util.Log.w(NavService.TAG, "RoadDb lỗi: $it") }.getOrNull()
            }
        }
    }
}
