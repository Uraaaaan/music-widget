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
 * v3.3-beta7: 今回変えた見た目の実寸プレビュー。
 *
 * `-Dwidget.render.out=/workspace/previews/v3.3-beta7` で PNG を書き出す。
 * Robolectric で描いたもので、**実機の見た目ではない**（実機確認は別）。
 *
 * 写すもの:
 *  - 「テーマカラーを濃くする」ON のライトで、選択中の行（テーマ色）と
 *    非選択の行の見分け（テーマ色ごと・コントラスト比つき）
 *  - デザイン画面の独立した「歌詞」カード（One UI / M3、開いた状態）
 *  - 全面ジャケットの設定カード:「ジャケット全体を表示」OFF では
 *    「少し小さく表示する」を出さない / ON のときだけ出す
 *  - 全面ジャケットのウィジェット:「少し小さく表示する」ON / OFF
 *  - 「その他」画面の並び（使い方 → ラボ → 更新履歴 → プライバシー → リセット）
 *  - at Music の「聴いた曲を集計」の白いカード
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WidgetV33B7RenderTest {

    private val dir = File(
        System.getProperty("widget.render.out") ?: "/workspace/previews/v3.3-beta7"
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

    // ------------------------------------------- 3. 選択中の行の見やすさ --//

    /**
     * 「濃くする」ON のライトで、非選択の行（surfaceContainerHighest）と
     * 選択中の行（secondaryContainer）を上下に並べる。
     *
     * 上段が非選択・下段が選択中（チェック付き）。右にコントラスト比を書く。
     * 以前は選択中の方が明るく薄く、下段が背景に埋もれていた。
     */
    @Test
    fun theDeepThemeSelectionRows() {
        val themes = listOf(
            AppTheme.COLOR_BLUE to "ブルー",
            AppTheme.COLOR_RED to "レッド",
            AppTheme.COLOR_PURPLE to "パープル",
            AppTheme.COLOR_GREEN to "グリーン",
            AppTheme.COLOR_MONO to "モノクロ"
        )
        val panelW = 520
        val panelH = 300
        val gap = 16
        val sheet = Bitmap.createBitmap(
            panelW + gap * 2,
            (panelH + gap) * themes.size + gap,
            Bitmap.Config.ARGB_8888
        )
        val canvas = Canvas(sheet)
        canvas.drawColor(Color.rgb(24, 26, 30))
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 20f
        }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 18f }
        val check = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(90, 190, 120)
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }
        AppTheme.setMode(context, AppTheme.MODE_LIGHT)
        AppTheme.setDeep(context, true)
        themes.forEachIndexed { index, (color, name) ->
            AppTheme.setColor(context, color)
            val scheme = AppTheme.scheme(context, dark = false)
            val levels = AppTheme.surfaceLevels(scheme, dark = false, deep = true)
            val rowBg = levels[4]
            val selectedBg = scheme.secondaryContainer
            val top = gap + index * (panelH + gap)
            canvas.drawRect(
                gap.toFloat(), top.toFloat(),
                (gap + panelW).toFloat(), (top + panelH).toFloat(),
                Paint().apply { this.color = scheme.surface }
            )
            canvas.drawText(name, (gap + 20).toFloat(), (top + 34).toFloat(), label)
            // 非選択の行
            val rowRect = android.graphics.RectF(
                (gap + 20).toFloat(), (top + 60).toFloat(),
                (gap + panelW - 20).toFloat(), (top + 124).toFloat()
            )
            canvas.drawRoundRect(rowRect, 22f, 22f, Paint().apply { this.color = rowBg })
            text.color = scheme.onSurface
            canvas.drawText("非選択の行", rowRect.left + 20f, rowRect.centerY() + 7f, text)
            // 選択中の行
            val selRect = android.graphics.RectF(
                (gap + 20).toFloat(), (top + 140).toFloat(),
                (gap + panelW - 20).toFloat(), (top + 204).toFloat()
            )
            canvas.drawRoundRect(selRect, 22f, 22f, Paint().apply { this.color = selectedBg })
            text.color = scheme.onSecondaryContainer
            canvas.drawText("選択中の行（テーマ色）", selRect.left + 20f, selRect.centerY() + 7f, text)
            // チェック
            val cx = selRect.right - 34f
            val cy = selRect.centerY()
            canvas.drawLine(cx - 8f, cy, cx - 2f, cy + 7f, check)
            canvas.drawLine(cx - 2f, cy + 7f, cx + 9f, cy - 8f, check)
            // コントラスト比
            val ratio = TintInk.contrastRatio(scheme.onSecondaryContainer, selectedBg)
            text.color = Color.WHITE
            canvas.drawText(
                String.format("WCAG %.2f:1", ratio),
                (gap + 20).toFloat(), (top + 248).toFloat(), text
            )
            canvas.drawText(
                String.format("行の明るさ %.2f ／ 選択中 %.2f", AppTheme.luminance(rowBg), AppTheme.luminance(selectedBg)),
                (gap + 20).toFloat(), (top + 276).toFloat(), text
            )
        }
        write(sheet, "theme-deep-selection-light.png")
    }

    // ------------------------------------------------ 2. 歌詞カード --//

    @Test
    fun theDesignScreenWithTheIndependentLyricsCard() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        setUpPlaying(activity)
        AppTheme.setMode(activity, AppTheme.MODE_LIGHT)
        AppTheme.setColor(activity, AppTheme.COLOR_BLUE)
        WidgetPrefs.setShowLyrics(activity, true)
        WidgetPrefs.setM3Design(activity, M3Design.CLASSIC)
        // One UI（デザイン → 質感 → 表示 → 歌詞）
        renderScreen(
            activity,
            AppState(activity).also {
                it.selectTab(MainTab.DESIGN)
                it.chooseStyle(WidgetUpdater.Style.ONE_UI)
                it.setSize(3)
                it.expandedCards = setOf("text", "lyrics")
            },
            "ui-lyrics-card-oneui.png",
            2.2f
        )
        // Material 3（デザイン → 形 → 表示 → 歌詞）
        renderScreen(
            activity,
            AppState(activity).also {
                it.selectTab(MainTab.DESIGN)
                it.chooseStyle(WidgetUpdater.Style.M3)
                it.setSize(3)
                it.expandedCards = setOf("text", "lyrics")
            },
            "ui-lyrics-card-m3.png",
            2.2f
        )
        activity.finish()
    }

    // ------------------------------ 1. 全面ジャケットの設定（表示条件） --//

    /**
     * 「ジャケット全体を表示」OFF では「少し小さく表示する」を出さない。
     * ON のときだけ、その下に出す（ON / OFF の両方）。
     */
    @Test
    fun theFullCoverCardShowsTheShrinkOnlyWithFitAll() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        setUpPlaying(activity)
        AppTheme.setMode(activity, AppTheme.MODE_LIGHT)
        AppTheme.setColor(activity, AppTheme.COLOR_BLUE)
        WidgetPrefs.setM3Design(activity, M3Design.FULL_COVER)
        WidgetPrefs.setFullCoverTitle(activity, true)
        WidgetPrefs.setShowArtist(activity, true)
        val render: (String) -> Unit = { name ->
            renderScreen(
                activity,
                AppState(activity).also {
                    it.selectTab(MainTab.DESIGN)
                    it.chooseStyle(WidgetUpdater.Style.M3)
                    it.setSize(3)
                    it.expandedCards = setOf("m3design")
                },
                name,
                2.0f
            )
        }
        // 枠で切り抜く（全体表示 OFF）: 「少し小さく表示する」は出ない。
        WidgetPrefs.setFullCoverFitAll(activity, false)
        WidgetPrefs.setFullCoverShrink(activity, true)
        render("ui-fullcover-cropped-no-shrink-row.png")
        // ジャケット全体を表示 ON ／ 少し小さく OFF。
        WidgetPrefs.setFullCoverFitAll(activity, true)
        WidgetPrefs.setFullCoverShrink(activity, false)
        render("ui-fullcover-fitall-shrink-off.png")
        // ジャケット全体を表示 ON ／ 少し小さく ON。
        WidgetPrefs.setFullCoverShrink(activity, true)
        render("ui-fullcover-fitall-shrink-on.png")
        activity.finish()
    }

    /** ウィジェット側: 全体表示 ON のまま「少し小さく表示する」ON / OFF。 */
    @Test
    fun theFullCoverWidgetWithAndWithoutShrink() {
        val context = RuntimeEnvironment.getApplication()
        setUpPlaying(context)
        WidgetPrefs.setM3Design(context, M3Design.FULL_COVER)
        WidgetPrefs.setFullCoverTitle(context, true)
        WidgetPrefs.setShowArtist(context, true)
        WidgetPrefs.setFullCoverFitAll(context, true)
        WidgetPrefs.setM3ArtShape(context, WidgetShapes.SQUIRCLE)
        WidgetPrefs.setFullCoverShrink(context, false)
        render(context, "fullcover-fitall-shrink-off-2x2.png", WidgetUpdater.Style.M3, 3)
        WidgetPrefs.setFullCoverShrink(context, true)
        render(context, "fullcover-fitall-shrink-on-2x2.png", WidgetUpdater.Style.M3, 3)
    }

    // -------------------------------------------- 6 / 8. 設定画面 --//

    /** 「その他」の並び（使い方 → ラボ → 更新履歴 → プライバシー → リセット）。 */
    @Test
    fun theOtherScreenOrder() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        setUpPlaying(activity)
        AppTheme.setMode(activity, AppTheme.MODE_LIGHT)
        AppTheme.setColor(activity, AppTheme.COLOR_BLUE)
        renderSettings(
            activity,
            AppState(activity).also {
                it.selectTab(MainTab.SETTINGS)
                it.open(Route.MISC)
            },
            Route.MISC,
            "ui-other-order.png",
            1.35f
        )
        activity.finish()
    }

    /** 「更新履歴」が、いまの版（v3.3-beta7）の変更点を出す。 */
    @Test
    fun theUpdateHistoryShowsTheCurrentVersion() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        setUpPlaying(activity)
        AppTheme.setMode(activity, AppTheme.MODE_LIGHT)
        AppTheme.setColor(activity, AppTheme.COLOR_BLUE)
        renderSettings(
            activity,
            AppState(activity).also {
                it.selectTab(MainTab.SETTINGS)
                it.open(Route.MISC)
                it.open(Route.UPDATES)
            },
            Route.UPDATES,
            "ui-update-history.png",
            1.5f
        )
        activity.finish()
    }

    /** at Music の「聴いた曲を集計」が白いカード（下の「引き継ぎ」と同じ）。 */
    @Test
    fun theAtMusicDetailWithTheWhiteCollectCard() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        setUpPlaying(activity)
        AppTheme.setMode(activity, AppTheme.MODE_LIGHT)
        AppTheme.setColor(activity, AppTheme.COLOR_BLUE)
        WidgetPrefs.setAtMusicEnabled(activity, true)
        renderSettings(
            activity,
            AppState(activity).also {
                it.selectTab(MainTab.SETTINGS)
                it.open(Route.AT_MUSIC)
            },
            Route.AT_MUSIC,
            "ui-atmusic-white-collect-card.png",
            1.25f
        )
        activity.finish()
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
