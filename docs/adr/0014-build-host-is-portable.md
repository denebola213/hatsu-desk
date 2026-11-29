# 0014 ビルドホストは特定のマシンに固定しない（既定 fcos）

- 状態: 採用
- 日付: 2026-11-29
- 置換: 0005 のうち「ホストを特定の1台とする」部分を置換（入れ子不可・`--rm`・イメージをリポジトリに置く決定は維持）

## 文脈

0005 はビルドを「SSH で届くビルドホスト」に置いたが、実際には作業用の1台を指していた。そのマシンは常時稼働を前提にしておらず、落ちている間はビルドもテストも止まる。単一障害点を「SDK を複数箇所に置くより良い」と受け入れていたが、置き場所を1つに保ったままホストを替えられるなら、受け入れる理由が無い。

常時稼働のホストとして fcos を実測した（2026-11-29）:

| 項目 | 実測値 |
| --- | --- |
| podman | 6.1.3（rootless、overlay、GraphRoot は `~/.local/share/containers/storage`） |
| `/dev/fuse` | あり |
| CPU / RAM | 16 コア / 31GB（空き 21GB） |
| `/var` | 953GB 中 801GB 空き |
| `/dev/kvm` | あり |
| rsync / zstd | あり（同期に追加インストールが要らない） |
| `podman.socket` | inactive（SSH で駆動するので不要） |

## 決定

1. ビルドは `container/Containerfile` のイメージを rootless podman で `podman run --rm` 実行する（0005 の2・3を維持）。
2. **ホストは固定しない。** SSH で届いて rootless podman が動けば、どのホストでも同じ。既定は fcos。
3. `scripts/abuild.sh` が同期・実行・回収を担う。差し替えは環境変数で行う。
   - `ABUILD_HOST`（既定 `fcos`、`local` で手元実行）
   - `ABUILD_REMOTE_DIR`（既定 `hz-work`）
   - `ABUILD_IMAGE` / `ABUILD_KEYSTORE_DIR` / `ABUILD_SSH_CONFIG`
4. 同期は rsync（`.git` `build` `.gradle` `.kotlin` を除外）。成果物は APK を `dist/`、テスト結果を各モジュールの `build/test-results/` に戻す。
5. 署名鍵は**ビルドホスト**の `~/.android/hatsu-desk` に置く。ホストを移すときは鍵も移す。移さないと署名が変わり、`install -r` が落ちて端末のデータと `appops` の許可が消える（Issue #17）。

## 理由

- **可用性:** fcos は Hermes と同じホスト群で常時稼働する。作業用マシンの電源状態に左右されない
- **可搬性:** 環境は Containerfile が持ち、ホストには「SSH と podman」だけを要求する。引っ越しのコストは鍵の移動だけになる
- **権限:** ホストの podman ソケットを渡さず SSH で駆動する（0005 と同じ。ソケットはホストの root 相当）

## 影響

- 初回はイメージのビルドと Gradle キャッシュの充填に時間がかかる。2回目以降はキャッシュが効く
- ビルドホストの `/var` をイメージ 1.5GB 程度＋Gradle キャッシュで使う
- 従来のホストはビルドに不要になる。残る役割は「実機を繋ぐ端末」だけ
- adb は Hermes 側に置く（0005 の4を維持）

## 戻す基準

fcos で rootless overlay が使えなくなった、`/var` の空きが 100GB を切った、または SSH の可用性が従来のホストを下回ったとき。`ABUILD_HOST` の1行で戻せる。
