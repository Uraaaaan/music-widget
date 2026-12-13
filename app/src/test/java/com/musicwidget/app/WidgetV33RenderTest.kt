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
 * `-Dwidget.render.out=/workspace/previews/v3.3-beta1` で PNG を書き出す。
 * Robolectric で描いたもので、**実機の見た目ではない**（実機確認は未実施）。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WidgetV33RenderTest {

    private val dir = File(
        System.getProperty("widget.render.out") ?: "/workspace/previews/v3.3-beta1"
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

    // ---------------------------------------------------------------- 形 --//

    @Test
    fun shapesApplyToTheJacketAndTheFrame() {
        val context = RuntimeEnvironment.getApplication()
        WidgetPrefs.reset(context)
        play(title, artist, brightArt())
        WidgetPrefs.setM3Color(context, M3Style.COLOR_ALBUM)
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)
        val shapes = listOf(
            WidgetShapes.HEART, WidgetShapes.STAR5, WidgetShapes.FLOWER,
            WidgetShapes.SCALLOP, WidgetShapes.PIXEL, WidgetShapes.HEXAGON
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

    /** 35 種類を一覧にする（設定画面のグリッドと同じ見た目を1枚で確認）。 */
    @Test
    fun allThirtyFiveShapesInOneSheet() {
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
        write(bitmap, "shape-catalog-35.png")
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

    @Test
    fun theRemoteSettingsScreenShowsOffThenTheShippedConfig() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        WidgetPrefs.reset(activity)
        RemoteConfigManager.clear(activity)
        val state = AppState(activity)
        renderSettings(activity, state, Route.REMOTE_CONFIG, "settings-remote-off.png", 1.25f)

        // リポジトリの配信ファイル（本番鍵で署名済み）を実際に適用して、
        // プリセットが出る状態も描く。
        val configDir = listOf(File("remote-config"), File("../remote-config"))
            .firstOrNull { File(it, "config.json").exists() }
        if (configDir != null) {
            RemoteConfigManager.verificationKeys =
                RemoteConfigSignatureVerifier.PRODUCTION_PUBLIC_KEYS.mapNotNull {
                    RemoteConfigSignatureVerifier.parseKey(it)
                }
            WidgetPrefs.setRemoteConfigEnabled(activity, true)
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
            val applied = AppState(activity)
            renderSettings(activity, applied, Route.REMOTE_CONFIG, "settings-remote-on.png", 1.6f)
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
