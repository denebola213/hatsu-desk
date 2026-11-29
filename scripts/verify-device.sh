#!/usr/bin/env bash
# 実機の検証を「画面を出さず、タップせず」に実行する。
#
# 端末のロックを解除しなくても走る。理由は、ここで確かめるのが
# Tesseract の .so と学習データ、行帯の切り出し、取り込みの重複判定だけで、
# Activity も入力イベントも要らないから。MediaProjection の同意と
# 新しい画面の取得だけは人間が要る（それは別の手順）。
#
# 使い方（desktop 上で）:
#   bash scripts/verify-device.sh                 # 置かれている画像で読み取りを検査
#   bash scripts/verify-device.sh /tmp/new.png    # 画像を置いてから検査
#
# DEVICE 環境変数で端末を指定する（既定は無線 adb のアドレス）。
set -euo pipefail

DEVICE="${DEVICE:-192.168.20.223:34675}"
ADB=(adb -s "$DEVICE")
PKG=net.st.hatsudesk
RUNNER="$PKG.test/androidx.test.runner.AndroidJUnitRunner"

echo "== ビルド =="
bash scripts/abuild.sh :app:assembleDebug :app:assembleDebugAndroidTest 2>&1 | tail -3

APP_APK=app/build/outputs/apk/debug/app-debug.apk
TEST_APK=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk

echo "== 端末の状態 =="
"${ADB[@]}" shell dumpsys window | grep -m1 isKeyguardShowing || true
echo "(ロック中でもこの検証は走る。画面を触らないため)"

echo "== インストール =="
# --no-streaming を付ける。この端末では streaming の install が返ってこない
# ことがあり、pm install も同じ経路で固まる。
"${ADB[@]}" install --no-streaming -r "$APP_APK" | tail -1
"${ADB[@]}" install --no-streaming -r -t "$TEST_APK" | tail -1

if [[ $# -ge 1 ]]; then
  IMAGE="$1"
  echo "== 画像を置く: $IMAGE =="
  "${ADB[@]}" push "$IMAGE" /data/local/tmp/headless.png >/dev/null
  "${ADB[@]}" shell run-as "$PKG" mkdir -p files/captures
  "${ADB[@]}" shell run-as "$PKG" cp /data/local/tmp/headless.png files/captures/headless.png
fi

echo "== 計測（UI なし） =="
"${ADB[@]}" shell run-as "$PKG" rm -f files/headless-report.txt || true
"${ADB[@]}" shell am instrument -w -e class "$PKG.ocr.OcrHeadlessTest" "$RUNNER" | tail -6

echo "== 端末が読んだ中身 =="
"${ADB[@]}" shell run-as "$PKG" cat files/headless-report.txt || echo "(レポートが無い = 画像が置かれていない)"
