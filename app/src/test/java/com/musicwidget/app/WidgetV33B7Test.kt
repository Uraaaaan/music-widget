package com.musicwidget.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.MediaMetadata
import android.media.session.PlaybackState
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** v3.3-beta7: fullReset と古い MediaSession callback の競合に関する回帰テスト。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WidgetV33B7Test {

    private val context: Context = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        NowPlaying.reset()
        WidgetPrefs.reset(context)
        LastTrack.clear(context)
        NowPlaying.attach(context)
    }

    @After
    fun tearDown() {
        LastTrack.clear(context)
        NowPlaying.reset()
    }

    @Test
    fun metadataFromAnOlderSessionEpochCannotRestoreLastTrackAfterReset() {
        val callbackEpoch = NowPlaying.sessionEpoch()
        val metadata = metadata("古い曲", "古いアーティスト")

        val cleared = NowPlaying.resetAndClearLastTrack(context)
        assertTrue("初期化時のLastTrack削除に失敗", cleared.ok)

        assertFalse(
            "初期化前の世代のmetadata callbackを受け入れている",
            NowPlaying.applyMetadata(metadata, callbackEpoch)
        )
        assertEquals("", LastTrack.title(context))
        assertEquals("", LastTrack.artist(context))
    }

    @Test
    fun fullResetBlocksBehindAnInFlightCallbackThenRemovesItsSavedTrack() {
        val callbackEpoch = NowPlaying.sessionEpoch()
        val callbackEntered = CountDownLatch(1)
        val releaseCallback = CountDownLatch(1)
        val callbackFinished = CountDownLatch(1)
        val resetStarted = CountDownLatch(1)
        val resetFinished = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>(null)

        val callbackThread = Thread({
            try {
                assertTrue(
                    "callback 世代が有効なのに処理を受け付けない",
                    NowPlaying.runIfSessionEpochCurrent(callbackEpoch) {
                        callbackEntered.countDown()
                        check(releaseCallback.await(10, TimeUnit.SECONDS)) {
                            "callback の待機が解けなかった"
                        }
                        assertTrue(
                            NowPlaying.applyMetadata(
                                metadata("初期化直前の曲", "古いアーティスト"),
                                callbackEpoch
                            )
                        )
                    }
                )
            } catch (t: Throwable) {
                failure.compareAndSet(null, t)
            } finally {
                callbackFinished.countDown()
            }
        }, "old-session-callback-test")

        val resetThread = Thread({
            try {
                resetStarted.countDown()
                val result = NowPlaying.resetAndClearLastTrack(context)
                assertTrue("LastTrackの削除に失敗: $result", result.ok)
            } catch (t: Throwable) {
                failure.compareAndSet(null, t)
            } finally {
                resetFinished.countDown()
            }
        }, "full-reset-test")

        callbackThread.start()
        assertTrue("callback がロックを取得しない", callbackEntered.await(10, TimeUnit.SECONDS))
        resetThread.start()
        assertTrue("reset thread が開始しない", resetStarted.await(10, TimeUnit.SECONDS))
        // reset thread が共通モニターの取得待ちで BLOCKED になるまで確認する。
        // sleepでタイミングを推測せず、実際にロック競合が発生したことを検証する。
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (resetThread.state != Thread.State.BLOCKED && System.nanoTime() < deadline) {
            Thread.yield()
        }
        val resetWasBlockedByCallback = resetThread.state == Thread.State.BLOCKED
        // callback が NowPlaying の共通ロックを保持したまま metadata を書き込む。
        // reset はその終了を待ち、終了後に LastTrack を削除しなければならない。
        releaseCallback.countDown()
        assertTrue("reset がcallbackの共通ロック取得待ちにならなかった", resetWasBlockedByCallback)
        assertTrue("callback が終了しない", callbackFinished.await(10, TimeUnit.SECONDS))
        assertTrue("reset が終了しない", resetFinished.await(10, TimeUnit.SECONDS))
        callbackThread.join(1000)
        resetThread.join(1000)

        failure.get()?.let { throw AssertionError("並行テストで例外", it) }
        assertEquals("", LastTrack.title(context))
        assertEquals("", LastTrack.artist(context))
        assertEquals("", NowPlaying.title)
    }

    @Test
    fun playbackPositionFromAnOlderEpochCannotOverwriteTheResetState() {
        val oldEpoch = NowPlaying.sessionEpoch()
        val oldState = PlaybackState.Builder()
            .setState(PlaybackState.STATE_PLAYING, 75_000L, 1f)
            .build()

        NowPlaying.resetAndClearLastTrack(context)

        assertFalse(NowPlaying.syncPosition(oldState, oldEpoch))
        assertEquals(0L, NowPlaying.positionNow())
    }

    @Test
    fun receiverFallbackStartsTheRevalidationActivityInsteadOfThePlayerDirectly() {
        val packageName = NowPlaying.APPLE_MUSIC_PACKAGE
        WidgetPrefs.setPlayerEnabled(context, packageName, true)
        installLaunchable(packageName)
        val app = RuntimeEnvironment.getApplication()
        val appShadow = shadowOf(app)
        appShadow.clearNextStartedActivities()

        assertTrue(PlayerLaunch.open(context, packageName))
        val launched = appShadow.nextStartedActivity
        assertEquals(
            PlayerOpenActivity::class.java.name,
            launched?.component?.className
        )
    }

    @Test
    fun metadataObservedInTheNewSessionEpochCanBeSavedAfterReset() {
        val cleared = NowPlaying.resetAndClearLastTrack(context)
        assertTrue(cleared.ok)
        NowPlaying.attach(context)
        val currentEpoch = NowPlaying.sessionEpoch()

        assertTrue(
            NowPlaying.applyMetadata(metadata("新しい曲", "新しいアーティスト"), currentEpoch)
        )
        assertEquals("新しい曲", LastTrack.title(context))
        assertEquals("新しいアーティスト", LastTrack.artist(context))
    }

    private fun installLaunchable(packageName: String) {
        val pm = shadowOf(context.packageManager)
        val component = ComponentName(packageName, "$packageName.MainActivity")
        pm.addActivityIfNotPresent(component)
        pm.addIntentFilterForActivity(
            component,
            IntentFilter(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
        )
    }

    private fun metadata(title: String, artist: String): MediaMetadata =
        MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
            .build()
}
