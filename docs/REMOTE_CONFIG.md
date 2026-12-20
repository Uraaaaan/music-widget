# 外部設定（remote-config）開発者ガイド

Music Widget v3.3-beta1 以降の「外部設定」は、**APK を配布し直さずに**、アプリの既存機能のパラメータ・動作ルール・デザインバリエーションを更新するための仕組みです。配信するのは **署名済みの設定データ（JSON）だけ** で、実行コードは一切配信しません。

---

## 1. 配信ファイルの構成

```
remote-config/
├── config.json   … 設定データ（UTF-8・BOMなし）
└── config.sig    … config.json の「正確なバイト列」に対する電子署名（Base64・1行）
```

アプリが取得する URL は APK 側で固定です（変更できません）。

- `https://raw.githubusercontent.com/Uraaaaan/music-widget/main/remote-config/config.json`
- `https://raw.githubusercontent.com/Uraaaaan/music-widget/main/remote-config/config.sig`

`main` ブランチに置くと、アプリの自動取得（アプリを開くたび（起動・フォアグラウンド復帰）、および開いている間の6時間おき）でそのまま届きます。公開前に `configVersion` を必ず上げてください。

---

## 2. 署名方式と鍵

- **ECDSA P-256 + SHA-256**（`SHA256withECDSA`）
- アプリの `minSdk` は 26。Ed25519 は標準 API では API 33 以降なので、26〜32 の端末でも検証できる ECDSA P-256 を採用しています。
- 署名対象は **`config.json` のバイト列そのもの**。文字コード・改行・BOM を整えてから署名・検証してはいけません（整形すると署名が合わなくなります）。
- 公開鍵は APK に埋め込みます（`RemoteConfigSignatureVerifier.PRODUCTION_PUBLIC_KEY`）。
- 秘密鍵は **APK にも GitHub リポジトリにも含めません**。開発者のローカルの `/workspace/keys/` だけで管理します。

### 鍵ファイル（ローカルのみ）

| 用途 | 秘密鍵 | 公開鍵（DER） |
|---|---|---|
| 本番 | `/workspace/keys/music-widget-remote-prod.key` | `/workspace/keys/music-widget-remote-prod.pub.der` |
| 開発・テスト | `/workspace/keys/music-widget-remote-dev.key` | `/workspace/keys/music-widget-remote-dev.pub.der` |

開発用の公開鍵は APK に含まれますが、**debug ビルドでだけ** 検証に使います（release では本番鍵のみ）。リリース APK に開発用の署名を付けても弾かれます。

### 署名の作り方

```sh
cd /workspace/music-widget-v321/remote-config

# 1) config.json を編集（configVersion を上げる）
# 2) 正確なバイト列に署名（整形しない）
openssl dgst -sha256 -sign /workspace/keys/music-widget-remote-prod.key \
  -out /tmp/config.sig.der config.json
base64 -w0 /tmp/config.sig.der > config.sig
echo >> config.sig

# 3) 検証（必ず成功すること）
openssl dgst -sha256 -verify /workspace/keys/music-widget-remote-prod.pub.der \
  -signature /tmp/config.sig.der config.json
```

`config.sig` は Base64 の1行（末尾の改行は可）です。取得側も前後の空白だけを落として読みます。

### 鍵のローテーション

1. 新しい鍵ペアを作る（`openssl ecparam -name prime256v1 -genkey -noout`）。
2. `RemoteConfigSignatureVerifier.PRODUCTION_PUBLIC_KEYS` の **先頭** に新しい公開鍵を足し、旧鍵を後ろに残す（移行期間は両方の署名を受け付ける）。
3. 新しい鍵で署名した `config.json` / `config.sig` を配信する。
4. 次の APK 更新で旧鍵を外す。

新しい鍵を足す APK を配る前に旧鍵を消すと、古いアプリが設定を取得できなくなります。

---

## 3. JSON の形

