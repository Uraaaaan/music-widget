import java.util.Base64

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.owasp.dependencycheck")
}

/**
 * v3.2: OWASP Dependency-Check の設定。
 *
 * - レポートは HTML と JSON を `app/build/reports/dependency-check/` に出す
 *   （build 成果物なので Git には入らない）。
 * - 初期段階なので、脆弱性を検出しても通常のビルドは失敗させない。
 *   `failBuildOnCVSS = 11` は「CVSS の最大 10 を超えるので失敗しない」の意。
 * - NVD の API キーは環境変数 `NVD_API_KEY`（CI では GitHub Secrets から
 *   環境変数で渡す。ソースには書かない。未設定でも動くが、NVD の取得が遅くなる）。
 * - 脆弱性を検出しただけではビルドを失敗させない（failBuildOnCVSS = 11）。
 *   ただし、スキャン自体の実行エラー（DB 取得失敗・クラッシュ等）は Gradle の
 *   タスク失敗になるので、CI でも失敗として検出される。
 *
 * v3.2.1: 検査範囲。
 *  - `releaseRuntimeClasspath` と `debugRuntimeClasspath` を対象にする
 *    （debug は Debug APK に入る依存。リリースと同じく通常のアプリ依存だけ）。
 *  - テスト専用の依存（testImplementation: JUnit / Robolectric）と、Gradle の
 *    プラグイン自体は対象外（アプリの APK には入らないため）。
 *  - 無条件で除外する設定は入れない（検出した脆弱性はレポートに残す）。
 */
dependencyCheck {
    formats = listOf("HTML", "JSON")
    outputDirectory.set(layout.buildDirectory.dir("reports/dependency-check"))
    failBuildOnCVSS = 11.0f
    // アプリの依存と、Android のビルドで使う設定を対象にする。
    scanConfigurations = listOf("releaseRuntimeClasspath", "debugRuntimeClasspath")
    nvd {
        apiKey = System.getenv("NVD_API_KEY").orEmpty()
    }
}

/**
 * 固定の署名鍵。v1.4 以降の APK はすべて同じ証明書で署名されるので、
 * 一度入れたアプリをアンインストールせずに上書き更新できる。
 *
 * このリポジトリの CI (GitHub Actions) は署名用 Secrets を渡さず、Release APK も
 * 作らない（`.github/workflows/build.yml` はテスト・Lint・Debug APK・
 * Dependency-Check だけ）。署名済みの Release APK は、SIGNING_KEYSTORE_B64 /
 * SIGNING_STORE_PASS / SIGNING_KEY_ALIAS / SIGNING_KEY_PASS を環境変数として
 * 渡した手元で作る。ローカルでは SIGNING_KEYSTORE_PATH で .jks を直接指してもよい。
 *
 * v3.2.1: 署名鍵が無いときに debug の既定鍵でごまかさず、Release の作成
 * （packageRelease）を直前で停止する（下の requireReleaseKey 相当の処理）。
 * debug ビルドだけは、署名鍵が無ければ従来どおり debug の既定鍵で作る。
 */
val keystoreBase64: String? = System.getenv("SIGNING_KEYSTORE_B64")
val keystorePathEnv: String? = System.getenv("SIGNING_KEYSTORE_PATH")

fun fixedKeystore(): File? {
    if (!keystorePathEnv.isNullOrBlank()) {
        val direct = File(keystorePathEnv)
        if (direct.exists()) return direct
    }
    if (keystoreBase64.isNullOrBlank()) return null
    val target = layout.buildDirectory.file("signing/apple-music-oneui-widget.jks").get().asFile
    if (!target.exists() || target.length() == 0L) {
        target.parentFile?.mkdirs()
        target.writeBytes(Base64.getDecoder().decode(keystoreBase64))
    }
    return target
}

val fixedKey: File? = fixedKeystore()

