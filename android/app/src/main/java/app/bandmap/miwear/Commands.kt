package app.bandmap.miwear

import android.os.Build
import java.util.Locale

/** Lệnh Mi Wear đã giải mã: Command { 1: type, 2: subtype, ... , 100: status }. */
class Command(val type: Int, val subtype: Int, val body: ProtoMessage, val raw: ByteArray) {
    val status: Int? get() = body.int(100)
    override fun toString() = "Command(type=$type, subtype=$subtype, status=$status, ${raw.size}B)"

    companion object {
        fun parse(raw: ByteArray): Command {
            val m = ProtoMessage.parse(raw)
            val type = m.int(1) ?: throw IllegalArgumentException("COMMAND_TYPE_MISSING")
            return Command(type, m.int(2) ?: 0, m, raw)
        }
    }
}

/**
 * Số hiệu lệnh và field theo xiaomi.proto của Gadgetbridge.
 * Command: auth=3, rpk=22, dataUpload=24.
 */
object Cmd {
    const val TYPE_AUTH = 1
    const val AUTH_SEND_USERID = 5
    const val AUTH_NONCE = 26
    const val AUTH_CONFIRM = 27

    const val TYPE_SYSTEM = 2
    const val SYSTEM_DEVICE_INFO = 1

    const val TYPE_RPK = 20
    const val RPK_LIST = 0
    const val RPK_INSTALL = 1
    const val RPK_INSTALLED = 2
    const val RPK_DELETE = 3
    const val RPK_LAUNCH = 4
    /** 20/6 band → phone: app trên band vừa lên foreground và HỎI trạng thái app điện thoại (Rpk.5 = {1 pkg, 2 sha}). Phải trả lời 20/7. */
    const val RPK_LAUNCHED = 6
    const val RPK_REQUEST_PHONE_APP_STATUS = 6
    /** 20/7 phone → band: Rpk.8 = { 1 app{pkg,sha}, 2 status } với status 1 = app điện thoại đang nối, 2 = không nối, 3 = chưa cài (theo Mi Fitness DeviceModelExtKt.syncPhoneAppStatus). */
    const val RPK_SESSION_END = 7
    const val RPK_PHONE_APP_STATUS = 7
    const val PHONE_APP_CONNECTED = 1
    const val PHONE_APP_DISCONNECTED = 2
    const val PHONE_APP_NOT_INSTALLED = 3
    const val RPK_MESSAGE = 8
    const val RPK_MESSAGE_FROM_WATCH = 9

    const val TYPE_UPLOAD = 22
    const val UPLOAD_START = 0
    const val UPLOAD_TYPE_RPK = 64

    private fun cmd(type: Int, subtype: Int, build: (ProtoWriter.() -> Unit)? = null): ByteArray =
        ProtoWriter().varint(1, type).varint(2, subtype).apply { build?.invoke(this) }.toByteArray()

    fun simple(type: Int, subtype: Int) = cmd(type, subtype)

    // ---- xác thực ----
    /** 1/26: Account(3){ appVerify(30){ nonce(1), deviceId(2) } } */
    fun authNonce(appNonce: ByteArray, did: String?) = cmd(TYPE_AUTH, AUTH_NONCE) {
        message(3) { message(30) { bytes(1, appNonce); if (!did.isNullOrBlank()) string(2, did) } }
    }

    /** CompanionDevice: 1=0, 2=float apiLevel, 3=tên máy, 4=224, 5=vùng 2 chữ. */
    fun companionDevice(): ByteArray = ProtoWriter()
        .varint(1, 0)
        .float(2, Build.VERSION.SDK_INT.toFloat())
        .string(3, Build.MODEL ?: "Android")
        .varint(4, 224)
        .string(5, (Locale.getDefault().language.takeIf { it.length >= 2 } ?: "en").substring(0, 2).uppercase(Locale.ROOT))
        .toByteArray()

    /** 1/27: Account(3){ appConfirm(32){ encryptedNonces(1), encryptedDeviceInfo(2) } } */
    fun authConfirm(encryptedNonces: ByteArray, encryptedDeviceInfo: ByteArray) = cmd(TYPE_AUTH, AUTH_CONFIRM) {
        message(3) { message(32) { bytes(1, encryptedNonces); bytes(2, encryptedDeviceInfo) } }
    }

    /** Lấy DeviceVerify(31) = { nonce(1), hmac(2) } từ lệnh 1/26 của band. */
    fun parseDeviceVerify(c: Command): Pair<ByteArray, ByteArray>? {
        val dv = c.body.message(3)?.message(31) ?: return null
        val nonce = dv.bytes(1) ?: return null
        val hmac = dv.bytes(2) ?: return null
        return nonce to hmac
    }

