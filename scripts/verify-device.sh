#!/usr/bin/env bash
# 実機の検証を「画面を出さず、タップせず」に実行する。
#
# 端末のロックを解除しなくても走る。理由は、ここで確かめるのが
# Tesseract の .so と学習データ、行帯の切り出し、文字候補の指定、取り込みの
# 重複判定だけで、Activity も入力イベントも要らないから。
# MediaProjection の同意と新しい画面の取得だけは人間が要る（それは層4）。
#
# 使い方（desktop 上で）:
#   bash scripts/verify-device.sh                 # 置かれている画像で読み取りを検査
#   bash scripts/verify-device.sh /tmp/new.png    # 画像を置いてから検査
#
# DEVICE 環境変数で端末を指定する（既定は無線 adb のアドレス）。
#
# 終了コード: 0 = 全件 OK / 1 = 検査に失敗 / 2 = ビルドかインストールで停止
set -euo pipefail

DEVICE="${DEVICE:-}"
if [[ -z "$DEVICE" ]]; then
  # 既定値に LAN のアドレスを書かない（リポジトリに残さない）。
  # 接続済みの端末が1台だけならそれを使い、複数なら DEVICE を要求する。
  mapfile -t CONNECTED < <(adb devices | awk 'NR>1 && $2=="device" {print $1}')
  if [[ ${#CONNECTED[@]} -eq 0 ]]; then
    echo "✗ device が無い。adb connect するか DEVICE=<addr> を渡す" >&2
    exit 2
  fi
  if [[ ${#CONNECTED[@]} -gt 1 ]]; then
    echo "✗ device が複数ある: ${CONNECTED[*]}。DEVICE=<addr> で指定する" >&2
    exit 2
  fi
  DEVICE="${CONNECTED[0]}"
fi
echo "device=$DEVICE"
ADB=(adb -s "$DEVICE")
PKG=net.st.hatsudesk
RUNNER="$PKG.test/androidx.test.runner.AndroidJUnitRunner"
HAS_IMAGE=0
[[ $# -ge 1 ]] && HAS_IMAGE=1

die() { echo "✗ $*" >&2; exit 2; }

echo "== ビルド =="
# 失敗したときは原因を隠さない。成功したときだけ絞る。
if ! bash scripts/abuild.sh :app:assembleDebug :app:assembleDebugAndroidTest > /tmp/verify-build.log 2>&1; then
  tail -40 /tmp/verify-build.log >&2
  die "ビルドに失敗（全ログ: /tmp/verify-build.log）"
fi
tail -2 /tmp/verify-build.log

APP_APK=app/build/outputs/apk/debug/app-debug.apk
TEST_APK=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
[[ -f "$APP_APK" ]] || die "APK が無い: $APP_APK"
[[ -f "$TEST_APK" ]] || die "テスト APK が無い: $TEST_APK"

echo "== 端末の状態 =="
"${ADB[@]}" shell dumpsys window | grep -m1 isKeyguardShowing || true
echo "(ロック中でもこの検証は走る。画面を触らないため)"

echo "== インストール =="
# --no-streaming を付ける。この端末では streaming の install が返ってこない
# ことがあり、pm install も同じ経路で固まる。
for apk in "$APP_APK" "$TEST_APK"; do
  if ! out=$("${ADB[@]}" install --no-streaming -r -t "$apk" 2>&1); then
    echo "$out" >&2
    die "インストールに失敗: $apk"
  fi
  echo "$out" | tail -1
done

if [[ $HAS_IMAGE -eq 1 ]]; then
  IMAGE="$1"
  echo "== 画像を置く: $IMAGE =="
  "${ADB[@]}" push "$IMAGE" /data/local/tmp/headless.png > /dev/null
  "${ADB[@]}" shell run-as "$PKG" mkdir -p files/captures
  "${ADB[@]}" shell run-as "$PKG" cp /data/local/tmp/headless.png files/captures/headless.png
fi

echo "== 計測（UI なし） =="
"${ADB[@]}" shell run-as "$PKG" rm -f files/headless-report.txt || true
# am instrument は失敗しても終了コード 0 を返すことがあるので、
# 標準出力の文字列で判定する（OK (n tests) / FAILURES!!! / INSTRUMENTATION_FAILED）。
OUT=/tmp/verify-instrument.log
"${ADB[@]}" shell am instrument -w -e class "$PKG.ocr.OcrHeadlessTest" "$RUNNER" 2>&1 | tee "$OUT" | tail -8

echo "== 端末が読んだ中身 =="
REPORT=$("${ADB[@]}" shell run-as "$PKG" cat files/headless-report.txt 2>/dev/null || true)
REPORT_LINES=$(printf '%s\n' "$REPORT" | grep -c '^row rank=' || true)
if [[ -n "${REPORT//[[:space:]]/}" ]]; then
  printf '%s\n' "$REPORT"
else
  echo "(レポートが無い)"
fi

# --- 合否 ---
if grep -qE 'INSTRUMENTATION_FAILED|FAILURES!!!|^FAILED' "$OUT"; then
  echo "✗ instrumentation が失敗した（詳細: $OUT）" >&2
  exit 1
fi
if ! grep -qE '^OK \([0-9]+ tests?\)' "$OUT"; then
  echo "✗ 成功の行（OK (n tests)）が無い。実行されていない可能性（詳細: $OUT）" >&2
  exit 1
fi
TESTS=$(grep -oE '^OK \([0-9]+' "$OUT" | grep -oE '[0-9]+' || echo 0)
if [[ "$TESTS" -lt 3 ]]; then
  echo "✗ 実行されたテストが少なすぎる（$TESTS 件）" >&2
  exit 1
fi
if [[ $HAS_IMAGE -eq 1 ]]; then
  if [[ "$REPORT_LINES" -lt 6 ]]; then
    echo "✗ 画像を渡したのに読み取り結果が $REPORT_LINES 行しかない（スキップの可能性）" >&2
    exit 1
  fi
  echo "✓ OK ($TESTS tests, 読み取り $REPORT_LINES 行)"
else
  echo "✓ OK ($TESTS tests)。画像を渡していないので読み取りはスキップ（$REPORT_LINES 行）"
fi
