package net.st.hatsudesk.capture

/** ボタンを隠す段取りの結果。[concealForCapture] が返す。 */
internal sealed interface ConcealOutcome<out B> {

    /** 隠せた。[geometry] は隠す直前に読んだ実座標・配置世代・画像寸法。 */
    class Hidden<B>(val button: B, val geometry: CaptureGeometry) : ConcealOutcome<B>

    /** 隠すボタンが無い（オーバーレイ未許可）。隠すものが無いので待たない。 */
    data object NoButton : ConcealOutcome<Nothing>

    /** 実 View の位置を読めない。どこを見ればよいか分からないので隠さない。 */
    data object NoGeometry : ConcealOutcome<Nothing>

    /** 矩形が投影画像の外。画素を読めないので隠さない。 */
    data object OutsideImage : ConcealOutcome<Nothing>

    /** 外せなかった。隠れていないボタンが写った1枚を残さないよう、取得しない。 */
    data object NotHidden : ConcealOutcome<Nothing>
}

/**
 * **ボタンの位置を確定してから隠す。その間に何も挟まない。**
 *
 * 2つを別々の呼び出しにすると、間に `withContext(Dispatchers.Default)` のような suspend を
 * 置けてしまう。その間 main はドラッグや回転を処理できるので、確定した矩形と隠したときの
 * 位置がずれる（PR #22 の blocking 指摘）。ここを **suspend しない1つの関数**にしてあるので、
 * 間に切り替えを挟むには呼出側の関数ごと suspend にするしかない。`CaptureController.capture()`
 * が suspend でないことは `CaptureConcealmentTest` で固定している。
 *
 * Android の型を持たないのは、読む順序と「隠せなかったら取得しない」を JVM の単体テストで
 * 固定するため。実際の読み取り・`removeView` は [geometryOf] / [hide] が行う。
 *
 * @param button 取得ボタン。null はオーバーレイ未許可。
 * @param imageWidth 投影フレームの幅。セッション中は一定（[CaptureGeometry] の説明）。
 * @param geometryOf 実 View の座標・配置世代・画像寸法を読む。**必ず [hide] より先**。
 * @param hide その場で隠す。外れたかを返す。
 */
internal fun <B : Any> concealForCapture(
    button: B?,
    imageWidth: Int,
    imageHeight: Int,
    geometryOf: (B) -> CaptureGeometry?,
    hide: (B) -> Boolean,
): ConcealOutcome<B> {
    if (button == null) return ConcealOutcome.NoButton
    val geometry = geometryOf(button) ?: return ConcealOutcome.NoGeometry
    if (!geometry.rect.fitsIn(imageWidth, imageHeight)) return ConcealOutcome.OutsideImage
    if (!hide(button)) return ConcealOutcome.NotHidden
    return ConcealOutcome.Hidden(button, geometry)
}

/** 写し取った後の再確認の結果。[settleCopiedShot] が返す。 */
internal enum class CopySettleOutcome {
    /**
     * 配置が変わっていた（コピーの途中や main へ戻る前の回転・再配置）。
     * Bitmap を捨て、ボタンを戻し、保存しない。
     */
    ROTATED,

    /** 配置のまま。ボタンを戻し、保存へ進んでよい。 */
    CURRENT,
}

/**
 * **写し取った後、戻す直前に配置世代をもう一度確かめる。**
 *
 * `takeShot` の世代確認は `Dispatchers.Default` 上で一度きりなので、その後の
 * `copyToBitmap()` の途中や main へ戻る前に回転が起きても、返却済みの
 * `Shot.Taken` をそのまま保存できてしまう。保存より先にここで確かめ直し、
 * 変わっていれば Bitmap を捨てて中止する（保存しない・成功表示もしない）。
 * ボタンの復帰はどちらの結果でも1回だけ行う。
 *
 * Android の型を持たないのは、読む順序と「回転したら保存しない」を JVM の単体テストで
 * 固定するため。実際の `recycle()`・`show()`・保存は呼び出し側の lambda が行う。
 * [CopyRaceRotationTest] がコピー中の回転を再現し、この判定を通す。
 *
 * @param snapshot 写し取った Bitmap。null（候補なし）でも復帰だけは行う。
 * @param gate 隠した時点の配置を持つ判定器。
 * @param layoutGeneration **コピーの後に読んだ**いまの配置世代。
 * @param recycle Bitmap を捨てる（回転していたときだけ呼ぶ）。
 * @param restore 隠したボタンを戻す（どちらの結果でもちょうど1回呼ぶ）。
 * @param reportRotated 回転のため保存しない旨を人に知らせる（回転時のみ呼ぶ）。
 */
internal fun <B : Any> settleCopiedShot(
    snapshot: B?,
    gate: VerifiedFrameGate,
    layoutGeneration: Long,
    imageWidth: Int,
    imageHeight: Int,
    recycle: (B) -> Unit,
    restore: () -> Unit,
    reportRotated: () -> Unit,
): CopySettleOutcome {
    if (!gate.stillCurrent(layoutGeneration, imageWidth, imageHeight)) {
        if (snapshot != null) recycle(snapshot)
        restore()
        reportRotated()
        return CopySettleOutcome.ROTATED
    }
    restore()
    return CopySettleOutcome.CURRENT
}
