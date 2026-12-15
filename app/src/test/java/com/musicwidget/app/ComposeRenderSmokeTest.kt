package com.musicwidget.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.io.FileOutputStream

/**
 * v3.1.1: Compose の画面（更新のお知らせ・その他・プライバシーポリシー・使い方）を
 * Robolectric で実際に組成して実寸で描く。
 *
 * 文字の見切れ・行間・カードの重なりを、実物のピクセルで確かめるためのもの。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ComposeRenderSmokeTest {

    private val dir = File(
        System.getProperty("widget.render.out") ?: "build/reports/compose-render"
    ).apply { mkdirs() }

    @Test
    fun theUpdateDialogComposesAndShowsTheChangeList() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        WidgetPrefs.reset(activity)
        WidgetPrefs.setLastSeenVersionCode(activity, 35)

        activity.setContent {
            WidgetAppTheme(themeVersion = 0) {
                UpdateNoticeDialog(showing = true, onDismiss = {})
            }
        }
        // v3.2-bate8: 全体のテストを続けて走らせると、LaunchedEffect の
        // 再コンポーズが1回の idle で終わらないことがある（ダイアログが出ない）。
        // v3.3-beta2: 全体のテストを続けて走らせると、1回の idle では
        // LaunchedEffect が終わらずダイアログが出ないことがある。出るまで待つ。
        // v3.3-beta4: 全テストを続けて走らせたとき、Compose の
        // LaunchedEffect が数フレーム遅れて走ることがある（待ちが足りず
        // 「ダイアログが出ていない」で落ちていた）。短い待ちを挟んで、
        // 出るまで最大 3 秒だけ待つ（出ないままなら失敗にする）。
        var dialog: android.app.Dialog? = null
        val deadline = System.currentTimeMillis() + 3_000L
        while (dialog == null && System.currentTimeMillis() < deadline) {
            repeat(6) { shadowOf(Looper.getMainLooper()).idle() }
            dialog = ShadowDialog.getLatestDialog()
            if (dialog == null) Thread.sleep(50)
        }

        // Compose は TextView を作らず、AlertDialog は別ウィンドウに出る。
        // Robolectric の最新ダイアログの decorView を実寸で描く。
        assertNotNull("ダイアログが出ていない", dialog)
        val decor = dialog!!.window!!.decorView
        val dm = activity.resources.displayMetrics
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.AT_MOST)
        )
        decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
        shadowOf(Looper.getMainLooper()).idle()
        drawTo(decor, "update-dialog.png")
    }

    @Test
    fun theMiscPrivacyAndUsageScreensFitTheirText() {
        val screens = listOf(
            "misc" to Route.MISC,
            "privacy" to Route.PRIVACY,
            "updates" to Route.UPDATES,
            "usage" to Route.USAGE,
            "players" to Route.PLAYERS
        )
        for ((name, route) in screens) {
            // 画面ごとに新しい Activity を作る（前の内容が残らないように）。
            val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
            val activity = controller.get()
            WidgetPrefs.reset(activity)
            val state = AppState(activity)
            val view = androidx.compose.ui.platform.ComposeView(activity)
            view.setContent {
                WidgetAppTheme(themeVersion = 0) {
                    Surface(Modifier.fillMaxSize()) {
                        SettingsScreen(state, route)
                    }
                }
            }
            activity.setContentView(view)
            shadowOf(Looper.getMainLooper()).idle()
            val decor = activity.window.decorView
            decor.measure(
                View.MeasureSpec.makeMeasureSpec(activity.resources.displayMetrics.widthPixels, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(activity.resources.displayMetrics.heightPixels, View.MeasureSpec.EXACTLY)
            )
            decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
            shadowOf(Looper.getMainLooper()).idle()
            drawTo(decor, "settings-$name.png")
        }
    }

    @Test
    fun theSettingsSheetShowsTheMiscParent() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        WidgetPrefs.reset(activity)
        val state = AppState(activity)
        state.sheetOpen = true
        activity.setContent {
            WidgetAppTheme(themeVersion = 0) {
                SettingsSheet(state)
            }
        }
        // v3.3-beta4: 更新ダイアログと同じく、出るまで最大 3 秒だけ待つ。
        var sheet: android.app.Dialog? = null
        val deadline = System.currentTimeMillis() + 3_000L
        while (sheet == null && System.currentTimeMillis() < deadline) {
            repeat(6) { shadowOf(Looper.getMainLooper()).idle() }
            sheet = ShadowDialog.getLatestDialog()
            if (sheet == null) Thread.sleep(50)
        }
        val dialog = sheet
        assertNotNull("シートが出ていない", dialog)
        val decor = dialog!!.window!!.decorView
        val dm = activity.resources.displayMetrics
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY)
        )
        decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
        shadowOf(Looper.getMainLooper()).idle()
        drawTo(decor, "settings-sheet.png")
    }

    /** v3.2: 「更新があります」を押したときに出る更新ポップアップ（太字対応）。 */
    @Test
    fun theUpdateAvailableDialogFitsWithBold() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        activity.setContent {
            WidgetAppTheme(themeVersion = 0) {
                UpdateAvailableDialog(
                    update = UpdateInfo(
                        "v3.2",
                        "3.2",
                        "【必須】\n・**One UI 2×3・2×4 の歌詞**を現在行だけに\n・**at Music の Doze 集計**を改善",
                        UpdateChecker.RELEASES_URL
                    ),
                    currentVersion = "3.1.4",
                    onDismiss = {}
                )
            }
        }
        repeat(3) { shadowOf(Looper.getMainLooper()).idle() }
        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull("更新ダイアログが出ていない", dialog)
        val decor = dialog!!.window!!.decorView
        val dm = activity.resources.displayMetrics
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.AT_MOST)
        )
        decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
        shadowOf(Looper.getMainLooper()).idle()
        drawTo(decor, "update-available-dialog.png")
    }

    /**
     * v3.2: 文字色・切り替え・ぼかし具合・歌詞の設定が、実際にどう並ぶか。
     * 「項目ごちゃついてるのいや」に合わせて、歌詞の取得元は ON のときだけ出す。
     */
    @Test
    fun theV32B5SettingsCardsFit() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        WidgetPrefs.reset(activity)
        WidgetPrefs.setShowLyrics(activity, true)
        WidgetPrefs.setTextInk(activity, WidgetPrefs.INK_WHITE)
        WidgetPrefs.setFadeEnabled(activity, true)
        val state = AppState(activity)
        state.expandedCards = setOf("text", "transition", "lyrics")
        state.setSize(4)
        renderMain(activity, state, "v32b5-settings-cards.png")
    }

    /** v3.2: One UI の背景カード（濃さ・彩度・ぼかし具合）。 */
    @Test
    fun theV32BackgroundSettingsFit() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        WidgetPrefs.reset(activity)
        WidgetPrefs.setBgMode(activity, WidgetPrefs.BG_ALBUM)
        WidgetPrefs.setAlphaPercent(activity, 100)
        WidgetPrefs.setBlurPercent(activity, 40)
        val state = AppState(activity)
        state.expandedCards = setOf("bg")
        state.setSize(4)
        renderMain(activity, state, "v32-settings-background-blur.png")
    }

    /**
     * v3.2-bate2: 歌詞の「タイミング微調整」スライダーが、取得元の下にどう並ぶか。
     * −0.5 秒にしておき、値の表示とスライダーの位置を実寸で確かめる。
     */
    @Test
    fun theV32B2LyricOffsetSliderFits() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        WidgetPrefs.reset(activity)
        WidgetPrefs.setShowLyrics(activity, true)
        WidgetPrefs.setLyricOffsetTenths(activity, -5)
        WidgetPrefs.setFadeEnabled(activity, true)
        val state = AppState(activity)
        state.expandedCards = setOf("lyrics")
        state.setSize(4)
        renderMain(activity, state, "v32b5-settings-lyric-offset.png")
    }

    /**
     * v3.2-bate4: 対応アプリの並び。オンにしている2つが上に、残りは
     * アルファベット順（最後に五十音のボカコレ）で並ぶこと。
     */
    @Test
    fun thePlayersScreenPutsTheEnabledAppsFirst() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        WidgetPrefs.reset(activity)
        for (pkg in NowPlaying.SUPPORTED_PACKAGES) {
            WidgetPrefs.setPlayerEnabled(
                activity, pkg,
                pkg == NowPlaying.APPLE_MUSIC_PACKAGE || pkg == NowPlaying.BOKACOLLE_PACKAGE
            )
        }
        val state = AppState(activity)
        val view = androidx.compose.ui.platform.ComposeView(activity)
        view.setContent {
            WidgetAppTheme(themeVersion = 0) {
                Surface(Modifier.fillMaxSize()) {
                    SettingsScreen(state, Route.PLAYERS)
                }
            }
        }
        activity.setContentView(view)
        shadowOf(Looper.getMainLooper()).idle()
        val decor = activity.window.decorView
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(
                activity.resources.displayMetrics.widthPixels, View.MeasureSpec.EXACTLY
            ),
            View.MeasureSpec.makeMeasureSpec(
                activity.resources.displayMetrics.heightPixels, View.MeasureSpec.EXACTLY
            )
        )
        decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
        shadowOf(Looper.getMainLooper()).idle()
        drawTo(decor, "settings-players-order.png")
    }

    private fun renderMain(activity: MainActivity, state: AppState, name: String) {
        val view = androidx.compose.ui.platform.ComposeView(activity)
        view.setContent {
            WidgetAppTheme(themeVersion = 0) {
                Surface(Modifier.fillMaxSize()) {
                    MainScreen(state)
                }
            }
        }
        activity.setContentView(view)
        shadowOf(Looper.getMainLooper()).idle()
        val decor = activity.window.decorView
        val dm = activity.resources.displayMetrics
        // 設定カードは画面より長いので、スクロールした中身まで見えるよう
        // 縦に長く測って1枚に収める（プレビュー確認用）。
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(
                (dm.heightPixels * 1.55f).toInt(), View.MeasureSpec.EXACTLY
            )
        )
        decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
        shadowOf(Looper.getMainLooper()).idle()
        drawTo(decor, name)
    }

    private fun drawTo(view: View, name: String) {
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
        println("$name ${w}x${h} drawn=$distinct")
        assertTrue("$name 何も描かれていない", distinct > 200)
    }
}
