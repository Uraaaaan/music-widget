package com.musicwidget.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.session.PlaybackState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.roundToInt

/**
 * v3.2.1 の仕様テスト。
 *
 *  1. 設定 > その他 > ラボ「間奏を自動検知する」（既定 OFF。長い前奏・長い間で「・・・」）
 *  2. カスタムカラーの HSV / RGB（色グラデーションのバー。保存値は従来の RGB と互換）
 *  3. 起動時にデザインのアコーディオンが開きっぱなしにならない
 *  4. One UI 2×2 の下部グラデーション（白 / 黒 / ジャケット / カスタム）と文字色の自動切替
 *  5. 明るい背景の黒文字がにじむ問題の修正
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WidgetV321Test {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        WidgetPrefs.reset(context)
    }

    @After
    fun tearDown() {
        NowPlaying.reset()
        LyricsRepository.resetForTest()
        WidgetPrefs.reset(context)
    }

    private fun source(path: String): String =
        File("src/main/java/com/musicwidget/app/$path").readText()

    private fun layout(name: String): String =
        File("src/main/res/layout/$name").readText()

    private fun activity(): MainActivity =
        Robolectric.buildActivity(MainActivity::class.java).setup().get()

    // ------------------------------------------- 1. 間奏の自動検知 --//

    @Test
    fun theInterludeThresholdsAreTheAgreedOnes() {
        // v3.2.1（ChargeClock 方式）: イントロ 2秒・行間 8秒・余韻 最大6秒、
        // ただし次の歌詞の 2.5秒前までには切り替える。
        assertEquals(2_000L, Lrc.INTERLUDE_INTRO_MS)
        assertEquals(8_000L, Lrc.INTERLUDE_GAP_MS)
        assertEquals(6_000L, Lrc.INTERLUDE_HOLD_MS)
        assertEquals(2_500L, Lrc.INTERLUDE_SWITCH_BEFORE_NEXT_MS)
        assertEquals("・・・", Lrc.INTERLUDE_DOTS)
    }

    @Test
    fun aLongIntroShowsTheDotsOnlyWhenTheLabSwitchIsOn() {
        val longIntro = Lrc.parse("[00:14.00]歌い出し\n[00:24.00]続きの行")
        // OFF（従来）は、最初の行を「これから」として現在行に出す。
        assertEquals("歌い出し", Lrc.window(longIntro, 5_000L)!!.current)
        // ON は長い前奏を間奏とみなし、現在行に「・・・」、次に歌い出しを出す。
        val window = Lrc.window(longIntro, 5_000L, 3, interlude = true)!!
        assertEquals(Lrc.INTERLUDE_DOTS, window.current)
        assertEquals("", window.prev)
        assertEquals("歌い出し", window.next)

        // 2秒未満の前奏は間奏とみなさない。
        val shortIntro = Lrc.parse("[00:01.50]歌い出し\n[00:18.00]続きの行")
        assertEquals("歌い出し", Lrc.window(shortIntro, 1_000L, 3, interlude = true)!!.current)
    }

    @Test
    fun aLongGapBecomesAnInterludeOnlyAfterSixSeconds() {
        val gap = Lrc.parse("[00:00.00]一行目\n[00:20.00]二行目")
        // 8秒未満の間は間奏にしない。
        val shortGap = Lrc.parse("[00:00.00]一行目\n[00:07.00]二行目")
        assertEquals("一行目", Lrc.window(shortGap, 3_000L, 3, interlude = true)!!.current)
        // 行が出て6秒までは歌詞のまま（歌の途中で不自然に消えない）。
        assertEquals("一行目", Lrc.window(gap, 5_900L, 3, interlude = true)!!.current)
        // 6秒を過ぎたら「・・・」。前は直前の歌詞、次は次の歌詞。
        val window = Lrc.window(gap, 6_000L, 3, interlude = true)!!
        assertEquals(Lrc.INTERLUDE_DOTS, window.current)
        assertEquals("一行目", window.prev)
        assertEquals("二行目", window.next)
        // OFF なら従来どおり、その行を出し続ける（isInterlude は生の判定）。
        assertEquals("一行目", Lrc.window(gap, 10_000L)!!.current)
        assertTrue(Lrc.isInterlude(gap, 0, 10_000L))
    }

    @Test
    fun oneRowSizesShowOnlyTheDots() {
        val gap = Lrc.parse("[00:00.00]一行目\n[00:20.00]二行目")
        val window = Lrc.window(gap, 10_000L, shown = 1, interlude = true)!!
        assertEquals(Lrc.INTERLUDE_DOTS, window.current)
        assertEquals("", window.prev)
        assertEquals("", window.next)
    }

    @Test
    fun interludeDetectionIsAlwaysOn() {
        // v3.3-beta2: 間奏検知は標準機能（常時有効）。
        // v4.0-beta0.0: 旧ラボスイッチの保存値と読み書き（interludeDetection /
        // setInterludeDetection）は削除した。ウィジェットの表示は常に interlude = true。
        val lyrics = source("Lyrics.kt")
        assertFalse(
            "旧 interludeDetection が残っている",
            lyrics.contains("WidgetPrefs.interludeDetection")
        )
        assertTrue(
            "currentWindow が間奏検知を有効にしていない",
            lyrics.substringAfter("fun currentWindow(context: Context, shown: Int = 3)")
                .contains("interlude = true")
        )
        // 間奏に入った瞬間も「行が変わった」とみなして塗り直す。
        val key = lyrics.substringAfter("fun lineKey(context: Context)").substringBefore("fun currentWindow")
        assertTrue("間奏でウィジェットが塗り直されない", key.contains("Lrc.isInterlude"))
    }

    @Test
    fun theLabScreenIsUnderMiscAndHasTheBetaCard() {
        val settings = source("SettingsScreens.kt")
        val misc = settings.substringAfter("private fun MiscDetail(")
            .substringBefore("private fun PrivacyDetail(")
        assertTrue("その他にラボが無い", misc.contains("Route.LAB"))
        val lab = settings.substringAfter("private fun LabDetail(")
            .substringBefore("private fun PrepareDetail(")
        // v3.3-beta2: 間奏のスイッチは標準化で廃止し、ベータ版は独立カード。
        assertFalse("間奏のスイッチが残っている", lab.contains("lab_interlude_label"))
        assertFalse("間奏の設定を保存している", lab.contains("state.setInterludeDetection"))
        assertTrue("ベータ版のカードが無い", lab.contains("ToggleSheetItem("))
        assertTrue("ベータ版の設定を保存していない", lab.contains("state.setBetaChannel"))
        // v3.3-beta7: 外部設定は標準機能になったので、ラボから専用画面への導線は無い。
        assertFalse("外部設定の行が残っている", lab.contains("Route.REMOTE_CONFIG"))
        // 設定 > その他 > ラボ の行き先が用意されている。
        assertTrue(source("AppState.kt").contains("LAB(2)"))
    }

    // ------------------------------------------- 2. HSV / RGB のピッカー --//

    @Test
    fun hsvConvertsThePrimaryColours() {
        assertEquals(0xFFFF0000.toInt(), ColorMath.hsvToArgb(Hsv(0f, 1f, 1f)))
        assertEquals(0xFF00FF00.toInt(), ColorMath.hsvToArgb(Hsv(120f, 1f, 1f)))
        assertEquals(0xFF0000FF.toInt(), ColorMath.hsvToArgb(Hsv(240f, 1f, 1f)))
        assertEquals(0xFF000000.toInt(), ColorMath.hsvToArgb(Hsv(0f, 1f, 0f)))
        assertEquals(0xFFFFFFFF.toInt(), ColorMath.hsvToArgb(Hsv(0f, 0f, 1f)))
        // 360° は 0° と同じ。
        assertEquals(0xFFFF0000.toInt(), ColorMath.hsvToArgb(Hsv(360f, 1f, 1f)))
    }

    @Test
    fun hsvAndRgbRoundTrip() {
        for (argb in listOf(
            0xFF0A7CFF.toInt(),
            0xFFB3B3B3.toInt(),
            0xFF7C4DFF.toInt(),
            0xFF12B76A.toInt(),
            0xFF1B1B1F.toInt()
        )) {
            val back = ColorMath.hsvToArgb(ColorMath.argbToHsv(argb))
            assertEquals("R", ColorMath.red(argb), ColorMath.red(back))
            assertEquals("G", ColorMath.green(argb), ColorMath.green(back))
            assertEquals("B", ColorMath.blue(argb), ColorMath.blue(back))
        }
    }

    @Test
    fun theHexTextMatchesTheRgbValues() {
        assertEquals("#0A7CFF", ColorMath.hex(0xFF0A7CFF.toInt()))
        assertEquals("#000000", ColorMath.hex(ColorMath.argb(0, 0, 0)))
        assertEquals("#FFFFFF", ColorMath.hex(ColorMath.argb(300, 300, 300)))
    }

    @Test
    fun theRgbBarsShowTheColourThatChannelWouldProduce() {
        // v3.2.2: 本人の実機動画を受けて、バーは各チャンネルだけの単色
        // （黒 → 純赤 / 純緑 / 純青）に変えた。ほかの2色は混ぜない。
        val current = ColorMath.argb(0x10, 0x20, 0x30)
        assertEquals(
            listOf(0xFF000000.toInt(), 0xFFFF0000.toInt()),
            ColorMath.channelStops(ColorMath.CHANNEL_RED, current)
        )
        assertEquals(
            listOf(0xFF000000.toInt(), 0xFF00FF00.toInt()),
            ColorMath.channelStops(ColorMath.CHANNEL_GREEN, current)
        )
        assertEquals(
            listOf(0xFF000000.toInt(), 0xFF0000FF.toInt()),
            ColorMath.channelStops(ColorMath.CHANNEL_BLUE, current)
        )
    }

    @Test
    fun theHsvBarsFollowTheCurrentColour() {
        val hue = ColorMath.hueStops()
        assertEquals(7, hue.size)
        assertEquals(hue.first(), hue.last())
        assertEquals(0xFFFF0000.toInt(), hue.first())

        val hsv = Hsv(200f, 0.5f, 0.8f)
        val saturation = ColorMath.saturationStops(hsv)
        // 彩度 0 は灰色、彩度 1 は同じ色相の鮮やかな色。
        assertEquals(ColorMath.argb(204, 204, 204), saturation[0])
        assertEquals(ColorMath.hsvToArgb(Hsv(200f, 1f, 0.8f)), saturation[1])

        val value = ColorMath.valueStops(hsv)
        assertEquals(0xFF000000.toInt(), value[0])
        assertEquals(ColorMath.hsvToArgb(Hsv(200f, 0.5f, 1f)), value[1])
    }

    @Test
    fun thePickerIsSharedByTheThemeAndTheGradient() {
        val settings = source("SettingsScreens.kt")
        val main = source("MainScreen.kt")
        // アプリテーマのカスタムは、共通のピッカーを使う。
        val theme = settings.substringAfter("private fun ThemeDetail(")
            .substringBefore("// ------------------------------------------------- v3.2.1 カスタムカラー")
        assertTrue("テーマが共通のピッカーを使っていない", theme.contains("CustomColorPicker("))
        // 2×2 のカスタムも同じピッカー。
        val card = main.substringAfter("private fun StockGradientCard(")
            .substringBefore("/** 幕の色の小さな見本")
        assertTrue("グラデのカスタムが共通のピッカーを使っていない", card.contains("CustomColorPicker("))
        // 切り替えと色グラデーションのバー。
        assertTrue(settings.contains("ColorModeSwitch("))
        assertTrue(settings.contains("GradientSlider("))
        assertTrue(settings.contains("ColorMath.channelStops("))
        assertTrue(settings.contains("ColorMath.hueStops()"))
    }

    // --------------------------------- 3. 起動時にデザインを開かない --//

    @Test
    fun theDesignAccordionsStartClosed() {
        val state = AppState(activity())
        assertTrue(
            "起動時に開いているカードがある: ${state.expandedCards}",
            state.expandedCards.isEmpty()
        )
        state.expandedCards = setOf("design", "text")
        state.fullReset()
        assertTrue(
            "完全初期化で閉じていない: ${state.expandedCards}",
            state.expandedCards.isEmpty()
        )
    }

    @Test
    fun theLaunchStateNoLongerOpensTheDesignCard() {
        val state = source("AppState.kt")
        assertFalse(
            "起動時の初期値が setOf(\"design\") のまま",
            state.contains("mutableStateOf(setOf(\"design\"))")
        )
        assertTrue(state.contains("var expandedCards by mutableStateOf(emptySet<String>())"))
        val full = state.substringAfter("fun fullReset()").substringBefore("route = Route.MAIN")
        assertTrue("完全初期化で開いたままになる", full.contains("expandedCards = emptySet()"))
    }

    // ------------------------- 4. One UI 2×2 の下部グラデーション --//

    @Test
    fun theGradientDefaultsToTheOldLookAndComesBackWithTheReset() {
        // 未設定（初期値）は従来の見た目＝黒い幕・白文字（自動の文字色）。
        assertEquals(WidgetPrefs.STOCK_GRADIENT_BLACK, WidgetPrefs.effectiveStockGradient(context))
        // ガラスが明るく「従来は白い幕」だった端末は、白い幕から始める。
        assertEquals(
            WidgetPrefs.STOCK_GRADIENT_WHITE,
            WidgetPrefs.effectiveStockGradient(context, legacyDark = false)
        )
        // 文字色を「黒」にしていた人は、白い幕が従来の見た目（本番の判定と同じ）。
        WidgetPrefs.setTextInk(context, WidgetPrefs.INK_BLACK)
        assertEquals(WidgetPrefs.STOCK_GRADIENT_WHITE, WidgetUpdater.stockVeil(context, null).mode)
        WidgetPrefs.setTextInk(context, WidgetPrefs.INK_AUTO)
        WidgetPrefs.setStockGradient(context, WidgetPrefs.STOCK_GRADIENT_BLACK)
        // 選んだ値は保存され、リセットで未設定（＝従来）へ戻る。
        WidgetPrefs.setStockGradient(context, WidgetPrefs.STOCK_GRADIENT_ALBUM)
        assertEquals(WidgetPrefs.STOCK_GRADIENT_ALBUM, WidgetPrefs.effectiveStockGradient(context))
        WidgetPrefs.setStockGradient(context, "not-a-mode")
        assertEquals(WidgetPrefs.STOCK_GRADIENT_ALBUM, WidgetPrefs.effectiveStockGradient(context))
        WidgetPrefs.reset(context)
        assertEquals(WidgetPrefs.STOCK_GRADIENT_BLACK, WidgetPrefs.effectiveStockGradient(context))
    }

    @Test
    fun aWhiteVeilUsesDarkInkAndAFullerVeil() {
        WidgetPrefs.setStockGradient(context, WidgetPrefs.STOCK_GRADIENT_WHITE)
        val veil = WidgetUpdater.stockVeil(context, null)
        assertEquals(0xFFFFFF, veil.tint)
        assertEquals(WidgetUpdater.STOCK_INK_DARK, veil.ink)
        // v3.2.1: 濃さは「強さ」（既定 70%）を掛けた値。
        assertEquals(
            (TintInk.LIGHT_VEIL_ALPHA * WidgetPrefs.DEFAULT_STOCK_GRADIENT_STRENGTH / 100f)
                .roundToInt(),
            veil.alpha
        )
        assertFalse("明るい幕なのに白文字", veil.dark)
        assertEquals(WidgetPrefs.STOCK_GRADIENT_WHITE, veil.mode)
    }

    @Test
    fun aBlackVeilKeepsWhiteInk() {
        WidgetPrefs.setStockGradient(context, WidgetPrefs.STOCK_GRADIENT_BLACK)
        val veil = WidgetUpdater.stockVeil(context, null)
        assertEquals(0x000000, veil.tint)
        assertEquals(0xFFFFFFFF.toInt(), veil.ink)
        assertEquals(
            (TintInk.DARK_VEIL_ALPHA * WidgetPrefs.DEFAULT_STOCK_GRADIENT_STRENGTH / 100f)
                .roundToInt(),
            veil.alpha
        )
        assertTrue(veil.dark)
    }

    @Test
    fun aBrightCustomColourSwitchesTheTextToDark() {
        WidgetPrefs.setStockGradientColor(context, ColorMath.argb(0xFF, 0xE0, 0x66))
        WidgetPrefs.setStockGradient(context, WidgetPrefs.STOCK_GRADIENT_CUSTOM)
        val veil = WidgetUpdater.stockVeil(context, null)
        assertEquals(0xFFE066, veil.tint)
        assertEquals("明るい色なのに白文字", WidgetUpdater.STOCK_INK_DARK, veil.ink)
        assertFalse(veil.dark)
        assertEquals(
            (TintInk.LIGHT_VEIL_ALPHA * WidgetPrefs.DEFAULT_STOCK_GRADIENT_STRENGTH / 100f)
                .roundToInt(),
            veil.alpha
        )

        // 暗い色なら白文字。
        WidgetPrefs.setStockGradientColor(context, ColorMath.argb(0x20, 0x10, 0x30))
        val darkVeil = WidgetUpdater.stockVeil(context, null)
        assertEquals(0xFFFFFFFF.toInt(), darkVeil.ink)
        assertTrue(darkVeil.dark)
    }

    @Test
    fun theAlbumTintIsDarkButNotBlack() {
        val art = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(255, 200, 40))
        }
        val tint = AlbumColors.stockTint(art)
        val luminance = TintInk.luminance(tint)
        assertTrue("暗すぎる: $luminance", luminance >= 0.04f)
        assertTrue("明るすぎる: $luminance", luminance <= 0.22f)
        assertFalse("白文字が読めない明るさ", TintInk.isLight(tint))
        // 色相はジャケ写の黄色のまま（緑や赤に飛ばない）。
        assertTrue(
            "ジャケ写の色相から離れている",
            kotlin.math.abs(ColorMath.argbToHsv(tint).hue - 45f) < 25f
        )
        // ジャケ写が無いときも、暗い色にフォールバックする。
        assertFalse(TintInk.isLight(AlbumColors.stockTint(null)))
    }

    @Test
    fun theGradientCardIsOnlyOnTheStockTwoByTwo() {
        val main = source("MainScreen.kt")
        // v3.3-beta2: 独立したカードをやめ、One UI のデザインカード内のセクションにした。
        val designCard = main.substringAfter("private fun OneUiDesignCard(")
            .substringBefore("/**\n * v3.2-bate9: One UI の「ガラス・ぼかし」カード")
        assertTrue("One UI のデザインカードにグラデの設定が無い", designCard.contains("StockGradientControls("))
        assertTrue("2×2 だけで出していない", designCard.contains("state.sizeIndex == TWO_BY_TWO_INDEX"))
        // 独立したカードは残っていない（Material 3 側にも無い）。
        assertFalse("旧カードが残っている", main.contains("StockGradientCard("))
        // v3.2.2: 「自動」を加えた5つの選択肢。
        for (res in listOf(
            "stock_gradient_auto",
            "stock_gradient_white",
            "stock_gradient_black",
            "stock_gradient_album",
            "stock_gradient_custom"
        )) {
            assertTrue("$res が無い", main.contains(res))
        }
        // デザインタブの並び（1×2, 1×3, 1×4, 2×2, …）で 2×2 は 4 番目。
        assertEquals(3, TWO_BY_TWO_INDEX)
    }

    @Test
    fun theSurfacesUseTheOnePlaceThatDecidesTheVeil() {
        // 本番もプレビューも、幕の色・文字色は stockVeil 1か所。
        val updater = source("WidgetUpdater.kt")
        assertTrue(updater.contains("internal fun stockVeil("))
        assertTrue(updater.contains("val veil = stockVeil(context, art)"))
        // v3.2.1: ぼかしを敷くかは、幕を決めたのと同じ判定（veil.veilArt）。
        assertTrue(updater.contains("veilArt = veil.veilArt"))
        assertFalse("自動の吊り上げ（textAlpha）が残っている", updater.contains("veil.textAlpha"))
        val preview = source("WidgetPreviewView.kt")
        assertTrue(preview.contains("WidgetUpdater.stockVeil(context, i.art)"))
        assertTrue(preview.contains("veilArt = veil.veilArt"))
    }

    // --------------------- 5. 明るい背景の黒文字を、にじませない --//

    @Test
    fun theStockLayoutNoLongerCarriesDarkTextShadows() {
        val xml = layout("widget_2x2_stock.xml")
        assertFalse("黒文字に暗い影が残っている", xml.contains("android:shadow"))
        assertTrue(xml.contains("@+id/widget_lyric_now"))
        // 曲名・歌詞・操作列はそのまま（構造は変えない）。
        assertTrue(xml.contains("@+id/widget_title_halo"))
        assertTrue(xml.contains("android:gravity=\"bottom\""))
    }

    @Test
    fun darkInkIsNearlyOpaqueAndWhiteInkIsBarelySoftened() {
        val darkArtist = WidgetUpdater.artistInk(WidgetUpdater.STOCK_INK_DARK)
        assertEquals(0xF0, (darkArtist ushr 24) and 0xFF)
        val whiteArtist = WidgetUpdater.artistInk(0xFFFFFFFF.toInt())
        assertEquals(0xCC, (whiteArtist ushr 24) and 0xFF)

        val darkLyric = WidgetUpdater.secondaryLyricInk(WidgetUpdater.STOCK_INK_DARK)
        assertEquals(0xC4, (darkLyric ushr 24) and 0xFF)
        val whiteLyric = WidgetUpdater.secondaryLyricInk(0xFFFFFFFF.toInt())
        assertEquals(0xA6, (whiteLyric ushr 24) and 0xFF)
        // 現在行は不透明のまま。
        val bind = source("WidgetUpdater.kt").substringAfter("private fun bindLyrics(")
            .substringBefore("private fun lyricSizes")
        assertTrue(bind.contains("(0xFF shl 24)"))
        assertTrue(bind.contains("secondaryLyricInk(ink)"))
    }

    @Test
    fun aBrightVeilWashesThePatternOutOnlyWhereItIsDense() {
        // v3.2.1: 幕は下半分から。5割ではまだジャケ写が見え、下端では
        // 幕で白く（黒い幕なら暗く）なる。
        val art = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(30, 30, 30))
        }
        fun hero(tint: Int, alpha: Int) = WidgetBackground.stockHero(
            widthDp = 170f,
            heightDp = 165f,
            radiusDp = WidgetUpdater.TWO_ROW_RADIUS_DP,
            shape = OneUiShape.STANDARD,
            art = art,
            saturation = 1f,
            tint = tint,
            tintAlpha = alpha,
            veilArt = false
        )
        val white = hero(0xFFFFFF, TintInk.LIGHT_VEIL_ALPHA)
        val x = white.width / 2
        // v3.3-beta1: 幕は 0.34 から。曲名より上はジャケ写のまま、曲名の位置
        // （0.5 前後）ではもう少し明るくなり、下端はしっかり白くなる。
        val atTop = Color.red(white.getPixel(x, (white.height * 0.30f).toInt()))
        val atHalf = Color.red(white.getPixel(x, (white.height * 0.52f).toInt()))
        val atBottom = Color.red(white.getPixel(x, (white.height * 0.97f).toInt()))
        assertEquals("曲名より上に幕がかかっている", 30, atTop)
        assertTrue("曲名の位置で幕がかかっていない（$atHalf）", atHalf > 60)
        assertTrue("下端が白くなっていない（$atBottom）", atBottom > 200)

        // 黒い幕は下ほど暗い。
        val dark = hero(0x000000, TintInk.DARK_VEIL_ALPHA)
        val bottom = dark.getPixel(x, (dark.height * 0.97f).toInt())
        assertTrue("黒い幕が暗くなっていない", Color.red(bottom) < 40)
        val top = dark.getPixel(x, (dark.height * 0.30f).toInt())
        assertEquals("上半分に幕がかかっている", 30, Color.red(top))
    }

    // ------------------- 1. 間奏の自動検知（v3.2.1 レビュー修正） --//

    @Test
    fun anIntroWithoutBlankLinesIsDetected() {
        val lines = Lrc.parse("[00:12.00]歌い出し\n[00:20.00]続き")
        assertTrue(Lrc.isIntroInterlude(lines, 5_000L))
        val window = Lrc.window(lines, 5_000L, 3, interlude = true)!!
        assertEquals(Lrc.INTERLUDE_DOTS, window.current)
        assertEquals("", window.prev)
        assertEquals("歌い出し", window.next)
    }

    @Test
    fun anIntroWithTimestampedBlankLinesIsStillDetected() {
        // 途中に時刻タグ付きの空行があっても、前奏の判定は最初の「歌詞」で見る。
        val lines = Lrc.parse("[00:01.00]\n[00:04.00]\n[00:15.00]歌い出し\n[00:25.00]続き")
        // 5秒時点の index は空行（1）。それでも前奏として「・・・」を出す。
        assertEquals(1, Lrc.indexAt(lines, 5_000L))
        assertTrue(Lrc.isIntroInterlude(lines, 5_000L))
        val window = Lrc.window(lines, 5_000L, 3, interlude = true)!!
        assertEquals(Lrc.INTERLUDE_DOTS, window.current)
        assertEquals("", window.prev)
        assertEquals("歌い出し", window.next)
    }

    @Test
    fun aLongGapWithoutBlankLinesBecomesAnInterlude() {
        val lines = Lrc.parse("[00:00.00]一行目\n[00:20.00]二行目")
        val window = Lrc.window(lines, 10_000L, 3, interlude = true)!!
        assertEquals("一行目", window.prev)
        assertEquals(Lrc.INTERLUDE_DOTS, window.current)
        assertEquals("二行目", window.next)
    }

    @Test
    fun aLongGapWithOneTimestampedBlankLineBecomesAnInterlude() {
        val lines = Lrc.parse("[00:00.00]一行目\n[00:03.00]\n[00:20.00]二行目")
        // 10秒時点の index は空行（1）。前後の「歌詞」の開始時刻だけで判定する。
        assertEquals(1, Lrc.indexAt(lines, 10_000L))
        val window = Lrc.window(lines, 10_000L, 3, interlude = true)!!
        assertEquals("一行目", window.prev)
        assertEquals(Lrc.INTERLUDE_DOTS, window.current)
        assertEquals("二行目", window.next)
    }

    @Test
    fun aLongGapWithSeveralTimestampedBlankLinesBecomesAnInterlude() {
        val lines = Lrc.parse(
            "[00:00.00]一行目\n[00:03.00]\n[00:05.00]\n[00:07.00]\n[00:20.00]二行目"
        )
        val window = Lrc.window(lines, 10_000L, 3, interlude = true)!!
        assertEquals("一行目", window.prev)
        assertEquals(Lrc.INTERLUDE_DOTS, window.current)
        assertEquals("二行目", window.next)
    }

    @Test
    fun aGapWithNoFollowingLyricIsNotAGapInterlude() {
        val lines = Lrc.parse("[00:00.00]一行目\n[00:03.00]")
        // 次が無いので「行間の間奏」にはならない。
        assertFalse(Lrc.isGapInterlude(lines, 1, 10_000L))
        // ただし時刻タグ付きの空行なので、間奏ONでは「・・・」（空行そのものが印）。
        assertEquals(Lrc.INTERLUDE_DOTS, Lrc.window(lines, 10_000L, 3, interlude = true)!!.current)
        // OFF なら直前の歌詞を残す。
        assertEquals("一行目", Lrc.window(lines, 10_000L, 3, interlude = false)!!.current)
    }

    @Test
    fun theIntroBoundaryIsTwoSeconds() {
        // v3.2.1（ChargeClock 方式）: 1行目の歌詞が2秒以上先なら、そこまでを
        // イントロとして「・・・」を出す。
        assertEquals(2_000L, Lrc.INTERLUDE_INTRO_MS)
        val atTwo = Lrc.parse("[00:02.00]歌い出し")
        assertTrue(Lrc.isIntroInterlude(atTwo, 1_999L))
        assertFalse(Lrc.isIntroInterlude(atTwo, 2_000L))
        val underTwo = Lrc.parse("[00:01.99]歌い出し")
        assertFalse(Lrc.isIntroInterlude(underTwo, 1_000L))
        // 2秒ちょうどからは「・・・」、歌い出しで歌詞に戻る。
        assertEquals(Lrc.INTERLUDE_DOTS, Lrc.window(atTwo, 1_000L, 3, interlude = true)!!.current)
        assertEquals("歌い出し", Lrc.window(atTwo, 2_000L, 3, interlude = true)!!.current)
        assertEquals(
            "歌い出し",
            Lrc.window(underTwo, 1_000L, 3, interlude = true)!!.current
        )
    }

    @Test
    fun theGapBoundaryIsEightSeconds() {
        // v3.2.1（ChargeClock 方式）: 次の歌詞まで8秒以上あく行間を間奏とみなす。
        assertEquals(8_000L, Lrc.INTERLUDE_GAP_MS)
        val atEight = Lrc.parse("[00:00.00]A\n[00:08.00]B")
        // 余韻の猶予（A + 6秒、または次の歌詞の2.5秒前の早いほう）を過ぎてから。
        assertTrue(Lrc.isGapInterlude(atEight, 0, 5_500L))
        val underEight = Lrc.parse("[00:00.00]A\n[00:07.99]B")
        assertFalse(Lrc.isGapInterlude(underEight, 0, 6_000L))
    }

    @Test
    fun theHoldBoundaryIsSixSeconds() {
        val gap = Lrc.parse("[00:00.00]A\n[00:20.00]B")
        assertEquals("A", Lrc.window(gap, 5_999L, 3, interlude = true)!!.current)
        assertEquals(Lrc.INTERLUDE_DOTS, Lrc.window(gap, 6_000L, 3, interlude = true)!!.current)
    }

    @Test
    fun eachShownCountShowsTheRightLines() {
        val intro = Lrc.parse("[00:15.00]歌い出し\n[00:20.00]続き")
        val introOne = Lrc.window(intro, 5_000L, shown = 1, interlude = true)!!
        assertEquals(Lrc.INTERLUDE_DOTS, introOne.current)
        assertEquals("", introOne.prev)
        assertEquals("", introOne.next)
        val introTwo = Lrc.window(intro, 5_000L, shown = 2, interlude = true)!!
        assertEquals(Lrc.INTERLUDE_DOTS, introTwo.current)
        assertEquals("歌い出し", introTwo.next)
        val introThree = Lrc.window(intro, 5_000L, shown = 3, interlude = true)!!
        assertEquals("", introThree.prev)
        assertEquals("歌い出し", introThree.next)

        val gap = Lrc.parse("[00:00.00]A\n[00:20.00]B")
        val gapOne = Lrc.window(gap, 10_000L, shown = 1, interlude = true)!!
        assertEquals(Lrc.INTERLUDE_DOTS, gapOne.current)
        assertEquals("", gapOne.prev)
        assertEquals("", gapOne.next)
        val gapTwo = Lrc.window(gap, 10_000L, shown = 2, interlude = true)!!
        assertEquals("", gapTwo.prev)
        assertEquals("B", gapTwo.next)
        val gapThree = Lrc.window(gap, 10_000L, shown = 3, interlude = true)!!
        assertEquals("A", gapThree.prev)
        assertEquals(Lrc.INTERLUDE_DOTS, gapThree.current)
        assertEquals("B", gapThree.next)
    }

    @Test
    fun interludeOffKeepsTheOldBehaviour() {
        val intro = Lrc.parse("[00:14.00]歌い出し\n[00:24.00]続き")
        assertEquals("歌い出し", Lrc.window(intro, 5_000L)!!.current)
        val gap = Lrc.parse("[00:00.00]A\n[00:20.00]B")
        assertEquals("A", Lrc.window(gap, 10_000L)!!.current)
        // 時刻タグ付きの空行は、従来どおり直前の歌詞を残す。
        val blank = Lrc.parse("[00:00.00]A\n[00:06.00]\n[00:09.00]B")
        val window = Lrc.window(blank, 7_000L, 3, interlude = false)!!
        assertEquals("A", window.current)
        assertEquals("B", window.next)
    }

    // ------------------- 1. 歌詞の空行（時刻タグ付き）の扱い --//

    @Test
    fun aSingleTimestampedBlankLineIsSkippedForTheNextLine() {
        val lines = Lrc.parse("[00:00.00]A\n[00:03.00]\n[00:06.00]B")
        // 現在の行が空行でも、直前の歌詞を残しつつ、次は空行を飛ばした歌詞。
        val onBlank = Lrc.window(lines, 4_000L, 3, interlude = false)!!
        assertEquals(1, Lrc.indexAt(lines, 4_000L))
        assertEquals("A", onBlank.current)
        assertEquals("B", onBlank.next)
        // 現在の行が A のときも、次は空行ではなく B。
        val onLyric = Lrc.window(lines, 1_000L, 3, interlude = false)!!
        assertEquals("A", onLyric.current)
        assertEquals("B", onLyric.next)
    }

    @Test
    fun severalTimestampedBlankLinesAreSkipped() {
        val lines = Lrc.parse(
            "[00:00.00]A\n[00:02.00]\n[00:03.00]\n[00:04.00]\n[00:06.00]B"
        )
        // 現在の行が空行（3番）でも、次は空行を飛ばした B。
        val window = Lrc.window(lines, 3_500L, 3, interlude = false)!!
        assertEquals("A", window.current)
        assertEquals("B", window.next)
        // 現在の行が A のときも同じ。
        val fromA = Lrc.window(lines, 1_000L, 3, interlude = false)!!
        assertEquals("A", fromA.current)
        assertEquals("B", fromA.next)
    }

    @Test
    fun aBlankLineBeforeTheFirstLyricStillShowsThatLyric() {
        // 曲の先頭が時刻タグ付きの空行でも、最初に出すのは歌詞。
        val lines = Lrc.parse("[00:00.50]\n[00:02.00]最初の歌詞\n[00:08.00]次")
        // 最初の行より前（index = -1）。
        assertEquals(-1, Lrc.indexAt(lines, 0L))
        val before = Lrc.window(lines, 0L, 3, interlude = false)!!
        assertEquals("最初の歌詞", before.current)
        assertEquals("", before.prev)
        assertEquals("次", before.next)
        // 空行の上（index = 0、まだ歌詞が無い）でも同じ。
        val onBlank = Lrc.window(lines, 1_000L, 3, interlude = false)!!
        assertEquals("最初の歌詞", onBlank.current)
        assertEquals("次", onBlank.next)
    }

    @Test
    fun blankLinesBeforeTheFirstLyricWorkWithOneShownLine() {
        val lines = Lrc.parse("[00:00.50]\n[00:02.00]最初の歌詞\n[00:08.00]次")
        val window = Lrc.window(lines, 1_000L, shown = 1, interlude = false)!!
        assertEquals("最初の歌詞", window.current)
        assertEquals("", window.prev)
        assertEquals("", window.next)
    }

    @Test
    fun noFollowingLyricLeavesTheNextEmpty() {
        // 最後の歌詞のあとの空行。次は無い。
        val lines = Lrc.parse("[00:00.00]A\n[00:03.00]")
        val window = Lrc.window(lines, 3_500L, 3, interlude = false)!!
        assertEquals("A", window.current)
        assertEquals("", window.next)
    }

    @Test
    fun shownOneStillShowsOnlyTheCurrentLine() {
        val lines = Lrc.parse("[00:00.00]A\n[00:03.00]\n[00:06.00]B")
        val onLyric = Lrc.window(lines, 1_000L, shown = 1, interlude = false)!!
        assertEquals("A", onLyric.current)
        assertEquals("", onLyric.prev)
        assertEquals("", onLyric.next)
        // 空行の上では、直前の歌詞だけ（次は出さない）。
        val onBlank = Lrc.window(lines, 4_000L, shown = 1, interlude = false)!!
        assertEquals("A", onBlank.current)
        assertEquals("", onBlank.prev)
        assertEquals("", onBlank.next)
    }

    @Test
    fun aBlankLineIsTheInterludeItselfWhenTheSwitchIsOn() {
        // v3.2.1: 時刻タグだけの空行は「間奏の印」。その区間では、行間の長さに
        // 関係なく「・・・」を出す（連続する空行は1つの間奏としてまとまる）。
        val short = Lrc.parse("[00:00.00]A\n[00:03.00]\n[00:08.00]B")
        val on = Lrc.window(short, 4_000L, 3, interlude = true)!!
        assertEquals(Lrc.INTERLUDE_DOTS, on.current)
        assertEquals("A", on.prev)
        assertEquals("B", on.next)
        // OFF なら従来どおり、直前の歌詞を残す。
        val off = Lrc.window(short, 4_000L, 3, interlude = false)!!
        assertEquals("A", off.current)
        assertEquals("B", off.next)

        // 長い行間（8秒以上）は、ON では「・・・」、OFF では前後の歌詞。
        val long = Lrc.parse("[00:00.00]A\n[00:04.00]\n[00:20.00]B")
        val dots = Lrc.window(long, 10_000L, 3, interlude = true)!!
        assertEquals(Lrc.INTERLUDE_DOTS, dots.current)
        assertEquals("A", dots.prev)
        assertEquals("B", dots.next)
        val plain = Lrc.window(long, 10_000L, 3, interlude = false)!!
        assertEquals("A", plain.current)
        assertEquals("B", plain.next)
    }

    @Test
    fun lineKeyChangesWhenTheInterludeStartsAndEnds() {
        WidgetPrefs.setShowLyrics(context, true)
        NowPlaying.title = "間奏テスト"
        NowPlaying.artist = "テスト"
        LyricsRepository.save(
            context, "間奏テスト", "テスト",
            "[00:00.00]A\n[00:20.00]B"
        )
        setPosition(5_999L)
        val before = LyricsRepository.lineKey(context)
        setPosition(6_000L)
        val start = LyricsRepository.lineKey(context)
        setPosition(19_999L)
        val during = LyricsRepository.lineKey(context)
        setPosition(20_000L)
        val after = LyricsRepository.lineKey(context)
        assertNotNull(before)
        assertNotNull(start)
        assertNotEquals("間奏に入った瞬間にキーが変わっていない", before, start)
        assertTrue("間奏の印がキーに無い", start!!.contains("\u0000i"))
        assertEquals("間奏中のキーが安定していない", start, during)
        assertNotEquals("間奏が終わった瞬間にキーが変わっていない", during, after)
        assertFalse("間奏が終わっても印が残っている", after!!.contains("\u0000i"))
    }

    // ---------------- 2. コントラスト比による文字色の選択 --//

    @Test
    fun contrastChoosesTheReadableInkForTheAgreedColours() {
        val cases = listOf(
            0xFFFFFF to TintInk.DARK,
            0x000000 to TintInk.WHITE,
            0xFFE066 to TintInk.DARK,
            0x888888 to TintInk.DARK,
            // v3.2.1: 幕を自動で濃くしなくなったので、#808080 は 0xF2 のままだと
            // 白文字のほうがわずかに読める（白 4.23 / 濃色 4.06）。
            0x808080 to TintInk.WHITE,
            0x707070 to TintInk.WHITE,
            0x201030 to TintInk.WHITE
        )
        for ((rgb, expected) in cases) {
            val tint = rgb or (0xFF shl 24)
            val base = if (TintInk.isLight(tint)) {
                TintInk.LIGHT_VEIL_ALPHA
            } else {
                TintInk.DARK_VEIL_ALPHA
            }
            val choice = TintInk.chooseInk(tint, base)
            assertEquals("${ColorMath.hex(tint)} の文字色", expected, choice.ink)
            assertTrue(
                "${ColorMath.hex(tint)} が読みにくい（ratio=${choice.ratio}）",
                choice.ratio >= 4.0f
            )
            // 濃い文字を選んだときは、幕が明るい（白文字を選ばない）ことも一致する。
            assertEquals(choice.ink == TintInk.DARK, choice.darkInk)
        }
    }

    @Test
    fun anArbitraryCustomColourGetsTheHigherContrast() {
        val tint = 0xFF0A7CFF.toInt()
        val choice = TintInk.chooseInk(tint, TintInk.DARK_VEIL_ALPHA)
        // v3.2.1: 幕を自動で濃くしないので、#0A7CFF は与えた濃さのまま。
        assertEquals(TintInk.WHITE, choice.ink)
        assertTrue("白文字の方が読みやすい判定になっていない", choice.whiteRatio > choice.darkRatio)
        assertEquals(TintInk.DARK_VEIL_ALPHA, choice.alpha)
        assertEquals(4.234f, choice.ratio, 0.02f)
    }

    @Test
    fun theCompositeContrastIsCalculatedWithTheVeilAlpha() {
        val tint = 0xFF888888.toInt()
        val composed = TintInk.composite(tint, TintInk.DARK_VEIL_ALPHA, TintInk.DEFAULT_BACKDROP)
        // #888888 を不透明度 0xF2 で #202124 に重ねると #838383。
        assertEquals(0xFF838383.toInt(), composed)
        val white = TintInk.contrastRatio(TintInk.WHITE, composed)
        val dark = TintInk.contrastRatio(TintInk.DARK, composed)
        assertEquals(3.791f, white, 0.02f)
        assertEquals(4.529f, dark, 0.02f)
        // 不透明度 255 なら、幕の色そのもの。
        assertEquals(tint or (0xFF shl 24), TintInk.composite(tint, 255, TintInk.DEFAULT_BACKDROP))
    }

    @Test
    fun theTextAndThePlayButtonUseTheSameInk() {
        val updater = source("WidgetUpdater.kt")
        assertTrue(updater.contains("val stockDarkScrim = veil.dark"))
        assertTrue(updater.contains("val stockInk = veil.ink"))
        // 曲名・歌詞・前後のボタンは stockInk、再生ボタンの丸と記号は veil.dark。
        assertTrue(updater.contains("val ink = if (stock) stockInk"))
        assertTrue(updater.contains("R.id.widget_prev, \"setColorFilter\", stockInk"))
        assertTrue(updater.contains("R.id.widget_next, \"setColorFilter\", stockInk"))
        assertTrue(updater.contains("val circleFill = if (stockDarkScrim)"))

        // 幕が暗い（白文字）なら、再生ボタンは白丸に濃い記号。
        WidgetPrefs.setStockGradient(context, WidgetPrefs.STOCK_GRADIENT_BLACK)
        val darkVeil = WidgetUpdater.stockVeil(context, null)
        assertTrue(darkVeil.dark)
        assertEquals(TintInk.WHITE, darkVeil.ink)
        // 明るい幕なら、濃い文字・暗い丸に白い記号。
        WidgetPrefs.setStockGradient(context, WidgetPrefs.STOCK_GRADIENT_WHITE)
        val lightVeil = WidgetUpdater.stockVeil(context, null)
        assertFalse(lightVeil.dark)
        assertEquals(TintInk.DARK, lightVeil.ink)
    }

    // ------------- 2. 文字帯で測るコントラストと、届かない色の扱い --//

    @Test
    fun theVeilStartsAboveTheTitleAndGetsDenserTowardsTheBottom() {
        // v3.3-beta1: 幕は 0.34 から（曲名の帯 0.26 の上半分が背景に埋もれる
        // のを防ぐ）。それより上はジャケ写そのまま（幕 0）。
        assertEquals(0.34f, TintInk.VEIL_FADE_START)
        assertEquals(0, TintInk.veilAlphaAt(0.10f, 242))
        assertEquals(0, TintInk.veilAlphaAt(0.26f, 242))
        assertEquals(0, TintInk.veilAlphaAt(0.34f, 242))
        assertTrue("曲名の位置で幕がかかっていない", TintInk.veilAlphaAt(0.50f, 242) >= 90)
        // 下半分は、下へ行くほど濃くなる（ベタ塗りにならず、なめらか）。
        var previous = -1
        for (fraction in listOf(0.51f, 0.60f, 0.70f, 0.80f, 0.90f, 1f)) {
            val alpha = TintInk.veilAlphaAt(fraction, 242)
            assertTrue("下へ行くほど濃くなっていない（$fraction: $alpha）", alpha >= previous)
            previous = alpha
        }
        assertEquals(242, TintInk.veilAlphaAt(1f, 242))
        // 中間（0.75）はまだピークに達していない＝自然なグラデーション。
        // v3.2.2: 本人の「もっと濃く」でカーブを強めたので、中間（0.75）は
        // 半分より濃いが、下端（242）にはまだ届かない。
        val mid = TintInk.veilAlphaAt(0.75f, 242)
        assertTrue("中間が薄すぎる（$mid）", mid > 242 / 2)
        assertTrue("中間がもうベタ塗り（$mid）", mid < 242)
        // 幕が無ければどこでも 0。
        assertEquals(0, TintInk.veilAlphaAt(0.9f, 0))
    }

    @Test
    fun theTopHalfStaysTheBareCoverAndTheBottomIsGraded() {
        // 上側が白いジャケ写 + 黒い幕。上半分はジャケ写をくっきり見せ、
        // 下半分だけ幕をかける（v3.2.1 の「5割から自然に」）。
        val art = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply {
            for (y in 0 until 16) for (x in 0 until 32) {
                setPixel(x, y, Color.rgb(250, 250, 250))
            }
            for (y in 16 until 32) for (x in 0 until 32) {
                setPixel(x, y, Color.rgb(120, 120, 120))
            }
        }
        WidgetPrefs.setStockGradient(context, WidgetPrefs.STOCK_GRADIENT_BLACK)
        val veil = WidgetUpdater.stockVeil(context, art)
        assertTrue(veil.on)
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
        // 上半分はジャケ写の白のまま（ベタ塗りになっていない）。
        val top = hero.getPixel(hero.width / 2, (hero.height * 0.30f).toInt())
        assertTrue("上半分に幕がかかっている（${Color.red(top)}）", Color.red(top) >= 240)
        // 下半分の下端は幕で沈む。
        val bottom = hero.getPixel(hero.width / 2, (hero.height * 0.97f).toInt())
        assertTrue("下半分に幕がかかっていない（${Color.red(bottom)}）", Color.red(bottom) < 200)
    }

    @Test
    fun aDarkCoverKeepsTheWhiteInkAndTheChosenStrength() {
        val art = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(18, 18, 18))
        }
        WidgetPrefs.setStockGradient(context, WidgetPrefs.STOCK_GRADIENT_BLACK)
        val veil = WidgetUpdater.stockVeil(context, art)
        assertTrue(veil.dark)
        assertEquals(TintInk.WHITE, veil.ink)
        assertEquals(
            (TintInk.DARK_VEIL_ALPHA * WidgetPrefs.DEFAULT_STOCK_GRADIENT_STRENGTH / 100f)
                .roundToInt(),
            veil.alpha
        )
        assertTrue(veil.contrast >= TintInk.MIN_CONTRAST)
    }

    @Test
    fun aColourThatCannotReachTheTargetReportsItsBestRatio() {
        // #0A7CFF は、高コントラストのジャケ写（白黒の市松）の上では
        // 幕を濃くしても 4.5:1 に届かない（白文字で約3.9:1）。
        // 「常に4.5:1以上」ではなく、最も高い比率を使うことをテストで固定する。
        val art = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply {
            for (y in 0 until 32) for (x in 0 until 32) {
                setPixel(x, y, if ((x / 4 + y / 4) % 2 == 0) Color.WHITE else Color.BLACK)
            }
        }
        WidgetPrefs.setStockGradientColor(context, 0xFF0A7CFF.toInt())
        WidgetPrefs.setStockGradient(context, WidgetPrefs.STOCK_GRADIENT_CUSTOM)
        val veil = WidgetUpdater.stockVeil(context, art)
        assertTrue(
            "届かない色で 4.5:1 を確保したことになっている（${veil.contrast}）",
            veil.contrast < TintInk.MIN_CONTRAST
        )
        assertTrue("比率が記録されていない（${veil.contrast}）", veil.contrast in 1f..21f)
    }

    @Test
    fun theStockVeilCarriesTheContrastItChose() {
        WidgetPrefs.setStockGradient(context, WidgetPrefs.STOCK_GRADIENT_CUSTOM)
        WidgetPrefs.setStockGradientColor(context, 0x808080 or (0xFF shl 24))
        val veil = WidgetUpdater.stockVeil(context, null)
        // v3.2.1: 幕を自動で濃くしないので、#808080 を 70% で敷いた幕は
        // まだ暗く、白文字のほうがわずかに読める。
        assertEquals(TintInk.WHITE, veil.ink)
        assertTrue("コントラスト比が残っていない", veil.contrast >= 4.2f)
        assertEquals(
            TintInk.contrastOnVeil(veil.ink, veil.tint, veil.alpha, TintInk.DEFAULT_BACKDROP),
            veil.contrast,
            0.001f
        )
    }

    // ------------------- 追加: 更新ポップアップの文面 --//

    @Test
    fun theUpdatePopupUsesTheAgreedWording() {
        assertEquals(
            "●**機能を追加しました**\n" +
                "・One UIウィジェット（2×2）の色をカスタム可能に\n" +
                "・歌詞表示で間奏を検知できるように改善" +
                "（※設定 ＞ その他 ＞ ラボ ＞ 間奏を自動検知する からONにしてください）\n" +
                "●**細かなバグを改善しました**\n" +
                "・One UIウィジェットの歌詞表示に関するバグ\n" +
                "・アプリ起動時に「デザイン」タブが開いた状態になるバグ\n" +
                "・アプリテーマで「カスタム」を選択した際にスライダーの色が正しく表示されないバグ",
            context.getString(R.string.update_321_changes)
        )
        // v4.0-beta1.0: 多言語化に伴い、このテストの qualifiers（英語）では英語の訳も返る。
        val updateTitle = context.getString(R.string.update_dialog_title, BuildConfig.VERSION_NAME)
        assertTrue(
            updateTitle == "**v" + BuildConfig.VERSION_NAME + "へ更新しました**" ||
                updateTitle == "**Updated to v" + BuildConfig.VERSION_NAME + "**"
        )
    }

    @Test
    fun theBoldMarkersInThePopupAreParsedWithoutBreaking() {
        val body = context.getString(R.string.update_321_changes)
        val annotated = BoldText.annotated(body)
        // `**` は表示文字から消え、見出しだけが太字になる。
        assertFalse(annotated.text.contains("**"))
        assertEquals(body.replace("**", ""), annotated.text)
        val ranges = BoldText.boldRanges(body)
        assertEquals(2, ranges.size)
        assertEquals("機能を追加しました", annotated.text.substring(ranges[0].first, ranges[0].last + 1))
        assertEquals(
            "細かなバグを改善しました",
            annotated.text.substring(ranges[1].first, ranges[1].last + 1)
        )
        // 更新前ダイアログ（GitHub Releases の本文）も同じ文面をそのまま出す。
        val summary = UpdateChecker.summary(body)
        assertEquals(body, summary) // 太字の記号は残す（表示側で解釈）
        assertEquals(annotated.text, BoldText.annotated(summary).text)
    }

    @Test
    fun theTextColourComesBeforeTheTitleLineCount() {
        val main = source("MainScreen.kt")
        val card = main.substringAfter("private fun TitleCard(")
            .substringBefore("private fun TransitionCard(")
        val ink = card.indexOf("R.string.text_ink_label")
        val lines = card.indexOf("R.string.title_lines_label")
        val group = card.indexOf("SegmentGroup(")
        assertTrue("文字色の見出しが無い", ink >= 0)
        assertTrue("曲名の行数の見出しが無い", lines >= 0)
        assertTrue("文字色が 1行/2行 の下にある", ink < lines)
        assertTrue("曲名の行数の見出しが 1行/2行 の下にある", lines < group)
        // 文字色と同じ見出しスタイル（labelLarge・onSurfaceVariant）。
        val lineLabel = card.substring(lines - 120, (lines + 260).coerceAtMost(card.length))
        assertTrue(lineLabel.contains("labelLarge"))
        assertTrue(lineLabel.contains("onSurfaceVariant"))
        // v4.0-beta1.0: 多言語化に伴い、端末ロケールの訳（日本語以外）も認める。
        val linesLabel = context.getString(R.string.title_lines_label)
        assertTrue(linesLabel == "曲名の行数" || linesLabel == "Title lines")
    }

    private fun setPosition(positionMs: Long) {        NowPlaying.applyPlaybackState(
            PlaybackState.Builder()
                .setState(PlaybackState.STATE_PAUSED, positionMs, 0f)
                .build()
        )
    }
}
