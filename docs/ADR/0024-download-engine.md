# ADR-0024: アプリ内ダウンロードエンジン（v2.0.0）

- 日付: 2027-01-02 / 状態: 採用（v2.0.0 リリース候補）
- 関連: ADR-0002（証明書TOFU）、ADR-0003（認証情報）、
  [計画](../plan/v2.0.0-vnc-downloads-webview.md) §1.5/§3

## 背景

従来のダウンロードは `DownloadManager` へ URL だけを渡す約20行の実装で、
(1) Cookie/User-Agent/Referer を送らずログイン必須サイトで失敗する、
(2) アプリの証明書ピンが効かず自己署名サイトからDLできない、
(3) `blob:`/`data:` URL を弾くためJS生成ファイルが一切DLできない、
(4) 進捗・一覧・再試行が無い、という欠陥があった。
「ダウンロードできない」という報告はこの構造が原因である。

## 決定

1. **`DownloadManager` への委譲を廃止し、アプリ内エンジンに置き換える。**
   `data/DownloadEngine.kt`: HttpURLConnection でストリームし、MediaStore の
   公開 Downloads（API 29+）へ `IS_PENDING` 経由で書き込む。API 26–28 は
   アプリ専用外部ディレクトリへ書く（権限不要）。
2. **ブラウザと同一の信頼基盤を適用する。**
   - Cookie は `CookieManager` から URL 向けに取得して送る。
   - TLS は `PinnedSsl`（`SiteFetcher` から共通化）により TOFU ピンを尊重する。
   - Basic認証は https の保存済み資格情報を 401 時に1回だけ提示する
     （http へは絶対に送らない。資格情報の規則は従来どおり）。
   - User-Agent は実WebViewの値をミラーし、無いときは提供WebViewの
     メジャー版から組み立てる（Chrome/120 固定UAを廃止）。
3. **blob:/data: に対応する。**
   - `data:` は `core/DownloadRules.decodeDataUrl` で即時デコード。
   - `blob:` はページ内JSで `fetch`→256KiBチャンクをbase64化し、
     トークン付き一時JSブリッジ経由で受け取る。ブリッジはDL終了時に除去。
   - 上限 512MiB（超過は失敗として記録）。
4. **開始前にファイル名確認ダイアログ（http/https のみ）。**
   保存先は公開Downloads固定。blob/data はページ操作の邪魔をしないため即開始。
5. **一覧画面と通知。** 履歴は `DownloadStore` に JSON 永続化（上限200件）。
   進捗通知（キャンセルアクション付き）と完了通知を出す。
   再試行は Range リジューム（サーバーが200を返せば先頭から）。
   プロセス死亡で残った RUNNING 行は FAILED(interrupted) として読み込む。

## 影響・非対象

- `WRITE_EXTERNAL_STORAGE` 等の追加権限なし。
- `DownloadManager` 経由だった古いダウンロード履歴は引き継がない（従来も画面が無かった）。
- 並行DL数は無制限ではないが実用上の上限は設けない（各DLが1コルーチン）。
