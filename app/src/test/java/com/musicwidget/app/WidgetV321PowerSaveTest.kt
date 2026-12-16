package com.musicwidget.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * v3.2.1: 省電力モード・ホーム復帰で歌詞ウィジェットが止まる問題の回帰テスト。
 *
 * 実機 Galaxy での確認はこの環境ではできないため、ここでは
 *  - ティッカーを回す条件（省電力でも再生中なら続ける）
 *  - 更新が届かなかったときに「出した行」を進めない・回数と間隔を上限に再試行する
 *  - フェードのタイムアウト後に保留の歌詞を送り直す（上限付き）
 *  - 画面復帰・省電力切替が重なってもティッカーが二重に予約されない
 *  - 更新要求が重なっても、すべての要求に結果が返る（1回の実行にまとまる）
 * を、実際に使っている関数（[PlaybackUpdatePolicy] / [TickerScheduler] /
 * [WidgetUpdater.updateProgressOnly]）で確かめる。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WidgetV321PowerSaveTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        WidgetPrefs.reset(context)
        WidgetPrefs.setShowLyrics(context, true)
        NowPlaying.reset()
    }

    @After
    fun tearDown() {
        NowPlaying.reset()
        WidgetPrefs.reset(context)
    }

    private fun idleMainLooper() {
        // 遅延つきの予約（250ms / 1秒）も進める。
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3))
    }

    /** 裏の実行（単一ワーカー）が終わるまで、メインの待ち行列を回しながら待つ。 */
    private fun waitForResults(expected: Int, results: AtomicInteger, timeoutMs: Long = 3_000L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            idleMainLooper()
            if (results.get() >= expected) return
            Thread.sleep(10)
        }
        idleMainLooper()
    }

    // 1) 省電力 OFF で別アプリからホーム復帰しても、ティッカーは回る。
    @Test
    fun homeReturnWithPowerSaveOffKeepsTicking() {
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        shadowOf(power).setIsPowerSaveMode(false)
        assertFalse(power.isPowerSaveMode)
        assertTrue(
            "省電力 OFF のホーム復帰でティッカーが回らない",
            PlaybackUpdatePolicy.shouldTickProgress(
                playing = true,
                hasSession = true,
                progressOrLyricsOn = true,
                interactive = true,
                hasPlacedWidgets = true
            )
        )
    }

    // 2) 省電力 ON で別アプリからホーム復帰しても、ティッカーは回る（止めない）。
    @Test
    fun homeReturnWithPowerSaveOnKeepsTicking() {
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        shadowOf(power).setIsPowerSaveMode(true)
        assertTrue(power.isPowerSaveMode)
        assertTrue(
            "省電力 ON のホーム復帰でティッカーが止まる",
            PlaybackUpdatePolicy.shouldTickProgress(
                playing = true,
                hasSession = true,
                progressOrLyricsOn = true,
                interactive = true,
                hasPlacedWidgets = true
            )
        )
        // 省電力の設定を変える処理は無い（検知して再開するだけ）。
        val source = File("src/main/java/com/musicwidget/app/MusicNotificationListener.kt").readText()
        assertFalse("省電力モードを無効化している", source.contains("setPowerSaveMode"))
        assertTrue(
            "ACTION_POWER_SAVE_MODE_CHANGED を見ていない",
            source.contains("PowerManager.ACTION_POWER_SAVE_MODE_CHANGED")
        )
        val onFilter = source.substringAfter("IntentFilter().apply {")
        assertTrue(
            "省電力切替をレシーバーに登録していない",
            onFilter.substringBefore("}").contains("ACTION_POWER_SAVE_MODE_CHANGED")
        )
    }

    // 3) 省電力 ON のまま再生を続けても、at Music の集計は続く。
    @Test
    fun playbackContinuesUnderPowerSave() {
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        shadowOf(power).setIsPowerSaveMode(true)
        // 画面が消えていても、再生中・at Music ON なら 1秒ティックを続ける。
        assertTrue(
            "省電力中に at Music のティックが止まる",
            PlaybackUpdatePolicy.shouldTickMusicNow(
                atMusicOn = true,
                playing = true,
                hasSession = true,
                hasTitle = true
            )
        )
        val needed = PlaybackUpdatePolicy.shouldTickMusicNow(true, true, true, true) ||
            PlaybackUpdatePolicy.shouldTickProgress(true, true, true, false, true)
        assertTrue("次のティックを予約しない", PlaybackUpdatePolicy.canScheduleNextTick(false, needed))
        // 一時停止したら、集計も止めてよい。
        assertFalse(PlaybackUpdatePolicy.shouldTickMusicNow(true, false, true, true))
    }

    // 4) 再生中に省電力 ON / OFF が繰り返されても、ティッカーは1本だけ。
    @Test
    fun powerSaveToggleDuringPlaybackDoesNotDuplicateTheTicker() {
        val runs = AtomicInteger(0)
        val handler = Handler(Looper.getMainLooper())
        val scheduler = TickerScheduler(handler) { runs.incrementAndGet() }
        repeat(10) { round ->
            // ON / OFF のたびに syncProgressTicker() 相当が呼ばれる。
            scheduler.schedule(if (round % 2 == 0) 250L else 1000L)
            assertTrue(scheduler.isScheduled)
        }
        idleMainLooper()
        assertEquals("ティッカーが二重に走った", 1, runs.get())
        assertFalse("実行後も予約済みのまま", scheduler.isScheduled)
        // 止めたあとに予約が残らない。
        scheduler.schedule(250L)
        scheduler.cancel()
        idleMainLooper()
        assertEquals(1, runs.get())
    }

    // 5) 更新が一時的に失敗しても、行を進めずに再試行し、成功したら追いつく。
    @Test
    fun aFailedUpdateIsRetriedAndThenRecovers() {
        // 回数と間隔の上限。
        assertTrue(PlaybackUpdatePolicy.shouldRetry(1))
        assertTrue(PlaybackUpdatePolicy.shouldRetry(3))
        assertFalse("再試行が無限に続く", PlaybackUpdatePolicy.shouldRetry(4))
        assertEquals(300L, PlaybackUpdatePolicy.retryDelayMs(1))
        assertEquals(900L, PlaybackUpdatePolicy.retryDelayMs(3))

        // 届かなかった行は確定しない（次のティックで同じ行を要求する）。
        var committed: String? = "line-1"
        committed = PlaybackUpdatePolicy.committedLineKey(committed, "line-2", delivered = false)
        assertEquals("失敗したのに次の行へ進んだ", "line-1", committed)
        committed = PlaybackUpdatePolicy.committedLineKey(committed, "line-2", delivered = true)
        assertEquals("成功したのに行が進まない", "line-2", committed)

        // 実際の更新要求も、結果（成功/失敗）をコールバックで返す。
        val results = AtomicInteger(0)
        var delivered = false
        WidgetUpdater.updateProgressOnly(context, lyricChanged = true) {
            results.incrementAndGet()
            delivered = it
        }
        waitForResults(1, results)
        assertEquals("更新要求の結果が返らない", 1, results.get())
        assertTrue("ウィジェットが無いのに失敗扱い", delivered)
    }

    // 6) フェード中に要求した歌詞は、タイムアウト後にも送り直される（上限付き）。
    @Test
    fun aFadeTimeoutRequeuesTheLyricUpdateButIsBounded() {
        assertTrue(PlaybackUpdatePolicy.shouldRequeueAfterFadeTimeout(1))
        assertTrue(PlaybackUpdatePolicy.shouldRequeueAfterFadeTimeout(2))
        assertFalse("送り直しが無限に続く", PlaybackUpdatePolicy.shouldRequeueAfterFadeTimeout(3))
        val source = File("src/main/java/com/musicwidget/app/WidgetUpdater.kt").readText()
        val timeout = source.substringAfter("fade did not settle")
        assertTrue(
            "タイムアウト後に保留の歌詞を送り直していない",
            timeout.substringBefore("}, 400L").contains("updateProgressOnly(app, lyricChanged = true)")
        )
        assertTrue(
            "フェードのタイムアウトをログに出していない",
            source.contains("fade did not settle")
        )
    }

    // 7) 歌詞だけ ON・バー OFF でも、歌詞の更新が続く。
    @Test
    fun lyricsOnlyWithoutTheBarStillUpdates() {
        WidgetPrefs.setShowLyrics(context, true)
        WidgetPrefs.setShowProgress(context, false)
        assertTrue(
            "歌詞だけ ON のときにティッカーが回らない",
            PlaybackUpdatePolicy.shouldTickProgress(true, true, true, true, true)
        )
        val results = AtomicInteger(0)
        WidgetUpdater.updateProgressOnly(context, lyricChanged = true) { results.incrementAndGet() }
        waitForResults(1, results)
        assertEquals("歌詞だけ ON の更新要求が処理されない", 1, results.get())
        val source = File("src/main/java/com/musicwidget/app/WidgetUpdater.kt").readText()
        assertTrue(
            "長さが分からないと歌詞だけの更新を捨てている",
            source.contains("if (fraction < 0f && !lyricsOn) return ProgressOutcome.NO_WORK")
        )
    }

    // 8) 曲切替・一時停止・再開を繰り返しても、最後の歌詞に追いつく。
    @Test
    fun repeatedTrackChangesAndPauseResumeKeepFollowing() {
        var committed: String? = null
        val events = listOf(
            "A:1" to true,
            "A:1" to false,   // 一時的な失敗
            "A:2" to true,
            "A:2" to true,
            "B:1" to true,    // 曲切替
            "B:1" to false,   // 復帰直後の失敗
            "B:2" to true,
            "C:1" to true
        )
        for ((key, ok) in events) committed = PlaybackUpdatePolicy.committedLineKey(committed, key, ok)
        assertEquals("最後の歌詞に追いついていない", "C:1", committed)

        // 一時停止→再開でティッカーを止めて再開しても、1本のまま。
        val runs = AtomicInteger(0)
        val scheduler = TickerScheduler(Handler(Looper.getMainLooper())) { runs.incrementAndGet() }
        repeat(5) {
            scheduler.schedule(250L)
            scheduler.cancel()   // 一時停止
            scheduler.schedule(250L) // 再開
        }
        idleMainLooper()
        assertEquals("停止・再開でティッカーが増えた", 1, runs.get())
    }

    // 9) 画面遷移が続いても、ティッカー・更新要求が多重登録されない。
    @Test
    fun repeatedScreenTransitionsDoNotDuplicateTickerRequests() {
        val runs = AtomicInteger(0)
        val scheduler = TickerScheduler(Handler(Looper.getMainLooper())) { runs.incrementAndGet() }
        repeat(20) { scheduler.schedule(250L) }
        idleMainLooper()
        assertEquals("画面遷移でティッカーが多重登録された", 1, runs.get())

        // 更新要求が連続しても、結果はすべての要求に1回ずつ返る。
        val results = AtomicInteger(0)
        repeat(10) {
            WidgetUpdater.updateProgressOnly(context, lyricChanged = true) { results.incrementAndGet() }
        }
        waitForResults(10, results)
        assertEquals("更新要求の結果が落ちている", 10, results.get())
        // 二重登録されたティッカーが残っていない。
        assertFalse(scheduler.isScheduled)
    }
}
