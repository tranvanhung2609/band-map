package app.bandmap.miwear

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipInputStream
import kotlin.math.ceil
import kotlin.math.min

/** Thông tin đọc từ manifest.json trong file .rpk. */
class RpkMeta(val id: String, val name: String?, val versionCode: Int, val versionName: String?, val size: Int)

/**
 * Cài RPK thẳng lên band: 20/1 (xin cài) -> 22/0 (xin upload, nhận kích thước slice) ->
 * gửi từng phần qua kênh Data -> chờ 20/2 (band báo đã cài).
 * Khuôn dữ liệu upload theo Gadgetbridge XiaomiDataUploadService.
 */
class RpkInstaller(private val session: MiWearSession, private val log: (String) -> Unit) {

    companion object {
        fun parse(rpk: ByteArray): RpkMeta {
            ZipInputStream(ByteArrayInputStream(rpk)).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (e.name == "manifest.json") {
                        val json = JSONObject(String(zip.readBytes(), Charsets.UTF_8))
                        return RpkMeta(
                            id = json.getString("package"),
                            name = json.optString("name", null),
                            versionCode = json.optInt("versionCode", 1),
                            versionName = json.optString("versionName", null),
                            size = rpk.size,
                        )
                    }
                }
            }
            throw IllegalArgumentException("RPK_MANIFEST_MISSING")
        }
    }

    fun install(rpk: ByteArray, onProgress: (Int) -> Unit, onDone: (Result<RpkMeta>) -> Unit) {
        val meta = try { parse(rpk) } catch (e: Exception) { return onDone(Result.failure(e)) }
        log("RPK ${meta.id} v${meta.versionCode} (${meta.name}) ${meta.size} byte, xin cài (20/1)")
        session.request(Cmd.rpkInstall(meta.id, meta.versionCode, meta.size), 15_000,
            matcher = { c -> if (c.type == Cmd.TYPE_RPK && c.subtype == Cmd.RPK_INSTALL) (Cmd.parseRpkInstallStatus(c) ?: c.status ?: 0) else null }) { r ->
            val st = r.getOrElse { return@request onDone(Result.failure(IllegalStateException("RPK_PREPARE_TIMEOUT"))) }
            if (st != 0) return@request onDone(Result.failure(IllegalStateException("RPK_PREPARE_REJECTED_$st")))
            // từ đây chờ band báo cài xong
            var installedSeen = false
            val installedListener: (Command) -> Unit = { c ->
                if (c.type == Cmd.TYPE_RPK && c.subtype == Cmd.RPK_INSTALLED && !installedSeen) {
                    installedSeen = true
                    log("band xác nhận cài xong (20/2) status=${c.status}")
                    onDone(if ((c.status ?: 0) == 0) Result.success(meta) else Result.failure(IllegalStateException("RPK_INSTALL_RESULT_${c.status}")))
                }
            }
            session.listeners.add(installedListener)
            val md5 = MiWearCrypto.md5(rpk)
            log("xin upload (22/0) md5=${MiWearCrypto.hex(md5)}")
            session.request(Cmd.uploadRequest(Cmd.UPLOAD_TYPE_RPK, md5, rpk.size), 15_000,
                matcher = { c -> if (c.type == Cmd.TYPE_UPLOAD && c.subtype == Cmd.UPLOAD_START) Cmd.parseUploadAck(c) ?: Cmd.UploadAck(c.status ?: 0, 0, null) else null }) { ar ->
                val ack = ar.getOrElse { session.listeners.remove(installedListener); return@request onDone(Result.failure(IllegalStateException("MASS_PREPARE_TIMEOUT"))) }
                if (ack.errno != 0) { session.listeners.remove(installedListener); return@request onDone(Result.failure(IllegalStateException("MASS_PREPARE_REJECTED_${ack.errno}"))) }
                val chunk = ack.chunkSize ?: 2048
                log("mass READY, resume=${ack.resumePosition}, slice=$chunk")
                upload(Cmd.UPLOAD_TYPE_RPK, rpk, md5, ack.resumePosition, chunk, onProgress)
                // timeout chờ 20/2
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    if (!installedSeen) { installedSeen = true; session.listeners.remove(installedListener); onDone(Result.failure(IllegalStateException("RPK_INSTALL_RESULT_TIMEOUT"))) }
                }, 120_000)
            }
        }
    }

    private fun upload(type: Int, bytes: ByteArray, md5: ByteArray, resume: Int, chunkSize: Int, onProgress: (Int) -> Unit) {
        val body = ByteBuffer.allocate(2 + 16 + 4 + bytes.size - resume).order(ByteOrder.LITTLE_ENDIAN)
            .put(0).put(type.toByte()).put(md5).putInt(bytes.size).put(bytes, resume, bytes.size - resume).array()
        val payload = ByteBuffer.allocate(body.size + 4).order(ByteOrder.LITTLE_ENDIAN).put(body).putInt(MiWearCrypto.crc32(body)).array()
        val partSize = chunkSize - 4
        val total = ceil(payload.size / partSize.toFloat()).toInt()
        log("gửi $total phần, mỗi phần $partSize byte")
        for (i in 0 until total) {
            val s = i * partSize; val e = min(s + partSize, payload.size)
            val part = ByteBuffer.allocate(4 + e - s).order(ByteOrder.LITTLE_ENDIAN).putShort(total.toShort()).putShort((i + 1).toShort()).put(payload, s, e - s).array()
            session.sendData(part)
            onProgress((100 * (i + 1)) / total)
        }
    }
}
