package com.musicwidget.app

import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.min
import kotlin.math.sqrt

/**
 * v3.1-beta10（2026-12-02 の指摘）のうち、計算・XML・描画で確かめられるもの。
 *
 *  - 設定画面: 選んだデザインで効かない項目を隠す判定
 *  - 標準・ぼかしV1・2色の 2×2: ▶ 36 → 44dp、アーティスト名を曲名の右横へ
 *  - レコード: レーベル 75 → 80%
 *  - 円形: 下部を黒グラデから「ジャケ写のすりガラス」へ
 *  - 新スタイル「円形（丸ジャケ）」: 盤径の約62%の丸ジャケ＋曲名＋ボタン
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class WidgetBeta10Test {

    // ------------------------------------------------------- 設定の表示判定 --

    @Test
    fun onlyTheStandardStyleShowsTheBackgroundColourSetting() {
        assertTrue(M3Design.showsBackground(M3Design.CLASSIC))
        for (design in listOf(
            M3Design.BLUR1, M3Design.TWOTONE, M3Design.CIRCLE,
            M3Design.CIRCLE_ART, M3Design.VINYL
        )) {
            assertFalse("design=$design", M3Design.showsBackground(design))
        }
    }

    @Test
    fun circleAndVinylHideTheFrameArtAndButtonShapeSettings() {
        for (design in listOf(M3Design.CIRCLE, M3Design.CIRCLE_ART, M3Design.VINYL)) {
            assertFalse("design=$design", M3Design.showsShapeSettings(design))
        }
        for (design in listOf(M3Design.CLASSIC, M3Design.BLUR1, M3Design.TWOTONE)) {
            assertTrue("design=$design", M3Design.showsShapeSettings(design))
        }
    }

    @Test
    fun theHiddenSettingsFollowTheSizeResolvedDesign() {
        // レコードは 1×X では標準に落ちるので、そのサイズでは標準の設定を出す。
        val oneRow = M3Design.resolve(M3Design.VINYL, 255f, twoRows = false)
        assertEquals(M3Design.CLASSIC, oneRow)
        assertTrue(M3Design.showsBackground(oneRow))
        assertTrue(M3Design.showsShapeSettings(oneRow))
        // 2×2 ではレコードのまま → 隠す。
        val square = M3Design.resolve(M3Design.VINYL, 160f, twoRows = true)
        assertEquals(M3Design.VINYL, square)
        assertFalse(M3Design.showsBackground(square))
        assertFalse(M3Design.showsShapeSettings(square))
    }

    @Test
    fun theSettingsCaptionsFitOnOneLine() {
        // セグメントの説明は labelSmall（11sp）で 1行。約 22 文字を超えると「…」になる。
        // v4.0-beta0.0: 使われなくなった design_*_hint は削除した（m3_bg_hint は現役）。
        val strings = readStrings()
        assertTrue(strings.getValue("m3_bg_hint").length <= 24)
    }

    // --------------------------------------------------- 新スタイルの配線 --

    @Test
    fun theNewCircleArtStyleIsWiredLikeTheOtherCanvasStyles() {
        assertTrue(M3Design.ALL.contains(M3Design.CIRCLE_ART))
        assertTrue(M3Design.ONE_ROW_OK.contains(M3Design.CIRCLE_ART))
        assertEquals(M3Design.CIRCLE_ART, M3Design.normalize(M3Design.CIRCLE_ART))
        // 2×2 はキャンバス（1枚絵）、1×X は標準レイアウト＋ぼかし背景。
        assertTrue(M3Design.isCanvas(M3Design.CIRCLE_ART, oneRow = false))
        assertFalse(M3Design.isCanvas(M3Design.CIRCLE_ART, oneRow = true))
        assertEquals(M3Background.BLUR, M3Design.forcedBackground(M3Design.CIRCLE_ART, true))
        assertEquals(null, M3Design.forcedBackground(M3Design.CIRCLE_ART, false))
        // どのサイズでも使える（レコードのような 2×2 限定ではない）。
        assertTrue(M3Design.supports(M3Design.CIRCLE_ART, 160f, true))
        assertTrue(M3Design.supports(M3Design.CIRCLE_ART, 170f, false))
        assertEquals(M3Design.CIRCLE_ART, M3Design.resolve(M3Design.CIRCLE_ART, 340f, false))
    }

    // --------------------------------------------------------- 2×2 の拡大 --

    @Test
    fun theTwoByTwoPlayButtonGrowsAboutTwentyPercent() {
        for (withArtist in listOf(true, false)) {
            val m = WidgetUpdater.metrics(
                WidgetUpdater.Variant(160f, 184f, R.layout.widget_m3_2x2, false, 17f),
                m3 = true, lines = 1, container = M3Style.CONTAINER_CARD, withArtist = withArtist
            )
            // v3.1-beta11 で 44 → 52dp（beta10 の 44dp からさらに拡大）。
            assertTrue("artist=$withArtist play=${m.playDp}", m.playDp in 51f..54f)
            assertTrue("artist=$withArtist play=${m.playDp}", m.playDp >= 44f)
            // ⏮ ⏭ は ▶ より小さく、3つ＋余白がジャケ写の高さいっぱいに収まる。
            assertTrue("skip=${m.skipDp} play=${m.playDp}", m.skipDp < m.playDp)
            val column = m.skipDp * 2f + m.playDp + WidgetUpdater.M3_SQUARE_PLAY_MARGIN_DP * 2f
            assertTrue("column=$column art=${m.artDp}", column <= m.artDp + 0.001f)
            // ボタン列の幅は ▶ と同じか広い（44dp 固定）。
            assertTrue("controls=${m.controlsWidthDp}", m.controlsWidthDp >= m.playDp)
            // ▶ はジャケ写の縦中央に来る（列の高さ = ジャケ写の一辺）。
            assertEquals(m.artDp, m.controlsDp, 0.001f)
        }
    }

    @Test
    fun theTwoByTwoHasNoVerticalRoomLeftOverForTheArtistRow() {
        // アーティスト名が横並びになった分、ジャケ写は上限まで大きくなる。
        val withArtist = WidgetUpdater.metrics(
            WidgetUpdater.Variant(160f, 184f, R.layout.widget_m3_2x2, false, 17f),
            m3 = true, lines = 1, container = M3Style.CONTAINER_CARD, withArtist = true
        )
        assertTrue("art=${withArtist.artDp}", withArtist.artDp >= 96f)
        // v3.1: 曲名2行 + アーティスト名1行 + ジャケ写が 184dp に収まる。
        val used = WidgetUpdater.M3_SQUARE_PADDING_DP * 2f + withArtist.artDp +
            WidgetUpdater.M3_SQUARE_TITLE_GAP_DP +
            withArtist.titleSp * 2f * 1.45f + withArtist.artistSp * 1.45f + 1f
        assertTrue("used=$used", used <= 184f)
    }

    @Test
    fun theTwoByTwoArtistSitsUnderTheTitle() {
        // v3.1: アーティスト名は曲名の右横ではなく、曲名のすぐ下（縦並び・左寄せ）。
        assertEquals("vertical", attr("widget_m3_2x2.xml", "widget_title_row", "android:orientation"))
        assertEquals("match_parent", attr("widget_m3_2x2.xml", "widget_title", "android:layout_width"))
        assertEquals("", attr("widget_m3_2x2.xml", "widget_title", "android:layout_weight"))
        assertEquals("end", attr("widget_m3_2x2.xml", "widget_title", "android:ellipsize"))
        assertEquals("match_parent", attr("widget_m3_2x2.xml", "widget_artist", "android:layout_width"))
        assertEquals("@+id/widget_title_row", parentId("widget_m3_2x2.xml", "widget_artist"))
        // XML でも曲名が先、アーティスト名が後（＝下）。
        val xml = File(layoutDir(), "widget_m3_2x2.xml").readText()
        assertTrue(xml.indexOf("@+id/widget_title\"") < xml.indexOf("@+id/widget_artist\""))
        // 実行時は横並びの幅計算をしない（曲名は全幅、アーティスト名はその下）。
        val m = WidgetUpdater.metrics(
            WidgetUpdater.Variant(160f, 184f, R.layout.widget_m3_2x2, false, 17f),
            m3 = true, lines = 1, container = M3Style.CONTAINER_CARD, withArtist = true
        )
        assertFalse(m.artistInline)
        assertTrue("showArtist", m.showArtist)
    }

    // ------------------------------------------------------------ レコード --

    @Test
    fun theVinylLabelIsEightyPercentOfTheDisc() {
        assertEquals(160f * 0.90f * 0.80f, M3Canvas.vinylLabelD(160f, 184f), 0.01f)
        val rects = M3Canvas.debugRects(m3Inputs(M3Design.VINYL)).toMap()
        val disc = rects.getValue("art")
        val label = M3Canvas.vinylLabelD(160f, 184f)
        // 盤径の 80%・盤からはみ出さない。
        assertEquals(disc.width() * 0.80f, label, 0.02f)
        assertTrue("label=$label disc=${disc.width()}", label < disc.width())
        // 曲名と針・ボタンは beta9 と同じ位置（レーベルの下、盤の下縁）。
        val title = rects.getValue("title")
        val play = rects.getValue("play")
        assertTrue(title.bottom <= play.top)
        assertTrue(play.bottom <= 184f)
    }

    // -------------------------------------------------- 円形 / 丸ジャケ --

    @Test
    fun theCircleArtStyleUsesSixtyTwoPercentOfTheDisc() {
        val rects = M3Canvas.debugRects(m3Inputs(M3Design.CIRCLE_ART, showArtist = false)).toMap()
        val art = rects.getValue("art")
        // v3.1: 外円はセルの 94%、丸ジャケは外円の直径の 58%。
        val r = min(160f, 184f) / 2f * M3Canvas.CIRCLE_ART_RADIUS_RATIO
        assertEquals(2f * r * M3Canvas.CIRCLE_ART_ART_RATIO, art.width(), 0.6f)
        // 上〜中央に置き（上端から 8%r 以上の余白）、円の外へは出ない。
        assertTrue("artTop=${art.top}", art.top >= 184f / 2f - r + r * 0.08f)
        val dx = art.centerX() - 160f / 2f
        val dy = art.centerY() - 184f / 2f
        assertTrue("art dist=${sqrt(dx * dx + dy * dy)} r=$r",
            sqrt(dx * dx + dy * dy) + art.width() / 2f <= r + 0.6f)
    }

    @Test
    fun theCircleArtStyleStacksArtTitleAndButtons() {
        for (showArtist in listOf(false, true)) {
            val rects = M3Canvas.debugRects(m3Inputs(M3Design.CIRCLE_ART, showArtist = showArtist))
                .toMap()
            val art = rects.getValue("art")
            val title = rects.getValue("title")
            val play = rects.getValue("play")
            // ジャケ写 → 曲名 →（アーティスト名）→ ボタンの順に、重ならない。
            assertTrue("artist=$showArtist artBottom=${art.bottom} titleTop=${title.top}",
                art.bottom <= title.top + 0.6f)
            assertTrue("artist=$showArtist titleBottom=${title.bottom} playTop=${play.top}",
                title.bottom <= play.top + 0.6f)
            if (showArtist) {
                val artist = rects.getValue("artist")
                assertTrue("artist row top=${artist.top} titleBottom=${title.bottom}",
                    artist.top >= title.bottom - 0.6f)
                assertTrue("artist row bottom=${artist.bottom} playTop=${play.top}",
                    artist.bottom <= play.top + 0.6f)
            }
            // ボタンは円の内側（左右にはみ出さない）。
            val r = min(160f, 184f) / 2f
            val y = play.centerY() - 184f / 2f
            val half = sqrt((r * r - y * y).coerceAtLeast(0f))
            assertTrue("playLeft=${play.left} half=$half", play.left >= 160f / 2f - half - 1f)
            assertTrue("nextRight=${rects.getValue("next").right}",
                rects.getValue("next").right <= 160f / 2f + half + 1f)
            // ▶ は曲名より大きく、円形らしい大きさ（0.30r〜0.40r）。
            assertTrue("play=${play.width()}", play.width() in r * 0.30f..r * 0.40f)
        }
    }

    @Test
    fun theCircleArtStyleWorksInOneRow() {
        for (w in listOf(170f, 255f, 340f)) {
            val inputs = m3Inputs(M3Design.CIRCLE_ART, w = w, h = 78f, twoRows = false)
            val hits = M3Canvas.hits(inputs)
            assertEquals(3, hits.size)
            for (hit in hits) {
                assertTrue("w=$w left=${hit.left}", hit.left >= 0f)
                assertTrue("w=$w right=${hit.right}", hit.right <= w + 0.01f)
                assertTrue("w=$w bottom=${hit.bottom}", hit.bottom <= 78f + 0.01f)
            }
            // 1行はジャケ写が丸。
            assertTrue(M3Canvas.debugRects(inputs).toMap().getValue("art").width() <= 78f)
        }
    }

    @Test
    fun theCircleBottomIsBlurredGlassInsteadOfABlackScrim() {
        // 円形 2×2 をジャケ写ありで描く。下部は「黒いグラデ」ではなく、ジャケ写の
        // 色を含んだすりガラスになる（v3.1-beta8 の暗幕より明るく、色が残る）。
        val bitmap = M3Canvas.render(
            org.robolectric.RuntimeEnvironment.getApplication(),
            m3Inputs(M3Design.CIRCLE, showArtist = false, art = SampleArt.bitmap()),
            scale = 2f
        )
        assertNotNull(bitmap)
        // 曲名とボタンの下（円の下側）を数点サンプル。
        var sum = 0
        var colored = 0
        var count = 0
        for (fx in listOf(0.42f, 0.50f, 0.58f)) {
            val x = (160f * 2f * fx).toInt()
            val y = (184f * 2f * 0.86f).toInt()
            val c = bitmap.getPixel(x, y)
            val l = (Color.red(c) + Color.green(c) + Color.blue(c)) / 3
            sum += l
            val max = maxOf(Color.red(c), Color.green(c), Color.blue(c))
            val minc = minOf(Color.red(c), Color.green(c), Color.blue(c))
            if (max - minc > 10) colored++
            count++
        }
        val average = sum / count
        // 黒一色のグラデ（旧 scrim）なら 30 前後。すりガラスはジャケ写の色を含む。
        assertTrue("average=$average", average > 60)
        assertTrue("colored=$colored", colored >= 2)
    }

    // ------------------------------------------------------------- helpers --

    private fun m3Inputs(
        design: String,
        w: Float = 160f,
        h: Float = 184f,
        container: String = M3Style.CONTAINER_CARD,
        showArtist: Boolean = true,
        twoRows: Boolean = h >= 120f,
        art: Bitmap? = null
    ) = M3Canvas.Inputs(
        design = design,
        widthDp = w,
        heightDp = h,
        twoRows = twoRows,
        palette = M3Style.Palette(
            surface = 0xFFE8C66A.toInt(),
            onSurface = 0xFF1E1C22.toInt(),
            accent = 0xFF8A6B2E.toInt(),
            onAccent = 0xFFFFFFFF.toInt()
        ),
        bgSource = M3Background.DYNAMIC,
        manualColor = 0xFF6D4C9F.toInt(),
        container = container,
        artShape = M3Style.ART_SQUIRCLE,
        buttonShape = M3Style.BUTTON_CIRCLE,
        art = art,
        title = "チノカテ",
        artist = "ヨルシカ",
        showArtist = showArtist,
        playing = true,
        saturation = 1.56f
    )

    private fun layoutDir(): File {
        val candidates = listOf(File("src/main/res/layout"), File("app/src/main/res/layout"))
        return candidates.firstOrNull { it.isDirectory }
            ?: throw IllegalStateException("レイアウトのフォルダが見つからない")
    }

    private fun valuesDir(): File {
        val candidates = listOf(
            File("src/main/res/values"), File("app/src/main/res/values")
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: throw IllegalStateException("values のフォルダが見つからない")
    }

    private fun readStrings(): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(valuesDir(), "strings.xml"))
        val map = HashMap<String, String>()
        val nodes = doc.getElementsByTagName("string")
        for (i in 0 until nodes.length) {
            val element = nodes.item(i) as? Element ?: continue
            map[element.getAttribute("name")] = element.textContent
        }
        return map
    }

    private fun attr(name: String, idSuffix: String, attribute: String): String {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(layoutDir(), name))
        val nodes = doc.getElementsByTagName("*")
        for (i in 0 until nodes.length) {
            val element = nodes.item(i) as? Element ?: continue
            if (element.getAttribute("android:id").endsWith(idSuffix)) {
                return element.getAttribute(attribute)
            }
        }
        throw IllegalStateException("$name に $idSuffix が無い")
    }

    private fun parentId(name: String, idSuffix: String): String {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(layoutDir(), name))
        val nodes = doc.getElementsByTagName("*")
        for (i in 0 until nodes.length) {
            val element = nodes.item(i) as? Element ?: continue
            if (element.getAttribute("android:id").endsWith(idSuffix)) {
                return (element.parentNode as Element).getAttribute("android:id")
            }
        }
        throw IllegalStateException("$name に $idSuffix が無い")
    }
}
