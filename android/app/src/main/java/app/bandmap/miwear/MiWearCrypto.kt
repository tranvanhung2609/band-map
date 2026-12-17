package app.bandmap.miwear

import org.bouncycastle.crypto.engines.AESEngine
import org.bouncycastle.crypto.modes.CCMBlockCipher
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Khoá phiên dẫn xuất sau bước trao nonce. */
class SessionKeys(val decryptKey: ByteArray, val encryptKey: ByteArray, val decryptNonce: ByteArray, val encryptNonce: ByteArray)

/**
 * Mật mã của giao thức Mi Wear (giống Gadgetbridge và Mi Fitness):
 * - dẫn xuất khoá: HMAC-SHA256(key = nonceApp || nonceWatch, msg = encryptKey) rồi mở rộng với nhãn "miwear-auth"
 * - gói lệnh: AES-CCM, tag 4 byte, nonce 12 byte = nonce(4) || 0(4) || counter(4) little-endian
 * - kênh v2 (SPP/L1): AES-CTR, IV = chính khoá
 */
object MiWearCrypto {
    private val LABEL = "miwear-auth".toByteArray(Charsets.US_ASCII)
    const val TAG_BITS = 32

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)

    fun deriveKeys(secretKey: ByteArray, appNonce: ByteArray, watchNonce: ByteArray): SessionKeys {
        require(secretKey.size == 16 && appNonce.size == 16 && watchNonce.size == 16) { "AUTH_INPUT_INVALID" }
        val prk = hmacSha256(appNonce + watchNonce, secretKey)
        val out = ByteArray(64)
        var prev = ByteArray(0); var i = 0; var ctr = 1
        while (i < 64) {
            prev = hmacSha256(prk, prev + LABEL + byteArrayOf(ctr.toByte()))
            val n = minOf(prev.size, 64 - i)
            System.arraycopy(prev, 0, out, i, n); i += n; ctr++
        }
        return SessionKeys(out.copyOfRange(0, 16), out.copyOfRange(16, 32), out.copyOfRange(32, 36), out.copyOfRange(36, 40))
    }

    fun packetNonce(nonce4: ByteArray, counter: Int): ByteArray =
        ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).put(nonce4).putInt(0).putInt(counter).array()

    fun ccmEncrypt(key: ByteArray, nonce12: ByteArray, plain: ByteArray): ByteArray {
        val c = CCMBlockCipher.newInstance(AESEngine.newInstance())
        c.init(true, AEADParameters(KeyParameter(key), TAG_BITS, nonce12, null))
        val out = ByteArray(c.getOutputSize(plain.size))
        val n = c.processBytes(plain, 0, plain.size, out, 0)
        c.doFinal(out, n)
        return out
    }

    /** Ném InvalidCipherTextException nếu tag sai. */
    fun ccmDecrypt(key: ByteArray, nonce12: ByteArray, cipherText: ByteArray): ByteArray {
        val c = CCMBlockCipher.newInstance(AESEngine.newInstance())
        c.init(false, AEADParameters(KeyParameter(key), TAG_BITS, nonce12, null))
        val out = ByteArray(c.getOutputSize(cipherText.size))
        val n = c.processBytes(cipherText, 0, cipherText.size, out, 0)
        c.doFinal(out, n)
        return out
    }

    fun ctr(key: ByteArray, data: ByteArray, encrypt: Boolean): ByteArray {
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(key))
        return cipher.doFinal(data)
    }

    fun md5(data: ByteArray): ByteArray = MessageDigest.getInstance("MD5").digest(data)
    fun sha1(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-1").digest(data)

    fun crc32(data: ByteArray): Int { val c = java.util.zip.CRC32(); c.update(data); return c.value.toInt() }

    fun hex(b: ByteArray?): String = b?.joinToString("") { "%02x".format(it) } ?: "null"
    fun unhex(s: String): ByteArray = ByteArray(s.length / 2) { i -> s.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
}