```json
{
  "schemaVersion": 1,
  "configVersion": 1,
  "generatedAt": "2026-12-13T00:00:00Z",
  "expiresAt": "2027-03-13T00:00:00Z",
  "minAppVersionCode": 55,
  "colorPresets": [],
  "labSettings": {},
  "tips": [],
  "lyricsTiming": {},
  "supportedApps": [],
  "titleNormalization": [],
  "lyricsNormalization": [],
  "widgetPresets": []
}
```

### ルート

| キー | 型 | 制約 |
|---|---|---|
| `schemaVersion` | int | `1` のみ |
| `configVersion` | int | 1〜1,000,000。**前回より小さい値は拒否**（巻き戻し）。同じ値で内容が違うのも拒否 |
| `generatedAt` | ISO-8601 | 2000年以降・未来は1日まで |
| `expiresAt` | ISO-8601 | `generatedAt` より後・3年以内。過ぎたら適用しない |
| `minAppVersionCode` | int | このアプリの versionCode より大きいと適用しない |

### お知らせ（`announcement`・任意）

v3.3 で追加。APK を更新せずに、利用者へお知らせのポップアップを出せます。
未指定（または `null`）なら何も出ません。v3.3.1 の公開に合わせて、`config.json`（現在は configVersion 13）で `id: v331-feedback-202612` のお知らせを配信中です（`minVersion: "3.3.1"`、v4.0 の大規模刷新に向けた意見募集とウィジェットのデザイン改善アンケートの Google フォーム2件。本文はプレーンテキストで、URL は `docs.google.com` の HTTPS のみリンクになる）。

```json
"announcement": {
  "id": "v33-notice",
  "title": "アップデートのお知らせ",
  "body": "v3.3 を公開しました。",
  "url": "https://github.com/Uraaaaan/music-widget/releases/tag/v3.3",
  "urlLabel": "リリースを見る",
  "minVersion": "3.3",
  "maxVersion": "3.3",
  "expiresAt": 1798761600000,
  "showEveryLaunch": false
}
```

| キー | 型 | 制約 |
|---|---|---|
| `id` | string | 必須・非空・64文字まで。**同じ id は一度閉じたら再表示しない**（既読は `widget_prefs` の `seen_announcement_ids`。完全初期化で消える） |
| `title` | string | 必須・非空・100文字まで |
| `body` | string | 必須・非空・1000文字まで（プレーンテキスト。本文中の `https` の URL はタップで開ける。リンクにするのは `url` と同じ許可ホストのHTTPSだけ） |
| `url` | string | 任意。**https・ポート443（省略可）・利用者情報なし・IP直指定なしで、ホストが `github.com` / `www.github.com` / `docs.google.com` / `forms.gle` / `x.com` / `twitter.com` の完全一致のみ**（v3.3.1 で拡張）。それ以外は無視（本文は表示） |
| `urlLabel` | string | 任意・30文字まで（未指定は「詳細を見る」） |
| `minVersion` | string | 任意。この版より古いアプリには出さない（`UpdateChecker` と同じ比較。`3.3` と `3.3-beta7` では `3.3-beta7` が古い） |
| `maxVersion` | string | 任意。この版より新しいアプリには出さない。`minVersion` と両方あるときは `minVersion` ≤ `maxVersion`（逆なら **設定全体を拒否**） |
| `expiresAt` | number | 任意。エポックms。過ぎたら出さない（設定全体の拒否ではない） |
| `showEveryLaunch` | boolean | 任意（v3.3.6）。`true` ならアプリを起動するたびに毎回表示する。true のときは永続の既読（`seen_announcement_ids`）を見ず、同じ起動中に「閉じる」で閉じた id だけをメモリ上で覚えて再表示を抑止する（アプリを終了すれば忘れるので、次の起動ではまた出る）。欠落・`null` は `false`（従来どおり、一度閉じたら再表示しない）。boolean 以外の型は **設定全体を拒否** |

