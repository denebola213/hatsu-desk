package net.st.hatsudesk.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrEditsTest {

    @Test
    fun ranksFollowFirstRankWithoutCompaction() {
        val rows = toConfirmRows(7, listOf("26,547pt", "", "25,000pt"))
        assertEquals(listOf(7, 8, 9), rows.map { it.rank })
        // 読めた行は編集欄に初期値が入る（直さずに保存できる）
        assertEquals("26547", rows[0].editedPoint)
        // 読めなかった行も順位を持った空行として残る
        assertEquals(null, rows[1].evalPoint)
        assertEquals("", rows[1].editedPoint)
    }

    @Test
    fun blankEditMeansUnknown() {
        assertTrue(resolvePoint("") is PointEdit.Unknown)
        assertTrue(resolvePoint("   ") is PointEdit.Unknown)
    }

    @Test
    fun numericEditIsKeptIncludingZero() {
        assertEquals(PointEdit.Value(26547), resolvePoint("26547"))
        assertEquals(PointEdit.Value(0), resolvePoint("0"))
    }

    @Test
    fun nonNumericEditIsInvalid() {
        assertTrue(resolvePoint("abc") is PointEdit.Invalid)
        assertTrue(resolvePoint("26.5") is PointEdit.Invalid)
        assertTrue(resolvePoint("-1") is PointEdit.Invalid)
    }

    @Test
    fun userFilledUnknownRowIsSaved() {
        val rows = toConfirmRows(1, listOf(""))
        val edited = rows.map { it.copy(editedPoint = "26547") }
        val saved = applyEdits(edited)!!
        assertEquals(1, saved.size)
        assertEquals(26547, saved[0].evalPoint)
        assertEquals(1, saved[0].rank)
    }

    @Test
    fun blankEditStaysUnknownForIngestToCount() {
        val rows = toConfirmRows(1, listOf(""))
        val saved = applyEdits(rows)!!
        assertNull(saved.single().evalPoint)
    }

    @Test
    fun invalidEditBlocksSave() {
        val rows = toConfirmRows(1, listOf("26,547pt")).map { it.copy(editedPoint = "abc") }
        assertNull(applyEdits(rows))
    }
}
