package com.musicwidget.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.min
import kotlin.math.sqrt

/**
 * v3.1-beta11（2026-12-02 の指摘）で確かめられるもの。
 *
 *  1. 設定画面: 「カラー」→「テーマ色（ボタン・文字）」、再生バーの説明を
 *     「1秒おき」に、背景色から「ぼかし背景」を削除（保存値はアルバム色へ）
 *  2. 標準・ぼかしV1・2色の 2×2: ▶ 52dp・⏮ ⏭ 20dp・余白 4dp・すき間 2dp
 *  3. 円形（丸ジャケ）: 弱いぼかし・円の直径の 60% の丸ジャケ・
 *     曲名→アーティスト名→独立した3つの丸ボタン
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class WidgetBeta11Test {

    // ------------------------------------------------------------ 設定画面 --

    @Test
    fun theColourSettingIsRenamedToThemeColour() {
        val strings = readStrings()
        assertEquals("テーマ色（ボタン・文字）", strings.getValue("m3_color_label"))
        // 何の色か（ボタン・文字）が分かる名前になっている。
        assertTrue(strings.getValue("m3_color_label").contains("ボタン"))
        assertTrue(strings.getValue("m3_color_label").contains("文字"))
    }

    @Test
    fun theBlurBackgroundIsNoLongerAChoice() {
        assertFalse(M3Background.CHOICES.contains(M3Background.BLUR))
        // ほかの選択肢は残っている（標準の背景色として意味があるもの）。
        for (choice in listOf(
            M3Background.DYNAMIC, M3Background.ALBUM, M3Background.TWOTONE,
            M3Background.MANUAL, M3Background.NONE
        )) {
            assertTrue("choice=$choice", M3Background.CHOICES.contains(choice))
        }
    }

    @Test
    fun aSavedBlurBackgroundFallsBackToTheAlbumColour() {
        assertEquals(M3Background.ALBUM, M3Background.normalizeChoice(M3Background.BLUR))
        assertEquals(M3Background.ALBUM, M3Background.normalizeChoice("blur"))
        // ほかの値はそのまま。
        assertEquals(M3Background.TWOTONE, M3Background.normalizeChoice(M3Background.TWOTONE))
        assertEquals(M3Background.DYNAMIC, M3Background.normalizeChoice(null))
        // 壊れた値も既定（Material You）へ。
        assertEquals(M3Background.DYNAMIC, M3Background.normalizeChoice("nonsense"))

        // 端末に「blur」が保存されていても、読み出しでアルバム色になる。
        val context: Context = RuntimeEnvironment.getApplication()
        WidgetPrefs.setM3BgSource(context, M3Background.BLUR)
        assertEquals(M3Background.ALBUM, WidgetPrefs.m3BgSource(context))
    }

    // --------------------------------------------------------- 2×2 の ▶ --

    @Test
    fun theTwoByTwoPlayButtonIsFiftyTwo() {
        val card = WidgetUpdater.metrics(
            WidgetUpdater.Variant(160f, 184f, R.layout.widget_m3_2x2, false, 17f),
            m3 = true, lines = 1, container = M3Style.CONTAINER_CARD, withArtist = true
        )
        // 44 → 52dp（約 1.5 倍。本人の「52〜54dp」）。
        assertEquals(52f, card.playDp, 0.001f)
        assertTrue(card.playDp >= WidgetUpdater.M3_SQUARE_PLAY_DP)
        // ⏮ ⏭ は 20dp。3つ＋余白がジャケ写の高さに収まる（はみ出さない）。
        assertEquals(20f, card.skipDp, 0.01f)
        val column = card.skipDp * 2f + card.playDp + WidgetUpdater.M3_SQUARE_PLAY_MARGIN_DP * 2f
        assertTrue("column=$column art=${card.artDp}", column <= card.artDp + 0.01f)
        // ジャケ写との差は数dp（上下に均等に空く）。
        assertTrue("column=$column art=${card.artDp}", card.artDp - column <= 6f)
        // ジャケ写の底辺からはみ出さない（＝列の高さ = ジャケ写の一辺）。
        assertEquals(card.artDp, card.controlsDp, 0.001f)
        // ボタン列の幅は ▶ と同じ。
        assertEquals(card.playDp, card.controlsWidthDp, 0.001f)
    }

    @Test
    fun theTwoByTwoFitsTheWidthExactly() {
        val card = WidgetUpdater.metrics(
            WidgetUpdater.Variant(160f, 184f, R.layout.widget_m3_2x2, false, 17f),
            m3 = true, lines = 1, container = M3Style.CONTAINER_CARD, withArtist = true
        )
        val inset = WidgetUpdater.m3SquareCornerInsetDp(M3Style.CONTAINER_CARD)
        // v3.1: 左だけ 3dp 足してジャケ写を右へ寄せた（右の余白はそのまま）。
        val used = card.paddingDp * 2f + inset * 2f +
            WidgetUpdater.M3_SQUARE_START_SHIFT_DP +
            card.artDp + WidgetUpdater.M3_SQUARE_ART_GAP_DP + card.controlsWidthDp
        assertEquals(160f, used, 0.01f)
        // ジャケ写は 95〜99dp（右へ寄せた 3dp ぶんだけ 100 → 97dp）。
        assertTrue("art=${card.artDp}", card.artDp in 95f..99f)
        // カプセル枠でもはみ出さない（角丸の内側へ寄せる）。
        val pill = WidgetUpdater.metrics(
            WidgetUpdater.Variant(160f, 184f, R.layout.widget_m3_2x2, false, 17f),
            m3 = true, lines = 1, container = M3Style.CONTAINER_PILL, withArtist = false
        )
        val pillInset = WidgetUpdater.m3SquareCornerInsetDp(M3Style.CONTAINER_PILL)
        val pillUsed = pill.paddingDp * 2f + pillInset * 2f +
            WidgetUpdater.M3_SQUARE_START_SHIFT_DP +
            pill.artDp + WidgetUpdater.M3_SQUARE_ART_GAP_DP + pill.controlsWidthDp
        assertEquals(160f, pillUsed, 0.01f)
        assertTrue("pill play=${pill.playDp}", pill.playDp in 44f..52f)
    }

    @Test
    fun theTwoByTwoLayoutMatchesTheRuntimeMetrics() {
        // XML の初期値（API 31 未満でもこの値で描かれる）が、実行時の寸法と揃う。
        // v3.1: 左余白 6dp でジャケ写は 97dp（6+97+2+52+3=160）。
        assertEquals("97dp", attr("widget_m3_2x2.xml", "widget_art", "android:layout_width"))
        assertEquals("97dp", attr("widget_m3_2x2.xml", "widget_art", "android:layout_height"))
        assertEquals("52dp", attr("widget_m3_2x2.xml", "widget_play", "android:layout_width"))
        assertEquals("52dp", attr("widget_m3_2x2.xml", "widget_play", "android:layout_height"))
        assertEquals("52dp", attr("widget_m3_2x2.xml", "widget_prev", "android:layout_width"))
        assertEquals("20dp", attr("widget_m3_2x2.xml", "widget_prev", "android:layout_height"))
        assertEquals("52dp", attr("widget_m3_2x2.xml", "widget_next", "android:layout_width"))
        assertEquals("20dp", attr("widget_m3_2x2.xml", "widget_next", "android:layout_height"))
        assertEquals("52dp", attr("widget_m3_2x2.xml", "widget_controls", "android:layout_width"))
        assertEquals("97dp", attr("widget_m3_2x2.xml", "widget_controls", "android:layout_height"))
        assertEquals("6dp", attr("widget_m3_2x2.xml", "widget_root", "android:paddingStart"))
        assertEquals("2dp", attr("widget_m3_2x2.xml", "widget_play", "android:layout_marginTop"))
        // ▶ のアイコンはボタンの中の 52dp に収まる（ビットマップは 168px のまま）。
        assertTrue(M3Canvas.hits(m3Inputs(M3Design.CLASSIC)).size == 3)
    }

    // ------------------------------------------------------- 円形（丸ジャケ）--

    @Test
    fun theCircleArtFrostIsWeakerThanBefore() {
        // beta10 は芯 22px・半径 12。beta11 は色と形が残る弱さ。
        assertTrue("sourcePx=${M3Canvas.FROST_SOURCE_PX}", M3Canvas.FROST_SOURCE_PX >= 64)
        assertTrue("radius=${M3Canvas.FROST_RADIUS}", M3Canvas.FROST_RADIUS <= 6)
    }

    @Test
    fun theCircleArtIsSixtyPercentOfTheDisc() {
        for (showArtist in listOf(true, false)) {
            val rects = M3Canvas.debugRects(
                m3Inputs(M3Design.CIRCLE_ART, showArtist = showArtist)
            ).toMap()
            val art = rects.getValue("art")
            // v3.1: 外円はセルの 94%、丸ジャケはその 58%（参考画像の約60%から、
            // リングと文字が重ならないぶんだけ詰めた値）。
            val r = min(160f, 184f) / 2f * M3Canvas.CIRCLE_ART_RADIUS_RATIO
            assertEquals("artist=$showArtist", 2f * r * M3Canvas.CIRCLE_ART_ART_RATIO, art.width(), 0.6f)
            // 円の中に完全に入る（上端の余白を 8%r 以上）。
            assertEquals(160f / 2f, art.centerX(), 0.01f)
            assertTrue("artTop=${art.top}", art.top >= 184f / 2f - r + r * 0.08f)
            // アーティスト名の ON/OFF でジャケ写の大きさは変わらない。
            val noArtist = M3Canvas.debugRects(m3Inputs(M3Design.CIRCLE_ART, showArtist = false))
                .toMap().getValue("art")
            assertEquals(art.width(), noArtist.width(), 0.01f)
            assertEquals(art.top, noArtist.top, 0.01f)
        }
    }

    @Test
    fun theCircleArtStacksTitleArtistThenIndependentButtons() {
        val rects = M3Canvas.debugRects(m3Inputs(M3Design.CIRCLE_ART, showArtist = true)).toMap()
        val art = rects.getValue("art")
        val title = rects.getValue("title")
        val artist = rects.getValue("artist")
        val play = rects.getValue("play")
        val prev = rects.getValue("prev")
        val next = rects.getValue("next")
        // ジャケ写 → 曲名 → アーティスト名 → ボタンの順で、重ならない。
        assertTrue("artBottom=${art.bottom} titleTop=${title.top}", art.bottom <= title.top)
        assertTrue("titleBottom=${title.bottom} artistTop=${artist.top}", title.bottom <= artist.top + 0.01f)
        assertTrue("artistBottom=${artist.bottom} playTop=${play.top}", artist.bottom <= play.top)
        // 曲名とアーティスト名は中央揃えの全幅。
        assertEquals(160f / 2f, title.centerX(), 0.01f)
        assertEquals(title.width(), artist.width(), 0.01f)

        // ボタンは1つのピルにまとめず、独立した3つの丸。重ならない。
        val buttons = listOf(prev, play, next)
        assertTrue(prev.right <= play.left)
        assertTrue(play.right <= next.left)
        for (b in buttons) {
            // v3.1: ⏮ ⏭ は外円の 0.235（約 17.7dp）まで小さくできる。
            assertTrue("w=${b.width()} h=${b.height()}", b.width() in 16f..30f)
            assertEquals(b.width(), b.height(), 0.01f)
        }
        // ▶ は ⏮ ⏭ より大きい。
        assertTrue("play=${play.width()} skip=${prev.width()}", play.width() > prev.width())

        // 3つとも円の内側（外へはみ出さない）。v3.1: 円はセルの 94%。
        val r = min(160f, 184f) / 2f * M3Canvas.CIRCLE_ART_RADIUS_RATIO
        val cy = 184f / 2f
        for (b in buttons) {
            // 丸のいちばん遠い点 = 中心から半径ぶん。
            val dist = sqrt(
                (b.centerX() - 160f / 2f) * (b.centerX() - 160f / 2f) +
                    (b.centerY() - cy) * (b.centerY() - cy)
            ) + b.width() / 2f
            assertTrue("dist=$dist r=$r", dist <= r)
        }
    }

    @Test
    fun theCircleArtShowsTheAlbumColoursThroughTheFrost() {
        // 弱いぼかしなら、外側の円にもジャケ写の色（青・黄・緑）が残る。
        val bitmap = M3Canvas.render(
            RuntimeEnvironment.getApplication(),
            m3Inputs(M3Design.CIRCLE_ART, showArtist = true, art = SampleArt.bitmap()),
            scale = 2f
        )
        assertNotNull(bitmap)
        var colored = 0
        var count = 0
        // 円の外周（ジャケ写の外側）を数点。
        for ((fx, fy) in listOf(
            0.14f to 0.50f, 0.86f to 0.50f, 0.50f to 0.12f, 0.28f to 0.30f, 0.72f to 0.70f
        )) {
            val x = (160f * 2f * fx).toInt()
            val y = (184f * 2f * fy).toInt()
            val c = bitmap.getPixel(x, y)
            val max = maxOf(Color.red(c), Color.green(c), Color.blue(c))
            val minc = minOf(Color.red(c), Color.green(c), Color.blue(c))
            if (max - minc > 14) colored++
            count++
        }
        assertTrue("colored=$colored/$count", colored >= 4)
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
        title = "ギターと孤独と蒼い惑星",
        artist = "結束バンド",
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
}