android {
    namespace = "com.musicwidget.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.musicwidget.app"
        minSdk = 26
        targetSdk = 35
        // v3.1-beta6: 実機スクショ6枚の指摘を反映。
        //  - 1×X は余白 6dp・ジャケ写 66dp・上下中央、⏮▶⏭ は間隔を広げて中央へ。
        //  - 2×2 は余白 8dp・ジャケ写 92dp を左上に、⏮▶⏭ を広げて中央に。
        //  - 円形 2×2 は真円の中でジャケ写・曲名・ボタンを大きく。
        //  - レコードは盤とボタンを大きくし、トーンアームの軸を枠の内側へ。
        //  - 斜めピルは機能ごと削除（保存値は標準へフォールバック）。
        // v3.1-beta7: 2026-12-01 の実機スクショ9枚の指摘を反映。
        //  - 再生バーを底面ギリギリへ（One UI・M3 とも）
        //  - One UI の濃さ 100% は完全不透明（アルファ 255）
        //  - M3 1×2 でも「1行」設定を守る
        //  - 2×2 の曲名を上へ、アーティスト名を拡大、カプセル/ラウンデッドのはみ出し修正
        //  - 円形・レコードのジャケ写とボタンを拡大
        //  - カプセル 1×X のジャケ写を少し右へ拡大
        //  - 下部フローティングバーの横バネ
        // v3.1-beta8: 2026-12-01 の指摘4点＋プレビュー安定化。
        //  - 標準・ぼかし・2色: 1×X のジャケ写と曲名を右へ、2×2 は余白を詰めて
        //    ジャケ写とボタンを拡大・曲名との間に 7dp の隙間
        //  - 円形: 本人が選んだ案1（ジャケ写を円いっぱいにフル背景・下部に暗い
        //    グラデ・曲名とアーティスト名・大きなボタンを重ねる）
        //  - レコード: 盤はそのまま、レーベル 75%、針を手前に、曲名ピルとボタンを
        //    大きくして盤の下縁に重ねる
        //  - 再生バー: 再生中は 1秒ごとにセッションの位置で補正して更新
        //  - アプリ内 M3 プレビューの描画・更新を安定化（最新1枚にまとめる、
        //    バーだけを毎秒更新、設定変更のデバウンス、ウィジェット更新を裏スレッドへ）
        // v3.1-beta9: 2026-12-02 の指摘。
        //  - 2×2（標準・ぼかしV1・2色）を本人が選んだ案3へ: 左上に大きなジャケ写、
        //    右に縦一列の ⏮ ▶ ⏭、下に大きめの曲名（＋アーティスト名）。
        //    中身を縦中央に置き、アーティスト名なしでも下がスカスカにならない。
        //  - アーティスト名は曲名の横（M3 1×3/1×4・One UI の 1×3/1×4 と 2×2〜2×4）。
        //    1×2 だけは狭いので曲名の下に小さく。
        //  - ボタン列の位置を固定（アーティスト名の有無・文字数で動かない）。
        //  - 設定画面の下部バーの横バネを作り直し（Animatable・150f / 0.58＋ドラッグ追従）。
        //  - テストは Robolectric 4.16.1（キャッシュ済み・Nowbar Hub と同じ）。
        // v3.1-beta10: 2026-12-02 の指摘5点（うちレコード以外）。
        //  - 設定画面: 選んだデザインで効かない項目（枠・ジャケ写の形・背景色）を
        //    自動で隠す。説明文は1行に短縮。一番下のバージョンが下部バーに隠れないよう
        //    スクロール余白を 132 → 196dp に。
        //  - 標準・ぼかしV1・2色の 2×2: ▶ を 36 → 44dp（約 1.2 倍）に、
        //    アーティスト名を曲名の右横へ（1×3/1×4 と同じ形）。
        //  - レコード: レーベル（ジャケ写）を盤径の 75% → 80% に。
        //  - 円形: 下部の黒グラデをやめ、ジャケ写を強くぼかした「すりガラス」に。
        //    新スタイル「円形（丸ジャケ）」を追加（ぼかし円＋盤径の約62%の丸ジャケ）。
        // v3.1-beta11: 2026-12-02 の指摘4点。
        //  - 設定: 「カラー」→「テーマ色（ボタン・文字）」、「再生バー」の説明を
        //    「1秒おき」に（古い 30秒記述の解消）、背景色から「ぼかし背景」を削除
        //    （ぼかし V1 と重複。保存値はアルバム色へ安全に読み替え）。
        //  - 標準・ぼかしV1・2色の 2×2: ▶ を 44 → 52dp（約 1.5 倍）、⏮ ⏭ は 20dp、
        //    余白 4dp・すき間 2dp で「4+96+2+52+4=160」に収める。
        //  - 円形（丸ジャケ）: 背景のぼかしを弱め（芯 72px・半径 5）、内側の丸ジャケを
        //    円の直径の 60%、曲名→アーティスト名→独立した3つの丸ボタンに整理。
        // v3.1（正式版）:
        //  - M3 スタイル名を刷新（ぼかし / 2色グラデ / 円形 1 / 円形 2）。
        //  - 2×2: ジャケ写を少し右へ（左余白 6dp）、アーティスト名を曲名の下へ。
        //  - M3 1×X と One UI 1×3 / 1×4: 曲名を wrap_content にし、短い曲名では
        //    アーティスト名がすぐ右隣、長い曲名は省略（アーティスト名は潰さない）。
        // v3.1.1: One UI で一番アーティスト名を出したときに曲名が小さくなる不具合の修正、
        // プライバシーポリシーと「その他」の親項目、他機種向けの「使い方」、
        // 対応アプリ9個、更新のお知らせ。
        // v3.2-bate2（2026-12-06 の実機動画フィードバック）:
        //  - 歌詞が同じ行で固まる／遅れる: 再生位置の基準時刻を
        //    PlaybackState.lastPositionUpdateTime に修正し、歌詞 ON のときは
        //    0.25 秒ごとに行の変化だけを見て更新。タイミング微調整（-2.0〜+2.0 秒）。
        //  - 段階クロスフェード: generation で連打キャンセル、100ms×4段階、
        //    途中フレームは置かれているサイズ1つだけ生成（ホームの詰まりを解消）。
        //  - 標準フェード: 前後の絵を A/B 交互に使う（同じ子だと2回目以降動かない）＋
        //    フェード後は枠を隠す部分更新だけ（0.38 秒後の全体再描画のチラつきをやめた）。
        //  - 彩度: 100%→1.25、300%→4.6（6.7 は蛍光色に飛びすぎ）。
        //  - 歌詞だけ ON のときに再生バーが出る不具合も修正。
        // v3.2-bate5（2026-12-07 の本人指定）:
        //  - 段階クロスフェードを廃止し、設定を「フェード切り替え」ON/OFF に。
        //    ON のときだけ速さ（0.3 / 0.5 / 0.8 秒、既定 0.5 秒）を選べる。
        //    速さはレイアウトの anim を選び直す（RemoteViews は setDuration 不可）。
        //  - 歌詞の取得元の選択・カスタムURLを廃止。LRCLIB → KuGou → NetEase の
        //    順に自動でフォールバックし、最初の同期歌詞をキャッシュ。
        //  - 長い現在の行を最大2行に折り返す（XML の maxLines と Canvas 描画の両方）。
        //  - 設定を「曲名・表示」「切り替えアニメ」「歌詞」の3カードに整理。
        // v3.2-bate6（2026-12-07 の本人指定）:
        //  - フェード切り替えの真因修正。addView をやめ、0.4 / 0.7 / 1.0 秒の
        //    常駐 ViewFlipper（widget_flipper_040 / 070 / 100）を使う1つだけ
        //    VISIBLE にする。alpha＋scale（0.96↔1.0）でしっかり見せる。
        //  - 歌詞の現在の行を minLines=maxLines=2 に固定し、ジャケ写・ボタンの
        //    位置が1行/2行で動かないようにする。
        //  - プレビューを画面いっぱいに拡大し、下の1行を One UI / Material 3 の
        //    連結スイッチ＋1×4 ▾ のサイズ選択に整理。
        //  - 下部バーを「デザイン / Music Now / 設定」の3タブに刷新し、
        //    デザインタブの右下に独立した「＋」FAB。
        //  - 新機能 Music Now（今月の再生集計・毎月1日リセット）。
        //  - M3 の設定を「デザイン」1枚（ウィジェット / ジャケ写 / ボタン）に整理。
        //  - 正式版 v3.1.3 / v3.1.4 の更新ドット・最新版チェック・通知・
        //    強制アップデート・サポートフォームを移植。
        // v3.2-bate10（2026-12-09 の本人指定）:
        //  - 設定タブ直下を「対応アプリ → アプリテーマ → バグ報告・お問い合わせ →
        //    その他」の4項目に整理。準備・使い方・リセットは「設定 > その他」へ。
        //  - 歌詞の更新を bate5〜bate8 で動いていたサイズ別 map の updateAppWidget に
        //    戻す（bate9 の部分更新は One UI Home に弾かれて実機で止まっていた）。
        //    1枚 TextView・左端そろえ・静止・日本語優先は維持。
        //  - フェードを bate7 相当の scale + alpha に戻し、設計サイズとの15%差で
        //    スキップしていた制限を撤廃。
        //  - 切り替えアニメは ON / OFF だけ（0.7 秒固定）。秒数の選択を廃止。
        //  - Music Now 右下の共有ボタンを 56dp の正円 FAB・アイコンのみに。
        //  - 共有シートでステータスバーの余白が消える問題（systemBarsIgnoringVisibility）
        //    と、共有プレビューのサムネイル（clipData ＋ 読み取り許可）を修正。
        // v3.2-bate15（2026-12-10 の本人指定）:
        //  - 画面 OFF で at Music の集計が止まる問題（ティッカーの予約漏れ）と、
        //    曲が切り替わるときの最後の1秒の取りこぼしを修正。
        //  - エラー画面の「診断情報を削除」を「設定 > その他 > リセット」へ移動し、
        //    エラー画面は元の3ボタンに戻す。
        //  - 曲送りフェードを 0.38 秒 → 0.27 秒（中間フレーム 3 → 2 枚・90ms）。
        //  - M3 2×2 の歌詞を 12.5sp に上げる（次の歌詞を出さない 2×2 は同じサイズ）。
        //  - デザイン画面のアコーディオンは、タブ移動・One UI ⇔ M3 切替で閉じる。
        // v3.2（正式版）: 本人の指定で ChatGPT の版指定は使わず、β版・公開版とも
        // versionCode 52 / versionName "3.2" にそろえる（強制アップデート）。
        //
        // v3.2.1（2026-12-12 の本人指定）:
        //  - 歌詞の間奏検知（当時はラボの「間奏を自動検知する」、v3.3-beta2 で標準機能）。
        //    歌詞に間奏の印が無くても、長い前奏・行と行の長い間は現在行に「・・・」を出す。
        //  - 設定 > アプリテーマ > カスタムの色を HSV / RGB の両方で選べるように
        //    （バーの背景は実際の色グラデーション）。
        //  - 起動時にデザインのアコーディオンが開いたままにならない。
        //  - One UI 2×2 の下部グラデーションを白 / 黒 / ジャケット / カスタムから選べる。
        //  - 明るい背景の黒文字がにじむ問題を修正（影と幕の透け）。
        // versionCode は v3.2 の 52 の次。
        // v3.3-beta1（2026-12-13）: 全面ジャケット（試験的機能）・35 種類の形と
        // 5列グリッドの「形」画面・One UI 2×2 のグラデ引き上げ・ベータ版チャネル・
        // 署名付き外部設定（第1〜第4段階）。
        // v3.3-beta2（2026-12-13）: 形を25種類に整理・One UIの「デザイン」と
        // 「下部グラデーション」の統合・テーマカラーを濃くする・間奏検知の標準化・
        // 全面ジャケットの形の当てはめ修正・外部設定のJSONテスト（Ocean Glass）・
        // at Music保存/自動バックアップ(API26/27)・外部設定の安全性の修正。
        // v3.3-beta4（2026-12-14 の本人指定と ChatGPT 指示書）:
        //  - 「円」を削除（25 → 24 種類。保存値はスクワークルへ読み替え）。
        //  - 形の描画を作り直し（方式 A）。横長セルを「短辺のキャップ＋真ん中の
        //    長方形」で埋めるスタジアムを廃止し、等比の形は中央の正方形に
        //    等比でフィット。maximize の縦横別倍率もやめた。
        //  - 外部設定で追加したアプリの起動（API 33+ は
        //    getLaunchIntentSenderForPackage）・設定画面への表示・
        //    対応数の分母・プロセス再起動後の起動先の復元。
        //  - metadataStrategy は media_session のみ。normalizationProfile を削除。
        //  - 外部デザインのジャケ写の二重表示を解消。
        // v3.3（2026-12-14 の本人指定）:
        //  - デザインタブ: 「アニメーション」カードを廃止し、フェード切り替えを
        //    「表示」カードの中へ（One UI / M3 共通）。
        //  - 「歌詞の指定」を通常機能にし、ラボから「表示」カードの歌詞の設定へ。
        //  - 全面ジャケット: 「曲名の位置」を横並び3択に。
        //  - 全面ジャケット: 「ジャケット全体を表示（枠で切り抜かない）」を追加。
        //  - M3: 枠が円・星などの等比の形でも、曲名は通常の位置（左寄せ）に固定。
        // v3.3-beta5（2026-12-14 の本人指定と ChatGPT 指示書 1〜10 章）:
        //  - OFF にした音楽アプリを sessionActivity で開いていた不具合を修正。
        //  - API 30〜32 で外部追加アプリをストアへ誤誘導しない。
        //  - LastTrack.clear() の非同期競合（last_art.png の復活）を修正。
        //  - 起動先パッケージの復元順を整理（OFF・期限切れを除外）。
        //  - プライバシーポリシー（last_track_package・API 別のバックアップ・追記の統合）。
        // v3.3-beta6（2026-12-15 の本人指定と ChatGPT「v3.3-beta5 総合不具合修正指示」1〜11 章）:
        //  - テーマカラーを濃くする（ライト）の段の作り直し（見づらさの修正）。
        //  - 全面ジャケット: 幕の高さ・アーティスト名・「少し小さくする（角を尖らせる）」。
        //  - 完全初期化: last_music_package の削除漏れ・LastTrack.clear() の結果と再試行。
        //  - ウィジェットのタップを PlayerOpenActivity での実行時再検証に統一。
        //  - API レベル判定の一元化、Lint / CI の失敗条件、プライバシーポリシー・README。
        // v3.3-beta7（2026-12-15）:
        //  - fullReset と MediaSession metadata callback を同一ロック・世代番号で直列化。
        //  - callback を世代 / SessionToken / 登録IDで識別し、初期化前のイベントを拒否。
        //  - Receiver のフォールバック起動も PlayerOpenActivity の実行時再検証へ統一。
        //  - API 34 専用 system_* 色を values-v34 / values-night-v34 へ分離。
        // v3.3（正式版・2026-12-15。ChatGPT「v3.3 正式版に向けた修正指示」0〜11 章と本人指定）:
        //  - CrashActivity の戻るを OnBackPressedDispatcher へ（予測型戻る対応）。
        //  - WidgetPreviewView の findViewById 重複（CutPasteId）を整理。
        //  - POST_NOTIFICATIONS の API レベル判定（InlinedApi）を修正。
        //  - 完全初期化の削除失敗を検知（RemoteConfig / ShareCard / CrashStore /
        //    MusicNow）し、失敗した項目だけ再試行できるようにした。
        //  - ポップアップの外タップで閉じない、at Music のグラフ、モノクロの青み除去。
        // v3.3.1（2026-12-16）:
        //  - 歌詞が曲の途中で固まる問題を修正（片方未設置の成否判定・One UI の
        //    歌詞/バーの更新形式を1つに統一・アプリからホーム復帰時の再同期）。
        //  - at Music の通常画面・共有画面のグラフ矢印を各バーの上端に揃え、
        //    共有画面の最後の点の強制跳ね上げを削除。
        //  - 更新履歴・更新後ポップアップの URL をタップで開けるようにした。
        //  - 更新履歴から最新バージョンを確認できるようにした。
        //  - お知らせの許可ホストに docs.google.com / forms.gle / x.com / twitter.com を追加。
        //  - 引き継ぎファイル名の一意化と使用中管理（期限付き）の整理。
        //  - 外部設定の案内文・README・コメントの整合性を修正。
        // v3.3.3（2026-12-18・うめおにぎりさんの AQUOS R10 / Android 17 実機フィードバック）:
        //  - Material 3 版ウィジェットで歌詞のリアルタイム更新が止まる問題を修正
        //    （F-02 の実機再現: API 31+ は One UI・M3 とも歌詞もバーもサイズ別 map の
        //    updateAppWidget だけに統一し、単一レイアウトの partiallyUpdateAppWidget と
        //    混在させない）。
        //  - 再生/停止・前へ・次へボタンが無反応になる問題を修正（Android 17 の
        //    バックグラウンドブロードキャスト制限を避け、PendingIntent.getActivity で
        //    透明・即終了の中継 Activity「MediaActionActivity」から操作を実行する。
        //    履歴に残らないよう excludeFromRecents / noHistory / taskAffinity=""）。
        // v3.3.6:
        //  - at Music の再生カウント判定を「曲の長さの60%（取得できない・0以下は60秒）」に変更
        //  - 強制アップデートの下限指定 [from: X]（X以上を対象）を追加
        //  - JSON お知らせの showEveryLaunch（起動ごとに毎回表示）に対応
        //  - One UI 2×2 下部グラデ「自動」を反転（明るい→黒幕 / 暗い→白幕）
        //  - 更新ボタンから APK 直リンクでダウンロード
        //  - CrashActivity に「エラーをコピーして問い合わせを開く」ボタンを追加
        //  - 開発者オプション（隠し・SHA-256 ハッシュ照合・メモリ上の診断ログ）を追加
        //  - 楽天ミュージック（jp.co.rakuten.music）を標準対応アプリに追加
        // v4.0-beta0.0（2026-12-20・機能追加なしのコード整理版）:
        //  - デッドコード削除（旧 MorphIconButton / FloatingIsland / SizeChip、
        //    旧フェード後始末 settleAfterFade→hideFadeOverlay→hideFadeOverlayProvider、
        //    旧 AnnouncementGate.bodySegments 一式、Shapes.scallopPath、
        //    重複していた M3Canvas.averageLuminance など）
        //  - 未使用リソース（文字列32件・スタイル11件・色2件）を削除
        //  - 古い移行処理・互換分岐の整理（bg_mode 旧値移行、oneui_glass 移行、
        //    density の恒等計算、旧 steps、旧フェード速度、間奏フラグ、
        //    旧歌詞ディスクキャッシュ掃除、v3.3-beta1 外部設定フォーマット）
        //  - minSdk 26 で不要な SDK_INT 分岐を削除、mipmap-anydpi-v26 → mipmap-anydpi
        // v4.0-beta1.0（2026-12-20・機能追加）:
        //  - デザインタブ統合: 「デザイン / カスタム（Coming soon…）」切替＋デザイン選択カード（M3 / Others 分類）
        //    （M3: 標準・ぼかし・2色 / Others: One UI 標準・One UI ジャケットぼかし・円形・円形（丸ジャケ）・レコード・全面）
        //    選択した系統に応じて下の設定カードを動的に切替、デザインの系統を保存
        //  - おやすみタイマー（あと◯分 / あと◯曲、画面右上の月アイコン）
        //  - 多言語化（日本語 / English / 简体中文 / 한국어 / 端末に合わせる）＋日本語以外では歌詞まわりを非表示
        //  - アプリテーマ: ジャケット画像から抽出したカラーと連動（アルバムカラー、滑らかに補間）
        //  - at Music 刷新: カラフルなグラデーション背景＋高コントラストの M3 カード
        //  - for Tab ウィジェット（4×2〜の大型ウィジェット、日本語時のみ歌詞）
        //  - すれ違い共有（BLE、既定 OFF、匿名エフェメラルID＋楽曲ハッシュのみ・24時間で自動消去）
        //  - プライバシーポリシーを実装に合わせて更新
        versionCode = 70
        versionName = "4.0-beta1.0"
    }

    signingConfigs {
        if (fixedKey != null) {
            create("fixed") {
                storeFile = fixedKey
                storePassword = System.getenv("SIGNING_STORE_PASS")
                keyAlias = System.getenv("SIGNING_KEY_ALIAS")
                keyPassword = System.getenv("SIGNING_KEY_PASS")
            }
        }
    }

    buildTypes {
        debug {
            // 同じ鍵で署名しておくと、debug ビルド同士も上書きできる。
            if (fixedKey != null) signingConfig = signingConfigs.getByName("fixed")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // v3.2（セキュリティ監査）: 署名鍵が無いときに debug 鍵で署名しない。
            // 以前は debug 鍵へ落ちていたため、配布物が「別の鍵で署名された
            // リリース」になり、上書きインストールもできなかった。いまは
            // packageRelease の直前で止める（このファイルの下の doFirst）。
            if (fixedKey != null) signingConfig = signingConfigs.getByName("fixed")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    /**
     * v3.2-bate15: LRCLIB の正式なアプリ登録（`Lrclib-App-Id`）。
     *
     * LRCLIB はアプリごとに ID を発行している。まだ取得していないので
     * **空文字** が初期値（勝手に作らない・推測しない）。値を入れるときは
     * この1か所だけを変える:
     *  - `app/build.gradle.kts` の [LRCLIB_APP_ID] を直接書き換える
     *  - またはビルド時に `-PlrclibAppId=xxxx` / 環境変数 `LRCLIB_APP_ID` を渡す
     * 空のままなら `Lrclib-App-Id` は送らず、従来の User-Agent だけで通信する。
     * `Lrclib-Api-Key` は **絶対に埋め込まない**（取得もしない）。
     */
    val lrclibAppId: String = (
        (project.findProperty("lrclibAppId") as String?)
            ?: System.getenv("LRCLIB_APP_ID")
            ?: ""
        ).trim()

    /**
     * v3.3.2: `buildConfigField` は Java の文字列リテラルをそのまま書き出すため、
     * `"` や `\` が入ると生成クラスが壊れる（ビルドエラー）。値をエスケープする。
     * （ID はふつう英数とハイフンだが、環境変数からの取り込みなので安全側にする）
     */
    val lrclibAppIdEscaped: String = lrclibAppId
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\r", "\\r")

    defaultConfig {
        // v3.2-bate15: 歌詞の取得先（LRCLIB）に送るアプリID。空なら送らない。
        buildConfigField("String", "LRCLIB_APP_ID", "\"$lrclibAppIdEscaped\"")
    }

    // 2コア / 4GB のビルド環境では lintVital が R8 と同時に走ると
    // デーモンごと落ちるので、リリースビルドでは lint を別扱いにする。
    //
    // v3.3-beta6（指示書 1-7）: 以前は `abortOnError = false` で、CI の lint が
    // エラーを出しても成功扱いになっていた。いまは **エラーがあれば失敗** する。
    // Debug / Release の両方を CI で個別に走らせる（`.github/workflows/build.yml`
    // の「Lint (Debug)」「Lint (Release)」）ので、`checkReleaseBuilds` は false の
    // ままでよい（APK の組み立てと lintVital を同時に走らせない＝デーモン落ちを
    // 避ける）。警告はビルドを止めない（既存の警告と新規の誤りを混ぜないため）。
    lint {
        checkReleaseBuilds = false
        abortOnError = true
        warningsAsErrors = false
        // 既存の警告を「消す」ために無根拠な抑制を入れない。新しい警告は
        // `./gradlew :app:lintDebug` のレポートで確認できるようにしておく。
        checkDependencies = false
        /**
         * v3.3-beta6（指示書 1-7）: 既存のエラーだけをベースラインに記録し、
         * **新しく増えたエラーでは CI を失敗**させる。
         *
         * v3.3.3: ベースラインの実数（5件）に合わせてコメントを更新した。
         *  - `WidgetUpdater.kt` の `RemoteViews(map)`（API 31。実行時に API を
         *    見て分岐しており、lint が追えていない）… 1件
         *  - `styles.xml` の `android:windowLightNavigationBar`（API 27）… 2件
         *  - `widget_locked*.xml` の `android:tint`（`app:tint` 推奨）… 2件
         * `./gradlew :app:updateLintBaseline` で作り直せる。
         */
        baseline = file("lint-baseline.xml")
    }

    // v3.1-beta4: Robolectric で本物のレイアウトを描いて PNG に出す
    // （WidgetRenderTest）。リソースを読むにはこれが要る。
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

// v3.2（セキュリティ監査）: 署名鍵が見つからない release ビルドは、debug 鍵で
// ごまかさずに**安全に停止**する。CI では Secrets、ローカルでは
// SIGNING_KEYSTORE_PATH / SIGNING_STORE_PASS / SIGNING_KEY_ALIAS /
// SIGNING_KEY_PASS を渡すこと。
tasks.matching {
    it.name.startsWith("package") && it.name.endsWith("Release")
}.configureEach {
    doFirst {
        if (fixedKey == null) {
            throw GradleException(
                "release 署名鍵が設定されていません。SIGNING_KEYSTORE_PATH（または " +
                    "SIGNING_KEYSTORE_B64）と SIGNING_STORE_PASS / SIGNING_KEY_ALIAS / " +
                    "SIGNING_KEY_PASS を設定してください。debug 鍵での release 署名はしません。"
            )
        }
    }
}

tasks.withType<Test>().configureEach {
    // v3.2-bate3: 並列実行環境ではプロセス数（256）が埋まりやすく、テスト JVM が
    // "unable to create native thread" で落ちることがある。スレッドを増やさない
    // 設定（Serial GC・1 CPU 扱い・小さめのスタック）にしておく。
    maxHeapSize = "640m"
    // v3.2: CI や手元で全件を短時間で回したいときは -PtestParallel=2。
    // 既定は 1（このアプリのテストは画面を描くものが多く、同時に走らせすぎると
    // メモリとネイティブスレッドを食うため）。
    maxParallelForks = ((project.findProperty("testParallel") as String?)?.toIntOrNull() ?: 1)
        .coerceIn(1, 4)
    jvmArgs(
        "-XX:+UseSerialGC",
        "-XX:ActiveProcessorCount=1",
        "-Xss512k",
        "-XX:ReservedCodeCacheSize=96m"
    )
    // Robolectric はネイティブのフォント・ライブラリを一時フォルダに書き出す。
    // /tmp が小さい環境で「No space left on device」になるので、
    // ビルドディレクトリ側に置く。
    systemProperty("java.io.tmpdir", layout.buildDirectory.dir("tmp/robolectric").get().asFile.absolutePath)
    // v3.1-beta7: 実寸プレビューの出力先を外から指定できるように（WidgetRenderTest）。
    System.getProperty("widget.render.out")?.let { systemProperty("widget.render.out", it) }
    doFirst {
        layout.buildDirectory.dir("tmp/robolectric").get().asFile.mkdirs()
    }
    // ネットワークの無い環境では、あらかじめ落とした android-all の置き場を
    // ROBOLECTRIC_DEPS_DIR で渡す（CI などネットワークのある所では不要）。
    System.getenv("ROBOLECTRIC_DEPS_DIR")?.let {
        systemProperty("robolectric.offline", "true")
        systemProperty("robolectric.dependency.dir", it)
    }
}

dependencies {
    // v2.1-beta3: the whole app UI (main screen, settings sheet, settings screens)
    // is Jetpack Compose + Material 3 Expressive.
    //
    // v2.2-beta は material3:1.4.0-alpha14（compose 1.8 世代でビルドされた AAR）に
    // compose ui/foundation 1.9.4 を混ぜていたため、実機で起動直後に落ちた
    // （バイナリ非互換）。v2.1-beta3 では、決済 Now Bar v1.1/v1.2 が実機で正常に
    // 起動している組み合わせ（material3 1.4.0 正式版 + compose 1.8.2 / foundation 1.8.1）
    // に揃える。Expressive のテーマ・モーションは 1.4.0 では internal なので、
    // ComposeTheme.kt の ExpressiveMotion（同じバネ値）で自前実装している。
    implementation("androidx.compose.material3:material3:1.4.0")
    implementation("androidx.compose.ui:ui:1.8.2")
    implementation("androidx.compose.ui:ui-graphics:1.8.2")
    implementation("androidx.compose.foundation:foundation:1.8.1")
    implementation("androidx.activity:activity-compose:1.10.1")

    // The widget itself still draws with framework APIs only; these stay for the
    // legacy AppCompat theme + dynamic colour plumbing (AppTheme / WidgetApp).
    implementation("com.google.android.material:material:1.14.0")
    implementation("androidx.appcompat:appcompat:1.8.0")

    // バージョン比較（VersionCompare）のユニットテスト。
    testImplementation("junit:junit:4.13.2")

    // v3.1-beta4: 実コードレンダリング。本番と同じ RemoteViews を実際の
    // View に適用し、NATIVE グラフィックスで Bitmap に描いて PNG にする。
    // オフライン環境では ROBOLECTRIC_DEPS_DIR に android-all を置いておく。
    testImplementation("org.robolectric:robolectric:4.18.1")
}
