#!/usr/bin/env python3
"""層2: 画素 → 文字。ビルドコンテナの中で回す（端末を要さない）。

アプリと同じ行帯で画像を切り、アプリと同じ学習データ（`jpn.traineddata`）と
同じ文字候補で tesseract に読ませる。CLI の engine はアプリの Tesseract4Android と
同一バイナリではないので、**同じ学習データでの近似**である（ADR 0015）。

`--detect` を付けると、アプリと同じ2段（細い帯を1回 OCR → 単語ボックス →
格子当て）で行帯を決めてから読む。`RowBandFinder.find`（`:core`）の移植で、
同じ入力なら同じ帯を返すことを `--parity` の自己検査で固定している。

使い方:
    scripts/verify-image-ocr.py --fixtures /fixtures
    scripts/verify-image-ocr.py --fixtures /fixtures --detect
    scripts/verify-image-ocr.py --fixtures /fixtures --detect --synthetic

フィクスチャの形（リポジトリには置かない。ゲーム画像を再配布しないため）:

    <name>.png       読み取るキャプチャ
    <name>.expected  期待する評価点。1行1件、上から順。無ければ読んだ値を表示するだけ
"""
import argparse
import json
import math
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
REFERENCE_WIDTH = 1080.0
REFERENCE_HEIGHT = 2410.0
REFERENCE_PITCH = 216.0

# TesseractOcr.DETECT_MARGIN
DETECT_MARGIN = 0.03

# RowBandFinder と同じ定数
PAD_X = 0.25
PAD_TOP = 0.18
PAD_BOTTOM = 0.13
LATTICE_TOLERANCE = 1.0 / 6.0
MIN_MATCHED_ROWS = 3


