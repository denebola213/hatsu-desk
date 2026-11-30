package net.st.hatsudesk.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 編成アイコンの照合（JVM 単体。Bitmap を使わない範囲）。
 *
 * [DeckRecognizer.feature] は `Bitmap` を要るので層3e で確かめる。ここでは
 * 白紙・単色の判定・辞書の往復・追加・照合の分岐（Matched / Unregistered /
 * Undetermined）・レンタル札の画素判定を固定する。
 */
class DeckRecognizerTest {

    /** ARGB の画素列を作る。alpha は 0xFF。 */
    private fun pixels(width: Int, height: Int, rgb: (x: Int, y: Int) -> Triple<Int, Int, Int>): IntArray =
        IntArray(width * height) { i ->
            val (r, g, b) = rgb(i % width, i / width)
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }

    private fun feature(hash: Long) = DeckRecognizer.featureOf(deckHash = hash, histogram = null)

    // ---- Undetermined: 白紙・単色は照合に回さない ----

    @Test
    fun whiteFrameIsUndetermined() {
        val white = pixels(32, 32) { _, _ -> Triple(255, 255, 255) }
        val stats = DeckRecognizer.blankStats(white)
        assertEquals(1.0, stats.whiteFraction, 1e-9)
        assertEquals(0.0, stats.variance, 1e-9)
        assertTrue(DeckRecognizer.isBlank(white))
    }

    @Test
    fun blackFrameIsUndetermined() {
        val black = pixels(32, 32) { _, _ -> Triple(0, 0, 0) }
        assertTrue(DeckRecognizer.isBlank(black))
    }

    @Test
    fun flatGrayFrameIsUndetermined() {
        val gray = pixels(32, 32) { _, _ -> Triple(200, 200, 200) }
        assertTrue("単色グレーは分散 ~0 で Undetermined", DeckRecognizer.isBlank(gray))
    }

    @Test
    fun pictureLikeNoiseIsNotBlank() {
        // 縞模様（分散が大きく、白ばかりでもない）＝絵のある枠のつもり
        val stripes = pixels(64, 32) { x, y -> Triple((x * 4) % 256, (y * 8) % 256, 128) }
        val stats = DeckRecognizer.blankStats(stripes)
        assertTrue("白率 ${stats.whiteFraction}", stats.whiteFraction < DeckRecognizer.BLANK_WHITE_FRACTION)
        assertTrue("分散 ${stats.variance}", stats.variance > DeckRecognizer.BLANK_MAX_VARIANCE)
        assertFalse(DeckRecognizer.isBlank(stripes))
    }

    @Test
    fun blankThresholdsHaveMarginsAgainstTheRealScreen() {
        // 層3e の実測: 埋まった枠の ROI は白率 0.08 未満・分散 1900 以上。
        // 境（0.90 / 100）との開きを固定し、境の取り違えを防ぐ。
        assertTrue(DeckRecognizer.BLANK_WHITE_FRACTION > 0.5)
        assertTrue(DeckRecognizer.BLANK_MAX_VARIANCE < 1000.0)
        val dimPicture = pixels(64, 32) { x, y -> Triple(100 + (x + y) % 64, 90 + (x * 2) % 64, 110) }
        assertFalse(DeckRecognizer.isBlank(dimPicture))
    }

    // ---- recogniseSlot の UNDETERMINED 分岐（層1で直接実行する） ----

    private fun supportSlot(id: String) = DeckSlot(id, DeckKind.SUPPORT, PixelRect(0, 0, 288, 162))

    @Test
    fun whitePixelsReachUndeterminedThroughSlot() {
        val white = pixels(32, 32) { _, _ -> Triple(255, 255, 255) }
        val result = DeckRecognizer.recogniseSlotFromFeature(
            slot = supportSlot("S1"),
            feature = DeckRecognizer.featureFromPixels(white, 32, 32),
            dictionary = DeckDictionary(),
        )
        assertEquals(DeckOutcome.UNDETERMINED, result.outcome)
        assertEquals("S1", result.slot)
    }

