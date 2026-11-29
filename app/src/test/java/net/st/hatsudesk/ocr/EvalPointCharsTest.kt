package net.st.hatsudesk.ocr

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 評価点の行に渡す文字候補の内容を固定する。
 *
 * この定数を絞りすぎると `⑥` が `G` に、緩めすぎると `⑥` が `3` に化ける。
 * Tesseract 本体は native なので JVM では動かせず、読み取り精度そのものは
 * 実機でしか測れない（設計 §6.1 の 3/6→6/6 はその実測）。ここでは
 * 「候補の中身が意図どおり」であることだけを機械的に守る。
 */
class EvalPointCharsTest {

    @Test
    fun containsEveryCircledDigit() {
        val chars = TesseractOcr.EVAL_POINT_CHARS
        // ①〜⑨ と ⓪（評価点は 0〜9 の丸数字で描かれる）
        for (c in "①②③④⑤⑥⑦⑧⑨⓪") {
            assertTrue("丸数字 $c が候補に無い", chars.contains(c))
        }
        // ⑩〜⑳ は2桁の丸数字。行の先頭がここに来ることは無いが、
        // 誤読を誘う文字を候補から外したくないので残してある
        for (c in "⑩⑪⑫⑬⑭⑮⑯⑰⑱⑲⑳") {
            assertTrue("2桁の丸数字 $c が候補に無い", chars.contains(c))
        }
    }

    @Test
    fun containsHalfWidthDigitsAndSuffix() {
        val chars = TesseractOcr.EVAL_POINT_CHARS
        for (c in "0123456789") {
            assertTrue("半角数字 $c が候補に無い", chars.contains(c))
        }
        for (c in ",Ppt:") {
            assertTrue("`$c` が候補に無い", chars.contains(c))
        }
    }

    @Test
    fun hasNoKanjiOrKanaOrPeriod() {
        val chars = TesseractOcr.EVAL_POINT_CHARS
        // 行帯を評価点の列に絞ったので、日本語が混ざる余地は無い。
        // 混ざると Tesseract がそちらへ引っ張られる（実測で名前やアイコンの
        // 文字が入り、6行すべて不明になった）
        for (c in "あいうえおアイウエオ評価点順位不明pt") {
            if (c == 'p' || c == 't') continue
            assertFalse("`$c` が候補に混ざっている", chars.contains(c))
        }
        // `.` は入れていない。カンマは入るが、小数点は評価点に出ない
        assertFalse("`.` が候補に入っている", chars.contains('.'))
    }
}
