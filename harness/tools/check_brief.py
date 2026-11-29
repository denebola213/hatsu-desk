#!/usr/bin/env python3
"""子エージェントに渡す指示の型を検査する。

なぜ要るか:
    役割分担を回すと、指示の抜けが事故になった。実際に起きたこと:
      - レビュー担当が「自分が唯一の担当で、並列に誰も走っていない」ことを
        知らされず、同じコミットに承認が重なった（PR #60）
      - 実装担当がリーダーの裁定（レンタル札は ROI の外）を自分の判断で
        曲げたが、その裁定が指示に入っていなかった
      - 受入条件を「満たした」と書いたが、実行されていない分岐があった
    どれも「渡す文字列に何が入っていなかったか」で決まる。だから
    委譲の直前に、文字列そのものを機械的に見る。

使い方:
    python3 harness/tools/check_brief.py <役割> <briefファイル>
    役割: lead | design | implement | review
    終了コード 0 = 渡してよい / 1 = 足りない（何が足りないかを stderr に出す）

検査する項目（役割ごと）:
    共通   : リポジトリの絶対パス / 対象 Issue か PR の番号 / 触ってはいけないもの /
             完了時に返すもの / 質問できない前提で止まる指示
    design : 実測を推測で埋めない指示 / 未観測を未観測と書く指示
    implement: 受入条件の全文 / 検証コマンド / リーダーの裁定（あれば）
    review : 「レビュー担当はあなた1人」/ マージしない指示 /
             受入条件を1つずつ判定する指示 / 自分の検証を回す指示
"""
import re
import sys

COMMON = [
    (r"/[\w./-]+/hatsu-desk|/workspace/apps/hatsu-desk", "リポジトリの絶対パス"),
    (r"#\d+", "対象の Issue か PR の番号"),
    (r"触ってはいけない|触らない|変更しない|禁止", "触ってはいけないもの"),
    (r"返すもの|返却|報告に含める", "完了時に返すもの"),
    (r"質問はできない|質問できない|止まって報告", "質問できない前提で止まる指示"),
]

BY_ROLE = {
    "lead": [],
    "design": [
        (r"推測(で|する)|測って|実測", "実測を推測で埋めない指示"),
        (r"未観測|未確定|未測定", "未観測を未観測と書く指示"),
    ],
    "implement": [
        (r"受入条件", "受入条件の全文"),
        (r"scripts/abuild\.sh|verify-emulator\.sh", "検証コマンド"),
    ],
    "review": [
        (r"レビュー担当はあなた1人|あなた1人|唯一のレビュー", "レビュー担当は1人であることの明示"),
        (r"マージ(は|を)?しない|マージしない", "マージしない指示"),
        (r"受入条件を1つずつ|1つずつ判定", "受入条件を1つずつ判定する指示"),
        (r"自分で.*(実行|回して|確かめ)|自走|検証.*回す", "自分の検証を回す指示"),
    ],
}


def main() -> int:
    if len(sys.argv) < 3:
        print("使い方: check_brief.py <lead|design|implement|review> <briefファイル>", file=sys.stderr)
        return 2
    role, path = sys.argv[1], sys.argv[2]
    if role not in BY_ROLE:
        print(f"知らない役割: {role}", file=sys.stderr)
        return 2
    text = open(path, encoding="utf-8").read()
    missing = [name for pat, name in COMMON + BY_ROLE[role]
               if not re.search(pat, text)]
    if missing:
        print(f"渡せません: {role} の指示に次が足りない", file=sys.stderr)
        for m in missing:
            print("  - " + m, file=sys.stderr)
        return 1
    print(f"ok: {role} の指示（{len(text)} 文字）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
