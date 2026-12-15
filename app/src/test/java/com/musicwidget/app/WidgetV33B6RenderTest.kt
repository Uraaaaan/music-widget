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
import java.io.File
import java.io.FileOutputStream
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * v3.3-beta6: 今回変えた見た目の実寸プレビュー。
 *
 * `-Dwidget.render.out=/workspace/previews/v3.3-beta6` で PNG を書き出す。
 * Robolectric で描いたもので、**実機の見た目ではない**（実機確認は別）。
 *
 * 写すもの:
 *  - 「テーマカラーを濃くする」の ON / OFF × ライト / ダークの色の段（比較シート）
 *  - 濃くする ON のライトの設定画面（背景・カード・行・選択中）
 *  - 全面ジャケット: 2行の曲名＋アーティスト名、幕の高さ
 *  - 全面ジャケット: 「少し小さくする」ON / OFF（四隅の余白）
 *  - 全面ジャケット: 曲名の位置 左下 / 中央 / 右下
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WidgetV33B6RenderTest {

    private val dir = File(
        System.getProperty("widget.render.out") ?: "/workspace/previews/v3.3-beta6"
    ).apply { mkdirs() }

    private val title = "素直になれたら　このままじゃ"
    private val artist = "JUJU"

    private fun setUpPlaying(context: android.content.Context) {
        WidgetPrefs.reset(context)
        AppTheme.reset(context)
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

    // ------------------------------------------------- テーマ（濃くする） --//

    /**
     * 濃くする ON / OFF × ライト / ダークの段を1枚に並べる。
     *
     * 上から「背景 / カード / 行 / 選択中」の4帯を塗り、その上に本文・補助文字・
     * 選択中の文字を置く（見づらさがそのまま分かるように）。
     */
    @Test
    fun theDeepThemeComparisonSheet() {
        val panels = listOf(
            Triple(false, false, "Light / deep OFF"),
            Triple(false, true, "Light / deep ON"),
            Triple(true, false, "Dark / deep OFF"),
            Triple(true, true, "Dark / deep ON")
        )
        val panelW = 460
        val panelH = 620
        val gap = 16
        val sheet = Bitmap.createBitmap(
            panelW * panels.size + gap * (panels.size + 1),
            panelH + gap * 2 + 44,
            Bitmap.Config.ARGB_8888
        )
        val canvas = Canvas(sheet)
        canvas.drawColor(Color.rgb(24, 26, 30))
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 24f
        }
        panels.forEachIndexed { index, (dark, deep, label) ->
            AppTheme.setMode(
                context, if (dark) AppTheme.MODE_DARK else AppTheme.MODE_LIGHT
            )
            AppTheme.setColor(context, AppTheme.COLOR_BLUE)
            AppTheme.setDeep(context, deep)
            val scheme = AppTheme.scheme(context, dark)
            val levels = AppTheme.surfaceLevels(scheme, dark, deep)
            val left = (gap + (panelW + gap) * index).toFloat()
            val top = gap + 44f
            drawPanel(
                canvas, left, top, panelW.toFloat(), panelH.toFloat(), scheme, levels,
                dark, deep
            )
            canvas.drawText(label, left, gap + 26f, titlePaint)
        }
        write(sheet, "theme-deep-comparison.png")
    }

    private fun drawPanel(
        canvas: Canvas,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        scheme: AppTheme.Scheme,
        levels: IntArray,
        dark: Boolean,
        deep: Boolean
    ) {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        // 1) 背景
        fill.color = scheme.surface
        canvas.drawRect(left, top, left + width, top + height, fill)
        // 2) カード（surfaceContainer）
        val cardTop = top + 120f
        fill.color = levels[2]
        canvas.drawRoundRect(
            left + 24f, cardTop, left + width - 24f, cardTop + 238f, 28f, 28f, fill
        )
        // 3) 行（surfaceContainerHigh）: 本文
        val rowTop = cardTop + 22f
        fill.color = levels[3]
        canvas.drawRoundRect(
            left + 40f, rowTop, left + width - 40f, rowTop + 48f, 18f, 18f, fill
        )
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 24f }
        text.color = scheme.onSurface
        canvas.drawText("本文 Aa 12:34", left + 58f, rowTop + 33f, text)
        // 4) 行（surfaceContainerHigh）: 補助文字（ヒント）
        val hintTop = rowTop + 62f
        fill.color = levels[3]
        canvas.drawRoundRect(
            left + 40f, hintTop, left + width - 40f, hintTop + 48f, 18f, 18f, fill
        )
        text.textSize = 21f
        text.color = scheme.onSurfaceVariant
        canvas.drawText("補助 Aa 12:34", left + 58f, hintTop + 32f, text)
        // 5) 選択中の行（primaryContainer）
        val selectedTop = hintTop + 62f
        fill.color = scheme.primaryContainer
        canvas.drawRoundRect(
            left + 40f, selectedTop, left + width - 40f, selectedTop + 48f, 18f, 18f, fill
        )
        text.textSize = 24f
        text.color = scheme.onPrimaryContainer
        canvas.drawText("選択中 Aa", left + 58f, selectedTop + 33f, text)
        // 見出し
        text.textSize = 24f
        text.color = scheme.onSurface
        canvas.drawText(if (dark) "Dark" else "Light", left + 26f, top + 52f, text)
        text.textSize = 20f
        text.color = scheme.onSurfaceVariant
        canvas.drawText(
            if (deep) "濃くする ON" else "濃くする OFF", left + 26f, top + 86f, text
        )
        // 上端の区切り
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = scheme.outlineVariant }
        canvas.drawRect(left, top, left + width, top + 2f, line)
    }

    /** 濃くする ON のライトで、実際の設定画面（デザインタブ）。 */
    @Test
    fun theDeepLightSettingsScreen() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        setUpPlaying(activity)
        AppTheme.setMode(activity, AppTheme.MODE_LIGHT)
        AppTheme.setColor(activity, AppTheme.COLOR_BLUE)
        AppTheme.setDeep(activity, true)
        WidgetPrefs.setM3Design(activity, M3Design.CLASSIC)
        val state = AppState(activity)
        state.selectTab(MainTab.DESIGN)
        state.chooseStyle(WidgetUpdater.Style.M3)
        state.setSize(3)
        state.expandedCards = setOf("m3design")
        renderScreen(activity, state, "ui-deep-light.png", 1.9f)

        // 同じ画面を濃くしない状態でも（比較用）。
        AppTheme.setDeep(activity, false)
        renderScreen(
            activity,
            AppState(activity).also {
                it.selectTab(MainTab.DESIGN); it.chooseStyle(WidgetUpdater.Style.M3)
                it.setSize(3); it.expandedCards = setOf("m3design")
            },
            "ui-deep-off-light.png",
            1.9f
        )
        activity.finish()
    }

    /**
     * 全面ジャケットの設定カード（曲名・位置・全体表示・「少し小さくする」）。
     */
    @Test
    fun theFullCoverSettingsCardWithTheShrinkSwitch() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        setUpPlaying(activity)
        WidgetPrefs.setM3Design(activity, M3Design.FULL_COVER)
        WidgetPrefs.setFullCoverTitle(activity, true)
        WidgetPrefs.setShowArtist(activity, true)
        WidgetPrefs.setFullCoverShrink(activity, false)
        val state = AppState(activity)
        state.selectTab(MainTab.DESIGN)
        state.chooseStyle(WidgetUpdater.Style.M3)
        state.setSize(3)
        state.expandedCards = setOf("m3design")
        renderScreen(activity, state, "ui-fullcover-shrink-off.png", 1.9f)
        WidgetPrefs.setFullCoverShrink(activity, true)
        renderScreen(
            activity,
            AppState(activity).also {
                it.selectTab(MainTab.DESIGN); it.chooseStyle(WidgetUpdater.Style.M3)
                it.setSize(3); it.expandedCards = setOf("m3design")
            },
            "ui-fullcover-shrink-on.png",
            1.9f
        )
        activity.finish()
    }

    // ------------------------------------------------------ 全面ジャケット --//

    /** 2行の曲名＋アーティスト名と、幕の高さ。 */
    @Test
    fun theFullCoverWithTwoLinesAndTheArtist() {
        val context = RuntimeEnvironment.getApplication()
        setUpPlaying(context)
        WidgetPrefs.setM3Design(context, M3Design.FULL_COVER)
        WidgetPrefs.setFullCoverTitle(context, true)
        WidgetPrefs.setShowArtist(context, true)
        WidgetPrefs.setM3ArtShape(context, WidgetShapes.SQUIRCLE)
        WidgetPrefs.setFullCoverTitleAlign(context, WidgetPrefs.FULL_COVER_TITLE_LEFT)
        render(context, "fullcover-title2-artist-2x2.png", WidgetUpdater.Style.M3, 3)
        render(context, "fullcover-title2-artist-2x3.png", WidgetUpdater.Style.M3, 4)
        render(context, "fullcover-title2-artist-1x4.png", WidgetUpdater.Style.M3, 2)
        // アーティスト名 OFF（比較用）。
        WidgetPrefs.setShowArtist(context, false)
        render(context, "fullcover-title2-noartist-2x2.png", WidgetUpdater.Style.M3, 3)
        // 形が星でもアーティスト名が形の内側に収まる。
        WidgetPrefs.setShowArtist(context, true)
        WidgetPrefs.setM3ArtShape(context, WidgetShapes.STAR5)
        render(context, "fullcover-star5-title2-artist-2x2.png", WidgetUpdater.Style.M3, 3)
    }

    /** 「少し小さくする（角を尖らせる）」ON / OFF。 */
    @Test
    fun theFullCoverShrinkSwitch() {
        val context = RuntimeEnvironment.getApplication()
        setUpPlaying(context)
        WidgetPrefs.setM3Design(context, M3Design.FULL_COVER)
        WidgetPrefs.setFullCoverTitle(context, true)
        WidgetPrefs.setShowArtist(context, true)
        WidgetPrefs.setM3ArtShape(context, WidgetShapes.SQUIRCLE)
        WidgetPrefs.setFullCoverShrink(context, false)
        render(context, "fullcover-shrink-off-2x2.png", WidgetUpdater.Style.M3, 3)
        WidgetPrefs.setFullCoverShrink(context, true)
        render(context, "fullcover-shrink-on-2x2.png", WidgetUpdater.Style.M3, 3)
        render(context, "fullcover-shrink-on-1x4.png", WidgetUpdater.Style.M3, 2)
        WidgetPrefs.setM3ArtShape(context, WidgetShapes.SQUARE)
        render(context, "fullcover-shrink-on-square-2x2.png", WidgetUpdater.Style.M3, 3)
    }

    /** 曲名の位置（左下 / 中央 / 右下）。 */
    @Test
    fun theFullCoverTitleAlignments() {
        val context = RuntimeEnvironment.getApplication()
        setUpPlaying(context)
        WidgetPrefs.setM3Design(context, M3Design.FULL_COVER)
        WidgetPrefs.setFullCoverTitle(context, true)
        WidgetPrefs.setShowArtist(context, true)
        WidgetPrefs.setM3ArtShape(context, WidgetShapes.SQUIRCLE)
        for ((align, name) in listOf(
            WidgetPrefs.FULL_COVER_TITLE_LEFT to "left",
            WidgetPrefs.FULL_COVER_TITLE_CENTER to "center",
            WidgetPrefs.FULL_COVER_TITLE_RIGHT to "right"
        )) {
            WidgetPrefs.setFullCoverTitleAlign(context, align)
            render(context, "fullcover-align-$name.png", WidgetUpdater.Style.M3, 3)
        }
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
        // 壁紙の代わり（透過部分が分かるように）。
        canvas.drawColor(Color.rgb(52, 58, 68))
        parent.draw(canvas)
        write(out, name)
    }

    private fun write(bitmap: Bitmap, name: String) {
        FileOutputStream(File(dir, name)).use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private val context: android.content.Context = RuntimeEnvironment.getApplication()
}
