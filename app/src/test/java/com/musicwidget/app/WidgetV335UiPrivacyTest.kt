package com.musicwidget.app

import android.content.Context
import org.junit.After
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
import javax.xml.parsers.DocumentBuilderFactory

/**
 * v3.3.5: at Music の除外UI追加（長押し説明の削除・設定からの曲除外）と、
 * プライバシーポリシー改定（除外リスト・Google Play・日時情報・クラッシュ診断・
 * 個人情報保護法・Googleフォームの保存期間・第3章の第三者提供）の確認。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WidgetV335UiPrivacyTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        MusicNowExclusions.resetForTest(context)
    }

    @After
    fun tearDown() {
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        MusicNowExclusions.resetForTest(context)
    }

    private fun source(path: String): String =
        File("src/main/java/com/musicwidget/app/$path").readText()

    /** 20秒ずつ聴いた曲を作る（v3.3.6: 30秒の曲の60%＝18秒なので1回に数える）。 */
    private fun listen(title: String, artist: String, seconds: Long = 20) {
        MusicNowRepository.observe(
            context, title, artist, 30_000L,
            isPlaying = true, positionMs = 0, nowMs = 1_797_000_000_000L,
            elapsedMs = 0, positionUpdatedAtMs = 0
        )
        MusicNowRepository.observe(
            context, title, artist, 30_000L,
            isPlaying = true, positionMs = seconds * 1000,
            nowMs = 1_797_000_000_000L + seconds * 1000,
            elapsedMs = seconds * 1000, positionUpdatedAtMs = 0
        )
    }

    // ============================================= 1. 長押し説明の削除 --//

    @Test
    fun theLongPressHintIsGoneButLongPressExclusionStillWorks() {
        val screen = source("MusicNowScreen.kt")
        assertFalse("長押しの案内文がまだ画面にある", screen.contains("music_now_exclude_hint"))
        assertTrue("長押しの除外機能が消えた", screen.contains("onLongPress = { onExclude(song) }"))
        assertTrue(
            "長押しの確認ダイアログからの除外が消えた",
            screen.contains("state.excludeMusicNowTrack(target.title, target.artist)")
        )
        assertTrue("確認ダイアログのタイトルが消えた", screen.contains("R.string.music_now_exclude_title"))
        val strings = File("src/main/res/values/strings.xml").readText()
        assertFalse("使われない music_now_exclude_hint が残っている", strings.contains("<string name=\"music_now_exclude_hint\""))

        // トップ曲カードの中で、ヒントの Text があった場所が「曲一覧の直後で終わる」こと。
        val card = screen.substringAfter("private fun TopSongsCard(")
            .substringBefore("@OptIn(ExperimentalFoundationApi::class)")
        assertFalse("TopSongsCard に案内文の Text が残っている", card.contains("stringRes(R.string.music_now_exclude"))
        assertTrue("SongRow の長押しが残っていない", card.contains("SongRow(rank = index + 1, song = song, onLongPress = { onExclude(song) })"))
    }

    // ============================================= 2. 設定からの曲除外 --//

    @Test
    fun theSettingsExclusionCardOffersPickingRecordedSongs() {
        val settings = source("SettingsScreens.kt")
        val card = settings.substringAfter("private fun AtMusicExcludedCard(")
            .substringBefore("private fun AtMusicExcludePicker(")
        assertTrue("曲を除外するボタンが無い", card.contains("R.string.at_music_exclude_add"))
        assertTrue("選択ダイアログを開かない", card.contains("AtMusicExcludePicker(state = state, onDismiss = { picking = false })"))
        // 既存の一覧・戻す・すべて戻すは残す。
        assertTrue("1件戻すが消えた", card.contains("state.restoreMusicNowTrack(entry.key)"))
        assertTrue("すべて戻すが消えた", card.contains("state.restoreAllMusicNowTracks()"))

        val picker = settings.substringAfter("private fun AtMusicExcludePicker(")
        assertTrue("記録されている曲を取得していない", picker.contains("MusicNowRepository.recordedSongs(context)"))
        assertTrue("検索で絞り込んでいない", picker.contains("MusicNowRepository.filterRecordedSongs(songs, query)"))
        assertTrue("選んだ曲を既存の除外処理に渡していない", picker.contains("state.excludeMusicNowTrack(song.title, song.artist)"))
        assertTrue("空のときの表示が無い", picker.contains("R.string.at_music_exclude_pick_empty"))
        assertTrue("該当なしの表示が無い", picker.contains("R.string.at_music_exclude_pick_no_match"))
        assertTrue("範囲外タップで閉じない指定が無い", picker.contains("dismissOnClickOutside = false"))

        val hint = context.getString(R.string.at_music_excluded_hint)
        assertTrue("案内文に長押しが無い", hint.contains("長押し"))
        assertTrue("案内文にボタンからの除外が無い", hint.contains("曲を除外する"))
        assertFalse("以前の一文だけの案内のまま", hint.startsWith("除外した曲は、履歴を残したまま"))
    }

    @Test
    fun recordedSongsAreAggregatedSortedAndHideExcluded() {
        // 何も記録されていないときは空。
        assertTrue("記録が無いのに曲が返った", MusicNowRepository.recordedSongs(context).isEmpty())

        listen("曲A", "歌手A")
        listen("曲B", "歌手B")
        listen("曲A", "歌手A")
        val songs = MusicNowRepository.recordedSongs(context)
        assertEquals("記録されている曲が2曲ではない: $songs", listOf("曲A", "曲B"), songs.map { it.title })
        assertEquals("再生回数が合っていない", 2, songs.first { it.title == "曲A" }.plays)
        assertEquals("再生時間が合っていない", 40L, songs.first { it.title == "曲A" }.seconds)
        assertEquals(1, songs.first { it.title == "曲B" }.plays)

        // 検索（曲名・アーティスト名の部分一致、大文字小文字は区別しない）。
        assertEquals(listOf("曲B"), MusicNowRepository.filterRecordedSongs(songs, "歌手b").map { it.title })
        assertEquals(listOf("曲A"), MusicNowRepository.filterRecordedSongs(songs, "曲a").map { it.title })
        assertEquals("空の検索語で絞られた", songs, MusicNowRepository.filterRecordedSongs(songs, "   "))
        assertTrue(MusicNowRepository.filterRecordedSongs(songs, "いない曲").isEmpty())

        // 除外した曲は候補から消える（保存データは消さない）。
        assertTrue(MusicNowExclusions.exclude(context, "曲A", "歌手A"))
        assertEquals(listOf("曲B"), MusicNowRepository.recordedSongs(context).map { it.title })
        assertTrue("保存データまで消えた", MusicNowRepository.hasStoredData(context))
    }

    @Test
    fun theStateExclusionFromThePickerRemovesTheSongFromTheRecordedList() {
        listen("曲A", "歌手A")
        listen("曲B", "歌手A")
        val activity = org.robolectric.Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val state = AppState(activity)
        state.excludeMusicNowTrack("曲A", "歌手A")
        assertEquals(listOf("曲B"), MusicNowRepository.recordedSongs(activity).map { it.title })
        state.restoreAllMusicNowTracks()
        assertEquals(2, MusicNowRepository.recordedSongs(activity).size)
        activity.finish()
    }

    // ====================================== 3. プライバシーポリシー（1-2） --//

    @Test
    fun thePolicyDescribesTheExclusionListAndTimestampAsImplemented() {
        val body = PrivacyPolicy.body(context)
        for (phrase in listOf(
            "SharedPreferences（music_now_excluded）",
            "その曲の曲名・アーティスト名",
            "識別用キー",
            "保存する曲は最大200曲です",
            "開発者へ自動送信されず",
            "Android標準の自動バックアップ",
            "各月の最終集計日時",
            "最後に集計した月（last_active_month）",
            "再生履歴の集計・復元に必要な内部状態",
            "SharedPreferences（music_now）"
        )) {
            assertTrue("ポリシーに無い: $phrase", body.contains(phrase))
        }
        // 実装と数字・保存先が一致している。
        assertEquals(200, MusicNowExclusions.MAX_ENTRIES)
        val exclusions = source("MusicNowExclusions.kt")
        assertTrue(exclusions.contains("PREFS = \"music_now_excluded\""))
        val musicNow = source("MusicNow.kt")
        assertTrue(musicNow.contains("KEY_LAST_ACTIVE_MONTH = \"last_active_month\""))
        assertTrue(musicNow.contains("month.put(\"last\", data.lastActiveAt)"))
        // 除外リストは自動バックアップの許可リスト（music_now.xml だけ）に入っていない。
        val extract = File("src/main/res/xml/data_extraction_rules.xml").readText()
        val full = File("src/main/res/xml/full_backup_content.xml").readText()
        val v28 = File("src/main/res/xml-v28/full_backup_content.xml").readText()
        for (rules in listOf(extract, full, v28)) {
            assertFalse("除外リストがバックアップ対象に入っている", rules.contains("music_now_excluded"))
        }
        // ポリシーの 1-8 節にも、日時と除外リストの扱いを書いている。
        val section18 = body.substringAfter("1-8. at Musicの再生履歴の自動バックアップ")
            .substringBefore("2. 外部サービスへの通信")
        assertTrue(section18.contains("各月の最終集計日時"))
        assertTrue(section18.contains("at Musicの除外リスト（music_now_excluded）"))
        assertTrue(section18.contains("バックアップ対象に含まれません"))
    }

    // ============================== 4. プライバシーポリシー（2章・クラッシュ） --//

    @Test
    fun thePolicyDescribesGooglePlayTransitionAsImplemented() {
        val body = PrivacyPolicy.body(context)
        assertTrue("2-5 節が無い", body.contains("2-5. Google Play"))
        for (phrase in listOf(
            "対応する音楽アプリを起動できなかった場合などに",
            "https://play.google.com/store/apps/details?id=（パッケージ名）",
            "market://details?id=（パッケージ名）",
            "URLには対象アプリのパッケージ名が含まれます",
            "通常の音楽再生操作",
            "のたびに送信される情報ではありません",
            "外部設定で追加した音楽アプリについては、このGoogle Playへの遷移は行いません"
        )) {
            assertTrue("2-5 節に無い: $phrase", body.contains(phrase))
        }
        val launch = source("PlayerLaunch.kt")
        assertTrue(launch.contains("market://details?id=\$pkg"))
        assertTrue(launch.contains("https://play.google.com/store/apps/details?id=\$pkg"))
        assertTrue(launch.contains("if (allowStore && !external) return openStore(context, pkg)"))
        // 第3章の一覧にも Google Play への遷移が入っている。
        val section3 = body.substringAfter("3. 情報の共有について").substringBefore("at Musicの共有画像には")
        assertTrue(section3.contains("Google Playへ遷移する場合"))
    }

    @Test
    fun thePolicyExplainsCrashDiagnosticsMayContainTitlesAndUrls() {
        val body = PrivacyPolicy.body(context)
        val section16 = body.substringAfter("1-6. クラッシュ時の診断情報").substringBefore("1-7. at Musicの手動引き継ぎ")
        for (phrase in listOf(
            "自動的に開発者へ送信されることはありません",
            "曲名・アーティスト名",
            "リクエスト先のURL",
            "URLのパラメータに曲名などが含まれる場合があります",
            "「エラーをコピー」でクリップボードに取り出し",
            "共有・送信した場合に、その内容が外部へ渡る可能性があります",
            "共有・送信する前に、内容を確認してください",
            "files/crash",
            "保存から30日を経過したものは、次回のアプリ起動時に自動で削除されます"
        )) {
            assertTrue("1-6 節に無い: $phrase", body.contains(phrase))
        }
        // 実装: コピーはあるが、アプリから自動送信・直接共有するボタンはない。
        val crash = source("CrashActivity.kt")
        assertTrue(crash.contains("「エラーをコピー」"))
        assertFalse("クラッシュ画面から直接共有する経路がある", crash.contains("ACTION_SEND"))
        assertTrue(source("CrashStore.kt").contains("private const val DIR = \"crash\""))
    }

    // ======================== 5. プライバシーポリシー（第3章・保存期間・APPI） --//

    @Test
    fun theSharingSectionExcludesNecessaryExternalCommunication() {
        val body = PrivacyPolicy.body(context)
        val section3 = body.substringAfter("3. 情報の共有について").substringBefore("at Musicの共有画像には")
        assertTrue(
            "第3章の第三者提供の書き方が実装と合っていない",
            section3.contains(
                "本アプリは、各機能の提供に必要な外部通信を除き、利用者の情報を開発者の独自の目的で" +
                    "第三者へ提供することはありません。また、取得した情報を広告配信や行動分析の目的で利用することもありません。"
            )
        )
        assertFalse("古い断定が残っている", body.contains("独自に第三者へ提供したりすることはありません"))
        assertFalse("実装と違う「一切外部」の断定がある", body.contains("一切外部"))
    }

    @Test
    fun theGoogleFormRetentionUsesARealisticOperationalRule() {
        val body = PrivacyPolicy.body(context)
        val section23 = body.substringAfter("2-3. Googleフォーム").substringBefore("2-4. 外部設定データの自動取得")
        assertTrue(section23.contains("対応や確認が完了し"))
        assertTrue(section23.contains("定期的な見直しの際に順次削除します"))
        assertTrue(section23.contains("削除までの期間は、対応状況や内容に応じて異なります"))
        assertFalse("自動削除を約束する表現がある", section23.contains("自動的に削除します"))
        assertFalse("根拠のない期限がある", section23.contains("90日") || section23.contains("30日以内"))
    }

    @Test
    fun thePolicyStatesThePersonalInformationProtectionActRelationship() {
        val body = PrivacyPolicy.body(context)
        assertTrue("9 節が無い", body.contains("9. 個人情報保護法との関係およびお問い合わせ"))
        val section9 = body.substringAfter("9. 個人情報保護法との関係およびお問い合わせ")
        for (phrase in listOf(
            "個人情報保護法（個人情報の保護に関する法律）の適用がないと解するものではありません",
            "開示、訂正、追加、利用停止、消去等",
            "ご本人からのご請求であることを確認したうえで",
            "個人情報保護法に従い対応します",
            "Uraaaaan"
        )) {
            assertTrue("9 節に無い: $phrase", section9.contains(phrase))
        }
        // 確認できない開発者の連絡先（メールアドレス等）は捏造しない。
        assertFalse("存在しないメールアドレスを書いている", body.contains("@gmail.com"))
        // 問い合わせ窓口は既存の Google フォーム。
        assertTrue(source("SupportForm.kt").contains("https://docs.google.com/forms/d/e/"))
        // 主要な章立ては残っている。
        assertTrue(body.contains("8. プライバシーポリシーの変更"))
        assertEquals("最終更新日：2026年12月20日", context.getString(R.string.privacy_updated))
    }

    // ============================================ 6. 実装との整合性（権限・SDK） --//

    @Test
    fun theManifestAndDependenciesStillMatchThePolicy() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android.permission.INTERNET"))
        assertTrue(manifest.contains("android.permission.POST_NOTIFICATIONS"))
        for (forbidden in listOf(
            "ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "READ_EXTERNAL_STORAGE",
            "WRITE_EXTERNAL_STORAGE", "READ_CONTACTS", "CAMERA", "RECORD_AUDIO",
            "REQUEST_INSTALL_PACKAGES", "QUERY_ALL_PACKAGES"
        )) {
            assertFalse("余分な権限がある: $forbidden", manifest.contains("android:name=\"android.permission.$forbidden\""))
        }
        val gradle = File("build.gradle.kts").let { if (it.isFile) it else File("app/build.gradle.kts") }.readText()
        for (sdk in listOf("firebase", "play-services-ads", "analytics", "crashlytics", "sentry")) {
            assertFalse("広告・解析SDKが入っている: $sdk", gradle.lowercase().contains(sdk))
        }
        // プライバシーポリシーの XML としての妥当性（エスケープ漏れの検出）。
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/values/strings.xml"))
        assertTrue(doc.documentElement.getElementsByTagName("string").length > 100)
    }
}
