package net.st.hatsudesk.core.match

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * 画像の照合（pHash）と、その前提になる画素の正規化（設計 §6 の第二層）。
 *
 * `:core` は画像をここに並べた `IntArray` として受け取る。`Bitmap` にも
 * `android.graphics` にも触らない（ADR 0007）。`IntArray` は 0..255 の輝度。
 *
 * 用途は評価グレード（S4 / SS+ / C++ などのアイコン）とカードアート。
 * どちらも「同じ絵か」を見るだけなので、名前も文字も読まない。
 */
object PerceptualHash {

    /** グレースケールの変換係数（BT.601）。赤を最も重く見る。 */
    const val LUMA_R = 0.299
    const val LUMA_G = 0.587
    const val LUMA_B = 0.114

    /**
     * RGB（ARGB を詰めた Int）の配列 → 輝度。アルファは無視する。
     * 透過の画素は背景が黒である前提（キャプチャは不透明 PNG）。
     */
    fun toLuma(pixels: IntArray): IntArray = IntArray(pixels.size) { i ->
        val p = pixels[i]
        val r = (p shr 16) and 0xFF
        val g = (p shr 8) and 0xFF
        val b = p and 0xFF
        (LUMA_R * r + LUMA_G * g + LUMA_B * b).toInt().coerceIn(0, 255)
    }

    /**
     * 平均を引いた DCT-II の係数を [size]×[size] で並べたもの。
     * 低周波だけを使うので、[size]=8 なら 8×8 のうち左上 8×8 の全係数が要る。
     *
     * 入力 [gray] は [size]×[size]（行優先）。戻り値も同じ並び（[k] 行 [l] 列）。
     */
    fun dct2(gray: DoubleArray, size: Int): DoubleArray {
        require(gray.size == size * size) { "gray の長さが ${size}x${size} でない: ${gray.size}" }
        // 平均を引く（直流成分を落とし、明るさの違いを吸収する）
        val mean = gray.sum() / gray.size
        val centered = DoubleArray(gray.size) { gray[it] - mean }
        // 分離可能。行→列の順に1次元 DCT をかける
        val rows = DoubleArray(gray.size)
        val cosTable = cosTable(size)
        for (y in 0 until size) {
            for (u in 0 until size) {
                var sum = 0.0
                for (x in 0 until size) {
                    sum += centered[y * size + x] * cosTable[u * size + x]
                }
                rows[y * size + u] = sum * scale(u, size)
            }
        }
        val out = DoubleArray(gray.size)
        for (u in 0 until size) {
            for (v in 0 until size) {
                var sum = 0.0
                for (y in 0 until size) {
                    sum += rows[y * size + u] * cosTable[v * size + y]
                }
                out[v * size + u] = sum * scale(v, size)
            }
        }
        return out
    }

    /**
     * [gray]（[size]×[size]）の pHash。**低周波 8×8 の係数の中央値**を境に
     * 中央値より大きければ 1。64bit に詰めて Long で返す（符号は問わない）。
     *
     * 中央値を使うのは DCT の係数が直流を除いて平均 0 に近く、平均を境にすると
     * ほぼ半々になるため。中央値のほうが画像の偏りに強い。
     *
     * **境ちょうどの値は 0 にする。** 左右対称な図形（四角を1つ置いただけの画像など）は
     * 係数の多くが厳密に 0 になり、実測では 64 個のうち 49 個が 0 だった。0 を
     * 「0 側」に寄せると、計算の丸め（+1e-13 と -1e-13）でビットが反転しない。
     * 実測でこれが効いた: `>=` にすると対称な図形同士で距離 2 が残り、`>` でも
     * 中央値が 0 のとき 0 が 0bit 側に落ちて同じ問題が出ていた。
     *
     * そのため、まず中央値が正になるまで中央値を使わず、**0 を除いた係数の中央値**を
     * 境にする（0 は必ず 0bit）。0 以外が少なすぎる画像は、0 より大きいものだけを 1 にする。
     */
    fun hash(gray: DoubleArray, size: Int = 32): Long {
        val coeffs = dct2(gray, size)
        val low = DoubleArray(64)
        for (v in 0 until 8) {
            for (u in 0 until 8) {
                low[v * 8 + u] = coeffs[v * size + u]
            }
        }
        // 0 とみなせる箱（丸めの残り）を除いて境を決める。境が 0 以下なら、
        // 0 より大きい係数をすべて 1 にする（対称な図形はここに来る）。
        val significant = low.filter { it > EPSILON }
        val threshold = if (significant.isEmpty()) Double.MAX_VALUE else medianOf(significant.toDoubleArray())
        var bits = 0L
        for (i in 0 until 64) {
            if (low[i] > EPSILON && low[i] >= threshold) bits = bits or (1L shl i)
        }
        return bits
    }