- `id` / `title` / `body` が空・長すぎ・型違いのときは、**設定全体を拒否** します（壊れたお知らせを一部だけ出さない）。`minVersion` > `maxVersion` の逆の範囲も同じく拒否します。`showEveryLaunch` が boolean 以外のときも拒否します。
- 表示は、強制アップデート・更新のお知らせ・起動時の「更新しました」・at Music の引き継ぎより **後**（重ねて出さない）。それらを閉じた直後、まだ未読なら出ます。
- 範囲外をタップしても閉じません（v3.3: 本文中のリンクも「詳細を見る」も、ブラウザを開くだけで、ダイアログは閉じず既読にもしません。既読になるのは「閉じる」・戻るのときだけ）。

### 色（`#RRGGBB` / `#AARRGGBB` のみ）

`colorPresets`: `id`（英小文字・数字・`_`、60文字まで）/ `name` / `backgroundColor` / `textColor` / `accentColor` / `gradient`（`linear`・色2〜4・角度0〜360）。

### ラボ（`labSettings`）

APK 側で定義したキーだけを受け付けます。未知のキーがあると **設定全体を拒否** します。

| キー | 型 | 範囲 |
|---|---|---|
| `interlude_intro_ms` | int | 0〜30000 |
| `interlude_gap_ms` | int | 0〜30000 |
| `interlude_hold_ms` | int | 0〜30000 |
| `interlude_switch_before_next_ms` | int | 0〜30000 |

### 歌詞の調整値（`lyricsTiming`・すべてミリ秒）

`introThresholdMs` / `gapThresholdMs` / `holdMs` / `switchBeforeNextMs` は 0〜30000、`fadeMs` は 0〜2000、`offsetMs` は -2000〜2000、`refreshIntervalMs` は 250〜5000。省略した項目は APK の既定値になります。**LRCLIB の URL・検索方法は JSON から変えられません。**

### 対応アプリ（`supportedApps`）

`packageName`（`a.b.c` 形式・重複不可）/ `displayName` / `enabled` / `metadataStrategy`。

- `metadataStrategy` は **`media_session` だけ** を受け付けます。APK が実装している取得方式はこれだけです。
- `notification_metadata`（通知の文字列を読む方式）は **未実装** のため許可しません。JSON に含まれていた場合は **設定全体を拒否** し、失敗理由（`metadataStrategy notification_metadata は未対応`）を残します。
- v3.3-beta4 で `normalizationProfile` を削除しました（実装が無く、指定しても効果がないため）。JSON に残っていても無視されます。曲名・アーティスト名の補正は `titleNormalization` / `lyricsNormalization` を使ってください。

JSON にパッケージ名を足しただけで「対応済み」になるわけではありません。APK が実装している取得方式で読めるアプリだけが有効になります。新しい取得方式・独自通知の解析が必要なら APK 更新が必要です。

有効な外部アプリは、「設定 > 対応アプリ」の一覧に **標準10アプリの後ろ** に並びます（名前は `displayName`、欠落時はパッケージ名。ヒントにパッケージ名）。標準アプリと同じパッケージ（v3.3.6 で標準対応した `jp.co.rakuten.music` など）は重複表示されず、標準アプリとして扱われます。ウィジェットのタップで開くときは、Android 13 以降は `PackageManager.getLaunchIntentSenderForPackage` を使うため、パッケージ可視性（`<queries>`）に載っていないアプリでも起動できます（アプリは `QUERY_ALL_PACKAGES` を持ちません）。

### 補正ルール（`titleNormalization` / `lyricsNormalization`）

```json
{
  "id": "default_title_rules",
  "target": "title",
  "rules": [
    { "operation": "trim" },
    { "operation": "remove_suffix", "value": " - Remastered" },
    { "operation": "replace_literal", "from": "feat.", "to": "ft." }
  ]
}
```

使える命令は **ホワイトリストのみ**: `trim` / `collapse_whitespace` / `remove_prefix` / `remove_suffix` / `replace_literal` / `remove_parenthetical_containing`。任意の正規表現は実行しません。1セット最大12ルール、値を整えた結果が空なら元の文字列に戻します（検索不能にしない）。曲名・アーティスト名を配信先へ送ることはありません。

