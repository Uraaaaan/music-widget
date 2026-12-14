package com.musicwidget.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.media.MediaMetadata
import android.os.Looper
import android.view.View
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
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
 * v3.3-beta5: 変更した画面・ウィジェットの実寸プレビュー。
 *
 * `-Dwidget.render.out=/workspace/previews/v3.3-beta5` で PNG を書き出す。
 * Robolectric で描いたもので、**実機の見た目ではない**（実機確認は別）。
 *
 * 写すもの:
 *  - 全面ジャケットの「曲名の位置」を横並び3択にしたデザインカード
 *  - 「ジャケット全体を表示（枠で切り抜かない）」のスイッチ
 *  - 表示カードの中に入れた「アニメーション」と「歌詞の指定（〇件）」
 *  - 形が星でも曲名・歌詞が通常の位置（左寄せ）になる M3 2×2
 *  - ジャケット全体を表示したときの 2×2 / 1×4 / 2×3
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WidgetV33B5RenderTest {

    private val dir = File(
        System.getProperty("widget.render.out") ?: "/workspace/previews/v3.3-beta5"
    ).apply { mkdirs() }

    private val title = "素直になれたら"
    private val artist = "JUJU"

    private fun setUpPlaying(context: android.content.Context) {
        WidgetPrefs.reset(context)
        LyricsRepository.clearCache(context)
        val art = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(art)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = LinearGradient(
            0f, 0f, 0f, 320f,
            0xFFF6EFE2.toInt(), 0xFFE9D9BE.toInt(), Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, 320f, 320f, paint)
        paint.shader = null
        paint.color = 0xFFD8C39B.toInt()
        canvas.drawCircle(200f, 115f, 52f, paint)
        paint.color = 0xFFBFA27A.toInt()
        canvas.drawRect(32f, 198f, 288f, 211f, paint)
        val meta = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, 240_000L)
            .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art)
            .build()
        NowPlaying.isPlaying = true
        NowPlaying.applyMetadata(meta)
        NowPlaying.applyPlaybackState(
            android.media.session.PlaybackState.Builder()
                .setState(android.media.session.PlaybackState.STATE_PLAYING, 80_000L, 1f)
                .build()
        )
    }

    private fun withLyrics(context: android.content.Context) {
        WidgetPrefs.setShowLyrics(context, true)
        LyricsRepository.save(
            context, NowPlaying.title, NowPlaying.artist,
            "[00:00.00]前の行\n[01:10.00]素直になれたら　このままじゃ\n[03:10.00]次の行"
        )
    }

    // --------------------------------------------------- 画面（設定カード） --//

    /** 全面ジャケット: 曲名の位置（横並び3択）と「ジャケット全体を表示」。 */
    @Test
    fun theFullCoverSettingsCard() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        setUpPlaying(activity)
        WidgetPrefs.setM3Design(activity, M3Design.FULL_COVER)
        WidgetPrefs.setFullCoverTitle(activity, true)
        WidgetPrefs.setFullCoverTitleAlign(activity, WidgetPrefs.FULL_COVER_TITLE_LEFT)
        val state = AppState(activity)
        state.selectTab(MainTab.DESIGN)
        state.chooseStyle(WidgetUpdater.Style.M3)
        state.setSize(3)
        state.expandedCards = setOf("m3design")
        renderScreen(activity, state, "ui-fullcover-align-3way.png", 1.9f)
        // 全体表示スイッチを ON にした状態も写す。
        WidgetPrefs.setFullCoverFitAll(activity, true)
        renderScreen(activity, AppState(activity).also {
            it.selectTab(MainTab.DESIGN); it.chooseStyle(WidgetUpdater.Style.M3)
            it.setSize(3); it.expandedCards = setOf("m3design")
        }, "ui-fullcover-fitall-on.png", 1.9f)
        activity.finish()
    }

    /** One UI の表示カード: 歌詞・歌詞の指定（〇件）・アニメーション。 */
    @Test
    fun theOneUiDisplayCard() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        setUpPlaying(activity)
        withLyrics(activity)
        LyricsPin.add(activity, title, "https://lrclib.net/tracks/12345")
        val state = AppState(activity)
        state.selectTab(MainTab.DESIGN)
        state.chooseStyle(WidgetUpdater.Style.ONE_UI)
        state.setSize(3)
        state.expandedCards = setOf("text")
        renderScreen(activity, state, "ui-display-oneui.png", 2.2f)
        activity.finish()
    }

    /** M3 の表示カード: 同じ内容（M3 でも独立したアニメーションカードは無い）。 */
    @Test
    fun theM3DisplayCard() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        setUpPlaying(activity)
        withLyrics(activity)
        LyricsPin.add(activity, title, "https://lrclib.net/tracks/12345")
        val state = AppState(activity)
        state.selectTab(MainTab.DESIGN)
        state.chooseStyle(WidgetUpdater.Style.M3)
        state.setSize(3)
        state.expandedCards = setOf("text")
        renderScreen(activity, state, "ui-display-m3.png", 2.2f)
        activity.finish()
    }

    // --------------------------------------------------------- ウィジェット --//

    /** 形が星でも、曲名・歌詞は通常の位置（左寄せ）。 */
    @Test
    fun anOrganicShapeKeepsTheNormalTextPosition() {
        val context = RuntimeEnvironment.getApplication()
        setUpPlaying(context)
        withLyrics(context)
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)
        WidgetPrefs.setM3Color(context, M3Style.COLOR_ALBUM)
        WidgetPrefs.setM3BgSource(context, M3Background.ALBUM)
        WidgetPrefs.setM3Container(context, WidgetShapes.STAR5)
        WidgetPrefs.setM3ArtShape(context, WidgetShapes.SQUIRCLE)
        WidgetPrefs.setM3ButtonShape(context, WidgetShapes.CIRCLE)
        render(context, "widget-star5-2x2-normaltext.png", WidgetUpdater.Style.M3, 3)
        WidgetPrefs.setM3Container(context, WidgetShapes.TRIANGLE)
        render(context, "widget-triangle-2x2-normaltext.png", WidgetUpdater.Style.M3, 3)
    }

    /** 全面ジャケット: 枠で切り抜かず、ジャケット全体を表示（曲名 ON）。 */
    @Test
    fun fullCoverShowsTheWholeJacket() {
        val context = RuntimeEnvironment.getApplication()
        setUpPlaying(context)
        WidgetPrefs.setM3Design(context, M3Design.FULL_COVER)
        WidgetPrefs.setFullCoverTitle(context, true)
        WidgetPrefs.setFullCoverFitAll(context, true)
        WidgetPrefs.setFullCoverTitleAlign(context, WidgetPrefs.FULL_COVER_TITLE_LEFT)
        for ((shape, name) in listOf(
            WidgetShapes.SQUIRCLE to "squircle",
            WidgetShapes.STAR5 to "star5"
        )) {
            WidgetPrefs.setM3ArtShape(context, shape)
            render(context, "fullcover-fitall-$name-2x2.png", WidgetUpdater.Style.M3, 3)
            render(context, "fullcover-fitall-$name-1x4.png", WidgetUpdater.Style.M3, 2)
            render(context, "fullcover-fitall-$name-2x3.png", WidgetUpdater.Style.M3, 4)
        }
        // 従来（切り抜き）との比較用。
        WidgetPrefs.setFullCoverFitAll(context, false)
        WidgetPrefs.setM3ArtShape(context, WidgetShapes.STAR5)
        render(context, "fullcover-clip-star5-2x2.png", WidgetUpdater.Style.M3, 3)
    }

    // ------------------------------------------------------------ helpers --//

    private fun renderScreen(
        activity: MainActivity,
        state: AppState,
        name: String,
        heightScale: Float
    ) {
        val view = ComposeView(activity)
        view.setContent {
            WidgetAppTheme(themeVersion = 0) {
                Surface(Modifier.fillMaxSize()) {
                    MainScreen(state)
                }
            }
        }
        activity.setContentView(view)
        shadowOf(Looper.getMainLooper()).idle()
        val dm = activity.resources.displayMetrics
        val w = dm.widthPixels
        val h = (dm.heightPixels * heightScale).toInt()
        view.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, w, h)
        shadowOf(Looper.getMainLooper()).idle()
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.rgb(52, 58, 68))
        view.draw(canvas)
        write(out, name)
    }

    private fun render(
        context: android.content.Context,
        name: String,
        style: WidgetUpdater.Style,
        index: Int
    ) {
        val variant = WidgetUpdater.variants(style)[index]
        val views = WidgetUpdater.boundViews(context, style, variant)
        val density = context.resources.displayMetrics.density
        val w = (variant.widthDp * density).toInt()
        val h = (variant.heightDp * density).toInt()
        val parent = android.widget.FrameLayout(context)
        val view: View = views.apply(context, parent)
        parent.addView(view, android.widget.FrameLayout.LayoutParams(w, h))
        parent.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        parent.layout(0, 0, w, h)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.rgb(52, 58, 68))
        parent.draw(canvas)
        write(out, name)
    }

    private fun write(bitmap: Bitmap, name: String) {
        FileOutputStream(File(dir, name)).use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
