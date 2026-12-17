package app.bandmap.log

import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.util.zip.ZipInputStream

/**
 * Đọc file log xuất từ Mi Fitness (zip hoặc .log/.txt/.json) và lấy ra
 * dữ liệu cần để nối thẳng tới band: encryptKey, MAC, did, model, tên.
 *
 * Chỉ dùng regex trên từng dòng, không cần biết cấu trúc log. Mỗi giá trị
 * được đếm số lần xuất hiện; giá trị hay gặp nhất được chọn. Khoá là bí mật:
 * không in ra log, chỉ hiển thị dạng che bằng [DeviceCreds.masked].
 */
object LogImporter {
    /** Giới hạn đọc để tránh file quá lớn: tổng và từng entry. */
    const val MAX_TOTAL_BYTES = 96L * 1024 * 1024
    const val MAX_ENTRY_BYTES = 24L * 1024 * 1024

    private val RX_ENCRYPT_KEY_JSON = Regex("""(?i)["']encryptKey["']\s*:\s*["']([0-9a-f]{32})["']""")
    private val RX_ENCRYPT_KEY_EQ = Regex("""(?i)\bencryptKey\s*=\s*["']?([0-9a-f]{32})""")
    private val RX_AUTH_KEY_JSON = Regex("""(?i)["']authKey["']\s*:\s*["']([0-9a-f]{32})["']""")
    private val RX_MAC = Regex("""\b((?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2})\b""")
    private val RX_DID = Regex("""(?i)(?:["']did["']\s*:|\bdid\s*=)\s*["']?(\d{6,18})\b""")
    private val RX_MODEL = Regex("""(?i)(?:["']model["']\s*:\s*["']|\bmodel\s*=\s*["']?)(miwear\.[a-z0-9_.]+|[a-z0-9_.]+\.[a-z0-9_.]+)""")
    private val RX_NAME = Regex("""(?i)\bname\s*=\s*'([^']{2,40})'""")

    class Counter {
        val map = LinkedHashMap<String, Int>()
        fun add(v: String) { map[v] = (map[v] ?: 0) + 1 }
        fun best(): String? = map.maxByOrNull { it.value }?.key
        fun ranked(): List<Pair<String, Int>> = map.entries.sortedByDescending { it.value }.map { it.key to it.value }
    }

    class Accumulator {
        val encryptKeys = Counter()
        val authKeys = Counter()
        val macs = Counter()
        val dids = Counter()
        val models = Counter()
        val names = Counter()
        var filesScanned = 0
        var bytesScanned = 0L

        fun feedLine(line: String) {
            RX_ENCRYPT_KEY_JSON.findAll(line).forEach { encryptKeys.add(it.groupValues[1].lowercase()) }
            RX_ENCRYPT_KEY_EQ.findAll(line).forEach { encryptKeys.add(it.groupValues[1].lowercase()) }
            RX_AUTH_KEY_JSON.findAll(line).forEach { authKeys.add(it.groupValues[1].lowercase()) }
            RX_MAC.findAll(line).forEach { macs.add(it.groupValues[1].uppercase()) }
            RX_DID.findAll(line).forEach { dids.add(it.groupValues[1]) }
            RX_MODEL.findAll(line).forEach { models.add(it.groupValues[1]) }
            RX_NAME.findAll(line).forEach { names.add(it.groupValues[1].trim()) }
        }

        fun result(): ImportResult = ImportResult(
            encryptKey = encryptKeys.best(),
            authKey = authKeys.best(),
            macCandidates = macs.ranked(),
            did = dids.best(),
            model = models.best(),
            name = names.best(),
            filesScanned = filesScanned,
            bytesScanned = bytesScanned,
            multipleDids = dids.map.size > 1,
        )
    }

    data class ImportResult(
        val encryptKey: String?,
        val authKey: String?,
        /** MAC đầy đủ tìm thấy, xếp theo số lần xuất hiện. Phải đối chiếu với thiết bị đã ghép. */
        val macCandidates: List<Pair<String, Int>>,
        val did: String?,
        val model: String?,
        val name: String?,
        val filesScanned: Int,
        val bytesScanned: Long,
        val multipleDids: Boolean,
    ) {
        val hasKey get() = encryptKey != null
        fun toCreds(mac: String): DeviceCreds? {
            val k = encryptKey ?: return null
            return DeviceCreds(mac = mac.uppercase(), encryptKey = k, did = did, model = model, name = name)
        }
    }

    fun isInterestingEntry(name: String): Boolean {
        val n = name.lowercase()
        return n.endsWith(".log") || n.endsWith(".txt") || n.endsWith(".json") ||
            n.contains("xiaomifit") || n.contains("device") || Regex("""\.log\.bak\.\d+$""").containsMatchIn(n)
    }

    /** Đọc zip. Dừng khi hết entry hoặc vượt [MAX_TOTAL_BYTES]. */
    fun fromZip(input: InputStream): ImportResult {
        val acc = Accumulator()
        ZipInputStream(BufferedInputStream(input)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (!e.isDirectory && isInterestingEntry(e.name)) {
                    val budget = minOf(MAX_ENTRY_BYTES, MAX_TOTAL_BYTES - acc.bytesScanned)
                    if (budget <= 0) break
                    scanText(LimitedInputStream(zip, budget), acc)
                    acc.filesScanned++
                }
                zip.closeEntry()
            }
        }
        return acc.result()
    }

    /** Đọc một file text thường. */
    fun fromText(input: InputStream): ImportResult {
        val acc = Accumulator()
        scanText(LimitedInputStream(input, MAX_ENTRY_BYTES), acc)
        acc.filesScanned = 1
        return acc.result()
    }

    /** Tự nhận dạng zip (bắt đầu bằng PK) hay text. */
    fun fromAny(input: InputStream): ImportResult {
        val bis = BufferedInputStream(input)
        bis.mark(4)
        val b0 = bis.read(); val b1 = bis.read()
        bis.reset()
        return if (b0 == 'P'.code && b1 == 'K'.code) fromZip(bis) else fromText(bis)
    }

    private fun scanText(input: LimitedInputStream, acc: Accumulator) {
        val reader = BufferedReader(InputStreamReader(input, Charsets.UTF_8), 1 shl 16)
        while (true) {
            val line = reader.readLine() ?: break
            acc.feedLine(line)
        }
        acc.bytesScanned += input.consumed
    }

    /** Không đóng stream gốc (ZipInputStream cần sống tiếp), chỉ giới hạn số byte đọc. */
    private class LimitedInputStream(private val src: InputStream, private var remaining: Long) : InputStream() {
        var consumed = 0L; private set
        override fun read(): Int {
            if (remaining <= 0) return -1
            val r = src.read(); if (r >= 0) { remaining--; consumed++ }
            return r
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0) return -1
            val r = src.read(b, off, minOf(len.toLong(), remaining).toInt())
            if (r > 0) { remaining -= r; consumed += r }
            return r
        }
        override fun close() { /* giữ stream gốc mở */ }
    }
}

/** Thông tin đủ để tự nối tới band. Giữ trong bộ nhớ hoặc kho mã hoá, không log nguyên văn. */
data class DeviceCreds(
    val mac: String,
    val encryptKey: String,
    val did: String?,
    val model: String?,
    val name: String?,
) {
    fun keyBytes(): ByteArray = encryptKey.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    fun masked(): String = "mac=${mac.takeLast(5).padStart(17, '*')} key=${encryptKey.take(4)}…${encryptKey.takeLast(2)} did=$did model=$model name=$name"
    override fun toString() = masked()
}
