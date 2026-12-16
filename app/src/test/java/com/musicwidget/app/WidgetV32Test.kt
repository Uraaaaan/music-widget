package com.musicwidget.app

import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * v3.2（正式版）の仕様テスト。
 *
 *  1. at Music: 画面 OFF・Doze 相当の遅延でも、PlaybackState の位置・更新時刻・速度から
 *     実際に進んだ再生時間を数える。シーク・巻き戻し・速度変更・位置不明・
 *     セッション破棄では水増ししない。
 *  2. LRCLIB: 同じ曲の再生セッションで最大2リクエスト。429 / 503 のあとは
 *     セッション中に自動再試行しない。
 *  3. One UI 2×3 / 2×4 の歌詞は現在行だけ（1行）。
 *  4. プライバシーポリシーの全面更新（2026年12月10日）と、READMEの方針。
 *  5. セキュリティ: 応答サイズの上限・外部URLの検証・release 署名の安全停止。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WidgetV32Test {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    /** 集計は「いまの月」に入るので、nowMs は実時刻を基準にする。 */
    private val now: Long = System.currentTimeMillis()

    @After
    fun tearDown() {
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        NowPlaying.reset()
        LyricsRepository.resetForTest()
        LyricsRepository.resetCooldownForTest(context)
        WidgetPrefs.reset(context)
    }

    private fun source(path: String): String =
        File("src/main/java/com/musicwidget/app/$path").readText()

    private fun totalSeconds(): Long = MusicNowRepository.snapshot(
        context,
        MusicNowRepository.Period.Month(MusicNowRepository.monthKey())
    ).totalSeconds

    // ------------------------------------------------ 1. at Music / Doze --//

    @Test
    fun aThirtySecondDozeDelayCountsTheWholeThirtySeconds() {
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        // 0秒で0ms（基準）、30秒後に30秒進んだ位置。ティックが30秒遅れても
        // 「5秒を超える差分は捨てる」をしていないので、30秒ぶん数える。
        MusicNowRepository.observe(
            context, "Dozeの曲", "テスト", 240_000L, true, 0L,
            nowMs = now, elapsedMs = 10_000L
        )
        MusicNowRepository.observe(
            context, "Dozeの曲", "テスト", 240_000L, true, 30_000L,
            nowMs = now + 30_000L, elapsedMs = 40_000L
        )
        assertEquals(30L, totalSeconds())
    }

    @Test
    fun thePositionUpdateTimeExtendsTheObservation() {
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        // セッションは位置を 100秒 のまま更新しない（lastPositionUpdateTime が古い）。
        // 20秒経った観測では、その20秒を進んだものとして数える。
        MusicNowRepository.observe(
            context, "長い曲", "テスト", 300_000L, true, 100_000L,
            nowMs = now, elapsedMs = 5_000L,
            positionUpdatedAtMs = 5_000L, playbackSpeed = 1f
        )
        MusicNowRepository.observe(
            context, "長い曲", "テスト", 300_000L, true, 100_000L,
            nowMs = now + 20_000L, elapsedMs = 25_000L,
            positionUpdatedAtMs = 5_000L, playbackSpeed = 1f
        )
        assertEquals(20L, totalSeconds())
    }

    @Test
    fun aSeekForwardIsNotCounted() {
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        MusicNowRepository.observe(
            context, "シークの曲", "テスト", 300_000L, true, 0L,
            nowMs = now, elapsedMs = 1_000L
        )
        // 1秒後に 200秒へシーク（198秒は足さない）。
        MusicNowRepository.observe(
            context, "シークの曲", "テスト", 300_000L, true, 200_000L,
            nowMs = now + 1_000L, elapsedMs = 2_000L
        )
        assertEquals(0L, totalSeconds())
    }

    @Test
    fun aRewindIsNotCountedAndCountingResumesFromTheNewPosition() {
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        MusicNowRepository.observe(
            context, "巻き戻しの曲", "テスト", 300_000L, true, 0L,
            nowMs = now, elapsedMs = 1_000L
        )
        MusicNowRepository.observe(
            context, "巻き戻しの曲", "テスト", 300_000L, true, 10_000L,
            nowMs = now + 10_000L, elapsedMs = 11_000L
        )
        assertEquals(10L, totalSeconds())
        // 3秒へ巻き戻す（7秒は引かない）。
        MusicNowRepository.observe(
            context, "巻き戻しの曲", "テスト", 300_000L, true, 3_000L,
            nowMs = now + 11_000L, elapsedMs = 12_000L
        )
        assertEquals(10L, totalSeconds())
        // そこから1秒進んだら、また数える。
        MusicNowRepository.observe(
            context, "巻き戻しの曲", "テスト", 300_000L, true, 4_000L,
            nowMs = now + 12_000L, elapsedMs = 13_000L
        )
        assertEquals(11L, totalSeconds())
    }

    @Test
    fun aFasterPlaybackSpeedCountsThePositionProgress() {
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        MusicNowRepository.observe(
            context, "速度変更の曲", "テスト", 300_000L, true, 0L,
            nowMs = now, elapsedMs = 1_000L,
            positionUpdatedAtMs = 1_000L, playbackSpeed = 2f
        )
        MusicNowRepository.observe(
            context, "速度変更の曲", "テスト", 300_000L, true, 0L,
            nowMs = now + 10_000L, elapsedMs = 11_000L,
            positionUpdatedAtMs = 1_000L, playbackSpeed = 2f
        )
        // 10秒の観測間隔で 2倍速 → 20秒進んだ（水増しではなく実際の再生位置）。
        assertEquals(20L, totalSeconds())
    }

    @Test
    fun anUnknownPositionNeverInflatesTheTime() {
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        // PlaybackState の位置が取れない（-1）。時計の差で水増ししない。
        for (step in 0..10) {
            MusicNowRepository.observe(
                context, "位置不明の曲", "テスト", 240_000L, true, -1L,
                nowMs = now + step * 10_000L,
                elapsedMs = 1_000L + step * 10_000L
            )
        }
        assertEquals(0L, totalSeconds())
    }

    @Test
    fun losingTheSessionAddsNothingAfterTheLastObservation() {
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        MusicNowRepository.observe(
            context, "破棄される曲", "テスト", 300_000L, true, 0L,
            nowMs = now, elapsedMs = 1_000L
        )
        MusicNowRepository.observe(
            context, "破棄される曲", "テスト", 300_000L, true, 10_000L,
            nowMs = now + 10_000L, elapsedMs = 11_000L
        )
        assertEquals(10L, totalSeconds())
        // そのあとセッションが破棄された（観測できない時間は足さない）。
        MusicNowRepository.onSessionLost(context, nowMs = now + 200_000L, elapsedMs = 200_000L)
        assertEquals(10L, totalSeconds())
    }

    @Test
    fun theSameMetadataResentDoesNotDoubleCount() {
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        MusicNowRepository.onTrackChanged(context, "再送の曲", "テスト", null, 240_000L,
            nowMs = now, elapsedMs = 1_000L)
        for (step in 0..10) {
            MusicNowRepository.observe(
                context, "再送の曲", "テスト", 240_000L, true, step * 1_000L,
                nowMs = now + step * 1_000L, elapsedMs = 1_000L + step * 1_000L
            )
            // 同じ曲のメタデータが何度も再送される。
            MusicNowRepository.onTrackChanged(context, "再送の曲", "テスト", null, 240_000L,
                nowMs = now + step * 1_000L, elapsedMs = 1_000L + step * 1_000L)
        }
        assertEquals(10L, totalSeconds())
    }

    @Test
    fun theFractionalRemainderSurvivesATrackChange() {
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        // 0.7秒ぶん聴いて曲が変わる。
        MusicNowRepository.observe(
            context, "端数の曲", "テスト", 240_000L, true, 0L,
            nowMs = now, elapsedMs = 1_000L
        )
        MusicNowRepository.observe(
            context, "端数の曲", "テスト", 240_000L, true, 700L,
            nowMs = now + 700L, elapsedMs = 1_700L
        )
        MusicNowRepository.onTrackChanged(context, "次の曲", "テスト", null, 240_000L,
            nowMs = now + 700L, elapsedMs = 1_700L)
        // 同じ曲にもう一度戻って 0.5 秒聴くと、端数がたまって 1秒になる。
        MusicNowRepository.observe(
            context, "端数の曲", "テスト", 240_000L, true, 0L,
            nowMs = now + 10_000L, elapsedMs = 10_000L
        )
        MusicNowRepository.observe(
            context, "端数の曲", "テスト", 240_000L, true, 500L,
            nowMs = now + 10_500L, elapsedMs = 10_500L
        )
        assertEquals(1L, totalSeconds())
    }

    // --------------------------------------------- 2. LRCLIB の上限 --//

    @Test
    fun theSessionRetryMachineryIsGoneAndTheLimitIsTwo() {
        val src = source("Lyrics.kt")
        assertFalse("bumpRetry が残っている", src.contains("fun bumpRetry"))
        assertFalse("retryCounts が残っている", src.contains("retryCounts"))
        assertFalse("MAX_RETRIES が残っている", src.contains("MAX_RETRIES"))
        assertFalse(
            "クールダウン後に同じ曲を投げ直している",
            src.contains("main.postDelayed({\n                    if (currentKey == k) maybeFetch(app, force = true)")
        )
        assertEquals(2, LyricsSource.MAX_REQUESTS_PER_SESSION)
        // v3.2.1: セッション（曲ごと）の状態で「試行済み」「送った回数」
        // 「429/503」を管理する（v3.2 の sessionAttempted 等の変数から移した）。
        assertTrue("FetchSession が無い", src.contains("class FetchSession"))
        for (token in listOf("fetchSession.attempted", "fetchSession.requests", "fetchSession.rateLimited")) {
            assertTrue("$token が無い", src.contains(token))
        }
    }

    @Test
    fun aCooldownStopsEveryNewSongBeforeAnyRequest() {
        LyricsRepository.resetCooldownForTest(context)
        val now = 2_000_000L
        LyricsRepository.beginCooldown(context, 60_000L, now)
        // クールダウン中は、別の曲でも http を送らない（sender まで届かない）。
        var sent = 0
        val reply = LyricsRepository.request(
            context,
            "https://lrclib.net/api/get?track_name=x",
            nowMs = now + 1_000L,
            sender = { sent++; LyricsRepository.Reply(200, "{}", null) }
        )
        assertNull(reply)
        assertEquals(0, sent)
    }

    @Test
    fun fetchLyricsNeverExceedsTwoRequestsEvenWhenBothMiss() {
        val calls = ArrayList<String>()
        LyricsRepository.fetchLyrics("曲", "歌手", "", 0L) { url ->
            calls += url
            null
        }
        assertEquals(2, calls.size)
        assertTrue(calls[0].contains("/api/get"))
        assertTrue(calls[1].contains("/api/search"))
    }

    // -------------------------------------- 3. One UI の歌詞は1行 --//

    @Test
    fun oneUiTwoRowSizesUseTheCurrentLyricLineOnly() {
        val src = source("WidgetUpdater.kt")
        assertTrue(
            "One UI の2行サイズで現在行だけになっていない",
            src.contains("val lyricRows = if (m3) 2 else 1")
        )
        assertFalse(
            "One UI の 2×3 / 2×4 で3行を使っている",
            src.contains("variant.heightDp >= 150f) 3 else 2")
        )
        // Lrc.window の shown=1 は前も次も返さない。
        val lines = Lrc.parse("[00:01.00]前\n[00:02.00]現在\n[00:03.00]次")
        val window = Lrc.window(lines, 2_500L, shown = 1)
        assertNotNull(window)
        assertEquals("現在", window!!.current)
        assertEquals("", window.prev)
        assertEquals("", window.next)
    }

    // --------------------------------- 4. プライバシーポリシー --//

    @Test
    fun thePrivacyPolicyIsTheNewOne() {
        assertEquals("最終更新日：2026年12月16日", context.getString(R.string.privacy_updated))
        assertEquals("プライバシーポリシー", context.getString(R.string.privacy_title))
        assertEquals("扱うデータ・保存先・外部送信", context.getString(R.string.privacy_subtitle))
        val body = context.getString(R.string.privacy_body)
        // 見出し（8節）がすべて入っている。
        for (heading in listOf(
            "1. 取得・利用する情報",
            "2. 外部サービスへの通信",
            "3. 情報の共有について",
            "4. 情報の保存と管理",
            "5. 情報の削除",
            "6. 第三者サービスについて",
            "7. 広告およびアクセス解析について",
            "8. プライバシーポリシーの変更"
        )) {
            assertTrue("見出しが無い: $heading", body.contains(heading))
        }
        // 今回の実装に合わせた必須の記載。
        for (phrase in listOf(
            "同じ曲の連続した再生セッション中に送信するHTTPリクエストは最大2回",
            "HTTP 429または503を受け取った場合は、その取得処理を中止します",
            "Unixエポックミリ秒の期限情報のみ",
            "完全初期化でも削除されません",
            "保存から30日を経過したものは、次回のアプリ起動時に自動で削除されます",
            "共有画像にアルバムアートは含まれません",
            // v3.3: 外部設定データの取得（署名検証・実行コードなし）は標準機能。
            "2-4. 外部設定データの自動取得",
            "本アプリは外部から実行コードを取得・実行せず、設定データのみを取得します",
            "v3.3では外部設定は標準機能であり、利用者によるON/OFF操作や手動更新は必要ありません",
            "アプリを開いている間の6時間ごとの定期確認"
        )) {
            assertTrue("記載が無い: $phrase", body.contains(phrase))
        }
        // 古い「即時削除」「自動送信」の断定が残っていない。
        assertFalse(body.contains("アプリの起動時に自動で削除します。\n\n設定画面の"))
    }

    @Test
    fun theReadmeFollowsTheNewPolicy() {
        val readme = File("../README.md").readText()
        // v3.3-beta1 の版番号と、強制アップデートを使わない方針。
        assertTrue(readme.contains("versionCode = 63"))
        assertTrue(readme.contains("3.3"))
        // 30日の自動削除は「次回の起動時」と正確に書く。
        assertTrue(
            readme.contains("保存から30日を経過した後、次回のアプリ起動時に自動削除されます")
        )
        // エラーログの削除場所。
        assertTrue(readme.contains("設定 > その他 > リセット > エラーログを削除"))
        // ビルド環境。
        for (version in listOf("8.13.2", "8.13", "2.2.20", "compileSdk | 36", "minSdk | 26", "targetSdk | 35")) {
            assertTrue("ビルド環境に $version が無い", readme.contains(version))
        }
        // 著作権の未許諾。
        assertTrue(readme.contains("利用許諾は確認できていません"))
        // bate の存在（過去の版の名前）は載せない。
        assertFalse("README に bate が残っている", readme.lowercase().contains("bate"))
    }

    // ------------------------------- 4d. v3.2 の更新ポップアップ文面 --//

    @Test
    fun theUpdateDialogHasTheNewBoldTitleAndChangeList() {
        // タイトルは **v3.2へ更新しました**（太字はスパンにする）。
        val title = context.getString(R.string.update_dialog_title, BuildConfig.VERSION_NAME)
        assertEquals("**v" + BuildConfig.VERSION_NAME + "へ更新しました**", title)
        assertEquals("v" + BuildConfig.VERSION_NAME + "へ更新しました", BoldText.annotated(title).text)
        assertTrue(BoldText.annotated(title).spanStyles.isNotEmpty())
        // 本文（v3.1.4 からの説明）は出さない。
        assertEquals("", context.getString(R.string.update_dialog_body))

        // 変更点は指定どおり（●見出し＋・項目、見出しだけ太字）。
        val changes = context.getString(R.string.update_32_changes)
        val expected = listOf(
            "●**よりシンプルなUIへ**",
            "・UIを刷新",
            "・適切な文章量へ",
            "・見つけやすい設定項目",
            "●**待ちに待った新機能**",
            "・一部のOneUIウィジェットを刷新",
            "・「at Music」の提供開始",
            "・歌詞の表示に対応",
            "●**プライバシーを配慮した設計へ**",
            "・リセット機能を強化",
            "・プライバシーポリシーの全面刷新",
            "・セキュリティ機能を追加",
            "・細かなバグを改善"
        )
        for (line in expected) assertTrue("変更点に無い: $line", changes.contains(line))
        val annotated = BoldText.annotated(changes)
        assertFalse("** が残っている", annotated.text.contains("**"))
        // 3つの見出しだけが太字。
        assertEquals(3, annotated.spanStyles.size)
        assertEquals("よりシンプルなUIへ", annotated.text.substring(
            annotated.spanStyles[0].start, annotated.spanStyles[0].end
        ))
    }

    @Test
    fun theSettingsUpdatePopupShowsTheReleaseNotesFromGitHub() {
        // 「更新があります」をタップした先は、GitHub のリリース本文を
        // UpdateChecker.summary で（制御タグを除いて）出す。
        val body = """
            [必須]
            [min: 3.2]
            ●Music widget v3.2を公開しました
            セキュリティ・プライバシーの強化と新機能のため、今回のアップデートは必須です

            ●新UI・新ウィジェット
            ・UIをよりシンプルに変更しました
            ・ウィジェットの歌詞表示に対応しました
            ・新サービス「at Music」を追加しました
            ・OneUIのウィジェットを刷新しました

            ●その他
            ・セキュリティを強化しました
            ・プライバシーを考えた設計に変更しました
            ・プライバシーポリシーを更新しました
            ・細かなバグを解消しました
        """.trimIndent()
        val summary = UpdateChecker.summary(body)
        assertTrue(summary.contains("●Music widget v3.2を公開しました"))
        assertTrue(summary.contains("●新UI・新ウィジェット"))
        assertTrue(summary.contains("・新サービス「at Music」を追加しました"))
        assertTrue(summary.contains("・細かなバグを解消しました"))
        assertFalse("制御タグが残っている", summary.contains("[必須]") || summary.contains("[min:"))
        assertFalse("** が入っている", summary.contains("**"))
        // 設定のカードは state.update（GitHub の本文）をそのままダイアログへ渡す。
        val src = source("SettingsScreens.kt")
        assertTrue(src.contains("update = availableUpdate"))
        // 太字対応の UpdateAvailableDialog が summary を表示する。
        val notice = source("UpdateNotice.kt")
        // v3.3: Markdown の表示色（テーマ色）も一緒に渡す。
        assertTrue(notice.contains("BoldText.annotated(summary, BoldText.rememberMarkdownStyle())"))
        assertTrue(notice.contains("UpdateChecker.summary(update.body)"))
    }

    // ------------------------------------- 4e. 右下の丸ボタンの大きさ --//

    @Test
    fun theDockButtonMatchesTheTabBarInnerSizeAndKeepsItsShadow() {
        val src = source("AppRoot.kt")
        // 左のタブバーの内枠（MainTabItem の 52dp）と同じ。
        assertEquals(52f, DOCK_ACTION_SIZE.value)
        assertTrue(src.contains(".size(DOCK_ACTION_SIZE)"))
        // v3.2.2: バーとボタンは 12dp あけて、塊ごと中央に置く。
        assertTrue(src.contains("spacedBy(12.dp, Alignment.CenterHorizontally)"))
        assertTrue(src.contains("padding(start = 16.dp, end = 16.dp"))
        assertTrue(src.contains("shadowElevation = 14.dp"))
        assertFalse("丸ボタンをクリップしている", src.contains(".size(DOCK_ACTION_SIZE)\n            .clip("))
        // アイコンも内枠に合わせて小さくする（60dp の 43% のままにしない）。
        assertTrue(src.contains("DOCK_ACTION_SIZE * 0.43f"))
    }

    // --------------------------- 4c. 設定の「更新があります」 --//

    @Test
    fun theSettingsSheetShowsTheUpdateCardOnlyWhenThereIsOne() {
        val src = source("SettingsScreens.kt")
        // 新しい版があるときだけ、最上位（index = 0）に出す。
        assertTrue(src.contains("val updateExtra = if (availableUpdate != null) 1 else 0"))
        assertTrue(src.contains("if (availableUpdate != null) {"))
        assertTrue(src.contains("title = stringRes(R.string.update_available_item)"))
        assertTrue(src.contains("index = 0\n                ) { showUpdateDialog = true }"))
        // 押したら既存の更新ダイアログ（太字対応）を出す。
        assertTrue(src.contains("if (showUpdateDialog && availableUpdate != null) {"))
        assertTrue(src.contains("UpdateAvailableDialog("))
        assertTrue(src.contains("currentVersion = BuildConfig.VERSION_NAME"))
        // 文言。
        assertEquals("更新があります", context.getString(R.string.update_available_item))
        assertEquals(
            "v3.2 が利用できます",
            context.getString(R.string.update_available_item_subtitle, "3.2")
        )
    }

    // ------------------------------------- 4b. **太字** の安全なパース --//

    @Test
    fun boldMarkersBecomeSpansAndNothingElse() {
        val annotated = BoldText.annotated("・**太字**と**次**の行")
        assertEquals("・太字と次の行", annotated.text)
        assertEquals(2, annotated.spanStyles.size)
        val first = annotated.spanStyles[0]
        assertEquals(1, first.start)
        assertEquals(3, first.end)
        assertEquals(
            androidx.compose.ui.text.font.FontWeight.Bold,
            first.item.fontWeight
        )
        // 見出しの `**` は文字として残らない。
        assertFalse(annotated.text.contains("**"))
    }

    @Test
    fun htmlScriptsAndUnclosedMarkersStayPlainText() {
        // HTML はタグとして解釈しない（太字にもしない）。
        val html = BoldText.annotated("<b>タグ</b> **これは太字**")
        assertEquals("<b>タグ</b> これは太字", html.text)
        assertEquals(1, html.spanStyles.size)
        assertTrue(html.spanStyles[0].start >= "<b>タグ</b> ".length)
        // スクリプトもただの文字。
        val script = BoldText.annotated("<script>alert(1)</script>")
        assertEquals("<script>alert(1)</script>", script.text)
        assertTrue(script.spanStyles.isEmpty())
        // 閉じていない ** は記号のまま。
        val unclosed = BoldText.annotated("閉じていない **")
        assertEquals("閉じていない **", unclosed.text)
        assertTrue(unclosed.spanStyles.isEmpty())
        // 空の **** は記号のまま。
        assertEquals("****", BoldText.annotated("****").text)
    }

    @Test
    fun boldParsingIsBounded() {
        val huge = "a".repeat(BoldText.MAX_INPUT_CHARS + 5_000)
        assertEquals(BoldText.MAX_INPUT_CHARS, BoldText.annotated(huge).text.length)
        // 3か所の範囲が正しい。
        assertEquals(listOf(1..2, 4..5, 7..8), BoldText.boldRanges("a**ab**c**de**f**gh**"))
    }

    @Test
    fun theChangelogUsesBoldForTheImportantItems() {
        val changes = context.getString(R.string.update_32_changes)
        assertTrue("太字の指定が無い", changes.contains("**"))
        val annotated = BoldText.annotated(changes)
        assertTrue("太字が1つも無い", annotated.spanStyles.isNotEmpty())
        assertFalse("** が文字として残っている", annotated.text.contains("**"))
    }

    // ------------------------------------------ 5. セキュリティ --//

    @Test
    fun externalUrlsAreLimitedToHttpsAndKnownHosts() {
        assertEquals(
            "https://github.com/Uraaaaan/music-widget/releases/tag/v3.2",
            SafeInput.safeHttpsUrl(
                "https://github.com/Uraaaaan/music-widget/releases/tag/v3.2",
                setOf("github.com", "www.github.com")
            )
        )
        assertNull(SafeInput.safeHttpsUrl("http://github.com/x", setOf("github.com")))
        assertNull(SafeInput.safeHttpsUrl("https://evil.example/x", setOf("github.com")))
        assertNull(SafeInput.safeHttpsUrl("https://github.com.evil.example/x", setOf("github.com")))
        assertNull(SafeInput.safeHttpsUrl("https://user@github.com/x", setOf("github.com")))
        assertNull(SafeInput.safeHttpsUrl("javascript:alert(1)", setOf("github.com")))
    }

    @Test
    fun hugeResponsesAreCutAtTheLimit() {
        val long = "a".repeat(10_000)
        val cut = SafeInput.readLimited(long.reader(), 1_000)
        assertEquals(1_000, cut.length)
    }

    @Test
    fun theManifestKeepsTheNeededComponentsAndBlocksCleartext() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:usesCleartextTraffic=\"false\""))
        // v3.3-beta1: 自動バックアップは at Music の履歴だけを対象に有効。
        assertTrue(manifest.contains("android:allowBackup=\"true\""))
        assertTrue(manifest.contains("@xml/data_extraction_rules"))
        assertTrue(manifest.contains("@xml/full_backup_content"))
        // 通知リスナーは BIND_NOTIFICATION_LISTENER_SERVICE の権限付きで公開。
        assertTrue(manifest.contains("android.permission.BIND_NOTIFICATION_LISTENER_SERVICE"))
        // クラッシュ画面・操作レシーバー・FileProvider は非公開。
        assertTrue(manifest.contains("android:name=\".CrashActivity\"\n            android:exported=\"false\""))
        assertTrue(manifest.contains("android:name=\".MediaActionReceiver\"\n            android:exported=\"false\""))
        // INTERNET と POST_NOTIFICATIONS 以外の危険な権限を持たない。
        assertFalse(manifest.contains("READ_EXTERNAL_STORAGE"))
        assertFalse(manifest.contains("WRITE_EXTERNAL_STORAGE"))
        assertFalse(manifest.contains("<uses-permission android:name=\"android.permission.REQUEST_INSTALL_PACKAGES\""))
        assertFalse(manifest.contains("<uses-permission android:name=\"android.permission.WAKE_LOCK\""))
    }

    @Test
    fun releaseBuildsStopWithoutTheFixedSigningKey() {
        val gradle = File("build.gradle.kts").readText()
        // debug 鍵へのフォールバックが無い。
        assertFalse(
            "release が debug 鍵で署名される",
            gradle.contains("else signingConfig = signingConfigs.getByName(\"debug\")")
        )
        assertTrue("署名鍵が無いときの停止が無い", gradle.contains("release 署名鍵が設定されていません"))
        assertTrue(gradle.contains("package") && gradle.contains("endsWith(\"Release\")"))
    }

    @Test
    fun theDependencySecurityToolingIsConfigured() {
        assertTrue(File("../.github/dependabot.yml").isFile)
        val dependabot = File("../.github/dependabot.yml").readText()
        assertTrue(dependabot.contains("package-ecosystem: \"gradle\""))
        assertTrue(dependabot.contains("package-ecosystem: \"github-actions\""))
        assertTrue(dependabot.contains("interval: \"weekly\""))
        val gradle = File("build.gradle.kts").readText()
        assertTrue(gradle.contains("org.owasp.dependencycheck"))
        assertTrue(gradle.contains("dependencyCheck"))
        // NVD の API キーは環境変数から読む（直書きしない）。
        assertTrue(gradle.contains("NVD_API_KEY"))
        val workflow = File("../.github/workflows/build.yml").readText()
        assertTrue(workflow.contains("dependencyCheckAnalyze"))
        assertTrue(workflow.contains("NVD_API_KEY"))
        assertTrue(workflow.contains("contents: read"))
    }

    @Test
    fun theVersionIsTheFinalThreePointTwo() {
        assertEquals(63, BuildConfig.VERSION_CODE)
        assertEquals("3.3.1", BuildConfig.VERSION_NAME)
        assertEquals(
            "MusicWidget/" + BuildConfig.VERSION_NAME + " (https://github.com/Uraaaaan/music-widget)",
            LyricsSource.userAgent()
        )
    }
}
