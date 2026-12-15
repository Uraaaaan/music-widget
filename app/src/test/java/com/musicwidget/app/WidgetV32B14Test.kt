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
 * v3.2-bate14（公開前の最終調整）の仕様テスト。
 *
 *  1. LRCLIB の `Retry-After` をクールダウンで管理（切り詰めない・寝ない・最大2回）
 *  2. バージョン比較をセマンティックバージョニング（`bate` 表記）へ
 *  3. 更新確認先を `Uraaaaan/music-widget` に統一
 *  4. クラッシュ診断情報の削除・30日の自動削除
 *  5. 共有画像キャッシュの7日・完全初期化での削除
 *  6. 完全初期化の対象
 *  7. at Music の初期値 OFF（既存利用者は ON を維持）
 *  8. M3 の独立した「アニメーション」カード・M3 の歌詞は現在行だけ
 *  9. at Music 画面のジャケ写なし・歌詞が止まる問題の3つの修正
 * 10. README / プライバシーポリシー / .gitignore の最終照合
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WidgetV32B14Test {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @After
    fun tearDown() {
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        NowPlaying.reset()
        WidgetTransition.resetForTest()
        LyricsRepository.resetForTest()
        LyricsRepository.resetCooldownForTest(context)
        CrashStore.delete(context)
        ShareCard.clear(context)
        WidgetPrefs.reset(context)
    }

    private fun source(path: String): String =
        File("src/main/java/com/musicwidget/app/$path").readText()

    // ------------------------------------------ 1. Retry-After のクールダウン --//

    @Test
    fun retryAfterIsNotTruncatedToThirtySeconds() {
        // v3.2-bate14: サーバーの指示（10分）を 30秒に丸めない。
        assertEquals(600_000L, LyricsSource.retryAfterMs("600", 0L))
        assertEquals(3_600_000L, LyricsSource.retryAfterMs("3600", 0L))
        assertEquals(5_000L, LyricsSource.retryAfterMs("5", 0L))
        // 読めない・不正なヘッダーは null（呼び出し側が保守的に1秒待つ）。
        assertNull(LyricsSource.retryAfterMs("", 0L))
        assertNull(LyricsSource.retryAfterMs("soon", 0L))
        assertNull(LyricsSource.retryAfterMs(null, 0L))
    }

    @Test
    fun aLongWaitIsDeferredInsteadOfShortened() {
        // 30秒を超える指示は「待たずに中止」の対象（切り詰めて早く叩かない）。
        assertTrue(LyricsSource.exceedsMaxWait(30_001L))
        assertTrue(LyricsSource.exceedsMaxWait(600_000L))
        assertFalse(LyricsSource.exceedsMaxWait(30_000L))
        assertFalse(LyricsSource.exceedsMaxWait(1_000L))
        assertEquals(30_000L, LyricsSource.MAX_RETRY_WAIT_MS)
        // v3.2: 自動再試行は廃止し、セッションあたりのリクエスト上限は2回。
        assertEquals(2, LyricsSource.MAX_REQUESTS_PER_SESSION)
    }

    @Test
    fun theWaitGetsUpToThirtyPercentOfJitter() {
        // 指定時間「以上」待つ（0〜30% のばらつきを足す）。
        assertEquals(5_000L, LyricsSource.jitteredWaitMs(5_000L, 0.0))
        assertEquals(5_000L + 1_500L, LyricsSource.jitteredWaitMs(5_000L, 1.0))
        val middle = LyricsSource.jitteredWaitMs(5_000L, 0.5)
        assertTrue("指定時間より短い", middle >= 5_000L)
        assertTrue("ばらつきが30%を超えている", middle <= 6_500L)
        // 0 はそのまま 0（すぐ再試行）。
        assertEquals(0L, LyricsSource.jitteredWaitMs(0L, 1.0))
        // 範囲外の random は丸める。
        assertEquals(6_500L, LyricsSource.jitteredWaitMs(5_000L, 9.0))
        assertEquals(5_000L, LyricsSource.jitteredWaitMs(5_000L, -3.0))
    }

    @Test
    fun theCooldownBlocksNewRequestsUntilItEnds() {
        LyricsRepository.resetCooldownForTest(context)
        val now = 1_000_000L
        assertFalse(LyricsRepository.isCoolingDown(context, now))
        val due = LyricsRepository.beginCooldown(context, 5_000L, now)
        assertTrue(due >= now + 5_000L)
        assertTrue("クールダウンが始まっていない", LyricsRepository.isCoolingDown(context, now))
        assertTrue(LyricsRepository.cooldownRemainingMs(context, now) >= 5_000L)
        // 明けたら送ってよい。
        assertFalse(LyricsRepository.isCoolingDown(context, due + 1L))
        assertEquals(0L, LyricsRepository.cooldownRemainingMs(context, due + 1L))
    }

    @Test
    fun aTenMinuteInstructionIsKeptAsItIs() {
        // 30秒で切り詰めず、10分をそのままクールダウンにする（この再生では待たない）。
        LyricsRepository.resetCooldownForTest(context)
        val now = 1_000_000L
        val due = LyricsRepository.beginCooldown(context, 600_000L, now)
        assertTrue("上限で切り詰めている", due >= 600_000L)
        assertTrue(LyricsRepository.cooldownRemainingMs(context, now) >= 600_000L)
        assertTrue(LyricsSource.exceedsMaxWait(LyricsRepository.cooldownRemainingMs(context, now)))
    }

    @Test
    fun theRequestDoesNotSleepOnTheThread() {
        val src = source("Lyrics.kt")
        val request = src.substringAfter("internal fun request(")
            .substringBefore("private fun send(url: String): Reply?")
        // 待つのは時刻（クールダウン）だけ。スレッドを寝かせない。
        assertFalse("スレッドを寝かせている", request.contains("Thread.sleep"))
        assertTrue("クールダウンを使っていない", request.contains("beginCooldown"))
        assertTrue("クールダウン中でも送っている", request.contains("isCoolingDown(context, nowMs)"))
        // v3.2: 429 / 503 のあとの自動再試行（bumpRetry / MAX_RETRIES）は廃止。
        // 同じ曲の再生セッションでは最大2リクエストで、セッション内の再試行はしない。
        assertFalse("自動再試行が残っている", src.contains("bumpRetry"))
        assertFalse(src.contains("LyricsSource.MAX_RETRIES"))
        assertTrue(src.contains("LyricsSource.MAX_REQUESTS_PER_SESSION"))
        // v3.2.1: 試行状態は曲ごとの FetchSession が持つ。
        assertTrue("セッションの試行状態が無い", src.contains("fetchSession.attempted"))
        assertTrue("429 / 503 の判定が無い", src.contains("LyricsSource.isRetryable"))
    }

    // ------------------------------------- 2. バージョン比較（セマンティック） --//

    @Test
    fun betasAreComparedLikeSemanticVersions() {
        // 指示書の必須5件。
        assertTrue("3.2-bate14 > 3.2-bate13", UpdateChecker.isNewer("3.2-bate14", "3.2-bate13"))
        assertTrue("3.2.0 > 3.2-bate13", UpdateChecker.isNewer("3.2.0", "3.2-bate13"))
        assertTrue("3.2-bate13 > 3.1.4", UpdateChecker.isNewer("3.2-bate13", "3.1.4"))
        assertTrue("3.2.1 > 3.2.0", UpdateChecker.isNewer("3.2.1", "3.2.0"))
        assertTrue("3.10.0 > 3.9.9", UpdateChecker.isNewer("3.10.0", "3.9.9"))
        // 同じ版・古い版は「新しくない」。
        assertFalse(UpdateChecker.isNewer("3.2-bate14", "3.2-bate14"))
        assertFalse(UpdateChecker.isNewer("3.2-bate13", "3.2-bate14"))
        assertFalse(UpdateChecker.isNewer("3.2-bate13", "3.2.0"))
        // `v` 付き・`beta` 表記も同じ規則。
        assertTrue(UpdateChecker.isNewer("v3.2-bate10", "v3.2-bate9"))
        assertTrue(UpdateChecker.isNewer("3.2.0-beta.2", "3.2.0-beta.1"))
        assertFalse(UpdateChecker.isNewer("3.2.0-beta.2", "3.2.0"))
    }

    @Test
    fun theParsedVersionSeparatesCoreAndPrerelease() {
        val beta = UpdateChecker.parseVersion("v3.2-bate13")
        assertNotNull(beta)
        assertEquals(listOf(3, 2, 0), beta!!.core)
        assertEquals(listOf("bate13"), beta.pre)
        val release = UpdateChecker.parseVersion("3.2")
        assertEquals(listOf(3, 2, 0), release!!.core)
        assertTrue("リリース版にプレリリースが付いている", release.pre.isEmpty())
        // ビルド情報は比べない。
        assertEquals(listOf(3, 2, 1), UpdateChecker.parseVersion("3.2.1+build.9")!!.core)
        assertNull(UpdateChecker.parseVersion(""))
    }

    @Test
    fun controlTagsStillUseTheSameComparison() {
        // [min: 3.2-bate14] は 3.2-bate13 より新しい版を要求する。
        assertTrue(UpdateChecker.forceRequired("[min: 3.2-bate14]", "3.2-bate13"))
        assertFalse(UpdateChecker.forceRequired("[min: 3.2-bate13]", "3.2-bate14"))
        assertTrue(UpdateChecker.forceRequired("[必須]", "3.2-bate14"))
    }

    // ------------------------------------------ 3. 更新確認先の統一 --//

    @Test
    fun theUpdateCheckPointsAtThePublicRepository() {
        assertEquals("Uraaaaan/music-widget", UpdateChecker.REPO)
        assertEquals(
            "https://api.github.com/repos/Uraaaaan/music-widget/releases/latest",
            UpdateChecker.API_URL
        )
        assertEquals(
            "https://github.com/Uraaaaan/music-widget/releases",
            UpdateChecker.RELEASES_URL
        )
    }

    @Test
    fun noExecutionCodeRefersToTheOldRepository() {
        val dir = File("src/main/java/com/musicwidget/app")
        val offenders = dir.listFiles { file -> file.extension == "kt" }
            ?.filter { it.readText().contains("apple-music-oneui-widget") }
            ?.map { it.name }
            .orEmpty()
        assertTrue("旧リポジトリを参照している: $offenders", offenders.isEmpty())
    }

    @Test
    fun theDialogOpensThePublicRepository() {
        // html_url が空でも、公開リポジトリのリリース一覧に落とす。
        val json = """
            {"tag_name":"v3.2-bate14","body":"テスト","html_url":""}
        """.trimIndent()
        val info = UpdateChecker.parse(json, "3.2-bate13")
        assertNotNull(info)
        assertEquals("https://github.com/Uraaaaan/music-widget/releases", info!!.htmlUrl)
    }

    // ------------------------------------- 4. クラッシュ診断情報の削除・30日 --//

    @Test
    fun deletingTheDiagnosticsRemovesTheFileAndTheEmptyFolder() {
        val saved = CrashStore.save(context, "3.2-bate14", "java.lang.RuntimeException: boom")
        assertTrue(saved)
        val dir = File(context.filesDir, "crash")
        assertTrue("保存されていない", File(dir, "last-crash.txt").isFile)
        assertTrue(CrashStore.delete(context))
        assertNull("診断情報が残っている", CrashStore.read(context))
        assertFalse("空の crash フォルダが残っている", dir.exists())
    }

    @Test
    fun diagnosticsOlderThanThirtyDaysAreRemovedAutomatically() {
        CrashStore.save(context, "3.2-bate13", "java.lang.IllegalStateException: old")
        val file = File(File(context.filesDir, "crash"), "last-crash.txt")
        val now = System.currentTimeMillis()
        file.setLastModified(now - CrashStore.KEEP_MS - 1_000L)
        assertTrue("古い診断情報が消えていない", CrashStore.prune(context, now))
        assertNull(CrashStore.read(context))
        assertEquals(30L * 24L * 60L * 60L * 1000L, CrashStore.KEEP_MS)
    }

    @Test
    fun freshDiagnosticsAreKept() {
        CrashStore.save(context, "3.2-bate14", "java.lang.RuntimeException: fresh")
        val now = System.currentTimeMillis()
        assertFalse("新しい診断情報を消している", CrashStore.prune(context, now))
        assertNotNull(CrashStore.read(context))
    }

    @Test
    fun theDeleteButtonMovedFromTheErrorScreenToTheResetScreen() {
        val activity = source("CrashActivity.kt")
        // v3.2-bate15: エラー画面の削除ボタン・処理は無い（元の3ボタンに戻す）。
        assertFalse("エラー画面に削除ボタンが残っている", activity.contains("text = \"診断情報を削除\""))
        assertFalse("エラー画面に削除の処理が残っている", activity.contains("CrashStore.delete(this)"))
        for (label in listOf("エラーをコピー", "開き直す", "閉じる")) {
            assertTrue("$label ボタンが無い", activity.contains("\"$label\""))
        }
        // リセット画面に項目があり、押すと削除してトーストで知らせる。
        val settings = source("SettingsScreens.kt")
        val reset = settings.substringAfter("private fun ResetDetail(")
        assertTrue("リセット画面に削除項目が無い", reset.contains("state.deleteCrashDiagnostics()"))
        assertTrue("他の項目と違って確認が無い", reset.contains("confirmCrash"))
        val state = source("AppState.kt")
        val fn = state.substringAfter("fun deleteCrashDiagnostics()").substringBefore("fun fullReset()")
        assertTrue("CrashStore.delete を呼んでいない", fn.contains("CrashStore.delete(activity)"))
        assertTrue("フィードバック（トースト）が無い", fn.contains("toast("))
        assertTrue("診断情報の削除が設定側に無い", reset.contains("R.string.reset_crash_title"))
    }

    @Test
    fun theAppPrunesCrashesAndLegacyLyricsOnStart() {
        val app = source("WidgetApp.kt")
        val body = app.substringAfter("override fun onCreate()")
        assertTrue("起動時に旧歌詞キャッシュを消していない", body.contains("LyricsRepository.cleanLegacy(this)"))
        assertTrue("起動時に古い診断情報を消していない", body.contains("CrashStore.prune(this)"))
        // 歌詞表示の ON / OFF に関係なく実行する（showLyrics の判定をはさまない）。
        assertFalse(body.contains("showLyrics"))
    }

    // --------------------------------- 5. 共有画像キャッシュの7日・初期化 --//

    @Test
    fun shareImagesOlderThanSevenDaysAreRemovedWhenANewOneIsMade() {
        val dir = ShareCard.shareDir(context).apply { mkdirs() }
        val old = File(dir, "music-now-M-2026-10.png").apply { writeText("old") }
        val fresh = File(dir, "music-now-M-2026-11.png").apply { writeText("fresh") }
        val now = System.currentTimeMillis()
        old.setLastModified(now - ShareCard.SHARE_KEEP_MS - 60_000L)
        fresh.setLastModified(now - 1_000L)
        assertEquals(1, ShareCard.pruneOld(context, now))
        assertFalse("7日を過ぎた画像が残っている", old.exists())
        assertTrue("新しい画像を消している", fresh.exists())
        assertEquals(7L * 24L * 60L * 60L * 1000L, ShareCard.SHARE_KEEP_MS)
    }

    @Test
    fun aNewShareImageIsNotDeletedRightAfterTheSheet() {
        val dir = ShareCard.shareDir(context).apply { mkdirs() }
        val bitmap = android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888)
        val file = ShareCard.save(context, bitmap, MusicNowRepository.Period.Month("2026-12"))
        assertTrue("共有画像が無い", file.isFile)
        assertTrue("作ったばかりの共有画像が消えている", file.exists())
        assertEquals("今月のぶんが2枚できている", 1, dir.listFiles()?.size ?: 0)
    }

    @Test
    fun theCompleteResetRemovesShareImages() {
        val dir = ShareCard.shareDir(context).apply { mkdirs() }
        File(dir, "music-now-M-2026-12.png").writeText("x")
        assertTrue(ShareCard.clear(context))
        assertFalse(ShareCard.shareDir(context).exists())
    }

    // ------------------------------------------ 6. 完全初期化の対象 --//

    @Test
    fun theCompleteResetClearsEveryStoredThing() {
        val src = source("AppState.kt")
        val reset = src.substringAfter("fun fullReset()")
            .substringBefore("private fun ")
        for (expected in listOf(
            "val trackClear = NowPlaying.resetAndClearLastTrack(activity)",
            "WidgetPrefs.reset(activity)",
            "AppTheme.reset(activity)",
            "MusicNowRepository.clear(activity)",
            "LyricsRepository.clearCache(activity)",
            "ShareCard.clear(activity)",
            "CrashStore.delete(activity)"
        )) {
            assertTrue("完全初期化に $expected が無い", reset.contains(expected))
        }
        // NowPlayingのメモリ初期化とLastTrack削除は同じロック内で行う。
        val nowPlaying = source("NowPlaying.kt")
        val resetAndClear = nowPlaying.substringAfter("fun resetAndClearLastTrack(context: Context)")
            .substringBefore("private fun resetLocked()")
        assertTrue("完全初期化に世代付きLastTrack削除がない", resetAndClear.contains("LastTrack.clear(context)"))
        // OS 側のものは消さない（コメントで明記）。
        assertTrue(src.contains("通知へのアクセス権限"))
        assertTrue(src.contains("ウィジェットの配置"))
    }

    @Test
    fun theCompleteResetTurnsAtMusicBackToOff() {
        WidgetPrefs.setAtMusicEnabled(context, true)
        WidgetPrefs.reset(context)
        assertFalse("完全初期化のあと at Music が ON のまま", WidgetPrefs.atMusicEnabled(context))
    }

    // ------------------------------- 7. at Music の初期値（新規 OFF・既存 ON） --//

    @Test
    fun aFreshInstallKeepsAtMusicOff() {
        // 設定がまっさら（新規インストール相当）。
        WidgetPrefs.store(context).edit().clear().apply()
        MusicNowRepository.clear(context)
        assertFalse("新規インストールで at Music が ON", WidgetPrefs.atMusicEnabled(context))
        // 判定した結果は保存しておく（次からは同じ値）。
        assertTrue(WidgetPrefs.store(context).contains("at_music_enabled"))
    }

    @Test
    fun anUpgradingUserWithHistoryKeepsAtMusicOn() {
        // 解析できない設定値ではなく「キーが無い」旧バージョンからの更新を作る。
        WidgetPrefs.store(context).edit().remove("at_music_enabled").apply()
        val prefs = context.getSharedPreferences("music_now", Context.MODE_PRIVATE)
        prefs.edit().putString(
            "months",
            "{\"v\":1,\"months\":{\"2026-11\":{\"seconds\":3600,\"plays\":12," +
                "\"songs\":[{\"title\":\"曲\",\"artist\":\"人\",\"plays\":12,\"seconds\":3600}]," +
                "\"artists\":[{\"name\":\"人\",\"plays\":12,\"seconds\":3600}]}}}"
        ).apply()
        assertTrue("既存利用者の集計が OFF になった", WidgetPrefs.atMusicEnabled(context))
        assertEquals(true, WidgetPrefs.store(context).getBoolean("at_music_enabled", false))
    }

    @Test
    fun anExplicitOffIsNotOverwrittenByTheMigration() {
        WidgetPrefs.store(context).edit().putBoolean("at_music_enabled", false).apply()
        val prefs = context.getSharedPreferences("music_now", Context.MODE_PRIVATE)
        prefs.edit().putString(
            "months",
            "{\"v\":1,\"months\":{\"2026-11\":{\"seconds\":60,\"plays\":1}}}"
        ).apply()
        assertFalse("利用者が OFF にしたのに ON へ戻った", WidgetPrefs.atMusicEnabled(context))
    }

    // --------------------------- 8. M3 のアニメーションカード・歌詞は現在行だけ --//

    /** v3.3-beta5: 独立した「アニメーション」カードは廃止し、「表示」の中へ入れた。 */
    @Test
    fun material3PutsTheAnimationInsideTheDisplayCard() {
        val src = source("MainScreen.kt")
        assertFalse("M3 のアニメーションカードが残っている", src.contains("\"m3transition\""))
        val m3 = src.substringAfter("v3.2-bate14: M3 も One UI と同じ構成")
            .substringBefore("Spacer(Modifier.height(8.dp))")
        assertTrue(m3.contains("TitleCard("))
        assertFalse("M3 に独立したアニメーションカードが残っている", m3.contains("TransitionCard("))
    }

    @Test
    fun everyLyricLineIsStillTheSharedCardTitle() {
        // どちらのデザインでも「アニメーション」は同じ名前（transition_card_title）。
        assertEquals("アニメーション", context.getString(R.string.transition_card_title))
        assertEquals("フェード切り替え", context.getString(R.string.fade_label))
    }

    @Test
    fun material3ShowsOnlyTheCurrentLyricLine() {
        val src = source("WidgetUpdater.kt")
        val bind = src.substringAfter("private fun bind(")
            .substringBefore("private fun ")
        assertTrue(
            "M3 の歌詞の行数が 3 のまま",
            bind.contains("val lyricRows = if (m3) 2 else 1")
        )
        assertTrue("M3 で次の歌詞を隠していない", bind.contains("hideNext = m3"))
        val lyrics = src.substringAfter("private fun bindLyrics(")
            .substringBefore("internal fun lyricSizes(")
        assertTrue("次の歌詞の判定に hideNext が無い", lyrics.contains("stock || hideNext"))
        // 1秒更新の経路も同じ。
        assertTrue(
            "歌詞の部分更新で M3 の行数が 3 のまま",
            src.contains("val rows = if (m3) 2 else 1")
        )
    }

    @Test
    fun thePreviewMatchesTheWidgetForLyrics() {
        val src = source("WidgetPreviewView.kt")
        assertTrue(
            "プレビューの歌詞の行数が本番と違う",
            src.contains("val lyricRows = if (m3) 2 else 1")
        )
        assertTrue("プレビューで次の歌詞を隠していない", src.contains("i.hideNext"))
    }

    // ------------------- 9. at Music のジャケ写なし・歌詞が止まる問題の修正 --//

    @Test
    fun theTopSongsCardHasNoAlbumArt() {
        val src = source("MusicNowScreen.kt")
        assertFalse("ジャケ写の枠が残っている", src.contains("private fun TopArt("))
        assertFalse("ジャケ写を置いている", src.contains("TopArt(snapshot.topArt)"))
        // 曲名は横幅いっぱい（weight で右を空けない）。
        val card = src.substringAfter("private fun TopSongsCard(")
            .substringBefore("private fun SongRow(")
        assertFalse("右にジャケ写の余白が残っている", card.contains("Spacer(Modifier.width(14.dp))"))
    }

    @Test
    fun theFadeRetryUnlocksItselfOnTimeout() {
        val src = source("WidgetUpdater.kt")
        val retry = src.substringAfter("private fun retryLyricsAfterFade(")
            .substringBefore("private fun updateProgressProvider(")
        val timeout = retry.substringAfter("} else {")
            .substringBefore("return@postDelayed")
        assertTrue("タイムアウトで待ちフラグを戻していない", timeout.contains("fadeProgressPending.set(false)"))
        assertTrue("タイムアウトで歌詞を落としている", timeout.contains("pendingLyric.set(true)"))
    }

    @Test
    fun theProvidersRefetchLyricsAfterAProcessRestart() {
        for (provider in listOf("MusicWidgetProvider.kt", "MaterialMusicWidgetProvider.kt")) {
            val src = source(provider)
            val update = src.substringAfter("override fun onUpdate(")
                .substringBefore("override fun onAppWidgetOptionsChanged(")
            assertTrue("$provider: 歌詞を取り直していない", update.contains("LyricsRepository.ensure(context)"))
            assertTrue("$provider: 最後の曲を戻していない", update.contains("NowPlaying.restoreLast(context)"))
        }
    }

    @Test
    fun theScreenComingBackResyncsThePositionAndLyrics() {
        val src = source("MusicNotificationListener.kt")
        val screen = src.substringAfter("private val screenReceiver")
            .substringBefore("private fun isInteractive(")
        assertTrue("画面 ON で再生位置を合わせていない", screen.contains("NowPlaying.syncPosition("))
        assertTrue("画面 ON で歌詞を取り直していない", screen.contains("LyricsRepository.ensure("))
        assertTrue("画面 ON でティッカーを戻していない", screen.contains("syncProgressTicker()"))
        val read = src.substringAfter("private fun readNow(expectedEpoch: Long)")
            .substringBefore("override fun onConfigurationChanged(")
        assertTrue(
            "再接続で世代を確認して再生位置を合わせていない",
            read.contains("NowPlaying.syncPosition(current.playbackState, expectedEpoch)")
        )
    }

    @Test
    fun theTwoProvidersAreNotSentInTheSameMillisecond() {
        val src = source("WidgetUpdater.kt")
        assertTrue("ずらす時間が無い", src.contains("PROVIDER_SEND_OFFSET_MS"))
        val quiet = src.substringAfter("internal fun updateAllQuiet(")
            .substringBefore("internal class FadeCapture")
        assertTrue("M3 をずらして送っていない", quiet.contains("sendOffsetMs = PROVIDER_SEND_OFFSET_MS"))
        assertTrue("One UI がずれている", quiet.contains("sendOffsetMs = 0L"))
        val cross = src.substringAfter("private fun sendCrossFade(")
        assertTrue("フレームの時刻にずれが入っていない", cross.contains("sendOffsetMs + fade.intervalMs"))
    }

    // ---------------------------- 10. README・プライバシー・.gitignore の照合 --//

    @Test
    fun thePrivacyPolicyMatchesTheBehaviour() {
        val body = context.getString(R.string.privacy_body)
        // at Music は新規インストール・完全初期化で OFF。
        assertTrue(
            "at Music の初期値が OFF と書かれていない",
            body.contains("新規インストール時および完全初期化後の集計設定はOFFです")
        )
        // 診断情報は30日・設定のリセット・完全初期化で消せる。
        assertTrue("診断情報の30日が無い", body.contains("30日"))
        // v3.3: 本文は ChatGPT の指定どおり全角の「＞」で書かれている。
        assertTrue(
            "設定のリセットからの削除が無い",
            body.contains("その他 ＞ リセット") || body.contains("その他 > リセット")
        )
        assertTrue("エラーログの削除項目名が無い", body.contains("エラーログを削除"))
        // 共有画像は7日・完全初期化で削除。
        assertTrue("共有画像の7日が無い", body.contains("7日"))
        assertTrue("共有画像のキャッシュが書かれていない", body.contains("共有画像のキャッシュ"))
        // 完全初期化の対象。
        assertTrue(body.contains("アプリのテーマ・外観設定"))
        assertTrue(body.contains("共有画像のキャッシュ"))
        // ジャケ写のサムネイルは保存しない。
        assertTrue(body.contains("サムネイル"))
        // 「有効になっています」という古い記述が残っていない。
        assertFalse("at Music が既定 ON のまま", body.contains("集計は初期設定で有効になっています"))
    }

    @Test
    fun theReadmeMatchesTheBuildAndTheRepository() {
        val readme = File("../README.md").readText()
        assertTrue("compileSdk が 36 になっていない", readme.contains("| compileSdk | 36 |"))
        assertFalse("古い compileSdk 35 が残っている", readme.contains("compileSdk 35"))
        assertTrue(readme.contains("https://github.com/Uraaaaan/music-widget"))
        assertFalse("個人利用のための非公開、が残っている", readme.contains("個人利用のための非公開リポジトリです"))
        // 歌詞の扱い（LRCLIB・許諾未確認）。
        assertTrue(readme.contains("LRCLIBから取得"))
        assertTrue("利用許諾の未確認が書かれていない", readme.contains("利用許諾は確認できていません"))
        assertFalse("許諾済みと書いている", readme.contains("許諾済みです"))
        // at Music の初期値・共有画像。
        assertTrue(readme.contains("集計OFF"))
        assertTrue(readme.contains("アルバムアートは含まれません"))
        // LICENSE は置かない。
        assertFalse("LICENSE を作っている", File("../LICENSE").exists())
    }

    @Test
    fun theGitignoreKeepsKeysAndBuildOutputOut() {
        val ignore = File("../.gitignore").readText().lines().map { it.trim() }
        for (entry in listOf(
            ".android/", "**/.android/", ".kotlin/", "**/.kotlin/", ".gradle/", "**/.gradle/",
            "**/build/", "local.properties", "*.jks", "*.keystore"
        )) {
            assertTrue(".gitignore に $entry が無い", ignore.contains(entry))
        }
    }

    @Test
    fun theThirdPartyNoticesAreKeptAsTheyAre() {
        val notices = File("../THIRD_PARTY_NOTICES.md")
        assertTrue("THIRD_PARTY_NOTICES.md が無い", notices.isFile)
        // 依存ライブラリの表は 86行（アプリ）+ 19行（テストのみ）= 105行。
        val rows = notices.readLines().count { it.startsWith("| `") && !it.startsWith("| ライブラリ") }
        assertEquals("依存ライブラリの行数が変わっている", 105, rows)
        // 依存ライブラリの表は書き換えず、見出しの版名だけ v3.2 に揃えている。
        val digest = java.security.MessageDigest.getInstance("SHA-1")
            .digest(notices.readBytes())
            .joinToString("") { "%02x".format(it) }
        assertEquals(
            "THIRD_PARTY_NOTICES.md が書き換えられている",
            "742fef524328d10d6310dde172ec62e0c6d1530a",
            digest
        )
    }
}
