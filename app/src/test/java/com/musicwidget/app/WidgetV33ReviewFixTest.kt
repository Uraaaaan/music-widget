package com.musicwidget.app

import android.content.Context
import androidx.compose.ui.graphics.Color
import java.io.File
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

/**
 * v3.3: お知らせ機能のレビュー指摘（4点）の修正を確かめる。
 *
 *  1. 更新通知（「更新しました」）を閉じた後もお知らせがブロックされる問題
 *  2. `minVersion` > `maxVersion` の設定拒否
 *  3. 本文中の URL をタップできるようにする（安全な URL だけ）
 *  4. README のリリース状況を実態に合わせる
 *
 * 5点目の既読 ID の50件制限は変更せず、そのまま（[WidgetV33AnnouncementTest] が見る）。
 * ダイアログの実寸・タップの実機動作はここでは確かめない（実機確認は未実施）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WidgetV33ReviewFixTest {

    private val context: Context = RuntimeEnvironment.getApplication()

    /** active() は端末の現在時刻で期限を見るので、テストの基準も現在時刻にする。 */
    private val now = System.currentTimeMillis()

    @Before
    fun setUp() {
        WidgetPrefs.reset(context)
    }

    // ============================================ 1. 更新通知が閉じない問題 --//

    @Test
    fun closingTheUpdateNoticeLetsTheAnnouncementShow() {
        val pending = RemoteAnnouncement(id = "x", title = "t", body = "b")
        // 起動直後: 更新通知が出ている間は、お知らせを重ねない。
        val notice = UpdateNoticeVisibility(true)
        assertTrue(notice.showing)
        assertFalse(
            "更新通知と重ねてお知らせを出している",
            AnnouncementGate.shouldShow(
                pending = pending,
                forcedUpdate = false,
                updateDialog = false,
                updateNotice = notice.showing,
                backupDialog = false
            )
        )

        // 閉じた: ここで状態が false にならないと、お知らせが二度と出ない。
        notice.close()
        assertFalse("閉じても「表示中」のままになっている", notice.showing)
        assertTrue(
            "更新通知を閉じた直後にお知らせを出せない",
            AnnouncementGate.shouldShow(
                pending = pending,
                forcedUpdate = false,
                updateDialog = false,
                updateNotice = notice.showing,
                backupDialog = false
            )
        )
    }

    @Test
    fun theVisibilityStartsHiddenWhenThereIsNoUpdateNotice() {
        val notice = UpdateNoticeVisibility(false)
        assertFalse(notice.showing)
        // 閉じる操作は何度来ても安全（戻るジェスチャーと「OK」の二重呼び出し）。
        notice.close()
        assertFalse(notice.showing)
    }

    @Test
    fun theRootHoldsTheUpdateNoticeStateAndClearsItOnClose() {
        val root = source("AppRoot.kt")
        // 以前の「出した時点の値を val で固定する」書き方が残っていないこと。
        assertFalse(
            "起動時の値を val で固定している（閉じてもお知らせが出ない）",
            root.contains("val updateNoticeDue = remember")
        )
        assertTrue(
            "表示中かどうかを State で持っていない",
            root.contains("UpdateNoticeVisibility(UpdateNotice.shouldShowNow(")
        )
        assertTrue("ダイアログに表示中を渡していない", root.contains("showing = updateNotice.showing"))
        assertTrue("閉じたことを状態に反映していない", root.contains("onDismiss = { updateNotice.close() }"))
        assertTrue(
            "お知らせの優先順位に、いまの表示状態を渡していない",
            root.contains("updateNotice = updateNotice.showing")
        )

        val dialog = source("UpdateNotice.kt").substringAfter("fun UpdateNoticeDialog(")
        assertTrue("閉じたことを親に返していない", dialog.contains("onDismiss()"))
        assertFalse(
            "ダイアログが自分の中だけで表示を決めている（親が状態を持てない）",
            dialog.contains("var show by remember")
        )
    }

    // ============================================ 2. 逆のバージョン範囲の拒否 --//

    @Test
    fun aReversedVersionRangeIsRejectedAsAConfigError() {
        val json = """
            {"id": "x", "title": "t", "body": "b", "minVersion": "3.4", "maxVersion": "3.3"}
        """.trimIndent()
        val result = RemoteConfigValidator.validate(config(announcement = json), now)
        assertTrue("min > max の範囲を受け付けている: $result", result is RemoteConfigValidator.Result.Error)
        assertEquals(
            RemoteConfigStatus.INVALID,
            (result as RemoteConfigValidator.Result.Error).status
        )
    }

    @Test
    fun aNormalOrOneSidedVersionRangeIsAccepted() {
        for (json in listOf(
            """{"id": "x", "title": "t", "body": "b", "minVersion": "3.3", "maxVersion": "3.3"}""",
            """{"id": "x", "title": "t", "body": "b", "minVersion": "3.2", "maxVersion": "3.4"}""",
            """{"id": "x", "title": "t", "body": "b", "minVersion": "3.3"}""",
            """{"id": "x", "title": "t", "body": "b", "maxVersion": "3.3"}"""
        )) {
            val result = RemoteConfigValidator.validate(config(announcement = json), now)
            assertTrue("正しい範囲を拒否している: $json / $result", result is RemoteConfigValidator.Result.Ok)
        }
    }

    // ============================================ 3. 本文中の URL をリンクに --//

    @Test
    fun aSafeUrlInTheBodyBecomesALinkAndTheRestStaysText() {
        val body = "公開しました。https://github.com/Uraaaaan/music-widget/releases/tag/v3.3 を確認してください。"
        val segments = AnnouncementGate.bodySegments(body)
        assertEquals("本文の区切りが想定と違う: $segments", 3, segments.size)
        assertEquals(
            AnnouncementGate.BodySegment.Plain("公開しました。"),
            segments[0]
        )
        assertEquals(
            AnnouncementGate.BodySegment.Link(
                text = "https://github.com/Uraaaaan/music-widget/releases/tag/v3.3",
                url = "https://github.com/Uraaaaan/music-widget/releases/tag/v3.3"
            ),
            segments[1]
        )
        assertEquals(AnnouncementGate.BodySegment.Plain(" を確認してください。"), segments[2])
    }

    @Test
    fun onlyTheAllowedHttpsHostsBecomeLinks() {
        val body = listOf(
            "https://github.com/Uraaaaan/music-widget",
            "https://www.github.com/Uraaaaan/music-widget",
            "http://github.com/Uraaaaan/music-widget",
            "https://evil.example.com/phish",
            "https://github.com@evil.example.com/x",
            "https://evilgithub.com/x"
        ).joinToString(" ")
        val links = AnnouncementGate.bodySegments(body)
            .filterIsInstance<AnnouncementGate.BodySegment.Link>()
        assertEquals("安全でない URL までリンクにしている: $links", 2, links.size)
        assertEquals("https://github.com/Uraaaaan/music-widget", links[0].url)
        assertEquals("https://www.github.com/Uraaaaan/music-widget", links[1].url)
        // リンクにしなかった URL は、本文の文字として残る。
        val plain = AnnouncementGate.bodySegments(body)
            .filterIsInstance<AnnouncementGate.BodySegment.Plain>()
            .joinToString("") { it.text }
        assertTrue("http の URL を消している", plain.contains("http://github.com/Uraaaaan/music-widget"))
        assertTrue("別ドメインの URL を消している", plain.contains("https://evil.example.com/phish"))
        assertTrue("偽装 URL を消している", plain.contains("https://github.com@evil.example.com/x"))
    }

    @Test
    fun theUrlStopsBeforeJapaneseTextAndTrailingPunctuation() {
        val segments = AnnouncementGate.bodySegments("詳細はhttps://github.com/xです。")
        assertEquals("本文の区切りが想定と違う: $segments", 3, segments.size)
        assertEquals(AnnouncementGate.BodySegment.Plain("詳細は"), segments[0])
        assertEquals(
            AnnouncementGate.BodySegment.Link("https://github.com/x", "https://github.com/x"),
            segments[1]
        )
        assertEquals(AnnouncementGate.BodySegment.Plain("です。"), segments[2])

        // URL の直後に付いた句読点・閉じ括弧はリンクに含めない。
        val trailing = AnnouncementGate.bodySegments("(https://github.com/x).")
            .filterIsInstance<AnnouncementGate.BodySegment.Link>()
        assertEquals(1, trailing.size)
        assertEquals("https://github.com/x", trailing[0].url)
    }

    @Test
    fun aBodyWithoutUrlsStaysPlainText() {
        val segments = AnnouncementGate.bodySegments("お知らせです。")
        assertEquals(1, segments.size)
        assertEquals(AnnouncementGate.BodySegment.Plain("お知らせです。"), segments[0])
        assertTrue("空の本文で何か作っている", AnnouncementGate.bodySegments("").isEmpty())
    }

    @Test
    fun theAnnotatedBodyLinksOnlyTheSafeUrls() {
        val body = "http://github.com/a と https://evil.example.com/b と https://github.com/c"
        val annotated = AnnouncementGate.annotatedBody(body, Color.Blue, onLink = {})
        assertEquals("本文の文字を変えている", body, annotated.text)
        val links = annotated.getLinkAnnotations(0, annotated.length)
        assertEquals("安全でない URL までリンクにしている: $links", 1, links.size)
        val url = (links[0].item as androidx.compose.ui.text.LinkAnnotation.Clickable).tag
        assertEquals("https://github.com/c", url)
    }

    @Test
    fun theDialogLinksTheBodyAndOpensOnlyThroughTheGate() {
        val dialog = source("MainScreen.kt").substringAfter("fun AnnouncementDialog(")
        assertTrue("本文をリンク付きにしていない", dialog.contains("AnnouncementGate.annotatedBody("))
        assertTrue("本文のリンクを開いていない", dialog.contains("state.openAnnouncementUrl("))

        val state = source("AppState.kt").substringAfter("fun openAnnouncementUrl(")
        assertTrue("表示直前にもう一度 URL を確かめていない", state.contains("AnnouncementGate.safeUrl("))
        assertTrue("ブラウザで開いていない", state.contains("Intent.ACTION_VIEW"))
        // v3.3: 本文のリンクも「詳細を見る」も、開くだけでダイアログは閉じない。
        assertFalse("開いたあとダイアログを閉じている", state.contains("dismissAnnouncement()"))
    }

    // ================================================== 4. README の実態 --//

    @Test
    fun theReadmeReleaseStatusMatchesTheCurrentStage() {
        val readme = readme()
        // v3.3: 全件テスト・Lint・ビルド・署名までローカルで確認済み。
        assertTrue(
            "確認した全件テストを書いていない",
            readme.contains("全件ユニットテスト")
        )
        assertTrue("Lint の確認を書いていない", readme.contains("lintDebug"))
        assertTrue("署名の確認を書いていない", readme.contains("Release APK の署名確認"))
        assertFalse(
            "過ぎた予定（最終テスト・ビルドはこれから）が残っている",
            readme.contains("最終テスト（全件テスト・Lint）・Debug/Release ビルド・署名・GitHub Release への公開はこれから")
        )
        assertFalse(
            "過ぎた予定（最終文面は後日指定）が残っている",
            readme.contains("最終文面は本人が後日指定")
        )
        assertTrue(
            "GitHub Release に公開済みであることを書いていない",
            readme.contains("正式版として公開済み")
        )
        assertFalse(
            "公開済みなのに「GitHub への push・Release 公開と実機での確認はこれから」が残っている",
            readme.contains("GitHub への push・Release 公開と実機での確認はこれから")
        )
        assertFalse(
            "公開済みなのに「GitHub Release への公開はこれから」が残っている",
            readme.contains("GitHub Release への公開と、実機での確認はこれから（未実施）")
        )
        assertTrue(
            "実機確認が未実施であることを書いていない",
            readme.contains("実機での確認はこれから（未実施）")
        )
    }

    // ================================== プライバシーポリシー（お知らせ対応） --//

    @Test
    fun thePrivacyPolicyRendersNewlinesAndQuotesAsText() {
        val body = PrivacyPolicy.body(context)
        assertTrue("改行が実際の改行になっていない", body.contains("\n\n"))
        assertFalse("「\\n」がそのまま出ている", body.contains("\\n"))
        assertFalse("「\\\"」がそのまま出ている", body.contains("\\\""))
        assertTrue("リンク先の表記が消えている", body.contains("「github.com」"))
        assertTrue("リンク先の表記が消えている", body.contains("「www.github.com」"))
        assertTrue(
            "お知らせの節が文字列として読めない",
            body.contains("外部設定によるお知らせはアプリ内のダイアログとして表示するため、この通知権限を必要としません。")
        )
        assertTrue("既読IDの上限が読めない", body.contains("保存する既読IDは最大50件です。"))
    }

    @Test
    fun thePrivacyPolicyCoversTheAnnouncementFeature() {
        val strings = File("src/main/res/values/strings.xml").readText()
        // v3.3.5: 本文は aapt2 の1文字列 32KB 上限を避けるため privacy_body_1〜3 に分割。
        val body = listOf("privacy_body_1", "privacy_body_2", "privacy_body_3").joinToString("") { name ->
            strings.substringAfter("name=\"$name\"").substringAfter(">").substringBefore("</string>")
        }

        // 1-1: 通知権限は新しい版のシステム通知だけに使い、お知らせは権限不要。
        assertTrue(
            "通知権限の説明を差し替えていない",
            body.contains("GitHubから新しいアプリバージョンが公開されたことを知らせるシステム通知に使用します")
        )
        assertTrue(
            "アプリ内のお知らせに通知権限が不要であることを書いていない",
            body.contains("外部設定によるお知らせはアプリ内のダイアログとして表示するため、この通知権限を必要としません。")
        )
        assertFalse(
            "古い通知権限の説明が残っている",
            body.contains("新しいバージョンのお知らせなど、本アプリの通知表示に使用します")
        )

        // 1-3: 既読 ID の保存先・上限・自動バックアップ対象外。
        assertTrue(
            "既読 ID を保存することを箇条書きに書いていない",
            body.contains("- お知らせの表示済み状態を管理するためのお知らせID")
        )
        assertTrue(
            "保存先（widget_prefs）を書いていない",
            body.contains("端末内の設定領域（widget_prefs）に保存します")
        )
        assertTrue("上限（50件）を書いていない", body.contains("保存する既読IDは最大50件です"))
        assertTrue(
            "自動バックアップ対象外であることを書いていない",
            body.contains("既読IDはAndroidの自動バックアップ対象ではありません")
        )
        // 実装（WidgetPrefs）の上限と一致していること。
        assertTrue(
            "50件の上限が実装と食い違っている",
            File("src/main/java/com/musicwidget/app/WidgetPrefs.kt")
                .readText()
                .contains("MAX_SEEN_ANNOUNCEMENTS = 50")
        )

        // 2-4: お知らせに含まれる情報・表示条件・リンク先の限定。
        for (line in listOf(
            "外部設定データには、任意のお知らせ情報が含まれる場合があります。",
            "- お知らせを識別するID",
            "- 表示対象とするアプリバージョンの下限・上限（任意）",
            "取得したお知らせは、アプリのバージョンや表示期限などの条件を満たし、"
                + "端末内に表示済みIDとして記録されていない場合に、アプリ内のダイアログとして表示します。",
            "同じIDのお知らせは、表示済みとして記録されている間は再表示しません。",
            "お知らせの表示および既読管理のために、曲名・アーティスト名・再生履歴・歌詞本文・"
                + "端末固有ID・位置情報などの利用者情報を外部へ送信することはありません。",
            "お知らせ本文にHTTPSのURLが含まれる場合、許可されたリンクを利用者がタップすると、"
                + "AndroidのURL起動機能を通じてリンク先を開きます。",
            "また、お知らせに詳細ページのURLが設定されている場合は、"
                + "ダイアログ内の「詳細を見る」ボタンからも開くことができます。",
            "本文中のリンクと詳細ページのURLはいずれも、HTTPS接続（ポート443、利用者情報なし、"
                + "IPアドレスの直接指定なし）の「github.com」「www.github.com」「docs.google.com」"
                + "「forms.gle」「x.com」「twitter.com」に限定しています。",
            "それ以外のURLはリンクとして扱いません。",
            "リンク先を開く場合、接続先にIPアドレスやアクセス日時など、通常の通信に必要な情報が伝わる場合があります。"
        )) {
            assertTrue("2-4 の追記が無い: $line", body.contains(line))
        }

        // 5: 完全初期化で既読 ID も消える（外部設定データとは別項目）。
        assertTrue(
            "完全初期化の一覧に既読 ID が無い",
            body.contains("- 外部設定データおよびそのキャッシュ\\n- お知らせの表示済みID\\n- 共有画像のキャッシュ")
        )

        // v3.3.5: 1-1 節・2-4 節を更新したので、最終更新日を 2026年12月19日に更新。
        assertTrue(
            "最終更新日を変えている",
            strings.contains("<string name=\"privacy_updated\">最終更新日：2026年12月20日</string>")
        )
        // XML として読めること（エスケープ漏れの検出）。
        org.json.JSONObject("{}")
        val parsed = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/values/strings.xml"))
        assertNotNull("strings.xml を XML として読めない", parsed)
    }

    // ------------------------------------------------------------- helpers --//

    private fun source(path: String): String =
        File("src/main/java/com/musicwidget/app/$path").readText()

    private fun readme(): String {
        // テストの作業ディレクトリは app モジュール（android { } の testOptions による）。
        val file = if (File("README.md").isFile) File("README.md") else File("../README.md")
        return file.readText()
    }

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
}
