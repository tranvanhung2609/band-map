package app.bandmap.log

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class LogImporterTest {
    @Test
    fun parsesSyntheticLines() {
        val acc = LogImporter.Accumulator()
        acc.feedLine("""2026-12-15 I|DeviceModel|queryDeviceStatus dm = 12:34:56:78:9A:BC , isconnect = true""")
        acc.feedLine("""{"device": {"detail": {"authKey": null, "encryptKey": "0123456789abcdef0123456789abcdef", "mac": "9A:BC"}}}""")
        acc.feedLine("""DeviceInfo(device=Device(did='2127930555', productId=0, model='miwear.watch.o66gl', name='Xiaomi Smart Band 10   ',""")
        val r = acc.result()
        assertEquals("0123456789abcdef0123456789abcdef", r.encryptKey)
        assertEquals("12:34:56:78:9A:BC", r.macCandidates.first().first)
        assertEquals("2127930555", r.did)
        assertEquals("miwear.watch.o66gl", r.model)
        assertEquals("Xiaomi Smart Band 10", r.name)
        val c = r.toCreds(r.macCandidates.first().first)!!
        assertEquals(16, c.keyBytes().size)
        assertTrue(!c.masked().contains("456789abcdef0123"))
    }

    /** Chạy trên log thật khi đặt biến môi trường BANDMAP_LOG_ZIP. Không in khoá ra. */
    @Test
    fun parsesRealLogIfProvided() {
        val path = System.getenv("BANDMAP_LOG_ZIP")
        assumeTrue("BANDMAP_LOG_ZIP chưa đặt", !path.isNullOrBlank() && File(path).exists())
        val r = File(path!!).inputStream().use { LogImporter.fromZip(it) }
        println("files=${r.filesScanned} bytes=${r.bytesScanned} hasKey=${r.hasKey} did=${r.did} model=${r.model} name=${r.name} macs=${r.macCandidates.map { it.first.takeLast(5) to it.second }}")
        assertNotNull("encryptKey", r.encryptKey)
        assertTrue("MAC", r.macCandidates.isNotEmpty())
        assertNotNull("did", r.did)
        assertEquals("miwear.watch.o66gl", r.model)
    }
}
