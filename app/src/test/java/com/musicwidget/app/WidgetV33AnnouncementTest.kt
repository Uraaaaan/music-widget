package com.musicwidget.app

import android.content.Context
import java.io.File
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * v3.3: 外部設定（`config.json` + `config.sig`）で配信する「お知らせ」のテスト。
 *
 *  - `announcement` のパース（未指定・null・正常・不正）
 *  - 文字数上限・必須項目・URL の許可ホスト・期限・バージョン範囲
 *  - 既読管理（同じ id は再表示しない・完全初期化で消える）
 *  - 他のダイアログとの優先順位（強制アップデート・更新のお知らせ等）
 *  - ダイアログの「外タップで閉じない」と、リポジトリの config.json が
 *    本番鍵で署名された有効なお知らせ（v3.3.1 以降向け）を配信していること
 *
 * 実機での表示・ブラウザ起動はここでは確かめない（実機確認は未実施）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WidgetV33AnnouncementTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var keys: KeyPair
    // active() は端末の現在時刻で期限を見るので、テストの基準も現在時刻にする。
    private val now = System.currentTimeMillis()

    @Before
    fun setUp() {
        WidgetPrefs.reset(context)
        RemoteConfigManager.fileOps = RemoteConfigManager.RealFileOps
        RemoteConfigManager.clear(context)
        keys = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        RemoteConfigManager.verificationKeys = listOf(keys.public)
    }

    @After
    fun tearDown() {
        RemoteConfigManager.fileOps = RemoteConfigManager.RealFileOps
        RemoteConfigManager.verificationKeys = null
        RemoteConfigManager.clear(context)
        WidgetPrefs.reset(context)
    }

    // ============================================================ パース --//

    @Test
    fun aConfigWithoutAnAnnouncementHasNone() {
        val result = RemoteConfigValidator.validate(config(), now)
        assertTrue("設定が不正: $result", result is RemoteConfigValidator.Result.Ok)
        assertNull(
            "announcement を書いていないのに出している",
            (result as RemoteConfigValidator.Result.Ok).config.announcement
        )
    }

    @Test
    fun anExplicitNullAnnouncementMeansNoAnnouncement() {
        val result = RemoteConfigValidator.validate(config(announcement = "null"), now)
        assertTrue("null を受け付けていない: $result", result is RemoteConfigValidator.Result.Ok)
        assertNull((result as RemoteConfigValidator.Result.Ok).config.announcement)
    }

    @Test
    fun aValidAnnouncementIsParsedWithEveryField() {
        val result = RemoteConfigValidator.validate(
            config(
                announcement = """
                    {
                      "id": "v33-notice",
                      "title": "アップデートのお知らせ",
                      "body": "v3.3 を公開しました。",
                      "url": "https://github.com/Uraaaaan/music-widget/releases/tag/v3.3",
                      "urlLabel": "リリースを見る",
                      "minVersion": "3.3",
                      "maxVersion": "3.3",
                      "expiresAt": ${now + 86_400_000L}
                    }
                """.trimIndent()
            ),
            now
        )
        assertTrue("お知らせを拒否している: $result", result is RemoteConfigValidator.Result.Ok)
        val announcement = (result as RemoteConfigValidator.Result.Ok).config.announcement
        assertNotNull("お知らせが入っていない", announcement)
        assertEquals("v33-notice", announcement!!.id)
        assertEquals("アップデートのお知らせ", announcement.title)
        assertEquals("v3.3 を公開しました。", announcement.body)
        assertEquals(
            "https://github.com/Uraaaaan/music-widget/releases/tag/v3.3",
            announcement.url
        )
        assertEquals("リリースを見る", announcement.urlLabel)
        assertEquals("3.3", announcement.minVersion)
        assertEquals("3.3", announcement.maxVersion)
        assertEquals(now + 86_400_000L, announcement.expiresAt)
    }

    // ==================================================== 文字数・必須 --//

    @Test
    fun theIdTitleAndBodyAreRequiredAndBounded() {
        val cases = listOf(
            "id" to "{\"id\": \"\", \"title\": \"t\", \"body\": \"b\"}",
            "id" to ("{\"id\": \"" + "a".repeat(65) + "\", \"title\": \"t\", \"body\": \"b\"}"),
            "title" to "{\"id\": \"x\", \"title\": \"\", \"body\": \"b\"}",
            "title" to ("{\"id\": \"x\", \"title\": \"" + "a".repeat(101) + "\", \"body\": \"b\"}"),
            "body" to "{\"id\": \"x\", \"title\": \"t\", \"body\": \"\"}",
            "body" to ("{\"id\": \"x\", \"title\": \"t\", \"body\": \"" + "a".repeat(1001) + "\"}"),
            "missing" to "{\"id\": \"x\", \"title\": \"t\"}"
        )
        for ((why, json) in cases) {
            val result = RemoteConfigValidator.validate(config(announcement = json), now)
            assertTrue(
                "$why のお知らせを受け付けている: $result",
                result is RemoteConfigValidator.Result.Error
            )
            assertEquals(
                RemoteConfigStatus.INVALID,
                (result as RemoteConfigValidator.Result.Error).status
            )
        }
    }

    @Test
    fun aTooLongUrlLabelIsRejected() {
        val json = """
            {"id": "x", "title": "t", "body": "b", "urlLabel": "${"a".repeat(31)}"}
        """.trimIndent()
        val result = RemoteConfigValidator.validate(config(announcement = json), now)
        assertTrue("長すぎる urlLabel を受け付けている", result is RemoteConfigValidator.Result.Error)
    }

    // ============================================================ URL --//

    @Test
    fun onlyHttpsOnTheAllowedHostsIsKept() {
        val allowed = "https://github.com/Uraaaaan/music-widget/releases/tag/v3.3"
        assertEquals(allowed, AnnouncementGate.safeUrl(allowed))
        assertEquals(
            "https://www.github.com/Uraaaaan/music-widget",
            AnnouncementGate.safeUrl("https://www.github.com/Uraaaaan/music-widget")
        )
        // 平文・別ドメイン・userInfo 付き・偽装は開かない。
        assertNull(AnnouncementGate.safeUrl("http://github.com/Uraaaaan/music-widget"))
        assertNull(AnnouncementGate.safeUrl("https://evil.example.com/phish"))
        assertNull(AnnouncementGate.safeUrl("https://github.com@evil.example.com/x"))
        assertNull(AnnouncementGate.safeUrl("https://evilgithub.com/x"))
        assertNull(AnnouncementGate.safeUrl(null))
    }

    @Test
    fun anInvalidUrlIsIgnoredButTheAnnouncementIsShown() {
        for (bad in listOf(
            "http://github.com/Uraaaaan/music-widget",
            "https://evil.example.com/x",
            "javascript:alert(1)"
        )) {
            val json = """
                {"id": "x", "title": "t", "body": "b", "url": "$bad"}
            """.trimIndent()
            val result = RemoteConfigValidator.validate(config(announcement = json), now)
            assertTrue("不正URLでお知らせごと拒否している: $bad", result is RemoteConfigValidator.Result.Ok)
            val announcement = (result as RemoteConfigValidator.Result.Ok).config.announcement
            assertNotNull("お知らせが消えている: $bad", announcement)
            assertNull("不正URLを残している: $bad", announcement!!.url)
            assertEquals("お知らせ本文は消さない", "b", announcement.body)
        }
    }

    // ==================================================== バージョン範囲 --//

    @Test
    fun theVersionRangeLimitsWhoSeesTheAnnouncement() {
        val inside = RemoteAnnouncement(
            id = "x", title = "t", body = "b", minVersion = "3.3", maxVersion = "3.3"
        )
        assertTrue(inside.isActive(now, "3.3"))
        // 3.3 より前（プレリリース）には出さない。
        assertFalse(inside.isActive(now, "3.3-beta7"))
        assertFalse(inside.isActive(now, "3.2.2"))
        // これより新しい版には出さない。
        assertFalse(inside.isActive(now, "3.4"))
        // 範囲を書いていなければ、どの版でも有効。
        assertTrue(RemoteAnnouncement(id = "x", title = "t", body = "b").isActive(now, "1.0"))
    }

    @Test
    fun aMalformedVersionRangeIsRejectedAsAConfigError() {
        val json = """
            {"id": "x", "title": "t", "body": "b", "minVersion": "3.x.2"}
        """.trimIndent()
        val result = RemoteConfigValidator.validate(config(announcement = json), now)
        assertTrue("読めない版の指定を受け付けている", result is RemoteConfigValidator.Result.Error)
    }

    // ============================================================ 期限 --//

    @Test
    fun theExpiryHidesTheAnnouncement() {
        val active = RemoteAnnouncement(id = "x", title = "t", body = "b", expiresAt = now + 1)
        assertTrue("期限内なのに隠している", active.isActive(now))
        assertFalse("期限切れなのに出している", active.isActive(now + 2))
        val expired = RemoteAnnouncement(id = "x", title = "t", body = "b", expiresAt = now - 1)
        assertFalse(expired.isActive(now))
        // 期限を書いていなければ無期限。
        assertTrue(RemoteAnnouncement(id = "x", title = "t", body = "b").isActive(now))
    }

    @Test
    fun anExpiredAnnouncementIsNotPending() {
        saveConfig(announcementExpiresAt = now - 1)
        assertNotNull("設定が保存できていない", RemoteConfigManager.active(context))
        assertNull("期限切れのお知らせを出そうとしている", AnnouncementGate.pending(context))
    }

    @Test
    fun aFutureAnnouncementIsPending() {
        saveConfig(announcementExpiresAt = now + 86_400_000L)
        val pending = AnnouncementGate.pending(context)
        assertNotNull("有効なお知らせを拾えていない", pending)
        assertEquals("v33-notice", pending!!.id)
    }

    // ============================================================ 既読 --//

    @Test
    fun aSeenAnnouncementIsNotShownAgain() {
        saveConfig(announcementExpiresAt = now + 86_400_000L)
        assertNotNull(AnnouncementGate.pending(context))
        WidgetPrefs.markAnnouncementSeen(context, "v33-notice")
        assertTrue(WidgetPrefs.hasSeenAnnouncement(context, "v33-notice"))
        assertNull("閉じたお知らせをまた出している", AnnouncementGate.pending(context))
        // 別のお知らせ（別 id）は出る。
        saveConfig(id = "v34-notice", announcementExpiresAt = now + 86_400_000L)
        assertEquals("v34-notice", AnnouncementGate.pending(context)?.id)
    }

    @Test
    fun theSeenListSurvivesAndIsClearedByAFullReset() {
        WidgetPrefs.markAnnouncementSeen(context, "a")
        WidgetPrefs.markAnnouncementSeen(context, "b")
        assertTrue(WidgetPrefs.hasSeenAnnouncement(context, "a"))
        assertTrue(WidgetPrefs.hasSeenAnnouncement(context, "b"))
        WidgetPrefs.reset(context)
        assertFalse("初期化したのに既読が残っている", WidgetPrefs.hasSeenAnnouncement(context, "a"))
        assertTrue(WidgetPrefs.seenAnnouncements(context).isEmpty())
    }

    @Test
    fun seenAnnouncementIdsDoNotGrowWithoutBound() {
        for (i in 0 until 60) {
            WidgetPrefs.markAnnouncementSeen(context, "id-$i")
        }
        val stored = WidgetPrefs.seenAnnouncements(context)
        assertTrue("既読の記録が増え続けている: ${stored.size}", stored.size <= 50)
        assertTrue("新しいお知らせを覚えていない", stored.contains("id-59"))
    }

    // ==================================================== 優先順位・UI --//

    @Test
    fun theAnnouncementWaitsBehindTheOtherDialogs() {
        val pending = RemoteAnnouncement(id = "x", title = "t", body = "b")
        assertTrue(
            AnnouncementGate.shouldShow(pending, false, false, false, false)
        )
        assertFalse(
            "強制アップデートと重ねている",
            AnnouncementGate.shouldShow(pending, true, false, false, false)
        )
        assertFalse(
            "更新のお知らせと重ねている",
            AnnouncementGate.shouldShow(pending, false, true, false, false)
        )
        assertFalse(
            "起動時の「更新しました」と重ねている",
            AnnouncementGate.shouldShow(pending, false, false, true, false)
        )
        assertFalse(
            "引き継ぎのダイアログと重ねている",
            AnnouncementGate.shouldShow(pending, false, false, false, true)
        )
        assertFalse(
            "お知らせが無いのに出している",
            AnnouncementGate.shouldShow(null, false, false, false, false)
        )
    }

    @Test
    fun theDialogDoesNotCloseOnATapOutsideAndRegistersSeen() {
        val main = source("MainScreen.kt")
        val dialog = main.substringAfter("fun AnnouncementDialog(")
        assertTrue("外タップで閉じる設定が無い", dialog.contains("dismissOnClickOutside = false"))
        assertTrue("戻るでダイアログだけを閉じていない", dialog.contains("BackHandler"))
        assertTrue("閉じても既読にしていない", dialog.contains("state.dismissAnnouncement()"))
        assertTrue("詳細を見るが無い", dialog.contains("state.openAnnouncement()"))
        val state = source("AppState.kt")
        val dismiss = state.substringAfter("fun dismissAnnouncement()")
            .substringBefore("fun openAnnouncement()")
        assertTrue("既読を保存していない", dismiss.contains("WidgetPrefs.markAnnouncementSeen"))
        val open = state.substringAfter("fun openAnnouncement()").substringBefore("var remoteVersion")
        assertTrue("URL を表示直前にもう一度確かめていない", open.contains("AnnouncementGate.safeUrl"))
        assertTrue("ブラウザで開いていない", open.contains("Intent.ACTION_VIEW"))
    }

    /**
     * v3.3: 本文中のリンクと「詳細を見る」は、どちらもブラウザを開くだけで、
     * ダイアログを閉じず既読にもしない。既読になって閉じるのは「閉じる」・戻るだけ。
     */
    @Test
    fun openingALinkOrTheDetailsKeepsTheDialogOpenAndUnseen() {
        val main = source("MainScreen.kt")
        val dialog = main.substringAfter("fun AnnouncementDialog(")
        assertTrue("本文のリンクを開いていない", dialog.contains("state.openAnnouncementUrl("))
        val linkHandler = dialog.substringAfter("onLink = {").substringBefore("}")
        assertFalse(
            "本文のリンクでダイアログを閉じている: $linkHandler",
            linkHandler.contains("dismissAnnouncement")
        )

        val state = source("AppState.kt")
        val open = state.substringAfter("fun openAnnouncementUrl(")
            .substringBefore("var remoteVersion")
        assertFalse("URL を開いたときにダイアログを閉じている", open.contains("dismissAnnouncement()"))
        assertFalse("URL を開いたときに既読にしている", open.contains("markAnnouncementSeen"))

        // 「閉じる」ボタンと戻る（onDismissRequest / BackHandler）だけが既読にする。
        val closeButton = dialog.substringAfter("dismissButton")
        assertTrue("「閉じる」で既読にしていない", closeButton.contains("state.dismissAnnouncement()"))
        assertTrue("戻るで閉じていない", dialog.contains("BackHandler { state.dismissAnnouncement() }"))
    }

    @Test
    fun theAnnouncementMaintainsItsPriorityInTheRoot() {
        val root = source("AppRoot.kt")
        assertTrue("お知らせのダイアログを置いていない", root.contains("AnnouncementDialog(state"))
        assertTrue("優先順位を見ていない", root.contains("AnnouncementGate.shouldShow("))
        assertTrue(
            "起動時の「更新しました」が先に出るかを見ていない",
            root.contains("UpdateNotice.shouldShowNow(")
        )
        for (flag in listOf(
            "forcedUpdate = state.forcedUpdate != null",
            "updateDialog = state.showUpdateDialog || state.showVersionDialog",
            "updateNotice = updateNotice.showing",
            "backupDialog = state.backupDialog != null"
        )) {
            assertTrue("優先順位の条件が無い: $flag", root.contains(flag))
        }
        // 起動時に自動で開く処理（LaunchedEffect で URL を開く等）は持たない。
        val dialog = source("MainScreen.kt").substringAfter("fun AnnouncementDialog(")
        assertFalse("勝手にブラウザを開いている", dialog.contains("LaunchedEffect"))
    }

    @Test
    fun theRepositoryConfigShipsAValidAnnouncementForV331() {
        val root = if (File("remote-config/config.json").isFile) File(".") else File("..")
        val jsonBytes = File(root, "remote-config/config.json").readBytes()
        val sig = File(root, "remote-config/config.sig").readText()
        // 配信中のファイルが本番鍵で検証できること（開発鍵では受け付けない）。
        val prodKey = RemoteConfigSignatureVerifier.parseKey(
            RemoteConfigSignatureVerifier.PRODUCTION_PUBLIC_KEY
        )
        assertNotNull("本番公開鍵を読めない", prodKey)
        val verified = RemoteConfigSignatureVerifier.verify(jsonBytes, sig, listOf(prodKey!!))
        assertTrue("リポジトリの config.sig が本番鍵で検証できない: ${verified.reason}", verified.ok)

        val json = String(jsonBytes, Charsets.UTF_8)
        val result = RemoteConfigValidator.validate(json, now, 63)
        assertTrue("リポジトリの config.json が不正: $result", result is RemoteConfigValidator.Result.Ok)
        val config = (result as RemoteConfigValidator.Result.Ok).config
        assertTrue("configVersion が 5 未満のまま", config.configVersion >= 5)
        val announcement = config.announcement
        assertNotNull("config.json にお知らせが無い", announcement)
        assertEquals("お知らせのタイトル", "お知らせ", announcement!!.title)
        assertEquals("対象版が v3.3.1 以降になっていない", "3.3.1", announcement.minVersion)
        assertNull("上限版は付けない", announcement.maxVersion)
        assertTrue("v3.3.1 でお知らせが有効でない", announcement.isActive(now, "3.3.1"))
        assertFalse("v3.3 にも出す設定になっている", announcement.isActive(now, "3.3"))
        assertFalse("ベータ版にも出す設定になっている", announcement.isActive(now, "3.3-beta7"))
        val links = AnnouncementGate.bodySegments(announcement.body)
            .filterIsInstance<AnnouncementGate.BodySegment.Link>()
            .map { it.url }
        assertEquals("本文の Google フォーム2件がリンクにならない: $links", 2, links.size)
        assertTrue(
            "リンク先が Google フォームではない: $links",
            links.all { it.startsWith("https://docs.google.com/forms/d/e/") }
        )
    }

    // ---------------------------------------------------------------- helpers --//

    private fun source(path: String): String =
        File("src/main/java/com/musicwidget/app/$path").readText()

    private fun config(announcement: String? = null): String {
        val extra = if (announcement == null) "" else ""","announcement": $announcement"""
        return """
            {
              "schemaVersion": 1,
              "configVersion": 1,
              "generatedAt": "2026-12-10T00:00:00Z",
              "expiresAt": "2027-03-13T00:00:00Z",
              "minAppVersionCode": 0$extra
            }
        """.trimIndent()
    }

    /** 署名付きで保存し、[RemoteConfigManager.active] が読める状態にする。 */
    private fun saveConfig(
        id: String = "v33-notice",
        announcementExpiresAt: Long
    ): Boolean {
        val json = config(
            announcement = """
                {
                  "id": "$id",
                  "title": "お知らせ",
                  "body": "本文です。",
                  "url": "https://github.com/Uraaaaan/music-widget/releases/tag/v3.3",
                  "expiresAt": $announcementExpiresAt
                }
            """.trimIndent()
        )
        val raw = json.toByteArray(Charsets.UTF_8)
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(keys.private)
        signer.update(raw)
        val signature = Base64.getEncoder().encodeToString(signer.sign())
        val saved = RemoteConfigManager.saveAtomically(context, raw, signature)
        assertTrue("設定を保存できない", saved)
        return saved
    }
}
