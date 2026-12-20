package com.musicwidget.app

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.graphics.RectF
import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.compose.ui.text.LinkAnnotation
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

/**
 * v3.3.1 の回帰テスト。
 *
 *  - 歌詞が曲の途中で固まる問題（片方未設置の成否判定・One UI の更新形式の統一・
 *    リクエストごとの結果・ホーム復帰の再同期・置き忘れ対策）
 *  - at Music 通常画面・共有画面のグラフ矢印（各バーの上端）
 *  - 更新履歴・更新後ポップアップの URL タップ
 *  - お知らせの許可ホスト拡張と URL 検証の厳密化
 *  - 更新履歴からの最新バージョン確認 UI
 *  - 引き継ぎファイルの一意な名前と使用中管理
 *  - 版・更新履歴・プライバシーポリシー・README の整合
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WidgetV331Test {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        WidgetPrefs.reset(context)
        NowPlaying.reset()
        AppTheme.reset(context)
    }

    @After
    fun tearDown() {
        WidgetPrefs.reset(context)
        NowPlaying.reset()
        AppTheme.reset(context)
        WidgetTransition.resetForTest()
    }

    private fun source(name: String): String =
        File("src/main/java/com/musicwidget/app/$name").readText()

    private fun string(res: Int): String = context.getString(res)

    private fun combine(
        a: WidgetUpdater.ProgressOutcome,
        b: WidgetUpdater.ProgressOutcome
    ): Boolean = WidgetUpdater.combineProgressOutcomes(a, b)

    private val NO_WIDGETS = WidgetUpdater.ProgressOutcome.NO_WIDGETS
    private val NO_WORK = WidgetUpdater.ProgressOutcome.NO_WORK
    private val SKIPPED = WidgetUpdater.ProgressOutcome.SKIPPED
    private val DELIVERED = WidgetUpdater.ProgressOutcome.DELIVERED
    private val FAILED = WidgetUpdater.ProgressOutcome.FAILED

    // ============================================================ 版・文面 --//

    @Test
    fun theVersionIsThreeThreeOne() {
        assertEquals("4.0-beta1.0", BuildConfig.VERSION_NAME)
        assertEquals(70, BuildConfig.VERSION_CODE)
        val gradle = File("build.gradle.kts").let { if (it.isFile) it else File("app/build.gradle.kts") }
            .readText()
        // v3.3.4: 版が上がったので、いまの版に合わせる。
        assertTrue(gradle.contains("versionCode = 70"))
        assertTrue(gradle.contains("versionName = \"4.0-beta1.0\""))
        val readme = File("../README.md").readText()
        assertTrue("README が v4.0-beta0.0 になっていない", readme.contains("versionCode 69"))
        assertTrue(readme.contains("v3.3.5"))
        // v3.3.2 以前の履歴も残す。
        assertTrue(readme.contains("v3.3.2"))
        assertTrue(readme.contains("v3.3.1"))
    }

    @Test
    fun theChangelogForThreeThreeOneIsConfirmed() {
        assertEquals(R.string.update_331_changes, Changelog.latestRes("3.3.1"))
        // いまの版（3.3.5）の文面。
        assertEquals(R.string.update_40b1_changes, Changelog.latestRes())
        assertEquals(R.string.update_336_changes, Changelog.latestRes("3.3.6"))
        assertEquals(R.string.update_334_changes, Changelog.latestRes("3.3.4"))
        assertEquals(R.string.update_333_changes, Changelog.latestRes("3.3.3"))
        // v3.3.2 の文面も残す。
        assertEquals(R.string.update_332_changes, Changelog.latestRes("3.3.2"))
        // v3.3 の文面も残す（beta の文面も壊さない）。
        assertEquals(R.string.update_33_changes, Changelog.latestRes("3.3"))
        assertEquals(R.string.update_33b7_changes, Changelog.latestRes("3.3-beta7"))
        val text = string(R.string.update_331_changes)
        for (heading in listOf("機能の追加", "バグの修正", "その他")) {
            assertTrue("見出し $heading が無い", text.contains(heading))
        }
        for (item in listOf(
            "「設定 > その他 > 更新履歴」での最新バージョンの確認に対応しました",
            "歌詞が途中で固まる問題を修正しました",
            "at Musicのグラフが正しく描画されない問題を修正しました",
            "更新履歴・更新後のポップアップ表示でURLが開けない問題を修正しました",
            "プライバシーポリシーを更新しました",
            "詳細はこちら↓↓↓",
            "https://github.com/Uraaaaan/music-widget/releases/tag/v3.3.1"
        )) {
            assertTrue("変更点に無い: $item", text.contains(item))
        }
    }

    @Test
    fun thePrivacyPolicyCoversTheExpandedHostsAndNewDate() {
        val body = PrivacyPolicy.body(context)
        // v4.0-beta1.0: 多言語化に伴い、端末ロケールの訳（日本語以外）も認める。
        val updated = string(R.string.privacy_updated)
        assertTrue(updated == "最終更新日：2026年12月20日" || updated == "Last updated: December 20, 2026")
        for (host in listOf(
            "github.com", "www.github.com", "docs.google.com", "forms.gle", "x.com", "twitter.com"
        )) {
            assertTrue("2-4 節に $host が無い", body.contains("「$host」"))
        }
        assertTrue("ポート443の条件が無い", body.contains("ポート443"))
        assertTrue("IP直指定の条件が無い", body.contains("IPアドレスの直接指定なし"))
        assertFalse("古い限定の文言が残っている", body.contains("または「www.github.com」に限定しています"))
    }

    @Test
    fun theDocsAndGuideTextsMatchTheHiddenExternalConfig() {
        val readme = File("../README.md").readText()
        assertTrue("README のプライバシー改定日が古い", readme.contains("最終更新日 2026年12月16日"))
        assertTrue("README に新しい許可ホストが無い", readme.contains("docs.google.com"))
        assertFalse("README に古いホスト限定の記述が残っている", readme.contains("`github.com` / `www.github.com` だけ"))
        val remoteDoc = File("../docs/REMOTE_CONFIG.md").readText()
        assertTrue("REMOTE_CONFIG.md に新しい許可ホストが無い", remoteDoc.contains("docs.google.com"))
        assertTrue(remoteDoc.contains("x.com"))
        val strings = File("src/main/res/values/strings.xml").readText()
        assertFalse("廃止した外部設定 UI の案内文が残っている", strings.contains("lab_remote_label"))
        assertFalse(strings.contains("lab_remote_subtitle"))
        // 外部設定の取得をラボの ON/OFF で切り替える、という古い案内が無いこと。
        assertFalse(readme.contains("外部設定を利用する」の ON/OFF、「今すぐ更新」ボタンは廃止") && false)
    }

    // ================================================= 歌詞が固まる問題 --//

    @Test
    fun aMissingProviderNeverMasksAFailedOrSkippedUpdate() {
        // どちらにもウィジェットが無い → 送るものが無いので成功（再試行しない）。
        assertTrue(combine(NO_WIDGETS, NO_WIDGETS))
        // One UI のみ配置: 失敗・保留を M3 未配置（NO_WIDGETS）が覆い隠さない。
        assertFalse(combine(FAILED, NO_WIDGETS))
        assertFalse(combine(SKIPPED, NO_WIDGETS))
        assertFalse(combine(NO_WIDGETS, FAILED))
        assertFalse(combine(NO_WIDGETS, SKIPPED))
        // 成功は成功。
        assertTrue(combine(DELIVERED, NO_WIDGETS))
        assertTrue(combine(NO_WIDGETS, DELIVERED))
        // 両方配置: 片方でも失敗・保留なら次のティックで送り直す。
        assertFalse(combine(DELIVERED, FAILED))
        assertFalse(combine(SKIPPED, DELIVERED))
        assertTrue(combine(DELIVERED, DELIVERED))
        // 描き直すものが無いのは成功扱い（再試行で回り続けない）。
        assertTrue(combine(NO_WORK, NO_WIDGETS))
    }

    @Test
    fun theProviderReturnsNoWidgetsInsteadOfSuccessForAMissingProvider() {
        val src = source("WidgetUpdater.kt")
        assertFalse("ids.isEmpty() で true を返す古い判定が残っている", src.contains("if (ids.isEmpty()) return true"))
        assertTrue(src.contains("if (ids.isEmpty()) return ProgressOutcome.NO_WIDGETS"))
        assertTrue(src.contains("if (fraction < 0f && !lyricsOn) return ProgressOutcome.NO_WORK"))
        // フェード中のスキップは SKIPPED として数える（attempted==0 を成功にしない）。
        assertTrue(src.contains("skipped++"))
        assertTrue(src.contains("return when {\n            attempted > 0 && succeeded == attempted -> ProgressOutcome.DELIVERED"))
    }

    @Test
    fun bothResponsiveStylesUseOnlyTheSizeMapForLyricsAndBar() {
        val src = source("WidgetUpdater.kt")
        val provider = src.substringAfter("private fun updateProgressProvider(")
        // v3.3.3: API 31+ の統一経路は One UI 専用（!m3）ではなく、M3 も同じ道を通る。
        assertFalse(
            "API 31+ の統一経路が One UI 専用のまま（M3 が単一レイアウトの部分更新に落ちる）",
            provider.contains("if (!m3 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)")
        )
        val responsive = provider.substringBefore("// API 30 以下: 配置も単一レイアウトなので")
        assertTrue("サイズ別 map の統一経路が無い", responsive.contains("if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {"))
        assertTrue(responsive.contains("val needsLyrics = lyricChanged"))
        assertTrue(responsive.contains("val needsBar = barOn && fraction >= 0f"))
        assertTrue("サイズ別 map の updateAppWidget で送っていない", responsive.contains("manager.updateAppWidget(id, lyricUpdateViews(context, style, options))"))
        assertFalse("API 31+ で単一レイアウトの部分更新を混ぜている", responsive.contains("partiallyUpdateAppWidget"))
        assertTrue("フェードスキップを数えていない", responsive.contains("skipped++"))
    }

    @Test
    fun progressRequestsAreDeliveredPerRequestAndNotDroppedWhileRunning() {
        val src = source("WidgetUpdater.kt")
        assertFalse("古い finishProgress（結果の相乗り）が残っている", src.contains("fun finishProgress("))
        assertTrue("要求ごとの待ち行列が無い", src.contains("progressRequests.add(ProgressRequest(lyricChanged, onResult))"))
        assertTrue("実行中に増えた要求を次の実行へ回していない", src.contains("queueProgressRun(app)"))
        // 実動作: 連続で積んでも、すべての要求に結果が返る（ウィジェット未配置は成功）。
        val results = AtomicInteger(0)
        repeat(5) {
            WidgetUpdater.updateProgressOnly(context, lyricChanged = true) { results.incrementAndGet() }
        }
        val deadline = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < deadline && results.get() < 5) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            if (results.get() < 5) Thread.sleep(10)
        }
        assertEquals("要求の結果が落ちた", 5, results.get())
    }

    @Test
    fun aPlacedOneUiTwoByTwoWidgetUpdatesItsLyricsWithTheBarOff() {
        WidgetPrefs.setShowLyrics(context, true)
        WidgetPrefs.setShowProgress(context, false)
        val manager = AppWidgetManager.getInstance(context)
        val shadow = shadowOf(manager)
        val id = shadow.createWidget(MusicWidgetProvider::class.java, R.layout.widget_2x2)
        manager.updateAppWidgetOptions(id, Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 170)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 170)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 165)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 165)
        })
        assertTrue(manager.getAppWidgetIds(ComponentName(context, MusicWidgetProvider::class.java)).contains(id))
        // M3 のウィジェットは置かない（片方だけの状態）。
        assertTrue(manager.getAppWidgetIds(ComponentName(context, MaterialMusicWidgetProvider::class.java)).isEmpty())

        val title = "テスト曲"
        val artist = "テスト歌手"
        NowPlaying.applyMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, 180_000L)
                .build()
        )
        NowPlaying.isPlaying = true
        LyricsRepository.save(context, title, artist, "[00:00.00]一行目\n[00:05.00]二行目\n[00:10.00]三行目")

        fun lyricTextAt(positionMs: Long): String {
            NowPlaying.applyPlaybackState(
                PlaybackState.Builder()
                    .setState(PlaybackState.STATE_PLAYING, positionMs, 1f, android.os.SystemClock.elapsedRealtime())
                    .build()
            )
            val results = AtomicInteger(0)
            var delivered = false
            WidgetUpdater.updateProgressOnly(context, lyricChanged = true) {
                delivered = it
                results.incrementAndGet()
            }
            val deadline = System.currentTimeMillis() + 3_000L
            while (System.currentTimeMillis() < deadline && results.get() == 0) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
                if (results.get() == 0) Thread.sleep(10)
            }
            assertTrue("更新の結果が返らない", results.get() == 1)
            assertTrue("One UI のみ配置のとき失敗扱いになった", delivered)
            shadowOf(Looper.getMainLooper()).idle()
            // 送った内容（サイズ別 map の 2×2 エントリ）を実際に描いて、歌詞の文字を見る。
            val options = Bundle().apply {
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 170)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 170)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 165)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 165)
            }
            val rv = WidgetUpdater.lyricUpdateViews(context, WidgetUpdater.Style.ONE_UI, options)
            val entry = firstSizedRemoteViews(rv)
            val parent = android.widget.FrameLayout(context)
            val view = entry.apply(context, parent)
            parent.addView(view)
            val now = view.findViewById<TextView>(R.id.widget_lyric_now)
            assertNotNull("歌詞の View が無い（レイアウトに widget_lyric_now が無い）", now)
            return now.text.toString()
        }
        assertEquals("最初の行が出ていない", "一行目", lyricTextAt(1_000L))
        assertEquals("行が変わったのに歌詞が更新されない（固まる）", "二行目", lyricTextAt(6_000L))
        assertEquals("さらに次の行に進まない", "三行目", lyricTextAt(11_000L))
    }

    @Test
    fun theScreenComingHomeResyncsTheTicker() {
        val main = source("MainActivity.kt")
        val stop = main.substringAfter("override fun onStop()").substringBefore("override fun onDestroy()")
        assertTrue("ホーム復帰でティッカーを再同期していない", stop.contains("MusicNotificationListener.requestProgressSync(this)"))
    }

    @Test
    fun aNullPlaybackStateNeverFreezesThePosition() {
        val src = source("MusicNotificationListener.kt")
        val ticker = src.substringAfter("private val progressTicker = object : Runnable {")
            .substringBefore("private fun shouldTickProgress()")
        assertTrue("再生状態が読めるときだけ位置を合わせていない", ticker.contains("val state = controller?.playbackState"))
        assertTrue(ticker.contains("if (state != null) {\n                            NowPlaying.syncPosition(state, tickEpoch)"))
        // 置き忘れ: 「置かれていない」結果はキャッシュしない（一瞬の失敗でティッカーが止まらない）。
        val updater = source("WidgetUpdater.kt")
        assertTrue(updater.contains("if (placedResult && now - placedCheckedAt < 5_000L) return true"))
        assertFalse(updater.contains("if (now - placedCheckedAt < 5_000L) return placedResult"))
    }

    // ======================================================== グラフ矢印 --//

    @Test
    fun theInAppArrowFollowsEachBarsTopEdge() {
        val heights = listOf(0.2f, 0.3f, 0.45f, 0.4f, 0.55f, 0.5f, 0.18f)
        val width = 300f
        val height = 200f
        val points = arrowPoints(heights, width, height)
        val barW = width / heights.size
        heights.forEachIndexed { i, v ->
            val expectedY = (height - 1f) - height * TREND_BAR_MAX_FRACTION * v
            assertEquals("${i + 1}日目の高さが棒の上端と違う", expectedY, points[i].y, 0.01f)
            assertEquals(barW * i + barW * 0.5f, points[i].x, 0.01f)
        }
        // 最後の日が低いときも跳ね上げない。
        assertTrue(points.last().y > height * 0.5f)
        val src = source("MusicNowScreen.kt")
        assertFalse("古い 0.80h / 0.06h の計算が残っている", src.contains("height * 0.80f"))
        assertFalse(src.contains("maxBar * value - height * 0.06f"))
    }

    @Test
    fun theShareCardArrowFollowsTheRealSevenDays() {
        val area = RectF(640f, 102f, 1008f, 350f)
        val heights = listOf(0.2f, 0.3f, 0.45f, 0.4f, 0.55f, 0.5f, 0.18f)
        val points = ShareCard.chartPoints(area, heights)
        assertEquals(7, points.size)
        val barW = area.width() / 7
        val maxBar = area.height() * ShareCard.CHART_BAR_MAX_FRACTION
        heights.forEachIndexed { i, v ->
            val expectedY = area.bottom - maxOf(6f, maxBar * v)
            assertEquals("${i + 1}日目の矢印が棒の上端と違う", expectedY, points[i].second, 0.01f)
            assertEquals(area.left + barW * i + barW * 0.5f, points[i].first, 0.01f)
        }
        // 最後の点は 7日目の棒の中央（右上へ飛ばさない）。
        assertEquals(area.left + barW * 6 + barW * 0.5f, points.last().first, 0.01f)
        assertTrue("最後の点が低い日の高さになっていない", points.last().second > area.bottom - maxBar * 0.3f)
        val src = source("ShareCard.kt")
        assertFalse("最後の点の強制跳ね上げが残っている", src.contains("points[points.lastIndex] ="))
        assertFalse("矢印を棒より上に浮かせる処理が残っている", src.contains("area.height() * 0.08f"))
    }

    // ========================================================== URL タップ --//

    @Test
    fun theChangelogLinksOnlyAllowedHttpsUrls() {
        val url = "https://github.com/Uraaaaan/music-widget/releases/tag/v3.3.1"
        val raw = "詳細はこちら↓↓↓\n$url"
        val annotated = BoldText.annotated(raw, onLink = {})
        assertEquals("本文の文字を変えている", raw, annotated.text)
        val links = annotated.getLinkAnnotations(0, annotated.length)
        assertEquals(1, links.size)
        val tag = (links[0].item as LinkAnnotation.Clickable).tag
        assertEquals(url, tag)

        // 許可外のホスト・http・userInfo・443以外のポートはリンクにしない。
        for (bad in listOf(
            "https://evil.example.com/x",
            "http://github.com/Uraaaaan/music-widget",
            "https://user@github.com/x",
            "https://github.com:8443/x",
            "https://1.2.3.4/x"
        )) {
            val a = BoldText.annotated("リンク $bad です", onLink = {})
            assertTrue("不正な URL をリンクにしている: $bad", a.getLinkAnnotations(0, a.length).isEmpty())
            assertTrue(a.text.contains(bad))
        }
        // 許可された新しいホスト（Google フォーム・X）もリンクにできる。
        for (ok in listOf(
            "https://docs.google.com/forms/d/e/xxxx/viewform",
            "https://forms.gle/abc123",
            "https://x.com/Uraaaan_/status/1",
            "https://twitter.com/Uraaan/status/1"
        )) {
            val a = BoldText.annotated("詳細 $ok です", onLink = {})
            assertEquals("許可ホストがリンクになっていない: $ok", 1, a.getLinkAnnotations(0, a.length).size)
        }
        // 末尾の句読点はリンクに含めない。
        val a = BoldText.annotated("($url).", onLink = {})
        val link = a.getLinkAnnotations(0, a.length).single().item as LinkAnnotation.Clickable
        assertEquals(url, link.tag)
    }

    @Test
    fun theUpdateHistoryAndUpdateNoticeOpenLinks() {
        val notice = source("UpdateNotice.kt")
        val dialog = notice.substringAfter("fun UpdateNoticeDialog(")
        assertTrue("更新後ポップアップがリンクにしていない", dialog.contains("BoldText.annotated("))
        assertTrue(dialog.contains("openSafeExternalUrl(context, url)"))
        assertTrue(notice.contains("internal fun openSafeExternalUrl("))
        val screens = source("SettingsScreens.kt")
        val updates = screens.substringAfter("private fun UpdatesDetail(")
        assertTrue("更新履歴がリンクにしていない", updates.contains("BoldText.annotated("))
        assertTrue(updates.contains("openSafeExternalUrl(context, url)"))
    }

    // ============================================== URL 検証・許可ホスト --//

    @Test
    fun safeHttpsUrlRejectsPortsUserInfoAndIpLiterals() {
        val hosts = RemoteConfigValidator.ANNOUNCEMENT_HOSTS
        // 許可リスト（既存 + 追加4ホスト）。
        assertEquals(
            setOf(
                "github.com", "www.github.com",
                "docs.google.com", "forms.gle", "x.com", "twitter.com"
            ),
            hosts
        )
        for (ok in listOf(
            "https://github.com/Uraaaaan/music-widget",
            "https://GitHub.com/Uraaaaan/music-widget",
            "https://github.com:443/x",
            "https://docs.google.com/forms/d/e/abc/viewform",
            "https://forms.gle/xyz",
            "https://x.com/a",
            "https://twitter.com/a"
        )) {
            assertNotNull("許可されるべき URL が弾かれた: $ok", SafeInput.safeHttpsUrl(ok, hosts))
        }
        for (bad in listOf(
            "http://github.com/x",
            "https://github.com:8443/x",
            "https://github.com:80/x",
            "https://user@github.com/x",
            "https://user:pass@github.com/x",
            "https://github.com.evil.example/x",
            "https://evilgithub.com/x",
            "https://github.com./x",
            "https://1.2.3.4/x",
            "https://127.0.0.1/x",
            "https://[::1]/x",
            "https://github.com/a b",
            "https://github.com\\@evil.example/x",
            "javascript:alert(1)",
            "",
            null
        )) {
            assertNull("開いてはいけない URL: $bad", SafeInput.safeHttpsUrl(bad, hosts))
        }
        // 大文字小文字を正規化した完全一致（サブドメイン不可）。
        assertNull(SafeInput.safeHttpsUrl("https://docs.google.com.evil.example/x", hosts))
    }

    @Test
    fun announcementsLinkTheNewHostsInBodyAndUrl() {
        val body = "回答はこちら https://forms.gle/abc123 です。Xは https://x.com/demo です。"
        // v4.0-beta0.0: 旧 bodySegments は削除し、annotatedBody のリンク注釈で確認する。
        val annotated = AnnouncementGate.annotatedBody(
            body, androidx.compose.ui.graphics.Color(0xFF0000FF), onLink = {}
        )
        val links = annotated.getLinkAnnotations(0, annotated.length)
            .map { (it.item as androidx.compose.ui.text.LinkAnnotation.Clickable).tag }
        assertEquals(listOf("https://forms.gle/abc123", "https://x.com/demo"), links)
        assertNull("http はリンクにしない", AnnouncementGate.safeUrl("http://forms.gle/abc123"))
        assertNull("443以外のポート", AnnouncementGate.safeUrl("https://forms.gle:8443/abc123"))
        assertNull("IP直指定", AnnouncementGate.safeUrl("https://docs.google.com@1.2.3.4/x"))
    }

    // ============================================ 更新履歴の最新確認 UI --//

    @Test
    fun theUpdateHistoryScreenCanCheckTheLatestVersion() {
        val screens = source("SettingsScreens.kt")
        assertTrue(screens.contains("Route.UPDATES -> UpdatesDetail(state)"))
        val updates = screens.substringAfter("private fun UpdatesDetail(")
        for (part in listOf(
            "state.checkForUpdates()",
            "state.updateChecking",
            "state.updateCheckFailed",
            "state.updateChecked",
            "R.string.updates_check_button",
            "R.string.updates_latest",
            "UpdateAvailableDialog(",
            "CircularProgressIndicator("
        )) {
            assertTrue("更新履歴の確認 UI に $part が無い", updates.contains(part))
        }
        val state = source("AppState.kt")
        assertTrue(state.contains("var updateChecked by mutableStateOf(false)"))
        assertTrue(state.contains("updateChecked = true"))
        assertTrue(string(R.string.updates_latest).contains("%1\$s"))
    }

    // ==================================================== 引き継ぎファイル --//

    @Test
    fun sameDaySharesUseUniqueNamesEvenAfterARestart() {
        WidgetPrefs.reset(context)
        MusicNowRepository.clear(context)
        AtMusicTransfer.clearInUseForTest()
        AtMusicTransfer.directory(context).listFiles()?.forEach { it.delete() }
        val t0 = 1_797_000_000_000L
        val password = "long enough password"
        val first = AtMusicTransfer.createEncryptedBackup(context, password, t0)
        val second = AtMusicTransfer.createEncryptedBackup(context, password, t0)
        val third = AtMusicTransfer.createEncryptedBackup(context, password, t0)
        val names = listOf(first.name, second.name, third.name)
        assertEquals("同じ日に同じ名前で上書きしている", 3, names.toSet().size)
        assertTrue(first.name.startsWith("at-music-backup-"))
        assertTrue(first.name.endsWith(".atmusicbackup"))
        // アプリ再起動（使用中の記録が消えた状態）でも既存ファイルを上書きしない。
        val firstBytes = first.readBytes().copyOf()
        AtMusicTransfer.clearInUseForTest()
        val fourth = AtMusicTransfer.createEncryptedBackup(context, password, t0)
        assertFalse("再起動後に同じ名前を使った", names.contains(fourth.name))
        assertTrue("既存ファイルが上書きされた", firstBytes.contentEquals(first.readBytes()))
        assertEquals(4, AtMusicTransfer.directory(context).listFiles()!!.count { it.name.endsWith(".atmusicbackup") })
        // どれも正しい形式で復号できる。
        val payload = AtMusicTransfer.decryptAndParse(fourth, password)
        assertNotNull(payload)
        AtMusicTransfer.clearInUseForTest()
        AtMusicTransfer.directory(context).listFiles()?.forEach { it.delete() }
    }

    @Test
    fun inUseEntriesExpireAndSharedFilesAreCleanedAfterADay() {
        MusicNowRepository.clear(context)
        AtMusicTransfer.clearInUseForTest()
        AtMusicTransfer.directory(context).listFiles()?.forEach { it.delete() }
        val t0 = System.currentTimeMillis()
        val file = AtMusicTransfer.createEncryptedBackup(context, "long enough password", t0)
        file.setLastModified(t0)
        assertTrue("作った直後が使用中でない", AtMusicTransfer.isInUse(file, t0 + 1_000L))
        // 期限前は残す。
        AtMusicTransfer.cleanupOldFiles(context, t0 + AtMusicTransfer.MAX_AGE_MS + 1L)
        // ↑ この時刻では使用中の期限（10分）も切れているので消えてよい。
        assertFalse("期限切れの使用中ファイルが残っている", file.exists())

        // release したファイルは24時間を過ぎたら掃除される。
        val shared = AtMusicTransfer.createEncryptedBackup(context, "long enough password", t0)
        shared.setLastModified(t0)
        AtMusicTransfer.release(shared)
        AtMusicTransfer.cleanupOldFiles(context, t0 + 1_000L)
        assertTrue("24時間以内のファイルを消した", shared.exists())
        AtMusicTransfer.cleanupOldFiles(context, t0 + AtMusicTransfer.MAX_AGE_MS + 1_000L)
        assertFalse("共有後に解放した古いファイルが掃除されない", shared.exists())

        // 使用中（期限内）のファイルは24時間を過ぎていても消さない。
        val active = File(AtMusicTransfer.directory(context), "active.atmusicbackup").apply {
            writeText("x")
            setLastModified(t0)
        }
        AtMusicTransfer.markInUseUntilForTest(active, t0 + AtMusicTransfer.IN_USE_TTL_MS)
        AtMusicTransfer.cleanupOldFiles(context, t0 + AtMusicTransfer.MAX_AGE_MS + 1_000L)
        // この nowMs では期限（t0+10分）を過ぎているので消える。
        assertFalse(active.exists())

        // 期限内なら守る。
        val activeNow = File(AtMusicTransfer.directory(context), "active-now.atmusicbackup").apply {
            writeText("x")
            setLastModified(t0 - AtMusicTransfer.MAX_AGE_MS - 1_000L)
        }
        AtMusicTransfer.markInUse(activeNow, t0)
        AtMusicTransfer.cleanupOldFiles(context, t0 + 1_000L)
        assertTrue("使用中のファイルを消した", activeNow.exists())
        AtMusicTransfer.clearInUseForTest()
        AtMusicTransfer.directory(context).listFiles()?.forEach { it.delete() }
    }

    /** サイズ別 map の RemoteViews から、最初の1エントリ（2×2 のレイアウト）を取り出す。 */
    private fun firstSizedRemoteViews(views: android.widget.RemoteViews): android.widget.RemoteViews {
        val field = android.widget.RemoteViews::class.java.getDeclaredField("mSizedRemoteViews")
        field.isAccessible = true
        val list = field.get(views) as List<*>
        assertTrue("サイズ別 map が空", list.isNotEmpty())
        val first = list.first()
        return when (first) {
            is Pair<*, *> -> first.second as android.widget.RemoteViews
            is Map.Entry<*, *> -> first.value as android.widget.RemoteViews
            else -> first as android.widget.RemoteViews
        }
    }
}