    @Test
    fun flatGrayPixelsReachUndeterminedThroughSlot() {
        val gray = pixels(32, 32) { _, _ -> Triple(200, 200, 200) }
        val result = DeckRecognizer.recogniseSlotFromFeature(
            slot = supportSlot("S3"),
            feature = DeckRecognizer.featureFromPixels(gray, 32, 32),
            dictionary = DeckDictionary(),
        )
        assertEquals(DeckOutcome.UNDETERMINED, result.outcome)
    }

    @Test
    fun blackPixelsReachUndeterminedThroughSlot() {
        val black = pixels(32, 32) { _, _ -> Triple(0, 0, 0) }
        val result = DeckRecognizer.recogniseSlotFromFeature(
            slot = supportSlot("M2"),
            feature = DeckRecognizer.featureFromPixels(black, 32, 32),
            dictionary = DeckDictionary(),
        )
        assertEquals(DeckOutcome.UNDETERMINED, result.outcome)
    }

    @Test
    fun pictureLikePixelsDoNotReachUndeterminedThroughSlot() {
        // 実画像相当（絵のある枠）: UNDETERMINED にならず、空の辞書なら未登録
        val stripes = pixels(64, 32) { x, y -> Triple((x * 4) % 256, (y * 8) % 256, 128) }
        val feature = DeckRecognizer.featureFromPixels(stripes, 64, 32)
        assertNotNull("絵のある画素から特徴が取れない", feature)
        val result = DeckRecognizer.recogniseSlotFromFeature(
            slot = supportSlot("S1"),
            feature = feature,
            dictionary = DeckDictionary(),
        )
        assertEquals(DeckOutcome.UNREGISTERED, result.outcome)
    }

    @Test
    fun matchedSlotIsNotUndetermined() {
        val dict = DeckRecognizer.dictionaryOf(listOf("SP_SSR_0001" to 0x1234L))
        val result = DeckRecognizer.recogniseSlotFromFeature(
            slot = supportSlot("S1"),
            feature = DeckRecognizer.featureOf(deckHash = 0x1234L, histogram = null),
            dictionary = dict,
        )
        assertEquals(DeckOutcome.MATCHED, result.outcome)
        assertEquals("SP_SSR_0001", result.matchedId)
    }

    // ---- 確認画面に出す一行 ----

    @Test
    fun undeterminedLineListsSlotNumbers() {
        val results = listOf(
            DeckSlotResult("S1", DeckKind.SUPPORT, DeckOutcome.MATCHED, matchedId = "SP_SSR_0001"),
            DeckSlotResult("S3", DeckKind.SUPPORT, DeckOutcome.UNDETERMINED),
            DeckSlotResult("M2", DeckKind.MEMORY, DeckOutcome.UNDETERMINED),
        )
        assertEquals("判定できません: S3, M2", undeterminedSlotsLine(results))
    }

    @Test
    fun undeterminedLineIsNullWhenNothingUnreadable() {
        val results = listOf(
            DeckSlotResult("S1", DeckKind.SUPPORT, DeckOutcome.MATCHED, matchedId = "SP_SSR_0001"),
            DeckSlotResult("S2", DeckKind.SUPPORT, DeckOutcome.UNREGISTERED),
        )
        assertNull(undeterminedSlotsLine(results))
        assertNull(undeterminedSlotsLine(emptyList()))
    }

    // ---- recogniseWith の分岐 ----

    @Test
    fun exactMatchIsMatched() {
        val dict = DeckRecognizer.dictionaryOf(listOf("SP_SSR_0001" to 0x1234L))
        val read = DeckRecognizer.recogniseWith(feature(0x1234L), dict)
        assertEquals("SP_SSR_0001", read.accepted)
        assertEquals(listOf("SP_SSR_0001"), read.candidates)
    }

    @Test
    fun closeSecondCandidatePreventsAccepting() {
        // S4 の例と同じ: 先頭 0bit・2番目 2bit では決めない
        val dict = DeckRecognizer.dictionaryOf(listOf("SP_SSR_0001" to 1L, "SP_SSR_0002" to 2L))
        val read = DeckRecognizer.recogniseWith(DeckRecognizer.featureOf(1L, null), dict)
        assertEquals(listOf("SP_SSR_0001", "SP_SSR_0002"), read.candidates)
        assertNull("僅差の候補があるのに決めた: ${read.accepted} / ${read.matches}", read.accepted)
    }

