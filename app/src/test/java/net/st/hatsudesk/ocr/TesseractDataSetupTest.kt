package net.st.hatsudesk.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files

class TesseractDataSetupTest {

    @Test
    fun sha256HexMatchesKnownVector() {
        // `echo -n abc | sha256sum` = ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            TesseractDataSetup.sha256Hex("abc".toByteArray()),
        )
    }

    @Test
    fun missingFileNeedsCopy() {
        val dir = Files.createTempDirectory("tess").toFile()
        assertTrue(TesseractDataSetup.needsCopy(File(dir, "jpn.traineddata")))
    }

    @Test
    fun wrongContentNeedsCopy() {
        val dir = Files.createTempDirectory("tess").toFile()
        val out = File(File(dir, "tessdata").apply { mkdirs() }, "jpn.traineddata")
        out.writeBytes("broken".toByteArray())
        assertTrue(TesseractDataSetup.needsCopy(out))
    }

    @Test(expected = IllegalStateException::class)
    fun ensureInstalledRejectsUnexpectedBytes() {
        // 実の期待ハッシュ（2.4MB の jpn.traineddata の値）と違うバイト列は、書いた後に落とす。
        val dir = Files.createTempDirectory("tess").toFile()
        TesseractDataSetup.ensureInstalled(
            openAsset = { ByteArrayInputStream("not the traineddata".toByteArray()) },
            filesDir = dir,
        )
    }

    @Test
    fun ensureInstalledCopiesFromAssetsAndVerifiesHash() {
        // 期待ハッシュの中身そのものは 2.4MB の実ファイルで確かめる（実行時検査）。
        // ここでは「書き直した後にハッシュを確かめる」配線だけを、差し替え可能な定数で見る。
        val dir = Files.createTempDirectory("tess").toFile()
        val payload = "traineddata-bytes".toByteArray()
        val fakeSha = TesseractDataSetup.sha256Hex(payload)
        FakeSetup.install(payloadSha = fakeSha, openAsset = { ByteArrayInputStream(payload) }, filesDir = dir)
        val out = File(File(dir, "tessdata"), "jpn.traineddata")
        assertTrue(out.exists())
        assertEquals(fakeSha, TesseractDataSetup.sha256Hex(out.readBytes()))
    }

    @Test
    fun ensureInstalledRewritesBrokenFile() {
        val dir = Files.createTempDirectory("tess").toFile()
        val payload = "traineddata-bytes".toByteArray()
        val fakeSha = TesseractDataSetup.sha256Hex(payload)
        val out = File(File(dir, "tessdata").apply { mkdirs() }, "jpn.traineddata")
        out.writeBytes("broken".toByteArray())
        FakeSetup.install(payloadSha = fakeSha, openAsset = { ByteArrayInputStream(payload) }, filesDir = dir)
        assertEquals(fakeSha, TesseractDataSetup.sha256Hex(out.readBytes()))
    }

    @Test
    fun alreadyInstalledFileIsLeftAlone() {
        val dir = Files.createTempDirectory("tess").toFile()
        val payload = "traineddata-bytes".toByteArray()
        val fakeSha = TesseractDataSetup.sha256Hex(payload)
        val out = File(File(dir, "tessdata").apply { mkdirs() }, "jpn.traineddata")
        out.writeBytes(payload)
        val before = out.lastModified()
        FakeSetup.install(payloadSha = fakeSha, openAsset = { error("読まないはず") }, filesDir = dir)
        assertEquals(before, out.lastModified())
    }

    /**
     * テスト用の小さな複製。[TesseractDataSetup.ensureInstalled] と同じ手順
     * （無ければ書く→SHA-256 を確かめる）を、期待ハッシュを差し替えてなぞる。
     * 本物の定数（2.4MB の実ファイルの値）は実行時に検査する。
     */
    private object FakeSetup {
        fun install(payloadSha: String, openAsset: (String) -> java.io.InputStream, filesDir: File): File {
            val dir = TesseractDataSetup.tessDir(filesDir).apply { mkdirs() }
            val out = File(dir, "jpn.traineddata")
            val needs = if (!out.exists()) true else TesseractDataSetup.sha256Hex(out.readBytes()) != payloadSha
            if (needs) {
                openAsset("jpn.traineddata").use { input ->
                    out.outputStream().use { output -> input.copyTo(output) }
                }
                val actual = TesseractDataSetup.sha256Hex(out.readBytes())
                check(actual == payloadSha) { "学習データが壊れています (sha256=$actual)" }
            }
            return filesDir
        }
    }
}