    /** 係数を「0 とみなす」閾値。DCT の出力は画像の大きさに比例するので相対で見る。 */
    private const val EPSILON = 1e-6

    /** ハミング距離（違うビットの数）。0 が同一、64 が正反対。 */
    fun hamming(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)

    /**
     * 距離から「同じ絵か」を判断する既定の閾値。
     * 設計 §6 の「ハミング距離 ≤ 8 を同一候補」に合わせる。
     */
    const val SAME = 8

    private val cosCache = HashMap<Int, DoubleArray>()

    /** cos((2x+1)uπ / 2N) を [u*N + x] に並べた表。 */
    private fun cosTable(size: Int): DoubleArray = synchronized(cosCache) {
        cosCache.getOrPut(size) {
            DoubleArray(size * size) { index ->
                val u = index / size
                val x = index % size
                cos((2.0 * x + 1.0) * u * PI / (2.0 * size))
            }
        }
    }

    /** 1次元 DCT の正規化係数。u=0 のときだけ 1/√N が掛かる。 */
    private fun scale(u: Int, size: Int): Double {
        val base = sqrt(2.0 / size)
        return if (u == 0) base / sqrt(2.0) else base
    }

    private fun medianOf(values: DoubleArray): Double {
        val sorted = values.sortedArray()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[mid]
        } else {
            (sorted[mid - 1] + sorted[mid]) / 2.0
        }
    }

    /**
     * ボックスの平均で [gray]（[w]×[h]）を [size]×[size] に縮める。
     *
     * 最近傍で間引くと、アイコンの細い線が落ちたり出たりして pHash がぶれる。
     * 区画の平均なら縮小の位相に鈍感になる。
     */
    fun boxResample(gray: IntArray, w: Int, h: Int, size: Int): DoubleArray {
        require(w > 0 && h > 0) { "画像の大きさが不正: ${w}x$h" }
        require(gray.size >= w * h) { "画素数が足りない: ${gray.size} < ${w * h}" }
        val out = DoubleArray(size * size)
        for (y in 0 until size) {
            val y0 = y * h / size
            val y1 = maxOf(y0 + 1, (y + 1) * h / size)
            for (x in 0 until size) {
                val x0 = x * w / size
                val x1 = maxOf(x0 + 1, (x + 1) * w / size)
                var sum = 0L
                var count = 0
                for (yy in y0 until minOf(y1, h)) {
                    val row = yy * w
                    for (xx in x0 until minOf(x1, w)) {
                        sum += gray[row + xx]
                        count++
                    }
                }
                out[y * size + x] = if (count == 0) 0.0 else sum.toDouble() / count
            }
        }
        return out
    }

    /**
     * 画像（[gray]、[w]×[h]）から pHash。正規化は [boxResample] に任せる。
     */
    fun hashImage(gray: IntArray, w: Int, h: Int, size: Int = 32): Long =
        hash(boxResample(gray, w, h, size), size)

    /** 2つのグレースケール画像が同じ絵か（ハミング距離が [tolerance] 以下）。 */
    fun sameImage(a: Long, b: Long, tolerance: Int = SAME): Boolean =
        hamming(a, b) <= tolerance

    /** 距離の絶対差の中央値。テストの補助（画像の明るさを変えても崩れないことの確認）。 */
    internal fun spread(values: DoubleArray): Double {
        val mean = values.sum() / values.size
        return values.sumOf { abs(it - mean) } / values.size
    }
}
