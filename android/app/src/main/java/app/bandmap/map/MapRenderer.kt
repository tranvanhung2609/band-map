package app.bandmap.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.tan

/**
 * Vẽ ảnh bản đồ cho band từ tile OpenStreetMap (256 px, Web Mercator), tâm là vị trí hiện tại,
 * xoay theo hướng di chuyển (hướng đi luôn hướng lên), có mũi tên vị trí. Tile được cache trên đĩa
 * (`cacheDir/tiles/z/x/y.png`) nên chỉ tải khi sang vùng mới.
 *
 * Kết quả là JPEG (nhỏ hơn PNG nhiều với ảnh bản đồ) để gửi qua Mi Fitness (giới hạn ~16 KB/tin, chia mảnh).
 */
class MapRenderer(ctx: Context, private val log: (String) -> Unit = {}) {
    private val cacheDir = File(ctx.cacheDir, "tiles").apply { mkdirs() }
    /** Máy chủ tile. OSM yêu cầu User-Agent nhận diện ứng dụng và dùng vừa phải (cache). */
    var tileUrl = "https://tile.openstreetmap.org/{z}/{x}/{y}.png"
    private val userAgent = "BandMap/0.1 (personal watch map; Android)"
    private val mem = object : android.util.LruCache<String, Bitmap>(24) {}
    /** Tuyến đường ([lat, lon]) và điểm đến để vẽ đè lên bản đồ (null = không vẽ). */
    @Volatile var route: List<DoubleArray>? = null
    @Volatile var dest: DoubleArray? = null

    data class Frame(val jpeg: ByteArray, val width: Int, val height: Int, val tilesMissing: Int)

    /** Khung PNG indexed 16 mức xám (cách an toàn cho band: ~4–8 KB cho 212×212). */
    data class PngFrame(val png: ByteArray, val width: Int, val height: Int, val tilesMissing: Int)

    /** Khung PNG 16 mức xám width×height; vị trí đặt ở 70 % chiều cao (nhìn trước nhiều hơn). */
    fun renderPng(lat: Double, lon: Double, zoom: Int, width: Int, height: Int, bearing: Float?): PngFrame {
        val (bmp, missing) = renderBitmap(lat, lon, zoom, width, height, bearing, 0.7f)
        val px = IntArray(width * height)
        bmp.getPixels(px, 0, width, 0, 0, width, height)
        bmp.recycle()
        return PngFrame(IndexedPng.encode(IndexedPng.toGray(px, 1.25f, invert = true), width, height), width, height, missing)
    }

    /**
     * @param bearing hướng di chuyển (độ, 0 = bắc); null = không xoay (bắc hướng lên)
     * @param quality JPEG 0-100
     */
    fun render(lat: Double, lon: Double, zoom: Int, width: Int, height: Int, bearing: Float?, quality: Int = 45): Frame {
        val (out, missing) = renderBitmap(lat, lon, zoom, width, height, bearing)
        val bos = ByteArrayOutputStream()
        out.compress(Bitmap.CompressFormat.JPEG, quality, bos)
        out.recycle()
        return Frame(bos.toByteArray(), width, height, missing)
    }

    /** Vẽ bitmap ARGB_8888 width×height (tâm = vị trí, xoay theo bearing nếu có). Trả (bitmap, số tile thiếu). */
    fun renderBitmap(lat: Double, lon: Double, zoom: Int, width: Int, height: Int, bearing: Float?, centerY: Float = 0.6f): Pair<Bitmap, Int> {
        val n = 2.0.pow(zoom)
        val px = (lon + 180.0) / 360.0 * n * 256          // toạ độ pixel toàn cục của tâm
        val latR = Math.toRadians(lat)
        val py = (1.0 - ln(tan(latR) + 1 / cos(latR)) / PI) / 2.0 * n * 256

        // Vẽ vùng vuông đủ lớn để sau khi xoay vẫn phủ kín khung width×height
        val diag = Math.ceil(Math.hypot(width.toDouble(), height.toDouble())).toInt()
        val square = Bitmap.createBitmap(diag, diag, Bitmap.Config.RGB_565)
        val c = Canvas(square); c.drawColor(Color.rgb(230, 230, 230))
        val left = px - diag / 2.0; val top = py - diag / 2.0
        val tx0 = floor(left / 256).toInt(); val ty0 = floor(top / 256).toInt()
        val tx1 = floor((left + diag) / 256).toInt(); val ty1 = floor((top + diag) / 256).toInt()
        var missing = 0
        val maxTile = n.toInt() - 1
        for (ty in ty0..ty1) for (tx in tx0..tx1) {
            if (ty < 0 || ty > maxTile) continue
            val txw = ((tx % n.toInt()) + n.toInt()) % n.toInt()
            val b = tile(zoom, txw, ty)
            if (b == null) { missing++; continue }
            c.drawBitmap(b, (tx * 256 - left).toFloat(), (ty * 256 - top).toFloat(), null)
        }

        drawRoute(c, n, left, top)
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val oc = Canvas(out)
        oc.save()
        // Tâm vị trí đặt ở 60 % chiều cao để nhìn được phía trước nhiều hơn khi xoay theo hướng đi
        val cx = width / 2f; val cy = height * centerY
        oc.translate(cx, cy)
        if (bearing != null) oc.rotate(-bearing)
        oc.drawBitmap(square, -diag / 2f, -diag / 2f, null)
        oc.restore()
        drawMarker(oc, cx, cy, bearing != null)
        square.recycle()
        return out to missing
    }

