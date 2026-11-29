#!/usr/bin/env python3
"""層2: 画素 → 文字。ビルドコンテナの中で回す（端末を要さない）。

アプリと同じ行帯で画像を切り、アプリと同じ学習データ（`jpn.traineddata`）と
同じ文字候補で tesseract に読ませる。CLI の engine はアプリの Tesseract4Android と
同一バイナリではないので、**同じ学習データでの近似**である（ADR 0015）。

使い方:
    scripts/verify-image-ocr.py --fixtures /fixtures
    scripts/verify-image-ocr.py --fixtures /fixtures --regions /tmp/regions.json

フィクスチャの形（リポジトリには置かない。ゲーム画像を再配布しないため）:

    <name>.png       読み取るキャプチャ
    <name>.expected  期待する評価点。1行1件、上から順。無ければ読んだ値を表示するだけ
"""
import argparse
import json
import re
import subprocess
import sys
import tempfile
from pathlib import Path

from PIL import Image

# TesseractOcr.EVAL_POINT_CHARS と同じ。ずらすと層2の意味が変わる。
EVAL_POINT_CHARS = "①②③④⑤⑥⑦⑧⑨⓪⑩⑪⑫⑬⑭⑮⑯⑰⑱⑲⑳0123456789,Ppt:"

# OcrRegions.defaultTemplate() と同じ値。1080x2410 の実キャプチャで測ったもの。
# ここを変えるときは Kotlin 側も同時に変える（片方だけ動かすと層2が別の帯を読む）。
DEFAULT_X = 548.0 / 1080
DEFAULT_WIDTH = 264.0 / 1080
DEFAULT_HEIGHT = 62.0 / 2410
DEFAULT_TOPS = (1153, 1375, 1591, 1807, 2022, 2238)
DEFAULT_REF_H = 2410.0


def default_bands():
    return [
        {"x": DEFAULT_X, "y": t / DEFAULT_REF_H, "width": DEFAULT_WIDTH, "height": DEFAULT_HEIGHT}
        for t in DEFAULT_TOPS
    ]


def to_pixel_rect(band, w, h):
    """OcrRegions.toPixelRect と同じ切り方（画像の外は中に収め、最低 1px）。"""
    if w <= 0 or h <= 0:
        return None
    x = min(max(int(band["x"] * w), 0), w - 1)
    y = min(max(int(band["y"] * h), 0), h - 1)
    right = min(max(int((band["x"] + band["width"]) * w), x + 1), w)
    bottom = min(max(int((band["y"] + band["height"]) * h), y + 1), h)
    return x, y, right - x, bottom - y


def read_row(image, rect, tesseract, tessdata):
    """等倍で切り、1行として読む（RowCropper.UPSCALE = 1 / PSM_SINGLE_LINE）。"""
    crop = image.crop((rect[0], rect[1], rect[0] + rect[2], rect[1] + rect[3]))
    with tempfile.NamedTemporaryFile(suffix=".png") as tmp:
        crop.save(tmp.name, format="PNG")
        cmd = [tesseract, tmp.name, "-", "--psm", "7", "-l", "jpn"]
        if tessdata:
            cmd += ["--tessdata-dir", tessdata]
        cmd += ["-c", f"tessedit_char_whitelist={EVAL_POINT_CHARS}"]
        out = subprocess.run(cmd, capture_output=True, text=True, timeout=60)
    if out.returncode != 0:
        raise RuntimeError(f"tesseract が落ちた: {out.stderr.strip()[:200]}")
    return out.stdout.strip()


def digits(text):
    """読んだ文字列から数字だけを取り出す（評価点は 26,547 のような整数）。"""
    return "".join(re.findall(r"\d", text))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--fixtures", required=True)
    ap.add_argument("--regions", default="")
    ap.add_argument("--tessdata", default="")
    ap.add_argument("--tesseract", default="tesseract")
    args = ap.parse_args()

    fixtures = Path(args.fixtures)
    if not fixtures.is_dir():
        print(f"NG: フィクスチャのディレクトリが無い: {fixtures}", file=sys.stderr)
        return 2

    if args.regions:
        bands = json.loads(Path(args.regions).read_text(encoding="utf-8"))["rows"]
    else:
        bands = default_bands()

    images = []
    try:
        images = sorted(p for p in fixtures.iterdir() if p.suffix.lower() == ".png")
    except PermissionError as error:
        # 空に見えるのと読めないのは別。SELinux のラベル不足（:z 忘れ）はここで落ちる。
        print(f"NG: フィクスチャを読めない: {fixtures} ({error})", file=sys.stderr)
        return 2
    if not images:
        print(f"== 層2: 画像が無いのでスキップ（{fixtures}）==")
        return 0

    failed = 0
    for png in images:
        with Image.open(png) as image:
            image = image.convert("RGB")
            w, h = image.size
            read = []
            for band in bands:
                rect = to_pixel_rect(band, w, h)
                if not rect:
                    read.append("")
                    continue
                read.append(read_row(image, rect, args.tesseract, args.tessdata))

        expected_file = png.with_suffix(".expected")
        print(f"== {png.name} ({w}x{h}) ==")
        if not expected_file.is_file():
            for i, text in enumerate(read):
                print(f"  row{i + 1}: {text!r} -> {digits(text) or '-'}")
            print("  （.expected が無いので合否なし）")
            continue

        expected = [l.strip() for l in expected_file.read_text(encoding="utf-8").splitlines() if l.strip()]
        ok = True
        for i, want in enumerate(expected):
            got = digits(read[i]) if i < len(read) else ""
            want_digits = digits(want)
            if got != want_digits:
                ok = False
                print(f"  NG row{i + 1}: 期待 {want_digits} / 読んだ {got or '-'} ({read[i]!r})")
            else:
                print(f"  ok row{i + 1}: {got}")
        if not ok:
            failed += 1

    if failed:
        print(f"== 層2: {failed} 枚が不一致 ==", file=sys.stderr)
        return 1
    print("== 層2: OK ==")
    return 0


if __name__ == "__main__":
    sys.exit(main())
