package app.bandmap.miwear

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtoCryptoTest {
    @Test
    fun protoRoundTrip() {
        val b = ProtoWriter().varint(1, 20).varint(2, 8).message(22) { message(9) { message(1) { string(1, "app.bandmap"); bytes(2, ByteArray(20) { it.toByte() }) }; bytes(2, "hi".toByteArray()) } }.float(7, 33f).toByteArray()
        val m = ProtoMessage.parse(b)
        assertEquals(20, m.int(1)); assertEquals(8, m.int(2))
        val msg = m.message(22)!!.message(9)!!
        assertEquals("app.bandmap", msg.message(1)!!.string(1))
        assertEquals(20, msg.message(1)!!.bytes(2)!!.size)
        assertEquals("hi", msg.string(2))
        val c = Command.parse(b)
        assertEquals(Cmd.TYPE_RPK, c.type); assertEquals(Cmd.RPK_MESSAGE, c.subtype)
        assertEquals("app.bandmap", Cmd.parseRpkMessage(c)!!.first)
    }

    @Test
    fun varintEncoding() {
        assertArrayEquals(byteArrayOf(0x08, 0x96.toByte(), 0x01), ProtoWriter().varint(1, 150).toByteArray())
        assertArrayEquals(byteArrayOf(0x08, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x0F), ProtoWriter().varint(1, -1).toByteArray()) // uint32 max
    }

    @Test
    fun keyDerivationAndCcm() {
        val secret = ByteArray(16) { (it * 7).toByte() }
        val a = ByteArray(16) { 1 }; val w = ByteArray(16) { 2 }
        val k1 = MiWearCrypto.deriveKeys(secret, a, w)
        val k2 = MiWearCrypto.deriveKeys(secret, a, w)
        assertArrayEquals(k1.encryptKey, k2.encryptKey)
        assertTrue(!k1.encryptKey.contentEquals(k1.decryptKey))
        assertEquals(4, k1.encryptNonce.size)
        val plain = "xin chào band".toByteArray()
        val n = MiWearCrypto.packetNonce(k1.encryptNonce, 5)
        val enc = MiWearCrypto.ccmEncrypt(k1.encryptKey, n, plain)
        assertEquals(plain.size + 4, enc.size)
        assertArrayEquals(plain, MiWearCrypto.ccmDecrypt(k1.encryptKey, n, enc))
        var failed = false
        try { enc[0] = (enc[0].toInt() xor 1).toByte(); MiWearCrypto.ccmDecrypt(k1.encryptKey, n, enc) } catch (e: Exception) { failed = true }
        assertTrue("tag sai phải bị phát hiện", failed)
        assertArrayEquals(plain, MiWearCrypto.ctr(k1.decryptKey, MiWearCrypto.ctr(k1.decryptKey, plain, true), false))
    }

    @Test
    fun v2FrameRoundTrip() {
        val f = FrameV2.encode(FrameV2.TYPE_DATA, 7, byteArrayOf(1, 2, 3, 4, 5))
        val (d, n) = FrameV2.decode(f + byteArrayOf(9, 9))!!
        assertEquals(f.size, n); assertEquals(7, d.seq); assertEquals(FrameV2.TYPE_DATA, d.type); assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5), d.payload)
        val p = FrameSppV1.encode(FrameSppV1.CH_VERSION, true, FrameSppV1.OP_READ, 0, FrameSppV1.DT_PLAIN, ByteArray(0))
        assertEquals("badcfe00c00300000000ef", MiWearCrypto.hex(p))
        val (pk, m) = FrameSppV1.decode(p)!!
        assertEquals(p.size, m); assertTrue(pk.needsResponse); assertEquals(0, pk.channel)
    }

    /** 20/6 từ band thật và 20/7 trả lời (hex chụp từ log 2026-12-15, band trả echo ngay sau đó). */
    @Test
    fun phoneAppStatusMatchesRealBandTraffic() {
        val sha = MiWearCrypto.unhex("57462f09ee92a134a0456662b915e588289eabe3")
        val req = Command.parse(MiWearCrypto.unhex("08141006b201252a230a0b6170702e62616e646d6170121457462f09ee92a134a0456662b915e588289eabe3"))
        assertEquals(Cmd.TYPE_RPK, req.type); assertEquals(Cmd.RPK_REQUEST_PHONE_APP_STATUS, req.subtype)
        val (id, s) = Cmd.parsePhoneAppRequest(req)!!
        assertEquals("app.bandmap", id); assertArrayEquals(sha, s)
        val reply = Cmd.phoneAppStatus(id, s, Cmd.PHONE_APP_CONNECTED)
        assertEquals("08141007b2012942270a230a0b6170702e62616e646d6170121457462f09ee92a134a0456662b915e588289eabe31001", MiWearCrypto.hex(reply))
    }
}