    /** Đường đi: viền đen + lõi trắng (nổi trên bản đồ xám), điểm đến là vòng tròn đen viền trắng. Vẽ trước khi xoay. */
    private fun drawRoute(c: Canvas, n: Double, left: Double, top: Double) {
        fun proj(lat: Double, lon: Double): Pair<Float, Float> {
            val x = (lon + 180.0) / 360.0 * n * 256 - left
            val r = Math.toRadians(lat)
            val y = (1.0 - ln(tan(r) + 1 / cos(r)) / PI) / 2.0 * n * 256 - top
            return x.toFloat() to y.toFloat()
        }
        route?.takeIf { it.size >= 2 }?.let { pts ->
            val path = Path()
            pts.forEachIndexed { i, p -> val (x, y) = proj(p[0], p[1]); if (i == 0) path.moveTo(x, y) else path.lineTo(x, y) }
            val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 11f; color = Color.BLACK; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
            val core = Paint(edge).apply { strokeWidth = 6f; color = Color.WHITE }
            c.drawPath(path, edge); c.drawPath(path, core)
        }
        dest?.let { d ->
            val (x, y) = proj(d[0], d[1])
            c.drawCircle(x, y, 10f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK })
            c.drawCircle(x, y, 10f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 3f })
            c.drawCircle(x, y, 3.5f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
        }
    }

    private fun drawMarker(c: Canvas, x: Float, y: Float, arrow: Boolean) {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; style = Paint.Style.FILL }
        val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 3f }
        if (arrow) {
            val p = Path().apply { moveTo(x, y - 16); lineTo(x + 11, y + 12); lineTo(x, y + 5); lineTo(x - 11, y + 12); close() }
            c.drawPath(p, fill); c.drawPath(p, edge)
        } else { c.drawCircle(x, y, 9f, fill); c.drawCircle(x, y, 9f, edge) }
    }

    /** Tile từ bộ nhớ → đĩa → mạng. Trả null nếu chưa tải được (vẽ nền xám, lần sau thử lại). */
    fun tile(z: Int, x: Int, y: Int): Bitmap? {
        val key = "$z/$x/$y"
        mem.get(key)?.let { return it }
        val f = File(cacheDir, "$z/$x/$y.png")
        if (f.exists()) BitmapFactory.decodeFile(f.path)?.let { mem.put(key, it); return it }
        return try {
            val conn = (URL(tileUrl.replace("{z}", "$z").replace("{x}", "$x").replace("{y}", "$y")).openConnection() as HttpURLConnection)
            conn.setRequestProperty("User-Agent", userAgent); conn.connectTimeout = 5000; conn.readTimeout = 8000
            val bytes = conn.inputStream.use { it.readBytes() }
            f.parentFile?.mkdirs(); f.writeBytes(bytes)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.also { mem.put(key, it) }
        } catch (e: Exception) { log("tile $key lỗi: ${e.message}"); null }
    }

    companion object {
        /** Mét trên mỗi pixel ở zoom/lat (để chọn zoom theo tốc độ). */
        fun metersPerPixel(lat: Double, zoom: Int) = 156543.03 * cos(Math.toRadians(lat)) / 2.0.pow(zoom)
        fun tile2lat(y: Int, z: Int): Double { val n = PI - 2.0 * PI * y / 2.0.pow(z); return Math.toDegrees(atan(0.5 * (exp(n) - exp(-n)))) }
    }
}
