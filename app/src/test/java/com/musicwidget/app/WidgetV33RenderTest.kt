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
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertNotNull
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
 * v3.3-beta1: 変更した画面の実寸プレビュー。
 *
 * v3.3-beta2: 全面ジャケットの横長・縦長（歪みの確認）と、M3「ジャケットぼかし」＋星形枠、
 * テーマの「濃くする」、ラボの新しいカードを追加。
 *
 * `-Dwidget.render.out=/workspace/previews/v3.3-beta2` で PNG を書き出す。
 * Robolectric で描いたもので、**実機の見た目ではない**（実機確認は未実施）。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WidgetV33RenderTest {

    private val dir = File(
        System.getProperty("widget.render.out") ?: "/workspace/previews/v3.3-beta2"
    ).apply { mkdirs() }

    private val title = "間に合わない"
    private val artist = "結束バンド"

    // -------------------------------------------------------- One UI 2×2 --//

    /**
     * 本人のスクショ（2026-12-13）と同じ「明るいジャケットの上に白文字」。
     * 幕の始まりを 0.34 に上げたので、曲名の上半分まで暗くならずに読める。
     */
    @Test
    fun theOneUiVeilCoversTheTitleOverABrightJacket() {
        val context = RuntimeEnvironment.getApplication()
        WidgetPrefs.reset(context)
        play(title, artist, brightArt())
        WidgetPrefs.setStockGradient(context, WidgetPrefs.STOCK_GRADIENT_BLACK)
        WidgetPrefs.setStockGradientStrength(context, 90)
        render("oneui-2x2-bright-veil.png", WidgetUpdater.Style.ONE_UI, 3)
        WidgetPrefs.setStockGradient(context, WidgetPrefs.STOCK_GRADIENT_AUTO)
        render("oneui-2x2-bright-veil-auto.png", WidgetUpdater.Style.ONE_UI, 3)
    }

    // ------------------------------------------------------ 全面ジャケット --//

    @Test
    fun fullCoverWithAndWithoutTheTitle() {
        val context = RuntimeEnvironment.getApplication()
        WidgetPrefs.reset(context)
        play(title, artist, brightArt())
        WidgetPrefs.setM3Design(context, M3Design.FULL_COVER)
        WidgetPrefs.setM3ArtShape(context, WidgetShapes.SQUIRCLE)
        WidgetPrefs.setFullCoverTitle(context, false)
        render("fullcover-2x2.png", WidgetUpdater.Style.M3, 3)
        render("fullcover-1x4.png", WidgetUpdater.Style.M3, 2)
        WidgetPrefs.setFullCoverTitle(context, true)
        render("fullcover-2x2-title.png", WidgetUpdater.Style.M3, 3)
        render("fullcover-1x4-title.png", WidgetUpdater.Style.M3, 2)
        // 形を選ぶと、写真の切り抜きもその形になる。
        WidgetPrefs.setM3ArtShape(context, WidgetShapes.HEART)
        render("fullcover-2x2-heart.png", WidgetUpdater.Style.M3, 3)
    }

    /**
     * v3.3-beta2: 全面ジャケットを、横長（4×1 / 3×1）・正方形（2×2）・縦長（2×3）で。
     * 形は「長方形系（スクワークル・ピル）」と「等比（円・星）」の両方。
     */
    @Test
    fun fullCoverKeepsItsShapeInEveryCellSize() {
        val context = RuntimeEnvironment.getApplication()
        WidgetPrefs.reset(context)
        play(title, artist, brightArt())
        WidgetPrefs.setM3Design(context, M3Design.FULL_COVER)
        WidgetPrefs.setFullCoverTitle(context, true)
        val shapes = listOf(
            WidgetShapes.SQUIRCLE, WidgetShapes.PILL, WidgetShapes.CIRCLE, WidgetShapes.STAR5
        )
        for (shape in shapes) {
            WidgetPrefs.setM3ArtShape(context, shape)
            // 1×2 / 1×3（4×1 相当）/ 2×2 / 2×3（縦長）。
            render("fc-$shape-1x2.png", WidgetUpdater.Style.M3, 0)
            render("fc-$shape-3x1.png", WidgetUpdater.Style.M3, 1)
            render("fc-$shape-4x1.png", WidgetUpdater.Style.M3, 2)
            render("fc-$shape-2x2.png", WidgetUpdater.Style.M3, 3)
            render("fc-$shape-2x3.png", WidgetUpdater.Style.M3, 4)
        }
    }

    /**
     * v3.3-beta2: 「ジャケットぼかし」（背景=ジャケット）でも、M3 の形・色が効くこと。
     * 星形の枠・ジャケット・ボタンで 2×2 を描く。
     */
    @Test
    fun m3BlurBackgroundKeepsTheShapeAndTheMaterialColours() {
        val context = RuntimeEnvironment.getApplication()
        WidgetPrefs.reset(context)
        play(title, artist, brightArt())
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)
        WidgetPrefs.setM3Color(context, M3Style.COLOR_ALBUM)
        WidgetPrefs.setM3Container(context, WidgetShapes.STAR5)
        WidgetPrefs.setM3ArtShape(context, WidgetShapes.STAR5)
        WidgetPrefs.setM3ButtonShape(context, WidgetShapes.STAR5)
        WidgetPrefs.setM3BgSource(context, M3Background.ALBUM)
        render("m3-blur-star-2x2.png", WidgetUpdater.Style.M3, 3)
        WidgetPrefs.setM3Container(context, WidgetShapes.CIRCLE)
        WidgetPrefs.setM3ArtShape(context, WidgetShapes.CIRCLE)
        WidgetPrefs.setM3ButtonShape(context, WidgetShapes.CIRCLE)
        render("m3-blur-circle-2x2.png", WidgetUpdater.Style.M3, 3)
        // 標準の枠（card）は従来どおりの角丸。
        WidgetPrefs.setM3Container(context, M3Style.CONTAINER_CARD)
        render("m3-blur-card-2x2.png", WidgetUpdater.Style.M3, 3)

        // 「ジャケットぼかし」デザイン（BLUR1）＋星形の枠。
        WidgetPrefs.setM3Design(context, M3Design.BLUR1)
        WidgetPrefs.setM3Container(context, WidgetShapes.STAR5)
        WidgetPrefs.setM3ArtShape(context, WidgetShapes.STAR5)
        WidgetPrefs.setM3ButtonShape(context, WidgetShapes.STAR5)
        render("m3-design-blur1-star-2x2.png", WidgetUpdater.Style.M3, 3)
        render("m3-design-blur1-star-1x4.png", WidgetUpdater.Style.M3, 2)
    }

    /** v3.3-beta2: アプリテーマの「テーマカラーを濃くする」の見え方。 */
    @Test
    fun theDeepThemeColoursAreDarker() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        WidgetPrefs.reset(activity)
        AppTheme.setColor(activity, AppTheme.COLOR_BLUE)
        AppTheme.setDeep(activity, false)
        val state = AppState(activity)
        renderSettings(activity, state, Route.THEME, "theme-normal.png", 1.4f)
        AppTheme.setDeep(activity, true)
        val deep = AppState(activity)
        renderSettings(activity, deep, Route.THEME, "theme-deep.png", 1.4f)
        activity.finish()
    }

    // ---------------------------------------------------------------- 形 --//

    @Test
    fun shapesApplyToTheJacketAndTheFrame() {
        val context = RuntimeEnvironment.getApplication()
        WidgetPrefs.reset(context)
        play(title, artist, brightArt())
        WidgetPrefs.setM3Color(context, M3Style.COLOR_ALBUM)
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)
        val shapes = listOf(
            WidgetShapes.HEART, WidgetShapes.STAR5, WidgetShapes.STAR8,
            WidgetShapes.SCALLOP16, WidgetShapes.PIXEL, WidgetShapes.HEXAGON
        )
        for (shape in shapes) {
            WidgetPrefs.setM3ArtShape(context, shape)
            WidgetPrefs.setM3Container(context, shape)
            render("shape-$shape-2x2.png", WidgetUpdater.Style.M3, 3)
            render("shape-$shape-1x4.png", WidgetUpdater.Style.M3, 2)
        }
        // ボタンの形も同時に。
        WidgetPrefs.setM3ButtonShape(context, WidgetShapes.STAR5)
        render("shape-star5-button-2x2.png", WidgetUpdater.Style.M3, 3)
    }

    /** 25 種類を一覧にする（設定画面のグリッドと同じ見た目を1枚で確認）。 */
    @Test
    fun allTwentyFiveShapesInOneSheet() {
        val size = 200
        val cols = 5
        val rows = (WidgetShapes.IDS.size + cols - 1) / cols
        val gap = 12
        val bitmap = Bitmap.createBitmap(
            cols * size + gap * (cols + 1),
            rows * size + gap * (rows + 1),
            Bitmap.Config.ARGB_8888
        )
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(236, 235, 246))
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(90, 96, 110)
            style = Paint.Style.STROKE
            strokeWidth = size * 0.045f
        }
        WidgetShapes.IDS.forEachIndexed { index, id ->
            val col = index % cols
            val row = index / cols
            val left = (gap + col * (size + gap)).toFloat()
            val top = (gap + row * (size + gap)).toFloat()
            val rect = android.graphics.RectF(
                left + size * 0.12f, top + size * 0.12f,
                left + size * 0.88f, top + size * 0.88f
            )
            canvas.drawPath(WidgetShapes.path(id, rect), fill)
            canvas.drawPath(WidgetShapes.path(id, rect), stroke)
        }
        write(bitmap, "shape-catalog-25.png")
    }

    // -------------------------------------------------------------- 画面 --//

    @Test
    fun theShapeCardShowsTheFiveColumnGrid() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        WidgetPrefs.reset(activity)
        play(title, artist, brightArt())
        WidgetPrefs.setM3Design(activity, M3Design.CLASSIC)
        val state = AppState(activity)
        state.selectTab(MainTab.DESIGN)
        state.chooseStyle(WidgetUpdater.Style.M3)
        state.expandedCards = setOf("m3shape")
        renderScreen(activity, state, "design-shape-grid.png", 2.4f)
        activity.finish()
    }

    /**
     * v3.3-beta2: One UI の「デザイン」カードに統合した「下部グラデーション」。
     * 2×2 でデザインカードを開いた状態を描く（重複カードが無いことの確認）。
     */
    @Test
    fun theOneUiDesignCardContainsTheBottomGradient() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        WidgetPrefs.reset(activity)
        play(title, artist, brightArt())
        val state = AppState(activity)
        state.selectTab(MainTab.DESIGN)
        state.chooseStyle(WidgetUpdater.Style.ONE_UI)
        state.setSize(TWO_BY_TWO_INDEX)
        state.expandedCards = setOf("design")
        renderScreen(activity, state, "design-oneui-2x2.png", 2.2f)
        activity.finish()
    }

    @Test
    fun theFullCoverDesignShowsItsTitleSwitch() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        WidgetPrefs.reset(activity)
        play(title, artist, brightArt())
        WidgetPrefs.setM3Design(activity, M3Design.FULL_COVER)
        val state = AppState(activity)
        state.selectTab(MainTab.DESIGN)
        state.chooseStyle(WidgetUpdater.Style.M3)
        state.expandedCards = setOf("m3design")
        renderScreen(activity, state, "design-full-cover.png", 1.35f)
        activity.finish()
    }

    @Test
    fun theLabHasTheBetaSwitchAndTheRemoteSettingsRow() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        WidgetPrefs.reset(activity)
        val state = AppState(activity)
        renderSettings(activity, state, Route.LAB, "settings-lab.png", 1.1f)
        activity.finish()
    }

    /**
     * v3.3-beta2: ラボの「歌詞の指定」画面（登録1件あり）。
     * 入力欄・一覧・削除ボタンが並ぶことと、Compose で落ちないことを確かめる。
     */
    @Test
    fun theLyricsPinScreenShowsTheFormAndTheList() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        WidgetPrefs.reset(activity)
        LyricsPin.add(activity, "AKUMA！", "https://lrclib.net/tracks/15248182")
        val state = AppState(activity)
        renderSettings(activity, state, Route.LYRICS_PIN, "settings-lyrics-pin.png", 1.3f)
        LyricsPin.remove(activity, "AKUMA！")
        activity.finish()
    }

    /**
     * v3.3-beta7: 外部設定は標準機能になった（専用画面・ON/OFF は廃止）。
     *
     * 以前は `Route.REMOTE_CONFIG` の画面を描いて確かめていたが、その画面ごと
     * 無くなったので、配信ファイルを当てたときに **画面を開かなくても**
     * 設定が有効になることを確かめる。
     */
    @Test
    fun theShippedRemoteConfigIsActiveWithoutASettingsScreen() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        WidgetPrefs.reset(activity)
        RemoteConfigManager.clear(activity)
        // 標準機能なので、以前の「利用する」の保存値が無くても有効。
        assertTrue(RemoteConfigManager.isEnabled(activity))

        val configDir = listOf(File("remote-config"), File("../remote-config"))
            .firstOrNull { File(it, "config.json").exists() }
        if (configDir != null) {
            RemoteConfigManager.verificationKeys =
                RemoteConfigSignatureVerifier.PRODUCTION_PUBLIC_KEYS.mapNotNull {
                    RemoteConfigSignatureVerifier.parseKey(it)
                }
            RemoteConfigManager.updateNow(
                activity,
                object : RemoteConfigRepository.Fetcher {
                    override fun get(url: String, maxBytes: Int) =
                        RemoteConfigRepository.FetchResult(
                            true, RemoteConfigStatus.OK,
                            File(
                                configDir,
                                if (url.endsWith("config.sig")) "config.sig" else "config.json"
                            ).readBytes(),
                            url
                        )
                }
            )
            RemoteConfigManager.verificationKeys = null
            assertNotNull("配信した設定が有効になっていない", RemoteConfigManager.active(activity))
        }
        activity.finish()
    }

    @Test
    fun theRemoteDesignPresetPaintsTheWidget() {
        val context = RuntimeEnvironment.getApplication()
        WidgetPrefs.reset(context)
        RemoteConfigManager.clear(context)
        play(title, artist, brightArt())
        val configDir = listOf(File("remote-config"), File("../remote-config"))
            .firstOrNull { File(it, "config.json").exists() } ?: return
        RemoteConfigManager.verificationKeys =
            RemoteConfigSignatureVerifier.PRODUCTION_PUBLIC_KEYS.mapNotNull {
                RemoteConfigSignatureVerifier.parseKey(it)
            }
        WidgetPrefs.setRemoteConfigEnabled(context, true)
        RemoteConfigManager.updateNow(
            context,
            object : RemoteConfigRepository.Fetcher {
                override fun get(url: String, maxBytes: Int) =
                    RemoteConfigRepository.FetchResult(
                        true, RemoteConfigStatus.OK,
                        File(
                            configDir,
                            if (url.endsWith("config.sig")) "config.sig" else "config.json"
                        ).readBytes(),
                        url
                    )
            }
        )
        RemoteConfigManager.verificationKeys = null
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)
        WidgetPrefs.setM3Color(context, M3Style.COLOR_DARK)
        WidgetPrefs.setRemoteWidgetPreset(context, "minimal_dark")
        render("remote-preset-minimal-dark-2x2.png", WidgetUpdater.Style.M3, 3)
        render("remote-preset-minimal-dark-1x4.png", WidgetUpdater.Style.M3, 2)
    }

    // ------------------------------------------------------------- helpers --//

    private fun play(title: String, artist: String, art: Bitmap) {
        val meta = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, 213_000L)
            .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art)
            .build()
        NowPlaying.isPlaying = true
        NowPlaying.applyMetadata(meta)
        NowPlaying.applyPlaybackState(
            android.media.session.PlaybackState.Builder()
                .setState(android.media.session.PlaybackState.STATE_PLAYING, 78_000L, 1f)
                .build()
        )
    }

    /** 本人のスクショに近い、明るいクリーム色のジャケット。 */
    private fun brightArt(): Bitmap {
        val size = 320
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = LinearGradient(
            0f, 0f, 0f, size.toFloat(),
            0xFFF6EFE2.toInt(), 0xFFE9D9BE.toInt(), Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), paint)
        paint.shader = null
        paint.color = 0xFFD8C39B.toInt()
        canvas.drawCircle(size * 0.62f, size * 0.36f, size * 0.16f, paint)
        paint.color = 0xFFBFA27A.toInt()
        canvas.drawRect(size * 0.10f, size * 0.62f, size * 0.90f, size * 0.66f, paint)
        return bitmap
    }

    private fun render(name: String, style: WidgetUpdater.Style, index: Int) {
        val context = RuntimeEnvironment.getApplication()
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
        drawTo(activity.window.decorView, name, heightScale)
    }

    private fun renderSettings(
        activity: MainActivity,
        state: AppState,
        route: Route,
        name: String,
        heightScale: Float = 1f
    ) {
        val view = ComposeView(activity)
        view.setContent {
            WidgetAppTheme(themeVersion = 0) {
                Surface(Modifier.fillMaxSize()) {
                    SettingsScreen(state, route)
                }
            }
        }
        activity.setContentView(view)
        drawTo(activity.window.decorView, name, heightScale)
    }

    private fun drawTo(view: View, name: String, heightScale: Float) {
        shadowOf(Looper.getMainLooper()).idle()
        val dm = view.context.resources.displayMetrics
        val w = if (view.width > 0) view.width else dm.widthPixels
        val h = (dm.heightPixels * heightScale).toInt()
        view.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, w, h)
        shadowOf(Looper.getMainLooper()).idle()
        val bitmap = Bitmap.createBitmap(w.coerceAtLeast(1), h.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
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
