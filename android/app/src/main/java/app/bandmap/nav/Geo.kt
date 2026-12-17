package app.bandmap.nav

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Dịch vụ địa lý miễn phí (dùng cá nhân, tần suất thấp):
 *  - Nominatim (OpenStreetMap): tìm địa điểm / địa chỉ của toạ độ.
 *  - OSRM demo server: tuyến đường lái xe (để vẽ đường đi lên khung bản đồ; chỉ dẫn rẽ vẫn lấy từ Google Maps).
 * Gọi trong thread nền. Không gửi thông tin cá nhân; User-Agent chung.
 */
object Geo {
    data class Place(val name: String, val address: String, val lat: Double, val lon: Double,
                     /** Loại để chọn icon (xem [kindOf]); rỗng = không rõ. */
                     val kind: String = "") {
        fun toJson(): JSONObject = JSONObject().put("kind", kind).put("name", name).put("address", address).put("lat", lat).put("lon", lon)
        companion object { fun from(o: JSONObject) = Place(o.optString("name"), o.optString("address"), o.getDouble("lat"), o.getDouble("lon"), o.optString("kind")) }
    }
    data class Route(val points: List<DoubleArray>, val distanceM: Double, val durationS: Double, val steps: List<Step>,
                     /** Tên đường của mọi bước OSRM theo quãng đường tích luỹ (để biết đang đi trên đường nào). */
                     val roads: List<Pair<Double, String>> = emptyList(), val summary: String = "", val profile: String = "driving")
    /** Một bước rẽ của OSRM: icon (tên file t_*.png trên band), chữ tiếng Việt, toạ độ rẽ, quãng đường từ đầu tuyến tới chỗ rẽ, đường sau khi rẽ. */
    data class Step(val icon: String, val text: String, val lat: Double, val lon: Double, val atM: Double, val road: String = "")

