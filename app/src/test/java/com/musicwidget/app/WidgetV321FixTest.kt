package com.musicwidget.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.roundToInt

/**
 * v3.2.1（追加修正）の仕様テスト。
 *
 *  1. One UI 2×2 の下部グラデーション
 *     - 開始位置は下半分（5割）。文字帯を自動で濃くしない
 *     - 「ジャケット」は単色を塗らず、ぼかし＆グラデーション
 *     - 設定の文字色（白 / 黒）を最優先
 *     - 「強さ」スライダー（0〜100%）。0% は幕もぼかしもなし（ジャケ写そのまま）
 *  2. ラボ「間奏を自動検知する」の3パターン（イントロ / 空行 / 行間）
 *  3. at Music の「4時間 35分」のベースライン
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WidgetV321FixTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        WidgetPrefs.reset(context)
        NowPlaying.reset()
    }

    @After
    fun tearDown() {
        WidgetPrefs.reset(context)
        NowPlaying.reset()
    }

    private fun source(path: String): String =
        File("src/main/java/com/musicwidget/app/$path").readText()

    private fun solid(size: Int, color: Int): Bitmap =
        Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    // ======================================= 1. 下部グラデーションの強さ ==//

    @Test
    fun theStrengthIsSavedRestoredAndReset() {
        assertEquals(70, WidgetPrefs.DEFAULT_STOCK_GRADIENT_STRENGTH)
        assertEquals(70, WidgetPrefs.stockGradientStrength(context))
        WidgetPrefs.setStockGradientStrength(context, 0)
        assertEquals(0, WidgetPrefs.stockGradientStrength(context))
        assertEquals(0f, WidgetPrefs.stockGradientFactor(context), 0.0001f)
        WidgetPrefs.setStockGradientStrength(context, 45)
        assertEquals(45, WidgetPrefs.stockGradientStrength(context))
        assertEquals(0.45f, WidgetPrefs.stockGradientFactor(context), 0.0001f)
        // 範囲外は 0..100 に丸める。
        WidgetPrefs.setStockGradientStrength(context, 250)
        assertEquals(100, WidgetPrefs.stockGradientStrength(context))
        WidgetPrefs.setStockGradientStrength(context, -5)
        assertEquals(0, WidgetPrefs.stockGradientStrength(context))
        // 完全初期化で初期値へ。
        WidgetPrefs.setStockGradientStrength(context, 20)
        WidgetPrefs.reset(context)
        assertEquals(70, WidgetPrefs.stockGradientStrength(context))
    }

    @Test
    fun theStrengthScalesTheVeilAndZeroTurnsItOff() {
        WidgetPrefs.setStockGradient(context, WidgetPrefs.STOCK_GRADIENT_BLACK)
        WidgetPrefs.setStockGradientStrength(context, 100)
        assertEquals(TintInk.DARK_VEIL_ALPHA, WidgetUpdater.stockVeil(context, null).alpha)
        WidgetPrefs.setStockGradientStrength(context, 50)
        assertEquals(
            (TintInk.DARK_VEIL_ALPHA * 50 / 100f).roundToInt(),
            WidgetUpdater.stockVeil(context, null).alpha
        )
        // 0% は幕もぼかしもなし。
        WidgetPrefs.setStockGradientStrength(context, 0)
        val off = WidgetUpdater.stockVeil(context, solid(24, Color.rgb(200, 200, 200)))
        assertFalse("0% なのに幕を描いている", off.on)
        assertEquals(0, off.alpha)
        assertFalse("0% なのに下半分をぼかしている", off.veilArt)
        // 0% の「ジャケット」も同じ（単色のティントを残さない）。
        WidgetPrefs.setStockGradient(context, WidgetPrefs.STOCK_GRADIENT_ALBUM)
        val albumOff = WidgetUpdater.stockVeil(context, solid(24, Color.rgb(200, 200, 200)))
        assertFalse(albumOff.on)
        assertEquals(0, albumOff.alpha)
    }

    @Test
    fun zeroStrengthLeavesTheJacketExactlyAsItIs() {
        val art = solid(64, Color.rgb(210, 90, 40))
        WidgetPrefs.setStockGradient(context, WidgetPrefs.STOCK_GRADIENT_BLACK)
        WidgetPrefs.setStockGradientStrength(context, 0)
        val veil = WidgetUpdater.stockVeil(context, art)
        val hero = WidgetBackground.stockHero(
            widthDp = 170f,
            heightDp = 165f,
            radiusDp = WidgetUpdater.TWO_ROW_RADIUS_DP,
            shape = OneUiShape.STANDARD,
            art = art,
            saturation = 1f,
            tint = veil.tint,
            tintAlpha = veil.alpha,
            veilArt = veil.veilArt
        )
        // 上でも下でも、ジャケ写の色そのまま（幕で沈んでいない）。
        for (fraction in listOf(0.2f, 0.5f, 0.75f, 0.95f)) {
            val pixel = hero.getPixel(hero.width / 2, (hero.height * fraction).toInt())
            assertEquals(
                "0% なのに $fraction の位置で幕がかかっている",
                Color.rgb(210, 90, 40),
                pixel
            )
        }
    }

    @Test
    fun zeroStrengthChoosesTheInkFromTheJacketUnlessItIsSet() {
        WidgetPrefs.setStockGradientStrength(context, 0)
        // 明るいジャケ写 → 濃い文字。暗いジャケ写 → 白文字。
        val bright = WidgetUpdater.stockVeil(context, solid(32, Color.rgb(240, 240, 240)))
        assertEquals(WidgetUpdater.STOCK_INK_DARK, bright.ink)
        assertFalse(bright.dark)
        val dark = WidgetUpdater.stockVeil(context, solid(32, Color.rgb(18, 18, 18)))
        assertEquals(TintInk.WHITE, dark.ink)
        assertTrue(dark.dark)

        // 設定の「白」「黒」は、ジャケ写より優先。
        WidgetPrefs.setTextInk(context, WidgetPrefs.INK_WHITE)
        assertEquals(TintInk.WHITE, WidgetUpdater.stockVeil(context, solid(32, Color.rgb(240, 240, 240))).ink)
        WidgetPrefs.setTextInk(context, WidgetPrefs.INK_BLACK)
        assertEquals(
            WidgetUpdater.STOCK_INK_DARK,
            WidgetUpdater.stockVeil(context, solid(32, Color.rgb(18, 18, 18))).ink
        )
    }

    @Test
    fun theTextColourSettingWinsOverTheAutomaticChoice() {
        // 白い幕に「白」を指定しても、指定どおり白にする（自動で黒にしない）。
        WidgetPrefs.setStockGradient(context, WidgetPrefs.STOCK_GRADIENT_WHITE)
        WidgetPrefs.setTextInk(context, WidgetPrefs.INK_WHITE)
        val forcedWhite = WidgetUpdater.stockVeil(context, null)
        assertEquals(TintInk.WHITE, forcedWhite.ink)
        assertTrue(forcedWhite.dark)

        // 黒い幕に「黒」を指定しても、指定どおり濃い色にする。
        WidgetPrefs.setStockGradient(context, WidgetPrefs.STOCK_GRADIENT_BLACK)
        WidgetPrefs.setTextInk(context, WidgetPrefs.INK_BLACK)
        val forcedDark = WidgetUpdater.stockVeil(context, null)
        assertEquals(WidgetUpdater.STOCK_INK_DARK, forcedDark.ink)
        assertFalse(forcedDark.dark)

        // 自動に戻すと、幕の明るさで選び直す。
        WidgetPrefs.setTextInk(context, WidgetPrefs.INK_AUTO)
        assertEquals(TintInk.WHITE, WidgetUpdater.stockVeil(context, null).ink)
    }

    @Test
    fun theAlbumModeMeltsTheBlurredJacketInsteadOfPaintingASolidTint() {
        val art = solid(48, Color.rgb(255, 200, 40))
        WidgetPrefs.setStockGradient(context, WidgetPrefs.STOCK_GRADIENT_ALBUM)
        val veil = WidgetUpdater.stockVeil(context, art)
        // 幕の色は、ジャケ写から取った単色ではなく、白か黒の薄い陰影。
        assertTrue(
            "単色の抽出色を塗っている（${ColorMath.hex(veil.tint)}）",
            veil.tint == 0x000000 || veil.tint == 0xFFFFFF
        )
        assertNotEquals(AlbumColors.stockTint(art) and 0xFFFFFF, veil.tint)
        // 下半分にぼかしたジャケ写を溶かす（＝ぼかしはいつも敷く）。
        assertTrue("ジャケットなのにぼかしを敷いていない", veil.veilArt)
        // 明るいジャケ写なので、白い陰影＋濃い文字。
        assertEquals(0xFFFFFF, veil.tint)
        assertEquals(WidgetUpdater.STOCK_INK_DARK, veil.ink)
        assertTrue(veil.on)
        // 強さは「ジャケット」用に薄め（ピークの 72%）を掛けた値。
        val albumPeak = (TintInk.LIGHT_VEIL_ALPHA * WidgetUpdater.ALBUM_SHADE).roundToInt()
        assertEquals(
            (albumPeak * WidgetPrefs.DEFAULT_STOCK_GRADIENT_STRENGTH / 100f).roundToInt(),
            veil.alpha
        )
    }

    @Test
    fun theBrightVeilKeepsTheJacketPatternOutOfTheText() {
        // 明るい幕（白・明るいカスタム）では、黒文字がにじまないようぼかしを敷かない。
        WidgetPrefs.setStockGradient(context, WidgetPrefs.STOCK_GRADIENT_WHITE)
        val white = WidgetUpdater.stockVeil(context, solid(24, Color.rgb(240, 240, 240)))
        assertFalse(white.veilArt)
        // 暗い幕では、ジャケ写の色を活かすため敷く。
        WidgetPrefs.setStockGradient(context, WidgetPrefs.STOCK_GRADIENT_BLACK)
        val black = WidgetUpdater.stockVeil(context, solid(24, Color.rgb(240, 240, 240)))
        assertTrue(black.veilArt)
    }

    @Test
    fun theGradientCardHasTheStrengthSliderAndTheOffLabel() {
        val main = source("MainScreen.kt")
        val card = main.substringAfter("private fun StockGradientCard(")
            .substringBefore("private fun GradientSwatch(")
        assertTrue("強さスライダーがカードに無い", card.contains("LabeledSlider("))
        assertTrue(card.contains("R.string.stock_gradient_strength_label"))
        assertTrue(card.contains("WidgetPrefs.STOCK_GRADIENT_STRENGTH_RANGE"))
        assertTrue(card.contains("stockGradientStrengthText(strength)"))
        // 0% は「オフ（0%）」と出す。
        // v4.0-beta1.0: 多言語化に伴い、端末ロケールの訳（日本語以外）も認める。
        val offLabel = context.getString(R.string.stock_gradient_strength_off, 0)
        assertTrue(offLabel == "オフ（0%）" || offLabel == "Off (0%)")
        assertEquals("45%", context.getString(R.string.alpha_value_format, 45))
        // 設定は AppState 経由で保存する（プレビューもウィジェットも同じ値）。
        val state = source("AppState.kt")
        assertTrue(state.contains("fun setStockGradientStrength(percent: Int)"))
        assertTrue(state.contains("WidgetPrefs.setStockGradientStrength(activity, percent)"))
        // v3.2.2: 「自動」を先頭に足して5つ（「なし」の項目は増やさない）。
        assertEquals(5, WidgetPrefs.STOCK_GRADIENTS.size)
        assertEquals(WidgetPrefs.STOCK_GRADIENT_AUTO, WidgetPrefs.STOCK_GRADIENTS.first())
        assertFalse(WidgetPrefs.STOCK_GRADIENTS.contains("none"))
    }

    // ============================ 2. 間奏の自動検知（3パターン） ==//

    @Test
    fun theThreeInterludePatternsWork() {
        // 1. イントロ: 1行目が2秒以上先。
        val intro = Lrc.parse("[00:00.00]\n[00:05.00]歌い出し\n[00:09.00]続き")
        assertEquals(Lrc.INTERLUDE_DOTS, Lrc.window(intro, 3_000L, 3, interlude = true)!!.current)
        assertEquals("歌い出し", Lrc.window(intro, 5_000L, 3, interlude = true)!!.current)

        // 2. 空行: 時刻タグだけの行は、それ自体が間奏。
        val blank = Lrc.parse("[00:00.00]A\n[00:04.00]\n[00:06.00]B")
        val onBlank = Lrc.window(blank, 4_500L, 3, interlude = true)!!
        assertEquals(Lrc.INTERLUDE_DOTS, onBlank.current)
        assertEquals("A", onBlank.prev)
        assertEquals("B", onBlank.next)

        // 3. 行間: 8秒以上あく（余韻の猶予のあと）。
        val gap = Lrc.parse("[00:00.00]A\n[00:09.00]B")
        assertEquals("A", Lrc.window(gap, 5_999L, 3, interlude = true)!!.current)
        assertEquals(Lrc.INTERLUDE_DOTS, Lrc.window(gap, 6_000L, 3, interlude = true)!!.current)
    }

    @Test
    fun consecutiveBlankLinesAreOneInterlude() {
        val lines = Lrc.parse("[00:00.00]A\n[00:03.00]\n[00:04.00]\n[00:05.00]\n[00:07.00]B")
        for (position in listOf(3_000L, 4_000L, 5_500L, 6_999L)) {
            val window = Lrc.window(lines, position, 3, interlude = true)!!
            assertEquals("$position で間奏になっていない", Lrc.INTERLUDE_DOTS, window.current)
            assertEquals("A", window.prev)
            assertEquals("B", window.next)
        }
        // 歌詞に戻る。
        assertEquals("B", Lrc.window(lines, 7_000L, 3, interlude = true)!!.current)
    }

    @Test
    fun aBlankLineBeforeTheFirstLyricIsNotABlankInterlude() {
        // 曲頭の空行は前奏の判定に任せる（2秒未満なら1行目を「これから」出す）。
        val lines = Lrc.parse("[00:00.50]\n[00:01.00]最初の歌詞\n[00:05.00]次")
        val window = Lrc.window(lines, 800L, 3, interlude = true)!!
        assertEquals("最初の歌詞", window.current)
        assertEquals("次", window.next)
    }

    @Test
    fun theGapSwitchesBeforeTheNextLyricWhenTheGapIsShort() {
        // 8秒の行間: 余韻は 6秒ではなく「次の歌詞の 2.5秒前」（5.5秒）まで。
        val gap = Lrc.parse("[00:00.00]A\n[00:08.00]B")
        assertEquals(5_500L, Lrc.gapHoldMs(0L, 8_000L))
        assertEquals("A", Lrc.window(gap, 5_499L, 3, interlude = true)!!.current)
        assertEquals(Lrc.INTERLUDE_DOTS, Lrc.window(gap, 5_500L, 3, interlude = true)!!.current)
        // 20秒あく行間なら、6秒（上限）で切り替える。
        assertEquals(6_000L, Lrc.gapHoldMs(0L, 20_000L))
        val long = Lrc.parse("[00:00.00]A\n[00:20.00]B")
        assertEquals("A", Lrc.window(long, 5_999L, 3, interlude = true)!!.current)
        assertEquals(Lrc.INTERLUDE_DOTS, Lrc.window(long, 6_000L, 3, interlude = true)!!.current)
    }

    @Test
    fun theInterludeIsOffByDefaultForTheNewPatterns() {
        val blank = Lrc.parse("[00:00.00]A\n[00:04.00]\n[00:06.00]B")
        assertEquals("A", Lrc.window(blank, 4_500L, 3, interlude = false)!!.current)
        val intro = Lrc.parse("[00:05.00]歌い出し\n[00:09.00]続き")
        assertEquals("歌い出し", Lrc.window(intro, 3_000L, 3, interlude = false)!!.current)
    }

    // ============================== 3. at Music のベースライン ==//

    @Test
    fun theAtMusicDurationIsAlignedByBaseline() {
        val screen = source("MusicNowScreen.kt")
        val hero = screen.substringAfter("val parts = durationParts(snapshot.totalSeconds)")
            .substringBefore("TrendGraph(")
        // 数字と単位の4つが、すべて行のベースラインで揃う。
        assertEquals(
            "数字と単位のベースラインが揃っていない",
            4,
            Regex("alignByBaseline\\(\\)").findAll(hero).count()
        )
        // 底辺を padding で持ち上げる旧実装は残っていない。
        assertFalse("padding で底辺をずらしている", hero.contains("bottom = 10.dp"))
        assertFalse(hero.contains("bottom = 6.dp"))
    }
}
