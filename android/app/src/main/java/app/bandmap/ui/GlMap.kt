package app.bandmap.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.widget.FrameLayout
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/**
 * Bản đồ vector tối bằng MapLibre (mã nguồn mở, không cần khoá API) với tile miễn phí của VersaTiles
 * (dữ liệu OpenStreetMap, kiểu tối riêng trong map/MapStyle). Thay cho bản đồ tile ảnh tự vẽ trước đây.
 * API giữ như MapView cũ: lat/lon/zoom, follow, setUser, routes, dest, markers, fit, centerY, onLongTap, onMarker.
 */
class GlMap(ctx: Context, attrs: AttributeSet? = null) : FrameLayout(ctx, attrs) {
    private val view: MapView
    private var map: MapLibreMap? = null
    private var style: Style? = null
    private val pending = ArrayList<() -> Unit>()

    /** false = chỉ xem (thẻ Trang chủ): không kéo/chụm. Đặt trước khi bản đồ sẵn sàng. */
    var interactive = true
    var lat = 21.0285; var lon = 105.8542
    var zoom = 15.5f
    /** Tỉ lệ chiều cao nơi đặt tâm (0.5 giữa, 0.68 thấp hơn khi dẫn đường) → padding trên của camera. */
    var centerY = 0.5f; set(v) { field = v; applyPadding() }
    var userLat = Double.NaN; var userLon = Double.NaN; var userBearing = Float.NaN
    var rotateWithUser = false
    /** Độ nghiêng camera khi bám vị trí (độ); 45 cho màn dẫn đường. */
    var tilt = 0.0
    var follow = false; set(v) { field = v; onFollowChanged?.invoke(v); if (v) centerOnUser(true) }
    var onFollowChanged: ((Boolean) -> Unit)? = null
    /** Nhấn giữ để chọn một điểm bất kỳ. */
    var onLongTap: ((Double, Double) -> Unit)? = null
    /** Chạm vào ghim: chỉ số trong [markers]. */
    var onMarker: ((Int) -> Unit)? = null
    var routes: List<Triple<List<DoubleArray>, Int, Boolean>> = emptyList(); set(v) { field = v; ready { drawRoutes() } }
    var dest: DoubleArray? = null; set(v) { field = v; ready { drawPoints() } }
    var markers: List<DoubleArray> = emptyList(); set(v) { field = v; ready { drawPoints() } }