    @Test
    fun unknownArtIsUnregisteredNotForced() {
        // 辞書外のアート（合成の遠いハッシュ）は maxHits の外で候補なし
        val dict = DeckRecognizer.dictionaryOf(listOf("SP_SSR_0001" to 0x0000L))
        val read = DeckRecognizer.recogniseWith(feature(-1L), dict)
        assertNull(read.accepted)
        assertTrue("似た別カードに寄せない: ${read.candidates}", read.candidates.isEmpty())
    }

    @Test
    fun emptyDictionaryMatchesNothing() {
        val read = DeckRecognizer.recogniseWith(feature(0x1234L), DeckDictionary())
        assertNull(read.accepted)
        assertTrue(read.candidates.isEmpty())
        assertTrue(read.matches.isEmpty())
    }

    @Test
    fun defaultThresholdsAreFourAndThree() {
        // 受入条件の既定値。変えたら層3e の実測と一緒に見直す
        val dict = DeckRecognizer.dictionaryOf(
            listOf("SP_SSR_0001" to 0L, "SP_SSR_0002" to 0b111111L),
        )
        // 距離 0 / 6、差 6 ≥ 3 で決まる
        assertEquals("SP_SSR_0001", DeckRecognizer.recogniseWith(feature(0L), dict).accepted)
        // 既定を緩めた呼び出しでは別物も決まる（境の確認用:
        // 0b111110 は SP_SSR_0002 に距離 1、SP_SSR_0001 に距離 5）
        val loose = DeckRecognizer.recogniseWith(feature(0b111110L), dict, acceptWithin = 8, minGap = 1)
        assertEquals("SP_SSR_0002", loose.accepted)
    }

    // ---- レンタル札 ----

    @Test
    fun vividPinkIsRental() {
        // S6 の札の実測色 (255,50,129)
        val pink = pixels(16, 16) { _, _ -> Triple(255, 50, 129) }
        assertEquals(1.0, DeckRecognizer.rentalFraction(pink), 1e-9)
        assertTrue(DeckRecognizer.isRental(pink))
    }

    @Test
    fun plainIllustrationIsNotRental() {
        val blue = pixels(16, 16) { _, _ -> Triple(80, 120, 200) }
        assertEquals(0.0, DeckRecognizer.rentalFraction(blue), 1e-9)
        assertFalse(DeckRecognizer.isRental(blue))
        val nearWhite = pixels(16, 16) { _, _ -> Triple(250, 250, 252) }
        assertFalse(DeckRecognizer.isRental(nearWhite))
    }

    @Test
    fun rentalThresholdHasMarginsAgainstTheRealScreen() {
        // 層3e の実測: S6 の札帯は鮮ピンク率 0.6 超、他の5枠は 0.00。
        // 境 0.15 との開きを固定する
        assertTrue(DeckRecognizer.RENTAL_MAGENTA_FRACTION > 0.05)
        assertTrue(DeckRecognizer.RENTAL_MAGENTA_FRACTION < 0.5)
    }

    // ---- 辞書の往復・追加 ----

    @Test
    fun dictionaryRoundTripsThroughJson() {
        val dict = DeckDictionary(
            templates = listOf(
                DeckTemplate(id = "SP_SSR_0001", hashHex = "deadbeefcafe0001", samples = 2),
                DeckTemplate(id = "SP_SSR_0002", hashHex = "1234567890abcdef"),
            ),
        )
        val json = deckJsonForTest.encodeToString(DeckDictionary.serializer(), dict)
        val back = deckJsonForTest.decodeFromString(DeckDictionary.serializer(), json)
        assertEquals(dict, back)
        assertTrue("管理IDにカード名を入れない", back.templates.none { it.id.contains("サポート") })
    }

    @Test
    fun addReplacesTheRepresentativeAndCountsSamples() {
        var dict = DeckDictionary()
        dict = DeckRecognizer.add(dict, feature(0x1111), "SP_SSR_0001")
        dict = DeckRecognizer.add(dict, feature(0x2222), "SP_SSR_0001")
        assertEquals(1, dict.templates.size)
        assertEquals(0x2222L.let { java.lang.Long.toUnsignedString(it, 16) }, dict.templates[0].hashHex)
        assertEquals(2, dict.templates[0].samples)
    }

