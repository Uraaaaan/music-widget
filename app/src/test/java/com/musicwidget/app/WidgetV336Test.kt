package com.musicwidget.app

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import java.io.File
import java.security.KeyPair
import java.security.PrivateKey
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * v3.3.6 の回帰テスト。
 *
 *  - at Music: 曲の長さの60%（曲長不明・0以下は60秒）で1回カウント
 *  - 強制アップデートの下限 [from: X]（X以上・不正値は強制しない）
 *  - お知らせの showEveryLaunch（起動ごとに毎回・既存仕様と後方互換）
 *  - One UI 2×2 下部グラデ「自動」の反転
 *  - APK 直リンク（UpdateInfo.apkUrl・保存・ダイアログ/通知のフォールバック）
 *  - CrashActivity「エラーをコピーして問い合わせを開く」
 *  - 開発者オプション（隠し・SHA-256 ハッシュ照合・メモリ上の診断ログ）
 *  - 楽天ミュージックの標準対応と外部設定との重複排除
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WidgetV336Test {

    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val app: Application get() = RuntimeEnvironment.getApplication()

    private lateinit var keys: KeyPair
    private lateinit var otherKeys: KeyPair
    private val now = System.currentTimeMillis()

    @Before
    fun setUp() {
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        WidgetPrefs.reset(context)
        NowPlaying.reset()
        AppTheme.reset(context)
        UpdateState.clear(context)
        WidgetTransition.resetForTest()
        WidgetUpdater.clearProgressSentStateForTest()
        AnnouncementGate.resetSessionForTest()
        DiagnosticLog.resetForTest()
        CrashStore.delete(context)
        RemoteConfigManager.fileOps = RemoteConfigManager.RealFileOps
        RemoteConfigManager.clear(context)
        keys = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        otherKeys = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        DeveloperOptions.resetForTest()
        WidgetUpdater.resetDiagForTest()
        RemoteConfigManager.verificationKeys = listOf(keys.public)
        shadowOf(app).clearNextStartedActivities()
    }

    @After
    fun tearDown() {
        RemoteConfigManager.fileOps = RemoteConfigManager.RealFileOps
        RemoteConfigManager.verificationKeys = null
        DeveloperOptions.resetForTest()
        WidgetUpdater.resetDiagForTest()
        RemoteConfigManager.clear(context)
        WidgetPrefs.reset(context)
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        NowPlaying.reset()
        AppTheme.reset(context)
        UpdateState.clear(context)
        WidgetTransition.resetForTest()
        WidgetUpdater.clearProgressSentStateForTest()
        AnnouncementGate.resetSessionForTest()
        DiagnosticLog.resetForTest()
        CrashStore.delete(context)
        shadowOf(app).clearNextStartedActivities()
    }

    private fun source(name: String): String =
        File("src/main/java/com/musicwidget/app/$name").readText()

    private fun solid(size: Int, color: Int): Bitmap =
        Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    private fun findButton(view: View, label: String): Button? {
        if (view is Button && view.text?.toString() == label) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findButton(view.getChildAt(i), label)?.let { return it }
            }
        }
        return null
    }

    private fun saveSignedConfig(json: String) {
        val raw = json.toByteArray(Charsets.UTF_8)
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(keys.private)
        signer.update(raw)
        val signature = Base64.getEncoder().encodeToString(signer.sign())
        assertTrue("設定を保存できない", RemoteConfigManager.saveAtomically(context, raw, signature))
    }

    // ============================== 1. at Music 60% 判定 ====================== //

    @Test
    fun playThresholdIsSixtyPercentWithSixtySecondFallback() {
        assertEquals("曲長不明は60秒", 60L, MusicNowRepository.playThresholdSeconds(0L))
        assertEquals("曲長が負なら60秒", 60L, MusicNowRepository.playThresholdSeconds(-1L))
        assertEquals("1秒の曲は最低1秒", 1L, MusicNowRepository.playThresholdSeconds(1_000L))
        assertEquals("2秒の曲は切り捨てで1秒", 1L, MusicNowRepository.playThresholdSeconds(2_000L))
        assertEquals("30秒の曲は18秒", 18L, MusicNowRepository.playThresholdSeconds(30_000L))
        assertEquals("99.999秒は切り捨てで59秒", 59L, MusicNowRepository.playThresholdSeconds(99_999L))
        assertEquals("100秒の曲は60秒ちょうど", 60L, MusicNowRepository.playThresholdSeconds(100_000L))
        assertEquals("4分の曲は144秒", 144L, MusicNowRepository.playThresholdSeconds(240_000L))
        val note = context.getString(R.string.music_now_play_count_note)
        assertTrue("案内文が60%になっていない: $note", note.contains("60%"))
        assertFalse("古い15秒の案内が残っている", note.contains("15秒"))
    }

    @Test
    fun sixtyPercentCountsExactlyAtTheBoundaryAndNotBefore() {
        val base = 1_800_000_000_000L
        val duration = 100_000L // しきい値 60 秒
        MusicNowRepository.observe(
            context, "境目の曲A", "歌手A", duration, true, 0L,
            nowMs = base, elapsedMs = 0L
        )
        // 59 秒ではまだ数えない。
        MusicNowRepository.observe(
            context, "境目の曲A", "歌手A", duration, true, 59_000L,
            nowMs = base + 59_000L, elapsedMs = 59_000L
        )
        assertEquals(
            "59%で数えている",
            0,
            MusicNowRepository.snapshot(
                context, MusicNowRepository.Period.Month(MusicNowRepository.monthKey(base))
            ).totalPlays
        )
        // 60 秒ちょうどで 1 回。
        MusicNowRepository.observe(
            context, "境目の曲A", "歌手A", duration, true, 60_000L,
            nowMs = base + 60_000L, elapsedMs = 60_000L
        )
        assertEquals(
            "60%ちょうどで数えていない",
            1,
            MusicNowRepository.snapshot(
                context, MusicNowRepository.Period.Month(MusicNowRepository.monthKey(base))
            ).totalPlays
        )
        // 同じセッションでさらに聴いても 2 回にはしない。
        MusicNowRepository.observe(
            context, "境目の曲A", "歌手A", duration, true, 95_000L,
            nowMs = base + 95_000L, elapsedMs = 95_000L
        )
        assertEquals(
            "同じセッションで二重に数えている",
            1,
            MusicNowRepository.snapshot(
                context, MusicNowRepository.Period.Month(MusicNowRepository.monthKey(base))
            ).totalPlays
        )
    }

    @Test
    fun unknownDurationUsesTheSixtySecondFallback() {
        val base = 1_800_100_000_000L
        MusicNowRepository.observe(
            context, "曲長なしの曲", "歌手B", 0L, true, 0L,
            nowMs = base, elapsedMs = 0L
        )
        MusicNowRepository.observe(
            context, "曲長なしの曲", "歌手B", 0L, true, 59_000L,
            nowMs = base + 59_000L, elapsedMs = 59_000L
        )
        assertEquals(
            "59秒で数えている",
            0,
            MusicNowRepository.snapshot(
                context, MusicNowRepository.Period.Month(MusicNowRepository.monthKey(base))
            ).totalPlays
        )
        MusicNowRepository.observe(
            context, "曲長なしの曲", "歌手B", 0L, true, 60_000L,
            nowMs = base + 60_000L, elapsedMs = 60_000L
        )
        assertEquals(
            "60秒で数えていない",
            1,
            MusicNowRepository.snapshot(
                context, MusicNowRepository.Period.Month(MusicNowRepository.monthKey(base))
            ).totalPlays
        )
        assertTrue(
            "診断ログにカウントが残っていない",
            DiagnosticLog.lines().any { it.contains("[atMusic]") && it.contains("counted") }
        )
        assertFalse(
            "診断ログに曲名が入っている",
            DiagnosticLog.text().contains("曲長なしの曲")
        )
    }

    // ============================== 2. [from: X] ============================ //

    @Test
    fun fromTagForcesVersionsAtOrAboveXOnly() {
        val body = "[from: 3.3.3]"
        assertFalse("3.3.2 が対象になっている", UpdateChecker.forceRequired(body, "3.3.2"))
        assertTrue("3.3.3 が対象になっていない", UpdateChecker.forceRequired(body, "3.3.3"))
        assertTrue("3.3.4 が対象になっていない", UpdateChecker.forceRequired(body, "3.3.4"))
        assertTrue("3.3.5 が対象になっていない", UpdateChecker.forceRequired(body, "3.3.5"))
        // v 付き・プレリリース付きも読める。
        assertTrue(UpdateChecker.forceRequired("[from: v3.3.3]", "3.3.4"))
        assertFalse(UpdateChecker.forceRequired("[from: 3.3.4]", "3.3.4-beta1"))
        // 不正な値では強制しない（!isNewer だけだと全員が対象になるため）。
        assertFalse(UpdateChecker.forceRequired("[from: 3.x.3]", "3.3.3"))
        assertFalse(UpdateChecker.forceRequired("[from: bogus]", "3.3.4"))
        assertFalse(UpdateChecker.forceRequired("[from: ]", "3.3.4"))
        // 既存タグとの互換。
        assertTrue(UpdateChecker.forceRequired("[min: 3.2]", "3.1.9"))
        assertFalse(UpdateChecker.forceRequired("[min: 3.2]", "3.2"))
        assertTrue(UpdateChecker.forceRequired("[必須]", "3.3.5"))
        assertFalse(UpdateChecker.forceRequired("## 通常のリリースノート", "3.3.5"))
        // [min:] と [from:] の併用は OR。
        val both = "[min: 3.2] [from: 3.3.3]"
        assertTrue("min の範囲が対象でない", UpdateChecker.forceRequired(both, "3.1.4"))
        assertFalse("どちらにも当てはまらない版が対象", UpdateChecker.forceRequired(both, "3.2.1"))
        assertTrue("from の範囲が対象でない", UpdateChecker.forceRequired(both, "3.3.3"))
        assertEquals("3.3.3", UpdateChecker.fromVersion(both))
        assertNull(UpdateChecker.fromVersion("[min: 3.2]"))
    }

    @Test
    fun controlTagsCoverFromAndAreHiddenFromTheShownText() {
        val raw = "## 更新\n- 大事な修正\n[from: 3.3.3]\n[必須]"
        // 本文を前半だけに切っても、制御タグは元の本文から拾って残す。
        val kept = UpdateChecker.keepControlTags(raw.take(8), raw)
        assertTrue("from タグが残っていない", kept.contains("[from: 3.3.3]"))
        assertTrue("必須タグが残っていない", kept.contains("[必須]"))
        val cleaned = UpdateChecker.withoutControlTags(raw)
        assertFalse("from タグが表示文に残っている", cleaned.contains("[from:"))
        assertFalse("必須タグが表示文に残っている", cleaned.contains("[必須]"))
        assertTrue(cleaned.contains("大事な修正"))
        val summary = UpdateChecker.summary(raw)
        assertFalse(summary.contains("[from:"))
    }

    @Test
    fun forcedUpdateStateUsesFromTagAndNeverForcesTheLatestItself() {
        val json = """
            {
              "tag_name": "v9.0.0",
              "html_url": "https://github.com/Uraaaaan/music-widget/releases/tag/v9.0.0",
              "body": "## 更新\n[from: 3.3.3]"
            }
        """.trimIndent()
        val result = UpdateChecker.parseResult(json, "3.3.2")
        assertNotNull("テスト用の更新を作れない", result.info)
        UpdateState.save(context, result, 1_000L)
        assertNull("[from:] 未満が強制されている", UpdateState.forced(context, "3.3.2"))
        assertNotNull("[from:] 以上が強制されていない", UpdateState.forced(context, "3.3.3"))
        assertNotNull("[from:] 以上（新しい版）が強制されていない", UpdateState.forced(context, "3.3.9"))
        assertNull("最新版自身が強制されている", UpdateState.forced(context, "9.0.0"))
    }

    // ============================== 3. showEveryLaunch ======================= //

    @Test
    fun showEveryLaunchIsValidatedStrictlyAndDefaultsToFalse() {
        fun validate(extra: String): RemoteConfigValidator.Result =
            RemoteConfigValidator.validate(config(announcement = extra), now)

        val missing = validate("""{"id":"a","title":"t","body":"b"}""")
        assertTrue(missing is RemoteConfigValidator.Result.Ok)
        assertFalse((missing as RemoteConfigValidator.Result.Ok).config.announcement!!.showEveryLaunch)

        val explicitNull = validate("""{"id":"a","title":"t","body":"b","showEveryLaunch":null}""")
        assertTrue(explicitNull is RemoteConfigValidator.Result.Ok)
        assertFalse((explicitNull as RemoteConfigValidator.Result.Ok).config.announcement!!.showEveryLaunch)

        val on = validate("""{"id":"a","title":"t","body":"b","showEveryLaunch":true}""")
        assertTrue(on is RemoteConfigValidator.Result.Ok)
        assertTrue((on as RemoteConfigValidator.Result.Ok).config.announcement!!.showEveryLaunch)

        val off = validate("""{"id":"a","title":"t","body":"b","showEveryLaunch":false}""")
        assertTrue(off is RemoteConfigValidator.Result.Ok)
        assertFalse((off as RemoteConfigValidator.Result.Ok).config.announcement!!.showEveryLaunch)

        // 型違いは設定全体を拒否する。
        assertTrue(validate("""{"id":"a","title":"t","body":"b","showEveryLaunch":"true"}""")
            is RemoteConfigValidator.Result.Error)
        assertTrue(validate("""{"id":"a","title":"t","body":"b","showEveryLaunch":1}""")
            is RemoteConfigValidator.Result.Error)
    }

    @Test
    fun showEveryLaunchAnnouncementShowsAgainEachLaunchEvenIfSeen() {
        saveSignedConfig(
            config(
                announcement = """
                    {
                      "id": "every-launch",
                      "title": "毎回のお知らせ",
                      "body": "本文です。",
                      "expiresAt": ${now + 86_400_000L},
                      "showEveryLaunch": true
                    }
                """.trimIndent()
            )
        )
        // 過去に「閉じる」で永続既読になっていても表示される。
        WidgetPrefs.markAnnouncementSeen(context, "every-launch")
        assertTrue(WidgetPrefs.hasSeenAnnouncement(context, "every-launch"))
        assertEquals("every-launch", AnnouncementGate.pending(context)?.id)

        // 同じ起動中に閉じたら、自動取得後の再読み込みでは出さない。
        AnnouncementGate.markDismissedInSession("every-launch")
        assertNull("同じ起動中に再表示されている", AnnouncementGate.pending(context))
        // 永続既読には記録しない（次の起動でも出る）。
        assertTrue(
            "永続既読から消している訳ではない",
            WidgetPrefs.hasSeenAnnouncement(context, "every-launch")
        )
        // アプリを起動し直す（プロセスの記録が消える）とまた出る。
        AnnouncementGate.resetSessionForTest()
        assertEquals("次の起動で出ない", "every-launch", AnnouncementGate.pending(context)?.id)

        // プライバシーポリシー 2-4 節にも起動ごとの表示の挙動を書いてある。
        val policy = PrivacyPolicy.body(context)
        assertTrue("ポリシーに起動ごとの表示の説明が無い", policy.contains("起動ごとの表示が指定されたお知らせ"))
        assertTrue("ポリシーに既読IDへ保存しない旨が無い", policy.contains("既読IDとして保存せず"))
    }

    @Test
    fun normalAnnouncementStillUsesThePersistentSeenList() {
        saveSignedConfig(
            config(
                announcement = """
                    {
                      "id": "normal-notice",
                      "title": "通常のお知らせ",
                      "body": "本文です。",
                      "expiresAt": ${now + 86_400_000L}
                    }
                """.trimIndent()
            )
        )
        assertEquals("normal-notice", AnnouncementGate.pending(context)?.id)
        WidgetPrefs.markAnnouncementSeen(context, "normal-notice")
        assertNull("従来の既読スキップが効いていない", AnnouncementGate.pending(context))
        AnnouncementGate.resetSessionForTest()
        assertNull("起動し直しても既読が効いていない", AnnouncementGate.pending(context))
    }

    @Test
    fun dismissAnnouncementBranchesOnShowEveryLaunch() {
        val state = source("AppState.kt")
        val dismiss = state.substringAfter("fun dismissAnnouncement()")
            .substringBefore("fun openAnnouncement()")
        assertTrue(dismiss.contains("it.showEveryLaunch"))
        assertTrue(dismiss.contains("AnnouncementGate.markDismissedInSession(it.id)"))
        assertTrue(dismiss.contains("WidgetPrefs.markAnnouncementSeen(activity, it.id)"))
    }

    // ============================== 4. 下部グラデ「自動」反転 ================= //

    @Test
    fun autoGradientIsFlippedBrightToBlackAndDarkToWhite() {
        WidgetPrefs.setStockGradient(context, WidgetPrefs.STOCK_GRADIENT_AUTO)
        WidgetPrefs.setTextInk(context, WidgetPrefs.INK_AUTO)

        // 明るい（白い）ジャケ写 → 黒い幕。
        val bright = WidgetUpdater.stockVeil(context, solid(32, Color.rgb(240, 240, 240)))
        assertEquals("明るいジャケ写なのに黒幕でない", 0x000000, bright.tint)
        assertEquals(WidgetPrefs.STOCK_GRADIENT_AUTO, bright.mode)
        assertTrue("黒幕なのにぼかしを敷いていない", bright.veilArt)

        // 暗い（黒い）ジャケ写 → 白い幕。
        val dark = WidgetUpdater.stockVeil(context, solid(32, Color.rgb(18, 18, 18)))
        assertEquals("暗いジャケ写なのに白幕でない", 0xFFFFFF, dark.tint)
        assertEquals(WidgetPrefs.STOCK_GRADIENT_AUTO, dark.mode)
        assertFalse("白幕なのにぼかしを敷いている", dark.veilArt)

        // 文字色固定（forcedInk）は幕の選択に使わない（従来どおり、最終的な文字色だけ上書き）。
        WidgetPrefs.setTextInk(context, WidgetPrefs.INK_WHITE)
        val brightForcedWhite = WidgetUpdater.stockVeil(context, solid(32, Color.rgb(240, 240, 240)))
        assertEquals("forcedInk で幕の色が変わっている", 0x000000, brightForcedWhite.tint)
        assertEquals(TintInk.WHITE, brightForcedWhite.ink)
        assertTrue(brightForcedWhite.dark)

        WidgetPrefs.setTextInk(context, WidgetPrefs.INK_BLACK)
        val darkForcedBlack = WidgetUpdater.stockVeil(context, solid(32, Color.rgb(18, 18, 18)))
        assertEquals("forcedInk で幕の色が変わっている", 0xFFFFFF, darkForcedBlack.tint)
        assertEquals(WidgetUpdater.STOCK_INK_DARK, darkForcedBlack.ink)
        assertFalse(darkForcedBlack.dark)
    }

    // ============================== 5. APK 直リンク =========================== //

    @Test
    fun releaseJsonPicksTheApkAssetUrlSafely() {
        val base = "https://github.com/Uraaaaan/music-widget/releases/download/v9.0.0"
        val withApk = """
            {
              "tag_name": "v9.0.0",
              "html_url": "https://github.com/Uraaaaan/music-widget/releases/tag/v9.0.0",
              "assets": [
                {"name": "notes.txt", "browser_download_url": "$base/notes.txt"},
                {"name": "music-widget-v9.0.0.apk", "browser_download_url": "$base/music-widget-v9.0.0.apk"}
              ]
            }
        """.trimIndent()
        val info = UpdateChecker.parse(withApk, "3.3.6")
        assertNotNull(info)
        assertEquals("$base/music-widget-v9.0.0.apk", info!!.apkUrl)

        // .apk が無ければ null（htmlUrl へフォールバックする）。
        val none = UpdateChecker.parse(
            """{"tag_name":"v9.0.0","html_url":"https://github.com/Uraaaaan/music-widget/releases/tag/v9.0.0","assets":[]}""",
            "3.3.6"
        )
        assertNull(none!!.apkUrl)

        // GitHub 以外のホストは採用しない。
        val evil = UpdateChecker.parse(
            """{"tag_name":"v9.0.0","assets":[{"name":"x.apk","browser_download_url":"https://evil.example.com/x.apk"}]}""",
            "3.3.6"
        )
        assertNull(evil!!.apkUrl)

        // http や別ドメインの .apk は読み飛ばし、次の有効な .apk を選ぶ。
        val mixed = UpdateChecker.parse(
            """
            {"tag_name":"v9.0.0","assets":[
              {"name":"http.apk","browser_download_url":"http://github.com/Uraaaaan/music-widget/releases/download/v9.0.0/bad.apk"},
              {"name":"other.apk","browser_download_url":"https://evil.example.com/other.apk"},
              {"name":"ok.apk","browser_download_url":"$base/ok.apk"}
            ]}
            """.trimIndent(),
            "3.3.6"
        )
        assertEquals("$base/ok.apk", mixed!!.apkUrl)

        // 複数あっていずれにも release が無ければ先頭の有効な .apk。
        val first = UpdateChecker.parse(
            """
            {"tag_name":"v9.0.0","assets":[
              {"name":"a.apk","browser_download_url":"$base/a.apk"},
              {"name":"b.apk","browser_download_url":"$base/b.apk"}
            ]}
            """.trimIndent(),
            "3.3.6"
        )
        assertEquals("$base/a.apk", first!!.apkUrl)

        // 複数あるときは名前に release を含むものを優先。
        val multi = UpdateChecker.parse(
            """
            {"tag_name":"v9.0.0","assets":[
              {"name":"debug.apk","browser_download_url":"$base/debug.apk"},
              {"name":"music-widget-release.apk","browser_download_url":"$base/music-widget-release.apk"}
            ]}
            """.trimIndent(),
            "3.3.6"
        )
        assertTrue(multi!!.apkUrl!!.endsWith("music-widget-release.apk"))

        // ベータ版チャネルの一覧からも apkUrl が取れる。
        val list = UpdateChecker.checkFromList(
            """[{"tag_name":"v9.0.0","assets":[{"name":"a.apk","browser_download_url":"$base/a.apk"}]}]""",
            "3.3.6"
        )
        assertTrue(list.info!!.apkUrl!!.endsWith("a.apk"))
    }

    @Test
    fun updateStatePersistsAndClearsApkUrlWithLegacyFallback() {
        val apk = "https://github.com/Uraaaaan/music-widget/releases/download/v9.0.0/music-widget-v9.0.0.apk"
        val info = UpdateInfo(
            tagName = "v9.0.0",
            versionName = "9.0.0",
            body = "note",
            htmlUrl = "https://github.com/Uraaaaan/music-widget/releases/tag/v9.0.0",
            apkUrl = apk
        )
        UpdateState.save(context, UpdateCheckResult(info, false), 1_000L)
        assertEquals(apk, UpdateState.pending(context, "3.3.6")!!.apkUrl)

        // 旧保存値（apkUrl なし）は null で読み、htmlUrl へフォールバックする。
        UpdateState.save(context, UpdateCheckResult(info.copy(apkUrl = null), false), 2_000L)
        val legacy = UpdateState.pending(context, "3.3.6")!!
        assertNull(legacy.apkUrl)
        assertEquals(info.htmlUrl, legacy.htmlUrl)

        // 壊れた URL は採用しない。
        context.getSharedPreferences("update_state", Context.MODE_PRIVATE).edit()
            .putString("latest_apk_url", "http://evil.example.com/x.apk").apply()
        assertNull(UpdateState.pending(context, "3.3.6")!!.apkUrl)

        // 最新版になったら保存も消す。
        UpdateState.save(context, UpdateCheckResult(info, false), 3_000L)
        UpdateState.save(context, UpdateCheckResult.UP_TO_DATE, 4_000L)
        assertNull(UpdateState.latest(context))
        assertNull(
            context.getSharedPreferences("update_state", Context.MODE_PRIVATE)
                .getString("latest_apk_url", null)
        )
    }

    @Test
    fun dialogsAndNotifierPreferTheApkDirectLink() {
        val notice = source("UpdateNotice.kt")
        assertTrue("更新ダイアログが直リンクを使っていない", notice.contains("update.apkUrl ?: update.htmlUrl"))
        assertTrue("強制アップデートが直リンクを使っていない", notice.contains("forced.apkUrl ?: forced.htmlUrl"))
        assertTrue("直リンク時のボタン文言が無い", notice.contains("R.string.update_open_apk"))
        val notifier = source("UpdateNotifier.kt")
        assertTrue("通知のタップ先が直リンクを使っていない", notifier.contains("info.apkUrl ?: info.htmlUrl"))
        // v4.0-beta1.0: 多言語化に伴い、このテストの qualifiers（英語）では英語の訳も返る。
        val openApk = context.getString(R.string.update_open_apk)
        assertTrue(openApk == "APK をダウンロード" || openApk == "Download APK")
        val manifest = File("src/main/AndroidManifest.xml").let { if (it.isFile) it else File("app/src/main/AndroidManifest.xml") }.readText()
        assertFalse(
            "インストール権限を追加している",
            manifest.contains("android.permission.REQUEST_INSTALL_PACKAGES")
        )
    }

    // ============================== 6. CrashActivity ======================== //

    @Test
    fun crashActivityCopiesThenOpensTheSupportForm() {
        val src = source("CrashActivity.kt")
        assertTrue(src.contains("エラーをコピーして問い合わせを開く"))
        assertTrue(src.contains("SupportForm.open(this)"))
        assertFalse("Compose を使っている", src.contains("androidx.compose"))
        assertFalse("直接共有の経路がある", src.contains("ACTION_SEND"))

        val intent = Intent(context, CrashActivity::class.java)
            .putExtra(CrashActivity.EXTRA_TEXT, "java.lang.RuntimeException: test crash")
        val controller = Robolectric.buildActivity(CrashActivity::class.java, intent).setup()
        val activity = controller.get()
        val button = findButton(activity.window.decorView, "エラーをコピーして問い合わせを開く")
        assertNotNull("問い合わせボタンが見つからない", button)
        button!!.performClick()

        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val copied = clipboard.primaryClip?.getItemAt(0)?.text?.toString() ?: ""
        assertTrue("エラー全文がコピーされていない: $copied", copied.contains("RuntimeException: test crash"))

        val started = shadowOf(activity).nextStartedActivity
        assertNotNull("問い合わせフォームが開かれていない", started)
        assertTrue(
            "お問い合わせフォームの URL でない: ${started!!.dataString}",
            started.dataString!!.startsWith(SupportForm.FORM_URL)
        )
        assertTrue(started.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        controller.destroy()
    }

    // ============================== 7. 開発者オプション（公開鍵認証） ========== //

    private fun signChallenge(
        challengeText: String,
        privateKey: PrivateKey = keys.private
    ): String {
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(privateKey)
        signer.update(challengeText.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(signer.sign())
    }

    @Test
    fun publicKeyAuthEmbedsOnlyPublicKeyAndHasNoPasscodeSecrets() {
        val src = source("DeveloperOptions.kt")
        assertTrue("埋め込み公開鍵が無い", src.contains("DEVOPT_PUBLIC_KEY"))
        assertTrue("SHA256withECDSA を使っていない", src.contains("SHA256withECDSA"))
        assertTrue("EC 鍵を使っていない", src.contains("\"EC\""))
        assertTrue("公開鍵が P-256 の EC 鍵として読めない", DeveloperOptions.embeddedKeyIsValid())
        // 開発者認証の公開鍵は外部設定の署名鍵とは別物。
        assertFalse(
            "外部設定と同じ公開鍵を使っている",
            DeveloperOptions.DEVOPT_PUBLIC_KEY == RemoteConfigSignatureVerifier.PRODUCTION_PUBLIC_KEY
        )
        // 4桁パスコード・ハッシュは完全に廃止（平文もハッシュも残さない）。
        assertFalse(src.contains("PIN_HASH"))
        assertFalse(src.contains("verifyPin"))
        assertFalse(src.contains("hashPin"))
        assertFalse(src.contains("devopt.v1:"))
        assertFalse(
            "4桁の数字リテラル（旧パスコードの平文）が残っている",
            Regex("\"\\d{4}\"").containsMatchIn(src)
        )
        // 秘密鍵はリポジトリにも APK にも入れない。
        assertFalse(src.contains("PRIVATE KEY"))
        assertEquals("72時間の有効期限が違う", 72L * 3600L * 1000L, DeveloperOptions.TTL_MS)
        assertEquals("72時間の有効期限が違う", 259_200_000L, DeveloperOptions.TTL_MS)
        assertTrue("公開鍵が X.509 SPKI の Base64 でない",
            DeveloperOptions.DEVOPT_PUBLIC_KEY.startsWith("MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE"))

        // チャレンジは mw-dev-v1.<32桁hex nonce>.<13桁の issuedAtMs>
        val issued = 1_700_000_000_000L
        val c = DeveloperOptions.createChallenge(issued)
        assertTrue("チャレンジ形式が違う: ${c.text}",
            Regex("^mw-dev-v1\\.[0-9a-f]{32}\\.1700000000000$").matches(c.text))
        assertEquals(32, c.nonce.length)
        assertEquals(c, DeveloperOptions.parseChallenge(c.text))
        assertNotEquals("毎回同じチャレンジになっている",
            DeveloperOptions.createChallenge(issued).text, c.text)
        assertNull(DeveloperOptions.parseChallenge("mw-dev-v1.xyz.123"))
        assertNull(DeveloperOptions.parseChallenge("mw-dev-v1." + "a".repeat(32) + ".abc"))
        assertNull(DeveloperOptions.parseChallenge("mw-dev-v2." + "a".repeat(32) + ".1700000000000"))

        // UI はチャレンジ表示・コピー・署名コード貼り付け・検証を使い、旧パスコード UI は無い。
        val settings = source("SettingsScreens.kt")
        assertTrue(settings.contains("DeveloperOptions.ensureChallenge()"))
        assertTrue(settings.contains("DeveloperOptions.verifyAndUnlock(token)"))
        assertTrue(settings.contains("R.string.developer_auth_copy_challenge"))
        assertTrue(settings.contains("R.string.developer_auth_token_label"))
        assertFalse("旧パスコード入力が残っている", settings.contains("PasswordVisualTransformation"))
        assertFalse("旧パスコード照合が残っている", settings.contains("verifyPin"))
        assertFalse("旧パスコードの文字列が残っている", settings.contains("developer_passcode_"))
    }

    @Test
    fun challengeSignatureVerifiesWithTestKeyAndExpiresAfter72Hours() {
        val issued = 1_800_000_000_000L
        val challenge = DeveloperOptions.createChallenge(issued)
        val token = signChallenge(challenge.text, keys.private)
        // 正しい署名は OK
        assertEquals(
            DeveloperOptions.VerifyResult.OK,
            DeveloperOptions.verifyToken(challenge.text, token, issued, keys.public)
        )
        // ちょうど72時間は有効、1ms 過ぎたら失効
        assertEquals(
            DeveloperOptions.VerifyResult.OK,
            DeveloperOptions.verifyToken(
                challenge.text, token, issued + DeveloperOptions.TTL_MS, keys.public
            )
        )
        assertEquals(
            DeveloperOptions.VerifyResult.EXPIRED,
            DeveloperOptions.verifyToken(
                challenge.text, token, issued + DeveloperOptions.TTL_MS + 1L, keys.public
            )
        )
        // 未来時刻（端末の時計ずれ）は5分まで許容、1ms 超は拒否
        assertEquals(
            DeveloperOptions.VerifyResult.OK,
            DeveloperOptions.verifyToken(
                challenge.text, token, issued - DeveloperOptions.CLOCK_SKEW_MS, keys.public
            )
        )
        assertEquals(
            DeveloperOptions.VerifyResult.NOT_YET_VALID,
            DeveloperOptions.verifyToken(
                challenge.text, token, issued - DeveloperOptions.CLOCK_SKEW_MS - 1L, keys.public
            )
        )
        // 別鍵・別チャレンジ・改ざんは拒否
        assertEquals(
            DeveloperOptions.VerifyResult.BAD_SIGNATURE,
            DeveloperOptions.verifyToken(challenge.text, signChallenge(challenge.text, otherKeys.private), issued, keys.public)
        )
        val otherChallenge = DeveloperOptions.createChallenge(issued)
        assertFalse(otherChallenge.text == challenge.text)
        // 別のチャレンジ（形は正しいが nonce が違う）に同じ署名コードは通らない
        assertEquals(
            DeveloperOptions.VerifyResult.BAD_SIGNATURE,
            DeveloperOptions.verifyToken(otherChallenge.text, token, issued, keys.public)
        )
        // チャレンジとして壊れている文字列は NO_CHALLENGE
        assertEquals(
            DeveloperOptions.VerifyResult.NO_CHALLENGE,
            DeveloperOptions.verifyToken(challenge.text + "x", token, issued, keys.public)
        )
        assertEquals(
            DeveloperOptions.VerifyResult.INVALID_TOKEN,
            DeveloperOptions.verifyToken(challenge.text, "!!!not-base64!!!", issued, keys.public)
        )
        assertNull(DeveloperOptions.decodeToken(""))
        assertNull(DeveloperOptions.decodeToken("A".repeat(DeveloperOptions.MAX_TOKEN_CHARS + 1)))
        // URL-safe / パディング無し・改行・空白入りでも受け付ける（チャットから貼り付けたとき用）
        val der = Base64.getDecoder().decode(token)
        val urlSafe = Base64.getUrlEncoder().withoutPadding().encodeToString(der)
        assertEquals(
            DeveloperOptions.VerifyResult.OK,
            DeveloperOptions.verifyToken(
                challenge.text,
                "  " + urlSafe.chunked(24).joinToString("\n") + "  ",
                issued,
                keys.public
            )
        )
    }

    @Test
    fun unlockConsumesChallengePreventsReplayAndExpiresAfter72Hours() {
        val issued = 1_800_000_000_000L
        // 埋め込み公開鍵は本番の秘密鍵でしか通らない（テスト用の鍵では通らない）。
        DeveloperOptions.resetForTest()
        val prodChallenge = DeveloperOptions.ensureChallenge(issued)
        assertEquals(
            "テスト用の鍵で本番の公開鍵検証が通ってしまう",
            DeveloperOptions.VerifyResult.BAD_SIGNATURE,
            DeveloperOptions.verifyAndUnlock(signChallenge(prodChallenge.text), issued + 1L)
        )
        assertFalse(DeveloperOptions.isUnlocked(issued + 2L))

        // ここからは検証用のテスト鍵に差し替えて状態遷移を確かめる。
        DeveloperOptions.resetForTest()
        DeveloperOptions.verificationKeyOverride = keys.public
        val first = DeveloperOptions.ensureChallenge(issued)
        val token = signChallenge(first.text)
        assertEquals(
            DeveloperOptions.VerifyResult.OK,
            DeveloperOptions.verifyAndUnlock(token, issued + 1_000L)
        )
        // 解除は発行時刻から72時間以内（ちょうどは有効・1ms 超は失効）
        assertTrue(DeveloperOptions.isUnlocked(issued + DeveloperOptions.TTL_MS))
        assertTrue(DeveloperOptions.usedNonceCountForTest() >= 1)
        // 1回成功したチャレンジは消費済み。同じ署名コードの使い回しは不可。
        assertEquals(
            DeveloperOptions.VerifyResult.NO_CHALLENGE,
            DeveloperOptions.verifyAndUnlock(token, issued + 2_000L)
        )
        assertFalse(DeveloperOptions.isUnlocked(issued + DeveloperOptions.TTL_MS + 1L))

        // 次のダイアログでは新しいチャレンジになり、古い署名コードは通らない。
        DeveloperOptions.resetForTest()
        DeveloperOptions.verificationKeyOverride = keys.public
        val c1 = DeveloperOptions.ensureChallenge(issued)
        assertEquals(
            DeveloperOptions.VerifyResult.OK,
            DeveloperOptions.verifyAndUnlock(signChallenge(c1.text), issued + 1L)
        )
        val c2 = DeveloperOptions.ensureChallenge(issued + 2L)
        assertNotEquals("同じチャレンジが再利用されている", c1.nonce, c2.nonce)
        assertTrue(DeveloperOptions.isUnlocked(issued + 2L))
        // 既に解除済みでも、別チャレンジへの古い署名コードは検証で弾かれる。
        assertEquals(
            DeveloperOptions.VerifyResult.BAD_SIGNATURE,
            DeveloperOptions.verifyAndUnlock(signChallenge(c1.text), issued + 3L)
        )

        // 72時間を過ぎたチャレンジ／署名コードは引き換えできない。
        DeveloperOptions.resetForTest()
        DeveloperOptions.verificationKeyOverride = keys.public
        val c3 = DeveloperOptions.ensureChallenge(issued)
        val t3 = signChallenge(c3.text)
        assertEquals(
            DeveloperOptions.VerifyResult.EXPIRED,
            DeveloperOptions.verifyAndUnlock(t3, issued + DeveloperOptions.TTL_MS + 1L)
        )
        assertFalse(DeveloperOptions.isUnlocked(issued + DeveloperOptions.TTL_MS + 2L))

        // 失敗が5回続くとチャレンジを作り直す。
        DeveloperOptions.resetForTest()
        DeveloperOptions.verificationKeyOverride = keys.public
        val c4 = DeveloperOptions.ensureChallenge(issued)
        repeat(4) {
            assertEquals(
                DeveloperOptions.VerifyResult.INVALID_TOKEN,
                DeveloperOptions.verifyAndUnlock("not-a-valid-token", issued + 1L)
            )
        }
        assertEquals(4, DeveloperOptions.failedAttemptsForTest())
        assertEquals(
            DeveloperOptions.VerifyResult.INVALID_TOKEN,
            DeveloperOptions.verifyAndUnlock("not-a-valid-token", issued + 1L)
        )
        val c5 = DeveloperOptions.ensureChallenge(issued + 2L)
        assertNotEquals("5回失敗後も同じチャレンジのまま", c4.nonce, c5.nonce)
        DeveloperOptions.resetForTest()
    }

    @Test
    fun tapCounterOpensAuthDialogAfterSevenTapsAndResetsAfterAGap() {
        assertEquals(7, DeveloperOptions.TAP_COUNT)
        var count = 0
        var last = 0L
        var now = 1_000L
        repeat(7) {
            count = DeveloperOptions.nextTapCount(count, last, now)
            last = now
            now += 100L
        }
        assertEquals(7, count)
        assertTrue(DeveloperOptions.isTapComplete(count))

        var short = 0
        var shortLast = 0L
        var shortNow = 5_000L
        repeat(6) {
            short = DeveloperOptions.nextTapCount(short, shortLast, shortNow)
            shortLast = shortNow
            shortNow += 100L
        }
        assertFalse("6回で開いてしまう", DeveloperOptions.isTapComplete(short))
        // 間が空くと1から数え直す。
        assertEquals(
            1,
            DeveloperOptions.nextTapCount(6, 10_000L, 10_000L + DeveloperOptions.TAP_RESET_MS + 1)
        )
        // ちょうど境界はまだ連打として扱う。
        assertEquals(
            7,
            DeveloperOptions.nextTapCount(6, 10_000L, 10_000L + DeveloperOptions.TAP_RESET_MS)
        )

        val settings = source("SettingsScreens.kt")
        val usage = settings.substringAfter("private fun UsageDetail(")
            .substringBefore("private fun DeveloperAuthDialog(")
        assertTrue("使用法画面が連打を数えていない", usage.contains("DeveloperOptions.nextTapCount"))
        assertTrue("使用法画面が解除判定していない", usage.contains("DeveloperOptions.isTapComplete"))
        assertTrue("開発者オプションへ遷移していない", usage.contains("state.open(Route.DEVELOPER)"))
        assertTrue("残りタップ数のトーストが無い", usage.contains("R.string.developer_tap_remaining"))
        assertTrue("認証ダイアログを開いていない", usage.contains("showAuth"))
        assertTrue("認証済みなら認証ダイアログを飛ばしていない", usage.contains("DeveloperOptions.isUnlocked(now)"))
        assertTrue("認証ダイアログの呼び出しが無い", usage.contains("DeveloperAuthDialog("))
        assertTrue(source("AppState.kt").contains("DEVELOPER(3)"))
        assertTrue(settings.contains("Route.DEVELOPER -> stringRes(R.string.developer_title)"))
        assertTrue(settings.contains("Route.DEVELOPER -> DeveloperDetail(state)"))
    }

    @Test
    fun diagnosticLogIsBoundedMemoryOnlyFreeOfTrackMetadataAndDetailed() {
        DiagnosticLog.clear()
        for (i in 0 until DiagnosticLog.MAX_ENTRIES + 20) DiagnosticLog.add("t", "line $i")
        val lines = DiagnosticLog.lines()
        assertEquals(DiagnosticLog.MAX_ENTRIES, lines.size)
        assertEquals("拡充後の上限が500件でない", 500, DiagnosticLog.MAX_ENTRIES)
        assertEquals(300, DiagnosticLog.MAX_LINE_CHARS)
        assertTrue("古い行から捨てていない", lines.first().contains("line 20"))
        assertTrue(lines.last().contains("line ${DiagnosticLog.MAX_ENTRIES + 19}"))
        assertTrue(lines.first().contains("[t]"))
        DiagnosticLog.clear()
        assertTrue(DiagnosticLog.lines().isEmpty())

        // 外部送信・保存の道具を持たない（メモリ上のリングバッファのみ）。
        val diag = source("DiagnosticLog.kt")
        assertFalse("通信の道具がある", diag.contains("HttpURLConnection") || diag.contains("java.net"))
        assertFalse("ファイルに保存している", diag.contains("File(") || diag.contains("SharedPreferences"))

        // Apple Music の通知 Action タイトルは既知の固定ラベルだけ記録し、未知の文字列は長さのみ。
        assertEquals("一時停止", DiagnosticLog.sanitizeActionTitle("一時停止"))
        assertEquals("Play", DiagnosticLog.sanitizeActionTitle("Play"))
        assertEquals("none", DiagnosticLog.sanitizeActionTitle(null))
        assertEquals("none", DiagnosticLog.sanitizeActionTitle("  "))
        assertEquals("other(len=5)", DiagnosticLog.sanitizeActionTitle("曲名っぽい")) // 5文字
        val unknownRaw = "秘密の曲名XYZ"
        assertFalse(
            "未知の Action タイトルがそのままログに出ている",
            DiagnosticLog.sanitizeActionTitle(unknownRaw).contains("秘密")
        )

        // ログの呼び出しに曲名・アーティスト名・アルバム名・歌詞・通知本文を渡していない。
        val nowSrc = source("MusicNow.kt")
        val nowCalls = Regex("DiagnosticLog\\.add\\(([^)]*)\\)", RegexOption.DOT_MATCHES_ALL)
            .findAll(nowSrc).map { it.value }.toList()
        assertTrue("at Music に診断ログの記録点が無い", nowCalls.isNotEmpty())
        for (call in nowCalls) {
            assertFalse("曲名をログに入れている: $call", call.contains("title") || call.contains("artist"))
        }
        val receiverSrc = source("MediaActionReceiver.kt")
        if (receiverSrc.substringAfter("fun sendAppleNotificationActionOrNull(").contains("DiagnosticLog.add")) {
            val appleBlock = receiverSrc.substringAfter("fun sendAppleNotificationActionOrNull(")
                .substringBefore("private fun sendToSession(")
            assertTrue("Apple Action のタイトルがサニタイズされていない",
                appleBlock.contains("DiagnosticLog.sanitizeActionTitle("))
            assertFalse("Apple Action の生タイトルをそのまま診断ログへ入れている",
                appleBlock.contains("title=\${chosen.title}"))
        }

        // 画面には端末・アプリ・外部設定・at Music の状態とログ操作がある。
        val settings = source("SettingsScreens.kt")
        val detail = settings.substringAfter("private fun DeveloperDetail(")
            .substringBefore("private fun DeveloperInfoCard(")
        assertTrue(detail.contains("RemoteConfigManager.state(context)"))
        assertTrue(detail.contains("MusicNowRepository.sessionSnapshot()"))
        assertTrue(detail.contains("DiagnosticLog.text()"))
        assertTrue(detail.contains("DiagnosticLog.clear()"))
        assertTrue(detail.contains("BuildConfig.VERSION_NAME"))
        assertTrue(detail.contains("Build.MODEL"))
        assertTrue(detail.contains("R.string.developer_log_copy"))
        assertTrue(detail.contains("R.string.developer_log_clear"))
        assertFalse("曲名を含む sessionKey を表示している", Regex("session\\.first").containsMatchIn(detail))

        // 詳細診断ログの記録点（各機能）。
        val listener = source("MusicNotificationListener.kt")
        assertTrue(listener.contains("DiagnosticLog.add("))
        assertTrue("リスナー接続の記録が無い", listener.contains("\"connected\""))
        assertTrue("セッション選択の記録が無い", listener.contains("controller select pkg="))
        assertTrue("MediaController 状態の記録が無い", listener.contains("controller state pkg="))
        assertTrue(receiverSrc.contains("DiagnosticLog.add("))
        assertTrue("Action の送信結果が無い", receiverSrc.contains("pendingIntent=true sent="))
        assertTrue("BAL 送信の結果が無い", receiverSrc.contains("apple send bal"))
        val widgetSrc = source("WidgetUpdater.kt")
        assertTrue(widgetSrc.contains("DiagnosticLog.add("))
        assertTrue("ウィジェット全体更新の種別・サイズが無い", widgetSrc.contains("full style=") && widgetSrc.contains("sizes="))
        assertTrue("ウィジェット部分更新のスキップ理由が無い", widgetSrc.contains("progress style=") && widgetSrc.contains("skippedFade="))
        val configSrc = source("RemoteConfigManager.kt")
        assertTrue(configSrc.contains("DiagnosticLog.add("))
        assertTrue("署名検証の結果が無い", configSrc.contains("signature ok") && configSrc.contains("signature failed"))
        assertTrue("取得開始・世代の記録が無い", configSrc.contains("fetch start generation="))
        assertTrue(source("UpdateChecker.kt").contains("DiagnosticLog.add(\"update\""))
        assertTrue("更新確認の結果が無い", source("UpdateChecker.kt").contains("check result="))
        assertTrue(nowSrc.contains("session start") && nowSrc.contains("session end"))
        assertTrue(nowSrc.contains("result=counted"))
    }

    // ============================== 8. 楽天ミュージック標準対応 ================ //

    @Test
    fun rakutenMusicIsBuiltInAndDeduplicatedWithRemoteConfig() {
        assertEquals(10, NowPlaying.SUPPORTED_PACKAGES.size)
        assertEquals("jp.co.rakuten.music", NowPlaying.RAKUTEN_MUSIC_PACKAGE)
        assertEquals("末尾に追加されていない", NowPlaying.RAKUTEN_MUSIC_PACKAGE, NowPlaying.SUPPORTED_PACKAGES.last())
        val manifest = File("src/main/AndroidManifest.xml").let { if (it.isFile) it else File("app/src/main/AndroidManifest.xml") }.readText()
        assertTrue("queries に楽天ミュージックが無い", manifest.contains("android:name=\"jp.co.rakuten.music\""))

        val builtIn = orderedPlayerEntries()
        val rakuten = builtIn.single { it.packageName == "jp.co.rakuten.music" }
        // v4.0-beta1.0: 多言語化に伴い、端末ロケールの訳（英語）も認める。
        val rakutenLabel = context.getString(rakuten.labelRes!!)
        assertTrue(rakutenLabel == "楽天ミュージック" || rakutenLabel == "Rakuten Music")
        assertEquals("らくてんみゅーじっく", rakuten.reading)
        assertEquals("並び順が五十音の最後でない", "jp.co.rakuten.music", builtIn.last().packageName)

        // 外部設定に同じパッケージがあっても、一覧は二重にならない。
        val remoteSame = RemoteSupportedApp("jp.co.rakuten.music", "楽天ミュージック", true, "media_session")
        val combined = orderedPlayerEntries(listOf(remoteSame))
        assertEquals("楽天ミュージックが重複している", 1, combined.count { it.packageName == "jp.co.rakuten.music" })
        assertEquals(10, combined.size)

        // 署名付き設定（configVersion 13 相当）に同じパッケージがあっても、
        // 標準対応一覧は 10 のまま（重複しない）で、外部追加アプリには出ない。
        saveSignedConfig(
            """
            {
              "schemaVersion": 1,
              "configVersion": 20,
              "generatedAt": "2026-12-10T00:00:00Z",
              "expiresAt": "2027-03-13T00:00:00Z",
              "minAppVersionCode": 0,
              "supportedApps": [
                {
                  "packageName": "jp.co.rakuten.music",
                  "displayName": "楽天ミュージック",
                  "enabled": true,
                  "metadataStrategy": "media_session"
                }
              ]
            }
            """.trimIndent()
        )
        WidgetPrefs.setRemoteConfigEnabled(context, true)
        val packages = NowPlaying.supportedPackages(context)
        assertEquals("標準10アプリになっていない: $packages", 10, packages.size)
        assertEquals(1, packages.count { it == "jp.co.rakuten.music" })
        // 外部設定側の一覧には載っているが、標準アプリなので UI の「外部追加」には出ない。
        assertEquals(setOf("jp.co.rakuten.music"), RemoteConfigApplier.extraSupportedPackages(context))
        assertTrue(RemoteConfigApplier.remoteApps(context).isEmpty())
        assertTrue(WidgetPrefs.enabledPlayers(context).contains("jp.co.rakuten.music"))
    }

    // ---------------------------------------------------------------- helpers --//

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
