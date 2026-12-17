package app.bandmap

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import app.bandmap.log.DeviceCreds
import app.bandmap.log.LogImporter
import app.bandmap.map.MapRenderer
import app.bandmap.nav.NavService
import app.bandmap.miwear.Cmd
import app.bandmap.miwear.Command
import app.bandmap.miwear.LinkKind
import app.bandmap.miwear.MiWearCrypto
import app.bandmap.miwear.MiWearSession
import app.bandmap.miwear.RpkInstaller
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Đường BLE/SPP trực tiếp (dùng khoá lấy từ nhật ký Mi Fitness):
 * 1. nạp log zip -> encryptKey, MAC, did; 2. nối thẳng tới band và xác thực;
 * 3. liệt kê / cài RPK; 4. gửi tin tới app trên band.
 * Trước khi nối: buộc dừng Mi Fitness để nó nhả kết nối.
 */
class DirectLinkActivity : Activity() {
    private lateinit var out: TextView
    private lateinit var status: TextView
    private var creds: DeviceCreds? = null
    private var session: MiWearSession? = null
    private var kind = LinkKind.SPP
    private var rpkList: List<Cmd.RpkInfo> = emptyList()
    private val wearPkg = "app.bandmap"
    private val ts = SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT)

    private fun log(s: String) { android.util.Log.i("BandMap", s); runOnUiThread { out.append("${ts.format(Date())} $s\n") } }

    // ---- điều khiển bằng adb (chỉ để thử): am start -n app.bandmap/.DirectLinkActivity --es importFile <path> --ez autoConnect true --es kind SPP --es rpkFile <path> --ez sendTest true
    private var autoRpk: String? = null
    private var autoSend = false
    // fastEcho: ngay sau auth mở app và bắn tin thử liên tiếp trong cửa sổ ~2 s trước khi mi_connect_service cướp kênh; reconnect = số lần tự nối lại
    private var fastEcho = false
    private var reconnectLeft = 0
    private var echoSent = false
    private fun handleDebugIntent() {
        val i = intent ?: return
        i.getStringExtra("kind")?.let { k -> kind = if (k.equals("GATT", true)) LinkKind.GATT else LinkKind.SPP }
        autoRpk = i.getStringExtra("rpkFile")?.let { f ->
            // "asset:bandmap.rpk" = app band đóng gói trong APK → chép ra files/ rồi cài như file thường
            if (f.startsWith("asset:")) java.io.File(filesDir, "bundled.rpk").also { out -> assets.open(f.removePrefix("asset:")).use { a -> out.outputStream().use { a.copyTo(it) } } }.absolutePath else f
        }
        if (i.getBooleanExtra("pickLog", false)) pickLog()
        autoSend = i.getBooleanExtra("sendTest", false)
        fastEcho = i.getBooleanExtra("fastEcho", false)
        reconnectLeft = i.getIntExtra("reconnect", 0)
        if (i.getBooleanExtra("scanLe", false)) scanLe()
        val imp = i.getStringExtra("importFile")
        val auto = i.getBooleanExtra("autoConnect", false)
        if (imp != null) {
            log("[adb] nạp log từ $imp")
            Thread {
                try {
                    val r = java.io.File(imp).inputStream().use { LogImporter.fromAny(it) }
                    runOnUiThread { onImported(r); if (auto) connect() }
                } catch (e: Exception) { log("[adb] đọc log lỗi: $e") }
            }.start()
        } else if (auto) connect()
    }

    private fun autoAfterList() {
        val rpkPath = autoRpk
        if (rpkPath != null && (ourApp() == null || intent?.getBooleanExtra("forceInstall", false) == true)) {
            // giữ autoRpk cho tới khi band xác nhận (20/2): gói lớn có thể bị đứt kênh giữa chừng, lần nối lại sẽ cài tiếp
            log("[adb] cài $wearPkg từ $rpkPath")
            val s = session ?: return
            val bytes = java.io.File(rpkPath).readBytes()
            RpkInstaller(s, ::log).install(bytes, onProgress = { p -> if (p % 20 == 0) log("upload $p%") }) { r ->
                r.onSuccess { m -> autoRpk = null; log("✔ đã cài ${m.id} v${m.versionCode}"); getSharedPreferences("nav", MODE_PRIVATE).edit().putString("installedRpk", "v${m.versionName ?: m.versionCode}").apply(); listRpk() }.onFailure { log("✘ cài lỗi: ${it.message}") }
            }
            return
        }
        if (autoSend && ourApp() != null) {
            autoSend = false
            log("[adb] mở app rồi gửi tin thử")
            launchApp()
            android.os.Handler(mainLooper).postDelayed({ sendTest() }, 1500)
            android.os.Handler(mainLooper).postDelayed({ sendTest() }, 8000)
        }
    }

    private val prefs by lazy {
        val mk = MasterKey.Builder(this).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(this, "creds", mk, EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV, EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
    }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 48, 24, 24); fitsSystemWindows = true }
        status = TextView(this).apply { textSize = 13f }
        root.addView(status)
        fun btn(t: String, f: () -> Unit) = root.addView(Button(this).apply { text = t; setOnClickListener { runCatching(f).onFailure { e -> log("Lỗi: $e") } } })
        btn("A. Nạp log Mi Fitness (.zip)") { pickLog() }
        btn("B. Nối trực tiếp (SPP ↔ GATT: bấm giữ để đổi)") { connect() }.also {
            (root.getChildAt(root.childCount - 1) as Button).setOnLongClickListener { kind = if (kind == LinkKind.SPP) LinkKind.GATT else LinkKind.SPP; refresh(); true }
        }
        btn("C. Danh sách app (RPK) trên band") { listRpk() }
        btn("D. Cài RPK từ file (.rpk)") { pickRpk() }
        btn("E. Mở app $wearPkg trên band") { launchApp() }
        btn("F. Gửi tin thử tới $wearPkg") { sendTest() }
        btn("G. Ngắt") { session?.close(); session = null; refresh() }
        btn("Xoá log màn hình") { out.text = "" }
        out = TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 11f; setTextIsSelectable(true) }
        root.addView(ScrollView(this).apply { addView(out) })
        setContentView(root)
        loadCreds()
        refresh()
        ensurePermissions()
        handleDebugIntent()
    }

    private fun refresh() {
        val c = creds
        status.text = buildString {
            append("Khoá: "); append(c?.masked() ?: "chưa có (bấm A)"); append('\n')
            append("Kênh: $kind"); session?.let { append(" · ${if (it.authenticated) "đã xác thực" else "đang nối"}") }
        }
    }

    private fun ensurePermissions() {
        if (Build.VERSION.SDK_INT >= 31) {
            val need = listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 1)
        }
    }

    // ---- A. log ----
    private fun pickLog() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/x-zip-compressed", "text/plain", "application/octet-stream"))
        startActivityForResult(i, 10)
    }

    private fun pickRpk() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 11)
    }

    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        val uri = data?.data ?: return
        when (req) {
            10 -> importLog(uri)
            11 -> installRpk(uri)
        }
    }

    private fun importLog(uri: Uri) {
        log("đọc log $uri …")
        Thread {
            try {
                val r = contentResolver.openInputStream(uri)!!.use { LogImporter.fromAny(it) }
                runOnUiThread { onImported(r) }
            } catch (e: Exception) { log("đọc log lỗi: $e") }
        }.start()
    }

    private fun onImported(r: LogImporter.ImportResult) {
        log("quét ${r.filesScanned} file, ${r.bytesScanned / 1024} KB; encryptKey=${if (r.hasKey) "có" else "KHÔNG"}; did=${r.did}; model=${r.model}; MAC ứng viên=${r.macCandidates.size}${if (r.multipleDids) "; nhiều did, chọn cái hay gặp nhất" else ""}")
        if (!r.hasKey) { log("Không tìm thấy encryptKey trong log. Đồng bộ band với Mi Fitness rồi xuất log mới."); return }
        val bonded = bondedAddresses()
        val chosen = r.macCandidates.firstOrNull { it.first in bonded }?.first
            ?: r.macCandidates.firstOrNull()?.first
        if (chosen == null) { log("Log không có MAC đầy đủ."); return }
        if (chosen !in bonded) log("⚠ MAC $chosen không nằm trong thiết bị Bluetooth đã ghép (${bonded.size} cái). SPP sẽ không nối được; GATT có thể vẫn được.")
        creds = r.toCreds(chosen)
        prefs.edit().putString("mac", creds!!.mac).putString("key", creds!!.encryptKey).putString("did", creds!!.did).putString("model", creds!!.model).putString("name", creds!!.name).apply()
        log("✔ đã lưu khoá (mã hoá trong app): ${creds!!.masked()}")
        refresh()
    }

    private fun loadCreds() {
        val mac = prefs.getString("mac", null) ?: return
        val key = prefs.getString("key", null) ?: return
        creds = DeviceCreds(mac, key, prefs.getString("did", null), prefs.getString("model", null), prefs.getString("name", null))
    }

    private fun bondedAddresses(): Set<String> {
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return emptySet()
        val a = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter ?: return emptySet()
        return a.bondedDevices.map { it.address.uppercase() }.toSet()
    }

    // ---- B. nối ----
    private fun connect() {
        val c = creds ?: return log("Chưa có khoá (bấm A)")
        if (session != null) return log("đang có phiên, bấm G trước")
        if (isMiFitnessRunning()) log("⚠ Mi Fitness có thể đang giữ kết nối. Buộc dừng Mi Fitness (Cài đặt → Ứng dụng → Mi Fitness → Buộc dừng) nếu nối thất bại.")
        val s = MiWearSession(this, c, kind, ::log)
        s.onAuthenticated = { refresh(); if (fastEcho) fastEchoStart() else listRpk() }
        s.onClosed = { r ->
            session = null; refresh()
            if (reconnectLeft > 0 && r != "AUTH_KEY_REJECTED") {
                reconnectLeft--
                log("[adb] tự nối lại sau 1 s (còn $reconnectLeft lần)")
                android.os.Handler(mainLooper).postDelayed({ if (session == null) connect() }, 1000)
            }
        }
        s.listeners.add { c2 -> onCommand(c2) }
        session = s
        s.connect()
        refresh()
    }

    private fun isMiFitnessRunning(): Boolean = try { packageManager.getPackageInfo("com.xiaomi.wearable", 0); true } catch (_: Exception) { false }

    private fun onCommand(c: Command) {
        if (c.type == Cmd.TYPE_RPK && c.subtype == Cmd.RPK_MESSAGE_FROM_WATCH) {
            Cmd.parseRpkMessage(c)?.let { (id, p) -> log("◀ từ $id: ${runCatching { String(p, Charsets.UTF_8) }.getOrElse { MiWearCrypto.hex(p) }}") }
        }
        if (c.type == Cmd.TYPE_RPK && c.subtype == Cmd.RPK_REQUEST_PHONE_APP_STATUS) {
            // Band hỏi "app điện thoại <pkg> có đang nối không?" → trả lời ngay; nếu không, interconnect.send() trên band sẽ fail
            val (id, sha) = Cmd.parsePhoneAppRequest(c) ?: return
            val st = if (id == wearPkg || id == targetPkg) Cmd.PHONE_APP_CONNECTED else Cmd.PHONE_APP_NOT_INSTALLED
            session?.send(Cmd.phoneAppStatus(id, sha, st))
            log("↩ trả lời 20/7 cho $id: status=$st")
            if (fastEcho && id == targetPkg && !echoSent) {
                echoSent = true
                if (intent?.getBooleanExtra("sendNav", false) == true) { log("[adb] app đích đang mở → gửi chỉ dẫn thử kèm icon"); sendNavTest() }
                if (intent?.getBooleanExtra("sendFrame", false) == true) { log("[adb] app đích đang mở → gửi khung bản đồ thử"); sendFrame() }
                else { log("[adb] app đích đang mở → gửi tin thử ngay"); sendTest(); android.os.Handler(mainLooper).postDelayed({ sendTest() }, 400) }
            }
        }
    }

    /** Chữ ký SHA-1 debug keystore của APK (band trả về trong RPK list); dùng khi không kịp hỏi danh sách. */
    private val debugSha = MiWearCrypto.unhex("57462f09ee92a134a0456662b915e588289eabe3")

    private fun fastEchoStart() {
        echoSent = false
        val s = session ?: return
        // hỏi danh sách (~0,2 s) để có sha thật của gói đích, rồi mở ngay
        s.request(Cmd.rpkList(), 5_000, matcher = { c -> if (c.type == Cmd.TYPE_RPK && c.subtype == Cmd.RPK_LIST) Cmd.parseRpkList(c) else null }) { r ->
            r.onSuccess { l ->
                rpkList = l
                log("RPK trên band (${l.size}): " + l.joinToString("; ") { "${it.id} sha=${MiWearCrypto.hex(it.sha)}" })
                log("[adb] fastEcho: mở $targetPkg ngay")
                launchApp()
            }.onFailure { log("RPK_LIST_INSTALLED_FAILED: ${it.message}") }
        }
    }
    /** Gói đích cho thử nghiệm (mặc định app của mình; --es pkg <gói> để thử RPK khác). */
    private val targetPkg: String get() = intent?.getStringExtra("pkg") ?: wearPkg

    /** Quét BLE 8 s: band có quảng bá LE không (để biết GATT fe95 có khả thi). Địa chỉ in che 4 byte đầu. */
    private fun scanLe() {
        val adapter = (getSystemService(BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager).adapter ?: return log("không có BT")
        val scanner = adapter.bluetoothLeScanner ?: return log("không có LE scanner (BT tắt?)")
        val seen = HashMap<String, String>()
        val target = creds?.mac?.uppercase()
        val cb = object : android.bluetooth.le.ScanCallback() {
            override fun onScanResult(type: Int, r: android.bluetooth.le.ScanResult) {
                val d = r.device; val a = d.address.uppercase()
                val name = r.scanRecord?.deviceName ?: runCatching { d.name }.getOrNull() ?: ""
                val svc = r.scanRecord?.serviceUuids?.joinToString(",") { it.uuid.toString().take(8) } ?: ""
                val key = "$a|$name"
                if (seen.containsKey(key)) return
                seen[key] = name
                val hit = a == target || name.contains("Band", true) || name.contains("Xiaomi", true) || svc.contains("0000fe95")
                if (hit) log("[LE] ${"*".repeat(11)}${a.takeLast(6)} name='$name' rssi=${r.rssi} svc=[$svc] connectable=${r.isConnectable} type=${runCatching { d.addressType }.getOrNull()}")
            }
            override fun onScanFailed(code: Int) { log("[LE] quét lỗi $code") }
        }
        log("[LE] quét 8 s…")
        scanner.startScan(null, android.bluetooth.le.ScanSettings.Builder().setScanMode(android.bluetooth.le.ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb)
        android.os.Handler(mainLooper).postDelayed({ scanner.stopScan(cb); log("[LE] xong, ${seen.size} thiết bị LE nhìn thấy") }, 8000)
    }

    // ---- C. danh sách ----
    private fun listRpk() {
        val s = session ?: return log("chưa nối")
        s.request(Cmd.rpkList(), 10_000, matcher = { c -> if (c.type == Cmd.TYPE_RPK && c.subtype == Cmd.RPK_LIST) Cmd.parseRpkList(c) else null }) { r ->
            r.onSuccess { l -> rpkList = l; log("RPK trên band (${l.size}): " + l.joinToString("; ")); autoAfterList() }
             .onFailure { log("RPK_LIST_INSTALLED_FAILED: ${it.message}") }
        }
    }

    // ---- D. cài ----
    private fun installRpk(uri: Uri) {
        val s = session ?: return log("chưa nối")
        val bytes = contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        RpkInstaller(s, ::log).install(bytes, onProgress = { p -> if (p % 10 == 0) log("upload $p%") }) { r ->
            r.onSuccess { m -> log("✔ đã cài ${m.id} v${m.versionCode}"); getSharedPreferences("nav", MODE_PRIVATE).edit().putString("installedRpk", "v${m.versionName ?: m.versionCode}").apply(); listRpk() }
             .onFailure { log("✘ cài lỗi: ${it.message}") }
        }
    }

    private fun ourApp(): Cmd.RpkInfo? = rpkList.firstOrNull { it.id == targetPkg }

    // ---- E. mở ----
    private fun launchApp() {
        val s = session ?: return log("chưa nối")
        val app = ourApp() ?: return log("$wearPkg chưa có trong danh sách (bấm C, hoặc cài bằng D)")
        s.request(Cmd.rpkLaunch(app.id, app.sha ?: ByteArray(0)), 10_000, matcher = { c -> if (c.type == Cmd.TYPE_RPK && c.subtype == Cmd.RPK_LAUNCHED) c else null }) { r ->
            r.onSuccess { log("✔ band báo đã mở app") }.onFailure { log("mở app: ${it.message}") }
        }
    }

    // ---- F. gửi ----
    private fun sendTest() {
        val s = session ?: return log("chưa nối")
        val app = ourApp() ?: return log("$wearPkg chưa có trên band")
        val payload = """{"type":"hello","t":${System.currentTimeMillis()}}""".toByteArray()
        s.send(Cmd.rpkMessage(app.id, app.sha ?: ByteArray(0), payload))
        log("▶ đã gửi ${payload.size} byte tới ${app.id}")
    }

    /** Thử chỉ dẫn dạng chữ + icon mũi tên vẽ tay (PNG 16 mức xám) theo giao thức nav của NavService; band trả {type:'navok'}. */
    private fun sendNavTest() {
        val s = session ?: return log("chưa nối")
        val target = ourApp() ?: return log("$wearPkg chưa có trên band")
        val px = 110
        val bmp = android.graphics.Bitmap.createBitmap(px, px, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp); c.drawColor(0xFF000000.toInt())
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); strokeWidth = 14f; style = android.graphics.Paint.Style.STROKE; strokeCap = android.graphics.Paint.Cap.ROUND; strokeJoin = android.graphics.Paint.Join.ROUND }
        c.drawPath(android.graphics.Path().apply { moveTo(36f, 96f); lineTo(36f, 42f); lineTo(76f, 42f) }, p)   // lên rồi rẽ phải
        p.style = android.graphics.Paint.Style.FILL
        c.drawPath(android.graphics.Path().apply { moveTo(70f, 20f); lineTo(98f, 42f); lineTo(70f, 64f); close() }, p)
        val arr = IntArray(px * px); bmp.getPixels(arr, 0, px, 0, 0, px, px)
        val icon = android.util.Base64.encodeToString(app.bandmap.map.IndexedPng.encode(app.bandmap.map.IndexedPng.toGray(arr, 1f), px, px), android.util.Base64.NO_WRAP)
        val msg = org.json.JSONObject().put("type", "nav").put("ins", "Rẽ phải vào Láng Hạ").put("dist", "350 m").put("street", "Láng Hạ").put("eta", "12 phút · 3,4 km · 22:30").put("icon", icon).toString().toByteArray()
        if (msg.size > NavService.MAX_MSG_BYTES) return log("tin nav ${msg.size} B vượt giới hạn, không gửi")
        s.send(Cmd.rpkMessage(target.id, target.sha ?: ByteArray(0), msg))
        log("▶ đã gửi nav ${msg.size} byte (icon ${icon.length} ký tự)")
        // danh sách bước tiếp theo (thử bố cục cuộn); echo sau đó chứng tỏ trang vẫn chạy
        val steps = """{"type":"steps","l":[{"i":"right","t":"Rẽ phải vào Láng Hạ","d":"78 m"},{"i":"left","t":"Rẽ trái","d":"170 m"},{"i":"roundabout","t":"Vòng xuyến, lối ra 2","d":"250 m"},{"i":"arrive","t":"Đích","d":"322 m"}]}""".toByteArray()
        s.send(Cmd.rpkMessage(target.id, target.sha ?: ByteArray(0), steps))
        log("▶ đã gửi steps ${steps.size} byte")
    }

    /** Thử đường ảnh: vẽ bản đồ tại lat/lon (extra, mặc định Hồ Gươm) rồi gửi theo đúng giao thức frame của NavService; band trả {type:'img'}. */
    private fun sendFrame() {
        val s = session ?: return log("chưa nối")
        val target = ourApp() ?: return log("$targetPkg chưa có trên band")
        val lat = intent?.getDoubleExtra("lat", 21.0285) ?: 21.0285
        val lon = intent?.getDoubleExtra("lon", 105.8542) ?: 105.8542
        val zoom = intent?.getIntExtra("zoom", 16) ?: 16
        Thread {
            try {
                val f = MapRenderer(this) { m: String -> log(m) }.renderPng(lat, lon, zoom, NavService.FRAME_W, NavService.FRAME_H, 35f)
                val b64 = android.util.Base64.encodeToString(f.png, android.util.Base64.NO_WRAP)
                val chunk = intent?.getIntExtra("chunk", NavService.CHUNK) ?: NavService.CHUNK
                val n = (b64.length + chunk - 1) / chunk
                log("khung ${f.png.size} B PNG, ${b64.length} ký tự base64, $n mảnh, thiếu ${f.tilesMissing} tile")
                if (f.png.size > NavService.MAX_FRAME_BYTES) { log("khung quá lớn, không gửi"); return@Thread }
                runOnUiThread {
                    for (i in 0 until n) {
                        val part = b64.substring(i * chunk, minOf(b64.length, (i + 1) * chunk))
                        val msg = org.json.JSONObject().put("type", "frame").put("id", 1).put("n", n).put("i", i).put("w", NavService.FRAME_W).put("h", NavService.FRAME_H).put("len", f.png.size).put("d", part).toString()
                        val bytes = msg.toByteArray()
                        if (bytes.size > NavService.MAX_MSG_BYTES) { log("tin $i vượt ${NavService.MAX_MSG_BYTES} byte, dừng"); return@runOnUiThread }
                        s.send(Cmd.rpkMessage(target.id, target.sha ?: ByteArray(0), bytes))
                    }
                    log("▶ đã gửi $n mảnh khung (mảnh $chunk ký tự)")
                    android.os.Handler(mainLooper).postDelayed({ sendTest() }, 2500) // hello sau khung: kênh còn sống không?
                }
            } catch (e: Exception) { log("vẽ/gửi khung lỗi: $e") }
        }.start()
    }

    override fun onDestroy() { session?.close(); super.onDestroy() }

    override fun onRequestPermissionsResult(rc: Int, p: Array<out String>, g: IntArray) {
        if (g.any { it != PackageManager.PERMISSION_GRANTED }) Toast.makeText(this, "Cần quyền Bluetooth để nối band", Toast.LENGTH_LONG).show()
    }
}
