package com.musicwidget.app

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

/**
 * v3.3.3 の回帰テスト（うめおにぎりさんの AQUOS R10 / Android 17 実機フィードバック）。
 *
 *  - Material 3 版ウィジェットで歌詞のリアルタイム更新が止まる問題
 *    （F-02 の実機再現: API 31+ は One UI も M3 も、歌詞もバーもサイズ別 map の
 *    `updateAppWidget` だけに統一し、単一レイアウトの `partiallyUpdateAppWidget` と
 *    混ぜない）
 *  - 再生/停止・前へ・次へボタンが無反応になる問題
 *    （Android 17 のバックグラウンドブロードキャスト制限を避け、
 *    `PendingIntent.getActivity` で透明・即終了の中継 Activity を開いて操作する）
 *  - 版・更新履歴（v3.3.3）の整合
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WidgetV333Test {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        WidgetPrefs.reset(context)
        NowPlaying.reset()
        AppTheme.reset(context)
        UpdateState.clear(context)
        WidgetTransition.resetForTest()
    }

    @After
    fun tearDown() {
        WidgetPrefs.reset(context)
        NowPlaying.reset()
        AppTheme.reset(context)
        UpdateState.clear(context)
        WidgetTransition.resetForTest()
    }

    private fun source(name: String): String =
        File("src/main/java/com/musicwidget/app/$name").readText()

    private fun manifestSource(): String = File("src/main/AndroidManifest.xml").readText()

    // ======================================================== 版・更新履歴 --//

    @Test
    fun theVersionIsThreeThreeFour() {
        assertEquals("4.0-beta0.0", BuildConfig.VERSION_NAME)
        assertEquals(69, BuildConfig.VERSION_CODE)
        val gradle = File("build.gradle.kts").let { if (it.isFile) it else File("app/build.gradle.kts") }
            .readText()
        assertTrue(gradle.contains("versionCode = 69"))
        assertTrue(gradle.contains("versionName = \"4.0-beta0.0\""))
        val readme = File("../README.md").readText()
        assertTrue("README が v4.0-beta0.0 になっていない", readme.contains("versionCode 69"))
        assertTrue(readme.contains("v3.3.5"))
    }

    @Test
    fun theChangelogForThreeThreeFourIsShortAndHasNoInternalStatus() {
        assertEquals(R.string.update_40b0_changes, Changelog.latestRes())
        assertEquals(R.string.update_336_changes, Changelog.latestRes("3.3.6"))
        assertEquals(R.string.update_334_changes, Changelog.latestRes("3.3.4"))
        // v3.3.3 / v3.3.2 の文面も残っている。
        assertEquals(R.string.update_333_changes, Changelog.latestRes("3.3.3"))
        assertEquals(R.string.update_332_changes, Changelog.latestRes("3.3.2"))
        val text = context.getString(R.string.update_334_changes)
        assertTrue(
            "M3 の歌詞の修正が書いていない",
            text.contains("Material 3") && text.contains("歌詞")
        )
        assertTrue(
            "操作ボタンの修正が書いていない",
            text.contains("再生・停止") && text.contains("前へ") && text.contains("次へ")
        )
        assertTrue(
            "リリースページのリンクが無い",
            text.contains("https://github.com/Uraaaaan/music-widget/releases/tag/v3.3.4")
        )
        assertFalse("内部の検証状況を書いている", text.contains("テスト") || text.contains("検証"))
        assertFalse(text.contains("[必須]"))
        assertFalse(text.contains("[min:"))
    }

    // ============================================ M3 歌詞のリアルタイム更新 --//

    /** M3 の 2×3 ウィジェットを置き、実際のセル寸法（255×165）を設定する。 */
    private fun placeM3TwoByThree(manager: AppWidgetManager): Int {
        val id = shadowOf(manager).createWidget(MaterialMusicWidgetProvider::class.java, R.layout.widget_m3_2x3)
        manager.updateAppWidgetOptions(id, Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 255)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 255)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 165)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 165)
        })
        return id
    }

    private fun setPlayingTrack(positionMs: Long) {
        NowPlaying.applyMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, "テスト曲")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "テスト歌手")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, 180_000L)
                .build()
        )
        NowPlaying.isPlaying = true
        NowPlaying.applyPlaybackState(
            PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, positionMs, 1f, SystemClock.elapsedRealtime())
                .build()
        )
    }

    /** ティッカーの1回の更新を実行し、結果（届いたか）を待って返す。 */
    private fun runProgressAndWait(lyricChanged: Boolean): Boolean {
        val results = AtomicInteger(0)
        var delivered = false
        WidgetUpdater.updateProgressOnly(context, lyricChanged = lyricChanged) {
            delivered = it
            results.incrementAndGet()
        }
        val deadline = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < deadline && results.get() == 0) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            if (results.get() == 0) Thread.sleep(10)
        }
        assertEquals("更新の結果が返らない", 1, results.get())
        shadowOf(Looper.getMainLooper()).idle()
        return delivered
    }

    @Test
    fun aPlacedM3WidgetUpdatesItsLyricsWhenTheLineChanges() {
        WidgetPrefs.setShowLyrics(context, true)
        WidgetPrefs.setShowProgress(context, true)
        val manager = AppWidgetManager.getInstance(context)
        val id = placeM3TwoByThree(manager)
        assertTrue(
            manager.getAppWidgetIds(ComponentName(context, MaterialMusicWidgetProvider::class.java)).contains(id)
        )
        // M3 だけを置く（One UI は置かない）。
        assertTrue(
            "One UI のウィジェットも置かれている",
            manager.getAppWidgetIds(ComponentName(context, MusicWidgetProvider::class.java)).isEmpty()
        )

        val title = "テスト曲"
        val artist = "テスト歌手"
        NowPlaying.applyMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, 180_000L)
                .build()
        )
        NowPlaying.isPlaying = true
        LyricsRepository.save(context, title, artist, "[00:00.00]一行目\n[00:05.00]二行目\n[00:10.00]三行目")

        fun lyricTextAt(positionMs: Long): String {
            NowPlaying.applyPlaybackState(
                PlaybackState.Builder()
                    .setState(PlaybackState.STATE_PLAYING, positionMs, 1f, SystemClock.elapsedRealtime())
                    .build()
            )
            assertTrue("M3 のみ配置のとき失敗扱いになった", runProgressAndWait(lyricChanged = true))
            // 実際に M3 へ送った RemoteViews がサイズ別 map で、2×3 のエントリに
            // 最新の歌詞が入っていることを、本物の View に当てて確かめる。
            val sent = lastRemoteViews(manager, id)
            assertNotNull("M3 に updateAppWidget が届いていない", sent)
            val entry = entryForLayout(sent!!, R.layout.widget_m3_2x3)
            assertNotNull(
                "M3 の歌詞更新がサイズ別 map ではない（単一レイアウトの部分更新が混ざっている）",
                entry
            )
            val parent = FrameLayout(context)
            val view = entry!!.apply(context, parent)
            parent.addView(view)
            val now = view.findViewById<TextView>(R.id.widget_lyric_now)
            assertNotNull("歌詞の View が無い", now)
            return now.text.toString()
        }

        assertEquals("最初の行が出ていない", "一行目", lyricTextAt(1_000L))
        assertEquals("行が変わったのに M3 の歌詞が更新されない（固まる）", "二行目", lyricTextAt(6_000L))
        assertEquals("さらに次の行に進まない", "三行目", lyricTextAt(11_000L))
    }

    @Test
    fun theM3PerSecondBarUpdateUsesTheSizeMapToo() {
        WidgetPrefs.setShowLyrics(context, false)
        WidgetPrefs.setShowProgress(context, true)
        val manager = AppWidgetManager.getInstance(context)
        val id = placeM3TwoByThree(manager)
        setPlayingTrack(30_000L)

        assertTrue("M3 のみ配置のとき失敗扱いになった", runProgressAndWait(lyricChanged = false))
        val sent = lastRemoteViews(manager, id)
        assertNotNull("M3 に updateAppWidget が届いていない", sent)
        assertTrue(
            "M3 の1秒ごとのバー更新がサイズ別 map ではない（単一レイアウトの部分更新が残っている）",
            sizedEntries(sent!!).isNotEmpty()
        )
    }

    @Test
    fun bothResponsiveStylesOnlyUseTheSizeMapOnApi31AndAbove() {
        val src = source("WidgetUpdater.kt")
        val provider = src.substringAfter("private fun updateProgressProvider(")
        assertFalse(
            "API 31+ の統一経路が One UI 専用のまま（M3 が部分更新に落ちる）",
            provider.contains("if (!m3 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)")
        )
        val responsive = provider.substringBefore("// API 30 以下: 配置も単一レイアウトなので")
        assertTrue("サイズ別 map の統一経路が無い", responsive.contains("if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {"))
        assertTrue(responsive.contains("val needsLyrics = lyricChanged"))
        assertTrue(responsive.contains("val needsBar = barOn && fraction >= 0f"))
        assertTrue(responsive.contains("manager.updateAppWidget(id, lyricUpdateViews(context, style, options))"))
        assertFalse("API 31+ で単一レイアウトの部分更新を混ぜている", responsive.contains("partiallyUpdateAppWidget"))
        assertTrue(responsive.contains("skipped++"))
    }

    // ============================ 操作ボタン（ブロードキャストが標準）--//

    @Test
    fun thePlayButtonsOnBothStylesSendForegroundBroadcasts() {
        val app = RuntimeEnvironment.getApplication()
        val styles = listOf(
            WidgetUpdater.Style.ONE_UI to WidgetUpdater.variants(WidgetUpdater.Style.ONE_UI)[3], // 2×2
            WidgetUpdater.Style.M3 to WidgetUpdater.variants(WidgetUpdater.Style.M3)[4]          // 2×3
        )
        for ((style, variant) in styles) {
            val parent = FrameLayout(context)
            val root = WidgetUpdater.boundViews(context, style, variant).apply(context, parent)
            parent.addView(root)
            for ((id, action) in listOf(
                R.id.widget_prev to WidgetUpdater.ACTION_PREVIOUS,
                R.id.widget_play to WidgetUpdater.ACTION_TOGGLE,
                R.id.widget_next to WidgetUpdater.ACTION_NEXT
            )) {
                shadowOf(app).clearBroadcastIntents()
                val button = root.findViewById<View>(id)
                assertNotNull("$style: ボタンが無い id=$id", button)
                assertTrue("$style: ボタンにタップが付いていない id=$id", button!!.hasOnClickListeners())
                button.performClick()
                shadowOf(Looper.getMainLooper()).idle()
                val sent = shadowOf(app).broadcastIntents.lastOrNull()
                assertNotNull("$style: ボタンを押してもブロードキャストが飛ばない id=$id", sent)
                assertEquals(
                    "$style: MediaActionReceiver へ送っていない id=$id",
                    MediaActionReceiver::class.java.name,
                    sent!!.component?.className
                )
                assertEquals("$style: 操作が違う id=$id", action, sent.action)
                assertTrue(
                    "$style: FLAG_RECEIVER_FOREGROUND が無い id=$id",
                    sent.flags and Intent.FLAG_RECEIVER_FOREGROUND != 0
                )
            }
        }
    }

    @Test
    fun actionButtonsUseBroadcastByDefaultAndKeepTheRelayAsAnOptIn() {
        val src = source("WidgetUpdater.kt")
        val fn = src.substringAfter("internal fun actionIntent(").substringBefore("private fun openIntent(")
        assertTrue("useRelay の既定値が false になっていない", fn.contains("useRelay: Boolean = false"))
        val relayBranch = fn.substringAfter("if (useRelay) {").substringBefore("val intent = Intent(context, MediaActionReceiver::class.java)")
        assertTrue("中継 Activity の保険が残っていない", relayBranch.contains("MediaActionActivity.intent(context, action)"))
        assertTrue("ブロードキャストに FLAG_RECEIVER_FOREGROUND が無い", fn.contains("Intent.FLAG_RECEIVER_FOREGROUND"))
        assertTrue("ブロードキャストが無い", fn.contains("PendingIntent.getBroadcast("))

        // 既定はブロードキャスト、useRelay=true のときだけ Activity 中継。
        val default = WidgetUpdater.actionIntent(context, WidgetUpdater.ACTION_TOGGLE, 12)
        assertTrue("既定がブロードキャストでない", shadowOf(default).isBroadcast)
        val intent = shadowOf(default).savedIntent
        assertEquals(MediaActionReceiver::class.java.name, intent.component?.className)
        assertEquals(WidgetUpdater.ACTION_TOGGLE, intent.action)
        assertTrue(
            "FLAG_RECEIVER_FOREGROUND が無い",
            intent.flags and Intent.FLAG_RECEIVER_FOREGROUND != 0
        )
        val relay = WidgetUpdater.actionIntent(
            context, WidgetUpdater.ACTION_TOGGLE, 12, useRelay = true
        )
        assertTrue("useRelay=true で Activity 中継にならない", shadowOf(relay).isActivity)
        assertEquals(MediaActionActivity::class.java.name, shadowOf(relay).savedIntent.component?.className)

        val receiver = source("MediaActionReceiver.kt")
        assertFalse(
            "操作の中身が Receiver の onReceive に残ったまま（handleAction と共有できていない）",
            receiver.contains("override fun onReceive(context: Context, intent: Intent) {\n        val app")
        )
        assertTrue("操作の中身を handleAction にまとめていない", receiver.contains("internal fun handleAction("))

        val activity = source("MediaActionActivity.kt")
        assertTrue("中継 Activity が handleAction を呼んでいない", activity.contains("MediaActionReceiver.handleAction(this, action)"))
        assertTrue("中継 Activity が即終了しない", activity.contains("finish()"))
    }

    @Test
    fun theActionRelayActivityFinishesImmediatelyAndKeepsNoHistory() {
        val block = manifestSource()
            .substringAfter("android:name=\".MediaActionActivity\"")
            .substringBefore("/>")
        assertTrue("中継 Activity が外から開ける", block.contains("android:exported=\"false\""))
        assertTrue("excludeFromRecents が無い", block.contains("android:excludeFromRecents=\"true\""))
        assertTrue("noHistory が無い", block.contains("android:noHistory=\"true\""))
        assertTrue("taskAffinity が空でない", block.contains("android:taskAffinity=\"\""))
        assertTrue("透明テーマではない", block.contains("android:theme=\"@style/PlayerOpenTheme\""))

        val intent = MediaActionActivity.intent(context, WidgetUpdater.ACTION_TOGGLE)
        assertEquals(MediaActionActivity::class.java.name, intent.component?.className)
        assertEquals(WidgetUpdater.ACTION_TOGGLE, intent.action)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NO_ANIMATION != 0)

        val controller = Robolectric.buildActivity(MediaActionActivity::class.java, intent).setup()
        val activity = controller.get()
        assertTrue("中継 Activity がすぐ閉じない", activity.isFinishing)
        // 0.9 秒後の描き直し（セッション無しなので最後のアプリを起こす経路）まで進めても落ちない。
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_000))
        controller.destroy()
    }

    @Test
    fun unsupportedActionsDoNothingAndFinishImmediately() {
        assertTrue(MediaActionReceiver.isSupportedAction(WidgetUpdater.ACTION_TOGGLE))
        assertTrue(MediaActionReceiver.isSupportedAction(WidgetUpdater.ACTION_PREVIOUS))
        assertTrue(MediaActionReceiver.isSupportedAction(WidgetUpdater.ACTION_NEXT))
        assertFalse(MediaActionReceiver.isSupportedAction("com.example.OTHER"))
        assertFalse(MediaActionReceiver.isSupportedAction(null))

        val finished = AtomicInteger(0)
        MediaActionReceiver.handleAction(context, "com.example.OTHER") { finished.incrementAndGet() }
        assertEquals("知らない action で後始末が呼ばれない", 1, finished.get())
    }

    @Test
    fun theActionRunsAndFinishesAfterTheRefreshDelay() {
        shadowOf(Looper.getMainLooper()).idle()
        val finished = AtomicInteger(0)
        MediaActionReceiver.handleAction(context, WidgetUpdater.ACTION_TOGGLE) { finished.incrementAndGet() }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_000))
        assertEquals("0.9 秒後の描き直しが終わらない", 1, finished.get())
    }

    // ------------------------------------------------------------- helpers --//

    /** サイズ別 map の RemoteViews から、各サイズのエントリを取り出す。 */
    @Suppress("UNCHECKED_CAST")
    private fun sizedEntries(views: RemoteViews): List<RemoteViews> {
        val field = RemoteViews::class.java.getDeclaredField("mSizedRemoteViews")
        field.isAccessible = true
        return field.get(views) as? List<RemoteViews> ?: emptyList()
    }

    /** サイズ別 map から、指定レイアウトのエントリを探す。 */
    private fun entryForLayout(views: RemoteViews, layoutId: Int): RemoteViews? =
        sizedEntries(views).firstOrNull { it.layoutId == layoutId }

    /**
     * ShadowAppWidgetManager が覚えている「最後に updateAppWidget へ渡された RemoteViews」。
     * （Robolectric の ShadowAppWidgetManager は公開 API で返さないため、内部の
     * `widgetInfos[id].lastRemoteViews` を読む。形が変わったら null で気づけるようにする。）
     */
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
}
