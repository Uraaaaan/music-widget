package com.musicwidget.app

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.session.PlaybackState
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
 * v3.3.5 の回帰テスト。
 *
 *  - Apple Music の操作ボタン（通知 Action の PendingIntent 経由・タイトル一致・
 *    位置フォールバック・見つからないときは従来の transportControls へ）
 *  - requiredActions の ACTION_PLAY_PAUSE 対応
 *  - アプリを開くたびの外部設定取得（連打防止は短い間隔だけ）
 *  - プレビューのサンプル表記（example / example）・版・更新履歴
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WidgetV335Test {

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

    private fun grantNotificationAccess(granted: Boolean) {
        val component = ComponentName(context, MusicNotificationListener::class.java)
            .flattenToString()
        Settings.Secure.putString(
            context.contentResolver,
            "enabled_notification_listeners",
            if (granted) component else ""
        )
    }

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

    private fun handleActionNow(action: String, check: () -> Unit) {
        val finished = AtomicInteger(0)
        MediaActionReceiver.handleAction(context, action) { finished.incrementAndGet() }
        shadowOf(Looper.getMainLooper()).idle()
        check()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2_500L))
        assertEquals("後始末が1回呼ばれない", 1, finished.get())
    }

    private fun pending(actionName: String, requestCode: Int): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            requestCode,
            Intent("com.musicwidget.test.$actionName"),
            PendingIntent.FLAG_IMMUTABLE
        )

    private fun entry(
        index: Int,
        title: String?,
        pending: PendingIntent?
    ): MusicNotificationListener.NotificationActionEntry =
        MusicNotificationListener.NotificationActionEntry(index, title, pending)

    private fun wasBroadcast(actionName: String): Boolean =
        shadowOf(app).broadcastIntents.any { it.action == "com.musicwidget.test.$actionName" }

    // ===================================== 1. Apple Music の通知 Action 選択 --//

    @Test
    fun appleActionSelectionPrefersTitleMatches() {
        val prev = entry(0, "前のアイテム", pending("PREV", 1))
        val toggle = entry(1, "一時停止", pending("TOGGLE", 2))
        val next = entry(2, "次のアイテム", pending("NEXT", 3))
        val actions = listOf(prev, toggle, next)

        assertEquals(0, MediaActionReceiver.selectAppleNotificationAction(WidgetUpdater.ACTION_PREVIOUS, actions)?.index)
        assertEquals(1, MediaActionReceiver.selectAppleNotificationAction(WidgetUpdater.ACTION_TOGGLE, actions)?.index)
        assertEquals(2, MediaActionReceiver.selectAppleNotificationAction(WidgetUpdater.ACTION_NEXT, actions)?.index)

        // 英語のタイトルでも一致する。
        val english = listOf(
            entry(0, "Previous", pending("PREV", 4)),
            entry(1, "Play", pending("TOGGLE", 5)),
            entry(2, "Next", pending("NEXT", 6))
        )
        assertEquals(1, MediaActionReceiver.selectAppleNotificationAction(WidgetUpdater.ACTION_TOGGLE, english)?.index)
        assertEquals(2, MediaActionReceiver.selectAppleNotificationAction(WidgetUpdater.ACTION_NEXT, english)?.index)

        // タイトル一致を位置より優先する（並びが違ってもタイトルで選ぶ）。
        val reordered = listOf(
            entry(0, "Next", pending("NEXT", 7)),
            entry(1, "Previous", pending("PREV", 8)),
            entry(2, "Pause", pending("TOGGLE", 9))
        )
        assertEquals(0, MediaActionReceiver.selectAppleNotificationAction(WidgetUpdater.ACTION_NEXT, reordered)?.index)
        assertEquals(1, MediaActionReceiver.selectAppleNotificationAction(WidgetUpdater.ACTION_PREVIOUS, reordered)?.index)
        assertEquals(2, MediaActionReceiver.selectAppleNotificationAction(WidgetUpdater.ACTION_TOGGLE, reordered)?.index)
    }

    @Test
    fun appleActionSelectionFallsBackToPositionWhenTitlesDoNotMatch() {
        val actions = listOf(
            entry(0, "不明0", pending("PREV", 11)),
            entry(1, "不明1", pending("TOGGLE", 12)),
            entry(2, "不明2", pending("NEXT", 13))
        )
        assertEquals(0, MediaActionReceiver.selectAppleNotificationAction(WidgetUpdater.ACTION_PREVIOUS, actions)?.index)
        assertEquals(1, MediaActionReceiver.selectAppleNotificationAction(WidgetUpdater.ACTION_TOGGLE, actions)?.index)
        assertEquals(2, MediaActionReceiver.selectAppleNotificationAction(WidgetUpdater.ACTION_NEXT, actions)?.index)

        // 3つ未満でタイトルも一致しなければ選ばない（従来の経路へ戻す）。
        val two = listOf(entry(0, "不明0", pending("A", 14)), entry(1, "不明1", pending("B", 15)))
        assertNull(MediaActionReceiver.selectAppleNotificationAction(WidgetUpdater.ACTION_TOGGLE, two))
        assertNull(MediaActionReceiver.selectAppleNotificationAction(WidgetUpdater.ACTION_NEXT, emptyList()))
    }

    // ================================= 2. Apple Music の操作経路（実動作） --//

    private val allActions = PlaybackState.ACTION_PLAY.toLong() or
        PlaybackState.ACTION_PAUSE.toLong() or
        PlaybackState.ACTION_SKIP_TO_NEXT.toLong() or
        PlaybackState.ACTION_SKIP_TO_PREVIOUS.toLong()

    @Test
    fun appleToggleSendsTheNotificationPendingIntentInsteadOfTransportControls() {
        val fake = FakeControls(
            playbackState = state(PlaybackState.STATE_PAUSED, allActions)
        )
        MediaActionReceiver.controlsProvider = { fake }
        val toggle = pending("APPLE_TOGGLE", 21)
        MediaActionReceiver.appleActionsProvider = {
            listOf(
                entry(0, "前のアイテム", pending("APPLE_PREV", 22)),
                entry(1, "一時停止", toggle),
                entry(2, "次のアイテム", pending("APPLE_NEXT", 23))
            )
        }
        WidgetPrefs.setPlayerEnabled(context, NowPlaying.APPLE_MUSIC_PACKAGE, true)
        installLaunchable(NowPlaying.APPLE_MUSIC_PACKAGE)
        NowPlaying.isPlaying = false

        handleActionNow(WidgetUpdater.ACTION_TOGGLE) {
            assertTrue("Apple は通知 Action の PendingIntent を送っていない", wasBroadcast("APPLE_TOGGLE"))
            assertTrue("Apple なのに transportControls を呼んでいる", fake.calls.isEmpty())
            assertTrue("一時停止中でも一時停止 Action を再生トグルとして楽観表示する", NowPlaying.isPlaying)
            assertNull("操作が成功したのに音楽アプリを起動した", shadowOf(app).nextStartedActivity)
        }
    }

    @Test
    fun applePausedSessionResumesThroughTheSamePauseActionTitle() {
        // 実機では PAUSED 中でも idx=1（「一時停止」）が再生再開トグルとして動く。
        // タイトルが「一時停止」のままでも、送れば再生される（向きで拒否しない）。
        val fake = FakeControls(
            playbackState = state(PlaybackState.STATE_PAUSED, allActions)
        )
        MediaActionReceiver.controlsProvider = { fake }
        MediaActionReceiver.appleActionsProvider = {
            listOf(
                entry(0, "前のアイテム", pending("P0", 31)),
                entry(1, "一時停止", pending("APPLE_PAUSE_TITLE", 32)),
                entry(2, "次のアイテム", pending("P2", 33))
            )
        }
        WidgetPrefs.setPlayerEnabled(context, NowPlaying.APPLE_MUSIC_PACKAGE, true)
        installLaunchable(NowPlaying.APPLE_MUSIC_PACKAGE)

        handleActionNow(WidgetUpdater.ACTION_TOGGLE) {
            assertTrue("PAUSED 中の「一時停止」Action を送っていない", wasBroadcast("APPLE_PAUSE_TITLE"))
            assertTrue("一時停止 Action を送ったのに楽観表示が再生中にならない", NowPlaying.isPlaying)
            assertTrue(fake.calls.isEmpty())
        }
    }

    @Test
    fun appleNextAndPreviousSendTheirNotificationPendingIntents() {
        val fake = FakeControls(
            playbackState = state(PlaybackState.STATE_PLAYING, allActions)
        )
        MediaActionReceiver.controlsProvider = { fake }
        MediaActionReceiver.appleActionsProvider = {
            listOf(
                entry(0, "前のアイテム", pending("APPLE_PREV", 41)),
                entry(1, "一時停止", pending("APPLE_TOGGLE", 42)),
                entry(2, "次のアイテム", pending("APPLE_NEXT", 43))
            )
        }
        WidgetPrefs.setPlayerEnabled(context, NowPlaying.APPLE_MUSIC_PACKAGE, true)
        installLaunchable(NowPlaying.APPLE_MUSIC_PACKAGE)

        handleActionNow(WidgetUpdater.ACTION_NEXT) {
            assertTrue("Apple の次へを通知 Action で送っていない", wasBroadcast("APPLE_NEXT"))
            assertTrue("Apple なのに transportControls の next を呼んでいる", fake.calls.isEmpty())
        }
        handleActionNow(WidgetUpdater.ACTION_PREVIOUS) {
            assertTrue("Apple の前へを通知 Action で送っていない", wasBroadcast("APPLE_PREV"))
            assertTrue("Apple なのに transportControls の previous を呼んでいる", fake.calls.isEmpty())
        }
    }

    @Test
    fun appleFallsBackToTransportControlsWhenNoNotificationActionIsAvailable() {
        val fake = FakeControls(
            playbackState = state(PlaybackState.STATE_PAUSED, allActions)
        )
        MediaActionReceiver.controlsProvider = { fake }
        // リスナー未バインド・通知なし相当。
        MediaActionReceiver.appleActionsProvider = { null }
        WidgetPrefs.setPlayerEnabled(context, NowPlaying.APPLE_MUSIC_PACKAGE, true)
        installLaunchable(NowPlaying.APPLE_MUSIC_PACKAGE)

        handleActionNow(WidgetUpdater.ACTION_TOGGLE) {
            assertEquals("通知 Action が無いときの transportControls フォールバックが無い", listOf("play"), fake.calls.toList())
            assertTrue("楽観表示にならない", NowPlaying.isPlaying)
        }
    }

    @Test
    fun appleFallsBackToTransportControlsWhenTheNotificationPendingIntentFails() {
        val fake = FakeControls(
            playbackState = state(PlaybackState.STATE_PAUSED, allActions)
        )
        MediaActionReceiver.controlsProvider = { fake }
        // actionIntent が無い（送れない）Action。
        MediaActionReceiver.appleActionsProvider = {
            listOf(
                entry(0, "前のアイテム", pending("APPLE_PREV", 51)),
                entry(1, "一時停止", null),
                entry(2, "次のアイテム", pending("APPLE_NEXT", 52))
            )
        }
        WidgetPrefs.setPlayerEnabled(context, NowPlaying.APPLE_MUSIC_PACKAGE, true)
        installLaunchable(NowPlaying.APPLE_MUSIC_PACKAGE)

        handleActionNow(WidgetUpdater.ACTION_TOGGLE) {
            assertEquals("送れない通知 Action のとき transportControls へ戻っていない", listOf("play"), fake.calls.toList())
        }
    }

    @Test
    fun spotifyStillUsesTransportControlsAndNeverTouchesAppleNotifications() {
        val fake = FakeControls(
            packageName = NowPlaying.SPOTIFY_PACKAGE,
            playbackState = state(PlaybackState.STATE_PAUSED, allActions)
        )
        MediaActionReceiver.controlsProvider = { fake }
        var providerCalled = false
        MediaActionReceiver.appleActionsProvider = {
            providerCalled = true
            listOf(entry(0, "前のアイテム", pending("SPOTIFY_SHOULD_NOT_SEND", 61)))
        }
        WidgetPrefs.setPlayerEnabled(context, NowPlaying.SPOTIFY_PACKAGE, true)
        installLaunchable(NowPlaying.SPOTIFY_PACKAGE)

        handleActionNow(WidgetUpdater.ACTION_TOGGLE) {
            assertEquals(listOf("play"), fake.calls.toList())
            assertFalse("Spotify なのに Apple の通知 Action を見に行った", providerCalled)
            assertFalse("Spotify なのに Apple の通知 PendingIntent を送った", wasBroadcast("SPOTIFY_SHOULD_NOT_SEND"))
            assertTrue(NowPlaying.isPlaying)
        }
    }

    @Test
    fun appleNotificationActionTitleMatchingIsCaseInsensitive() {
        assertTrue(MediaActionReceiver.matchesAppleActionTitle(WidgetUpdater.ACTION_NEXT, "NEXT"))
        assertTrue(MediaActionReceiver.matchesAppleActionTitle(WidgetUpdater.ACTION_NEXT, "Skip"))
        assertTrue(MediaActionReceiver.matchesAppleActionTitle(WidgetUpdater.ACTION_PREVIOUS, "Previous"))
        assertTrue(MediaActionReceiver.matchesAppleActionTitle(WidgetUpdater.ACTION_PREVIOUS, "前へ"))
        assertTrue(MediaActionReceiver.matchesAppleActionTitle(WidgetUpdater.ACTION_TOGGLE, "PLAY"))
        assertTrue(MediaActionReceiver.matchesAppleActionTitle(WidgetUpdater.ACTION_TOGGLE, "Pause"))
        assertTrue(MediaActionReceiver.matchesAppleActionTitle(WidgetUpdater.ACTION_TOGGLE, "再生"))
        assertTrue(MediaActionReceiver.matchesAppleActionTitle(WidgetUpdater.ACTION_TOGGLE, "一時停止"))
        // 「Skip to previous」を NEXT の "skip" で誤って拾わない。
        assertFalse(MediaActionReceiver.matchesAppleActionTitle(WidgetUpdater.ACTION_NEXT, "Skip to previous"))
    }

    @Test
    fun appleToggleTitleExcludesSkipTitlesAndUsesWordBoundaries() {
        // v3.3.5: 前後スキップのタイトルは TOGGLE として拾わない。
        assertFalse(MediaActionReceiver.matchesAppleActionTitle(WidgetUpdater.ACTION_TOGGLE, "Next"))
        assertFalse(MediaActionReceiver.matchesAppleActionTitle(WidgetUpdater.ACTION_TOGGLE, "Previous"))
        assertFalse(MediaActionReceiver.matchesAppleActionTitle(WidgetUpdater.ACTION_TOGGLE, "Skip"))
        assertFalse(MediaActionReceiver.matchesAppleActionTitle(WidgetUpdater.ACTION_TOGGLE, "次のアイテム"))
        assertFalse(MediaActionReceiver.matchesAppleActionTitle(WidgetUpdater.ACTION_TOGGLE, "前のアイテム"))
        // 英語の play / pause は単語として一致するときだけ。
        assertTrue(MediaActionReceiver.matchesAppleActionTitle(WidgetUpdater.ACTION_TOGGLE, "Play/Pause"))
        assertFalse(MediaActionReceiver.matchesAppleActionTitle(WidgetUpdater.ACTION_TOGGLE, "Replay"))
        assertFalse(MediaActionReceiver.matchesAppleActionTitle(WidgetUpdater.ACTION_TOGGLE, "Show playlist"))
    }

    @Test
    fun fadeConsumeIsExclusiveAndStoreFrameKeepsExistingKey() {
        WidgetTransition.resetForTest()
        WidgetTransition.armFade()
        assertTrue(WidgetTransition.consumeFade())
        assertFalse("fadeArmed が2回目の consumeFade で消えない", WidgetTransition.consumeFade())

        (0 until 12).forEach { i ->
            WidgetTransition.storeFrame("k$i", Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))
        }
        // k0 を最近使った状態にしておく（アクセス順 LinkedHashMap なので末尾へ移動）。
        assertNotNull(WidgetTransition.frame("k0"))
        // 既にあるキーの更新では追い出さない（旧実装だと先頭の k1 が消えていた）。
        WidgetTransition.storeFrame("k0", Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))
        assertNotNull("既存キーの更新で k1 が追い出された", WidgetTransition.frame("k1"))
        // 新規追加のときは最も使われていないもの（いまは k2）から追い出す。
        WidgetTransition.storeFrame("k12", Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))
        assertNull("上限超過で最も古い k2 が追い出されない", WidgetTransition.frame("k2"))
        assertNotNull(WidgetTransition.frame("k0"))
    }

    @Test
    fun cleanupAndSafetyFixesAreWiredInTheSources() {
        val state = source("AppState.kt")
        val dispose = state.substringAfter("fun dispose() {").substringBefore("fun setRemoteColorPreset")
        assertTrue("定期タスクを解除していない", dispose.contains("remoteCheckHandler.removeCallbacks(remoteCheckTask)"))
        assertTrue("未処理コールバックを解除していない", dispose.contains("updateCheckHandler.removeCallbacksAndMessages(null)"))
        val fetch = state.substringAfter("private fun fetchRemoteConfigInBackground()")
            .substringBefore("private var remoteFetching")
        val tail = fetch.substringAfter(".start()")
        assertTrue("スレッド起動失敗の catch が無い", tail.contains("catch (t: Throwable)"))
        assertTrue("スレッド起動失敗で remoteFetching を戻していない", tail.contains("remoteFetching = false"))

        val main = source("MainActivity.kt")
        val destroy = main.substringAfter("override fun onDestroy()").substringBefore("override fun onResume()")
        assertTrue("onDestroy で AppState を破棄していない", destroy.contains("appState?.dispose()"))

        val listener = source("MusicNotificationListener.kt")
        val active = listener.substringAfter("fun activeAppleNotificationActions()")
            .substringBefore("const val ACTION_SYNC_PROGRESS")
        assertTrue("CATEGORY_TRANSPORT 優先が無い", active.contains("CATEGORY_TRANSPORT"))
        assertTrue("EXTRA_MEDIA_SESSION 優先が無い", active.contains("EXTRA_MEDIA_SESSION"))

        val receiver = source("MediaActionReceiver.kt")
        assertTrue("TOGGLE から前後スキップを除外していない", receiver.contains("!prev && !next"))

        val transition = source("WidgetTransition.kt")
        val consume = transition.substringAfter("fun consumeFade()").substringBefore("fun fadeSettleDelayMs")
        assertTrue("consumeFade が lock を使っていない", consume.contains("synchronized(lock)"))
        val store = transition.substringAfter("fun storeFrame(").substringBefore("fun nextFadeTarget")
        assertTrue(
            "storeFrame の LRU 条件が違う",
            store.contains("!frames.containsKey(key) && frames.size >= FRAME_LIMIT")
        )
    }

    // ================================ 3. アプリを開くたびの外部設定取得 --//

    @Test
    fun remoteConfigAutoCheckThrottleIsShortAndPeriodicStaysSixHours() {
        assertTrue(
            "連打防止の間隔が数秒〜数十秒になっていない: ${RemoteConfigManager.AUTO_CHECK_INTERVAL_MS}",
            RemoteConfigManager.AUTO_CHECK_INTERVAL_MS in 1_000L..60_000L
        )
        assertEquals(
            "開いている間の定期確認が6時間でない",
            6L * 60L * 60L * 1000L,
            RemoteConfigManager.PERIODIC_CHECK_INTERVAL_MS
        )
        // 実コード: アプリを開くたび（refresh）に取りに行く。
        val appState = source("AppState.kt")
        val refresh = appState.substringAfter("fun refresh() {").substringBefore("fun push()")
        assertTrue(
            "refresh がアプリを開くたびに外部設定を取りに行っていない",
            refresh.contains("fetchRemoteConfigInBackground()")
        )
        assertTrue(
            "定期確認が6時間おきの定数を見ていない",
            appState.contains("RemoteConfigManager.PERIODIC_CHECK_INTERVAL_MS")
        )
    }

    @Test
    fun remoteConfigAutoCheckAttemptsAgainAfterTheShortThrottle() {
        RemoteConfigManager.clear(context)
        val failing = object : RemoteConfigRepository.Fetcher {
            override fun get(url: String, maxBytes: Int) =
                RemoteConfigRepository.FetchResult(false, RemoteConfigStatus.FETCH_FAILED)
        }
        val t0 = 1_000_000L
        RemoteConfigManager.autoCheck(context, t0, failing)
        assertEquals(t0, WidgetPrefs.remoteConfigLastAttempt(context))

        // 連打防止の間隔内は通信しない（試行時刻も変わらない）。
        val within = t0 + RemoteConfigManager.AUTO_CHECK_INTERVAL_MS - 1
        RemoteConfigManager.autoCheck(context, within, failing)
        assertEquals(t0, WidgetPrefs.remoteConfigLastAttempt(context))

        // 短い間隔を過ぎれば、また試す（アプリを開き直したとき）。
        val after = t0 + RemoteConfigManager.AUTO_CHECK_INTERVAL_MS
        RemoteConfigManager.autoCheck(context, after, failing)
        assertEquals(after, WidgetPrefs.remoteConfigLastAttempt(context))
    }

    // ====================================== 4. 版・更新履歴・サンプル表記 --//

    @Test
    fun versionAndChangelogAreForThreeThreeFive() {
        assertEquals("4.0-beta1.0", BuildConfig.VERSION_NAME)
        assertEquals(70, BuildConfig.VERSION_CODE)
        assertEquals(R.string.update_40b1_changes, Changelog.latestRes())
        assertEquals(R.string.update_336_changes, Changelog.latestRes("3.3.6"))
        assertEquals(R.string.update_334_changes, Changelog.latestRes("3.3.4"))
        val text = context.getString(R.string.update_335_changes)
        assertTrue(text.contains("Apple Music"))
        assertTrue(text.contains("バグの修正"))
        assertTrue(text.contains("その他"))
        assertTrue(text.contains("https://github.com/Uraaaaan/music-widget/releases/tag/v3.3.5"))
        assertFalse("内部の検証状況を書いている", text.contains("テスト") || text.contains("検証"))
        val gradle = File("build.gradle.kts").let { if (it.isFile) it else File("app/build.gradle.kts") }
            .readText()
        assertTrue(gradle.contains("versionCode = 70"))
        assertTrue(gradle.contains("versionName = \"4.0-beta1.0\""))
    }

    @Test
    fun previewSampleAndNowPlayingCommentsUseExample() {
        assertEquals("example", context.getString(R.string.preview_sample_title))
        assertEquals("example", context.getString(R.string.preview_sample_artist))
        val nowPlaying = source("NowPlaying.kt")
        assertFalse("NowPlaying のコメントに実名が残っている", nowPlaying.contains("夜に駆ける"))
        assertFalse("NowPlaying のコメントに実名が残っている", nowPlaying.contains("YOASOBI"))
        assertTrue(nowPlaying.contains("example / example"))
    }
}