    @Test
    fun addAndSavePersistsOneEntryAndOverwritesWithoutDuplication() {
        val filesDir = kotlin.io.path.createTempDirectory(prefix = "deck-add-save-").toFile()
        try {
            var dict = DeckDictionary()
            dict = DeckRecognizer.addAndSave(filesDir, dict, feature(0x1111), "SP_SSR_0001")
            var loaded = DeckRecognizer.load(filesDir)
            assertEquals(1, loaded.templates.size)
            assertEquals(1, loaded.templates[0].samples)
            // 同じ id を2回足しても重複しない（上書き・samples 加算）。
            dict = DeckRecognizer.addAndSave(filesDir, dict, feature(0x2222), "SP_SSR_0001")
            loaded = DeckRecognizer.load(filesDir)
            assertEquals(1, loaded.templates.size)
            assertEquals(0x2222L.let { java.lang.Long.toUnsignedString(it, 16) }, loaded.templates[0].hashHex)
            assertEquals(2, loaded.templates[0].samples)
        } finally {
            filesDir.deleteRecursively()
        }
    }

    @Test
    fun unsignedHashHexRoundTrips() {
        // 最上位ビットの立つ pHash も辞書に書ける（符号付き toLong では落ちる）
        val hash = -1L // 0xFFFF_FFFF_FFFF_FFFF
        val dict = DeckRecognizer.dictionaryOf(listOf("SP_SSR_0001" to hash))
        assertEquals("ffffffffffffffff", dict.templates[0].hashHex)
        val read = DeckRecognizer.recogniseWith(feature(hash), dict)
        assertEquals("SP_SSR_0001", read.accepted)
    }

    // ---- 確認画面の文言 ----

    @Test
    fun undeterminedLabelDoesNotClaimMissing() {
        // 「未取得」とは書かない（実例が未観測のため）
        assertEquals("判定できません", UNDETERMINED_LABEL)
        assertFalse(UNDETERMINED_LABEL.contains("未取得"))
    }

    @Test
    fun unregisteredSlotsLineCountsFrames() {
        fun result(id: String, outcome: DeckOutcome) =
            DeckSlotResult(slot = id, kind = DeckKind.SUPPORT, outcome = outcome)
        val results = listOf(
            result("S1", DeckOutcome.MATCHED),
            result("S2", DeckOutcome.UNDETERMINED),
            result("S3", DeckOutcome.UNREGISTERED),
            result("S5", DeckOutcome.UNREGISTERED),
        )
        assertEquals("未登録: S3, S5（2件）", unregisteredSlotsLine(results))
        assertNull(unregisteredSlotsLine(results.filter { it.outcome != DeckOutcome.UNREGISTERED }))
        assertNull(unregisteredSlotsLine(emptyList()))
    }

    @Test
    fun storedUnregisteredLineMatchesTheLiveLine() {
        // 保存済み run の表示は読み取り時の行と同じ形（画像パスを持たない）。
        assertEquals("未登録: S3, S5（2件）", storedUnregisteredLine(listOf("S3", "S5")))
        assertNull(storedUnregisteredLine(emptyList()))
    }

    // ---- 辞書の原子保存 ----

    @Test
    fun saveReplacesTheExistingFileAndLeavesNoTemp() {
        val filesDir = kotlin.io.path.createTempDirectory(prefix = "deck-save-atomic-").toFile()
        try {
            DeckRecognizer.save(filesDir, DeckDictionary())
            val target = java.io.File(filesDir, DECK_DICTIONARY_FILE)
            assertTrue(target.isFile)
            val first = target.readText()

            val dict = DeckDictionary(
                templates = listOf(DeckTemplate(id = "SP_SSR_0001", hashHex = "0123")),
            )
            DeckRecognizer.save(filesDir, dict)
            assertEquals(
                deckJsonForTest.encodeToString(DeckDictionary.serializer(), dict),
                target.readText(),
            )
            assertTrue(first != target.readText())
            // temp（`.deck.json.*.tmp`）が残らない。
            val leftovers = filesDir.walkTopDown().filter { it.name.endsWith(".tmp") }.toList()
            assertTrue("temp が残った: $leftovers", leftovers.isEmpty())
            assertEquals(dict, DeckRecognizer.load(filesDir))
        } finally {
            filesDir.deleteRecursively()
        }
    }
}