def default_bands():
    return [
        {"x": DEFAULT_X, "y": t / REFERENCE_HEIGHT, "width": DEFAULT_WIDTH, "height": DEFAULT_HEIGHT}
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


# ---------------------------------------------------------------------------
# RowBandFinder（:core）の移植。ロジックを変えるときは Kotlin と同時に変え、
# `--parity` の自己検査が通ることを確かめる。
# ---------------------------------------------------------------------------

_CIRCLED = {chr(0x2460 + i): str(i + 1) for i in range(20)}


def fullwidth_to_half(text):
    out = []
    for c in text:
        if "０" <= c <= "９":
            out.append(chr(ord("0") + ord(c) - ord("０")))
        elif "Ａ" <= c <= "Ｚ":
            out.append(chr(ord("A") + ord(c) - ord("Ａ")))
        elif c == "，":
            out.append(",")
        elif c == "．":
            out.append(".")
        elif c == "　":
            out.append(" ")
        else:
            out.append(c)
    return "".join(out)


def parse_eval_point(text):
    """RankingOcr.parseEvalPoint の移植（5桁だけ受理、6桁は不明として捨てる）。"""
    norm = "".join(_CIRCLED.get(c, c) for c in fullwidth_to_half(text))
    anchor = re.search(r"([\d\s.,、]*\d)\s*/?\s*(?:[pP]\s*){0,2}[tTrRiImMpP]\b", norm)
    if not anchor:
        return None
    found = "".join(ch for ch in anchor.group(1) if ch.isdigit())
    if len(found) != 5:
        return None
    return int(found)


def rint(value):
    """Kotlin の roundToInt（0.5 は +∞ 方向）。Python の round は銀行丸めなので使わない。"""
    return math.floor(value + 0.5)


def median(values):
    ordered = sorted(values)
    return ordered[len(ordered) // 2]


def _overlap_ratio(line, word):
    top = max(min(w["top"] for w in line), word["top"])
    bottom = min(max(w["bottom"] for w in line), word["bottom"])
    overlap = bottom - top
    if overlap <= 0:
        return 0.0
    shortest = max(1, min(min(w["bottom"] - w["top"] for w in line), word["bottom"] - word["top"]))
    return overlap / shortest


def group_lines(words):
    kept = [
        w
        for w in words
        if w["text"].strip() and w["bottom"] > w["top"] and w["right"] > w["left"]
    ]
    kept.sort(key=lambda w: (w["top"], w["left"]))
    groups = []
    for word in kept:
        if groups and _overlap_ratio(groups[-1], word) >= 0.5:
            groups[-1].append(word)
        else:
            groups.append([word])
    lines = []
    for group in groups:
        lines.append(
            {
                "top": min(w["top"] for w in group),
                "bottom": max(w["bottom"] for w in group),
                "left": min(w["left"] for w in group),
                "right": max(w["right"] for w in group),
                "height": max(w["bottom"] for w in group) - min(w["top"] for w in group),
                "text": " ".join(w["text"] for w in sorted(group, key=lambda w: w["left"])),
            }
        )
    return lines


def find_bands(words, image_width, image_height, hint):
    """RowBandFinder.find の移植。当たらなければ None。"""
    if image_width <= 0 or image_height <= 0:
        return None
    pitch_hint = hint["pitch"]
    row_height = hint["rowHeight"]
    row_count = hint["rowCount"]
    if pitch_hint <= 0 or row_height <= 0 or row_count <= 0:
        return None

    candidates = []
    for line in group_lines(words):
        value = parse_eval_point(line["text"])
        if value is None:
            continue
        if line["height"] < row_height * 0.3 or line["height"] > row_height * 1.2:
            continue
        candidates.append(dict(line, value=value))
    candidates.sort(key=lambda c: c["top"])
    if len(candidates) < MIN_MATCHED_ROWS:
        return None

    tolerance = max(2.0, pitch_hint * LATTICE_TOLERANCE)
    best = None
    for anchor in candidates:
        picked = {}
        for candidate in candidates:
            k = rint((candidate["top"] - anchor["top"]) / pitch_hint)
            target = anchor["top"] + k * pitch_hint
            if abs(candidate["top"] - target) > tolerance:
                continue
            existing = picked.get(k)
            if existing is None or abs(candidate["top"] - target) < abs(existing["top"] - target):
                picked[k] = candidate
        if len(picked) < MIN_MATCHED_ROWS:
            continue
        if best is None or len(picked) > len(best):
            best = picked
    if best is None:
        return None

    ks = sorted(best)
    tops = [best[k]["top"] for k in ks]
    k_mean = sum(ks) / len(ks)
    t_mean = sum(tops) / len(tops)
    num = sum((k - k_mean) * (t - t_mean) for k, t in zip(ks, tops))
    den = sum((k - k_mean) ** 2 for k in ks)
    if den <= 0:
        return None
    pitch = num / den
    if pitch < pitch_hint * 0.6 or pitch > pitch_hint * 1.6:
        return None

    ordered = [best[k] for k in ks]
    for upper, lower in zip(ordered, ordered[1:]):
        if lower["value"] > upper["value"]:
            return None

    glyph_height = median([line["height"] for line in ordered])
    if glyph_height < row_height * 0.3 or glyph_height > row_height * 1.2:
        return None

    pad_x = max(1, rint(glyph_height * PAD_X))
    pad_top = max(1, rint(glyph_height * PAD_TOP))
    pad_bottom = max(1, rint(glyph_height * PAD_BOTTOM))
    left = min(line["left"] for line in ordered) - pad_x
    right = max(line["right"] for line in ordered) + pad_x
    band_height = max(1, glyph_height + pad_top + pad_bottom)

    first_k = ks[0]
    pitch_int = max(1, rint(pitch))
    reference_top = best[first_k]["top"]

    rows = []
    for index in range(row_count):
        k = first_k + index
        glyph_top = best[k]["top"] if k in best else reference_top + index * pitch_int
        x0 = min(max(left, 0), image_width - 1)
        x1 = min(max(right, x0 + 1), image_width)
        y0 = min(max(glyph_top - pad_top, 0), image_height - 1)
        y1 = min(max(y0 + band_height, y0 + 1), image_height)
        rows.append((x0, y0, x1 - x0, y1 - y0))
    return {
        "rows": rows,
        "pitch": rint(pitch),
        "matchedRows": len(ordered),
        "values": [line["value"] for line in ordered],
    }


def band_hint(bands, image_width):
    """OcrRegions.bandHintFor の移植。幅の比でピッチと高さを拡大する。"""
    scale = image_width / REFERENCE_WIDTH
    row_height = bands[0]["height"] * REFERENCE_HEIGHT * scale
    if len(bands) >= 2:
        pitch = (bands[1]["y"] - bands[0]["y"]) * REFERENCE_HEIGHT * scale
    else:
        pitch = REFERENCE_PITCH * scale
    return {
        "rowHeight": max(1, rint(row_height)),
        "pitch": max(1, rint(pitch)),
        "rowCount": max(1, len(bands)),
    }


def strip_words(image, tesseract, tessdata, bands):
    """評価点の列を細く切って PSM 6 で1回読み、単語の箱を返す（TesseractOcr.collectWords）。"""
    w, h = image.size
    first = bands[0]
    left = min(max(int((first["x"] - DETECT_MARGIN) * w), 0), w - 1)
    right = min(max(int((first["x"] + first["width"] + DETECT_MARGIN) * w), left + 1), w)
    if right - left < 8 or h < 8:
        return []
    with tempfile.NamedTemporaryFile(suffix=".png") as tmp:
        image.crop((left, 0, right, h)).save(tmp.name, format="PNG")
        cmd = [tesseract, tmp.name, "-", "--psm", "6", "-l", "jpn"]
        if tessdata:
            cmd += ["--tessdata-dir", tessdata]
        cmd += [
            "-c",
            f"tessedit_char_whitelist={EVAL_POINT_CHARS}",
            "-c",
            "tessedit_create_tsv=1",
        ]
        out = subprocess.run(cmd, capture_output=True, text=True, timeout=120)
    if out.returncode != 0:
        raise RuntimeError(f"tesseract（帯の検出）が落ちた: {out.stderr.strip()[:200]}")
    words = []
    for line in out.stdout.splitlines()[1:]:
        columns = line.split("\t")
        if len(columns) < 12 or columns[0] != "5":
            continue
        text = columns[11].strip()
        if not text:
            continue
        x, y = int(columns[6]), int(columns[7])
        width, height = int(columns[8]), int(columns[9])
        words.append(
            {
                "text": text,
                "left": x + left,
                "top": y,
                "right": x + left + width,
                "bottom": y + height,
            }
        )
    return words


def detect_bands(image, tesseract, tessdata, bands):
    """検出できたら (比率の行帯, 情報)、できなければ (None, 情報)。"""
    words = strip_words(image, tesseract, tessdata, bands)
    hint = band_hint(bands, image.size[0])
    info = {"words": words, "hint": hint, "found": None}
    found = find_bands(words, image.size[0], image.size[1], hint)
    if not found:
        return None, info
    info["found"] = found
    w, h = image.size
    # アプリと同じく比率にしてから戻す（丸めの経路を合わせる）
    fractional = [
        {"x": x / w, "y": y / h, "width": width / w, "height": height / h}
        for (x, y, width, height) in found["rows"]
    ]
    return fractional, info


def check_parity(path):
    """Kotlin と Python の移植が同じ帯を出すことの自己検査。"""
    if not path.is_file():
        print(f"NG: 移植の検査ファイルが無い: {path}", file=sys.stderr)
        return False
    data = json.loads(path.read_text(encoding="utf-8"))
    found = find_bands(data["words"], data["imageWidth"], data["imageHeight"], data["hint"])
    if not found:
        print("NG: parity — 検出できなかった", file=sys.stderr)
        return False
    got = [list(row) for row in found["rows"]]
    want = [[r["x"], r["y"], r["width"], r["height"]] for r in data["expected"]]
    if got != want:
        print(f"NG: parity — Kotlin と違う帯\n  期待 {want}\n  移植 {got}", file=sys.stderr)
        return False
    print(f"== 移植の parity: OK（{len(want)}行）==")
    return True


def synthetic_variants(png):
    """実画像から「画面の縦横比だけが違う」画像を作る（ゲーム画像は増やさない）。

    上を 70px 切る = 縦が短い端末。行は 70px 上へずれるが、画素はそのまま。
    下に 100px 足す = 縦が長い端末。行は動かない。
    全体を 1080×2340 に縮める = ピッチが 216 → 210 に変わる。
    """
    source = Image.open(png).convert("RGB")
    w, h = source.size
    variants = []
    if h > 300:
        variants.append((source.crop((0, 70, w, h)), "crop-top70"))
    taller = Image.new("RGB", (w, h + 100))
    taller.paste(source, (0, 0))
    variants.append((taller, "pad-bottom100"))
    squashed = source.resize((w, int(h * 2340 / 2410)), Image.LANCZOS)
    variants.append((squashed, "squash-1080x2340"))
    return variants


def read_expected(png):
    path = Path(png).with_suffix(".expected")
    if not path.is_file():
        return None
    return [l.strip() for l in path.read_text(encoding="utf-8").splitlines() if l.strip()]


def check_image(png, bands, args, label, expected=None, force_detect=False):
    """1枚を読む。(合否, 検出結果 or None) を返す。.expected が無ければ表示だけ。"""
    with Image.open(png) as source:
        image = source.convert("RGB")
    w, h = image.size

    used = bands
    detected = None
    if args.detect or force_detect:
        used, info = detect_bands(image, args.tesseract, args.tessdata, bands)
        if used:
            detected = info["found"]
            print(
                f"  行帯: 自動検出 {len(detected['rows'])}行"
                f"（読めた {detected['matchedRows']}行・ピッチ {detected['pitch']}・語 {len(info['words'])}）",
            )
        else:
            print(f"  行帯: 自動検出できず（regions.json の値で読む・語 {len(info['words'])}）")

    read = []
    for band in used:
        rect = to_pixel_rect(band, w, h)
        if not rect:
            read.append("")
            continue
        read.append(read_row(image, rect, args.tesseract, args.tessdata))

    print(f"== {label} ({w}x{h}) ==")
    if expected is None:
        expected = read_expected(png)
    if expected is None:
        for i, text in enumerate(read):
            print(f"  row{i + 1}: {text!r} -> {digits(text) or '-'}")
        print("  （.expected が無いので合否なし）")
        image.close()
        return True, detected

    ok = True
    for i, want in enumerate(expected):
        got = digits(read[i]) if i < len(read) else ""
        want_digits = digits(want)
        if got != want_digits:
            ok = False
            print(f"  NG row{i + 1}: 期待 {want_digits} / 読んだ {got or '-'} ({read[i]!r})")
        else:
            print(f"  ok row{i + 1}: {got}")
    image.close()
    return ok, detected


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--fixtures", required=True)
    ap.add_argument("--regions", default="")
    ap.add_argument("--tessdata", default="")
    ap.add_argument("--tesseract", default="tesseract")
    ap.add_argument("--detect", action="store_true", help="アプリと同じ自動検出で行帯を決める")
    ap.add_argument("--synthetic", action="store_true", help="縦横比の違う画像を作って同じ検査をする")
    ap.add_argument(
        "--parity",
        default=str(Path(__file__).resolve().parents[1] / "core/src/test/resources/rowband-parity.json"),
        help="Kotlin と Python の移植の一致を検査する JSON",
    )
    args = ap.parse_args()

    if not check_parity(Path(args.parity)):
        return 1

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
        ok, _ = check_image(png, bands, args, png.name)
        if not ok:
            failed += 1

    if args.synthetic:
        # 実画像から作る。「別の解像度でも読めるか」を、実画素のまま確かめる。
        source = images[0]
        expected = read_expected(source)
        with tempfile.TemporaryDirectory() as tmp:
            for image, name in synthetic_variants(source):
                path = Path(tmp) / f"{name}.png"
                image.save(path, format="PNG")
                # 合成画像は必ず自動検出で読む。検出が効かなければ不合格にする。
                ok, detected = check_image(path, bands, args, name, expected=expected, force_detect=True)
                if ok and detected is None:
                    print(f"  NG: {name} で自動検出が効いていない", file=sys.stderr)
                    ok = False
                if not ok:
                    failed += 1
                image.close()

    if failed:
        print(f"== 層2: {failed} 枚が不一致 ==", file=sys.stderr)
        return 1
    print("== 層2: OK ==")
    return 0


if __name__ == "__main__":
    sys.exit(main())
