#!/bin/bash
# 層3e: エミュレータを起動し、instrumentation を回す（ADR 0016）。
#
# コンテナの中で走る。外からは scripts/verify-emulator.sh が呼ぶ。
#   API=37.0 / API=26 で系を選ぶ。APK は /work に置かれている前提。
#
# 終了コード: 0 = 全件 OK / 1 = 検査に失敗 / 2 = 起動・導入で停止
set -euo pipefail

API="${API:-37.0}"
WORK="${WORK:-/work}"
PKG="${PKG:-net.st.hatsudesk}"
RUNNER="$PKG.test/androidx.test.runner.AndroidJUnitRunner"
TIMEOUT_BOOT="${TIMEOUT_BOOT:-180}"

case "$API" in
  37.0) IMAGE="system-images;android-37.0;aosp_atd;x86_64" ;;
  26)   IMAGE="system-images;android-26;default;x86_64" ;;
  *)    echo "未知の API: $API（37.0 か 26）" >&2; exit 2 ;;
esac

APP_APK="$WORK/app-debug.apk"
TEST_APK="$WORK/app-debug-androidTest.apk"
[[ -f "$APP_APK" ]] || { echo "APK が無い: $APP_APK" >&2; exit 2; }
[[ -f "$TEST_APK" ]] || { echo "テスト APK が無い: $TEST_APK" >&2; exit 2; }
[[ -w /dev/kvm ]] || { echo "/dev/kvm が無い。--device /dev/kvm を渡す" >&2; exit 2; }

export ANDROID_AVD_HOME=/root/.android/avd
mkdir -p "$ANDROID_AVD_HOME"
AVD="hatsu-api$API"
if [[ ! -d "$ANDROID_AVD_HOME/$AVD.avd" ]]; then
  echo no | avdmanager create avd -n "$AVD" -k "$IMAGE" -d pixel_6 > /dev/null
fi

# swiftshader_indirect はこの構成でセグフォルトした（実測）。-gpu off で回す。
# -no-snapshot は毎回まっさらな端末から始めるため（前回の状態で緑になる事故を消す）。
echo "== エミュレータ起動: API $API"
adb start-server > /dev/null 2>&1
emulator -avd "$AVD" -no-window -no-audio -no-boot-anim -no-snapshot \
  -gpu off -accel on > /tmp/emulator.log 2>&1 &
START=$(date +%s)
adb wait-for-device || { tail -20 /tmp/emulator.log >&2; exit 2; }
echo "  接続: $(( $(date +%s) - START ))s"
BOOTED=0
for _ in $(seq 1 "$TIMEOUT_BOOT"); do
  if [[ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == "1" ]]; then
    BOOTED=1; break
  fi
  sleep 1
done
if [[ "$BOOTED" -ne 1 ]]; then
  echo "起動が $TIMEOUT_BOOT 秒以内に終わらない" >&2
  tail -20 /tmp/emulator.log >&2
  exit 2
fi
echo "  起動完了: $(( $(date +%s) - START ))s (sdk=$(adb shell getprop ro.build.version.sdk | tr -d '\r'), abi=$(adb shell getprop ro.product.cpu.abi | tr -d '\r'))"

# 導入は push + pm install にする。エミュレータで `adb install` が返らない事例は
# 実機で踏んでいるので、同じ経路に揃えておく（verify-device.sh と同じ）。
install_apk() {
  local apk=$1 remote=$2 out
  adb push "$apk" "/data/local/tmp/$remote" > /dev/null
  out=$(adb shell pm install -r -t "/data/local/tmp/$remote" 2>&1)
  [[ "$out" == *Success* ]] || { echo "導入に失敗: $apk（$out）" >&2; exit 2; }
  echo "  $apk: Success"
}
echo "== 導入"
install_apk "$APP_APK" app.apk
install_apk "$TEST_APK" test.apk

