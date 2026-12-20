package com.musicwidget.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.session.PlaybackState
import android.os.SystemClock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.Random

/**
 * v4.0-beta1.0: 機能追加版の回帰テスト。
 *
 *  - 版（4.0-beta1.0 / versionCode 70）と更新履歴
 *  - デザイン選択カード（M3 / Others の分類、One UI 系・円形・レコード・全面は Others）
 *  - おやすみタイマー（純粋関数・保存・期限到達 / 曲数到達で一時停止）
 *  - 多言語（言語の対応・日本語以外では歌詞まわりを非表示）
 *  - アルバムカラー連動
 *  - すれ違い共有（プロトコルの純粋関数・権限・既定 OFF・プライバシー）
 *  - for Tab ウィジェット（プロバイダ・レイアウト・日本語時のみ歌詞）
 *  - プライバシーポリシーと実装の一致
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WidgetV40Beta1Test {

    private val context: Context
        get() = RuntimeEnvironment.getApplication()

    private fun source(name: String): String =
        File("src/main/java/com/musicwidget/app/$name").readText()

    @After
    fun tearDown() {
        WidgetPrefs.reset(context)
        SleepTimer.cancel(context)
        ProximityShare.clearAll(context)
        AppLanguage.setSetting(context, AppLanguage.JA)
        SleepTimer.pauseAction = { MediaActionReceiver.pauseForSleepTimer(it) }
        NowPlaying.reset()
    }

    // ---------------------------------------------------------------- 版 --//

    @Test
    fun versionIsFourZeroBetaOne() {
        assertEquals("4.0-beta1.0", BuildConfig.VERSION_NAME)
        assertEquals(70, BuildConfig.VERSION_CODE)
        assertEquals(R.string.update_40b1_changes, Changelog.latestRes())
        assertEquals(R.string.update_40b0_changes, Changelog.latestRes("4.0-beta0.0"))
        assertEquals(R.string.update_336_changes, Changelog.latestRes("3.3.6"))
        val latest = context.getString(R.string.update_40b1_changes)
        assertTrue(latest.contains("すれ違い共有"))
        assertTrue(latest.contains("おやすみタイマー"))
        assertFalse("内部の検証状況を書いている", latest.contains("テスト") || latest.contains("検証"))
        val gradle = File("build.gradle.kts").let { if (it.isFile) it else File("app/build.gradle.kts") }
            .readText()
        assertTrue(gradle.contains("versionCode = 70"))
        assertTrue(gradle.contains("versionName = \"4.0-beta1.0\""))
    }

    // ------------------------------------------------------- デザイン統合 --//

    @Test
    fun designChoicesAreClassifiedIntoM3AndOthers() {
        assertEquals(
            listOf("m3_classic", "m3_blur1", "m3_twotone"),
            DESIGN_CHOICES_M3.map { it.id }
        )
        assertTrue(DESIGN_CHOICES_M3.all { it.style == WidgetUpdater.Style.M3 })
        val othersIds = DESIGN_CHOICES_OTHERS.map { it.id }
        assertEquals(
            listOf("oneui_standard", "oneui_album", "m3_circle", "m3_circle_art", "m3_vinyl", "m3_full_cover"),
            othersIds
        )
        // One UI 系は Others（両方とも ONE_UI で背景だけ違う）。
        assertEquals(WidgetUpdater.Style.ONE_UI, DESIGN_CHOICES_OTHERS.first { it.id == "oneui_standard" }.style)
        assertEquals(WidgetPrefs.BG_TRANSLUCENT, DESIGN_CHOICES_OTHERS.first { it.id == "oneui_standard" }.oneUiBg)
        assertEquals(WidgetUpdater.Style.ONE_UI, DESIGN_CHOICES_OTHERS.first { it.id == "oneui_album" }.style)
        assertEquals(WidgetPrefs.BG_ALBUM, DESIGN_CHOICES_OTHERS.first { it.id == "oneui_album" }.oneUiBg)
        // 円形・レコード・全面も Others。
        for (id in listOf("m3_circle", "m3_circle_art", "m3_vinyl", "m3_full_cover")) {
            val c = DESIGN_CHOICES_OTHERS.first { it.id == id }
            assertEquals(WidgetUpdater.Style.M3, c.style)
            assertEquals(DESIGN_GROUP_OTHERS, c.group)
        }
        // いまの選択から項目を逆引きできる。
        assertEquals("m3_classic", selectedDesignChoiceId(WidgetUpdater.Style.M3, M3Design.CLASSIC, WidgetPrefs.BG_TRANSLUCENT))
        assertEquals("m3_twotone", selectedDesignChoiceId(WidgetUpdater.Style.M3, M3Design.TWOTONE, WidgetPrefs.BG_TRANSLUCENT))
        assertEquals("m3_vinyl", selectedDesignChoiceId(WidgetUpdater.Style.M3, M3Design.VINYL, WidgetPrefs.BG_TRANSLUCENT))
        assertEquals("m3_full_cover", selectedDesignChoiceId(WidgetUpdater.Style.M3, M3Design.FULL_COVER, WidgetPrefs.BG_TRANSLUCENT))
        assertEquals("oneui_standard", selectedDesignChoiceId(WidgetUpdater.Style.ONE_UI, M3Design.CLASSIC, WidgetPrefs.BG_TRANSLUCENT))
        assertEquals("oneui_album", selectedDesignChoiceId(WidgetUpdater.Style.ONE_UI, M3Design.CLASSIC, WidgetPrefs.BG_ALBUM))
    }

    @Test
    fun designTabKeepsBaseCardsAndSwitchesDynamically() {
        val main = source("MainScreen.kt")
        // 大きな One UI / Material 3 の切替は廃止し、「デザイン / カスタム」に置き換えた。
        assertFalse("旧 StyleSwitch が残っている", main.contains("fun StyleSwitch("))
        assertTrue(main.contains("DesignModeSwitch("))
        assertTrue(main.contains("DesignPickerCard(state, look)"))
        assertTrue(main.contains("CustomDesignComingSoon()"))
        // 既存のアコーディオンカードは残っている（基幹UIの維持）。
        for (card in listOf(
            "OneUiDesignCard(", "OneUiGlassCard(", "M3DesignCard(", "M3ShapeCard(",
            "TitleCard(", "LyricsCard(", "ExpandableCard("
        )) {
            assertTrue("既存カードが消えている: $card", main.contains(card))
        }
        // 歌詞カードは日本語選択時のみ。
        assertTrue(main.contains("if (AppLanguage.lyricsVisible(context)) {"))
        // デザイン選択カードの分類タブと Coming soon。
        val picker = source("DesignPicker.kt")
        for (key in listOf(
            "design_group_m3", "design_group_others", "design_coming_soon",
            "DESIGN_MODE_DESIGN", "DESIGN_MODE_CUSTOM", "selectOneUiDesign", "selectM3Design"
        )) {
            assertTrue("DesignPicker に $key が無い", picker.contains(key))
        }
        // 系統（style）は保存され、起動時に復元する。
        val state = source("AppState.kt")
        assertTrue(state.contains("WidgetPrefs.widgetStyle(activity)"))
        assertTrue(state.contains("WidgetPrefs.setWidgetStyle("))
    }

    @Test
    fun widgetStylePrefsRoundTripAndReset() {
        assertEquals(WidgetPrefs.STYLE_ONE_UI, WidgetPrefs.widgetStyle(context))
        WidgetPrefs.setWidgetStyle(context, WidgetPrefs.STYLE_M3)
        assertEquals(WidgetPrefs.STYLE_M3, WidgetPrefs.widgetStyle(context))
        WidgetPrefs.setWidgetStyle(context, "broken")
        assertEquals(WidgetPrefs.STYLE_ONE_UI, WidgetPrefs.widgetStyle(context))
        WidgetPrefs.setWidgetStyle(context, WidgetPrefs.STYLE_M3)
        WidgetPrefs.reset(context)
        assertEquals(WidgetPrefs.STYLE_ONE_UI, WidgetPrefs.widgetStyle(context))
    }

    // ----------------------------------------------------- おやすみタイマー --//

    @Test
    fun sleepTimerPureLogic() {
        assertEquals(1, SleepTimer.clampMinutes(0))
        assertEquals(SleepTimer.MAX_MINUTES, SleepTimer.clampMinutes(100_000))
        assertEquals(7, SleepTimer.clampTracks(7))
        assertEquals(1, SleepTimer.clampTracks(-5))
        // 期限ちょうどで期限切れ。
        val now = 10_000L
        val deadline = SleepTimer.deadlineFor(now, 15)
        assertEquals(now + 15 * 60_000L, deadline)
        val minutes = SleepTimer.State(SleepTimer.MODE_MINUTES, deadlineMs = deadline)
        assertTrue(minutes.active)
        assertFalse(SleepTimer.expired(minutes, deadline - 1))
        assertTrue(SleepTimer.expired(minutes, deadline))
        assertEquals(60_000L, SleepTimer.remainingMs(minutes, deadline - 60_000L))
        assertEquals("1:00", SleepTimer.formatRemaining(60_000L))
        assertEquals("1:00:00", SleepTimer.formatRemaining(3_600_000L))
        assertEquals("0:00", SleepTimer.formatRemaining(-1L))
        assertFalse(SleepTimer.State().active)
        // 「あと◯曲」: 同じ曲の再通知では減らず、曲が変わると1つ減る。
        val tracks = SleepTimer.State(SleepTimer.MODE_TRACKS, remainingTracks = 2, totalTracks = 2)
        assertFalse(SleepTimer.onTrackKey(tracks, "A", "A").pause)
        assertEquals(2, SleepTimer.onTrackKey(tracks, "A", "A").state.remainingTracks)
        val first = SleepTimer.onTrackKey(tracks, "A", "B")
        assertEquals(1, first.state.remainingTracks)
        assertFalse(first.pause)
        val second = SleepTimer.onTrackKey(first.state, "B", "C")
        assertTrue(second.pause)
        assertFalse(second.state.active)
        // タイマー開始時に曲が分からなかった場合、最初の1曲は数えない。
        val unknown = SleepTimer.onTrackKey(tracks, "", "A")
        assertEquals(2, unknown.state.remainingTracks)
        assertFalse(unknown.pause)
    }

    @Test
    fun sleepTimerStartsAndStopsPlayback() {
        val paused = mutableListOf<Long>()
        SleepTimer.pauseAction = { paused.add(System.currentTimeMillis()) }

        // あと15分。
        SleepTimer.startMinutes(context, 15, nowMs = 1_000L)
        val st = SleepTimer.state(context)
        assertEquals(SleepTimer.MODE_MINUTES, st.mode)
        assertEquals(1_000L + 15 * 60_000L, st.deadlineMs)
        assertFalse("期限前は止めない", SleepTimer.onTick(context, nowMs = 1_000L + 14 * 60_000L, playing = true))
        assertTrue(paused.isEmpty())
        assertTrue("期限で一時停止する", SleepTimer.onTick(context, nowMs = 1_000L + 15 * 60_000L, playing = true))
        assertEquals(1, paused.size)
        assertFalse("止めたらタイマーは消える", SleepTimer.isActive(context))

        // あと2曲。
        NowPlaying.reset()
        NowPlaying.title = "Example Song"
        NowPlaying.artist = "Example Artist"
        SleepTimer.startTracks(context, 2)
        assertEquals(2, SleepTimer.state(context).remainingTracks)
        assertFalse(SleepTimer.onTrackChanged(context))
        assertEquals("同じ曲では減らない", 2, SleepTimer.state(context).remainingTracks)
        NowPlaying.title = "Example Song Two"
        assertFalse(SleepTimer.onTrackChanged(context))
        assertEquals(1, SleepTimer.state(context).remainingTracks)
        NowPlaying.title = "Example Song Three"
        assertTrue("2曲目の切り替わりで一時停止", SleepTimer.onTrackChanged(context))
        assertEquals(2, paused.size)
        assertFalse(SleepTimer.isActive(context))

        SleepTimer.cancel(context)
        assertFalse(SleepTimer.isActive(context))
    }

    @Test
    fun sleepTimerHooksIntoListener() {
        val listener = source("MusicNotificationListener.kt")
        assertTrue(listener.contains("SleepTimer.onTick(this@MusicNotificationListener)"))
        assertTrue(listener.contains("SleepTimer.onTrackChanged(this@MusicNotificationListener)"))
        assertTrue(listener.contains("SleepTimer.isActive(this)"))
        assertTrue(source("MediaActionReceiver.kt").contains("fun pauseForSleepTimer("))
        // ヘッダー右上（バージョンの右隣）にボタン。
        assertTrue(source("MainScreen.kt").contains("SleepTimerHeaderButton(state)"))
        assertTrue(source("AppRoot.kt").contains("SleepTimerDialog(state)"))
    }

    // ------------------------------------------------------------- 多言語 --//

    @Test
    fun languageMappingAndLyricsVisibility() {
        assertEquals(AppLanguage.JA, AppLanguage.mapSystemLanguage("ja"))
        assertEquals(AppLanguage.EN, AppLanguage.mapSystemLanguage("en"))
        assertEquals(AppLanguage.ZH, AppLanguage.mapSystemLanguage("zh"))
        assertEquals(AppLanguage.KO, AppLanguage.mapSystemLanguage("ko"))
        assertEquals("未対応の言語は英語扱い", AppLanguage.EN, AppLanguage.mapSystemLanguage("fr"))
        assertEquals(AppLanguage.EN, AppLanguage.mapSystemLanguage(null))

        // 既定は日本語（これまでと同じ表示）。Robolectric は ja-rJP に固定。
        assertEquals(AppLanguage.JA, AppLanguage.setting(context))
        assertEquals(AppLanguage.JA, AppLanguage.effectiveLanguage(context))
        assertTrue(AppLanguage.isJapanese(context))
        assertTrue(AppLanguage.lyricsVisible(context))
        // 端末に合わせる: OS が日本語なので日本語のまま。
        AppLanguage.setSetting(context, AppLanguage.SYSTEM)
        assertEquals(AppLanguage.JA, AppLanguage.effectiveLanguage(context))
        assertTrue(AppLanguage.lyricsVisible(context))

        for (lang in listOf(AppLanguage.EN, AppLanguage.ZH, AppLanguage.KO)) {
            AppLanguage.setSetting(context, lang)
            assertEquals(lang, AppLanguage.effectiveLanguage(context))
            assertFalse(AppLanguage.isJapanese(context))
            assertFalse("日本語以外では歌詞を表示しない: $lang", AppLanguage.lyricsVisible(context))
        }
        AppLanguage.setSetting(context, AppLanguage.JA)
        assertTrue(AppLanguage.lyricsVisible(context))
        // 不正な値は保存しない（直前の設定のまま）。保存領域に壊れた値があれば日本語へ戻す。
        AppLanguage.setSetting(context, "xx")
        assertEquals(AppLanguage.JA, AppLanguage.setting(context))
        context.applicationContext
            .getSharedPreferences("app_language", Context.MODE_PRIVATE)
            .edit().putString("language", "broken").commit()
        assertEquals(AppLanguage.JA, AppLanguage.setting(context))
        AppLanguage.setSetting(context, AppLanguage.JA)
    }

    @Test
    fun localizedContextUsesSelectedLanguage() {
        AppLanguage.setSetting(context, AppLanguage.EN)
        val en = AppLanguage.localized(context)
        assertEquals("Design", en.getString(R.string.design_picker_title))
        assertEquals("Sleep timer", en.getString(R.string.sleep_timer_title))
        AppLanguage.setSetting(context, AppLanguage.ZH)
        val zh = AppLanguage.localized(context)
        assertEquals("设计", zh.getString(R.string.design_picker_title))
        AppLanguage.setSetting(context, AppLanguage.KO)
        val ko = AppLanguage.localized(context)
        assertEquals("디자인", ko.getString(R.string.design_picker_title))
        AppLanguage.setSetting(context, AppLanguage.JA)
        assertEquals("デザイン", AppLanguage.localized(context).getString(R.string.design_picker_title))
        // 端末に合わせる（このテストは ja-rJP）は日本語のまま。
        AppLanguage.setSetting(context, AppLanguage.SYSTEM)
        assertEquals("デザイン", AppLanguage.localized(context).getString(R.string.design_picker_title))
        // 後続テストへ漏れないよう既定（日本語）に戻す。
        AppLanguage.setSetting(context, AppLanguage.JA)
    }

    @Test
    fun lyricsAreHiddenEverywhereWhenNotJapanese() {
        // ウィジェット・プレビュー・取得・タブウィジェットのすべてが言語を見る。
        assertTrue(source("WidgetUpdater.kt").contains("AppLanguage.lyricsVisible(context)"))
        assertTrue(source("WidgetPreviewView.kt").contains("AppLanguage.lyricsVisible(context)"))
        val lyrics = source("Lyrics.kt")
        assertTrue(lyrics.contains("!WidgetPrefs.showLyrics(context) || !AppLanguage.lyricsVisible(context)"))
        assertTrue(source("TabWidgetUpdater.kt").contains("AppLanguage.lyricsVisible(context)"))
        // 設定値が ON でも日本語以外なら歌詞は出さない。
        WidgetPrefs.setShowLyrics(context, true)
        AppLanguage.setSetting(context, AppLanguage.EN)
        assertFalse(AppLanguage.lyricsVisible(context))
        assertNull(LyricsRepository.currentWindow(context, 3))
        AppLanguage.setSetting(context, AppLanguage.JA)
        assertTrue(AppLanguage.lyricsVisible(context))
        // 言語の設定画面とルートがある。
        assertTrue(source("AppState.kt").contains("LANGUAGE(1)"))
        assertTrue(source("SettingsScreens.kt").contains("Route.LANGUAGE -> LanguageDetail(state)"))
        assertTrue(source("LanguageSettings.kt").contains("AppLanguage.setting(context)"))
        val activity = source("MainActivity.kt")
        assertTrue(activity.contains("override fun attachBaseContext(newBase: Context)"))
        assertTrue(activity.contains("AppLanguage.localized(newBase)"))
    }

    @Test
    fun localizedResourceFilesExist() {
        val root = File("src/main/res")
        for ((dir, expected) in listOf(
            "values-en" to "Design",
            "values-zh-rCN" to "设计",
            "values-ko" to "디자인"
        )) {
            val f = File(root, "$dir/strings.xml")
            assertTrue("$dir が無い", f.isFile)
            val text = f.readText()
            assertTrue("$dir に design_picker_title が無い", text.contains("name=\"design_picker_title\""))
            assertTrue("$dir の訳が違う", text.contains(">$expected<"))
            for (key in listOf("sleep_timer_title", "proximity_title", "language_title", "design_group_others")) {
                assertTrue("$dir に $key が無い", text.contains("name=\"$key\""))
            }
        }
    }

    // -------------------------------------------------------- アルバムカラー --//

    @Test
    fun albumColorThemeSeedAndSignal() {
        assertTrue(AppTheme.COLORS.contains(AppTheme.COLOR_ALBUM))
        assertEquals(AppTheme.ALBUM_FALLBACK_SEED, albumThemeSeed(null))
        val art = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
        art.eraseColor(Color.rgb(230, 60, 70))
        val seed = albumThemeSeed(art)
        assertNotEquals("ジャケットから色を取れていない", AppTheme.ALBUM_FALLBACK_SEED, seed)
        AppTheme.setColor(context, AppTheme.COLOR_ALBUM)
        assertEquals(AppTheme.COLOR_ALBUM, AppTheme.color(context))
        assertNull("アルバムカラーは種を固定しない（ジャケットから取る）", AppTheme.seed(context))
        val before = AlbumThemeSignal.version
        AlbumThemeSignal.bump()
        assertEquals(before + 1, AlbumThemeSignal.version)
        val theme = source("ComposeTheme.kt")
        assertTrue(theme.contains("AppTheme.COLOR_ALBUM"))
        assertTrue(theme.contains("animateColorAsState"))
        assertTrue(source("NowPlaying.kt").contains("AlbumThemeSignal.bump()"))
        assertTrue(source("SettingsScreens.kt").contains("AppTheme.COLOR_ALBUM"))
    }

    // ------------------------------------------------------- すれ違い共有 --//

    @Test
    fun proximityProtocolRoundTrip() {
        val random = Random(42)
        val ephemeral = ProximityProtocol.randomEphemeral(random)
        assertEquals(ProximityProtocol.EPHEMERAL_BYTES, ephemeral.size)
        val tag = ProximityProtocol.trackTag("Example Song", "Example Artist")
        assertEquals(ProximityProtocol.TRACK_BYTES, tag.size)
        val encoded = ProximityProtocol.encode(ephemeral, tag)
        assertNotNull(encoded)
        assertEquals(ProximityProtocol.PAYLOAD_SIZE, encoded!!.size)
        val decoded = ProximityProtocol.decode(encoded)
        assertNotNull(decoded)
        assertEquals(ProximityProtocol.VERSION, decoded!!.version)
        assertEquals(ProximityProtocol.codeFor(decoded.ephemeralId), ProximityProtocol.codeFor(ephemeral.joinToString("") { "%02x".format(it) }))
        // 曲名・アーティスト名そのものは含まれない（13バイトだけ）。
        val rawText = encoded.toString(Charsets.ISO_8859_1)
        assertFalse(rawText.contains("Example"))
        // 長さ・版が違うものは読まない。
        assertNull(ProximityProtocol.decode(ByteArray(3)))
        assertNull(ProximityProtocol.decode(null))
        val wrongVersion = encoded.copyOf().also { it[0] = 2 }
        assertNull(ProximityProtocol.decode(wrongVersion))
        // 曲タグは同じ曲なら同じ、違う曲なら違う。
        assertTrue(ProximityProtocol.trackTag("Example Song", "Example Artist").contentEquals(tag))
        assertFalse(ProximityProtocol.trackTag("Example Song 2", "Example Artist").contentEquals(tag))
        assertFalse(ProximityProtocol.trackTag("Example Song", "Example Artist 2").contentEquals(tag))
        // 短縮コードは4文字。
        assertEquals(4, ProximityProtocol.codeFor("abcdef0123456789").length)
        assertEquals("ABCD", ProximityProtocol.codeFor("abcdef0123456789"))
        assertEquals("----", ProximityProtocol.codeFor(""))
    }

    @Test
    fun proximityRotationExpiryAndEncounters() {
        assertTrue(ProximityProtocol.shouldRotate(0L, 1_000L))
        assertFalse(ProximityProtocol.shouldRotate(1_000L, 1_000L + ProximityProtocol.ROTATE_MS - 1))
        assertTrue(ProximityProtocol.shouldRotate(1_000L, 1_000L + ProximityProtocol.ROTATE_MS))
        val now = 1_000_000L
        val old = ProximityProtocol.Encounter("AAAA", "11223344", now - ProximityProtocol.ENCOUNTER_TTL_MS - 1)
        val fresh = ProximityProtocol.Encounter("BBBB", "11223344", now - 1_000L)
        assertTrue(ProximityProtocol.isExpired(old, now))
        assertFalse(ProximityProtocol.isExpired(fresh, now))
        assertEquals(listOf(fresh), ProximityProtocol.prune(listOf(old, fresh), now))
        // 同じ短縮コード＋タグの再検出は時刻だけ新しくする（増やさない）。
        val again = ProximityProtocol.addEncounter(listOf(fresh), fresh.copy(seenAtMs = now), now)
        assertEquals(1, again.size)
        assertEquals(now, again.first().seenAtMs)
        // 最大50件。
        var list = emptyList<ProximityProtocol.Encounter>()
        for (i in 0 until 60) {
            list = ProximityProtocol.addEncounter(
                list,
                ProximityProtocol.Encounter("%04X".format(i), "0000000$i".takeLast(8), now + i * 10_000L),
                now + i * 10_000L + 50
            )
        }
        assertEquals(ProximityProtocol.MAX_ENCOUNTERS, list.size)
        // 保存形式の往復。
        val parsed = ProximityProtocol.parseEncounters(ProximityProtocol.formatEncounters(list))
        assertEquals(list, parsed)
        assertEquals(ProximityProtocol.MAX_ENCOUNTERS, ProximityShare.MAX_ENCOUNTERS)
        assertEquals(24 * 60 * 60 * 1000L, ProximityShare.ENCOUNTER_TTL_MS)
    }

    @Test
    fun proximityIsOffByDefaultAndPrivacySafe() {
        assertFalse("すれ違い共有の既定は OFF", ProximityShare.isEnabled(context))
        assertEquals(
            setOf("android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_ADVERTISE"),
            ProximityShare.requiredPermissions().toSet()
        )
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android.permission.BLUETOOTH_SCAN"))
        assertTrue(manifest.contains("android:usesPermissionFlags=\"neverForLocation\""))
        assertTrue(manifest.contains("android.permission.BLUETOOTH_ADVERTISE"))
        assertFalse("位置情報権限を要求しない", manifest.contains("ACCESS_FINE_LOCATION"))
        assertFalse(manifest.contains("ACCESS_COARSE_LOCATION"))
        assertFalse("旧 Bluetooth 権限も要求しない", manifest.contains("android.permission.BLUETOOTH\""))
        // 名前は必ず「すれ違い共有」。
        assertEquals("すれ違い共有", context.getString(R.string.proximity_title))
        val src = source("ProximityShare.kt")
        // 端末固有ID・位置情報・端末名を送らない/保存しない。
        assertFalse(src.contains("Settings.Secure"))
        assertFalse(src.contains("ANDROID_ID"))
        assertFalse(src.contains("getSerial"))
        assertFalse(src.contains("LocationManager"))
        assertFalse(src.contains("setIncludeDeviceName(true)"))
        assertTrue(src.contains("setIncludeDeviceName(false)"))
        assertTrue(src.contains("ROTATE_MS"))
        // 設定画面は「その他」から開ける。
        assertTrue(source("SettingsScreens.kt").contains("Route.PROXIMITY"))
        assertTrue(source("AppState.kt").contains("PROXIMITY(2)"))
        assertTrue(source("ProximityShareUi.kt").contains("rememberLauncherForActivityResult"))
        assertTrue(source("ProximityShareUi.kt").contains("proximity_permission_needed"))
    }

    // --------------------------------------------------- for Tab ウィジェット --//

    @Test
    fun tabWidgetIsWiredUp() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:name=\".TabMusicWidgetProvider\""))
        assertTrue(manifest.contains("android:resource=\"@xml/music_widget_tab_info\""))
        val info = File("src/main/res/xml/music_widget_tab_info.xml").readText()
        assertTrue(info.contains("android:targetCellWidth=\"4\""))
        assertTrue(info.contains("android:targetCellHeight=\"2\""))
        assertTrue(info.contains("android:resizeMode=\"horizontal|vertical\""))
        // RemoteViews に使えるクラスだけ（LinearLayout / ImageView / ImageButton / TextView / ProgressBar）。
        val layout = File("src/main/res/layout/widget_tab.xml").readText()
        val tags = Regex("<([A-Za-z]+)[\\s>]").findAll(layout).map { it.groupValues[1] }.toSet()
        val allowed = setOf("LinearLayout", "ImageView", "ImageButton", "TextView", "ProgressBar")
        assertTrue("許可外のタグ: ${tags - allowed}", allowed.containsAll(tags))
        for (id in listOf(
            "tab_art", "tab_title", "tab_artist", "tab_progress", "tab_prev", "tab_toggle",
            "tab_next", "tab_lyrics_block", "tab_lyric_prev", "tab_lyric_now", "tab_lyric_next"
        )) {
            assertTrue("レイアウトに $id が無い", layout.contains("@+id/$id"))
        }
        assertEquals("Music Widget (Tab)", context.getString(R.string.widget_tab_label))
        // 日本語以外ではタブウィジェットの歌詞も出さない。
        val updater = source("TabWidgetUpdater.kt")
        assertTrue(updater.contains("AppLanguage.lyricsVisible(context)"))
        assertTrue(updater.contains("WidgetPrefs.showLyrics(context)"))
        assertTrue(updater.contains("tab_lyrics_block"))
        // 全体更新とティックから呼ばれる。
        assertTrue(source("WidgetUpdater.kt").contains("TabWidgetUpdater.updateAll(app)"))
        assertTrue(source("MusicNotificationListener.kt").contains("TabWidgetUpdater.tick(app)"))
        assertTrue(source("MusicNotificationListener.kt").contains("TabWidgetUpdater.hasPlaced(this)"))
        // Robolectric でも RemoteViews を組み立てられる。
        val views = TabWidgetUpdater.buildViews(context)
        assertNotNull(views)
    }

    // ------------------------------------------- 修正後の回帰テスト（監査指摘） --//

    @Test
    fun proximityRotationRepeatsAndUsesCustom128BitUuid() {
        val src = source("ProximityShare.kt")
        // 5分ごとのローテーションが1回で止まらない（次回の予約をやり直す）。
        assertTrue(src.contains("postDelayed(this, ProximityProtocol.ROTATE_MS)"))
        // FIDO などの既存 16-bit UUID（0xF1D0）を使わない独自の 128-bit UUID。
        assertNotEquals("0000f1d0-0000-1000-8000-00805f9b34fb", ProximityProtocol.SERVICE_UUID_STRING)
        assertFalse(ProximityProtocol.SERVICE_UUID_STRING.endsWith("-0000-1000-8000-00805f9b34fb"))
        assertEquals(4, ProximityProtocol.SERVICE_UUID_STRING.count { it == '-' })
        // 128-bit UUID は Service Data にだけ入れ、31バイトに収める。
        assertTrue(src.contains(".addServiceData(uuid, currentPayload())"))
        assertFalse("Service UUID リストにも入れると31バイトを超える", src.contains(".addServiceUuid("))
        assertTrue(src.contains(".setServiceData("))
        assertFalse("スキャンも Service UUID リストでは一致しない", src.contains(".setServiceUuid("))
        // 非同期の失敗で ON のままにしない。
        assertTrue(src.contains("onRuntimeFailure()"))
        assertTrue(src.contains("synchronized(encounterLock)"))
    }

    @Test
    fun sleepTimerPauseNeverTogglesPlaybackBackOn() {
        val actions = PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY or
            PlaybackState.ACTION_PLAY_PAUSE
        fun state(code: Int) = PlaybackState.Builder()
            .setState(code, 10_000L, 1f, SystemClock.elapsedRealtime())
            .setActions(actions)
            .build()

        val paused = FakeSleepControls(NowPlaying.SPOTIFY_PACKAGE, state(PlaybackState.STATE_PAUSED))
        try {
            MediaActionReceiver.controlsProvider = { paused }
            assertFalse("一時停止中は何もしない", MediaActionReceiver.pauseForSleepTimer(context))
            assertTrue("一時停止中に play を呼んではいけない", paused.calls.isEmpty())

            val playing = FakeSleepControls(NowPlaying.SPOTIFY_PACKAGE, state(PlaybackState.STATE_PLAYING))
            MediaActionReceiver.controlsProvider = { playing }
            NowPlaying.isPlaying = true
            assertTrue("再生中は pause を送る", MediaActionReceiver.pauseForSleepTimer(context))
            assertEquals(listOf("pause"), playing.calls)
            assertFalse("一時停止後は停止表示", NowPlaying.isPlaying)
        } finally {
            MediaActionReceiver.resetControlsProviderForTest()
        }

        // Apple Music は「一時停止 / Pause」の Action だけを選び、「再生 / Play」は選ばない。
        assertTrue(MediaActionReceiver.matchesApplePauseTitle("一時停止"))
        assertTrue(MediaActionReceiver.matchesApplePauseTitle("Pause"))
        assertFalse(MediaActionReceiver.matchesApplePauseTitle("再生"))
        assertFalse(MediaActionReceiver.matchesApplePauseTitle("Play"))
        assertFalse(MediaActionReceiver.matchesApplePauseTitle("前のアイテム"))
        val playOnly = listOf(
            MusicNotificationListener.NotificationActionEntry(0, "再生", null),
            MusicNotificationListener.NotificationActionEntry(1, "再生", null)
        )
        assertNull(
            "再生の Action しか無いときに選んではいけない",
            MediaActionReceiver.selectApplePauseAction(playOnly)
        )
        val withPause = listOf(
            MusicNotificationListener.NotificationActionEntry(0, "前のアイテム", null),
            MusicNotificationListener.NotificationActionEntry(1, "一時停止", null),
            MusicNotificationListener.NotificationActionEntry(2, "次のアイテム", null)
        )
        assertEquals(1, MediaActionReceiver.selectApplePauseAction(withPause)?.index)
    }

    @Test
    fun languageSwitchAndWidgetCacheAndThemeFixesAreWiredUp() {
        val appState = source("AppState.kt")
        assertTrue(appState.contains("WidgetUpdater.updateAllAsync(activity)"))
        assertTrue(appState.contains("TabWidgetUpdater.updateAll(activity)"))
        val app = source("WidgetApp.kt")
        assertTrue(app.contains("override fun onConfigurationChanged(newConfig: Configuration)"))
        assertTrue(app.contains("configKey(base.configuration)"))
        assertTrue(app.contains("config.uiMode"))
        assertTrue(app.contains("config.fontScale"))
        val theme = source("ComposeTheme.kt")
        assertTrue(theme.contains("animOnSecondaryContainer"))
        assertTrue(theme.contains("animOnTertiaryContainer"))
        assertTrue(theme.contains("darkStatusBar: Boolean = false"))
        assertTrue(source("AppRoot.kt").contains("darkStatusBar = state.route == Route.MAIN && state.tab == MainTab.MUSIC_NOW"))
        // for Tab ウィジェットのジャケットが最小高さ 110dp に収まる。
        val layout = File("src/main/res/layout/widget_tab.xml").readText()
        assertFalse(layout.contains("android:layout_width=\"124dp\""))
        assertTrue(layout.contains("android:layout_width=\"86dp\""))
        assertTrue(layout.contains("android:padding=\"8dp\""))
        // 「アプリを閉じると止まる」ではなくプロセス終了で止まる（実装と一致）。
        assertTrue(context.getString(R.string.proximity_channel_note).contains("プロセスが終了すると"))
        // コメントの簡体字混入を直している。
        assertFalse(source("MainScreen.kt").contains("统合"))
    }

    private class FakeSleepControls(
        override val packageName: String,
        override val playbackState: PlaybackState?
    ) : MediaActionReceiver.PlayerControls {
        val calls = mutableListOf<String>()
        override fun play() { calls.add("play") }
        override fun pause() { calls.add("pause") }
        override fun skipToNext() { calls.add("next") }
        override fun skipToPrevious() { calls.add("prev") }
    }

    // ------------------------------------------------- プライバシーポリシー --//

    @Test
    fun privacyPolicyMatchesTheNewFeatures() {
        val body = PrivacyPolicy.body(context)
        assertTrue("すれ違い共有の節が無い", body.contains("1-9. すれ違い共有（BLE）"))
        assertTrue("送るデータが13バイトと書いていない", body.contains("13バイト"))
        assertTrue("初期設定でOFFと書いていない", body.contains("初期設定でOFF"))
        assertTrue("位置情報権限を要求しないと書いていない", body.contains("位置情報の権限（ACCESS_FINE_LOCATIONなど）は要求しません"))
        assertTrue("エフェメラルIDの説明が無い", body.contains("エフェメラルID"))
        assertTrue("24時間で自動消去と書いていない", body.contains("24時間で自動的に消える"))
        assertTrue("proximity_encounters が無い", body.contains("proximity_encounters"))
        assertTrue("sleep_timer が無い", body.contains("sleep_timer"))
        assertTrue("app_language が無い", body.contains("app_language"))
        assertTrue("完全初期化の一覧に無い", body.contains("すれ違い共有の設定と記録（proximity_share・proximity_encounters）"))
        assertFalse("開発者の氏名・住所の開示文を書かない", body.contains("開発者の氏名・住所等の情報は"))
        // 実装側も完全初期化で消す。
        assertTrue(source("AppState.kt").contains("ProximityShare.clearAll(activity)"))
        assertTrue(source("AppState.kt").contains("SleepTimer.cancel(activity)"))
    }
}
