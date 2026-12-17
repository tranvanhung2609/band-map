package app.bandmap.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import app.bandmap.nav.Geo
import app.bandmap.ui.GlMap
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.Style
import org.maplibre.android.snapshotter.MapSnapshotter
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/**
 * Ảnh bản đồ cho band bằng MapLibre (cùng kiểu tối VersaTiles như trên điện thoại): chụp khung w×h tại vị trí,
 * xoay theo hướng đi, vị trí đặt ở 70 % chiều cao, vẽ tuyến + điểm đến + mũi tên, rồi đổi sang PNG 16 mức xám.
 * Phải gọi ở main thread (MapSnapshotter); kết quả trả về main thread.
 */
object BandSnap {
    /** Vị trí người dùng theo chiều cao khung (0..1); panel chỉ dẫn mờ che 120 px dưới cùng. */
    const val USER_Y = 0.62f

    /** Bảng 16 màu cho PNG: nền, 4 mức xám đường, nước, tuyến xanh (2 mức), trắng, đỏ, xanh nhạt. */
    val PALETTE = intArrayOf(0x000000, 0x202020, 0x383838, 0x505050, 0x707070, 0x9a9a9a, 0x0c1a2c, 0x1e5fd0, 0x3b8cff, 0x8fc0ff, 0xffffff, 0xe53935, 0x0a84ff, 0x15335f, 0x2a2a2a, 0xc8c8c8)

    /** Kiểu bản đồ tối tối giản cho band (schema shortbread của VersaTiles): không nhãn, không nhà, đường theo cấp. */
    private val STYLE_JSON = """
{"version":8,"name":"band-dark","sources":{"vt":{"type":"vector","tiles":["https://tiles.versatiles.org/tiles/osm-vector/{z}/{x}/{y}"],"minzoom":0,"maxzoom":14}},
"layers":[
 {"id":"bg","type":"background","paint":{"background-color":"#000000"}},
 {"id":"water","type":"fill","source":"vt","source-layer":"water_polygons","paint":{"fill-color":"#0c1a2c"}},
 {"id":"waterline","type":"line","source":"vt","source-layer":"water_lines","paint":{"line-color":"#15335f","line-width":2}},
 {"id":"minor","type":"line","source":"vt","source-layer":"streets","filter":["in","kind","footway","path","pedestrian","cycleway","track","steps","living_street","service"],"paint":{"line-color":"#2a2a2a","line-width":["interpolate",["linear"],["zoom"],14,1,18,3]}},
 {"id":"res","type":"line","source":"vt","source-layer":"streets","filter":["in","kind","residential","unclassified","road"],"layout":{"line-cap":"round","line-join":"round"},"paint":{"line-color":"#383838","line-width":["interpolate",["linear"],["zoom"],14,1.5,18,5]}},
 {"id":"sec","type":"line","source":"vt","source-layer":"streets","filter":["in","kind","secondary","tertiary","secondary_link","tertiary_link"],"layout":{"line-cap":"round","line-join":"round"},"paint":{"line-color":"#505050","line-width":["interpolate",["linear"],["zoom"],14,2.5,18,8]}},
 {"id":"main","type":"line","source":"vt","source-layer":"streets","filter":["in","kind","motorway","trunk","primary","motorway_link","trunk_link","primary_link"],"layout":{"line-cap":"round","line-join":"round"},"paint":{"line-color":"#707070","line-width":["interpolate",["linear"],["zoom"],14,3.5,18,11]}}
]}
"""
    private fun styleFile(ctx: Context): String {
        val f = java.io.File(ctx.cacheDir, "band-style.json")
        if (!f.exists() || f.readText() != STYLE_JSON) f.writeText(STYLE_JSON)
        return "file://" + f.absolutePath
    }

    fun render(ctx: Context, lat: Double, lon: Double, zoom: Int, w: Int, h: Int, bearing: Float?, route: List<DoubleArray>?, dest: DoubleArray?, done: (ByteArray?) -> Unit) {
        MapLibre.getInstance(ctx)
        // dời tâm về phía trước để vị trí nằm ở 70 % chiều cao
        val mpp = MapRenderer.metersPerPixel(lat, zoom)
        val ahead = (USER_Y - 0.5) * h * mpp
        val br = Math.toRadians((bearing ?: 0f).toDouble())
        val tLat = lat + ahead * Math.cos(br) / 111320.0
        val tLon = lon + ahead * Math.sin(br) / (111320.0 * Math.cos(Math.toRadians(lat)))
        val sb = Style.Builder().fromUri(styleFile(ctx))
        route?.takeIf { it.size >= 2 }?.let { pts ->
            sb.withSource(GeoJsonSource("route", Feature.fromGeometry(LineString.fromLngLats(pts.map { Point.fromLngLat(it[1], it[0]) }))))
            sb.withLayer(LineLayer("route-edge", "route").withProperties(lineColor("#1e5fd0"), lineWidth(10f), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND)))
            sb.withLayer(LineLayer("route-core", "route").withProperties(lineColor("#3b8cff"), lineWidth(6f), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND)))
        }
        dest?.let { d ->
            sb.withSource(GeoJsonSource("dest", Feature.fromGeometry(Point.fromLngLat(d[1], d[0]))))
            sb.withLayer(CircleLayer("dest", "dest").withProperties(circleRadius(7f), circleColor("#e53935"), circleStrokeColor("#ffffff"), circleStrokeWidth(2f)))
        }
        val opts = MapSnapshotter.Options(w, h).withStyleBuilder(sb).withPixelRatio(1f).withLogo(false)
            .withCameraPosition(CameraPosition.Builder().target(LatLng(tLat, tLon)).zoom(zoom.toDouble()).bearing((bearing ?: 0f).toDouble()).build())
        val snap = MapSnapshotter(ctx, opts)
        snap.start({ s ->
            val bmp = s.bitmap.copy(Bitmap.Config.ARGB_8888, true)
            // vị trí: đĩa trắng + mũi tên xanh; đứng yên thì chấm xanh viền trắng
            val c = Canvas(bmp); val x = w / 2f; val y = h * USER_Y
            val disc = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
            val blue = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF0A84FF.toInt() }
            if (bearing != null) { c.drawCircle(x, y, 20f, disc); val p = Path().apply { moveTo(x, y - 13); lineTo(x + 10, y + 11); lineTo(x, y + 5); lineTo(x - 10, y + 11); close() }; c.drawPath(p, blue) }
            else { c.drawCircle(x, y, 13f, disc); c.drawCircle(x, y, 9f, blue) }
            val px = IntArray(w * h); bmp.getPixels(px, 0, w, 0, 0, w, h); bmp.recycle()
            val png = IndexedPng.encode(px, w, h, PALETTE)
            runCatching { java.io.File(ctx.cacheDir, "band-frame.png").writeBytes(png) }   // khung gần nhất, để soi bằng adb
            done(png)
        }, { err -> android.util.Log.w("BandMapNav", "snapshot lỗi: $err"); done(null) })
    }
}
