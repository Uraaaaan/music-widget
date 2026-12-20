package com.musicwidget.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.util.Calendar
import java.util.Locale

/**
 * v3.2-bate8 の実レンダープレビュー。
 *
 *  - ホームの「＋」と下部バーが同じ高さに並ぶこと
 *  - 「デザイン」カードと「形」カードの分離
 *  - One UI 2×2 の上下中央バランス
 *  - Music Now の新チャートとリセットボタン
 *  - 新しい設定タブ（並び・サポート見出しなし）
 *  - 歌詞の ViewFlipper（切り替え中）
 *
 * `-Dwidget.render.out=/workspace/previews/v3.2-bate8` で出力先を指定できる。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WidgetV32B8RenderTest {

    private val out = File(
        System.getProperty("widget.render.out") ?: "/workspace/previews/v3.2-bate8"
    ).apply { mkdirs() }

    // ------------------------------------------------------------- ウィジェット --//

    @Test
    fun oneUiTwoByTwoIsBalanced() {
        val activity = app()
        WidgetPrefs.reset(activity)
        WidgetPrefs.setAlphaPercent(activity, 100)
        WidgetPrefs.setOneUiTexture(activity, GlassStyle.TEXTURE_FLAT)
        WidgetPrefs.setOneUiTone(activity, GlassStyle.TONE_BLACK)
        WidgetPrefs.setShowLyrics(activity, false)
        WidgetPrefs.setShowProgress(activity, true)
        prepare(activity, 13_000L, "夜明けまでの距離を")
        renderWidget(activity, "oneui-2x2-centered.png", 170f, 165f)
        // v4.0-beta0.0: One UI の形は常に標準（setOneUiShape は削除）。
        renderWidget(activity, "oneui-2x2-standard.png", 170f, 165f)
    }

    @Test
    fun staticLyricsBalance() {
        // v3.2-bate9: ViewFlipper をやめた静止状態の歌詞（曲名と左端がそろう）。
        val activity = app()
        WidgetPrefs.reset(activity)
        WidgetPrefs.setAlphaPercent(activity, 100)
        WidgetPrefs.setOneUiTexture(activity, GlassStyle.TEXTURE_FLAT)
        WidgetPrefs.setOneUiTone(activity, GlassStyle.TONE_BLACK)
        WidgetPrefs.setShowLyrics(activity, true)
        prepare(activity, 3_000L, "夜明けまでの距離を")
        renderWidgetWithLyrics(activity, "widget-2x2-lyrics-static.png")
    }

    // ------------------------------------------------------------- アプリ画面 --//

    @Test
    fun homeBottomDock() {
        val activity = app()
        WidgetPrefs.reset(activity)
        solidBackground(activity)
        prepare(activity, 13_000L, "夜明けまでの距離を")
        val state = AppState(activity)
        state.refresh()
        state.chooseStyle(WidgetUpdater.Style.ONE_UI)
        state.setSize(2)
        renderCompose(activity, "home-bottom-dock.png") { AppRoot(state) }

        val activity2 = app()
        WidgetPrefs.reset(activity2)
        solidBackground(activity2)
        prepare(activity2, 13_000L, "夜明けまでの距離を")
        val state2 = AppState(activity2)
        state2.refresh()
        state2.chooseStyle(WidgetUpdater.Style.M3)
        state2.setSize(3)
        renderCompose(activity2, "home-bottom-dock-m3.png") { AppRoot(state2) }
    }

    @Test
    fun designAndShapeCards() {
        // 2枚とも開いた状態。縦に長い画面で撮って、下の余白を落とす。
        RuntimeEnvironment.setQualifiers("w411dp-h2600dp-xxhdpi")
        val activity = app()
        WidgetPrefs.reset(activity)
        prepare(activity, 3_000L, "夜明けまでの距離を")
        val state = AppState(activity)
        state.refresh()
        state.chooseStyle(WidgetUpdater.Style.M3)
        state.setSize(3)
        state.expandedCards = setOf("m3design", "m3shape")
        renderCompose(activity, "design-shape-cards.png", cropToContent = true) { AppRoot(state) }
    }

    @Test
    fun musicNowChartAndReset() {
        val activity = app()
        WidgetPrefs.reset(activity)
        prepare(activity, 13_000L, "夜明けまでの距離を")
        seedMusicNow(activity)
        val state = AppState(activity)
        state.refresh()
        state.selectTab(MainTab.MUSIC_NOW)
        renderCompose(activity, "music-now.png") { AppRoot(state) }
    }

    @Test
    fun settingsTabIsReordered() {
        val activity = app()
        WidgetPrefs.reset(activity)
        prepare(activity, 13_000L, "夜明けまでの距離を")
        val state = AppState(activity)
        state.refresh()
        state.selectTab(MainTab.SETTINGS)
        renderCompose(activity, "settings-tab.png") { AppRoot(state) }
    }

    @Test
    fun lyricsCardWithAnimationSwitch() {
        RuntimeEnvironment.setQualifiers("w411dp-h1800dp-xxhdpi")
        val activity = app()
        WidgetPrefs.reset(activity)
        WidgetPrefs.setShowLyrics(activity, true)
        prepare(activity, 3_000L, "夜明けまでの距離を")
        val state = AppState(activity)
        state.refresh()
        state.chooseStyle(WidgetUpdater.Style.M3)
        state.setSize(3)
        state.expandedCards = setOf("lyrics")
        renderCompose(activity, "lyrics-card.png", cropToContent = true) { AppRoot(state) }
    }

    // ---------------------------------------------------------------- helpers --//

    private fun app(): MainActivity {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        WidgetPrefs.setLastSeenVersionCode(activity, BuildConfig.VERSION_CODE)
        return activity
    }

    private fun solidBackground(activity: MainActivity) {
        WidgetPrefs.setAlphaPercent(activity, 100)
        WidgetPrefs.setOneUiTexture(activity, GlassStyle.TEXTURE_FLAT)
        WidgetPrefs.setOneUiTone(activity, GlassStyle.TONE_BLACK)
    }

    private fun prepare(activity: MainActivity, position: Long, line: String) {
        val meta = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, "ハルジオン")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "結束バンド")
            .putLong(MediaMetadata.METADATA_KEY_DURATION, 213_000L)
            .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, SampleArt.bitmap())
            .build()
        NowPlaying.isPlaying = true
        NowPlaying.applyMetadata(meta)
        LyricsRepository.save(
            activity, "ハルジオン", "結束バンド",
            "[00:00.00]前の行\n[00:02.00]$line\n[00:06.00]次の行"
        )
        NowPlaying.applyPlaybackState(
            PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, position, 1f)
                .build()
        )
    }

    /** 直近7日に少しずつ聴いたことにして、Music Now のグラフを実データで描く。 */
    private fun seedMusicNow(activity: MainActivity) {
        MusicNowRepository.clear(activity)
        MusicNowRepository.resetSessionForTest()
        val now = System.currentTimeMillis()
        val songs = listOf(
            "デビルマンのうた" to "水木一郎",
            "サママ・フェスティバル！" to "Mrs. GREEN APPLE",
            "HeLLo" to "Mrs. GREEN APPLE",
            "オドループ" to "フレデリック",
            "天国" to "Mrs. GREEN APPLE"
        )
        val perDay = listOf(6, 9, 7, 12, 10, 15, 20)
        for ((dayIndex, seconds) in perDay.withIndex()) {
            val day = Calendar.getInstance().apply {
                timeInMillis = now
                add(Calendar.DAY_OF_YEAR, dayIndex - (perDay.size - 1))
                set(Calendar.HOUR_OF_DAY, 21)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            val start = day.timeInMillis
            val song = songs[dayIndex % songs.size]
            for (step in 0..seconds) {
                MusicNowRepository.observe(
                    activity, song.first, song.second, 240_000L, true,
                    step * 1_000L,
                    art = SampleArt.bitmap(),
                    nowMs = start + step * 1_000L,
                    elapsedMs = step * 1_000L
                )
            }
        }
        MusicNowRepository.resetSessionForTest()
    }

    private fun renderWidget(activity: MainActivity, name: String, widthDp: Float, heightDp: Float) {
        val index = when {
            widthDp < 200f && heightDp > 120f -> 3
            heightDp > 120f && widthDp < 300f -> 4
            heightDp > 120f -> 5
            widthDp < 200f -> 0
            widthDp < 300f -> 1
            else -> 2
        }
        renderViews(
            activity, name, widthDp, heightDp,
            WidgetUpdater.previewRemoteViews(activity, WidgetUpdater.Style.ONE_UI, index)
        )
    }

    /** 歌詞つきの 2×2 を実際に組み立てて描く。 */
    private fun renderWidgetWithLyrics(activity: MainActivity, name: String) {
        val variant = WidgetUpdater.variants(WidgetUpdater.Style.M3)[3]
        val views = WidgetUpdater.boundViews(activity, WidgetUpdater.Style.M3, variant)
        renderViews(activity, name, variant.widthDp, variant.heightDp, views)
    }

    private fun renderViews(
        activity: MainActivity,
        name: String,
        widthDp: Float,
        heightDp: Float,
        views: android.widget.RemoteViews
    ) {
        val d = activity.resources.displayMetrics.density
        val w = (widthDp * d).toInt()
        val h = (heightDp * d).toInt()
        val parent = FrameLayout(activity)
        val view = views.apply(activity, parent)
        parent.addView(view, FrameLayout.LayoutParams(w, h))
        parent.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        parent.layout(0, 0, w, h)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        parent.draw(Canvas(bitmap))
        save(bitmap, name)
    }

    private fun renderCompose(
        activity: ComponentActivity,
        name: String,
        cropToContent: Boolean = false,
        content: @androidx.compose.runtime.Composable () -> Unit
    ) {
        // v3.2-bate8: MainActivity は onCreate で自分の AppState を setContent して
        // いるため、activity.setContent をもう一度呼んでも差し替わらない。
        // テスト用の AppState を映すため、新しい ComposeView を直接 content にする。
        val compose = androidx.compose.ui.platform.ComposeView(activity)
        compose.setContent {
            WidgetAppTheme(themeVersion = 0) {
                Surface(Modifier.fillMaxSize()) { content() }
            }
        }
        activity.setContentView(compose)
        repeat(3) { shadowOf(Looper.getMainLooper()).idle() }
        val decor = activity.window.decorView
        val dm = activity.resources.displayMetrics
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY)
        )
        decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
        shadowOf(Looper.getMainLooper()).idle()
        val bitmap = Bitmap.createBitmap(
            decor.measuredWidth, decor.measuredHeight, Bitmap.Config.ARGB_8888
        )
        decor.draw(Canvas(bitmap))
        save(if (cropToContent) trimBottom(bitmap) else bitmap, name)
    }

    private fun trimBottom(source: Bitmap): Bitmap {
        val bg = source.getPixel(2, 2)
        var bottom = source.height - 1
        while (bottom > 0) {
            var differs = false
            var x = 0
            while (x < source.width) {
                val c = source.getPixel(x, bottom)
                if (Math.abs(android.graphics.Color.red(c) - android.graphics.Color.red(bg)) > 3 ||
                    Math.abs(android.graphics.Color.green(c) - android.graphics.Color.green(bg)) > 3 ||
                    Math.abs(android.graphics.Color.blue(c) - android.graphics.Color.blue(bg)) > 3
                ) {
                    differs = true
                    break
                }
                x += 3
            }
            if (differs) break
            bottom--
        }
        val h = (bottom + 40).coerceAtMost(source.height)
        return Bitmap.createBitmap(source, 0, 0, source.width, h)
    }

    private fun save(bitmap: Bitmap, name: String) {
        val file = File(out, name)
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue("出力できていない: $name", file.length() > 0)
        println("render: ${file.absolutePath} (${bitmap.width}x${bitmap.height})")
    }
}
