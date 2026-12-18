package com.musicwidget.app

import android.content.Context
import org.junit.After
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * v3.3.4 の描画系テスト（M3Canvas のキャッシュ経由で更新ドットが切り替わること）。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WidgetV334RenderTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        WidgetPrefs.reset(context)
        NowPlaying.reset()
        UpdateState.clear(context)
    }

    @After
    fun tearDown() {
        WidgetPrefs.reset(context)
        NowPlaying.reset()
        UpdateState.clear(context)
    }

    private fun inputs(updateAvailable: Boolean): M3Canvas.Inputs = M3Canvas.Inputs(
        design = M3Design.CLASSIC,
        widthDp = 160f,
        heightDp = 160f,
        twoRows = true,
        palette = M3Style.Palette(
            surface = 0xFFE8C66A.toInt(),
            onSurface = 0xFF1E1C22.toInt(),
            accent = 0xFF8A6B2E.toInt(),
            onAccent = 0xFFFFFFFF.toInt()
        ),
        bgSource = M3Background.DYNAMIC,
        manualColor = 0xFF6D4C9F.toInt(),
        container = M3Style.CONTAINER_CARD,
        artShape = M3Style.ART_SQUIRCLE,
        buttonShape = M3Style.BUTTON_CIRCLE,
        art = null,
        title = "曲",
        artist = "歌手",
        showArtist = true,
        playing = true,
        saturation = 1f,
        updateAvailable = updateAvailable
    )

    @Test
    fun canvasCacheSwitchesWhenTheUpdateDotToggles() {
        // 同じ入力（更新なし）はキャッシュから同じ Bitmap が返る。
        val a = M3Canvas.renderCached(context, inputs(false), 2f)
        val aAgain = M3Canvas.renderCached(context, inputs(false), 2f)
        assertSame("同じ入力でキャッシュが効いていない", a, aAgain)

        // 更新ありに切り替えると、古い（ドットなしの）キャッシュを返さない。
        val b = M3Canvas.renderCached(context, inputs(true), 2f)
        assertNotSame("updateAvailable を変えても古いキャッシュが返る", a, b)
        assertTrue(a.width == b.width && a.height == b.height)

        // 更新あり同士は同じ絵を共有し、更新なしへ戻すと元の絵に戻る。
        assertSame(b, M3Canvas.renderCached(context, inputs(true), 2f))
        assertSame(a, M3Canvas.renderCached(context, inputs(false), 2f))
    }
}
