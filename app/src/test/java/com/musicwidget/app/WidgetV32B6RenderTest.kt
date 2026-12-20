package com.musicwidget.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/**
 * v3.2-bate6 の実レンダープレビュー。
 *
 *  - One UI 2×2 の新デザイン（歌詞 OFF / ON、現在の行が1行 / 2行）
 *  - One UI の5シェイプ（標準 / リーフA / リーフB / 右上しずく / 左上しずく）
 *  - 新しいホーム（デザインタブ）・Music Now タブ・デザイン＞ボタン
 *
 * `-Dwidget.render.out=/workspace/previews/v3.2-bate6` で出力先を指定できる。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WidgetV32B6RenderTest {

    private val out = File(
        System.getProperty("widget.render.out") ?: "/workspace/previews/v3.2-bate6"
    ).apply { mkdirs() }

    // ----------------------------------------------------------- ウィジェット --//

    @Test
    fun oneUiTwoByTwoNewDesign() {
        val activity = app()
        WidgetPrefs.reset(activity)
        WidgetPrefs.setAlphaPercent(activity, 100)
        WidgetPrefs.setOneUiTexture(activity, GlassStyle.TEXTURE_FLAT)
        WidgetPrefs.setOneUiTone(activity, GlassStyle.TONE_BLACK)
        WidgetPrefs.setShowLyrics(activity, false)
        prepare(activity, 3_000L, "夜明けまでの距離を数えながら笑う長い一節です")
        renderWidget(activity, "oneui-2x2-lyrics-off.png", 170f, 165f)

        WidgetPrefs.setShowLyrics(activity, true)
        renderWidget(activity, "oneui-2x2-lyrics-on-2lines.png", 170f, 165f)

        // 現在の行が1行で収まる歌詞。
        LyricsRepository.save(
            activity, "ハルジオン", "結束バンド",
            "[00:00.00]前の行\n[00:02.00]短い行\n[00:06.00]次の行"
        )
        renderWidget(activity, "oneui-2x2-lyrics-on-1line.png", 170f, 165f)
    }

    @Test
    fun oneUiShapes() {
        val activity = app()
        WidgetPrefs.reset(activity)
        WidgetPrefs.setAlphaPercent(activity, 100)
        WidgetPrefs.setOneUiTexture(activity, GlassStyle.TEXTURE_FLAT)
        WidgetPrefs.setOneUiTone(activity, GlassStyle.TONE_BLACK)
        prepare(activity, 13_000L, "夜明けまでの距離を")
        // v4.0-beta0.0: One UI の形は常に標準（setOneUiShape は削除）。
        renderWidget(activity, "oneui-shape-${OneUiShape.STANDARD}-2x2.png", 170f, 165f)
        // 1×4（横長）でも自然に見えるか。
        renderWidget(activity, "oneui-shape-standard-1x4.png", 340f, 78f)
    }

    // ------------------------------------------------------------- アプリ画面 --//

    @Test
    fun theNewHomeAndDesignCard() {
        val activity = app()
        WidgetPrefs.reset(activity)
        prepare(activity, 13_000L, "夜明けまでの距離を")
        val state = AppState(activity)
        state.refresh()
        state.selectTab(MainTab.DESIGN)
        renderCompose(activity, "home-design-tab.png") { AppRoot(state) }

        // デザイン ＞ ボタン（テーマ色が移った先）。
        // Compose は同じ Activity で setContent を差し替えられないことがあるので、
        // 2枚目は新しい Activity で描く。
        val activity2 = app()
        WidgetPrefs.reset(activity2)
        prepare(activity2, 3_000L, "夜明けまでの距離を")
        val state2 = AppState(activity2)
        state2.chooseStyle(WidgetUpdater.Style.M3)
        state2.toggleCard("m3design")
        // v3.2-bate7: タブを廃止して1枚に縦並び。中身はすべて同じカードに出る。
        renderCompose(activity2, "m3-design-card.png") {
            Surface(Modifier.fillMaxSize()) {
                androidx.compose.foundation.layout.Column(
                    Modifier.fillMaxSize().padding(18.dp)
                ) {
                    M3DesignCard(state2, Look.read(activity2), M3Design.CLASSIC, true) { }
                }
            }
        }
    }

    @Test
    fun musicNowTab() {
        val activity = app()
        WidgetPrefs.reset(activity)
        seedMusicNow(activity)
        val state = AppState(activity)
        state.selectTab(MainTab.MUSIC_NOW)
        renderCompose(activity, "music-now.png") { AppRoot(state) }
    }

    // ---------------------------------------------------------------- helpers --//

    private fun app(): MainActivity {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        WidgetPrefs.setLastSeenVersionCode(activity, BuildConfig.VERSION_CODE)
        return activity
    }

    private fun prepare(activity: MainActivity, position: Long, line: String) {
        val meta = android.media.MediaMetadata.Builder()
            .putString(android.media.MediaMetadata.METADATA_KEY_TITLE, "ハルジオン")
            .putString(android.media.MediaMetadata.METADATA_KEY_ARTIST, "結束バンド")
            .putLong(android.media.MediaMetadata.METADATA_KEY_DURATION, 213_000L)
            .putBitmap(android.media.MediaMetadata.METADATA_KEY_ALBUM_ART, SampleArt.bitmap())
            .build()
        NowPlaying.isPlaying = true
        NowPlaying.applyMetadata(meta)
        LyricsRepository.save(
            activity, "ハルジオン", "結束バンド",
            "[00:00.00]前の行\n[00:02.00]$line\n[00:06.00]次の行"
        )
        NowPlaying.applyPlaybackState(
            android.media.session.PlaybackState.Builder()
                .setState(android.media.session.PlaybackState.STATE_PLAYING, position, 1f)
                .build()
        )
    }

    private fun renderWidget(activity: MainActivity, name: String, widthDp: Float, heightDp: Float) {
        val d = activity.resources.displayMetrics.density
        val w = (widthDp * d).toInt()
        val h = (heightDp * d).toInt()
        val index = when {
            widthDp < 200f && heightDp > 120f -> 3
            heightDp > 120f && widthDp < 300f -> 4
            heightDp > 120f -> 5
            widthDp < 200f -> 0
            widthDp < 300f -> 1
            else -> 2
        }
        val parent = FrameLayout(activity)
        val view = WidgetUpdater.previewRemoteViews(activity, WidgetUpdater.Style.ONE_UI, index)
            .apply(activity, parent)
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
        content: @androidx.compose.runtime.Composable () -> Unit
    ) {
        activity.setContent {
            WidgetAppTheme(themeVersion = 0) {
                Surface(Modifier.fillMaxSize()) { content() }
            }
        }
        shadowOf(Looper.getMainLooper()).idle()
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
        save(bitmap, name)
    }

    private fun seedMusicNow(activity: MainActivity) {
        MusicNowRepository.clear(activity)
        val now = System.currentTimeMillis()
        val songs = listOf(
            Triple("夜に駆ける", "YOASOBI", 32),
            Triple("ダンスホール", "Mrs. GREEN APPLE", 27),
            Triple("ただ君に晴れ", "ヨルシカ", 21),
            Triple("青のすみか", "キタニタツヤ", 15),
            Triple("SPECIALZ", "King Gnu", 9)
        )
        for ((i, song) in songs.withIndex()) {
            val (title, artist, plays) = song
            if (i == 0) {
                MusicNowRepository.onTrackChanged(activity, title, artist, SampleArt.bitmap())
            }
            for (p in 0 until plays) {
                MusicNowRepository.onTrackChanged(activity, title, artist, if (i == 0 && p == 0) SampleArt.bitmap() else null)
                for (step in 0..6) {
                    MusicNowRepository.observe(
                        activity, title, artist, 240_000L, true, step * 5_000L,
                        nowMs = now + step * 5_000L + p * 40_000L,
                        elapsedMs = step * 5_000L
                    )
                }
            }
        }
        MusicNowRepository.onTrackChanged(activity, "夜に駆ける", "YOASOBI", SampleArt.bitmap())
    }

    private fun save(bitmap: Bitmap, name: String) {
        val file = File(out, name)
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue("出力できていない: $name", file.length() > 0)
        println("render: ${file.absolutePath} (${bitmap.width}x${bitmap.height})")
    }
}
