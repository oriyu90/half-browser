# ADR-0023: VNCクライアントの統合とGPL-3.0へのライセンス変更（v2.0.0）

- 日付: 2027-01-02 / 状態: 採用（v2.0.0 リリース候補、ユーザーレビュー待ち）
- 関連: ADR-0018（アプリ内WireGuard VPN）、[計画](../plan/v2.0.0-vnc-downloads-webview.md)

## 背景

ユーザーが bVNC（iiordanov/remote-desktop-clients）の操作感・低遅延・
ファンクションキー対応のVNCクライアントを Half-Browser に統合するよう要望した。
要件は「ホーム画面に並ぶアプリとして、設定で追加したプロファイルの接続先が
『{クライアント名}+VNC』で並ぶ」「スマホ/タブレット/外部キーボードに適切に対応」。

## 調査結果

- bVNC は **GPL-3.0**。プロトコル核は純Java（`RfbProto` / `Decoder` / streams、
  VeNCryptのDHもBigInteger実装）でネイティブ不要。一方で現行マスターは
  `com.undatech.opaque` ライブラリや zstd / SQLCipher と密結合しており、
  数十クラスをそのまま移植すると Compose 構成の本アプリと衝突する。
- Half-Browser は従来 MIT。GPLコードを流用すると配布条件は GPL-3.0 が支配的になる。

## 決定（ユーザー確認済み 2027-01-02）

1. **ライセンスを GPL-3.0 へ変更する。** `LICENSE` を GPL-3.0 原文に置換し、
   README の表記も更新する。macOS版（half-browser-mac）には影響しない。
2. **VNCクライアントを `vnc/` パッケージに Kotlin で実装する。**
   プロトコル動作（ハンドシェイク、セキュリティ交渉、VeNCrypt、DES認証、
   Tight/ZRLE/Hextile/RRE/CoRRE/CopyRect/Raw デコーダ、入力モデル）は
   RFC 6143 と bVNC/TigerVNC 系の設計に沿って移植し、各ファイルに bVNC 系の
   著作権表示を保持する。ネイティブライブラリは持ち込まない。
3. **暗号化範囲**: VNC認証（DES）+ VeNCrypt（TLS/X509 サブタイプ）。
   SSHトンネルと Tight/Ultra/RealVNC 固有のセキュリティタイプは対象外。
   TLS証明書はシステム信頼が既定で、自己署名は指紋を提示してユーザー確認後に
   プロファイルへ固定する（ブラウザのTOFUと同じ考え方）。
4. **プロファイルは暗号化保存**（`VncStore`、Keystore AES-GCM）。
   VPNプロファイルと同規約（commit必須、失敗時にメモリを進めない、
   バックアップ/端末転送から除外）。

## 入力モデル（bVNC準拠）

- Directモード: タッチ座標をそのままポインタへ。タップ=左、長押し=右、
  2本指タップ=中クリック。ピンチズーム、2本指ドラッグで画面パン。
- Touchpadモード（既定）: 相対移動（感度設定可）、タップ=左、長押し=右、
  プレスホールド→ドラッグで左ボタンドラッグ、2本指ドラッグでホイール。
- 拡張キー行: Esc/Tab/Ctrl/Alt/Shift/Super（sticky）/Del/Ins/Home/End/
  PgUp/PgDn/矢印/F1–F12、Ctrl+Alt+Del コンボ、任意テキスト送信。
- 外部キーボード: `onPreviewKeyEvent` で Android KeyEvent → X11 keysym 変換。
  修飾キー併用時はテーブル引き（Ctrl+A = デスクトップ側で修飾）、
  無修飾時はIME文字（Unicode keysym規約 0x01000000+codepoint）で送信。
  F1–F12・矢印・ナビゲーションキーを含む。

## 影響

- 新規依存なし（`javax.crypto` DES、`java.util.zip` Inflater、`javax.net.ssl` のみ）。
- ホームグリッドにブックマークと並べて VNC タイルを表示する（見出し付きセクション）。
- 設定に「VNC」タブを追加。接続画面は Route `vnc`。
- 未検証事項は実機レビューで確認する（ACE: QA用VNCサーバー `tools/qa-vnc-server/`）。
