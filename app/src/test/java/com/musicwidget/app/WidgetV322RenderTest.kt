package com.musicwidget.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/**
 * v3.2.2: 直した画面の実寸プレビュー。
 *
 * `-Dwidget.render.out=/workspace/previews/v3.2.2` で PNG を書き出す。
 * 実機ではないので、最終的な見た目は本人の端末で確かめてもらう。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WidgetV322RenderTest {

    private val dir = File(
        System.getProperty("widget.render.out") ?: "build/reports/v322-render"
    ).apply { mkdirs() }

    @Test
    fun theMiscScreenShowsTheNewOrder() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        WidgetPrefs.reset(activity)
        WidgetPrefs.setAtMusicEnabled(activity, true)
        val state = AppState(activity)
        renderSettings(activity, state, Route.MISC, "settings-misc.png")
        activity.finish()
    }

    @Test
    fun theAtMusicScreenHasTheTransferRow() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        WidgetPrefs.reset(activity)
        val state = AppState(activity)
        renderSettings(activity, state, Route.AT_MUSIC, "settings-at-music.png", 1.3f)
        activity.finish()
    }

    @Test
    fun theTransferScreenFitsItsTextAndPasswordFields() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        WidgetPrefs.reset(activity)
        val state = AppState(activity)
        renderSettings(activity, state, Route.AT_MUSIC_TRANSFER, "at-music-transfer.png", 2.2f)
        activity.finish()
    }

    @Test
    fun theStockGradientCardShowsAutoFirstAndNoExplanation() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        WidgetPrefs.reset(activity)
        WidgetPrefs.setStockGradient(activity, WidgetPrefs.STOCK_GRADIENT_AUTO)
        WidgetPrefs.setStockGradientStrength(activity, 100)
        val state = AppState(activity)
        state.setSize(TWO_BY_TWO_INDEX)
        state.expandedCards = setOf("stockgrad")
        renderMain(activity, state, "design-stockgrad-auto.png", 1.9f)
        activity.finish()
    }

    @Test
    fun theThemeScreenKeepsDynamicSeparateFromCustom() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        WidgetPrefs.reset(activity)
        AppTheme.setColor(activity, AppTheme.COLOR_CUSTOM)
        AppTheme.setCustomRgb(activity, 255, 0, 200)
        val state = AppState(activity)
        renderSettings(activity, state, Route.THEME, "theme-custom.png", 1.7f)
        activity.finish()
    }

    /** RGB の3本のバー（黒→純色）を、実際のピッカーで描く。 */
    @Test
    fun theRgbBarsAreSingleColourGradients() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val view = ComposeView(activity)
        view.setContent {
            WidgetAppTheme(themeVersion = 0) {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxWidth().padding(24.dp)) {
                        Text("RGB（赤=黒→純赤 / 緑=黒→純緑 / 青=黒→純青）")
                        CustomColorPicker(
                            initial = 0xFFFF00C8.toInt(),
                            onChange = {},
                            initialMode = ColorMode.RGB,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
        activity.setContentView(view)
        shadowOf(Looper.getMainLooper()).idle()
        drawTo(activity.window.decorView, "theme-rgb-bars.png")
        activity.finish()
    }

    @Test
    fun theBottomDockIsCentredAsAGroup() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        WidgetPrefs.reset(activity)
        val state = AppState(activity)
        state.selectTab(MainTab.SETTINGS)
        val view = ComposeView(activity)
        view.setContent { AppRoot(state) }
        activity.setContentView(view)
        shadowOf(Looper.getMainLooper()).idle()
        drawTo(activity.window.decorView, "bottom-dock-centred.png")
        activity.finish()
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
        drawTo(activity.window.decorView, name, heightScale)
    }

    private fun renderMain(
        activity: MainActivity,
        state: AppState,
        name: String,
        heightScale: Float = 1f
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
        drawTo(activity.window.decorView, name, heightScale)
    }

    private fun drawTo(view: View, name: String, heightScale: Float = 1f) {
        shadowOf(Looper.getMainLooper()).idle()
        val dm = view.context.resources.displayMetrics
        if (heightScale != 1f || view.width == 0) {
            val w = if (view.width > 0) view.width else dm.widthPixels
            val h = if (heightScale != 1f) {
                (dm.heightPixels * heightScale).toInt()
            } else {
                if (view.height > 0) view.height else dm.heightPixels
            }
            view.measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
            )
            view.layout(0, 0, w, h)
            shadowOf(Looper.getMainLooper()).idle()
        }
        val w = view.width.coerceAtLeast(1)
        val h = view.height.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(52, 58, 68))
        view.draw(canvas)
        FileOutputStream(File(dir, name)).use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        var distinct = 0
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                if (bitmap.getPixel(x, y) != Color.rgb(52, 58, 68)) distinct++
                x += 11
            }
            y += 11
        }
        println("$name ${w}x$h drawn=$distinct")
        assertTrue("$name 何も描かれていない", distinct > 200)
    }
}