### デザインプリセット（`widgetPresets`）

`renderer` は `canvas_v1` のみ。`elements` の `type` は `rect` / `rounded_rect` / `circle` / `line` / `ring` / `progress_bar` だけ。座標・サイズ・角丸は **0〜1 の正規化値**、`strokeWidth` は 0〜0.1、`alpha` は 0〜255、要素は最大40個です。

```json
{
  "id": "minimal_dark",
  "name": "Minimal Dark",
  "renderer": "canvas_v1",
  "background": { "type": "linear", "colors": ["#151515", "#343434"], "angle": 90 },
  "elements": [
    { "type": "rounded_rect", "x": 0.05, "y": 0.05, "width": 0.9, "height": 0.9, "radius": 0.06, "color": "#303030" }
  ],
  "components": { "title": true, "artist": true, "lyrics": false, "albumArt": true, "progress": true, "playPause": true }
}
```

描画は APK 内のエンジン（`RemoteWidgetEngine`）が Bitmap に行い、文字・ボタン・タップは既存の RemoteViews の View と PendingIntent をそのまま使います（TalkBack も維持）。JSON から任意の Intent を作る仕組みはありません。

---

## 4. 取得・検証・適用の流れ

1. v3.3-beta7 からは **標準機能**（ON/OFF のスイッチと専用画面は無い）。v3.3.5 以降はアプリを開くたび（起動・フォアグラウンド復帰）と、開いている間の6時間おきに自動取得する。短時間の連続通信を防ぐため、前回の取得試行から10秒以内は **通信しない**（失敗も記録し、10秒以内の再通信は行わない）。
2. 自動取得（アプリを開くたび、および開いている間の6時間おき）で `config.json` → `config.sig` の順に GET（HTTPS・固定URL・リダイレクトは GitHub 関連ホストのみ・HTTPSのみ）。
3. JSON 本体は 256KB、署名は 2KB を上限に、読みながらサイズを測って超えたら中断。
4. `config.json` のバイト列に対して署名を検証（成功するまで JSON を解析しない）。
5. スキーマ・型・値域・件数・重複・日時・`minAppVersionCode`・`configVersion` の巻き戻しを検証。
6. 一時ファイルに書いてから置換。失敗したら前回の設定を維持。

失敗の状態（取得失敗・署名不一致・不正・期限切れ・巻き戻し・サイズ超過・アプリが古い）は設定画面に表示し、アプリは APK 内の標準設定で動きます。

---

## 5. JSON だけでできること／APK 更新が必要なこと

**JSON でできる（APK 更新不要）**

- カラープリセットの追加・変更
- ラボの調整値（間奏判定など）と歌詞タイミングの変更
- Tips の追加・並び順
- 対応アプリの登録（APK が実装済みの取得方式で読めるもの）
- 曲名・アーティスト名・歌詞検索の補正ルール
- 汎用エンジン（`canvas_v1`）の範囲内のデザインプリセット

**APK 更新が必要**

- 新しい機能そのもの、新しい画面・画面遷移
- 新しい外部 API との通信方式、新しい権限
- 新しい MediaSession 取得方式、既存方式で読めないアプリへの専用対応
- 新しい RemoteViews レイアウト構造、新しい View クラス
- 新しい描画命令、新しいアニメーション、新しいユーザー操作

---

## 6. 地雷

- `config.json` を署名後に整形しない（エディタの保存で改行が変わっても署名は無効になります）。
- `configVersion` を上げ忘れると「同一バージョンの内容変更」として拒否されます。
- `expiresAt` を短くしすぎると、オフライン時のキャッシュも使えなくなります。
- 秘密鍵をコミットしない。CI の Secret にも置かない（配信は手元で署名したファイルを push する運用）。
- プレリリースに配信ファイルを合わせる場合も、`main` の `config.json` は安定版のアプリ（55 未満）を壊さないよう `minAppVersionCode` を上げすぎない。
