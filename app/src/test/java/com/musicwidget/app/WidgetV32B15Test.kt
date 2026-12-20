package com.musicwidget.app

import android.content.Context
import android.os.SystemClock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * v3.2-bate15 の仕様テスト。
 *
 *  1. 画面 OFF でも at Music の集計が止まらない（ティッカーの予約漏れを修正）
 *  2. 曲が変わる／止まるときに、直前の曲の最後の端数を取りこぼさない
 *  3. クラッシュ診断情報の削除を「設定 > その他 > リセット」へ移動
 *  4. 曲送りフェードを 0.38 秒 → 0.27 秒（中間フレーム 3 → 2 枚）
 *  5. Material 3 2×2 の歌詞を 12.5sp に（本番とプレビューで同じ計算）
 *  6. デザイン画面のアコーディオンを、タブ移動・One UI ⇔ M3 切替で閉じる
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WidgetV32B15Test {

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

    private fun activity(): MainActivity =
        Robolectric.buildActivity(MainActivity::class.java).setup().get()

    // ------------------------- 1. 画面 OFF 中も at Music を数え続ける --//

    @Test
    fun theScreenOffStopsOnlyTheWidgetDrawingNotTheCounting() {
        // 画面 OFF は「バー・歌詞を描き直す」条件を外す（従来どおり）。
        assertFalse(
            ProgressSync.shouldTick(
                playing = true,
                showProgress = true,
                interactive = false,
                hasPlacedWidgets = true
            )
        )
        // それでも、再生中で ON なら at Music の集計対象。
        assertTrue(ProgressSync.shouldTrackMusicNow(true, true, true, true))
        assertFalse("at Music が OFF なら数えない", ProgressSync.shouldTrackMusicNow(false, true, true, true))
        assertFalse("止まっていたら数えない", ProgressSync.shouldTrackMusicNow(true, false, true, true))
        assertFalse("セッションが無ければ数えない", ProgressSync.shouldTrackMusicNow(true, true, false, true))
        assertFalse("曲名が無ければ数えない", ProgressSync.shouldTrackMusicNow(true, true, true, false))
    }

    @Test
    fun theTickStaysAtOneSecondWhenNothingIsDrawn() {
        // 描き直すときは歌詞に合わせて 0.25 秒。
        assertEquals(ProgressSync.LYRIC_TICK_MS, ProgressSync.nextTickDelayMs(true, true))
        // 描き直さない（画面 OFF・バー/歌詞 OFF）ときは 1 秒（at Music 用）。
        assertEquals(ProgressSync.TICK_MS, ProgressSync.nextTickDelayMs(false, true))
        assertEquals(ProgressSync.TICK_MS, ProgressSync.nextTickDelayMs(false, false))
        assertEquals(ProgressSync.TICK_MS, ProgressSync.nextTickDelayMs(true, false))
    }

    @Test
    fun theTickerIsNeverDroppedAfterTheScreenGoesOff() {
        val src = source("MusicNotificationListener.kt")
        // 画面 OFF でティッカーを止めるのは、集計も不要なときだけ。
        assertTrue(
            "画面 OFF で無条件に止めている",
            src.contains("Intent.ACTION_SCREEN_OFF -> stopProgressTickerIfNoTracking()")
        )
        assertFalse(
            "画面 OFF の stopProgressTicker() が残っている",
            src.contains("Intent.ACTION_SCREEN_OFF -> stopProgressTicker()")
        )
        // 描き直さないときも、必ず次を予約する（以前は return して予約し忘れていた）。
        // v3.2.1: 予約は finally から scheduleNextTick() で1本だけ行う。
        val ticker = src.substringAfter("private val progressTicker")
            .substringBefore("/** 再生中で")
        assertTrue("次のティックを予約していない", ticker.contains("scheduleNextTick("))
        assertTrue("finally で予約していない", ticker.contains("finally"))
        assertTrue("間隔が nextTickDelayMs でない", ticker.contains("ProgressSync.nextTickDelayMs"))
        assertFalse("早期 return で予約を飛ばしている", ticker.contains("stopProgressTickerIfNoTracking()"))
        // 曲が変わるときは、次の曲の長さも渡す（1回のしきい値に使う）。
        val meta = src.substringAfter("override fun onMetadataChanged")
            .substringBefore("override fun onPlaybackStateChanged")
        assertTrue("曲が変わるときに長さを渡していない", meta.contains("NowPlaying.durationMs"))
    }

    /**
     * 画面 OFF 中の1秒ティックで 14 秒ぶん聴き、15 秒目の頭で次の曲へ移る。
     * 切り替え時に最後の1秒を足さないと 14 秒のままで「1回」にならない。
     * v3.3.6: 25秒の曲の60%＝15秒なので、15秒で1回になる。
     */
    @Test
    fun atMusicCountsFifteenSecondsEvenWhenTheNextTrackStarts() {
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        val start = SystemClock.elapsedRealtime()
        val now = System.currentTimeMillis()

        for (second in 0..14) {
            MusicNowRepository.observe(
                context = context,
                title = "画面OFFの曲",
                artist = "テスト",
                durationMs = 25_000L,
                isPlaying = true,
                positionMs = second * 1_000L,
                nowMs = now + second * 1_000L,
                elapsedMs = start + second * 1_000L
            )
        }
        val beforeSwitch = MusicNowRepository.snapshot(
            context,
            MusicNowRepository.Period.Month(MusicNowRepository.monthKey())
        )
        assertEquals("14秒ぶん数えられていない", 14L, beforeSwitch.totalSeconds)

        // 15 秒目で曲が変わる（位置は新しい曲の 0ms になっている）。
        MusicNowRepository.onTrackChanged(
            context = context,
            title = "次の曲",
            artist = "テスト",
            art = null,
            durationMs = 200_000L,
            nowMs = now + 15_000L,
            elapsedMs = start + 15_000L
        )

        val song = snapshotSong("画面OFFの曲")
        assertEquals("最後の1秒が消えている", 15L, song.seconds)
        assertEquals("1回として数えていない", 1, song.plays)
        // 持ち越して次の曲を水増ししない。
        val next = snapshotSong("次の曲")
        assertEquals("次の曲に秒数が移っている", 0L, next.seconds)
        assertEquals("次の曲が勝手に1回になっている", 0, next.plays)
    }

    @Test
    fun pausingAlsoKeepsTheLastSecond() {
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        val start = SystemClock.elapsedRealtime()
        val now = System.currentTimeMillis()

        for (second in 0..14) {
            MusicNowRepository.observe(
                context, "一時停止の曲", "テスト", 25_000L, true,
                second * 1_000L, nowMs = now + second * 1_000L,
                elapsedMs = start + second * 1_000L
            )
        }
        assertEquals(14L, MusicNowRepository.snapshot(
            context,
            MusicNowRepository.Period.Month(MusicNowRepository.monthKey())
        ).totalSeconds)

        // 画面 OFF 中に一時停止（15 秒目＝25秒の曲の60%）。
        MusicNowRepository.observe(
            context, "一時停止の曲", "テスト", 25_000L, false,
            15_000L, nowMs = now + 15_000L, elapsedMs = start + 15_000L
        )
        val song = snapshotSong("一時停止の曲")
        assertEquals("停止時に最後の1秒を落としている", 15L, song.seconds)
        assertEquals(1, song.plays)
    }

    private fun snapshotSong(title: String): MusicNowRepository.SongStat {
        val period = MusicNowRepository.Period.Month(MusicNowRepository.monthKey())
        val snapshot = MusicNowRepository.snapshot(context, period)
        return snapshot.songs.firstOrNull { it.title == title }
            ?: MusicNowRepository.SongStat(title, "テスト", 0, 0L)
    }

    // --------------------- 2. クラッシュ診断情報の削除は設定へ --//

    @Test
    fun theErrorScreenIsBackToThreeButtons() {
        val src = source("CrashActivity.kt")
        assertFalse("削除ボタンが残っている", src.contains("text = \"診断情報を削除\""))
        assertFalse("削除の処理が残っている", src.contains("CrashStore.delete(this)"))
        for (label in listOf("エラーをコピー", "開き直す", "閉じる")) {
            assertTrue("$label ボタンが無い", src.contains("\"$label\""))
        }
        // 消し方は設定側の場所を案内する。
        assertTrue("設定の場所を案内していない", src.contains("設定 > その他 > リセット"))
    }

    @Test
    fun theResetScreenDeletesTheDiagnosticsAndTellsTheUser() {
        val state = AppState(activity())
        CrashStore.save(context, "3.2-bate15", "java.lang.RuntimeException: boom")
        assertNotNull(CrashStore.read(context))
        state.deleteCrashDiagnostics()
        assertNull("診断情報が残っている", CrashStore.read(context))

        val reset = source("SettingsScreens.kt").substringAfter("private fun ResetDetail(")
        assertTrue("リセット画面に項目が無い", reset.contains("R.string.reset_crash_title"))
        assertTrue("他の項目と違って確認ダイアログが無い", reset.contains("confirmCrash"))
        assertTrue("削除の実行が無い", reset.contains("state.deleteCrashDiagnostics()"))
    }

    @Test
    fun theResetScreenKnowsWhetherThereIsAnErrorLog() {
        CrashStore.delete(context)
        val state = AppState(activity())
        assertFalse("ログが無いのに削除できる", state.crashLogPresent)
        CrashStore.save(context, "3.2-bate15", "java.lang.RuntimeException: boom")
        state.refresh()
        assertTrue("ログがあるのに削除できない", state.crashLogPresent)
        state.deleteCrashDiagnostics()
        assertFalse("削除後もログありのまま", state.crashLogPresent)
        assertNull(CrashStore.read(context))
        // ログが無い状態で押しても落ちない。
        state.deleteCrashDiagnostics()
        assertFalse(state.crashLogPresent)
    }

    @Test
    fun theResetScreenExplainsWhenThereIsNothingToDelete() {
        val reset = source("SettingsScreens.kt").substringAfter("private fun ResetDetail(")
        assertTrue("ログ無しの案内が無い", reset.contains("R.string.reset_crash_empty"))
        assertTrue("ログ無しのとき押せないようにしていない", reset.contains("enabled = state.crashLogPresent"))
        // 失敗したときの通知も出す。
        val state = source("AppState.kt")
        val fn = state.substringAfter("fun deleteCrashDiagnostics()")
            .substringBefore("fun fullReset()")
        assertTrue("失敗時のメッセージが無い", fn.contains("R.string.reset_crash_failed"))
        // 確認ダイアログは指定どおり（削除 / キャンセル）。
        assertTrue(reset.contains("R.string.reset_crash_confirm"))
        assertTrue(reset.contains("R.string.reset_crash_cancel"))
    }

    @Test
    fun theCompleteResetAlsoRemovesTheErrorLog() {
        CrashStore.save(context, "3.2-bate15", "java.lang.RuntimeException: boom")
        val state = AppState(activity())
        assertTrue(state.crashLogPresent)
        state.fullReset()
        assertNull("完全初期化でエラーログが残っている", CrashStore.read(context))
        assertFalse(state.crashLogPresent)
    }

    @Test
    fun thirtyDayPruningAndFullResetStillRemoveTheDiagnostics() {
        // 起動時の30日の自動削除と完全初期化は残す。
        val app = source("WidgetApp.kt")
        assertTrue(app.contains("CrashStore.prune(this)"))
        val state = source("AppState.kt")
        val full = state.substringAfter("fun fullReset()").substringBefore("musicNowPeriod =")
        assertTrue(full.contains("CrashStore.delete(activity)"))
        assertEquals(30L * 24L * 60L * 60L * 1000L, CrashStore.KEEP_MS)
    }

    // -------------------------------------- 3. フェードを 0.27 秒へ --//

    @Test
    fun theFadeIsNowAboutQuarterOfASecond() {
        assertEquals(270, WidgetPrefs.FADE_DEFAULT_MS)
        assertEquals(2, WidgetTransition.FRAME_COUNT)
        assertEquals(90L, WidgetTransition.MIN_FRAME_INTERVAL_MS)
        assertEquals(90L, WidgetTransition.frameIntervalMs(270))
        // 中間 2 枚（0ms・90ms）+ 実物（180ms）で 270ms。
        assertEquals(270L, WidgetTransition.frameIntervalMs(270) * 3)
        // ease-out quad は維持（x = 1/3・2/3）。
        val alphas = WidgetTransition.frameAlphas()
        assertEquals(2, alphas.size)
        assertEquals(1f - (2f / 3f) * (2f / 3f), alphas[0], 0.0001f)
        assertEquals(1f - (1f / 3f) * (1f / 3f), alphas[1], 0.0001f)
    }

    // -------------------- 4. Material 3 2×2 の歌詞は 12.5sp --//

    @Test
    fun theTwoByTwoLyricsUseTheBiggerSizeForBothDesigns() {
        // One UI 2×2（純正寄り）も M3 2×2 も、次の歌詞を出さないので同じ大きさ。
        assertEquals(12.5f to 9.5f, WidgetUpdater.lyricSizesFor(170f, stock = true, hideNext = false))
        assertEquals(12.5f to 9.5f, WidgetUpdater.lyricSizesFor(170f, stock = false, hideNext = true))
        // それ以外の狭いサイズは従来のまま。
        assertEquals(9f to 7.5f, WidgetUpdater.lyricSizesFor(170f, stock = false, hideNext = false))
        // 広いサイズも従来のまま。
        assertEquals(12.5f to 9.5f, WidgetUpdater.lyricSizesFor(300f, stock = false, hideNext = false))
    }

    @Test
    fun theProductionAndThePreviewShareTheLyricSizes() {
        val updater = source("WidgetUpdater.kt")
        val lyrics = updater.substringAfter("private fun bindLyrics(")
            .substringBefore("internal fun lyricSizes(")
        assertTrue("本番が共通の計算を使っていない", lyrics.contains("lyricSizesFor(variant.widthDp, stock, hideNext)"))
        assertFalse("本番に古い分岐が残っている", lyrics.contains("if (stock) 12.5f to 9.5f"))

        val preview = source("WidgetPreviewView.kt")
        assertTrue(
            "プレビューが共通の計算を使っていない",
            preview.contains("WidgetUpdater.lyricSizesFor(i.spec.widthDp, i.stock, i.hideNext)")
        )
        assertFalse("プレビューに古い分岐が残っている", preview.contains("if (i.stock) 12f to 9.5f"))
    }

    // ------------------------- 6. 右下の丸ボタン（土台1個＋アイコン） --//

    @Test
    fun theDockHasOneFixedBaseAndOnlyTheIconChanges() {
        val root = File("src/main/java/com/musicwidget/app/AppRoot.kt").readText()
        // 土台ごと入れ替える AnimatedContent は BottomDock から消した。
        val dock = root.substringAfter("private fun BottomDock(")
            .substringBefore("private fun DockActionButton(")
        assertFalse("土台ごとフェードしている", dock.contains("AnimatedContent("))
        assertTrue("土台を1個だけ置いていない", dock.contains("DockActionButton(state"))
        // アイコンだけがフェードで入れ替わる。
        val button = root.substringAfter("private fun DockActionButton(")
            .substringBefore("fun ParallaxHost(")
        assertTrue("アイコンをクロスフェードしていない", button.contains("AnimatedContent("))
        assertTrue(button.contains("R.drawable.ic_add"))
        assertTrue(button.contains("R.drawable.ic_share"))
        // 影は左のバー（MainTabBar）と同じ Surface + 14dp。
        assertTrue("Surface の影が 14dp でない", button.contains("shadowElevation = 14.dp"))
        assertTrue("Surface を使っていない", button.contains("Surface("))
        // 押した形も＋と同じ 26%。
        assertEquals(26f, DOCK_PRESSED_CORNER_PERCENT)
        assertTrue(button.contains("DOCK_PRESSED_CORNER_PERCENT"))
        // 旧「共有は真円のまま」の関数は残っていない。
        assertFalse("ShareDockButton が残っている", root.contains("private fun ShareDockButton("))
        assertFalse("押した角が 50% のままのボタンがある", root.contains("pressedCornerPercent = 50f"))
    }

    @Test
    fun theDockButtonIsTheSameForAddAndShare() {
        val root = File("src/main/java/com/musicwidget/app/AppRoot.kt").readText()
        val dock = root.substringAfter("private fun BottomDock(")
            .substringBefore("private fun DockActionButton(")
        // タブで変わるのは sharing の1つの真偽値だけ（土台・大きさは共通）。
        assertTrue(dock.contains("sharing = state.tab == MainTab.MUSIC_NOW"))
        val calls = Regex("DockActionButton\\(").findAll(dock).count()
        assertEquals("土台をタブごとに2個置いている", 1, calls)
    }

    // ------------------- 5. デザイン画面のアコーディオンを閉じる --//

    @Test
    fun leavingTheDesignTabClosesTheAccordions() {
        val state = AppState(activity())
        state.expandedCards = setOf("design", "glass", "text", "transition")
        state.selectTab(MainTab.MUSIC_NOW)
        assertTrue("at Music へ移っても開いたまま", state.expandedCards.isEmpty())

        // デザインへ戻って開き直し、今度は設定へ移る。
        state.selectTab(MainTab.DESIGN)
        state.expandedCards = setOf("m3design", "m3shape")
        state.selectTab(MainTab.SETTINGS)
        assertTrue("設定へ移っても開いたまま", state.expandedCards.isEmpty())

        // 戻ってきたときは閉じた状態から始まる。
        state.selectTab(MainTab.DESIGN)
        assertTrue("デザインへ戻ったら開いている", state.expandedCards.isEmpty())
    }

    @Test
    fun switchingBetweenOneUiAndMaterial3ClosesTheAccordions() {
        val state = AppState(activity())
        assertEquals(WidgetUpdater.Style.ONE_UI, state.style)
        state.expandedCards = setOf("text", "transition")
        state.chooseStyle(WidgetUpdater.Style.M3)
        assertTrue("M3 へ切り替えても開いたまま", state.expandedCards.isEmpty())

        state.expandedCards = setOf("m3design")
        state.chooseStyle(WidgetUpdater.Style.ONE_UI)
        assertTrue("One UI へ戻しても開いたまま", state.expandedCards.isEmpty())

        // 同じモードを押し直したときは、開いているカードを勝手に閉じない。
        state.expandedCards = setOf("design")
        state.chooseStyle(WidgetUpdater.Style.ONE_UI)
        assertEquals(setOf("design"), state.expandedCards)
    }
}
