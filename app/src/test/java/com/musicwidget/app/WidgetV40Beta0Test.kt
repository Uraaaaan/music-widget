package com.musicwidget.app

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * v4.0-beta0.0: 機能追加なしのコード整理版の回帰テスト。
 *
 *  - versionCode 69 / versionName "4.0-beta0.0" と Changelog の対応
 *  - 削除したデッドコード・未使用リソース・古い移行処理が復活していないこと
 *  - 整理後も主要な設定の読み書きが安全にフォールバックすること
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WidgetV40Beta0Test {

    private val context: Context
        get() = RuntimeEnvironment.getApplication()

    private fun source(name: String): String =
        File("src/main/java/com/musicwidget/app/$name").readText()

    // ---------------------------------------------------------------- 版 --//

    @Test
    fun versionIsFourZeroBetaZero() {
        assertEquals("4.0-beta1.0", BuildConfig.VERSION_NAME)
        assertEquals(70, BuildConfig.VERSION_CODE)
        assertEquals(R.string.update_40b1_changes, Changelog.latestRes())
        assertEquals(R.string.update_336_changes, Changelog.latestRes("3.3.6"))
        // 旧版の文面はそのまま残っている。
        assertEquals(R.string.update_335_changes, Changelog.latestRes("3.3.5"))
        // v4.0-beta1.0 で版が上がったため、いまの版の文面は update_40b1_changes。
        val text = context.getString(R.string.update_40b0_changes)
        assertTrue(text.contains("変更点"))
        assertFalse("内部の検証状況を書いている", text.contains("テスト") || text.contains("検証"))
        val latest = context.getString(Changelog.latestRes())
        assertTrue(latest.contains("すれ違い共有"))
        assertFalse("内部の検証状況を書いている", latest.contains("テスト") || latest.contains("検証"))
        val gradle = File("build.gradle.kts").let { if (it.isFile) it else File("app/build.gradle.kts") }
            .readText()
        assertTrue(gradle.contains("versionCode = 70"))
        assertTrue(gradle.contains("versionName = \"4.0-beta1.0\""))
    }

    // -------------------------------------------------- デッドコードの削除 --//

    @Test
    fun removedDeadCodeDoesNotComeBack() {
        val expressive = source("ExpressiveComponents.kt")
        assertFalse(expressive.contains("fun MorphIconButton("))
        assertFalse(expressive.contains("fun FloatingIsland("))
        assertFalse(expressive.contains("fun SizeChip("))
        assertTrue("MainTabBar は残っている", expressive.contains("fun MainTabBar("))

        assertFalse(source("DeveloperOptions.kt").contains("fun currentChallenge("))
        assertFalse(source("GlassStyle.kt").contains("GLASS_AUTO"))
        assertFalse(source("M3Canvas.kt").contains("fun drawCircleScrim("))
        assertFalse("重複した averageLuminance が残っている", source("M3Canvas.kt").contains("fun averageLuminance("))
        assertTrue(source("M3Canvas.kt").contains("WidgetBackground.averageLuminance("))
        assertFalse(source("Shapes.kt").contains("fun scallopPath("))
        assertTrue("Shapes.drawShape は残っている", source("Shapes.kt").contains("fun drawShape("))
        assertFalse(source("WidgetUpdater.kt").contains("fun hideFadeOverlay"))
        assertFalse(source("WidgetUpdater.kt").contains("PROGRESS_MAX_RETRIES"))
        assertFalse(source("WidgetTransition.kt").contains("fun settleAfterFade("))
        assertFalse(source("AnnouncementGate.kt").contains("fun bodySegments("))
        assertFalse(source("AnnouncementGate.kt").contains("sealed interface BodySegment"))
        assertTrue(source("AnnouncementGate.kt").contains("fun annotatedBody("))
    }

    // ---------------------------------------------- 未使用リソースの削除 --//

    @Test
    fun unusedResourcesAreGone() {
        val strings = File("src/main/res/values/strings.xml").readText()
        for (name in listOf(
            "title_lines_changed", "progress_hint", "design_classic_hint", "design_vinyl_hint",
            "m3_changed", "shape_changed", "update_322_changes", "lyric_anim_label"
        )) {
            assertFalse("未使用の文字列が残っている: $name", strings.contains("name=\"$name\""))
        }
        val styles = File("src/main/res/values/styles.xml").readText()
        for (name in listOf("SectionTitle", "BodyText", "RowLabel", "AppChip", "RgbLabel", "AppCard", "IslandToggle", "SizeChip")) {
            assertFalse("未使用のスタイルが残っている: $name", styles.contains("style name=\"$name\""))
        }
        assertFalse(File("src/main/res/color/island_toggle_bg.xml").exists())
        assertFalse(File("src/main/res/color/island_toggle_text.xml").exists())
        assertFalse("mipmap-anydpi-v26 が残っている", File("src/main/res/mipmap-anydpi-v26").exists())
        assertTrue(File("src/main/res/mipmap-anydpi/ic_launcher.xml").isFile)
    }

    // -------------------------------------------- 古い移行処理の整理 --//

    @Test
    fun oldMigrationCodeIsGone() {
        val prefs = source("WidgetPrefs.kt")
        for (gone in listOf(
            "fun migrate(", "migrateGlass", "fun densityFactor(", "fun densityColor(",
            "fun densityScrim(", "TRANSITION_STEPS_LEGACY", "fun setFadeDurationMs(",
            "fun setInterludeDetection(", "fun interludeDetection(", "fun setOneUiShape(",
            "KEY_FADE_MS", "KEY_INTERLUDE_DETECT", "KEY_ONEUI_GLASS", "KEY_ONEUI_SHAPE",
            "BG_SOLID", "BG_TRANSPARENT"
        )) {
            assertFalse("古い移行処理が残っている: $gone", prefs.contains(gone))
        }
        assertFalse(source("Lyrics.kt").contains("cleanLegacy"))
        assertFalse(source("Lyrics.kt").contains("WidgetPrefs.interludeDetection"))
        assertFalse(source("RemoteConfigManager.kt").contains("generation = \"legacy\""))
        assertFalse(source("WidgetApp.kt").contains("cleanLegacy"))
    }

    @Test
    fun prefsFallBackSafelyForOldValues() {
        WidgetPrefs.reset(context)

        // 未知の bg_mode（旧 transparent/solid を含む）は標準へ落ち、setBgMode は弾く。
        WidgetPrefs.store(context).edit().putString("bg_mode", "solid").commit()
        assertEquals(WidgetPrefs.BG_TRANSLUCENT, WidgetPrefs.bgMode(context))
        WidgetPrefs.setBgMode(context, "transparent")
        assertEquals(WidgetPrefs.BG_TRANSLUCENT, WidgetPrefs.bgMode(context))

        // 旧 steps は「切り替えなし」に落ちる。
        WidgetPrefs.store(context).edit().putString("bg_transition", "steps").commit()
        assertEquals(WidgetPrefs.TRANSITION_NONE, WidgetPrefs.transition(context))

        // One UI の形は常に標準。フェードの速さは常に 270ms。
        WidgetPrefs.store(context).edit().putString("oneui_shape", OneUiShape.ROUND).commit()
        assertEquals(OneUiShape.STANDARD, WidgetPrefs.oneUiShape(context))
        WidgetPrefs.store(context).edit().putInt("fade_duration_ms", 1000).commit()
        assertEquals(270, WidgetPrefs.fadeDurationMs(context))

        // 未知の質感・色は既定値へ落ちる。
        WidgetPrefs.store(context).edit().putString("oneui_texture", "unknown").putString("oneui_tone", "unknown").commit()
        assertEquals(GlassStyle.TEXTURE_GLASS, WidgetPrefs.oneUiTexture(context))
        assertEquals(GlassStyle.TONE_AUTO, WidgetPrefs.oneUiTone(context))
    }

    @Test
    fun nullSafeFallbacksStayIntact() {
        // 使われていない確認: お知らせの「詳細を見る」URL は引き続き許可ホストだけ。
        assertNull(AnnouncementGate.safeUrl("http://github.com/x"))
        assertNull(AnnouncementGate.safeUrl("https://evil.example.com/x"))
        assertEquals("https://github.com/x", AnnouncementGate.safeUrl("https://github.com/x"))
    }
}
