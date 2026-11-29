package net.st.hatsudesk.core.match

import kotlin.math.abs
import kotlin.math.min

/**
 * 画像の色の分布（HSV の H と S の2次元ヒストグラム）。
 *
 * pHash は「形」しか見ないので、同じ形で色だけ違うアイコン（グレードの色違いなど）を
 * 区別できない。色は粗く数える（H 12 × S 4 = 48 区分）。
 *
 * `:core` は画素を `IntArray`（ARGB）で受け取る（ADR 0007）。
 */
object ColorHistogram {

    /** 色相の分割数。12 なら 30 度ごと。 */
    const val HUE_BINS = 12

    /** 彩度の分割数。0（無彩色）から 3（鮮やか）まで。 */
    const val SATURATION_BINS = 4

    /** V がこれ未満の画素は色を持たない（黒）ので、ヒストグラムに入れない。 */
    const val MIN_VALUE = 0.08

    /** V がこれ未満の画素が全体の何割を超えたら「暗い画像」とみなすかは呼び出し側の判断。 */
    val size: Int get() = HUE_BINS * SATURATION_BINS

    /** 無彩色（S がほぼ 0）をまとめる区分の添字。 */
    val achromaticBins: List<Int> get() = (0 until HUE_BINS).map { it * SATURATION_BINS }

    /**
     * ARGB の画素 → 正規化したヒストグラム（合計 1）。
     * 全ての画素が暗い（黒）なら、空の画像として null を返す。
     */
    fun of(pixels: IntArray): DoubleArray? {
        val counts = IntArray(size)
        var total = 0
        for (p in pixels) {
            val r = ((p shr 16) and 0xFF) / 255.0
            val g = ((p shr 8) and 0xFF) / 255.0
            val b = (p and 0xFF) / 255.0
            val max = maxOf(r, g, b)
            val min = minOf(r, g, b)
            if (max < MIN_VALUE) continue
            val saturation = if (max <= 0.0) 0.0 else (max - min) / max
            val hueDegrees = hueDegrees(r, g, b, max, min)
            val hueBin = ((hueDegrees / 360.0 * HUE_BINS).toInt()).coerceIn(0, HUE_BINS - 1)
            val satBin = (saturation * SATURATION_BINS).toInt().coerceIn(0, SATURATION_BINS - 1)
            counts[hueBin * SATURATION_BINS + satBin]++
            total++
        }
        if (total == 0) return null
        return DoubleArray(size) { counts[it].toDouble() / total }
    }

    /** 2つのヒストグラムの距離。0 が同じ、2 が重なりなし（L1 距離の半分）。 */
    fun distance(a: DoubleArray, b: DoubleArray): Double {
        require(a.size == b.size) { "ヒストグラムの長さが違う: ${a.size} / ${b.size}" }
        var sum = 0.0
        for (i in a.indices) sum += abs(a[i] - b[i])
        return sum / 2.0
    }

    /** 色相 0〜360 度。彩度 0 のときは 0（無彩色として扱う）。 */
    private fun hueDegrees(r: Double, g: Double, b: Double, max: Double, min: Double): Double {
        val delta = max - min
        if (delta <= 0.0) return 0.0
        val hue = when (max) {
            r -> 60.0 * (((g - b) / delta) % 6.0)
            g -> 60.0 * (((b - r) / delta) + 2.0)
            else -> 60.0 * (((r - g) / delta) + 4.0)
        }
        return if (hue < 0) hue + 360.0 else hue
    }
}

/**
 * 照合用のテンプレート1件。[hash] は [PerceptualHash.hashImage] の結果。
 */
data class ArtTemplate(
    val id: String,
    val hash: Long,
    val histogram: DoubleArray?,
)

/** 照合の結果1件。 */
data class ArtMatch(
    val templateId: String,
    val hamming: Int,
    val colorDistance: Double?,
)

/**
 * 既知テンプレートの集合から、形状（pHash）と色（HSV）で候補を並べる。
 *
 * 並び順は**ハミング距離が小さい順**、同じなら色距離が小さい順。
 * 「いくつ返すか」は呼び出し側が決める（設計 §6 は上位3件）。
 */
object ArtMatcher {

    /**
     * @param hash 照合したい画像の pHash。
     * @param histogram 照合したい画像の色ヒストグラム（無彩色なら null）。
     * @param maxHits [PerceptualHash.SAME] を超えるものは返さない、という上限。
     *   設計の「ハミング距離 ≤ 8 を同一候補」に対応する。0 以下を渡すと制限しない。
     * @param limit 返す最大件数。
     */
    fun find(
        hash: Long,
        histogram: DoubleArray?,
        templates: List<ArtTemplate>,
        maxHits: Int = PerceptualHash.SAME,
        limit: Int = 3,
    ): List<ArtMatch> {
        if (limit <= 0) return emptyList()
        val matches = ArrayList<ArtMatch>()
        for (template in templates) {
            val hamming = PerceptualHash.hamming(hash, template.hash)
            if (maxHits > 0 && hamming > maxHits) continue
            val colorDistance = if (histogram != null && template.histogram != null) {
                ColorHistogram.distance(histogram, template.histogram)
            } else {
                null
            }
            matches += ArtMatch(template.id, hamming, colorDistance)
        }
        matches.sortWith(
            compareBy<ArtMatch> { it.hamming }
                .thenBy { it.colorDistance ?: Double.MAX_VALUE }
                .thenBy { it.templateId },
        )
        return matches.take(limit)
    }

    /**
     * 1件だけに決めてよいか。[find] の先頭と2番目の差が十分にあり、
     * 先頭の距離が近い（[acceptWithin] 以下）ときだけ返す。
     *
     * 「近い候補が複数ある」＝似た絵が辞書に複数ある、なので決めない。
     * 決められないものは「未登録」として残し、後で人が名付ける（設計 §6）。
     */
    fun acceptSingle(
        matches: List<ArtMatch>,
        acceptWithin: Int = 4,
        minGap: Int = 3,
    ): String? {
        if (matches.isEmpty()) return null
        val first = matches[0]
        if (first.hamming > acceptWithin) return null
        // 「近い候補が複数ある」＝似た絵が辞書に複数ある、なので決めない。
        // 比べるのは**1番目と2番目の差**（2番目の距離そのものではない。
        // 2番目の距離が 6 でも 1番目が 0 なら決めてよい）。
        if (matches.size >= 2 && matches[1].hamming - first.hamming < minGap) return null
        return first.templateId
    }
}
