package com.musicwidget.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3.1-beta5: 濃さは 0〜100%、彩度は 0〜300%。
 *
 * - 0% は完全な透明、100% でいちばん濃く塗る（beta4 の 0〜300% は本人の
 *   「濃さは100でいい、彩度が300」で戻した）。
 * - beta4 が保存した 100 超の値は 100 として読む（古い設定でも壊れない）。
 * - ぼかし V2 は削除。古い設定に `blur2` が残っていても V1 として描く。
 */
class DensityAndDesignsTest {

    @Test
    fun theDensitySliderIsBackToZeroToOneHundred() {
        assertEquals(0, WidgetPrefs.ALPHA_RANGE.first)
        assertEquals(100, WidgetPrefs.ALPHA_RANGE.last)
    }

    @Test
    fun densityTopsOutAtOneHundredPercent() {
        // 100% でアルファは上限。beta4 の 300% が残っていても同じ絵になる。
        // v3.1-beta7: 100% は **255（完全不透明）**。beta6 までは 242 で、
        // 壁紙がうっすら透けて「半透明」に見えていた。
        assertEquals(255, WidgetPrefs.alphaForPercent(100))
        assertEquals(WidgetPrefs.alphaForPercent(100), WidgetPrefs.alphaForPercent(300))
        // 90% はまだ少し透ける（100% だけが完全な塗りつぶし）。
        assertTrue(WidgetPrefs.alphaForPercent(90) < 255)
        assertTrue(WidgetPrefs.alphaForPercent(90) > 240)
        // 0% は完全な透明。
        assertEquals(0, WidgetPrefs.alphaForPercent(0))
        // v4.0-beta0.0: 100% 超の「色を沈める」計算（densityFactor/densityColor/
        // densityScrim）は恒等関数になっていたため削除した。
    }

    @Test
    fun theSaturationSliderGoesUpToThreeHundred() {
        assertEquals(0, WidgetPrefs.SATURATION_RANGE.first)
        assertEquals(300, WidgetPrefs.SATURATION_RANGE.last)
    }

    @Test
    fun stylesFixTheirOwnBackground() {
        // ぼかし V1 と 2色背景は、サイズに関係なく背景を固定する。
        assertEquals(M3Background.BLUR, M3Design.forcedBackground(M3Design.BLUR1, true))
        assertEquals(M3Background.BLUR, M3Design.forcedBackground(M3Design.BLUR1, false))
        assertEquals(M3Background.TWOTONE, M3Design.forcedBackground(M3Design.TWOTONE, true))
        assertEquals(M3Background.TWOTONE, M3Design.forcedBackground(M3Design.TWOTONE, false))
        // 円形の 1×X は標準レイアウト＋ぼかし（2×2 は円そのものが面）。
        assertEquals(M3Background.BLUR, M3Design.forcedBackground(M3Design.CIRCLE, true))
        assertEquals(null, M3Design.forcedBackground(M3Design.CIRCLE, false))
        // 標準はユーザーの背景色設定をそのまま使う。
        assertEquals(null, M3Design.forcedBackground(M3Design.CLASSIC, true))
    }

    @Test
    fun onlyRotatedAndCircularStylesUseTheCanvas() {
        // v3.1-beta5: ぼかし V1・2色背景・円形の 1×X は標準の XML レイアウト。
        assertTrue(!M3Design.isCanvas(M3Design.CLASSIC, true))
        assertTrue(!M3Design.isCanvas(M3Design.BLUR1, true))
        assertTrue(!M3Design.isCanvas(M3Design.TWOTONE, false))
        assertTrue(!M3Design.isCanvas(M3Design.CIRCLE, true))
        assertTrue(M3Design.isCanvas(M3Design.CIRCLE, false))
        assertTrue(M3Design.isCanvas(M3Design.VINYL, false))
    }

    @Test
    fun blur2FallsBackToBlur1() {
        // 削除したスタイル。保存値が残っていても描けること。
        assertEquals(M3Design.BLUR1, M3Design.normalize("blur2"))
        assertTrue(!M3Design.ALL.contains("blur2"))
        // blur2 は V1 に読み替わり、1×X でも V1 として描ける。
        assertEquals(M3Design.BLUR1, M3Design.resolve("blur2", 170f, true))
    }

    @Test
    fun circleAndVinylSizing() {
        // 円形は 1×X でも使える（1行の見た目で描く）。レコードは 2×2 だけ。
        assertEquals(M3Design.CIRCLE, M3Design.resolve(M3Design.CIRCLE, 340f, false))
        assertEquals(M3Design.CLASSIC, M3Design.resolve(M3Design.VINYL, 255f, true))
        assertEquals(M3Design.VINYL, M3Design.resolve(M3Design.VINYL, 170f, true))
        assertNotEquals(M3Design.CLASSIC, M3Design.normalize("vinyl"))
    }

    @Test
    fun theDiagonalStyleIsGoneForGood() {
        // v3.1-beta6: 斜めピルは機能ごと削除。古い設定は標準へ落ちる。
        assertTrue(!M3Design.ALL.contains("diagonal"))
        assertTrue(!M3Design.SQUARE_ONLY.contains("diagonal"))
        assertEquals(M3Design.CLASSIC, M3Design.normalize("diagonal"))
        assertEquals(M3Design.CLASSIC, M3Design.resolve("diagonal", 170f, true))
        assertTrue(!M3Design.isCanvas("diagonal", false))
        assertEquals(null, M3Design.forcedBackground("diagonal", false))
    }

    @Test
    fun transparentBackgroundIsAnOption() {
        assertTrue(M3Background.ALL.contains(M3Background.NONE))
        assertEquals(M3Background.NONE, M3Background.normalize("none"))
    }
}
