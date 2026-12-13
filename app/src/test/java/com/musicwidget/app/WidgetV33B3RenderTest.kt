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
 * v3.3-beta3: 変更した画面・ウィジェットの実寸プレビュー。
 *
 * `-Dwidget.render.out=/workspace/previews/v3.3-beta3` で PNG を書き出す。
 * Robolectric で描いたもので、**実機の見た目ではない**（実機確認は未実施）。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WidgetV33B3RenderTest {

    private val dir = File(
        System.getProperty("widget.render.out") ?: "/workspace/previews/v3.3-beta3"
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

    // ------------------------------------------- 形と文字の揃え（2×2） --//

    @Test
    fun textAlignmentAcrossShapes() {
        val context = RuntimeEnvironment.getApplication()
        setUpPlaying(context)
        withLyrics(context)
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)
        WidgetPrefs.setM3Color(context, M3Style.COLOR_ALBUM)
        WidgetPrefs.setM3BgSource(context, M3Background.ALBUM)
        for (shape in listOf(
            WidgetShapes.STAR5, WidgetShapes.TRIANGLE, WidgetShapes.SQUIRCLE, WidgetShapes.SCALLOP16
        )) {
            WidgetPrefs.setM3Container(context, shape)
            WidgetPrefs.setM3ArtShape(context, shape)
            WidgetPrefs.setM3ButtonShape(context, WidgetShapes.CIRCLE)
            render(context, "m3-$shape-2x2-lyrics.png", WidgetUpdater.Style.M3, 3)
        }
    }

    // ------------------------------------------- 1×2 / 1×3 / 1×4 の枠 --//

    @Test
    fun wideCellsDoNotStretchTheShapes() {
        val context = RuntimeEnvironment.getApplication()
        setUpPlaying(context)
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)
        WidgetPrefs.setM3Color(context, M3Style.COLOR_ALBUM)
        WidgetPrefs.setM3BgSource(context, M3Background.BLUR)
        for (shape in listOf(WidgetShapes.CIRCLE, WidgetShapes.STAR5, WidgetShapes.HEXAGON)) {
            WidgetPrefs.setM3Container(context, shape)
            WidgetPrefs.setM3ArtShape(context, WidgetShapes.CIRCLE)
            WidgetPrefs.setM3ButtonShape(context, WidgetShapes.CIRCLE)
            render(context, "wide-$shape-1x2.png", WidgetUpdater.Style.M3, 0)
            render(context, "wide-$shape-1x3.png", WidgetUpdater.Style.M3, 1)
            render(context, "wide-$shape-1x4.png", WidgetUpdater.Style.M3, 2)
        }
    }

    // ------------------------------------------ 2×2 ピル（半透明なし） --//

    @Test
    fun pillCornersAreTransparent() {
        val context = RuntimeEnvironment.getApplication()
        setUpPlaying(context)
        WidgetPrefs.setM3Design(context, M3Design.BLUR1)
        WidgetPrefs.setM3Color(context, M3Style.COLOR_ALBUM)
        WidgetPrefs.setM3Container(context, M3Style.CONTAINER_PILL)
        render(context, "pill-blur1-2x2.png", WidgetUpdater.Style.M3, 3)
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)
        WidgetPrefs.setM3BgSource(context, M3Background.BLUR)
        render(context, "pill-classic-blur-2x2.png", WidgetUpdater.Style.M3, 3)
    }

    // ------------------------------------- 全面ジャケット（曲名の位置） --//

    @Test
    fun fullCoverTitlePositions() {
        val context = RuntimeEnvironment.getApplication()
        setUpPlaying(context)
        WidgetPrefs.setM3Design(context, M3Design.FULL_COVER)
        WidgetPrefs.setFullCoverTitle(context, true)
        for (shape in listOf(WidgetShapes.SQUIRCLE, WidgetShapes.CIRCLE, WidgetShapes.STAR5)) {
            WidgetPrefs.setM3ArtShape(context, shape)
            for ((align, name) in listOf(
                WidgetPrefs.FULL_COVER_TITLE_LEFT to "left",
                WidgetPrefs.FULL_COVER_TITLE_CENTER to "center",
                WidgetPrefs.FULL_COVER_TITLE_RIGHT to "right"
            )) {
                WidgetPrefs.setFullCoverTitleAlign(context, align)
                render(context, "fullcover-4x1-$shape-$name.png", WidgetUpdater.Style.M3, 2)
            }
        }
        WidgetPrefs.setM3ArtShape(context, WidgetShapes.SQUIRCLE)
        WidgetPrefs.setFullCoverTitleAlign(context, WidgetPrefs.FULL_COVER_TITLE_LEFT)
        render(context, "fullcover-2x2-left.png", WidgetUpdater.Style.M3, 3)
        render(context, "fullcover-2x3-left.png", WidgetUpdater.Style.M3, 4)
    }

    // ---------------------------- 星・花びらの枠を枠いっぱいまで広げる --//

    @Test
    fun organicFramesFillTheCell() {
        val context = RuntimeEnvironment.getApplication()
        setUpPlaying(context)
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)
        WidgetPrefs.setM3Color(context, M3Style.COLOR_ALBUM)
        WidgetPrefs.setM3BgSource(context, M3Background.ALBUM)
        for (shape in listOf(
            WidgetShapes.STAR5, WidgetShapes.STAR8, WidgetShapes.SCALLOP16,
            WidgetShapes.SCALLOP10, WidgetShapes.HEXAGON, WidgetShapes.HEART
        )) {
            WidgetPrefs.setM3Container(context, shape)
            WidgetPrefs.setM3ArtShape(context, WidgetShapes.SQUIRCLE)
            WidgetPrefs.setM3ButtonShape(context, WidgetShapes.CIRCLE)
            render(context, "organic-$shape-2x2.png", WidgetUpdater.Style.M3, 3)
        }
    }

    // ------------------------------------------------------- 画面（UI） --//

    @Test
    fun theDesignTabAtNarrowWidth() {
        renderDesign("ui-design-411dp.png", 1.0f)
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun theShapeGridAt320dp() {
        renderDesign("ui-design-320dp.png", 1.15f)
    }

    @Test
    @Config(qualifiers = "w800dp-h1280dp-xhdpi")
    fun theDesignTabAtTabletWidth() {
        renderDesign("ui-design-800dp.png", 0.7f)
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-xxhdpi")
    fun theDesignTabInLandscape() {
        renderDesign("ui-design-landscape.png", 2.0f)
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-xxhdpi", fontScale = 1.6f)
    fun theDesignTabWithLargeFonts() {
        renderDesign("ui-design-largefont.png", 1.0f)
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-night-xxhdpi")
    fun theDesignTabInDarkMode() {
        renderDesign("ui-design-dark.png", 1.0f)
    }

    @Test
    fun theFullCoverTitleAlignSetting() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        setUpPlaying(activity)
        WidgetPrefs.setM3Design(activity, M3Design.FULL_COVER)
        WidgetPrefs.setFullCoverTitle(activity, true)
        val state = AppState(activity)
        state.selectTab(MainTab.DESIGN)
        state.chooseStyle(WidgetUpdater.Style.M3)
        state.expandedCards = setOf("m3design")
        renderScreen(activity, state, "ui-fullcover-align.png", 1.25f)
        activity.finish()
    }

    // ------------------------------------------------------------ helpers --//

    private fun renderDesign(name: String, heightScale: Float) {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        setUpPlaying(activity)
        withLyrics(activity)
        WidgetPrefs.setM3Design(activity, M3Design.BLUR1)
        WidgetPrefs.setM3Color(activity, M3Style.COLOR_ALBUM)
        WidgetPrefs.setM3Container(activity, WidgetShapes.STAR5)
        val state = AppState(activity)
        state.selectTab(MainTab.DESIGN)
        state.chooseStyle(WidgetUpdater.Style.M3)
        state.setSize(2)
        state.expandedCards = setOf("m3shape")
        renderScreen(activity, state, name, heightScale)
        activity.finish()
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
        Thread.sleep(500)
        shadowOf(Looper.getMainLooper()).idle()
        val bitmap = Bitmap.createBitmap(maxOf(1, w), maxOf(1, h), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(52, 58, 68))
        view.draw(canvas)
        write(bitmap, name)
    }

    private fun write(bitmap: Bitmap, name: String) {
        FileOutputStream(File(dir, name)).use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