    // ---- RPK ----
    class RpkInfo(val id: String, val sha: ByteArray?, val name: String?, val version: Int? = null, val raw: String = "") {
        override fun toString() = "$id (${name ?: "?"}, v${version ?: "?"}, sha=${MiWearCrypto.hex(sha).take(12)}…, raw=[$raw])"
    }

    fun rpkList() = simple(TYPE_RPK, RPK_LIST)

    fun parseRpkList(c: Command): List<RpkInfo> =
        c.body.message(22)?.message(1)?.messages(1)?.map {
            // versionCode: trường varint đầu tiên ngoài id/sha/name (band 10 trả về 3 hoặc 4)
            val ver = listOf(3, 4, 6).firstNotNullOfOrNull { n -> it.int(n) }
            RpkInfo(it.string(1) ?: "", it.bytes(2), it.string(5), ver, it.toString())
        } ?: emptyList()

    /** 20/1: Rpk(22){ rpkInfo(2){ id(1), versionCode(2), size(3) } } */
    fun rpkInstall(id: String, versionCode: Int, size: Int) = cmd(TYPE_RPK, RPK_INSTALL) {
        message(22) { message(2) { string(1, id); varint(2, versionCode); varint(3, size) } }
    }

    /** Trả về RpkInstallStart.cmd (0 = chấp nhận) từ phản hồi 20/1. */
    fun parseRpkInstallStatus(c: Command): Int? = c.body.message(22)?.message(3)?.int(1)

    /** 20/3: Rpk(22){ rpkDel(5){ id(1), sha(2) } } */
    fun rpkDelete(id: String, sha: ByteArray) = cmd(TYPE_RPK, RPK_DELETE) { message(22) { message(5) { string(1, id); bytes(2, sha) } } }

    /** 20/4: Rpk(22){ rpkLaunch(6){ app(1){id,sha}, wearPackage(2) } } */
    fun rpkLaunch(id: String, sha: ByteArray) = cmd(TYPE_RPK, RPK_LAUNCH) {
        message(22) { message(6) { message(1) { string(1, id); bytes(2, sha) }; string(2, id) } }
    }

    /** 20/8: Rpk(22){ rpkMessage(9){ app(1){id,sha}, payload(2) } }. Payload tối đa 16384 byte. */
    fun rpkMessage(id: String, sha: ByteArray, payload: ByteArray): ByteArray {
        require(payload.size <= 16384) { "APP_MESSAGE_TOO_LARGE" }
        return cmd(TYPE_RPK, RPK_MESSAGE) { message(22) { message(9) { message(1) { string(1, id); bytes(2, sha) }; bytes(2, payload) } } }
    }

    /** 20/7: Rpk(22){ phoneAppStatus(8){ app(1){id,sha}, status(2) } }. Đây là câu trả lời cho 20/6; RPK chỉ send() được khi status = 1. */
    fun phoneAppStatus(id: String, sha: ByteArray, status: Int) = cmd(TYPE_RPK, RPK_PHONE_APP_STATUS) {
        message(22) { message(8) { message(1) { string(1, id); bytes(2, sha) }; varint(2, status) } }
    }
    /** Kết thúc phiên = báo app điện thoại không còn nối (status 2). */
    fun rpkSessionEnd(id: String, sha: ByteArray) = phoneAppStatus(id, sha, PHONE_APP_DISCONNECTED)

    /** 20/6: Rpk(22){ app(5){ id(1), sha(2) } } → (id, sha) app trên band đang hỏi. */
    fun parsePhoneAppRequest(c: Command): Pair<String, ByteArray>? {
        val m = c.body.message(22)?.message(5) ?: return null
        return (m.string(1) ?: return null) to (m.bytes(2) ?: ByteArray(0))
    }

    /** Tin từ app trên band (20/9): trả về (app id, payload). */
    fun parseRpkMessage(c: Command): Pair<String, ByteArray>? {
        val m = c.body.message(22)?.message(9) ?: return null
        return (m.message(1)?.string(1) ?: "") to (m.bytes(2) ?: ByteArray(0))
    }

    // ---- upload dữ liệu lớn ----
    /** 22/0: DataUpload(24){ dataUploadRequest(1){ type(1), md5(2), size(3) } } */
    fun uploadRequest(type: Int, md5: ByteArray, size: Int) = cmd(TYPE_UPLOAD, UPLOAD_START) {
        message(24) { message(1) { varint(1, type); bytes(2, md5); varint(3, size) } }
    }

    class UploadAck(val errno: Int, val resumePosition: Int, val chunkSize: Int?)

    fun parseUploadAck(c: Command): UploadAck? {
        val a = c.body.message(24)?.message(2) ?: return null
        return UploadAck(a.int(2) ?: 0, a.int(4) ?: 0, a.int(5))
    }
}
