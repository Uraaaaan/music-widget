package com.musicwidget.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * v3.1-beta7（2026-12-01 の実機スクショ9点）のうち、計算だけで確かめられるもの。
 *
 *  - 再生バーはウィジェットの底面ギリギリ
 *  - 1×X / 2×X のアーティスト名が beta6 より大きい
 *  - カプセル / ラウンデッド の 2×2 の中身が枠の角丸の内側に入る
 *  - 円形・レコードのジャケ写とボタンが beta6 より大きい（盤はそのまま）
 *
 * `RectF.centerY()` などを使うため、android.jar のスタブではなく Robolectric で回す。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WidgetBeta7Test {

    private fun layoutDir(): File {
        val candidates = listOf(File("src/main/res/layout"), File("app/src/main/res/layout"))
        return candidates.firstOrNull { it.isDirectory }
            ?: throw IllegalStateException("レイアウトのフォルダが見つからない")
    }

    /** レイアウトの widget_progress の layout_marginBottom（dp）を読む。 */
    private fun progressBottomMargin(name: String): Float {
        val file = File(layoutDir(), name)
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("*")
        for (i in 0 until nodes.length) {
            val element = nodes.item(i) as? Element ?: continue
            if (element.getAttribute("android:id").endsWith("widget_progress")) {
                return element.getAttribute("android:layout_marginBottom").removeSuffix("dp").toFloat()
            }
        }
        throw IllegalStateException("$name に widget_progress が無い")
    }

    @Test
    fun theProgressBarSitsAtTheVeryBottom() {
        // v3.3.4（本人決定）: One UI の1行ピルは、ピル背景（上下 marginVertical=5dp）の
        // 内側下端に合わせて marginBottom=5dp。2行（カード）は底辺に密着（0dp）のまま。
        for (name in listOf("widget_1x2.xml", "widget_1x3.xml", "widget_1x4.xml")) {
            assertEquals(name, 5f, progressBottomMargin(name), 0.01f)
        }
        for (name in listOf(
            "widget_2x2.xml", "widget_2x2_lyrics.xml", "widget_2x3.xml", "widget_2x4.xml"
        )) {
            assertEquals(name, 0f, progressBottomMargin(name), 0.01f)
        }
        // M3 は枠がそのままウィジェットの端なので 0dp（底辺ぴったり）。
        for (name in listOf(
            "widget_m3_1row.xml",
            "widget_m3_2x2.xml",
            "widget_m3_2x3.xml",
            "widget_m3_2x4.xml",
            "widget_m3_canvas.xml",
            "widget_m3_canvas_round.xml"
        )) {
            assertEquals(name, 0f, progressBottomMargin(name), 0.01f)
        }
    }

    @Test
    fun theArtistNameIsBiggerThanBeta6() {
        // 1×X（1×3 / 1×4）: 10sp で頭打ちだったのを 13sp まで。
        for (w in listOf(255f, 340f)) {
            val m = WidgetUpdater.metrics(
                WidgetUpdater.Variant(w, 78f, R.layout.widget_m3_1row, true, 19f),
                m3 = true, lines = 1, container = M3Style.CONTAINER_CARD, withArtist = true
            )
            assertTrue("w=$w artist=${m.artistSp}", m.artistSp >= 12f)
            assertTrue(
                "w=$w artist=${m.artistSp}",
                m.artistSp > WidgetUpdater.artistSize(m.titleSp, oneRow = true)
            )
        }
        // 2×2 は 12.5sp までだったのを 15sp まで。
        val square = WidgetUpdater.metrics(
            WidgetUpdater.Variant(160f, 184f, R.layout.widget_m3_2x2, false, 17f),
            m3 = true, lines = 2, container = M3Style.CONTAINER_CARD, withArtist = true
        )
        assertTrue("artist=${square.artistSp}", square.artistSp >= 13f)
        // One UI は v3.0 の見た目のまま（勝手に大きくしない）。
        val oneUi = WidgetUpdater.metrics(
            WidgetUpdater.Variant(340f, 78f, R.layout.widget_1x4, true, 20f),
            m3 = false, lines = 1, container = M3Style.CONTAINER_CARD, withArtist = true
        )
        assertTrue("artist=${oneUi.artistSp}", oneUi.artistSp <= 10f)
    }

    @Test
    fun theTwoByTwoContentStaysInsideTheRoundedFrame() {
        // 枠の角丸から、中身の左上（上端から 8dp の高さ）で必要な内側の量。
        // 角丸より下（y >= radius）では、もう角の弧は関係ないので 0。
        fun insetAt(radius: Float, y: Float): Float {
            if (y <= 0f || y >= radius) return 0f
            return radius - kotlin.math.sqrt(radius * radius - (radius - y) * (radius - y))
        }

        val cases = mapOf(
            M3Style.CONTAINER_PILL to 44f,
            M3Style.CONTAINER_CARD to 28f,
            M3Style.CONTAINER_SQUARE to 12f
        )
        for ((container, radius) in cases) {
            val contentStart = WidgetUpdater.M3_SQUARE_PADDING_DP +
                WidgetUpdater.m3SquareCornerInsetDp(container)
            val needed = insetAt(radius, WidgetUpdater.M3_SQUARE_PADDING_DP)
            // 実行時の寸法も同じ値で左右を空けていること。
            val m = WidgetUpdater.metrics(
                WidgetUpdater.Variant(160f, 184f, R.layout.widget_m3_2x2, false, 17f),
                m3 = true, lines = 2, container = container, withArtist = true
            )
            assertEquals("container=$container", WidgetUpdater.M3_SQUARE_PADDING_DP, m.paddingDp, 0.001f)
            assertEquals("container=$container", contentStart, m.endPaddingDp, 0.001f)
            // v3.1: 左だけさらに 3dp 足して、ジャケ写を少し右へ寄せる。
            assertEquals(
                "container=$container",
                WidgetUpdater.m3SquareCornerInsetDp(container) +
                    WidgetUpdater.M3_SQUARE_START_SHIFT_DP,
                m.startExtraDp, 0.001f
            )
            // 曲名・アーティスト名は、ジャケ写よりさらに内側へ。
            // v3.1-beta8: 曲名はジャケ写の下（上端から art + 7dp）なので、
            // 角丸の内側はその高さで判定する（上端の角はジャケ写の丸が吸収する）。
            val textStart = contentStart + WidgetUpdater.m3SquareTextInsetDp(container)
            val titleTop = WidgetUpdater.M3_SQUARE_PADDING_DP +
                m.artDp + WidgetUpdater.M3_SQUARE_TITLE_GAP_DP
            val neededAtTitle = insetAt(radius, titleTop.coerceAtMost(184f / 2f))
            assertTrue(
                "container=$container textStart=$textStart neededAtTitle=$neededAtTitle",
                textStart >= neededAtTitle
            )
            // ジャケ写の左上が、実際にどこまで下がるかで判定する。
            // v3.1-beta11: 余白を 3dp に詰めたが、中身のブロックは縦中央寄せなので
            // ジャケ写の上端は余白より下がる（下の slack の半分）。
            val stack = m.artDp + WidgetUpdater.M3_SQUARE_TITLE_GAP_DP + m.titleSp * 2f * 1.45f
            val slack = (184f - WidgetUpdater.M3_SQUARE_PADDING_DP * 2f - stack).coerceAtLeast(0f)
            val artTop = WidgetUpdater.M3_SQUARE_PADDING_DP + slack / 2f
            val neededAtArt = insetAt(radius, artTop)
            // ジャケ写は自分の角丸（一辺の 20%）がその分を吸収する。
            val artAbsorb = m.artDp * M3Style.ART_SQUIRCLE_RATIO * (1f - 0.7071f)
            assertTrue(
                "container=$container artTop=$artTop start=$contentStart " +
                    "needed=$neededAtArt absorb=$artAbsorb",
                contentStart + artAbsorb >= neededAtArt - 1f
            )
            // ジャケ写 + 曲名2行が縦に収まること（2×2 は 160×184）。
            // v3.1-beta10: アーティスト名は曲名の横（1行分を使わない）。
            val used = WidgetUpdater.M3_SQUARE_PADDING_DP + m.artDp +
                WidgetUpdater.M3_SQUARE_TITLE_GAP_DP + m.titleSp * 2f * 1.40f +
                WidgetUpdater.M3_SQUARE_PADDING_DP
            assertTrue("container=$container used=$used", used <= 184f)
        }
    }

    private fun inputs(
        design: String,
        w: Float = 170f,
        h: Float = 165f,
        container: String = M3Style.CONTAINER_CARD
    ) = M3Canvas.Inputs(
        design = design,
        widthDp = w,
        heightDp = h,
        twoRows = true,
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
        art = null,
        title = "ギターと孤独と蒼い惑星",
        artist = "結束バンド",
        showArtist = true,
        playing = true,
        saturation = 1.56f
    )

    @Test
    fun theCircleFillsTheWholeDiscWithArt() {
        val rects = M3Canvas.debugRects(inputs(M3Design.CIRCLE)).toMap()
        val r = minOf(170f, 165f) / 2f
        val art = rects["art"]!!
        val play = rects["play"]!!
        // v3.1-beta8（案1）: ジャケ写は円いっぱいのフル背景。
        assertEquals(r * 2f, art.width(), 0.6f)
        assertEquals(r * 2f, art.height(), 0.6f)
        // ▶ は beta7 の 0.50r と同程度の大きさを保つ。
        assertTrue("play=${play.width()}", play.width() >= r * 0.44f)
        // 曲名・曲名とボタンは重ならない（ジャケ写には重なってよい）。
        val title = rects["title"]!!
        assertTrue("title=${title.bottom} playTop=${play.top}", title.bottom <= play.top)
        assertTrue("playBottom=${play.bottom}", play.bottom <= 165f)
    }

    @Test
    fun theVinylKeepsTheDiscButGrowsTheLabelAndButtons() {
        val rects = M3Canvas.debugRects(inputs(M3Design.VINYL)).toMap()
        val r = minOf(170f, 165f)
        val disc = rects["art"]!!
        // 盤はそのまま（0.90r）。
        assertEquals(r * 0.90f, disc.width(), 0.6f)
        // ジャケ写（レーベル）は v3.1-beta10 で盤直径の 80%。
        val label = M3Canvas.vinylLabelD(170f, 165f)
        assertEquals(r * 0.90f * 0.80f, label, 0.01f)
        // ボタンは beta7（0.210r / 0.148r）より大きい。
        val play = rects["play"]!!
        val next = rects["next"]!!
        assertTrue("play=${play.width()}", play.width() > r * 0.210f + 2f)
        assertTrue("next=${next.width()}", next.width() > r * 0.148f + 1f)
        // ボタンは盤の下縁に重なり、ウィジェットの外には出ない。
        assertTrue("playBottom=${play.bottom}", play.bottom <= 165f)
        assertTrue("playBottom=${play.bottom} disc=${disc.bottom}", play.bottom >= disc.bottom - 2f)
        // 曲名ピルはレーベルの下側に重なり、ボタンの上に収まる。
        val title = rects["title"]!!
        assertTrue(title.bottom <= play.top)
        assertTrue(
            "pillTop=${title.top} labelBottom=${disc.centerY() + label / 2f}",
            title.top < disc.centerY() + label / 2f - 8f
        )
    }

    @Test
    fun containerRadiusMatchesTheDrawables() {
        // 2行カプセルの角丸は XML（widget_bg_m3_pill_2row）と同じ 44dp。
        assertEquals(44f, M3Canvas.containerRadiusDp(inputs(M3Design.CLASSIC, container = M3Style.CONTAINER_PILL)), 0.01f)
        assertEquals(28f, M3Canvas.containerRadiusDp(inputs(M3Design.CLASSIC)), 0.01f)
        assertEquals(12f, M3Canvas.containerRadiusDp(inputs(M3Design.CLASSIC, container = M3Style.CONTAINER_SQUARE)), 0.01f)
    }
}