    private const val UA = "BandMap/0.1 (personal watch navigation; Android)"
    private val OVERPASS = listOf("https://overpass-api.de/api/interpreter", "https://overpass.kumi.systems/api/interpreter", "https://overpass.private.coffee/api/interpreter")
    /** Phương tiện → máy chủ OSRM công cộng (demo của OSRM chỉ có ô tô; xe đạp / đi bộ dùng routing.openstreetmap.de). */
    val PROFILES = listOf("driving" to "Ô tô", "moto" to "Xe máy", "bike" to "Xe đạp", "foot" to "Đi bộ")
    private fun osrmBase(profile: String) = when (profile) {
        "bike" -> "https://routing.openstreetmap.de/routed-bike/route/v1/driving/"
        "foot" -> "https://routing.openstreetmap.de/routed-foot/route/v1/driving/"
        else -> "https://router.project-osrm.org/route/v1/driving/"
    }

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.setRequestProperty("User-Agent", UA); c.setRequestProperty("Accept-Language", "vi,en"); c.connectTimeout = 6000; c.readTimeout = 10000
        return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
    }

    /** Tìm địa điểm; nếu có vị trí hiện tại thì ưu tiên quanh đó (viewbox ~50 km, không bắt buộc). */
    fun search(q: String, lat: Double?, lon: Double?): List<Place> {
        var url = "https://nominatim.openstreetmap.org/search?format=jsonv2&limit=10&addressdetails=0&q=" + URLEncoder.encode(q, "UTF-8")
        if (lat != null && lon != null) {
            url += "&viewbox=${lon - 0.5},${lat + 0.5},${lon + 0.5},${lat - 0.5}"
            // đang ở Việt Nam → chỉ lấy kết quả trong nước (tránh "Ho Guom" ở Canada xếp trước Hồ Gươm)
            if (lat in 8.0..23.5 && lon in 102.0..110.0) url += "&countrycodes=vn"
        }
        val arr = JSONArray(get(url))
        val list = (0 until arr.length()).map { arr.getJSONObject(it) }.map { o ->
            val full = o.optString("display_name")
            val name = o.optString("name").ifBlank { full.substringBefore(",") }
            Place(name, full.substringAfter(",").trim().ifBlank { full }, o.getDouble("lat"), o.getDouble("lon"), kindOf(o.optString("category"), o.optString("type")))
        }
        // gần hơn lên trước
        return if (lat != null && lon != null) list.sortedBy { Math.hypot((it.lat - lat) * 111.0, (it.lon - lon) * 111.0 * Math.cos(Math.toRadians(lat))) } else list
    }

    /** Thẻ OSM (category, type) → loại địa điểm dùng cho icon danh sách. */
    fun kindOf(category: String, type: String): String = when (category) {
        "amenity" -> when (type) {
            "fuel" -> "fuel"; "charging_station" -> "charge"; "cafe" -> "cafe"
            "restaurant", "fast_food", "food_court", "bar", "pub" -> "food"
            "hospital", "clinic", "doctors", "pharmacy", "dentist" -> "health"
            "school", "university", "college", "kindergarten", "library" -> "school"
            "bank", "atm" -> "bank"; "bus_station" -> "bus"; "marketplace" -> "shop"; "parking" -> "parking"
            else -> ""
        }
        "shop" -> "shop"
        "tourism" -> if (type in setOf("hotel", "guest_house", "hostel", "motel", "apartment")) "hotel" else "sight"
        "historic" -> "sight"
        "leisure" -> if (type in setOf("park", "garden", "nature_reserve")) "park" else ""
        "highway" -> if (type == "bus_stop") "bus" else "road"
        "railway", "public_transport", "aeroway" -> "bus"
        else -> ""
    }

    /** Địa điểm quanh đây theo loại (Overpass): "fuel" trạm xăng, "charge" trạm sạc, "swap" đổi pin. Sắp xếp theo khoảng cách. */
    fun nearby(lat: Double, lon: Double, kind: String, radiusM: Int = 6000): List<Place> {
        val filter = when (kind) {
            "fuel" -> "[amenity=fuel]"
            "charge" -> "[amenity=charging_station]"
            else -> "[amenity~\"battery_swap|vehicle_battery_swap\"]"
        }
        val q = "[out:json][timeout:10];nwr(around:$radiusM,$lat,$lon)$filter;out tags center 30;"
        val els = JSONObject(overpass(q)).getJSONArray("elements")
        val out = ArrayList<Place>()
        for (i in 0 until els.length()) {
            val e = els.getJSONObject(i); val t = e.optJSONObject("tags") ?: JSONObject()
            val c = e.optJSONObject("center"); val la = c?.optDouble("lat") ?: e.optDouble("lat", Double.NaN); val lo = c?.optDouble("lon") ?: e.optDouble("lon", Double.NaN)
            if (la.isNaN() || lo.isNaN()) continue
            val name = t.optString("name").ifBlank { t.optString("brand").ifBlank { when (kind) { "fuel" -> "Trạm xăng"; "charge" -> "Trạm sạc"; else -> "Đổi pin" } } }
            val addr = listOf(t.optString("addr:street"), t.optString("addr:city")).filter { it.isNotBlank() }.joinToString(", ")
            out += Place(name, addr, la, lo, kind)
        }
        return out.sortedBy { distM(lat, lon, it.lat, it.lon) }
    }

    /** "350 m" / "2,4 km" / "118 km" (từ 100 km bỏ số lẻ cho vừa dòng trên band). */
    fun fmtDist(m: Double): String = if (m >= 100_000) "${Math.round(m / 1000)} km" else if (m >= 1000) "${Math.round(m / 100) / 10.0} km".replace('.', ',') else "${(Math.round(m / 10) * 10).toInt()} m"
    /** Thời gian viết gọn cho vừa dòng trên band, dùng chung cả app: 18', 1h2', 2h30', 2h. */
    fun fmtDur(s: Double): String = fmtMin(Math.max(1, Math.round(s / 60)))
    fun fmtMin(m: Long): String = if (m < 60) "$m'" else if (m % 60 == 0L) "${m / 60}h" else "${m / 60}h${m % 60}'"

    /** Địa chỉ ngắn của toạ độ (đường, phường, quận). */
    fun reverse(lat: Double, lon: Double): String {
        val o = JSONObject(get("https://nominatim.openstreetmap.org/reverse?format=jsonv2&zoom=17&lat=$lat&lon=$lon"))
        val a = o.optJSONObject("address") ?: return o.optString("display_name")
        val parts = listOf("road", "suburb", "quarter", "city_district", "county", "city", "state").mapNotNull { a.optString(it).takeIf { s -> s.isNotBlank() } }.distinct()
        return parts.take(4).joinToString(", ").ifBlank { o.optString("display_name") }
    }

    /** Tuyến lái xe từ → đến (OSRM, polyline5): tuyến đầu tiên. */
    fun route(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double): Route = routes(fromLat, fromLon, toLat, toLon, "driving", false)[0]

    /** Các tuyến (chính + thay thế nếu `alternatives`) theo phương tiện; tuyến đầu là nhanh nhất. */
    fun routes(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double, profile: String, alternatives: Boolean): List<Route> {
        val url = osrmBase(profile) + "$fromLon,$fromLat;$toLon,$toLat?overview=full&geometries=polyline&steps=true" + (if (alternatives) "&alternatives=true" else "")
        val o = JSONObject(get(url))
        val rs = o.getJSONArray("routes")
        return (0 until rs.length()).map { parseRoute(rs.getJSONObject(it), profile) }
    }

    private fun parseRoute(r: JSONObject, profile: String): Route {
        val steps = ArrayList<Step>(); val roads = ArrayList<Pair<Double, String>>(); var acc = 0.0
        val legs = r.optJSONArray("legs"); var summary = ""
        for (li in 0 until (legs?.length() ?: 0)) {
            val leg = legs.getJSONObject(li); if (summary.isBlank()) summary = leg.optString("summary")
            val st = leg.getJSONArray("steps")
            for (si in 0 until st.length()) {
                val sObj = st.getJSONObject(si); val m = sObj.getJSONObject("maneuver"); val loc = m.getJSONArray("location")
                val type = m.optString("type"); val mod = m.optString("modifier"); val exit = m.optInt("exit", 0)
                val name = sObj.optString("name")
                roads += acc to name
                val (icon, text) = describe(type, mod, exit, name)
                if (icon != null) steps += Step(icon, text, loc.getDouble(1), loc.getDouble(0), acc, name)
                acc += sObj.optDouble("distance", 0.0)
            }
        }
        return Route(decodePolyline(r.getString("geometry")), r.getDouble("distance"), r.getDouble("duration"), steps, roads, summary, profile)
    }

    /** OSRM maneuver → (icon, chữ). null icon = bỏ (depart, rẽ không đáng kể). */
    private fun describe(type: String, mod: String, exit: Int, name: String): Pair<String?, String> {
        val side = when { mod.contains("right") -> "phải"; mod.contains("left") -> "trái"; else -> "" }
        val icon = when {
            type == "arrive" -> "arrive"
            type == "depart" -> null
            type == "roundabout" || type == "rotary" || type == "exit roundabout" || type == "exit rotary" -> "roundabout"
            mod == "uturn" -> "uturn"
            mod == "slight right" -> "slight_right"; mod == "slight left" -> "slight_left"
            mod == "sharp right" -> "sharp_right"; mod == "sharp left" -> "sharp_left"
            mod == "right" -> "right"; mod == "left" -> "left"
            mod == "straight" -> "straight"
            else -> if (type == "continue" || type == "new name") null else "straight"
        }
        val text = when (type) {
            "arrive" -> "Đích"
            "roundabout", "rotary" -> if (exit > 0) "Vòng xuyến, lối ra $exit" else "Vào vòng xuyến"
            "exit roundabout", "exit rotary" -> "Ra khỏi vòng xuyến"
            "merge" -> "Nhập làn $side".trim()
            "on ramp" -> "Vào đường nhánh $side".trim()
            "off ramp" -> "Ra đường nhánh $side".trim()
            "fork" -> "Đi theo nhánh $side".trim()
            "end of road" -> "Cuối đường rẽ $side".trim()
            else -> when (mod) {
                "uturn" -> "Quay đầu"
                "slight right" -> "Chếch phải"; "slight left" -> "Chếch trái"
                "sharp right" -> "Rẽ gắt phải"; "sharp left" -> "Rẽ gắt trái"
                "right" -> "Rẽ phải"; "left" -> "Rẽ trái"
                else -> "Đi thẳng"
            }
        }
        return icon to (if (name.isNotBlank() && type != "arrive") "$text vào ${name.replace(";", "/")}" else text)
    }

    data class RoadInfo(val maxspeed: Int?, val roadName: String?, val cameras: List<DoubleArray>)

    /**
     * Giới hạn tốc độ của đường đang đi (thẻ maxspeed của OSM, ưu tiên đường trùng tên) và các camera tốc độ trong 2 km
     * (highway=speed_camera / enforcement=maxspeed). Nguồn OpenStreetMap qua Overpass; thiếu dữ liệu thì trả null/rỗng.
     */
    fun road(lat: Double, lon: Double, street: String?): RoadInfo {
        val q = "[out:json][timeout:8];(way(around:30,$lat,$lon)[highway][maxspeed];node(around:2000,$lat,$lon)[highway=speed_camera];node(around:2000,$lat,$lon)[enforcement=maxspeed];);out tags center;"
        val els = JSONObject(overpass(q)).getJSONArray("elements")
        var best: JSONObject? = null; val cams = ArrayList<DoubleArray>()
        for (i in 0 until els.length()) {
            val e = els.getJSONObject(i); val t = e.optJSONObject("tags") ?: continue
            if (e.optString("type") == "way") {
                val name = t.optString("name")
                if (best == null || (street != null && name.isNotBlank() && street.contains(name, true))) best = e
            } else { cams += doubleArrayOf(e.optDouble("lat"), e.optDouble("lon")) }
        }
        val ms = best?.optJSONObject("tags")?.optString("maxspeed")?.let { Regex("""\d+""").find(it)?.value?.toIntOrNull() }
        return RoadInfo(ms, best?.optJSONObject("tags")?.optString("name"), cams)
    }

    /** Overpass công cộng hay quá tải (502) → thử lần lượt các máy chủ gương. */
    private fun overpass(q: String): String {
        var err: Exception? = null
        for (host in OVERPASS) {
            try {
                val c = URL(host).openConnection() as HttpURLConnection
                c.requestMethod = "POST"; c.doOutput = true; c.setRequestProperty("User-Agent", UA); c.connectTimeout = 6000; c.readTimeout = 12000
                c.outputStream.use { it.write(("data=" + URLEncoder.encode(q, "UTF-8")).toByteArray()) }
                if (c.responseCode == 200) {
                    val body = c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                    // quá tải: máy chủ trả trang XML/HTML với mã 200 → coi như lỗi, thử máy khác
                    if (body.trimStart().startsWith("{")) return body else err = RuntimeException("Overpass bận ($host)")
                } else err = RuntimeException("HTTP ${c.responseCode} $host")
            } catch (e: Exception) { err = e }
        }
        throw (err ?: RuntimeException("Overpass"))
    }

    /** Khoảng cách mét giữa hai toạ độ. */
    fun distM(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val r = 6371000.0; val dLat = Math.toRadians(bLat - aLat); val dLon = Math.toRadians(bLon - aLon)
        val h = Math.sin(dLat / 2).let { it * it } + Math.cos(Math.toRadians(aLat)) * Math.cos(Math.toRadians(bLat)) * Math.sin(dLon / 2).let { it * it }
        return 2 * r * Math.asin(Math.sqrt(h))
    }
    /** Góc phương vị từ a tới b (độ, 0 = bắc). */
    fun bearing(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val dLon = Math.toRadians(bLon - aLon); val y = Math.sin(dLon) * Math.cos(Math.toRadians(bLat))
        val x = Math.cos(Math.toRadians(aLat)) * Math.sin(Math.toRadians(bLat)) - Math.sin(Math.toRadians(aLat)) * Math.cos(Math.toRadians(bLat)) * Math.cos(dLon)
        return (Math.toDegrees(Math.atan2(y, x)) + 360) % 360
    }

    /** Google polyline (precision 5) → danh sách [lat, lon]. */
    fun decodePolyline(s: String): List<DoubleArray> {
        val out = ArrayList<DoubleArray>(); var i = 0; var lat = 0; var lon = 0
        while (i < s.length) {
            var shift = 0; var result = 0; var b: Int
            do { b = s[i++].code - 63; result = result or ((b and 0x1f) shl shift); shift += 5 } while (b >= 0x20)
            lat += if (result and 1 != 0) (result shr 1).inv() else result shr 1
            shift = 0; result = 0
            do { b = s[i++].code - 63; result = result or ((b and 0x1f) shl shift); shift += 5 } while (b >= 0x20)
            lon += if (result and 1 != 0) (result shr 1).inv() else result shr 1
            out += doubleArrayOf(lat / 1e5, lon / 1e5)
        }
        return out
    }
}
