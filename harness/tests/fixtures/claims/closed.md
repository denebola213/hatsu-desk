# 主張: この APK から外部へ画像を送ることは実現できない

## 型
仕様

## 探索した軸

| 軸 | 値の集合 | 閉じている | 試行数 |
| --- | --- | --- | --- |
| AndroidManifest の permission | INTERNET のみ検査（abuild.sh が機械検査） | はい | 3 |
| 使える通信 API | java.net / OkHttp / WebView（依存追加は禁止） | はい | 3 |
| リポジトリ内の既存呼び出し | `rg -n 'HttpURLConnection|OkHttp|WebView'` の全ヒット | はい | 3 |

`INTERNET` を宣言しない限り、どの API も実行時に SecurityException になる。
この3つは列挙可能で、閉じている。

## 未探索の軸

- なし

## 反証実験

`INTERNET` を宣言した APK をビルドし、`scripts/abuild.sh` の検査が
落とさなければ、この主張は否定される（実際には落ちる）。

## 判定
不可能
