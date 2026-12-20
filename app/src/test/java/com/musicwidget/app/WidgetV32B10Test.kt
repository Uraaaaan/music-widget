package com.musicwidget.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

/**
 * v3.2-bate10 の回帰テスト。
 *
 *  - 設定タブ直下は「対応アプリ → アプリテーマ → バグ報告・お問い合わせ → その他」の4項目
 *  - 「その他」に 準備 / 使い方 / リセット / プライバシー / 更新履歴 を集約し、戻ると「その他」へ
 *  - 切り替えアニメは ON / OFF のみ（速さの選択を廃止・0.7 秒固定）
 *  - 歌詞はサイズ別 map の updateAppWidget に戻した
 *  - フェードは bate7 相当の scale + alpha、サイズ差で止めない
 *  - Music Now 右下は 56dp の正円 FAB（アイコンのみ）
 *  - 共有シートでステータスバーの余白が消えない（systemBarsIgnoringVisibility）
 *  - 共有 Intent の clipData と読み取り許可（サムネイル表示）
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class WidgetV32B10Test {

    private val context: Context = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        WidgetPrefs.reset(context)
        NowPlaying.reset()
        WidgetTransition.resetForTest()
    }

    @After
    fun tearDown() {
        WidgetPrefs.reset(context)
        NowPlaying.reset()
        WidgetTransition.resetForTest()
    }

    // ---------------------------------------------------------- 設定の整理 --//

    @Test
    fun settingsTabHasOnlyTheTopLevelItems() {
        val src = File("src/main/java/com/musicwidget/app/MusicNowScreen.kt").readText()
        val tab = src.substringAfter("fun SettingsTab(").substringBefore("if (confirmInquiry) {")
        // v3.2-bate13: at Music（集計 ON/OFF）が加わり5項目。
        // v4.0-beta1.0: 言語が加わり6項目。
        val order = listOf(
            "R.string.players_label",
            "R.string.app_theme_label",
            "R.string.language_title",
            "R.string.at_music_label",
            "R.string.inquiry_title",
            "R.string.misc_title"
        )
        var last = -1
        for (key in order) {
            val at = tab.indexOf(key)
            assertTrue("設定タブに $key が無い", at >= 0)
            assertTrue("設定タブの並びが違う（$key）", at > last)
            last = at
        }
        assertEquals(
            "設定タブ直下が6項目になっていない",
            6,
            Regex("SheetItem\\(").findAll(tab).count()
        )
        for (moved in listOf("R.string.section_prepare", "R.string.steps_title", "R.string.reset_title")) {
            assertFalse("$moved が設定タブ直下に残っている", tab.contains(moved))
        }
    }

    @Test
    fun theOtherScreenOwnsPrepareUsageResetPrivacyAndUpdates() {
        val src = File("src/main/java/com/musicwidget/app/SettingsScreens.kt").readText()
        val other = src.substringAfter("private fun MiscDetail(")
            .substringBefore("// -------------------------------------------------- プライバシーポリシー --")
        // v3.3-beta7（本人指定）: 使い方 / ラボ / 更新履歴 / プライバシーポリシー / リセット。
        // v4.0-beta1.0: ラボの下に「すれ違い共有」が加わった。
        // 未許可のときだけ「準備」が先頭に残る。
        val order = listOf(
            "R.string.section_prepare" to "Route.PREPARE",
            "R.string.steps_title" to "Route.USAGE",
            "R.string.lab_title" to "Route.LAB",
            "R.string.proximity_title" to "Route.PROXIMITY",
            "R.string.updates_title" to "Route.UPDATES",
            "R.string.privacy_title" to "Route.PRIVACY",
            "R.string.reset_title" to "Route.RESET"
        )
        var last = -1
        for ((title, route) in order) {
            val at = other.indexOf(title)
            assertTrue("その他に $title が無い", at >= 0)
            assertTrue("その他の並びが違う（$title）", at > last)
            last = at
            assertTrue("$title が $route を開かない", other.contains(route))
        }
        assertEquals("その他の項目数が7つでない", 7, Regex("SheetItem\\(").findAll(other).count())
    }

    @Test
    fun backFromAChildOfTheOtherScreenReturnsToTheOtherScreen() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val state = AppState(activity)
        state.open(Route.MISC)
        state.open(Route.RESET)
        assertEquals(Route.RESET, state.route)
        state.back()
        assertEquals("リセットから「その他」へ戻らない", Route.MISC, state.route)
        state.back()
        assertEquals("「その他」からメインへ戻らない", Route.MAIN, state.route)
    }

    // ------------------------------------------------------ 切り替えアニメ --//

    @Test
    fun theTransitionCardIsOnlyAnOnOffSwitch() {
        val src = File("src/main/java/com/musicwidget/app/MainScreen.kt").readText()
        // v3.3-beta5: 独立したカードは廃止。フェードの設定は「表示」カードの
        // 最後（TransitionControls）にあり、まとめは表示カードの1行目に出す。
        val card = src.substringAfter("private fun TransitionControls(")
            .substringBefore("private fun LyricsControls(")
        assertTrue("フェードのスイッチが無い", card.contains("setFadeEnabled"))
        val title = src.substringAfter("private fun TitleCard(")
            .substringBefore("private fun TransitionControls(")
        assertTrue("閉じているときのまとめが「フェード」でない", title.contains("R.string.fade_on_short"))
        assertTrue("閉じているときのまとめが「フェードなし」でない", title.contains("R.string.fade_off_summary"))
        assertFalse("速さの選択（CompactSegment）が残っている", card.contains("CompactSegment"))
        assertFalse("速さの見出しが残っている", card.contains("fade_speed"))
        assertFalse("秒数の選択肢が残っている", card.contains("0.7秒"))
        // 「フェード ・ 0.7秒」のような複合のまとめになっていない。
        assertFalse(card.contains("fade_on_short\") + \" ・ \""))
        assertEquals(
            "0 のときも表示に使われる速さの選択肢が残っている",
            0,
            context.resources.getIdentifier("fade_speed_label", "string", context.packageName)
        )
        assertEquals(
            0,
            context.resources.getIdentifier("fade_speed_070", "string", context.packageName)
        )
    }

    @Test
    fun theFadeSpeedIsFixedAtSevenTenths() {
        WidgetPrefs.setFadeEnabled(context, true)
        assertEquals(270, WidgetPrefs.fadeDurationMs(context))
        // v3.2-bate15: フェードは 270ms（+100ms の後始末）。
        assertEquals(370L, WidgetTransition.fadeSettleDelayMs(context))
        assertEquals(R.id.widget_flipper_070, WidgetUpdater.fadeSlots().flipperId)
        assertEquals(R.id.widget_flipper_070, WidgetUpdater.fadeSlots(400).flipperId)
    }

    // ----------------------------------------------------------- 共有ボタン --//

    @Test
    fun theShareButtonIsACircleFloatingActionButtonWithTheIconOnly() {
        val root = File("src/main/java/com/musicwidget/app/AppRoot.kt").readText()
        // v3.2-bate15: ＋ と共有は同じ1個の土台（DockActionButton）。
        val share = root.substringAfter("private fun DockActionButton(")
            .substringBefore("fun ParallaxHost(")
        assertTrue("52dp の正円になっていない", share.contains("size(DOCK_ACTION_SIZE)"))
        assertTrue("アイコンが共有記号でない", share.contains("R.drawable.ic_share"))
        assertTrue("共有を呼んでいない", share.contains("state.shareMusicNow()"))
        assertFalse("「共有」の文字が残っている", share.contains("stringRes(R.string.share_card_action)"))
        assertFalse("横長のピル（padding(horizontal)）が残っている", share.contains("padding(horizontal"))
    }

    // ------------------------------------------------------- ステータスバー --//

    @Test
    fun theRootKeepsTheStatusBarSpaceWhenTheShareSheetOpens() {
        val root = File("src/main/java/com/musicwidget/app/AppRoot.kt").readText()
        assertTrue(
            "可視性を無視する systemBars insets を使っていない",
            root.contains("WindowInsets.systemBarsIgnoringVisibility")
        )
        assertFalse(
            "可視性で0になる WindowInsets.systemBars が残っている",
            root.contains("windowInsetsPadding(WindowInsets.systemBars)")
        )
    }

    // ------------------------------------------------------------- 共有 --//

    @Test
    fun theShareIntentCarriesClipDataAndReadPermissionOnBothIntents() {
        clearFileProviderCache()
        val file = File(context.cacheDir, "share/test.png")
        file.parentFile!!.mkdirs()
        file.writeBytes(byteArrayOf(1, 2, 3))
        val chooser = ShareCard.shareIntent(context, file)
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        assertTrue(
            "chooser に読み取り許可が無い",
            chooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0
        )
        assertNotNull("chooser に clipData が無い（プレビューが出ない）", chooser.clipData)
        assertEquals(1, chooser.clipData!!.itemCount)

        val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertNotNull(send)
        assertTrue(
            "send に読み取り許可が無い",
            send!!.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0
        )
        assertNotNull("send に clipData が無い", send.clipData)
        assertTrue(
            "send の clipData が共有した PNG でない",
            send.clipData!!.getItemAt(0).uri.toString().endsWith("test.png")
        )
        file.delete()
    }

    // ------------------------------------------------------- バージョン --//

    @Test
    fun theVersionIsTheCurrentBuild() {
        // v3.3-beta1: 版が上がっても、更新ダイアログの文面は現在の版のものを出す。
        assertEquals("4.0-beta1.0", BuildConfig.VERSION_NAME)
        assertEquals(70, BuildConfig.VERSION_CODE)
        // v3.2: 更新ダイアログ／更新履歴は v3.2 の内容を見る。
        val body = context.getString(R.string.update_32_changes)
        assertTrue(body.contains("at Music"))
        assertTrue(body.contains("新機能"))
        assertTrue(body.contains("プライバシー"))
        // v3.3-beta7: 更新履歴のサブタイトルは、いまの版を出す（固定の 3.2.2 をやめた）。
        assertEquals(
            "v" + BuildConfig.VERSION_NAME + " の変更点",
            context.getString(R.string.updates_subtitle, BuildConfig.VERSION_NAME)
        )
        assertTrue(context.getString(R.string.update_dialog_title, BuildConfig.VERSION_NAME).contains("v" + BuildConfig.VERSION_NAME))
    }

    /** サイズ別 map の歌詞更新用に、options を組み立てる（他テストと同じ形）。 */
    @Suppress("unused")
    private fun options(width: Int, height: Int): Bundle = Bundle().apply {
        putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, width)
        putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, width)
        putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, height)
        putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, height)
    }
    /**
     * Robolectric はテストメソッドごとにデータディレクトリを作り直すが、
     * FileProvider は解決済みのパスを static に覚えている。2つ以上のテストで
     * FileProvider を使うと、前のテストのディレクトリが残って
     * 「Failed to find configured root」になるため、毎回消してから使う。
     */
    private fun clearFileProviderCache() {
        try {
            val field = androidx.core.content.FileProvider::class.java
                .getDeclaredField("sCache")
            field.isAccessible = true
            (field.get(null) as? MutableMap<*, *>)?.clear()
        } catch (ignored: Throwable) {
            // 内部名が変わっても、テストを落とさない。
        }
    }

}