# 実画像は必須。無いまま instrumentation だけ緑にすると、読み取りの経路が
# 確かめられないまま通ってしまう（ADR 0016）。
[[ -f "$WORK/headless.png" ]] || { echo "実画像が無い: $WORK/headless.png（必須）" >&2; exit 2; }
echo "== 画像を置く"
adb shell run-as "$PKG" mkdir -p files/captures
# /work の .png はすべて端末へ入れる（画面A の headless.png、画面B の ranking-detail.png）。
# /work/screens の .png（画面ごとの実画像）も同じ名前で入れる。
# テスト側は名前で参照し、無ければ assumeTrue でスキップする。
for img in "$WORK"/*.png "$WORK"/screens/*.png; do
  [[ -f "$img" ]] || continue
  name=$(basename "$img")
  adb push "$img" "/data/local/tmp/$name" > /dev/null
  adb shell run-as "$PKG" cp "/data/local/tmp/$name" "files/captures/$name"
  echo "  $name"
done

echo "== 計測（UI なし）"
adb shell run-as "$PKG" rm -f files/headless-report.txt files/deck-report.txt files/rankingA-report.txt files/detail-report.txt files/ingest-report.txt || true
OUT=/tmp/verify-instrument.log
# am instrument は失敗しても終了コード 0 のことがある。標準出力の文字列で判定する。
adb shell am instrument -w -e class "$PKG.ocr.OcrHeadlessTest,$PKG.ocr.ScreenBTest,$PKG.ocr.ScreenBDeckTest,$PKG.ocr.CardDetailTest,$PKG.ocr.CardIngestRoundTripTest" "$RUNNER" 2>&1 | tee "$OUT" | tail -6

REPORT=$(adb shell run-as "$PKG" cat files/headless-report.txt 2>/dev/null || true)
ROWS=$(printf '%s\n' "$REPORT" | grep -c '^row rank=' || true)
[[ -n "$REPORT" ]] && printf '%s\n' "$REPORT" | head -12
DECK=$(adb shell run-as "$PKG" cat files/deck-report.txt 2>/dev/null || true)
[[ -n "$DECK" ]] && printf '%s\n' "$DECK"
RANKA=$(adb shell run-as "$PKG" cat files/rankingA-report.txt 2>/dev/null || true)
[[ -n "$RANKA" ]] && printf '%s\n' "$RANKA"
DETAIL=$(adb shell run-as "$PKG" cat files/detail-report.txt 2>/dev/null || true)
[[ -n "$DETAIL" ]] && printf '%s\n' "$DETAIL"
INGEST=$(adb shell run-as "$PKG" cat files/ingest-report.txt 2>/dev/null || true)
[[ -n "$INGEST" ]] && printf '%s\n' "$INGEST"

if grep -qE 'INSTRUMENTATION_FAILED|FAILURES!!!|^FAILED' "$OUT"; then
  # 失敗の理由は tail で切られて消える。落ちたテスト名と例外の頭だけを出す
  # （コンテナは --rm で消えるので、ここで出さないと外から読めない）。
  echo "--- 失敗したテスト ---" >&2
  grep -E '^[0-9]+\) |^java\.|^net\.st\.' -A2 "$OUT" | head -24 >&2
  echo "✗ instrumentation が失敗した（詳細: $OUT）" >&2; exit 1
fi
SEEN=$(grep -oE '^OK \([0-9]+ tests?\)' "$OUT" | grep -oE '[0-9]+' || true)
if [[ -z "$SEEN" ]]; then
  echo "✗ 成功の行（OK (n tests)）が無い。実行されていない（詳細: $OUT）" >&2; exit 1
fi
if [[ "$ROWS" -lt 6 ]]; then
  echo "✗ 実画像を渡したのに読み取りが $ROWS 行しかない" >&2; exit 1
fi
echo "✓ OK ($SEEN tests, 読み取り $ROWS 行, API $API)"
