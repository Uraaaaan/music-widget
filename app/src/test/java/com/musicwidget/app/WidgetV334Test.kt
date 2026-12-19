package com.musicwidget.app

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * v3.3.4 の回帰テスト。
 *
 *  - 操作ボタンのブロードキャスト復旧＋セッション死角（play/pause/skip の実呼び出し・
 *    未対応アクション/失敗時のフォールバック・セッション消滅時のクリア）
 *  - セッション選択の優先順位（PLAYING → BUFFERING/CONNECTING → 最後に使ったアプリ）
 *  - バー更新の軽量化（不変なら送らない・間引き・widget_progress だけのサイズ別 map・
 *    バーを出さないデザインの除外）
 *  - セル実寸の向き別の組（表駆動）
 *  - Provider の goAsync 化・その他の安全整理（requestCode・BAL・遷移）
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WidgetV334Test {

    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val app: android.app.Application get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        WidgetPrefs.reset(context)
        NowPlaying.reset()
        AppTheme.reset(context)
        UpdateState.clear(context)
        WidgetTransition.resetForTest()
        WidgetUpdater.clearProgressSentStateForTest()
        MediaActionReceiver.resetControlsProviderForTest()
        grantNotificationAccess(true)
        shadowOf(app).clearBroadcastIntents()
        shadowOf(app).clearNextStartedActivities()
    }

    @After
    fun tearDown() {
        MediaActionReceiver.resetControlsProviderForTest()
        NowPlaying.reset()
        WidgetPrefs.reset(context)
        AppTheme.reset(context)
        UpdateState.clear(context)
        WidgetTransition.resetForTest()
        WidgetUpdater.clearProgressSentStateForTest()
        shadowOf(app).clearBroadcastIntents()
        shadowOf(app).clearNextStartedActivities()
    }

    private fun source(name: String): String =
        File("src/main/java/com/musicwidget/app/$name").readText()

    /** 通知へのアクセスを許可済み（未許可）にする。 */
    private fun grantNotificationAccess(granted: Boolean) {
        val component = ComponentName(context, MusicNotificationListener::class.java)
            .flattenToString()
        Settings.Secure.putString(
            context.contentResolver,
            "enabled_notification_listeners",
            if (granted) component else ""
        )
    }

    /** テスト用の偽セッション。呼ばれた操作を記録し、例外も起こせる。 */
    private class FakeControls(
        override var packageName: String = NowPlaying.APPLE_MUSIC_PACKAGE,
        override var playbackState: PlaybackState? = null,
        var failOnCall: Boolean = false
    ) : MediaActionReceiver.PlayerControls {
        val calls = CopyOnWriteArrayList<String>()
        private fun record(name: String) {
            calls.add(name)
            if (failOnCall) throw IllegalStateException("transport failure")
        }
        override fun play() = record("play")
        override fun pause() = record("pause")
        override fun skipToNext() = record("next")
        override fun skipToPrevious() = record("previous")
    }

    private fun state(stateCode: Int, actions: Long): PlaybackState =
        PlaybackState.Builder()
            .setState(stateCode, 10_000L, 1f, SystemClock.elapsedRealtime())
            .setActions(actions)
            .build()

    private fun installLaunchable(packageName: String) {
        val pm = shadowOf(context.packageManager)
        val component = ComponentName(packageName, "$packageName.MainActivity")
        pm.addActivityIfNotPresent(component)
        pm.addIntentFilterForActivity(
            component,
            android.content.IntentFilter(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
        )
    }

    /**
     * 操作を実行して直前の状態を確かめ、そのあとで 0.9 秒後の描き直し（refresh）を走らせる。
     * 描き直しはセッションが無い環境では NowPlaying をクリアするため、
     * 楽観表示などの確認は refresh より前に済ませる。
     */
    private fun handleActionNow(action: String, check: () -> Unit) {
        val finished = AtomicInteger(0)
        MediaActionReceiver.handleAction(context, action) { finished.incrementAndGet() }
        shadowOf(Looper.getMainLooper()).idle()
        check()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2_500L))
        assertEquals("後始末が1回呼ばれない", 1, finished.get())
    }

    // =========================================== 1. 操作ボタン: 実呼び出し --//

    private val allActions = PlaybackState.ACTION_PLAY.toLong() or
        PlaybackState.ACTION_PAUSE.toLong() or
        PlaybackState.ACTION_SKIP_TO_NEXT.toLong() or
        PlaybackState.ACTION_SKIP_TO_PREVIOUS.toLong()

    @Test
    fun toggleNextAndPreviousCallTheSessionTransport() {
        val fake = FakeControls(
            playbackState = state(PlaybackState.STATE_PAUSED, allActions)
        )
        MediaActionReceiver.controlsProvider = { fake }

        // 一時停止中 → play() が呼ばれ、楽観表示は再生中になる。
        val finished = AtomicInteger(0)
        MediaActionReceiver.handleAction(context, WidgetUpdater.ACTION_TOGGLE) { finished.incrementAndGet() }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("play"), fake.calls.toList())
        assertTrue("再生の楽観表示にならない", NowPlaying.isPlaying)

        // 楽観ホールド中の連打（時間を進めない）→ controller の古い PAUSED ではなく
        // NowPlaying を基準に反転して pause()。
        fake.playbackState = state(PlaybackState.STATE_PAUSED, allActions)
        MediaActionReceiver.handleAction(context, WidgetUpdater.ACTION_TOGGLE) { finished.incrementAndGet() }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("play", "pause"), fake.calls.toList())
        assertFalse("一時停止の楽観表示にならない", NowPlaying.isPlaying)

        handleActionNow(WidgetUpdater.ACTION_NEXT) { }
        handleActionNow(WidgetUpdater.ACTION_PREVIOUS) { }
        assertEquals(
            listOf("play", "pause", "next", "previous"),
            fake.calls.toList()
        )
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2_500L))
    }

    @Test
    fun playingSessionPausesOnToggle() {
        val fake = FakeControls(
            playbackState = state(PlaybackState.STATE_PLAYING, allActions)
        )
        MediaActionReceiver.controlsProvider = { fake }
        handleActionNow(WidgetUpdater.ACTION_TOGGLE) {
            assertEquals(listOf("pause"), fake.calls.toList())
            assertFalse(NowPlaying.isPlaying)
        }
    }

    @Test
    fun actionWithoutMatchingBitStillTriesTheTransportInsteadOfSilentlyReturning() {
        // v3.3.5: 実セッションは一時停止中（ACTION_PLAY が無いセッション）。
        // v3.3.4 はビット不一致で何も送らず終わっていた（無反応の原因）。
        // いまはログを残して transportControls を試す。成功なら楽観表示を変え、
        // 音楽アプリは勝手に起動しない。
        val fake = FakeControls(
            playbackState = state(PlaybackState.STATE_PAUSED, PlaybackState.ACTION_PAUSE.toLong())
        )
        MediaActionReceiver.controlsProvider = { fake }
        WidgetPrefs.setPlayerEnabled(context, NowPlaying.APPLE_MUSIC_PACKAGE, true)
        installLaunchable(NowPlaying.APPLE_MUSIC_PACKAGE)
        NowPlaying.isPlaying = false

        handleActionNow(WidgetUpdater.ACTION_TOGGLE) {
            assertEquals("ビット不一致でも transportControls を試みていない", listOf("play"), fake.calls.toList())
            assertTrue("transportControls が成功したのに楽観表示を変えていない", NowPlaying.isPlaying)
            assertNull("transportControls が成功したのに音楽アプリを起動した", shadowOf(app).nextStartedActivity)
        }
    }

    @Test
    fun doubleTapOnPauseOnlySessionDoesNotWakeThePlayer() {
        // STATE_PLAYING で ACTION_PAUSE だけを広告するアプリ。連打の2回目は
        // 楽観値（停止中）で play() を送る向きになるが、ビット判定を実セッションの
        // STATE_PLAYING で行うので ACTION_PAUSE を見て対応と判断し、起動へ逃がさない。
        val fake = FakeControls(
            playbackState = state(PlaybackState.STATE_PLAYING, PlaybackState.ACTION_PAUSE.toLong())
        )
        MediaActionReceiver.controlsProvider = { fake }
        WidgetPrefs.setPlayerEnabled(context, NowPlaying.APPLE_MUSIC_PACKAGE, true)
        installLaunchable(NowPlaying.APPLE_MUSIC_PACKAGE)
        val finished = AtomicInteger(0)

        MediaActionReceiver.handleAction(context, WidgetUpdater.ACTION_TOGGLE) {
            finished.incrementAndGet()
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("pause"), fake.calls.toList())
        assertFalse("1回目で一時停止の楽観表示にならない", NowPlaying.isPlaying)

        // 続けて2回目（楽観ホールド中なので時計は進めない）。
        MediaActionReceiver.handleAction(context, WidgetUpdater.ACTION_TOGGLE) {
            finished.incrementAndGet()
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("連打で向きが往復していない", listOf("pause", "play"), fake.calls.toList())
        assertNull("連打で音楽アプリを起動した", shadowOf(app).nextStartedActivity)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2_500L))
        assertEquals("後始末が2回呼ばれない", 2, finished.get())
    }

    @Test
    fun doubleTapOnPlayOnlySessionDoesNotWakeThePlayer() {
        // 逆向き: STATE_PAUSED で ACTION_PLAY だけを広告するアプリ。
        val fake = FakeControls(
            playbackState = state(PlaybackState.STATE_PAUSED, PlaybackState.ACTION_PLAY.toLong())
        )
        MediaActionReceiver.controlsProvider = { fake }
        WidgetPrefs.setPlayerEnabled(context, NowPlaying.APPLE_MUSIC_PACKAGE, true)
        installLaunchable(NowPlaying.APPLE_MUSIC_PACKAGE)
        val finished = AtomicInteger(0)

        MediaActionReceiver.handleAction(context, WidgetUpdater.ACTION_TOGGLE) {
            finished.incrementAndGet()
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("play"), fake.calls.toList())
        assertTrue("1回目で再生の楽観表示にならない", NowPlaying.isPlaying)

        MediaActionReceiver.handleAction(context, WidgetUpdater.ACTION_TOGGLE) {
            finished.incrementAndGet()
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("連打で向きが往復していない", listOf("play", "pause"), fake.calls.toList())
        assertNull("連打で音楽アプリを起動した", shadowOf(app).nextStartedActivity)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2_500L))
        assertEquals("後始末が2回呼ばれない", 2, finished.get())
    }

    @Test
    fun skipWithoutItsActionBitStillTriesTheTransportWithoutWakingThePlayer() {
        // v3.3.5: STATE_PLAYING で ACTION_PAUSE だけ（前へ・次へのビットが無い）。
        // ビットだけで握りつぶさず transportControls を試す。成功なら起動しない。
        val fake = FakeControls(
            playbackState = state(PlaybackState.STATE_PLAYING, PlaybackState.ACTION_PAUSE.toLong())
        )
        MediaActionReceiver.controlsProvider = { fake }
        WidgetPrefs.setPlayerEnabled(context, NowPlaying.APPLE_MUSIC_PACKAGE, true)
        installLaunchable(NowPlaying.APPLE_MUSIC_PACKAGE)

        handleActionNow(WidgetUpdater.ACTION_NEXT) {
            assertEquals("ビットが無くても次へを送っていない", listOf("next"), fake.calls.toList())
            assertNull("次への送信が成功したのに音楽アプリを起動した", shadowOf(app).nextStartedActivity)
        }
        handleActionNow(WidgetUpdater.ACTION_PREVIOUS) {
            assertEquals(
                "ビットが無くても前へを送っていない",
                listOf("next", "previous"),
                fake.calls.toList()
            )
            assertNull("前への送信が成功したのに音楽アプリを起動した", shadowOf(app).nextStartedActivity)
        }
    }

    @Test
    fun toggleWithNeitherPlayNorPauseBitStillTriesTheTransportFirst() {
        // v3.3.5: 再生・停止のどちらのビットも持たないセッションでも、
        // まず transportControls を試す（ビット欠如だけで起動に逃がさない）。
        val fake = FakeControls(
            playbackState = state(
                PlaybackState.STATE_PLAYING,
                PlaybackState.ACTION_SKIP_TO_NEXT.toLong()
            )
        )
        MediaActionReceiver.controlsProvider = { fake }
        WidgetPrefs.setPlayerEnabled(context, NowPlaying.APPLE_MUSIC_PACKAGE, true)
        installLaunchable(NowPlaying.APPLE_MUSIC_PACKAGE)

        handleActionNow(WidgetUpdater.ACTION_TOGGLE) {
            assertEquals("ビットが無くても transportControls を試みていない", listOf("pause"), fake.calls.toList())
            assertFalse("一時停止の楽観表示にならない", NowPlaying.isPlaying)
            assertNull("送信が成功したのに音楽アプリを起動した", shadowOf(app).nextStartedActivity)
        }
    }

    @Test
    fun transportFailureFallsBackToWakingThePlayerWithoutCrashing() {
        val fake = FakeControls(
            playbackState = state(PlaybackState.STATE_PAUSED, allActions),
            failOnCall = true
        )
        MediaActionReceiver.controlsProvider = { fake }
        WidgetPrefs.setPlayerEnabled(context, NowPlaying.APPLE_MUSIC_PACKAGE, true)
        installLaunchable(NowPlaying.APPLE_MUSIC_PACKAGE)

        handleActionNow(WidgetUpdater.ACTION_TOGGLE) {
            assertEquals(listOf("play"), fake.calls.toList())
            val started = shadowOf(app).nextStartedActivity
            assertEquals(
                "transportControls の失敗でフォールバック起動していない",
                PlayerOpenActivity::class.java.name,
                started?.component?.className
            )
        }
    }

    @Test
    fun invalidPlaybackStateFallsBackToWakingThePlayerAndClearsThePlayingUi() {
        for (code in listOf(PlaybackState.STATE_NONE, PlaybackState.STATE_ERROR)) {
            val fake = FakeControls(playbackState = state(code, allActions))
            MediaActionReceiver.controlsProvider = { fake }
            WidgetPrefs.setPlayerEnabled(context, NowPlaying.APPLE_MUSIC_PACKAGE, true)
            installLaunchable(NowPlaying.APPLE_MUSIC_PACKAGE)
            shadowOf(app).clearNextStartedActivities()
            NowPlaying.isPlaying = true
            NowPlaying.hasSession = true

            handleActionNow(WidgetUpdater.ACTION_TOGGLE) {
                assertTrue("state=$code で操作を送っている", fake.calls.isEmpty())
                assertFalse("state=$code で再生中表示が残る", NowPlaying.isPlaying)
                assertFalse("state=$code で hasSession が残る", NowPlaying.hasSession)
                val started = shadowOf(app).nextStartedActivity
                assertEquals(
                    "state=$code でフォールバック起動していない",
                    PlayerOpenActivity::class.java.name,
                    started?.component?.className
                )
            }
        }
    }

    @Test
    fun noSessionClearsThePlayingStateBeforeWakingTheLastPlayer() {
        MediaActionReceiver.controlsProvider = { null }
        WidgetPrefs.setPlayerEnabled(context, NowPlaying.APPLE_MUSIC_PACKAGE, true)
        installLaunchable(NowPlaying.APPLE_MUSIC_PACKAGE)
        NowPlaying.title = "残る曲"
        NowPlaying.artist = "残る歌手"
        NowPlaying.isPlaying = true
        NowPlaying.hasSession = true

        handleActionNow(WidgetUpdater.ACTION_TOGGLE) {
            assertFalse("セッション無しで再生中表示が残る", NowPlaying.isPlaying)
            assertFalse("セッション無しで hasSession が残る", NowPlaying.hasSession)
            assertEquals("曲名が消えた", "残る曲", NowPlaying.title)
            assertEquals("アーティスト名が消えた", "残る歌手", NowPlaying.artist)
            val started = shadowOf(app).nextStartedActivity
            assertEquals(
                "セッション無しで最後のアプリを起こしていない",
                PlayerOpenActivity::class.java.name,
                started?.component?.className
            )
        }
    }

    @Test
    fun notificationAccessMissingOpensTheGuideInsteadOfAPlayer() {
        grantNotificationAccess(false)
        val fake = FakeControls(playbackState = state(PlaybackState.STATE_PLAYING, allActions))
        MediaActionReceiver.controlsProvider = { fake }
        WidgetPrefs.setPlayerEnabled(context, NowPlaying.APPLE_MUSIC_PACKAGE, true)
        installLaunchable(NowPlaying.APPLE_MUSIC_PACKAGE)

        handleActionNow(WidgetUpdater.ACTION_TOGGLE) {
            assertTrue("未許可なのに操作を送っている", fake.calls.isEmpty())
            val started = shadowOf(app).nextStartedActivity
            assertNotNull("案内画面が開かない", started)
            assertNotEquals(
                "未許可なのに音楽アプリを開いている",
                PlayerOpenActivity::class.java.name,
                started?.component?.className
            )
            assertEquals(
                "API 30+ は通知リスナーの詳細設定へ飛ばす",
                Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS,
                started?.action
            )
            assertTrue(
                "案内画面に NEW_TASK が付いていない",
                started!!.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0
            )
        }
    }

    @Test
    fun toggleRequiredActionBitsIncludePlayPause() {
        val pauseOnly = MediaActionReceiver.requiredActions(WidgetUpdater.ACTION_TOGGLE, playing = true)
        val playOnly = MediaActionReceiver.requiredActions(WidgetUpdater.ACTION_TOGGLE, playing = false)
        assertTrue("ACTION_PLAY_PAUSE が含まれていない", pauseOnly and PlaybackState.ACTION_PLAY_PAUSE.toLong() != 0L)
        assertTrue("ACTION_PLAY_PAUSE が含まれていない", playOnly and PlaybackState.ACTION_PLAY_PAUSE.toLong() != 0L)
        assertTrue("再生中の向きに ACTION_PAUSE が含まれていない", pauseOnly and PlaybackState.ACTION_PAUSE.toLong() != 0L)
        assertTrue("停止中の向きに ACTION_PLAY が含まれていない", playOnly and PlaybackState.ACTION_PLAY.toLong() != 0L)
    }

    // ======================================== 2. セッション消滅時のクリア --//

    @Test
    fun refreshClearsPlayingStateWhenThereIsNoSessionButKeepsTheTrack() {
        NowPlaying.applyMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, "曲A")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "歌手A")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, 180_000L)
                .build()
        )
        NowPlaying.applyPlaybackState(state(PlaybackState.STATE_PLAYING, allActions))
        NowPlaying.hasSession = true
        NowPlaying.isPlaying = true

        // セッションが無い環境での refresh は false を返し、再生中表示・速度を落とす。
        val accepted = NowPlaying.refresh(context)
        assertFalse("セッション無しで refresh が true", accepted)
        assertFalse("再生中表示が残る", NowPlaying.isPlaying)
        assertFalse("hasSession が残る", NowPlaying.hasSession)
        assertEquals("曲名が消えた", "曲A", NowPlaying.title)
        assertEquals("アーティスト名が消えた", "歌手A", NowPlaying.artist)
        val p1 = NowPlaying.positionNow()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        assertEquals("速度が残って位置が進み続ける", p1, NowPlaying.positionNow())
    }

    @Test
    fun clearWithAStaleEpochDoesNotTouchTheCurrentState() {
        val oldEpoch = NowPlaying.sessionEpoch()
        NowPlaying.reset()
        NowPlaying.isPlaying = true
        assertFalse(NowPlaying.clear(oldEpoch))
        assertTrue("世代違いの clear で消えた", NowPlaying.isPlaying)
    }

    @Test
    fun bindControllerClearsViaTheSessionAwareClear() {
        val src = source("MusicNotificationListener.kt")
        val fresh = src.substringAfter("val fresh = SessionAccess.activeController(this)")
            .substringBefore("val sameSession = controller?.sessionToken == fresh.sessionToken")
        assertTrue("セッション消滅時に NowPlaying.clear を呼んでいない", fresh.contains("NowPlaying.clear(epoch)"))
        assertFalse("古い hasSession=false のまま", fresh.contains("NowPlaying.hasSession = false"))
        // registerCallback 失敗時は detach して次回の bind で再試行できる。
        val reg = src.substringAfter("fresh.registerCallback(newCallback, mainHandler)")
            .substringBefore("readNow(epoch)")
        assertTrue("registerCallback 失敗時に detach していない", reg.contains("detach()"))
    }

    // ============================================ 3. セッション選択の順位 --//

    @Test
    fun priorityPicksPlayingThenBufferingThenLast() {
        data class S(val pkg: String, val state: Int?)
        fun pick(list: List<S>, last: String?): String? = SessionAccess.pickByPriority(
            items = list,
            packageOf = { it.pkg },
            stateOf = { it.state },
            last = last
        )?.pkg

        // 再生中が最優先（バッファリング中や最後に使ったアプリより上）。
        assertEquals(
            "com.b",
            pick(
                listOf(
                    S("com.a", PlaybackState.STATE_BUFFERING),
                    S("com.b", PlaybackState.STATE_PLAYING),
                    S("com.c", PlaybackState.STATE_PAUSED)
                ),
                last = "com.c"
            )
        )
        // 再生中が無ければ BUFFERING / CONNECTING。
        assertEquals(
            "com.a",
            pick(
                listOf(
                    S("com.b", PlaybackState.STATE_PAUSED),
                    S("com.a", PlaybackState.STATE_BUFFERING),
                    S("com.c", PlaybackState.STATE_CONNECTING)
                ),
                last = "com.b"
            )
        )
        // どちらも無ければ最後に使ったアプリ。
        assertEquals(
            "com.c",
            pick(
                listOf(S("com.a", PlaybackState.STATE_PAUSED), S("com.c", PlaybackState.STATE_PAUSED)),
                last = "com.c"
            )
        )
        // v3.3.5: 再生中でも最後に使ったアプリでもない一時停止セッションしか
        // 無いときは、先頭の対応セッションを選ぶ（null にして別アプリを起こさない）。
        assertEquals("com.a", pick(listOf(S("com.a", PlaybackState.STATE_PAUSED)), last = "com.x"))
        assertEquals(null, pick(emptyList(), last = "com.x"))
    }

    // ================================== 4. バー更新の軽量化（API 31+） --//

    private fun placeM3TwoByThree(manager: AppWidgetManager): Int {
        val id = shadowOf(manager).createWidget(
            MaterialMusicWidgetProvider::class.java, R.layout.widget_m3_2x3
        )
        manager.updateAppWidgetOptions(id, Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 255)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 255)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 165)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 165)
        })
        return id
    }

    private fun setTrack(positionMs: Long, durationMs: Long = 600_000L, withArt: Boolean = false) {
        val builder = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, "長い曲")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "歌手")
            .putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs)
        if (withArt) builder.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, SampleArt.bitmap())
        NowPlaying.applyMetadata(builder.build())
        NowPlaying.isPlaying = true
        NowPlaying.applyPlaybackState(
            PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, positionMs, 1f, SystemClock.elapsedRealtime())
                .build()
        )
    }

    private fun runProgress(lyricChanged: Boolean): Boolean {
        val results = AtomicInteger(0)
        var delivered = false
        WidgetUpdater.updateProgressOnly(context, lyricChanged = lyricChanged) {
            delivered = it
            results.incrementAndGet()
        }
        val deadline = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < deadline && results.get() == 0) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            if (results.get() == 0) Thread.sleep(5)
        }
        assertEquals("更新の結果が返らない", 1, results.get())
        shadowOf(Looper.getMainLooper()).idle()
        return delivered
    }

    @Suppress("UNCHECKED_CAST")
    private fun sizedEntries(views: RemoteViews): List<RemoteViews> {
        val field = RemoteViews::class.java.getDeclaredField("mSizedRemoteViews")
        field.isAccessible = true
        return field.get(views) as? List<RemoteViews> ?: emptyList()
    }

    private fun lastRemoteViews(manager: AppWidgetManager, id: Int): RemoteViews? {
        val shadow = shadowOf(manager)
        val infosField = shadow.javaClass.getDeclaredField("widgetInfos")
        infosField.isAccessible = true
        val infos = infosField.get(shadow) as? Map<*, *> ?: return null
        val info = infos[id] ?: return null
        val rvField = info.javaClass.getDeclaredField("lastRemoteViews")
        rvField.isAccessible = true
        return rvField.get(info) as? RemoteViews
    }

    @Test
    fun barUpdateSendsTheFullSizeMapKeepingTitleArtAndButtonIntents() {
        // v3.3.4 監査 (P0): バーだけの更新でも、widget_progress だけを差し替える
        // 軽量 map ではなくフルの responsive() サイズ別 map を送る。どのサイズの
        // エントリにも、曲名・ジャケ写・操作ボタンの PendingIntent が入っている
        // （ランチャー再起動・画面回転・リサイズで作り直されても残る）。
        WidgetPrefs.setShowLyrics(context, false)
        WidgetPrefs.setShowProgress(context, true)
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)
        WidgetPrefs.setPlayerEnabled(context, NowPlaying.APPLE_MUSIC_PACKAGE, true)
        val manager = AppWidgetManager.getInstance(context)
        val id = placeM3TwoByThree(manager)
        setTrack(positionMs = 60_000L, withArt = true)

        assertTrue(runProgress(lyricChanged = false))
        val sent = lastRemoteViews(manager, id)
        assertNotNull("バーの更新が届いていない", sent)
        val entries = sizedEntries(sent!!)
        assertEquals("サイズ別 map のエントリ数が6でない", 6, entries.size)
        for (entry in entries) {
            val layout = entry.layoutId
            val touched = touchedViewIds(entry)
            assertTrue("$layout: 曲名を設定していない", touched.contains(R.id.widget_title))
            assertTrue("$layout: ジャケ写を設定していない", touched.contains(R.id.widget_art))
            assertTrue("$layout: 再生バーを設定していない", touched.contains(R.id.widget_progress))
            assertTrue(
                "$layout: 曲名がテキストとして設定されていない",
                touchedByMethod(entry, "setText").contains(R.id.widget_title)
            )
            assertTrue(
                "$layout: ジャケ写が Bitmap で設定されていない",
                touchedByMethod(entry, "setImageBitmap").contains(R.id.widget_art)
            )
            // 再生バーのビットマップも新しい内容で設定されている。
            assertTrue(
                "$layout: 再生バーが Bitmap で設定されていない",
                touchedByMethod(entry, "setImageBitmap").contains(R.id.widget_progress)
            )
            // ⏮ ▶ ⏭ の操作ボタンに PendingIntent が付いている。
            val clicks = clickPendingIntents(entry)
            for (clickId in listOf(R.id.widget_prev, R.id.widget_play, R.id.widget_next)) {
                assertTrue(
                    "$layout: 操作ボタン id=$clickId の PendingIntent が無い（${clicks.keys}）",
                    clicks.containsKey(clickId)
                )
                assertNotNull(
                    "$layout: 操作ボタン id=$clickId の PendingIntent が null",
                    clicks[clickId]
                )
            }
            // タップで音楽アプリを開くジャケ写・曲名にも PendingIntent が付いている。
            assertTrue(
                "$layout: ジャケ写／曲名のタップ用 PendingIntent が無い",
                clicks.containsKey(R.id.widget_art) || clicks.containsKey(R.id.widget_title) ||
                    clicks.containsKey(R.id.widget_title_halo)
            )
        }
        // 2×3 のエントリもちゃんと含まれている。
        val twoByThree = entries.firstOrNull { it.layoutId == R.layout.widget_m3_2x3 }
        assertNotNull("2×3 のエントリが無い", twoByThree)
        // 軽量な barOnlyUpdateViews / progressOnlyViews は使っていない（ソース確認）。
        val src = source("WidgetUpdater.kt")
        assertFalse("barOnlyUpdateViews が残っている", src.contains("fun barOnlyUpdateViews("))
        assertFalse("progressOnlyViews が残っている", src.contains("fun progressOnlyViews("))
        assertFalse("バー更新で barOnlyUpdateViews を呼んでいる", src.contains("barOnlyUpdateViews("))
    }

    /** RemoteViews の mActions を取り出す（テスト用のリフレクション）。 */
    @Suppress("UNCHECKED_CAST")
    private fun actionList(views: RemoteViews): List<Any> {
        val actionsField = RemoteViews::class.java.getDeclaredField("mActions")
        actionsField.isAccessible = true
        return actionsField.get(views) as? List<Any> ?: emptyList()
    }

    /** スーパークラスを辿ってフィールドを読む。 */
    private fun fieldValue(target: Any, name: String): Any? {
        var cls: Class<*>? = target.javaClass
        while (cls != null) {
            try {
                val f = cls.getDeclaredField(name)
                f.isAccessible = true
                return f.get(target)
            } catch (e: NoSuchFieldException) {
                cls = cls.superclass
            }
        }
        return null
    }

    /** RemoteViews のアクションが触る View の id を集める（テスト用のリフレクション）。 */
    private fun touchedViewIds(views: RemoteViews): Set<Int> {
        val result = HashSet<Int>()
        for (action in actionList(views)) {
            (fieldValue(action, "viewId") as? Int)?.let { result.add(it) }
        }
        return result
    }

    /** 指定のメソッド名で設定している View の id を集める（例: setText / setImageBitmap）。 */
    private fun touchedByMethod(views: RemoteViews, method: String): Set<Int> {
        val result = HashSet<Int>()
        for (action in actionList(views)) {
            if (fieldValue(action, "methodName") != method) continue
            (fieldValue(action, "viewId") as? Int)?.let { result.add(it) }
        }
        return result
    }

    /** setOnClickPendingIntent が付いている View の id → PendingIntent。 */
    private fun clickPendingIntents(views: RemoteViews): Map<Int, Any?> {
        val result = HashMap<Int, Any?>()
        for (action in actionList(views)) {
            if (!action.javaClass.simpleName.contains("SetOnClick")) continue
            val id = fieldValue(action, "viewId") as? Int ?: continue
            val response = fieldValue(action, "mResponse")
            val pending = response?.let { fieldValue(it, "mPendingIntent") }
                ?: fieldValue(action, "pendingIntent")
            result[id] = pending
        }
        return result
    }

    @Test
    fun unchangedBarIsNotSentAgain() {
        WidgetPrefs.setShowLyrics(context, false)
        WidgetPrefs.setShowProgress(context, true)
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)
        val manager = AppWidgetManager.getInstance(context)
        val id = placeM3TwoByThree(manager)
        setTrack(positionMs = 60_000L, durationMs = 3_600_000L)
        assertTrue(runProgress(lyricChanged = false))
        val first = lastRemoteViews(manager, id)
        assertNotNull(first)
        // 同じ状態でもう一度 → 同じピクセル位置なので送らない（結果は成功扱い）。
        assertTrue(runProgress(lyricChanged = false))
        assertTrue(
            "不変なのにバーを送り直している",
            lastRemoteViews(manager, id) === first
        )
    }

    @Test
    fun barFillPxAndIntervalBoundaries() {
        // バーの塗り幅（px）。0% は 0、100% はバー幅いっぱい。
        val full = WidgetUpdater.barFillPx(340f, 1f, 2f, 14f)
        assertEquals((340 * 2 - 14 * 2 * 2), full)
        assertEquals(0, WidgetUpdater.barFillPx(340f, 0f, 2f, 14f))
        assertEquals(full / 2, WidgetUpdater.barFillPx(340f, 0.5f, 2f, 14f))

        // 間隔は 1秒〜5秒に収まる。
        val width = 340f
        val scale = 2f
        val inset = 14f
        val short = WidgetUpdater.barSendIntervalMs(30_000L, width, scale, inset)
        assertEquals("短い曲は1秒", ProgressSync.TICK_MS, short)
        val long = WidgetUpdater.barSendIntervalMs(600_000L, width, scale, inset)
        assertTrue("長い曲の間隔が下限未満: $long", long >= ProgressSync.TICK_MS)
        val veryLong = WidgetUpdater.barSendIntervalMs(3_600_000L, width, scale, inset)
        assertEquals(
            "上限は5秒",
            WidgetUpdater.MAX_BAR_SEND_INTERVAL_MS,
            veryLong
        )
        assertEquals(ProgressSync.TICK_MS, WidgetUpdater.barSendIntervalMs(0L, width, scale, inset))
    }

    @Test
    fun barlessDesignsAndExternalNoProgressAreExcludedFromBarUpdates() {
        WidgetPrefs.setShowProgress(context, true)
        val m3TwoRow = WidgetUpdater.variants(WidgetUpdater.Style.M3)[4] // 2×3
        val m3OneRow = WidgetUpdater.variants(WidgetUpdater.Style.M3)[1] // 1×3

        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)
        assertTrue(WidgetUpdater.showsProgressBar(context, WidgetUpdater.Style.M3, m3TwoRow))
        assertTrue(WidgetUpdater.showsProgressBar(context, WidgetUpdater.Style.M3, m3OneRow))

        // 円形は2行（キャンバス）でバーを出さない。1行は XML なので出す。
        WidgetPrefs.setM3Design(context, M3Design.CIRCLE)
        assertFalse("CIRCLE の2行でバーを出す", WidgetUpdater.showsProgressBar(context, WidgetUpdater.Style.M3, m3TwoRow))
        assertTrue("CIRCLE の1行でバーを消している", WidgetUpdater.showsProgressBar(context, WidgetUpdater.Style.M3, m3OneRow))
        // レコードは正方形（2×2）専用。2×2 でバーを出さない。
        val m3Square = WidgetUpdater.variants(WidgetUpdater.Style.M3)[3]
        WidgetPrefs.setM3Design(context, M3Design.VINYL)
        assertFalse("VINYL の2×2でバーを出す", WidgetUpdater.showsProgressBar(context, WidgetUpdater.Style.M3, m3Square))
        // 全面ジャケットはバーを出さない。
        WidgetPrefs.setM3Design(context, M3Design.FULL_COVER)
        assertFalse(WidgetUpdater.showsProgressBar(context, WidgetUpdater.Style.M3, m3TwoRow))
        assertFalse(WidgetUpdater.showsProgressBar(context, WidgetUpdater.Style.M3, m3OneRow))
        // 円形（丸ジャケ）の2行は外周リングなので対象。
        WidgetPrefs.setM3Design(context, M3Design.CIRCLE_ART)
        assertTrue(WidgetUpdater.showsProgressBar(context, WidgetUpdater.Style.M3, m3TwoRow))
        // One UI は対象。
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)
        assertTrue(
            WidgetUpdater.showsProgressBar(
                context, WidgetUpdater.Style.ONE_UI,
                WidgetUpdater.variants(WidgetUpdater.Style.ONE_UI)[3]
            )
        )
        // 外部プリセットが progress=false なら出さない判定がソースにある。
        val src = source("WidgetUpdater.kt")
        val fn = src.substringAfter("internal fun showsProgressBar(")
            .substringBefore("internal fun barFillPx(")
        assertTrue("外部プリセットの progress を見ていない", fn.contains("preset.components.progress"))
    }

    // ================================== 5. セル実寸の向き別の組（表駆動） --//

    private fun options(minW: Int, maxW: Int, minH: Int, maxH: Int): Bundle = Bundle().apply {
        putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, minW)
        putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, maxW)
        putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, minH)
        putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, maxH)
    }

    private class CellRow(
        val opts: Bundle,
        val portraitSize: Pair<Float, Float>,
        val landscapeSize: Pair<Float, Float>,
        val unknownSize: Pair<Float, Float>
    )

    @Test
    fun cellSizeAndVariantFollowTheSameOrientationPair() {
        val portrait = Configuration.ORIENTATION_PORTRAIT
        val landscape = Configuration.ORIENTATION_LANDSCAPE
        val m3 = WidgetUpdater.variants(WidgetUpdater.Style.M3)

        // (minW, maxW, minH, maxH) → 縦の実寸 / 横の実寸 / 向き不明（従来値）
        val rows = listOf(
            CellRow(
                options(170, 340, 78, 165),
                portraitSize = 170f to 165f,
                landscapeSize = 340f to 78f,
                unknownSize = 340f to 165f
            ),
            CellRow(
                options(255, 255, 165, 165),
                portraitSize = 255f to 165f,
                landscapeSize = 255f to 165f,
                unknownSize = 255f to 165f
            ),
            CellRow(
                options(160, 300, 78, 184),
                portraitSize = 160f to 184f,
                landscapeSize = 300f to 78f,
                unknownSize = 300f to 184f
            ),
            CellRow(
                options(0, 0, 0, 0),
                portraitSize = 0f to 0f,
                landscapeSize = 0f to 0f,
                unknownSize = 0f to 0f
            )
        )
        for (row in rows) {
            assertEquals(
                "縦の組が違う: ${row.opts}",
                row.portraitSize,
                WidgetUpdater.cellSizeDp(row.opts, portrait)
            )
            assertEquals(
                "横の組が違う: ${row.opts}",
                row.landscapeSize,
                WidgetUpdater.cellSizeDp(row.opts, landscape)
            )
            assertEquals(
                "向き不明のフォールバックが違う: ${row.opts}",
                row.unknownSize,
                WidgetUpdater.cellSizeDp(row.opts, Configuration.ORIENTATION_UNDEFINED)
            )
            // MIN=MAX では向きで変わらない（従来と同一）。
            if (row.opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH) ==
                row.opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH)
            ) {
                assertEquals(
                    row.portraitSize,
                    WidgetUpdater.cellSizeDp(row.opts, landscape)
                )
            }
        }

        // variantFor の判定も同じ組を使う。
        val asymmetric = options(170, 340, 78, 165)
        assertEquals(160f, WidgetUpdater.variantFor(asymmetric, m3, portrait).widthDp)
        assertEquals(184f, WidgetUpdater.variantFor(asymmetric, m3, portrait).heightDp)
        assertEquals(340f, WidgetUpdater.variantFor(asymmetric, m3, landscape).widthDp)
        assertEquals(78f, WidgetUpdater.variantFor(asymmetric, m3, landscape).heightDp)
        // MIN=MAX は従来どおり（2×3 は 255×165 → list[4]）。
        val symmetric = options(255, 255, 165, 165)
        assertEquals(255f, WidgetUpdater.variantFor(symmetric, m3, portrait).widthDp)
        assertEquals(255f, WidgetUpdater.variantFor(symmetric, m3, landscape).widthDp)
        // 寸法が取れないときは既定（list[2] = 1×4 相当）。
        assertEquals(m3[2], WidgetUpdater.variantFor(options(0, 0, 0, 0), m3, portrait))
    }

    // ================================= 6. Provider の goAsync 化・安全整理 --//

    @Test
    fun bothProvidersUseGoAsyncAndTheSingleWorker() {
        for (provider in listOf("MusicWidgetProvider.kt", "MaterialMusicWidgetProvider.kt")) {
            val src = source(provider)
            assertTrue("$provider: goAsync を使っていない", src.contains("val pending = goAsync()"))
            assertTrue(
                "$provider: 単一ワーカーへ逃がしていない",
                src.contains("WidgetUpdater.runProviderAsync(pending)")
            )
            val changed = src.substringAfter("override fun onAppWidgetOptionsChanged(")
            assertTrue("$provider: options をコピーしていない", changed.contains("Bundle(newOptions)"))
            assertTrue("$provider: 古い options を捨てていない", changed.contains("optionsGeneration"))
            assertTrue(
                "$provider: 世代を appWidgetId ごとに進めていない",
                changed.contains("optionsGeneration.next(appWidgetId)")
            )
            assertTrue(
                "$provider: 世代を appWidgetId ごとに確かめていない",
                changed.contains("optionsGeneration.isCurrent(appWidgetId, generation)")
            )
            assertTrue(
                "$provider: appWidgetId ごとの世代クラスを使っていない",
                src.contains("PerWidgetGeneration()")
            )
            assertFalse("$provider: プロバイダ全体1本の AtomicLong が残っている", src.contains("AtomicLong(0L)"))
        }
        val updater = source("WidgetUpdater.kt")
        val update = updater.substringAfter("fun update(\n        context: Context,\n        manager: AppWidgetManager,\n        appWidgetId: Int,\n        options: Bundle,")
        assertTrue("update() が pushLock で直列化されていない", update.contains("synchronized(pushLock)"))
        assertTrue("update() が例外を捕まえていない", update.contains("catch (t: Throwable)"))
        assertTrue("update() が実寸を渡していない", update.contains("cellWidthDp(options, context)"))
        val app = source("AppState.kt")
        assertTrue(
            "AppState が updateAllAsync に統一されていない",
            app.contains("WidgetUpdater.updateAllAsync(activity.applicationContext)")
        )
        assertFalse("AppState に古い widgetExecutor が残っている", app.contains("widgetExecutor.execute"))

        // update() は例外を投げても呼び出し元へ伝播しない（落ちない）。
        try {
            WidgetUpdater.update(
                context, AppWidgetManager.getInstance(context), 999_999, Bundle(), WidgetUpdater.Style.M3
            )
        } catch (t: Throwable) {
            throw AssertionError("update() が例外を投げた: ${t.javaClass.simpleName}", t)
        }
    }

    @Test
    fun delayedM3SendHasGenerationGuard() {
        val src = source("WidgetUpdater.kt")
        assertTrue("送信世代が無い", src.contains("providerSendGenerations"))
        assertTrue("送信世代が (プロバイダ, appWidgetId) 単位でない", src.contains("ProviderSendKey(provider, appWidgetId)"))
        assertTrue(
            "updateProvider の各 id で世代を進めていない",
            src.contains("val sendGeneration = nextSendGeneration(provider, id)")
        )
        val delayed = src.substringAfter("} else if (sendOffsetMs > 0L) {")
            .substringBefore("} else {")
        assertTrue("遅延送信の世代確認が無い", delayed.contains("current != sendGeneration"))
        assertTrue(
            "遅延送信の世代確認が (プロバイダ, id) 単位でない",
            delayed.contains("ProviderSendKey(provider, id)")
        )
        val update = src.substringAfter(
            "fun update(\n        context: Context,\n        manager: AppWidgetManager,\n        appWidgetId: Int,\n        options: Bundle,"
        ).substringBefore("manager.updateAppWidget(appWidgetId, views)")
        assertTrue(
            "単発 update() が世代を進めていない",
            update.contains("nextSendGeneration(providerClassFor(style), appWidgetId)")
        )
    }

    @Test
    fun resizeGenerationIsSeparatedPerWidgetId() {
        val pairs = listOf(
            MusicWidgetProvider.optionsGeneration,
            MaterialMusicWidgetProvider.optionsGeneration
        )
        for (gen in pairs) {
            gen.clearForTest()
            val firstA = gen.next(101)
            val firstB = gen.next(102)
            assertTrue(gen.isCurrent(101, firstA))
            assertTrue(gen.isCurrent(102, firstB))
            // 同じ ID の新しいリサイズで、その ID の古い世代だけが無効になる。
            val secondA = gen.next(101)
            assertFalse("古い世代が最新のまま", gen.isCurrent(101, firstA))
            assertTrue(gen.isCurrent(101, secondA))
            // 別 ID の世代は巻き込まれない（前はここで別 ID の処理が捨てられていた）。
            assertTrue("別 ID の処理が捨てられる", gen.isCurrent(102, firstB))
        }
    }

    @Test
    fun delayedSendGenerationIsIsolatedPerWidgetAndUpdateCancelsOnlyItsOwnWidget() {
        WidgetPrefs.setShowLyrics(context, false)
        WidgetPrefs.setShowProgress(context, true)
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)
        val manager = AppWidgetManager.getInstance(context)
        val idA = placeM3TwoByThree(manager)
        val idB = placeM3TwoByThree(manager)
        setTrack(positionMs = 30_000L)
        // Robolectric の createWidget が裏で起動するプロバイダの初期処理が
        // 終わるのを待ってから、世代の検証を始める。
        drainProviderWorker()
        shadowOf(Looper.getMainLooper()).idle()

        // updateAllQuiet は One UI を即時、M3 を 18ms 遅れで送る。
        val beforeA = lastRemoteViews(manager, idA)
        val beforeB = lastRemoteViews(manager, idB)
        WidgetUpdater.updateAllQuiet(context)
        assertTrue(
            "待機前なのに M3 が届いている",
            lastRemoteViews(manager, idB) === beforeB && lastRemoteViews(manager, idA) === beforeA
        )

        // 待っている間に idA だけ単発 update()（リサイズ相当）が走る。
        WidgetUpdater.update(context, manager, idA, Bundle(), WidgetUpdater.Style.M3)
        val afterUpdate = lastRemoteViews(manager, idA)
        assertNotNull("単発 update() が idA に届いていない", afterUpdate)
        assertTrue("単発 update() が idA を更新していない", afterUpdate !== beforeA)

        // 18ms 待つ: idA は古い遅延送信が破棄され、単発 update の絵のまま。
        // idB の遅延送信は別 ID の update に巻き込まれずに届く。
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60))
        assertTrue(
            "同じ ID の単発 update 後に古い遅延送信が idA を上書きした",
            lastRemoteViews(manager, idA) === afterUpdate
        )
        assertNotNull(
            "別 ID の更新で idB の遅延送信が捨てられた",
            lastRemoteViews(manager, idB)
        )
        assertTrue(
            "idB の遅延送信が届いていない（前の状態のまま）",
            lastRemoteViews(manager, idB) !== beforeB
        )
        assertTrue(
            "idB の遅延送信は idA の update とは別の RemoteViews のはず",
            lastRemoteViews(manager, idB) !== afterUpdate
        )
    }

    /**
     * テスト用: Robolectric の createWidget が起動するプロバイダの初期処理
     * （onEnabled / onUpdate / onAppWidgetOptionsChanged）を、単一ワーカーの
     * 末尾にバリアを積んで待ち切る。これらが裏で走ったまま次の検証をすると
     * 世代や lastRemoteViews が競合するため。
     */
    private fun drainProviderWorker() {
        val done = AtomicInteger(0)
        WidgetUpdater.runProviderAsync(null) { done.incrementAndGet() }
        val deadline = System.currentTimeMillis() + 15_000L
        while (System.currentTimeMillis() < deadline && done.get() == 0) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            Thread.sleep(5)
        }
        assertEquals("プロバイダのワーカーが終わらない", 1, done.get())
        // ワーカーが投げた 18ms 遅延送信などを流し切る。
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(120))
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun providerUpdatePeriodIsTheThirtyMinuteSafetyNet() {
        for (name in listOf("music_widget_info.xml", "music_widget_m3_info.xml")) {
            val xml = File("src/main/res/xml/$name").readText()
            assertTrue(
                "$name: 30分の updatePeriodMillis が無い",
                xml.contains("android:updatePeriodMillis=\"1800000\"")
            )
        }
    }

    @Test
    fun listenerRebindsThroughTheSystemAndDoesNotRequeueARunningTicker() {
        val src = source("MusicNotificationListener.kt")
        val rebind = src.substringAfter("fun requestRebind(context: Context) {")
            .substringBefore("/** ウィジェットが置かれたら")
        assertTrue(
            "NotificationListenerService.requestRebind を使っていない",
            rebind.contains("NotificationListenerService.requestRebind(")
        )
        assertFalse("requestRebind に startService が残っている", rebind.contains("startService("))
        val sync = src.substringAfter("private fun syncProgressTicker() {")
            .substringBefore("/** 次のティックを1本だけ予約する。 */")
        assertTrue("回っているティッカーを再予約しないガードが無い", sync.contains("if (ticker.isScheduled) return"))
        assertFalse("回っているティッカーを cancel している", sync.contains("ticker.cancel()"))
        val start = src.substringAfter("override fun onStartCommand(")
            .substringBefore("private fun detach()")
        assertTrue("onStartCommand が stopSelf しない", start.contains("stopSelf(startId)"))
    }

    @Test
    fun nowPlayingOptimisticHoldIsUsedForToggle() {
        NowPlaying.reset()
        assertFalse(NowPlaying.isOptimisticHold())
        NowPlaying.markToggled(true)
        assertTrue("markToggled で楽観ホールドにならない", NowPlaying.isOptimisticHold())
        // controller が古い PAUSED のままでも、楽観ホールド中は NowPlaying を基準に反転する。
        val paused = state(PlaybackState.STATE_PAUSED, allActions)
        assertTrue(MediaActionReceiver.isPlayingForToggle(paused))
        NowPlaying.clear()
        assertFalse(MediaActionReceiver.isPlayingForToggle(paused))
        assertTrue(
            MediaActionReceiver.isPlayingForToggle(state(PlaybackState.STATE_PLAYING, allActions))
        )
    }

    @Test
    fun actionIntentAndOpenRelayUseTheSeparatedRequestCodeAndBalOptions() {
        assertTrue(WidgetUpdater.RC_OPEN_RELAY == 17)
        assertNotEquals("RC_LOCK(15) と重複している", 15, WidgetUpdater.RC_OPEN_RELAY)
        assertTrue("RC_NOTIFICATION_GUIDE が 18 でない", WidgetUpdater.RC_NOTIFICATION_GUIDE == 18)
        for (rc in listOf(11, 12, 13, 14, 15, 16, 17)) {
            assertNotEquals(
                "RC_NOTIFICATION_GUIDE が他の RC と重複している",
                rc,
                WidgetUpdater.RC_NOTIFICATION_GUIDE
            )
        }
        val launch = source("PlayerLaunch.kt")
        val open = launch.substringAfter("fun open(context: Context, packageName: String?): Boolean {")
            .substringBefore("internal fun sendPendingIntent(")
        assertTrue("RC_OPEN_RELAY を使っていない", open.contains("WidgetUpdater.RC_OPEN_RELAY"))
        assertFalse("RC_OPEN + 1 のまま", open.contains("WidgetUpdater.RC_OPEN + 1"))
        assertTrue(
            "open() が作成側（creator）の BAL opt-in を渡していない",
            open.contains("creatorOptions = creatorBalBundle()")
        )
        assertFalse("open() に分離前の balOptions() が残っている", open.contains("balOptions()"))
        assertTrue(
            "送信側（sender）の opt-in が無い",
            launch.contains("setPendingIntentBackgroundActivityStartMode(")
        )
        assertTrue(
            "作成側（creator）の opt-in が無い",
            launch.contains("setPendingIntentCreatorBackgroundActivityStartMode(")
        )
        // creator の opt-in は PendingIntent.getActivity の第5引数（Bundle）に渡す。
        assertTrue(
            "activityIntent が creatorOptions を受けていない",
            launch.contains("creatorOptions: android.os.Bundle? = null")
        )
        val activityIntent = launch.substringAfter("internal fun activityIntent(")
        val fiveArgCall = activityIntent.substringAfter("if (creatorOptions != null) {")
            .substringBefore("} else {")
        assertTrue(
            "getActivity の第5引数に creatorOptions を渡していない:",
            fiveArgCall.contains("creatorOptions\n") ||
                fiveArgCall.trimEnd().endsWith("creatorOptions")
        )
        assertTrue("5引数版の getActivity が無い", fiveArgCall.contains("PendingIntent.getActivity("))
        // sender の opt-in は pending.send の options に渡す（creator とは混ぜない）。
        val send = launch.substringAfter("internal fun sendPendingIntent(")
            .substringBefore("internal fun creatorBalBundle()")
        assertTrue(
            "sender の opt-in を付けて send していない",
            send.contains("pending.send(context.applicationContext, 0, null, null, null, null, sender)")
        )
        assertFalse(
            "send 側に creator の opt-in を混ぜている",
            send.contains("setPendingIntentCreatorBackgroundActivityStartMode")
        )
        val creator = launch.substringAfter("internal fun creatorBalBundle()")
            .substringBefore("internal fun senderBalBundle()")
        assertTrue(
            "creatorBalBundle が creator の opt-in を set していない",
            creator.contains("setPendingIntentCreatorBackgroundActivityStartMode") ||
                launch.substringAfter("private fun creatorBalOptions()")
                    .substringBefore("internal fun senderBalBundle()")
                    .contains("setPendingIntentCreatorBackgroundActivityStartMode(")
        )
        val verified = launch.substringAfter("fun openVerified(")
            .substringBefore("fun open(context: Context")
        assertTrue("openVerified に失敗ログが無い", verified.contains("open failed: no route"))
        // 実際に open() が呼べて中継 Activity が起動する。
        WidgetPrefs.setPlayerEnabled(context, NowPlaying.APPLE_MUSIC_PACKAGE, true)
        installLaunchable(NowPlaying.APPLE_MUSIC_PACKAGE)
        assertTrue(PlayerLaunch.open(context, NowPlaying.APPLE_MUSIC_PACKAGE))
        assertEquals(
            PlayerOpenActivity::class.java.name,
            shadowOf(app).nextStartedActivity?.component?.className
        )
    }

    @Test
    fun notificationGuideGoesThroughAPendingIntentWithCreatorBalOptions() {
        val receiver = source("MediaActionReceiver.kt")
        val start = receiver.indexOf("private fun openNotificationGuide(")
        assertTrue("openNotificationGuide が無い", start >= 0)
        val guide = receiver.substring(start)
        assertFalse("案内画面を直接 startActivity している", guide.contains("app.startActivity("))
        assertTrue("専用 requestCode を使っていない", guide.contains("WidgetUpdater.RC_NOTIFICATION_GUIDE"))
        assertTrue("PendingIntent 経由の activityIntent を使っていない", guide.contains("PlayerLaunch.activityIntent("))
        assertTrue("creator opt-in を渡していない", guide.contains("PlayerLaunch.creatorBalBundle()"))
        assertTrue("sendPendingIntent 経由で送っていない", guide.contains("PlayerLaunch.sendPendingIntent("))
        assertTrue("詳細設定の Intent が無い", guide.contains("Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS"))
        assertTrue("準備画面へのフォールバックが無い", guide.contains("MainActivity.EXTRA_OPEN_PREPARE"))
        assertTrue("設定一覧へのフォールバックが無い", guide.contains("Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"))
    }

    @Test
    fun graceTimerClearsAlbumArtAndArtTrackKeyTogether() {
        val art = SampleArt.bitmap()
        NowPlaying.applyMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, "前の曲")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "歌手")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, 200_000L)
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art)
                .build()
        )
        assertNotNull(NowPlaying.albumArt)
        assertEquals(NowPlaying.trackKey("前の曲", "歌手"), NowPlaying.artTrackKey)

        val expired = AtomicInteger(0)
        NowPlaying.onArtExpired = { expired.incrementAndGet() }
        try {
            // 曲送り直後（ジャケ写なし）: 前の絵はグレース中だけ残り、キーは前の曲のまま。
            NowPlaying.applyMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, "次の曲")
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, "歌手")
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, 200_000L)
                    .build()
            )
            assertNotNull("グレース中の前の絵が消えている", NowPlaying.albumArt)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_000))
            assertNotNull("グレース中に早く消えている", NowPlaying.albumArt)
            assertEquals("早すぎる onArtExpired", 0, expired.get())
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
            assertNull("グレース後に絵が残っている", NowPlaying.albumArt)
            assertNull("グレース後に artTrackKey が残っている", NowPlaying.artTrackKey)
            assertEquals("onArtExpired が1回呼ばれない", 1, expired.get())

            // ソース: タイマー内でロックを取り、albumArt と artTrackKey の両方をクリアする。
            val src = source("NowPlaying.kt")
            val timer = src.substringAfter("artHandler.postDelayed({")
                .substringBefore("}, ART_GRACE_MS)")
            assertTrue("タイマーが sessionStateLock を取っていない", timer.contains("synchronized(sessionStateLock)"))
            assertTrue("albumArt をクリアしていない", timer.contains("albumArt = null"))
            assertTrue("artTrackKey をクリアしていない", timer.contains("artTrackKey = null"))
        } finally {
            NowPlaying.onArtExpired = null
        }
    }

    @Test
    fun newArtDuringGraceIsNotClearedByTheOldTimer() {
        val art = SampleArt.bitmap()
        NowPlaying.applyMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, "曲A")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "歌手")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, 200_000L)
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art)
                .build()
        )
        // 曲B（ジャケ写なし）→ グレースのタイマーが動き出す。
        NowPlaying.applyMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, "曲B")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "歌手")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, 200_000L)
                .build()
        )
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        // グレース中に曲Bのジャケ写が届く。
        NowPlaying.applyMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, "曲B")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "歌手")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, 200_000L)
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art)
                .build()
        )
        // 曲Aのときの古いタイマーの期限（1500ms）を越えても消されない。
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2_000))
        assertNotNull("古いタイマーが新しいジャケ写を消した", NowPlaying.albumArt)
        assertEquals(
            "artTrackKey が曲Bのままになっていない",
            NowPlaying.trackKey("曲B", "歌手"),
            NowPlaying.artTrackKey
        )
        assertNotNull(NowPlaying.albumArtFor("曲B", "歌手"))
    }

    @Test
    fun quietActivitiesUseApi34TransitionOverride() {
        for (name in listOf("MediaActionActivity.kt", "PlayerOpenActivity.kt")) {
            val src = source(name)
            assertTrue("$name: overrideActivityTransition に分岐していない", src.contains("overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)"))
            assertTrue("$name: API 34 の判定が無い", src.contains("Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE"))
            assertTrue("$name: 旧 OS の overridePendingTransition が消えた", src.contains("overridePendingTransition(0, 0)"))
        }
    }

    // ================================== 7. その他の描画修正（ソース確認） --//

    @Test
    fun bindUsesAlbumArtForTheCurrentTrackAndAlbumInkForTheBar() {
        val src = source("WidgetUpdater.kt")
        assertTrue(
            "bind が albumArtFor を使っていない",
            src.contains("val art = artOverride ?: NowPlaying.albumArtFor(NowPlaying.title, NowPlaying.artist)")
        )
        assertFalse(
            "bind に NowPlaying.albumArt が残っている",
            src.contains("val art = artOverride ?: NowPlaying.albumArt\n")
        )
        val b = src.substringAfter("bindProgress(\n            context, views, m3, variant,")
            .substringBefore("if (m3 && remotePreset != null)")
        assertTrue("albumMode でも albumInk を渡していない", b.contains("if (albumMode) albumInk else oneUiInk"))
        assertFalse("albumMode で INK_WHITE 固定が残っている", b.contains("if (albumMode) INK_WHITE"))

        // 外部プリセット時は GONE にする widget_art に Bitmap を入れない（判定を先に行う）。
        val ext = src.indexOf("val externalPreset = m3 && remotePreset != null")
        val setArt = src.indexOf("views.setImageViewBitmap(\n                    R.id.widget_art,", ext)
        val gone = src.indexOf("views.setViewVisibility(R.id.widget_art, View.GONE)", ext)
        assertTrue("externalPreset の判定が無い", ext >= 0)
        assertTrue("GONE の分岐が Bitmap を入れる分岐より前でない", gone in 0 until setArt)
    }

    @Test
    fun m3CanvasCacheKeyIncludesUpdateAvailableAndGradientGuardsZeroLength() {
        val canvas = source("M3Canvas.kt")
        val key = canvas.substringAfter("private fun cacheKey(i: Inputs, scale: Float): String")
            .substringBefore("/**\n     * コンテナ（枠）の角丸")
        assertTrue("cacheKey に updateAvailable が無い", key.contains("i.updateAvailable"))
        val engine = source("RemoteWidgetEngine.kt")
        val grad = engine.substringAfter("private fun linearGradient(")
            .substringBefore("/** ジャケ写を形に切り抜いて置く。 */")
        assertTrue("ゼロ長線分のフォールバックが無い", grad.contains("if (x0 == x1 && y0 == y1)"))
        assertTrue("単色フォールバックになっていない", grad.contains("intArrayOf(solid, solid)"))
        // 実行: ゼロ長線分の line 要素でも落ちない。
        val zero = RemoteWidgetPreset(
            id = "zero-${System.nanoTime()}",
            name = "zero",
            renderer = "canvas_v1",
            background = null,
            backgroundColor = 0xFF101010.toInt(),
            elements = listOf(
                RemoteDesignElement(
                    type = "line", x = 0.5f, y = 0.5f, width = 0f, height = 0f,
                    radius = 0f, color = 0xFFFFFFFF.toInt(), alpha = 255, strokeWidth = 0.02f,
                    gradient = RemoteGradient("linear", listOf(0xFFFF0000.toInt(), 0xFF0000FF.toInt()), 0)
                )
            ),
            components = RemoteDesignComponents(
                title = false, artist = false, lyrics = false,
                albumArt = false, progress = false, playPause = false
            )
        )
        val bitmap = RemoteWidgetEngine.render(zero, 170f, 78f, art = null)
        assertTrue(bitmap.width > 0 && bitmap.height > 0)
    }

    @Test
    fun bitmapCapsKeepFullCoverPresetAndBlurLight() {
        // 全面ジャケット: 長辺 640px 以内（比率は保つ）。
        val cover = WidgetBackground.fullCover(
            art = null, widthDp = 340f, heightDp = 165f,
            shape = WidgetShapes.SQUIRCLE, scrim = false
        )
        assertTrue("全面ジャケットの幅が上限超え: ${cover.width}", cover.width <= RemoteWidgetEngine.BACKGROUND_MAX_PX)
        assertTrue("全面ジャケットの高さが上限超え: ${cover.height}", cover.height <= RemoteWidgetEngine.BACKGROUND_MAX_PX)
        assertTrue("比率が崩れた: ${cover.width}x${cover.height}", cover.width > cover.height)

        // 外部プリセットも長辺 640px 以内。
        val preset = RemoteWidgetPreset(
            id = "cap-${System.nanoTime()}",
            name = "cap",
            renderer = "canvas_v1",
            background = RemoteGradient("linear", listOf(0xFF112233.toInt(), 0xFF445566.toInt()), 90),
            backgroundColor = null,
            elements = emptyList(),
            components = RemoteDesignComponents()
        )
        val rendered = RemoteWidgetEngine.render(preset, 340f, 165f, art = null)
        assertTrue("外部プリセットの幅が上限超え: ${rendered.width}", rendered.width <= RemoteWidgetEngine.BACKGROUND_MAX_PX)
        assertTrue("外部プリセットの高さが上限超え: ${rendered.height}", rendered.height <= RemoteWidgetEngine.BACKGROUND_MAX_PX)

        // ぼかし・ガラスは設計幅に比例（小さい方が軽い）。
        val art = SampleArt.bitmap()
        val blurSmall = WidgetBackground.albumBlur(170f, 78f, null, art)
        val blurLarge = WidgetBackground.albumBlur(340f, 78f, null, art)
        assertTrue("ぼかし幅が設計幅に比例していない: ${blurSmall.width} vs ${blurLarge.width}", blurSmall.width < blurLarge.width)
        assertTrue("ぼかし幅が上限超え", blurLarge.width <= 480)
        val glassSmall = WidgetBackground.glass(170f, 78f, null, darkSurface = true, rim = true)
        val glassLarge = WidgetBackground.glass(340f, 78f, null, darkSurface = true, rim = true)
        assertTrue("ガラス幅が設計幅に比例していない: ${glassSmall.width} vs ${glassLarge.width}", glassSmall.width < glassLarge.width)
        assertTrue("ガラス幅が上限超え", glassLarge.width <= 480)
    }

    @Test
    fun showProgressFalseHidesBarAndDoesNotRegressLyrics() {
        WidgetPrefs.setShowProgress(context, false)
        assertFalse(WidgetUpdater.showsProgressBar(context, WidgetUpdater.Style.ONE_UI, WidgetUpdater.variants(WidgetUpdater.Style.ONE_UI)[0]))
        WidgetPrefs.setShowProgress(context, true)
        // 進行バーの高さ・位置の DOM 確認: 1×2 の progress は 5dp 下余白。
        val xml = File("src/main/res/layout/widget_1x2.xml").readText()
        val block = xml.substringAfter("android:id=\"@+id/widget_progress\"").substringBefore("/>")
        assertTrue(block.contains("android:layout_marginBottom=\"5dp\""))
        assertTrue(block.contains("android:layout_gravity=\"bottom\""))
    }
}
