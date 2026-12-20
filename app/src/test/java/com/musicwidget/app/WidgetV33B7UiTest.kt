package com.musicwidget.app

import android.os.Bundle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * v3.3-beta7: 本人の指定による設定画面の整理（9点）と、外部設定の標準化。
 *
 * 見た目の実寸は `WidgetV33B7RenderTest`（previews/v3.3-beta7）で確認する。
 * ここでは「決めたとおりの値・並び・導線になっているか」を確かめる。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WidgetV33B7UiTest {

    private val context: android.content.Context = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        WidgetPrefs.reset(context)
        AppTheme.reset(context)
    }

    private fun source(name: String): String =
        File("src/main/java/com/musicwidget/app/$name").readText()

    // ------------------------------------------- 3. 濃くする + 選択中 --//

    /**
     * 「テーマカラーを濃くする」ON のライトで、選択中の行は
     *  - 非選択の行（surfaceContainerHighest）より **暗い**
     *  - 文字（onSecondaryContainer）とのコントラスト比が **4.5:1 以上**
     * になること（以前は選択中の方が明るく薄く、逆転していた）。
     */
    @Test
    fun theDeepThemeSelectionIsDarkerThanTheRowWithEnoughContrast() {
        AppTheme.setMode(context, AppTheme.MODE_LIGHT)
        AppTheme.setDeep(context, true)
        for (color in listOf(
            AppTheme.COLOR_BLUE,
            AppTheme.COLOR_RED,
            AppTheme.COLOR_PURPLE,
            AppTheme.COLOR_GREEN,
            AppTheme.COLOR_MONO,
            AppTheme.COLOR_CUSTOM
        )) {
            AppTheme.setColor(context, color)
            val scheme = AppTheme.scheme(context, dark = false)
            val levels = AppTheme.surfaceLevels(scheme, dark = false, deep = true)
            val row = levels[4] // surfaceContainerHighest（非選択の行）
            val selected = scheme.secondaryContainer
            val ink = scheme.onSecondaryContainer
            assertTrue(
                "$color: 選択中が非選択の行より明るい（濃くすると逆転する）",
                AppTheme.luminance(selected) < AppTheme.luminance(row)
            )
            val contrast = TintInk.contrastRatio(ink, selected)
            assertTrue(
                "$color: 選択中の文字のコントラストが足りない（$contrast）",
                contrast >= 4.5f
            )
            // 選択中の背景は、非選択の行と色味でも分かる（同じ灰色ではない）。
            assertNotEquals(
                "$color: 選択中と行が同じ色",
                row,
                selected
            )
        }
    }

    /** ダークの「濃く」は、これまでどおり選択中が行より明るい（M3 の向き）。 */
    @Test
    fun theDeepDarkSelectionStaysBrighterThanTheRow() {
        AppTheme.setMode(context, AppTheme.MODE_DARK)
        AppTheme.setDeep(context, true)
        AppTheme.setColor(context, AppTheme.COLOR_BLUE)
        val scheme = AppTheme.scheme(context, dark = true)
        val levels = AppTheme.surfaceLevels(scheme, dark = true, deep = true)
        assertTrue(
            "ダークで選択中が行より暗い",
            AppTheme.luminance(scheme.secondaryContainer) > AppTheme.luminance(levels[4])
        )
        assertTrue(TintInk.contrastRatio(scheme.onSecondaryContainer, scheme.secondaryContainer) >= 4.5f)
    }

    // ------------------------------------- 1. 全面ジャケットの設定整理 --//

    @Test
    fun theFullCoverExplanationsAreGoneAndTheShrinkLabelIsShort() {
        val screen = source("MainScreen.kt")
        for (gone in listOf(
            "R.string.full_cover_title_hint",
            "R.string.full_cover_fit_all_hint",
            "R.string.full_cover_shrink_hint"
        )) {
            assertFalse("$gone の説明文が残っている", screen.contains(gone))
        }
        assertEquals(
            "少し小さく表示する",
            context.getString(R.string.full_cover_shrink_label)
        )
        // 「ジャケット全体を表示」を ON にしたときだけ出す。
        val card = screen.substringAfter("if (M3Design.showsFullCoverTitle(design)) {")
            .substringBefore("M3SectionLabel(stringRes(R.string.m3_color_label))")
        val fitAllAt = card.indexOf("R.string.full_cover_fit_all_label")
        val gateAt = card.indexOf("if (look.fullCoverFitAll) {")
        val shrinkAt = card.indexOf("R.string.full_cover_shrink_label")
        assertTrue("「ジャケット全体を表示」が無い", fitAllAt >= 0)
        assertTrue("「ジャケット全体を表示」の ON 判定が無い", gateAt > fitAllAt)
        assertTrue("「少し小さく表示する」が ON 判定の外にある", shrinkAt > gateAt)
    }

    // -------------------------------------------------- 2. 歌詞カード --//

    @Test
    fun theLyricsCardIsIndependentAndHoldsEveryLyricsSetting() {
        val screen = source("MainScreen.kt")
        assertTrue("独立した歌詞カードが無い", screen.contains("private fun LyricsCard("))
        assertEquals("歌詞", context.getString(R.string.lyrics_card_title))
        // One UI / M3 のどちらの並びにも歌詞カードがある。
        val branches = screen.substringAfter("if (style == WidgetUpdater.Style.ONE_UI) {")
            .substringBefore("Spacer(Modifier.height(8.dp))")
        assertEquals(
            "One UI / M3 の両方に歌詞カードが無い",
            2,
            Regex("LyricsCard\\(").findAll(branches).count()
        )
        // 歌詞の設定はカードの中だけ（表示カードには置かない）。
        val title = screen.substringAfter("private fun TitleCard(")
            .substringBefore("private fun TransitionControls(")
        assertFalse("表示カードに歌詞が残っている", title.contains("LyricsControls(state, look)"))
    }

    // ---------------------------------------- 4. ポップアップの戻る --//

    @Test
    fun everyDialogSwallowsTheBackGestureSoTheScreenStays() {
        for (file in listOf(
            "SettingsScreens.kt",
            "MusicNowScreen.kt",
            "UpdateNotice.kt",
            "AtMusicTransferUi.kt"
        )) {
            val text = source(file)
            assertTrue("$file に BackHandler が無い", text.contains("BackHandler"))
        }
        // 問い合わせの確認ダイアログは「ダイアログだけ閉じる」。
        val now = source("MusicNowScreen.kt")
        val inquiry = now.substringAfter("if (confirmInquiry) {").substringBefore("AlertDialog(")
        assertTrue("問い合わせの戻るがダイアログを閉じない", inquiry.contains("BackHandler { confirmInquiry = false }"))
        val settings = source("SettingsScreens.kt")
        val settingsInquiry = settings.substringAfter("if (confirmInquiry) {").substringBefore("AlertDialog(")
        assertTrue(
            "設定の問い合わせの戻るがダイアログを閉じない",
            settingsInquiry.contains("BackHandler { confirmInquiry = false }")
        )
        // 強制アップデートは閉じない（受け止めるだけ）。
        val forced = source("UpdateNotice.kt").substringAfter("fun ForcedUpdateDialog(")
            .substringBefore("AlertDialog(")
        assertTrue("強制アップデートの戻るが閉じてしまう", forced.contains("BackHandler { }"))
    }

    // -------------------------------------------- 5. 外部設定の標準化 --//

    @Test
    fun remoteConfigIsStandardAndHasNoSettingsScreen() {
        assertTrue("外部設定が常に有効になっていない", RemoteConfigManager.isEnabled(context))
        for (gone in listOf(
            "Route.REMOTE_CONFIG",
            "RemoteConfigScreen",
            "fun updateRemoteConfig("
        )) {
            for (file in File("src/main/java/com/musicwidget/app").listFiles().orEmpty()) {
                if (file.extension != "kt") continue
                assertFalse(
                    "${file.name} に $gone が残っている",
                    file.readText().contains(gone)
                )
            }
        }
        // AppState の切り替えも廃止（WidgetPrefs には旧値の読み書きだけを残す）。
        assertFalse(
            "AppState に外部設定の ON/OFF が残っている",
            source("AppState.kt").contains("fun setRemoteConfigEnabled(")
        )
        assertFalse(
            "RemoteConfigManager に ON/OFF が残っている",
            source("RemoteConfigManager.kt").contains("fun setEnabled(")
        )
        // 「（試験的機能）」の表記は消す。
        val strings = File("src/main/res/values/strings.xml").readText()
        assertFalse(
            "全面ジャケットに（試験的機能）の説明が残っている",
            strings.contains("design_full_cover_hint")
        )
        assertTrue("全面ジャケットの名前が無い", strings.contains("<string name=\"design_full_cover\">"))
        // バージョン確認と同時に自動取得する。
        val appState = source("AppState.kt")
        assertTrue(
            "バージョン確認で自動取得していない",
            appState.substringAfter("fun checkForUpdates()").substringBefore("private val")
                .contains("fetchRemoteConfigInBackground()")
        )
    }

    // --------------------------------------------- 6. 「その他」の並び --//

    @Test
    fun theOtherScreenIsInTheSpecifiedOrder() {
        val settings = source("SettingsScreens.kt")
        val misc = settings.substringAfter("private fun MiscDetail(")
            .substringBefore("private fun PrivacyDetail(")
        val order = listOf(
            "R.string.steps_title",
            "R.string.lab_title",
            "R.string.updates_title",
            "R.string.privacy_title",
            "R.string.reset_title"
        ).map { misc.indexOf(it) }
        assertTrue("「その他」の項目が欠けている: $order", order.all { it >= 0 })
        assertEquals("「その他」の並びが違う: $order", order.sorted(), order)
    }

    // ---------------------------------------------- 7. 更新履歴の内容 --//

    @Test
    fun theUpdateHistoryAndTheLaunchNoticeUseTheSameLatestChangelog() {
        // v3.3.1: いまの版（3.3.1）は専用の文面、3.3 と beta7 は従来どおり。
        assertEquals(
            "いまの版の変更点を指していない",
            R.string.update_331_changes,
            Changelog.latestRes("3.3.1")
        )
        // v3.3.5: いまの版は 3.3.5 の文面（3.3.4 以前の文面は版を指定したときだけ）。
        assertEquals(R.string.update_40b1_changes, Changelog.latestRes())
        assertEquals(R.string.update_334_changes, Changelog.latestRes("3.3.4"))
        assertEquals(R.string.update_333_changes, Changelog.latestRes("3.3.3"))
        assertEquals(R.string.update_332_changes, Changelog.latestRes("3.3.2"))
        assertEquals(R.string.update_33_changes, Changelog.latestRes("3.3"))
        assertEquals(R.string.update_33b7_changes, Changelog.latestRes("3.3-beta7"))
        assertFalse(
            "v3.2.2 の文面が残っている",
            source("SettingsScreens.kt").contains("R.string.update_322_changes")
        )
        assertTrue(
            "更新履歴が Changelog を見ていない",
            source("SettingsScreens.kt").contains("Changelog.latestRes()")
        )
        assertTrue(
            "起動時のお知らせが Changelog を見ていない",
            source("UpdateNotice.kt").contains("Changelog.latestRes()")
        )
        // 中身が空でない（実機で「出ない」ことが無いように）。
        val changes = context.getString(Changelog.latestRes())
        // v4.0-beta1.0: 機能追加の整理版（いまの版の変更点）。
        assertTrue(changes.contains("デザインをまとめました"))
        assertTrue(changes.contains("すれ違い共有"))
        // v3.3-beta7: 「その他」のサブタイトルも版を固定しない。
        val subtitle = context.getString(R.string.updates_subtitle, BuildConfig.VERSION_NAME)
        assertEquals("v4.0-beta1.0 の変更点", subtitle)
        assertFalse(
            "サブタイトルが v3.2.2 のまま",
            subtitle.contains("3.2.2")
        )
    }

    // ---------------------------------------- 8. at Music の白いカード --//

    @Test
    fun theAtMusicCollectCardUsesTheSameWhiteAsTheTransferRow() {
        val settings = source("SettingsScreens.kt")
        val atMusic = settings.substringAfter("private fun AtMusicDetail(")
            .substringBefore("private fun LabDetail(")
        val card = atMusic.substringAfter("R.string.at_music_collect_label")
            .substringBefore("SwitchRow(")
        val surfaceBefore = atMusic.substringBefore("R.string.at_music_collect_label")
            .substringAfterLast("Surface(")
        assertTrue(
            "「聴いた曲を集計」が白いカード（surfaceContainerLowest）でない",
            surfaceBefore.contains("surfaceContainerLowest")
        )
        assertTrue("カードの対応が取れない", card.isNotEmpty())
    }

    // ------------------------------------ 9. 表示モード切替で画面維持 --//

    @Test
    fun changingTheThemeModeKeepsTheOpenScreen() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val state = AppState(activity)
        state.selectTab(MainTab.SETTINGS)
        state.open(Route.THEME)
        assertEquals(Route.THEME, state.route)
        val saved = Bundle()
        state.saveUiState(saved)

        // recreate() 相当: 保存値から作り直す。
        val restored = AppState(activity, saved)
        assertEquals("タブが戻っていない", MainTab.SETTINGS, restored.tab)
        assertEquals("画面が戻っていない", Route.THEME, restored.route)

        // 2段目（その他 → 更新履歴）から戻ると、その他へ戻る。
        state.back()
        state.open(Route.MISC)
        state.open(Route.UPDATES)
        val deepSaved = Bundle()
        state.saveUiState(deepSaved)
        val deepRestored = AppState(activity, deepSaved)
        assertEquals(Route.UPDATES, deepRestored.route)
        deepRestored.back()
        assertEquals("戻る履歴が戻っていない", Route.MISC, deepRestored.route)

        // 新規起動（保存値なし）は、これまでどおりデザインから。
        assertEquals(MainTab.DESIGN, AppState(activity).tab)
        assertEquals(Route.MAIN, AppState(activity).route)
        activity.finish()
    }

    // ---------------------------------------------- 外部設定の自動取得 --//

    @Test
    fun theAutomaticFetchIsRecordedEvenWhenItFails() {
        RemoteConfigManager.clear(context)
        assertFalse(
            "取得に失敗したのに成功扱い",
            RemoteConfigManager.autoCheck(
                context,
                1_000L,
                object : RemoteConfigRepository.Fetcher {
                    override fun get(url: String, maxBytes: Int) =
                        RemoteConfigRepository.FetchResult(false, RemoteConfigStatus.FETCH_FAILED)
                }
            )
        )
        // 失敗も「試行した」として残す（起動のたびに再通信しない）。
        assertEquals(1_000L, WidgetPrefs.remoteConfigLastAttempt(context))
        assertFalse(
            "失敗直後に再通信している",
            RemoteConfigManager.autoCheck(
                context,
                2_000L,
                object : RemoteConfigRepository.Fetcher {
                    override fun get(url: String, maxBytes: Int) =
                        RemoteConfigRepository.FetchResult(false, RemoteConfigStatus.FETCH_FAILED)
                }
            )
        )
        // 完全初期化はこの記録も消す。
        RemoteConfigManager.clear(context)
        assertEquals(0L, WidgetPrefs.remoteConfigLastAttempt(context))
    }

    /** 色の比較用（使っていない色でも落ちないこと）。 */
    @Test
    fun theDeepThemeColorsStayOpaque() {
        AppTheme.setMode(context, AppTheme.MODE_LIGHT)
        AppTheme.setDeep(context, true)
        val scheme = AppTheme.scheme(context, dark = false)
        assertEquals(0xFF, (scheme.secondaryContainer ushr 24) and 0xFF)
        assertEquals(0xFF, (scheme.onSecondaryContainer ushr 24) and 0xFF)
    }
}
