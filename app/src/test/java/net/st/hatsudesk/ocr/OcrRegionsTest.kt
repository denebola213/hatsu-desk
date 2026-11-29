package net.st.hatsudesk.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import net.st.hatsudesk.core.parse.BandRect

class OcrRegionsTest {

    @Test
    fun defaultsHaveSixRowsStartingAtRankOne() {
        val template = defaultTemplate()
        assertEquals("A", template.screen)
        assertEquals(1, template.firstRank)
        assertEquals(6, template.rows.size)
    }

    @Test
    fun defaultsStayInsideTheImage() {
        for (band in defaultTemplate().rows) {
            assertTrue(band.x in 0.0..1.0)
            assertTrue(band.y in 0.0..1.0)
            assertTrue(band.x + band.width <= 1.0)
            assertTrue(band.y + band.height <= 1.0)
        }
    }

    @Test
    fun fullBandMapsToFullImage() {
        val rect = toPixelRect(RowBand(0.0, 0.0, 1.0, 1.0), 1080, 2410)!!
        assertEquals(PixelRect(0, 0, 1080, 2410), rect)
    }

    @Test
    fun overflowingBandIsClampedIntoTheImage() {
        val rect = toPixelRect(RowBand(0.9, 0.9, 0.5, 0.5), 100, 200)!!
        assertEquals(90, rect.x)
        assertEquals(180, rect.y)
        assertEquals(10, rect.width)
        assertEquals(20, rect.height)
    }

    @Test
    fun zeroSizedImageGivesNull() {
        assertNull(toPixelRect(RowBand(0.0, 0.0, 1.0, 1.0), 0, 2410))
    }

    @Test
    fun missingFileIsCreatedWithDefaults() {
        val dir = Files.createTempDirectory("regions").toFile()
        val loaded = loadOrCreate(dir)
        assertTrue(loaded.fromDefaults)
        assertEquals(defaultTemplate(), loaded.template)
        assertTrue(regionsFile(dir).exists())
        // 2回目は書いたものを読む
        val again = loadOrCreate(dir)
        assertFalse(again.fromDefaults)
        assertEquals(defaultTemplate(), again.template)
    }

    @Test
    fun customJsonChangesWhereToRead() {
        val dir = Files.createTempDirectory("regions").toFile()
        regionsFile(dir).writeText(
            """{"screen":"A","firstRank":7,"rows":[{"x":0.1,"y":0.2,"width":0.5,"height":0.1}]}""",
        )
        val loaded = loadOrCreate(dir)
        assertFalse(loaded.fromDefaults)
        assertEquals(7, loaded.template.firstRank)
        assertEquals(1, loaded.template.rows.size)
        val rect = toPixelRect(loaded.template.rows[0], 1000, 2000)!!
        assertEquals(PixelRect(100, 400, 500, 200), rect)
    }

    @Test
    fun brokenFileFallsBackToDefaultsWithoutDeletingIt() {
        val dir = Files.createTempDirectory("regions").toFile()
        regionsFile(dir).writeText("not json {{{")
        val loaded = loadOrCreate(dir)
        assertTrue(loaded.fromDefaults)
        assertEquals(defaultTemplate(), loaded.template)
        assertEquals("not json {{{", regionsFile(dir).readText())
    }

    @Test
    fun emptyRowsFallBackToDefaults() {
        val dir = Files.createTempDirectory("regions").toFile()
        regionsFile(dir).writeText("""{"screen":"A","firstRank":1,"rows":[]}""")
        val loaded = loadOrCreate(dir)
        assertTrue(loaded.fromDefaults)
        assertEquals(6, loaded.template.rows.size)
    }

    /** 既定は自動検出を有効にし、JSON に出る（端末で切れる）。 */
    @Test
    fun autoDetectDefaultsToTrueAndIsWrittenToJson() {
        assertTrue(defaultTemplate().autoDetect)
        val dir = Files.createTempDirectory("regions").toFile()
        loadOrCreate(dir)
        assertTrue(regionsFile(dir).readText().contains("\"autoDetect\": true"))
    }

    @Test
    fun autoDetectCanBeTurnedOffFromJson() {
        val dir = Files.createTempDirectory("regions").toFile()
        regionsFile(dir).writeText(
            """{"screen":"A","firstRank":1,"autoDetect":false,"rows":[{"x":0.1,"y":0.2,"width":0.5,"height":0.1}]}""",
        )
        val loaded = loadOrCreate(dir)
        assertFalse(loaded.template.autoDetect)
        assertFalse(loaded.fromDefaults)
    }

    /** 検出の手掛かりは、幅の比でスケールする（1080 で 62/222、1440 で 83/296）。 */
    @Test
    fun bandHintScalesWithImageWidth() {
        val template = defaultTemplate()
        val atReference = bandHintFor(template, 1080)
        assertEquals(62, atReference.rowHeight)
        assertEquals(222, atReference.pitch)
        assertEquals(6, atReference.rowCount)

        val wider = bandHintFor(template, 1440)
        assertEquals(83, wider.rowHeight)
        assertEquals(296, wider.pitch)
        assertEquals(6, wider.rowCount)
    }

    /** 検出した画素矩形を比率に戻しても、切り出し位置が変わらないこと。 */
    @Test
    fun detectedBandsRoundTripThroughTheTemplate() {
        val bands = listOf(
            BandRect(x = 549, y = 1153, width = 264, height = 59),
            BandRect(x = 549, y = 1375, width = 264, height = 59),
            BandRect(x = 549, y = 1597, width = 264, height = 59),
        )
        val hint = defaultTemplate().copy(firstRank = 11)
        val template = templateFromDetected(hint, bands, 1080, 2410)!!
        assertEquals(11, template.firstRank)
        assertEquals(3, template.rows.size)
        bands.forEachIndexed { index, band ->
            assertEquals(
                PixelRect(band.x, band.y, band.width, band.height),
                toPixelRect(template.rows[index], 1080, 2410),
            )
        }
    }

    @Test
    fun detectedBandsWithBrokenSizeGivesNull() {
        assertNull(templateFromDetected(defaultTemplate(), emptyList(), 1080, 2410))
        assertNull(
            templateFromDetected(defaultTemplate(), listOf(BandRect(1, 2, 3, 4)), 0, 2410),
        )
    }
}
