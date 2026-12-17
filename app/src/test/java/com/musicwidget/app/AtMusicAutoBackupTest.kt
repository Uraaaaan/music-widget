package com.musicwidget.app

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * v3.3-beta1: at Music の Android 標準自動バックアップ（Auto Backup）。
 *
 * 実際のクラウドバックアップ・OS標準の復元は実機でしか確認できないため、
 * ここでは **設定ファイル・Manifest・保存/読み出しの整合性** を確かめる。
 * 実機確認は未実施として最終報告に書く。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AtMusicAutoBackupTest {

    private val context: Context = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        MusicNowRepository.clear(context)
    }

    private val monthsJson = """
        {
          "v": 1,
          "months": {
            "2026-12": {
              "seconds": 3600,
              "plays": 12,
              "last": 1765000000000,
              "songs": [
                {"title":"ハルジオン","artist":"結束バンド","plays":5,"seconds":1200,"pending":3,"carryMs":200}
              ],
              "artists": [
                {"name":"結束バンド","plays":5,"seconds":1200}
              ],
              "days": {"2026-12-01": 900, "2026-12-02": 600}
            }
          }
        }
    """.trimIndent()

    // ------------------------------------------------------ Manifest / ルール --//

    @Test
    fun theManifestEnablesAutoBackupWithBothRuleFiles() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue("allowBackup が true でない", manifest.contains("android:allowBackup=\"true\""))
        assertFalse(manifest.contains("android:allowBackup=\"false\""))
        assertTrue(manifest.contains("android:dataExtractionRules=\"@xml/data_extraction_rules\""))
        assertTrue(manifest.contains("android:fullBackupContent=\"@xml/full_backup_content\""))
        // 独自の BackupAgent・不要なフラグ・権限は追加しない。
        assertFalse(manifest.contains("backupInForeground"))
        assertFalse(manifest.contains("android:backupAgent"))
        assertFalse(manifest.contains("BACKUP"))
    }

    @Test
    fun theOldExcludeEverythingRulesAreGone() {
        assertFalse(
            "旧 backup_rules.xml が残っている",
            File("src/main/res/xml/backup_rules.xml").exists()
        )
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertFalse(manifest.contains("@xml/backup_rules"))
    }

    @Test
    fun android12RulesAllowOnlyTheHistoryFile() {
        val root = parse("src/main/res/xml/data_extraction_rules.xml")
        val cloud = children(root, "cloud-backup")
        assertEquals(1, cloud.size)
        assertEquals(
            "true",
            cloud[0].getAttribute("disableIfNoEncryptionCapabilities")
        )
        assertOnlyMusicNow(cloud[0])
        val transfer = children(root, "device-transfer")
        assertEquals("device-transfer が無い", 1, transfer.size)
        assertOnlyMusicNow(transfer[0])
        // iOS など別プラットフォームへの転送は有効にしない。
        assertTrue(children(root, "cross-platform-transfer").isEmpty())
    }

    @Test
    fun android9To11RulesRequireClientSideEncryption() {
        // v3.3-beta2: clientSideEncryption は API 28 以降でしか使えないため、
        // 許可リストは res/xml-v28/ 側に置く（API 28〜30 が読む）。
        val root = parse("src/main/res/xml-v28/full_backup_content.xml")
        val includes = children(root, "include")
        assertEquals(1, includes.size)
        assertEquals("sharedpref", includes[0].getAttribute("domain"))
        assertEquals("music_now.xml", includes[0].getAttribute("path"))
        assertEquals("clientSideEncryption", includes[0].getAttribute("requireFlags"))
        assertTrue(children(root, "exclude").isEmpty())
    }

    @Test
    fun android8RulesExcludeEverything() {
        // API 26・27 用（res/xml/full_backup_content.xml）は暗号化条件を満たせない
        // ので、バックアップ対象を空にする（許可リストを書かない）。
        val root = parse("src/main/res/xml/full_backup_content.xml")
        assertTrue("API 26/27 に許可がある", children(root, "include").isEmpty())
        val excludes = children(root, "exclude")
        assertTrue("全除外になっていない", excludes.size >= 4)
        assertEquals(
            true,
            excludes.map { it.getAttribute("path") }.all { it == "." }
        )
    }

    @Test
    fun onlyTheHistoryFileIsIncludedAnywhere() {
        for (path in listOf(
            "src/main/res/xml/data_extraction_rules.xml",
            "src/main/res/xml-v28/full_backup_content.xml"
        )) {
            val text = File(path).readText()
            for (line in text.lines().filter { it.contains("path=") }) {
                assertTrue("$path に music_now.xml 以外: $line", line.contains("music_now.xml"))
            }
        }
    }

    // ----------------------------------------------------------- データ --//

    @Test
    fun musicNowStoresNothingButTheHistory() {
        // 監査: `music_now` には months と last_active_month 以外を書かない。
        assertTrue(MusicNowRepository.importForTransfer(context, monthsJson, "2026-12"))
        MusicNowRepository.flushOnStop(context)
        val all = context.getSharedPreferences("music_now", Context.MODE_PRIVATE).all
        assertEquals(setOf("months", "last_active_month"), all.keys)
    }

    @Test
    fun restoredHistoryIsReadBackWithoutBeingOverwritten() {
        assertTrue(MusicNowRepository.importForTransfer(context, monthsJson, "2026-12"))
        val before = context.getSharedPreferences("music_now", Context.MODE_PRIVATE)
            .getString("months", null)

        // 初回起動相当: 読むだけで、保存済みの履歴を初期化しない。
        val snapshot = MusicNowRepository.snapshot(context, MusicNowRepository.Period.Month("2026-12"))
        assertFalse(snapshot.isEmpty)
        assertEquals(3600L, snapshot.totalSeconds)
        assertEquals(12, snapshot.totalPlays)
        assertEquals(1, snapshot.songs.size)
        assertEquals("ハルジオン", snapshot.songs.first().title)
        assertEquals(5, snapshot.songs.first().plays)
        assertEquals(1, snapshot.artists.size)
        assertEquals("結束バンド", snapshot.artists.first().artist)

        val after = context.getSharedPreferences("music_now", Context.MODE_PRIVATE)
            .getString("months", null)
        assertEquals("初回起動で履歴が書き換わっている", before, after)
        assertEquals(
            "2026-12",
            context.getSharedPreferences("music_now", Context.MODE_PRIVATE)
                .getString("last_active_month", null)
        )
    }

    @Test
    fun restoredDataKeepsSongsArtistsAndDays() {
        assertTrue(MusicNowRepository.importForTransfer(context, monthsJson, "2026-12"))
        // 引き継ぎ（エクスポート）で、復元した内容がそのまま取り出せる。
        val exported = MusicNowRepository.exportForTransfer(context)
        assertTrue(exported.monthsJson.contains("\"ハルジオン\""))
        assertTrue(exported.monthsJson.contains("\"結束バンド\""))
        assertTrue(exported.monthsJson.contains("2026-12-01"))
        assertEquals("2026-12", exported.lastActiveMonth)
    }

    @Test
    fun olderDataAndBrokenJsonDoNotCrashOrWipe() {
        // 旧形式（days 無し）も読める。
        val old = """{"v":1,"months":{"2026-11":{"seconds":60,"plays":1,"last":0,"songs":[],"artists":[]}}}"""
        assertTrue(MusicNowRepository.importForTransfer(context, old, null))
        assertEquals(
            60L,
            MusicNowRepository.snapshot(context, MusicNowRepository.Period.Month("2026-11")).totalSeconds
        )
        // 壊れた JSON は空として扱い、既存の保存を壊さない。
        val before = context.getSharedPreferences("music_now", Context.MODE_PRIVATE)
            .getString("months", null)
        assertFalse(MusicNowRepository.importForTransfer(context, "{broken", "2026-11"))
        assertEquals(
            before,
            context.getSharedPreferences("music_now", Context.MODE_PRIVATE).getString("months", null)
        )
        assertNotNull(
            MusicNowRepository.snapshot(context, MusicNowRepository.Period.Month("2026-11"))
        )
    }

    @Test
    fun leavingTheAppFlushesUnsavedHistory() {
        val activity = org.robolectric.Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertTrue(MusicNowRepository.importForTransfer(activity, monthsJson, "2026-12"))
        // onStop で書き切る（commit）経路があること。
        val source = File("src/main/java/com/musicwidget/app/MainActivity.kt").readText()
        assertTrue(source.contains("override fun onStop()"))
        assertTrue(source.contains("MusicNowRepository.flushOnStop(this)"))
        assertTrue(source.contains("override fun onDestroy()"))
        MusicNowRepository.flushOnStop(activity)
        assertEquals(
            setOf("months", "last_active_month"),
            activity.getSharedPreferences("music_now", Context.MODE_PRIVATE).all.keys
        )
        activity.finish()
    }

    @Test
    fun theAtMusicScreenExplainsAutoBackupWithoutAFakeCompletion() {
        val strings = File("src/main/res/values/strings.xml").readText()
        assertTrue(strings.contains("Androidの自動バックアップ機能の対象です"))
        assertTrue(strings.contains("バックアップ対象は再生履歴のみです"))
        assertTrue(strings.contains("自動バックアップがOFFの場合はバックアップされません"))
        val screen = File("src/main/java/com/musicwidget/app/SettingsScreens.kt").readText()
        val detail = screen.substringAfter("private fun AtMusicDetail(")
        assertTrue(detail.contains("at_music_backup_hint"))
        assertTrue(detail.contains("at_music_backup_scope"))
        assertTrue(detail.contains("at_music_backup_off"))
        // 完了はアプリから確認できないので、完了表示・独自スイッチは作らない。
        assertFalse("完了表示の文字列を使っている", detail.contains("R.string.backup_complete"))
        assertFalse("独自のバックアップスイッチがある", detail.contains("backup_enabled"))
    }

    @Test
    fun thePrivacyPolicyDescribesAutoBackupVerbatim() {
        val body = context.getString(R.string.privacy_body)
        for (phrase in listOf(
            "1-8. at Musicの再生履歴の自動バックアップ",
            "Android OSが提供する自動バックアップ機能（Auto Backup）を利用し、at Musicの再生履歴をバックアップ対象とします",
            "バックアップの実行時刻や頻度、完了を本アプリが保証するものではありません",
            "本アプリが独自のパスワードを設定して暗号化するものではありません",
            "本アプリは、バックアップ処理のために開発者が管理するサーバーへ再生履歴を直接送信しません",
            "バックアップデータの復元は、Android OSが提供する復元機能によって行われます"
        )) {
            assertTrue("記載が無い: $phrase", body.contains(phrase))
        }
        assertEquals("最終更新日：2026年12月17日", context.getString(R.string.privacy_updated))
        // 既存の章（通知・LRCLIB・引き継ぎ）は消さない。
        assertTrue(body.contains("通知へのアクセス権限"))
        assertTrue(body.contains("LRCLIB"))
        assertTrue(body.contains("1-7. at Musicの手動引き継ぎ"))
    }

    // ------------------------------------------------------------- helpers --//

    private fun parse(path: String): Element {
        val factory = DocumentBuilderFactory.newInstance()
        val document = factory.newDocumentBuilder().parse(File(path))
        return document.documentElement
    }

    private fun children(root: Element, tag: String): List<Element> {
        val out = ArrayList<Element>()
        val nodes = root.getElementsByTagName(tag)
        for (index in 0 until nodes.length) out += nodes.item(index) as Element
        return out
    }

    /** その領域の include が music_now.xml 1件だけであること。 */
    private fun assertOnlyMusicNow(region: Element) {
        val includes = ArrayList<Element>()
        val nodes = region.getElementsByTagName("include")
        for (index in 0 until nodes.length) includes += nodes.item(index) as Element
        assertEquals(1, includes.size)
        assertEquals("sharedpref", includes[0].getAttribute("domain"))
        assertEquals("music_now.xml", includes[0].getAttribute("path"))
        assertTrue(region.getElementsByTagName("exclude").length == 0)
    }
}
