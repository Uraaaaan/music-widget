package com.musicwidget.app

import android.content.Context
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * v3.2.2: プライバシー・UI の確認。
 *
 * 仕様書の「プライバシー」8項目と、本人指定の画面の直し（並び・自動・説明文・
 * RGB バー・ダイナミックの見本・下部バーの中央寄せ）を、ソースと文字列から
 * 確かめる。実機の見た目は previews/v3.2.2 の画像で別途確認する。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AtMusicBackupPrivacyTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        MusicNowRepository.clear(context)
        WidgetPrefs.reset(context)
    }

    private fun source(name: String): String = File("src/main/java/com/musicwidget/app/$name").readText()

    // ------------------------------------------------------------ 暗号化 --

    @Test
    fun theTransferCodeDoesNotAddAnyNetworkSending() {
        val files = listOf(
            "AtMusicBackup.kt", "AtMusicBackupCrypto.kt", "AtMusicTransfer.kt",
            "AtMusicTransferUi.kt"
        ).joinToString("\n") { source(it) }
        for (forbidden in listOf("HttpURLConnection", "OkHttp", "Socket(", "URL(", "firebase", "Retrofit")) {
            assertFalse("独自の通信が入っている: $forbidden", files.contains(forbidden))
        }
    }

    @Test
    fun thePasswordIsNeverLoggedOrPersisted() {
        val code = listOf("AtMusicTransfer.kt", "AtMusicBackupCrypto.kt", "AtMusicTransferUi.kt")
            .joinToString("\n") { source(it) }
        assertFalse("パスワードをログに出している", code.contains("Log."))
        assertFalse(code.contains("putString(KEY_PASSWORD"))
        assertFalse(code.contains("password, password"))
        // 共有・受信で使う一時ファイルは暗号文だけ。平文 JSON をファイルに書かない。
        assertFalse(code.contains("writeText(json)"))
        assertFalse(code.contains("putString(\"monthsJson\""))
    }

    @Test
    fun theBackupExcludesWidgetThemeLyricsAndCrashData() {
        val code = source("AtMusicBackup.kt")
        assertTrue(code.contains("\"monthsJson\""))
        assertTrue(code.contains("\"lastActiveMonth\""))
        // 保存対象のキー（history）以外を足していない。
        val build = code.substringAfter("fun buildJson(").substringBefore("fun parse(")
        assertFalse(build.contains("widget_prefs"))
        assertFalse(build.contains("app_theme"))
        assertFalse(build.contains("lyrics"))
        assertFalse(build.contains("crash"))
        assertFalse(build.contains("LastTrack"))
        assertFalse(build.contains("albumArt"))
    }

    @Test
    fun copyingTheHistoryLeavesOtherPreferencesAlone() {
        WidgetPrefs.setAtMusicEnabled(context, true)
        WidgetPrefs.setStockGradient(context, WidgetPrefs.STOCK_GRADIENT_CUSTOM)
        AppTheme.setColor(context, AppTheme.COLOR_RED)
        AppTheme.setCustomRgb(context, 12, 34, 56)
        context.getSharedPreferences("lyrics_cooldown", Context.MODE_PRIVATE)
            .edit().putLong("until", 123_456L).apply()

        val snapshot = MusicNowRepository.exportForTransfer(context)
        assertTrue(MusicNowRepository.importForTransfer(context, snapshot.monthsJson, null))

        assertTrue(WidgetPrefs.atMusicEnabled(context))
        assertEquals(WidgetPrefs.STOCK_GRADIENT_CUSTOM, WidgetPrefs.stockGradient(context))
        assertEquals(AppTheme.COLOR_RED, AppTheme.color(context))
        assertEquals(12, AppTheme.customRgb(context)[0])
        assertEquals(
            123_456L,
            context.getSharedPreferences("lyrics_cooldown", Context.MODE_PRIVATE)
                .getLong("until", 0L)
        )
    }

    @Test
    fun theManifestKeepsItsBackupAndPermissionRules() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        // v3.3-beta1: at Music の再生履歴だけを対象に、自動バックアップを有効にした。
        assertTrue("allowBackup が true でない", manifest.contains("android:allowBackup=\"true\""))
        assertTrue(manifest.contains("android:dataExtractionRules=\"@xml/data_extraction_rules\""))
        assertTrue(manifest.contains("android:fullBackupContent=\"@xml/full_backup_content\""))
        // 新しい権限を足していない（INTERNET と通知だけ）。
        val permissions = Regex("<uses-permission android:name=\"([^\"]+)\"")
            .findAll(manifest).map { it.groupValues[1] }.toSet()
        assertEquals(
            setOf(
                "android.permission.INTERNET",
                "android.permission.POST_NOTIFICATIONS"
            ),
            permissions
        )
        // 受信の Intent フィルター（VIEW / SEND）と .atmusicbackup。
        assertTrue(manifest.contains("android.intent.action.VIEW"))
        assertTrue(manifest.contains("android.intent.action.SEND"))
        assertTrue(manifest.contains("application/vnd.com.musicwidget.atmusic-backup"))
        assertTrue(manifest.contains("pathPattern=\".*\\.atmusicbackup\""))
        // FileProvider は exported=false・grantUriPermissions=true のまま。
        val provider = manifest.substringAfter("<provider").substringBefore("</provider>")
        assertTrue(provider.contains("android:exported=\"false\""))
        assertTrue(provider.contains("android:grantUriPermissions=\"true\""))
    }

    // ------------------------------------------------------------- UI 文言 --

    @Test
    fun theTransferScreenUsesTheSpecifiedWording() {
        assertEquals(
            "at Musicの再生履歴を別の端末へ共有します。共有ボタンを押すとAndroid標準の共有画面が開きます。Quick Shareなどを使って近くの端末へ送信してください。",
            context.getString(R.string.at_music_transfer_intro_1)
        )
        assertEquals(
            "受信側では転送されたファイルをタップしてat Musicで開き、パスワードを入力すると履歴を引き継げます。",
            context.getString(R.string.at_music_transfer_intro_2)
        )
        assertEquals(
            "引き継ぐのはat Musicの再生履歴のみです。ウィジェットのデザインやアプリの設定などは引き継がれません。",
            context.getString(R.string.at_music_transfer_intro_3)
        )
        assertEquals(
            "バックアップはパスワードで暗号化されます。パスワードを忘れた場合は復元できません。パスワードは別の方法で受信側に伝えてください。",
            context.getString(R.string.at_music_transfer_intro_4)
        )
        assertEquals("別の端末へ共有", context.getString(R.string.at_music_transfer_share))
        assertEquals(
            "現在のat Musicの再生履歴を、バックアップファイルの内容で置き換えます。現在の履歴は上書きされ、元に戻せません。続行しますか？",
            context.getString(R.string.at_music_transfer_confirm_message)
        )
        assertEquals("置き換える", context.getString(R.string.at_music_transfer_confirm_replace))
        assertEquals("キャンセル", context.getString(R.string.at_music_transfer_cancel))
        assertEquals(
            "at Musicの再生履歴を引き継ぎました。",
            context.getString(R.string.at_music_transfer_done)
        )
    }

    @Test
    fun theTransferScreenIsInsideAtMusicSettings() {
        val settings = source("SettingsScreens.kt")
        // at Music の詳細画面から、引き継ぎの子画面へ遷移する。
        val atMusic = settings.substringAfter("private fun AtMusicDetail").substringBefore("private fun LabDetail")
        assertTrue(atMusic.contains("Route.AT_MUSIC_TRANSFER"))
        assertTrue(atMusic.contains("at_music_transfer_row_title"))
        assertTrue(settings.contains("Route.AT_MUSIC_TRANSFER -> AtMusicTransferDetail(state)"))
        val state = source("AppState.kt")
        assertTrue(state.contains("AT_MUSIC_TRANSFER(2)"))
        // ダイアログは AppRoot から出る（画面遷移に依存しない）。
        val root = source("AppRoot.kt")
        assertTrue(root.contains("BackupTransferDialogs(state)"))
    }

    @Test
    fun thePrivacyPolicyHasTheNewSectionAndDate() {
        val privacy = PrivacyPolicy.body(context)
        assertTrue(privacy.contains("1-7. at Musicの手動引き継ぎ"))
        // v3.3-beta5: 「（追記）」の重複見出しは、既存の3・4・5章へ統合した。
        assertFalse(privacy.contains("（追記）"))
        assertTrue(
            privacy.contains(
                "共有する再生履歴は、利用者が設定したパスワードを用いてAES-256-GCMで暗号化されます。"
            )
        )
        assertTrue(privacy.contains("パスワードを忘れた場合、開発者側でも復元できません。"))
        assertEquals("最終更新日：2026年12月20日", context.getString(R.string.privacy_updated))
    }

    @Test
    fun theReadmeExplainsTheTransfer() {
        val readme = File("../README.md").readText()
        for (phrase in listOf(
            "設定 > at Music > 引き継ぎ",
            "別の端末へ共有",
            "Quick Share",
            ".atmusicbackup",
            "AES-256-GCM",
            "置換",
            "パスワード"
        )) {
            assertTrue("README に「$phrase」が無い", readme.contains(phrase))
        }
    }

    // -------------------------------------------------- 本人指定の画面の直し --

    @Test
    fun miscItemsAreInTheSpecifiedOrder() {
        val settings = source("SettingsScreens.kt")
        val misc = settings.substringAfter("private fun MiscDetail").substringBefore("private fun PrivacyDetail")
        // v3.3-beta7: 本人の指定で 使い方 → ラボ → 更新履歴 → プライバシーポリシー → リセット。
        val order = listOf(
            "R.string.steps_title",
            "R.string.lab_title",
            "R.string.updates_title",
            "R.string.privacy_title",
            "R.string.reset_title"
        ).map { misc.indexOf(it) }
        assertTrue("「その他」の項目が欠けている: $order", order.all { it >= 0 })
        assertEquals(order.sorted(), order)
    }

    @Test
    fun theStockGradientHasAutoFirstAndNoExplanationText() {
        val prefs = source("WidgetPrefs.kt")
        assertTrue(prefs.contains("const val STOCK_GRADIENT_AUTO = \"auto\""))
        val list = prefs.substringAfter("val STOCK_GRADIENTS = listOf(").substringBefore(")")
        val order = listOf(
            "STOCK_GRADIENT_AUTO", "STOCK_GRADIENT_WHITE", "STOCK_GRADIENT_BLACK",
            "STOCK_GRADIENT_ALBUM", "STOCK_GRADIENT_CUSTOM"
        ).map { list.indexOf(it) }
        assertEquals(order.sorted(), order)
        assertTrue(order.all { it >= 0 })

        val screen = source("MainScreen.kt")
        val card = screen.substringAfter("private fun StockGradientCard").substringBefore("internal fun stockGradientStrengthText")
        // v3.2.2: カード内の説明文（stock_gradient_hint）を出さない。
        assertFalse("説明文が残っている", card.contains("R.string.stock_gradient_hint"))
        // 「自動」が最初の選択肢。
        assertTrue(card.indexOf("STOCK_GRADIENT_AUTO") < card.indexOf("STOCK_GRADIENT_WHITE"))
    }

    @Test
    fun theVeilStartsAboveTheTitleAndDensensDownwards() {
        // v3.3-beta1: 幕は 0.34 から（曲名の上半分が背景に埋もれないため）。
        assertEquals(0, TintInk.veilAlphaAt(0.34f, 242))
        assertTrue(TintInk.veilAlphaAt(0.5f, 242) >= 90)
        assertTrue(TintInk.veilAlphaAt(0.6f, 242) > TintInk.veilAlphaAt(0.5f, 242))
        assertTrue(TintInk.veilAlphaAt(0.75f, 242) > 130)
        assertEquals(242, TintInk.veilAlphaAt(1f, 242))
    }

    @Test
    fun theRgbBarsAreSingleColourGradients() {
        assertEquals(
            listOf(0xFF000000.toInt(), 0xFFFF0000.toInt()),
            ColorMath.channelStops(ColorMath.CHANNEL_RED, 0xFF00FF80.toInt())
        )
        assertEquals(
            listOf(0xFF000000.toInt(), 0xFF00FF00.toInt()),
            ColorMath.channelStops(ColorMath.CHANNEL_GREEN, 0xFFFF00FF.toInt())
        )
        assertEquals(
            listOf(0xFF000000.toInt(), 0xFF0000FF.toInt()),
            ColorMath.channelStops(ColorMath.CHANNEL_BLUE, 0xFFFFFF00.toInt())
        )
    }

    @Test
    fun theDynamicSwatchDoesNotFollowTheCustomColour() {
        val screen = source("SettingsScreens.kt")
        val swatch = screen.substringAfter("private fun ThemeSwatch").substringBefore("// ------------------------------------------------------------------ 準備")
        // ダイナミックの見本は system_accent（壁紙連動）から作り、scheme.primary を使わない。
        assertTrue(swatch.contains("system_accent1_200"))
        assertFalse(
            "ダイナミックの見本が選択中のテーマ色に引っ張られている",
            swatch.contains("sweepGradient(listOf(scheme.primary")
        )
        // カスタムの見本は保存している実の RGB。
        assertTrue(swatch.contains("AppTheme.customRgb(context)"))
    }

    @Test
    fun theBottomDockIsCentredAsOneGroup() {
        val root = source("AppRoot.kt")
        val dock = root.substringAfter("private fun BottomDock").substringBefore("private fun DockActionButton")
        assertTrue(dock.contains("Alignment.CenterHorizontally"))
        assertTrue(dock.contains("MainTabBar(state)"))
        assertTrue(dock.contains("DockActionButton(state"))
        // 以前の「左の領域で中央寄せ＋右端固定」の 80dp 余白は使わない。
        assertFalse(dock.contains("padding(end = 80.dp)"))
    }

    @Test
    fun theVersionAndUpdateTextMatchTheRelease() {
        // v3.3-beta7: 更新のお知らせは、いまの版の内容（起動時と更新履歴で共通）。
        assertEquals("4.0-beta1.0", BuildConfig.VERSION_NAME)
        assertEquals(70, BuildConfig.VERSION_CODE)
        val changes = context.getString(Changelog.latestRes())
        // v4.0-beta1.0: いまの版の変更点（機能追加）。
        assertTrue(changes.contains("デザインをまとめました"))
        assertTrue(changes.contains("すれ違い共有"))
        // v3.3.6 の文面も残っている。
        assertTrue(context.getString(Changelog.latestRes("3.3.6")).contains("楽天ミュージック"))
        // v3.3.5 の文面も残っている。
        assertTrue(context.getString(Changelog.latestRes("3.3.5")).contains("Apple Music"))
        // v3.3.4 の文面も残っている。
        assertTrue(context.getString(Changelog.latestRes("3.3.4")).contains("Material 3"))
        // v3.3.2 の文面も残っている。
        assertTrue(context.getString(Changelog.latestRes("3.3.2")).contains("集計から除外"))
        // v3.3.1 の文面も残っている。
        assertTrue(context.getString(Changelog.latestRes("3.3.1")).contains("歌詞が途中で固まる問題を修正しました"))
        // v3.3 の文面も残っている（beta7 の Changelog を壊していない）。
        val previous = context.getString(Changelog.latestRes("3.3"))
        assertTrue(previous.contains("全面ジャケット"))
        assertTrue(previous.contains("ラボ"))
        assertFalse("必須指定が付いている", changes.contains("[必須]"))
        assertFalse(changes.contains("[min:"))
        assertEquals(
            "**v" + BuildConfig.VERSION_NAME + "へ更新しました**",
            context.getString(R.string.update_dialog_title, BuildConfig.VERSION_NAME)
        )
    }
}
