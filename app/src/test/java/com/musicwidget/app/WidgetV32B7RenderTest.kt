package com.musicwidget.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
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

/**
 * v3.2-bate7 の実レンダープレビュー。
 *
 *  - One UI 2×2 の 24dp 角丸 / リーフA（小さい角 8dp）
 *  - ホーム（プレビューが 1×3 / 1×4 で見切れないこと）
 *  - M3「デザイン」カードの縦並び（タブ廃止後）
 *
 * `-Dwidget.render.out=/workspace/previews/v3.2-bate7` で出力先を指定できる。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WidgetV32B7RenderTest {

    private val out = File(
        System.getProperty("widget.render.out") ?: "/workspace/previews/v3.2-bate7"
    ).apply { mkdirs() }

    // ----------------------------------------------------------- ウィジェット --//

    @Test
    fun oneUiTwoByTwoWithTheNativeRadius() {
        val activity = app()
        WidgetPrefs.reset(activity)
        WidgetPrefs.setAlphaPercent(activity, 100)
        WidgetPrefs.setOneUiTexture(activity, GlassStyle.TEXTURE_FLAT)
        WidgetPrefs.setOneUiTone(activity, GlassStyle.TONE_BLACK)
        WidgetPrefs.setShowLyrics(activity, false)
        prepare(activity, 13_000L, "夜明けまでの距離を")
        renderWidget(activity, "oneui-2x2-24dp.png", 170f, 165f)

        // v4.0-beta0.0: One UI の形は常に標準（setOneUiShape は削除）。
        renderWidget(activity, "oneui-shape-standard-2x2.png", 170f, 165f)
    }

    // ------------------------------------------------------------- アプリ画面 --//

    @Test
    fun homePreviewsDoNotClip() {
        // 1×3（index 1）。preview-1x3.png。
        val activity = app()
        WidgetPrefs.reset(activity)
        solidBackground(activity)
        prepare(activity, 13_000L, "夜明けまでの距離を")
        val state = AppState(activity)
        state.refresh()
        state.chooseStyle(WidgetUpdater.Style.ONE_UI)
        state.setSize(1)
        renderCompose(activity, "preview-1x3.png") { AppRoot(state) }

        // ホーム（M3・2×2）: デザインタブ全体。home-design-tab.png。
        val activity2 = app()
        WidgetPrefs.reset(activity2)
        prepare(activity2, 13_000L, "夜明けまでの距離を")
        val state2 = AppState(activity2)
        state2.refresh()
        state2.chooseStyle(WidgetUpdater.Style.M3)
        state2.setSize(3)
        renderCompose(activity2, "home-design-tab.png") { AppRoot(state2) }
    }

    @Test
    fun previewOneByFour() {
        val activity = app()
        WidgetPrefs.reset(activity)
        solidBackground(activity)
        prepare(activity, 13_000L, "夜明けまでの距離を")
        val state = AppState(activity)
        state.refresh()
        state.chooseStyle(WidgetUpdater.Style.ONE_UI)
        state.setSize(2)
        renderCompose(activity, "preview-1x4.png") { AppRoot(state) }
    }

    @Test
    fun m3DesignCardIsOneVerticalCard() {
        // 縦に長くなったので、カード全体が入る高さの画面で描く。
        RuntimeEnvironment.setQualifiers("w411dp-h2400dp-xxhdpi")
        val activity = app()
        WidgetPrefs.reset(activity)
        prepare(activity, 3_000L, "夜明けまでの距離を")
        val state = AppState(activity)
        state.chooseStyle(WidgetUpdater.Style.M3)
        state.toggleCard("m3design")
        renderCompose(activity, "m3-design-card.png", cropToContent = true) {
            Surface(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize().padding(18.dp)) {
                    M3DesignCard(state, Look.read(activity), M3Design.CLASSIC, true) { }
                }
            }
        }
    }

    // ---------------------------------------------------------------- helpers --//

    private fun app(): MainActivity {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        WidgetPrefs.setLastSeenVersionCode(activity, BuildConfig.VERSION_CODE)
        return activity
    }

    /** プレビューが見えるように、黒フラットの背景（濃さ 100%）にしておく。 */
    private fun solidBackground(activity: MainActivity) {
        WidgetPrefs.setAlphaPercent(activity, 100)
        WidgetPrefs.setOneUiTexture(activity, GlassStyle.TEXTURE_FLAT)
        WidgetPrefs.setOneUiTone(activity, GlassStyle.TONE_BLACK)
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
        cropToContent: Boolean = false,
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
        save(if (cropToContent) trimBottom(bitmap) else bitmap, name)
    }

    /**
     * 縦に長い画面の下側の余白を落として、カード全体がちょうど入る高さにする。
     * 左上の背景色と同じ画素だけの行を、下から数えて落とす。
     */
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
