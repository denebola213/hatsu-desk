package net.st.hatsudesk.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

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
}
