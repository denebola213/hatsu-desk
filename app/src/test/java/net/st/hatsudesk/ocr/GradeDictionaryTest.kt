package net.st.hatsudesk.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * グレード辞書と確認画面の編集（JVM 単体。Bitmap を使わない範囲）。
 *
 * [GradeRecognizer.feature] は `Bitmap` を要るので層3e で確かめる。ここでは
 * 辞書の往復・追加・照合の結線・編集欄の解釈を固定する。
 */
class GradeDictionaryTest {

    private fun feature(hash: Long, hist: List<Double> = emptyList()) = IconFeature(
        hash = hash,
        histogram = hist.takeIf { it.isNotEmpty() }?.toDoubleArray(),
    )

    @Test
    fun dictionaryRoundTripsThroughJson() {
        val dict = GradeDictionary(
            templates = listOf(
                GradeTemplate(grade = "S4", hashHex = "deadbeefcafe0001", samples = 2),
                GradeTemplate(grade = "SS+", hashHex = "1234567890abcdef"),
            ),
        )
        val json = gradeJsonForTest.encodeToString(GradeDictionary.serializer(), dict)
        val back = gradeJsonForTest.decodeFromString(GradeDictionary.serializer(), json)
        assertEquals(dict, back)
        assertEquals("deadbeefcafe0001", back.templates[0].hashHex)
    }

    @Test
    fun addReplacesTheRepresentativeAndCountsSamples() {
        var dict = GradeDictionary()
        dict = GradeRecognizer.add(dict, feature(0x1111), "S4")
        dict = GradeRecognizer.add(dict, feature(0x2222), "S4")
        assertEquals(1, dict.templates.size)
        assertEquals(java.lang.Long.toUnsignedString(0x2222L, 16), dict.templates[0].hashHex)
        assertEquals(2, dict.templates[0].samples)
    }

    @Test
    fun addKeepsGradesSorted() {
        var dict = GradeDictionary()
        dict = GradeRecognizer.add(dict, feature(0x1), "SS+")
        dict = GradeRecognizer.add(dict, feature(0x2), "C++")
        dict = GradeRecognizer.add(dict, feature(0x3), "S4")
        assertEquals(listOf("C++", "S4", "SS+"), dict.templates.map { it.grade })
    }

    @Test
    fun templatesConvertToMatcherInput() {
        val dict = GradeDictionary(
            templates = listOf(GradeTemplate(grade = "S4", hashHex = "0f0f0f0f0f0f0f0f")),
        )
        val feature = GradeRecognizer.featureOf(iconHash = 0x0F0F0F0F0F0F0F0FL, histogram = null)
        val read = GradeRecognizer.recogniseWith(feature, dict)
        assertNotNull(read)
        assertEquals("S4", read.accepted)
        assertEquals(listOf("S4"), read.candidates)
    }

    /**
     * 最上位ビットが立った（負になる）hash でも辞書の往復が壊れないこと。
     *
     * `toString(16)` は負値を `-1...` と書くので、読み側の `parseUnsignedLong` が
     * NumberFormatException で落ちる。実データ（S3 の ROI）で負の hash が出ているため、
     * 偶然通っていただけの状態をテストで固定する。
     */
    @Test
    fun negativeHashSurvivesTheDictionaryRoundTrip() {
        val negative = -0x7BDFFEABDFEC87F8L // 層3e で実際に出た S3 の値
        assertTrue("テストの前提: 負の hash であること", negative < 0)

        val feature = GradeRecognizer.featureOf(iconHash = negative, histogram = null)
        val written = feature.toTemplate("S3")
        assertTrue("符号を付けて書いていない: ${written.hashHex}", !written.hashHex.startsWith("-"))

        val dict = GradeDictionary(templates = listOf(written))
        val read = GradeRecognizer.recogniseWith(feature, dict)
        assertNotNull("負の hash で往復が壊れた", read)
        assertEquals("S3", read.accepted)
    }

    @Test
    fun emptyDictionaryAcceptsNothing() {
        val feature = GradeRecognizer.featureOf(iconHash = 0x1234L, histogram = null)
        val read = GradeRecognizer.recogniseWith(feature, GradeDictionary())
        assertNull(read.accepted)
        assertTrue(read.candidates.isEmpty())
    }