    init {
        MapLibre.getInstance(ctx)
        view = MapView(ctx)
        addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        view.getMapAsync { m ->
            map = m
            m.uiSettings.isLogoEnabled = false; m.uiSettings.isAttributionEnabled = true; m.uiSettings.isCompassEnabled = false
            m.uiSettings.setAttributionMargins(16, 0, 0, 16); m.uiSettings.isRotateGesturesEnabled = false
            if (!interactive) m.uiSettings.setAllGesturesEnabled(false)
            m.cameraPosition = CameraPosition.Builder().target(LatLng(lat, lon)).zoom(zoom.toDouble()).build()
            m.addOnMoveListener(object : MapLibreMap.OnMoveListener {
                override fun onMoveBegin(d: org.maplibre.android.gestures.MoveGestureDetector) { if (follow) follow = false }
                override fun onMove(d: org.maplibre.android.gestures.MoveGestureDetector) {}
                override fun onMoveEnd(d: org.maplibre.android.gestures.MoveGestureDetector) {}
            })
            m.addOnMapClickListener { p ->
                val t = m.projection.toScreenLocation(p); val reach = 28 * resources.displayMetrics.density
                val hit = markers.indices.map { i -> val q = m.projection.toScreenLocation(LatLng(markers[i][0], markers[i][1])); i to Math.hypot((q.x - t.x).toDouble(), (q.y - t.y).toDouble()) }.minByOrNull { it.second }
                if (hit != null && hit.second <= reach) { onMarker?.invoke(hit.first); true } else false
            }
            m.addOnMapLongClickListener { p -> onLongTap?.let { performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); it(p.latitude, p.longitude); true } ?: false }
            m.setStyle(Style.Builder().fromUri(app.bandmap.map.MapStyle.uri(ctx))) { s ->
                style = s
                s.addSource(GeoJsonSource("alts")); s.addSource(GeoJsonSource("route")); s.addSource(GeoJsonSource("pts")); s.addSource(GeoJsonSource("user"))
                s.addLayer(LineLayer("alts-edge", "alts").withProperties(lineColor("#3A3A3C"), lineWidth(10f), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND)))
                s.addLayer(LineLayer("alts-core", "alts").withProperties(lineColor("#7A7A7A"), lineWidth(6f), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND)))
                s.addLayer(LineLayer("route-edge", "route").withProperties(lineColor("#0F3F8F"), lineWidth(13f), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND)))
                s.addLayer(LineLayer("route-core", "route").withProperties(lineColor("#2D7DF6"), lineWidth(9f), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND)))
                s.addLayer(CircleLayer("pts", "pts").withProperties(circleRadius(Expression.get("r")), circleColor(Expression.get("c")), circleStrokeColor("#FFFFFF"), circleStrokeWidth(2.5f)))
                s.addImage("user-arrow", arrowBitmap())
                s.addLayer(SymbolLayer("user", "user").withProperties(iconImage(Expression.get("img")), iconRotate(Expression.get("b")), iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP), iconAllowOverlap(true), iconIgnorePlacement(true), iconSize(1f)))
                applyPadding()
                pending.forEach { it() }; pending.clear()
                drawRoutes(); drawPoints(); drawUser()
            }
        }
    }

    private fun ready(f: () -> Unit) { if (style != null) f() else pending += f }

    private fun applyPadding() {
        val m = map ?: return
        val top = (height * (2 * centerY - 1)).coerceAtLeast(0f).toDouble()
        m.easeCamera(CameraUpdateFactory.paddingTo(0.0, top, 0.0, 0.0), 1)
    }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); applyPadding() }

    fun setUser(lat: Double, lon: Double, bearing: Float?) {
        userLat = lat; userLon = lon; if (bearing != null) userBearing = bearing
        ready { drawUser() }
        if (follow) centerOnUser(true)
    }
    fun centerOnUser(animate: Boolean) {
        val m = map ?: return
        if (userLat.isNaN()) return
        lat = userLat; lon = userLon
        val b = CameraPosition.Builder().target(LatLng(lat, lon)).zoom(zoom.toDouble())
        if (rotateWithUser && !userBearing.isNaN()) b.bearing(userBearing.toDouble()) else if (!rotateWithUser) b.bearing(0.0)
        b.tilt(tilt)
        if (animate) m.easeCamera(CameraUpdateFactory.newCameraPosition(b.build()), 900) else m.cameraPosition = b.build()
    }
    /** Dời camera tới (lat, lon, zoom) hiện tại. */
    fun jump() { ready { map?.cameraPosition = CameraPosition.Builder().target(LatLng(lat, lon)).zoom(zoom.toDouble()).build() } }

    /** Dời/zoom để thấy hết các điểm (lề px). */
    fun fit(pts: List<DoubleArray>, padPx: Int, padBottomPx: Int = padPx, padTopPx: Int = padPx) {
        if (pts.size < 2) return
        ready {
            val b = LatLngBounds.Builder(); pts.forEach { b.include(LatLng(it[0], it[1])) }
            map?.easeCamera(CameraUpdateFactory.newLatLngBounds(b.build(), padPx, padTopPx, padPx, padBottomPx), 600)
        }
    }

    private fun line(pts: List<DoubleArray>) = LineString.fromLngLats(pts.map { Point.fromLngLat(it[1], it[0]) })
    private fun drawRoutes() {
        val s = style ?: return
        s.getSourceAs<GeoJsonSource>("route")?.setGeoJson(FeatureCollection.fromFeatures(routes.filter { it.third && it.first.size >= 2 }.map { Feature.fromGeometry(line(it.first)) }))
        s.getSourceAs<GeoJsonSource>("alts")?.setGeoJson(FeatureCollection.fromFeatures(routes.filter { !it.third && it.first.size >= 2 }.map { Feature.fromGeometry(line(it.first)) }))
    }
    private fun drawPoints() {
        val s = style ?: return
        val fs = ArrayList<Feature>()
        markers.forEach { fs += Feature.fromGeometry(Point.fromLngLat(it[1], it[0])).apply { addNumberProperty("r", 8f); addStringProperty("c", "#FF9F0A") } }
        dest?.let { fs += Feature.fromGeometry(Point.fromLngLat(it[1], it[0])).apply { addNumberProperty("r", 9f); addStringProperty("c", "#E53935") } }
        s.getSourceAs<GeoJsonSource>("pts")?.setGeoJson(FeatureCollection.fromFeatures(fs))
    }
    private fun drawUser() {
        val s = style ?: return
        if (userLat.isNaN()) { s.getSourceAs<GeoJsonSource>("user")?.setGeoJson(FeatureCollection.fromFeatures(emptyList())); return }
        val f = Feature.fromGeometry(Point.fromLngLat(userLon, userLat)).apply { addStringProperty("img", "user-arrow"); addNumberProperty("b", if (userBearing.isNaN()) 0f else userBearing) }
        s.getSourceAs<GeoJsonSource>("user")?.setGeoJson(f)
    }

    /** Mũi tên vị trí: chevron xanh viền trắng cao ~28 dp. */
    private fun arrowBitmap(): Bitmap {
        val d = resources.displayMetrics.density; val sz = (40 * d).toInt(); val b = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888); val c = Canvas(b)
        val cx = sz / 2f; val cy = sz / 2f
        val p = Path().apply { moveTo(cx, cy - 14 * d); lineTo(cx + 12 * d, cy + 13 * d); lineTo(cx, cy + 7 * d); lineTo(cx - 12 * d, cy + 13 * d); close() }
        c.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 5f * d; strokeJoin = Paint.Join.ROUND })
        c.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(45, 125, 246) })
        return b
    }

    // vòng đời MapView của MapLibre (Activity gọi)
    fun onStart() = view.onStart()
    fun onResume() = view.onResume()
    fun onPause() = view.onPause()
    fun onStop() = view.onStop()
    fun onDestroy() = view.onDestroy()
    fun onLowMemory() = view.onLowMemory()
}