    @Test
    fun closeSecondCandidatePreventsAccepting() {
        // 照合するハッシュ 0x1。S4 は 0x1（距離 0）、SS+ は 0x2（距離 2）。
        // 差が 3bit 未満なので「どちらか決められない」。
        // 注意: 先頭が完全一致（0bit）でも、2番目が 2bit なら決めない。
        val dict = GradeRecognizer.dictionaryOf(listOf("S4" to 1L, "SS+" to 2L))
        val read = GradeRecognizer.recogniseWith(
            GradeRecognizer.featureOf(iconHash = 1L, histogram = null),
            dict,
        )
        // 候補は近い順に2件返る（利用者が選べる）
        assertEquals(listOf("S4", "SS+"), read.candidates)
        if (read.accepted != null) throw AssertionError("僅差の候補があるのに決めた: ${read.accepted} / ${read.matches}")
    }

    @Test
    fun exactMatchIsAcceptedWhenNothingElseIsClose() {
        val dict = GradeRecognizer.dictionaryOf(listOf("S4" to 1L))
        val read = GradeRecognizer.recogniseWith(
            GradeRecognizer.featureOf(iconHash = 1L, histogram = null),
            dict,
        )
        assertEquals("S4", read.accepted)
    }

    @Test
    fun resolveGradeAcceptsOnlyTheVocabulary() {
        assertEquals(GradeEdit.Unknown, resolveGrade("  "))
        assertEquals(GradeEdit.Value("SS+"), resolveGrade("ss+"))
        assertEquals(GradeEdit.Value("C++"), resolveGrade(" C++ "))
        assertEquals(GradeEdit.Invalid, resolveGrade("S9"))
        assertEquals(GradeEdit.Value("S4"), resolveGrade("S4 "))
        // 数字だけは語彙に無い（評価点の誤爆を防ぐ）
        assertEquals(GradeEdit.Invalid, resolveGrade("25"))
    }

    @Test
    fun applyEditsKeepsTheGradeAndRefusesInvalid() {
        val rows = listOf(
            OcrConfirmRow(
                rank = 1,
                ocrText = "26,547pt",
                evalPoint = 26547,
                grade = null,
                editedPoint = "26547",
                editedGrade = "S4",
            ),
            OcrConfirmRow(
                rank = 2,
                ocrText = "",
                evalPoint = null,
                grade = null,
                editedPoint = "",
                editedGrade = "",
            ),
        )
        val parsed = applyEdits(rows)
        assertNotNull(parsed)
        assertEquals("S4", parsed!![0].grade)
        assertEquals(26547, parsed[0].evalPoint)
        assertNull(parsed[1].grade)

        val broken = rows.toMutableList().also { it[0] = it[0].copy(editedGrade = "S9") }
        assertTrue("語彙に無いグレードを保存しようとした", applyEdits(broken) == null)
    }

    @Test
    fun toConfirmRowsPrefersTextGradeOverIcon() {
        val read = TesseractOcr.OcrRead(
            template = defaultTemplate(),
            autoDetected = false,
            texts = listOf("S4\n26,547pt"),
            grades = listOf(
                GradeRead(accepted = "SS+", matches = emptyList(), candidates = listOf("SS+", "S4")),
            ),
        )
        val rows = toConfirmRows(1, read)
        // 文字で読めた S4 を優先する（アイコンの SS+ より確か）
        assertEquals("S4", rows[0].grade)
        assertEquals("S4", rows[0].editedGrade)
        // 候補は残す
        assertEquals(listOf("SS+", "S4"), rows[0].gradeCandidates)
    }

    @Test
    fun toConfirmRowsFallsBackToTheIcon() {
        val read = TesseractOcr.OcrRead(
            template = defaultTemplate(),
            autoDetected = false,
            texts = listOf("26,547pt"),
            grades = listOf(
                GradeRead(accepted = "S4", matches = emptyList(), candidates = listOf("S4")),
            ),
        )
        val rows = toConfirmRows(1, read)
        assertEquals("S4", rows[0].grade)
        assertEquals("S4", rows[0].editedGrade)
    }
}
