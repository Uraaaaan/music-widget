package com.musicwidget.app

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.io.File
import java.io.InputStream
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * v3.3.2: 監査指摘（ChatGPT 4点・Gemini レビュー）と先行解析の確定バグの確認。
 *
 * 「コードに書いてある」ではなく、実際に動かして確かめられるものは動かして見る。
 * （見た目の一部は `previews/v3.3.2` の実寸レンダリングで確認する）
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WidgetV332Test {

    private lateinit var context: Context
    private val password = "long enough password"
    private lateinit var keys: KeyPair

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        WidgetPrefs.reset(context)
        AppTheme.reset(context)
        UpdateState.clear(context)
        UpdateNotifier.clear(context)
        AtMusicTransfer.clearInUseForTest()
        AtMusicTransfer.directory(context).listFiles()?.forEach { it.delete() }
        RemoteConfigManager.clear(context)
        keys = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        RemoteConfigManager.verificationKeys = listOf(keys.public)
    }

    @After
    fun tearDown() {
        RemoteConfigManager.verificationKeys = null
        RemoteConfigManager.clear(context)
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        WidgetPrefs.reset(context)
        UpdateState.clear(context)
        UpdateNotifier.clear(context)
        AtMusicTransfer.clearInUseForTest()
        AtMusicTransfer.directory(context).listFiles()?.forEach { it.delete() }
    }

    private fun source(path: String): String =
        File("src/main/java/com/musicwidget/app/$path").readText()

    private fun other(file: String): String = File(file).readText()

    // ================================================= 1. プライバシーポリシー --//

    /** 指示どおりの 2-3 節（一字一句変えない）。 */
    private val required23 = """
        2-3. Googleフォーム

        本アプリでは、設定画面の「バグ報告・お問い合わせ」や、アプリ内のお知らせから、外部ブラウザでGoogleフォームを開く場合があります。

        「バグ報告・お問い合わせ」フォームを開く際には、利便性向上のため、以下の情報をURLのパラメータとして事前入力します。

        - アプリのバージョン
        - 端末の製造元
        - 端末の機種名
        - Androidのバージョン

        これらの情報は、フォームを開いた際の通信によりGoogle側へ送信される場合があります。

        また、お知らせから、機能要望やウィジェットのUI改善に関するアンケートを案内する場合があります。

        アンケートでは、利用者が入力した意見・機種情報や、任意で提出されたスクリーンショット等を受け取る場合があります。回答および画像の提出は任意です。

        画像を提出する場合は、通知、メールアドレス、アカウント情報、その他の個人情報や公開を望まない情報が写り込んでいないことを確認してください。

        Googleフォームのファイルアップロード機能を利用する場合、Googleの仕様により、ファイルを提出するためにGoogleアカウントへのログインが必要です。なお、Googleフォーム上でメールアドレス等を収集するかどうかは、各フォームの設定に依存します。

        フォームに入力・送信された回答やアップロードされたファイルは、Googleのサービス上で処理・保存され、フォーム管理者およびアクセス権を持つ者が閲覧できる場合があります。

        開発者は、これらを機能開発、UI改善、問い合わせ対応の目的で確認・利用します。

        開発者が管理する回答データ・提出ファイルは、対応や確認が完了し、利用目的に照らして保管の必要がなくなったものから、定期的な見直しの際に順次削除します。削除までの期間は、対応状況や内容に応じて異なります。

        本アプリがGoogleフォームの回答や提出ファイルを自動で取得し、アプリ内に保存することはありません。回答・ファイルの送信は、利用者がGoogleフォーム上で操作した場合に行われます。

        Googleによる情報の取り扱いについては、以下をご確認ください。

        https://policies.google.com/privacy?hl=ja
    """.trimIndent()

    @Test
    fun theGoogleFormSectionIsExactlyTheRequestedText() {
        val body = PrivacyPolicy.body(context)
        val start = body.indexOf("2-3. Googleフォーム")
        val end = body.indexOf("2-4. 外部設定データの自動取得")
        assertTrue("2-3 節が無い", start >= 0)
        assertTrue("2-4 節が無い", end > start)
        assertEquals(required23, body.substring(start, end).trim())
    }

    @Test
    fun theSharingSectionAlsoCoversSurveyAnswersAndScreenshots() {
        val body = PrivacyPolicy.body(context)
        assertTrue(
            "3 節にアンケートの回答・画像の記述が無い",
            body.contains("- お問い合わせやアンケートへの回答時に、")
        )
        assertTrue(body.contains("利用者が任意で送信した回答・スクリーンショットなどがGoogleへ伝わる場合"))
        // アプリが自動で送る、と読める表現にはしない。
        assertFalse(body.contains("お問い合わせ時に、端末情報などがGoogleへ伝わる場合"))
    }

    @Test
    fun theDeleteSectionExplainsAnswersScreenshotsAndTheFormAdmin() {
        val body = PrivacyPolicy.body(context)
        val section = body.substringAfter("アプリのアンインストール")
            .substringBefore("6. 第三者サービスについて")
        assertTrue(
            "送信済みの回答がアンインストールで消えないことを書いていない",
            section.contains("Googleフォームに送信した回答は、アプリをアンインストールしても残ります")
        )
        assertTrue(
            "アップロード済みのファイルも残ることを書いていない",
            section.contains("アップロードしたスクリーンショットなどのファイルも同様に残ります")
        )
        assertTrue(
            "削除はフォームの管理者へ、と書いていない",
            section.contains("提出先のフォームの管理者にご連絡ください")
        )
        // 固定の保存期間は新設しない（従来の方針のまま）。
        assertFalse(section.contains("90日"))
        // v3.3.5: 実際に運用できる削除基準（対応・確認の完了後、定期的な見直しで順次）に変更。
        assertTrue(body.contains("定期的な見直しの際に順次削除します"))
        assertTrue(body.contains("削除までの期間は、対応状況や内容に応じて異なります"))
        assertFalse(body.contains("保管の必要がなくなった時点で削除します"))
    }

    @Test
    fun theReadmeGoogleFormsRowMatchesThePolicy() {
        val readme = other("../README.md")
        val row = readme.lines().firstOrNull { it.startsWith("| Google Forms |") }
        assertNotNull("README の Google Forms 行が無い", row)
        for (expected in listOf(
            "バグ報告・お問い合わせ",
            "機能要望アンケート",
            "ウィジェットのUI改善アンケート",
            "URLのパラメータとして事前入力",
            "端末の製造元・機種名",
            "スクリーンショット",
            "任意",
            "Googleのサービス上で処理・保存",
            "自動で取得",
            "Googleアカウントへのログイン",
            "各フォームの設定によります"
        )) {
            assertTrue("README の Google Forms 行に「$expected」が無い: $row", row!!.contains(expected))
        }
        // フォーム側の必須/任意を断定しない。
        assertFalse(row!!.contains("回答は必須"))
    }

    // ==================================================== 2. 受信ファイル名 --//

    private fun listen(title: String = "曲A", artist: String = "歌手A", seconds: Long = 20) {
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

    /** 指定した曲の履歴を持つ、本物の形式の暗号化バックアップ。 */
    private fun backupBytes(title: String, artist: String): ByteArray {
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        listen(title, artist)
        val snapshot = MusicNowRepository.exportForTransfer(context)
        val json = AtMusicBackup.buildJson(
            monthsJson = snapshot.monthsJson,
            lastActiveMonth = snapshot.lastActiveMonth,
            exportedAt = 1_797_000_000_000L
        )
        return AtMusicBackupCrypto.encrypt(json.toByteArray(Charsets.UTF_8), password)
    }

    private fun uriFor(name: String, bytes: ByteArray): Uri {
        val uri = Uri.parse("content://com.example.provider/$name")
        shadowOf(context.contentResolver).registerInputStream(uri, bytes.inputStream())
        return uri
    }

    @Test
    fun receivingTwiceInTheSameMillisecondNeverUsesTheSameName() {
        val a = backupBytes("曲A", "歌手A")
        val b = backupBytes("曲B", "歌手B")
        val at = 1_797_000_000_000L
        val first = AtMusicTransfer.copyIncoming(context, uriFor("a", a), at)
        val second = AtMusicTransfer.copyIncoming(context, uriFor("b", b), at)
        assertTrue(first.name.startsWith("incoming-"))
        assertTrue(first.name.endsWith(".${AtMusicBackup.EXTENSION}"))
        assertFalse("同じ時刻の受信で同じ名前を使った", first.name == second.name)
        assertTrue("先の受信ファイルが消えた", first.exists())
        assertTrue("後の受信ファイルが無い", second.exists())
    }

    @Test
    fun eachReceivedFileKeepsItsOwnContents() {
        val a = backupBytes("曲A", "歌手A")
        val b = backupBytes("曲B", "歌手B")
        val at = 1_797_000_000_000L
        val first = AtMusicTransfer.copyIncoming(context, uriFor("a", a), at)
        val second = AtMusicTransfer.copyIncoming(context, uriFor("b", b), at)
        val payloadA = AtMusicTransfer.decryptAndParse(first, password)
        val payloadB = AtMusicTransfer.decryptAndParse(second, password)
        assertTrue("1件目の内容が上書きされた", payloadA.monthsJson.contains("曲A"))
        assertTrue("2件目の内容が壊れた", payloadB.monthsJson.contains("曲B"))
        assertFalse("内容が入れ替わった", payloadA.monthsJson.contains("曲B"))
        AtMusicTransfer.discard(first)
        AtMusicTransfer.discard(second)
    }

    @Test
    fun aFailedCopyLeavesNoPartialFile() {
        val good = backupBytes("曲A", "歌手A")
        val dir = AtMusicTransfer.directory(context)
        val before = dir.listFiles()?.size ?: 0
        val failing = object : InputStream() {
            private var index = 0
            override fun read(): Int {
                if (index >= good.size / 2) throw java.io.IOException("copy failed")
                return good[index++].toInt() and 0xFF
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (index >= good.size / 2) throw java.io.IOException("copy failed")
                val n = minOf(len, good.size / 2 - index)
                System.arraycopy(good, index, b, off, n)
                index += n
                return n
            }
        }
        val uri = Uri.parse("content://com.example.provider/broken")
        shadowOf(context.contentResolver).registerInputStream(uri, failing)
        assertTrue(
            "書き込み途中の失敗が例外にならない",
            runCatching { AtMusicTransfer.copyIncoming(context, uri, 1_797_000_000_000L) }.isFailure
        )
        assertEquals("不完全なファイルが残った", before, dir.listFiles()?.size ?: 0)
        assertTrue(
            "incoming- の残骸が残った",
            dir.listFiles()!!.none { it.name.startsWith("incoming-") }
        )
    }

    @Test
    fun aReceivedFileStillImportsThroughTheExistingFlow() {
        val bytes = backupBytes("曲C", "歌手C")
        val copied = AtMusicTransfer.copyIncoming(
            context, uriFor("c", bytes), 1_797_000_000_000L
        )
        val payload = AtMusicTransfer.decryptAndParse(copied, password)
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        assertTrue(
            "既存の取り込みが受信ファイルを読めない",
            MusicNowRepository.importForTransfer(context, payload.monthsJson, payload.lastActiveMonth)
        )
        val snapshot = MusicNowRepository.snapshot(context, MusicNowRepository.currentPeriod())
        assertTrue("取り込んだ履歴が空", snapshot.songs.any { it.title == "曲C" })
        AtMusicTransfer.discard(copied)
    }

    // ============================================== 3. ウィジェットID取得失敗 --//

    @Test
    fun anEmptyIdListIsNoWidgets() {
        val ids = WidgetUpdater.readWidgetIds { IntArray(0) }
        assertNotNull("空の取得結果が失敗として扱われた", ids)
        assertEquals(0, ids!!.size)
        val src = source("WidgetUpdater.kt")
        assertTrue(src.contains("if (ids.isEmpty()) return ProgressOutcome.NO_WIDGETS"))
    }

    @Test
    fun anExceptionWhileReadingIdsIsAFailureNotSuccess() {
        assertNull("例外が握りつぶされていない", WidgetUpdater.readWidgetIds { throw IllegalStateException("boom") })
        val src = source("WidgetUpdater.kt")
        val provider = src.substringAfter("private fun updateProgressProvider(")
            .substringBefore("val fraction = NowPlaying.progressFraction()")
        assertTrue("取得失敗が FAILED になっていない", provider.contains("return ProgressOutcome.FAILED"))
        assertFalse(
            "取得失敗を NO_WIDGETS として扱う古い分岐が残っている",
            provider.contains("// 取れないときは「送るものが無い」とみなす")
        )
        // FAILED は「成功」と合成されない（再試行の対象）。
        assertFalse(
            WidgetUpdater.combineProgressOutcomes(
                WidgetUpdater.ProgressOutcome.FAILED,
                WidgetUpdater.ProgressOutcome.NO_WIDGETS
            )
        )
        assertFalse(
            WidgetUpdater.combineProgressOutcomes(
                WidgetUpdater.ProgressOutcome.NO_WIDGETS,
                WidgetUpdater.ProgressOutcome.FAILED
            )
        )
    }

    @Test
    fun aNormalWidgetUpdateIsUnaffectedByTheFailurePath() {
        WidgetPrefs.setShowLyrics(context, true)
        WidgetPrefs.setShowProgress(context, false)
        val manager = AppWidgetManager.getInstance(context)
        val id = shadowOf(manager).createWidget(MusicWidgetProvider::class.java, R.layout.widget_2x2)
        manager.updateAppWidgetOptions(id, Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 170)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 170)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 165)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 165)
        })
        assertEquals(1, manager.getAppWidgetIds(
            android.content.ComponentName(context, MusicWidgetProvider::class.java)
        ).size)
        assertEquals(
            "置かれているウィジェットのIDを取得できない",
            1,
            WidgetUpdater.readWidgetIds {
                manager.getAppWidgetIds(
                    android.content.ComponentName(context, MusicWidgetProvider::class.java)
                )
            }!!.size
        )
    }

    // ============================================= 4. 外部設定（config.json） --//

    @Test
    fun theDeliveredConfigNoLongerCallsFullCoverExperimental() {
        val json = File("../remote-config/config.json").readText()
        val config = parseRepoConfig(json)
        assertTrue("configVersion が 5 のまま（同じ版の内容変更は拒否される）", config.configVersion >= 6)
        val cover = config.tips.firstOrNull { it.id == "full_cover" }
        assertNotNull("全面ジャケットの Tips が無い", cover)
        assertEquals("全面ジャケット", cover!!.title)
        assertFalse("古い「（試験的機能）」が残っている", json.contains("全面ジャケット（試験的機能）"))
        // 表記だけを変え、本文や対象はそのまま。
        assertTrue(cover.body.contains("写真だけのウィジェット"))
    }

    @Test
    fun theRepositoryConfigSignatureStillVerifiesWithTheProductionKey() {
        val jsonBytes = File("../remote-config/config.json").readBytes()
        val sig = File("../remote-config/config.sig").readText().trim()
        val prodKey = RemoteConfigSignatureVerifier.parseKey(
            RemoteConfigSignatureVerifier.PRODUCTION_PUBLIC_KEY
        )
        assertNotNull(prodKey)
        val verified = RemoteConfigSignatureVerifier.verify(jsonBytes, sig, listOf(prodKey!!))
        assertTrue("本番鍵で config.sig を検証できない: ${verified.reason}", verified.ok)
        // 変更後も、アプリの検証器でそのまま読める。
        assertNotNull(parseRepoConfig(String(jsonBytes, Charsets.UTF_8)))
    }

    private fun parseRepoConfig(json: String): RemoteConfig {
        val result = RemoteConfigValidator.validate(json)
        assertTrue("config.json が不正: $result", result is RemoteConfigValidator.Result.Ok)
        return (result as RemoteConfigValidator.Result.Ok).config
    }

    // =============================================== Gemini レビュー指摘 --//

    @Test
    fun theStartPackageFallbackSkipsUnsupportedEnabledApps() {
        val chosen = NowPlaying.chooseStartPackage(
            playing = null,
            followed = null,
            last = null,
            saved = null,
            supported = listOf("com.apple.android.music", "com.spotify.music"),
            enabled = listOf("com.unknown.player", "com.spotify.music")
        )
        assertEquals("対応していないアプリへ戻した", "com.spotify.music", chosen)
    }

    @Test
    fun playingPackageOnlyLooksAtSupportedAndEnabledSessions() {
        val src = source("SessionAccess.kt")
        val fn = src.substringAfter("fun playingPackage(").substringBefore("private fun activeSessions(")
        assertTrue("対応・有効の絞り込みが無い", fn.contains("NowPlaying.supportedPackages(context)"))
        assertTrue(fn.contains("WidgetPrefs.enabledPlayers(context)"))
        assertTrue("未対応アプリの再生中セッションを拾う", fn.contains("usable.contains(it.packageName)"))
    }

    @Test
    fun anEmptyProgressBatchRechecksForLateRequests() {
        val src = source("WidgetUpdater.kt")
        val batch = src.substringAfter("private fun runProgressBatch(")
            .substringBefore("if (batch.isEmpty())")
        val empty = src.substringAfter("if (batch.isEmpty()) {").substringBefore("val wantsLyrics")
        assertTrue("空バッチで Lost Wakeup を防いでいない", empty.contains("progressRequests.isNotEmpty()"))
        assertTrue("再投入していない", empty.contains("queueProgressRun(app)"))
        assertNotNull(batch)
    }

    @Test
    fun theRemoteConfigUrlPathIsStrict() {
        assertTrue(RemoteConfigRepository.allowedUrl(RemoteConfigRepository.CONFIG_URL))
        assertFalse(
            "接頭辞が同じだけの別リポジトリを通した",
            RemoteConfigRepository.allowedUrl(
                "https://raw.githubusercontent.com/Uraaaaan/music-widget-evil/main/remote-config/config.json"
            )
        )
        assertFalse(
            "スラッシュ無しの接頭辞を通した",
            RemoteConfigRepository.allowedUrl(
                "https://raw.githubusercontent.com/Uraaaaan/music-widget"
            )
        )
        assertFalse(
            RemoteConfigRepository.allowedUrl(
                "https://raw.githubusercontent.com/Uraaaaan/music-widgetX/remote-config/config.json"
            )
        )
    }

    @Test
    fun theLrclibAppIdIsEscapedBeforeItBecomesABuildConfigField() {
        val gradle = other("build.gradle.kts")
        assertTrue("エスケープした値を使っていない", gradle.contains("lrclibAppIdEscaped"))
        val escape = gradle.substringAfter("val lrclibAppIdEscaped")
            .substringBefore("defaultConfig")
        assertTrue("バックスラッシュをエスケープしていない", escape.contains("replace(\"\\\\\", \"\\\\\\\\\")"))
        assertTrue("二重引用符をエスケープしていない", escape.contains("replace(\"\\\"\", \"\\\\\\\"\")"))
        assertTrue(gradle.contains("buildConfigField(\"String\", \"LRCLIB_APP_ID\""))
    }

    @Test
    fun backgroundWorkGetsTheApplicationContext() {
        val state = source("AppState.kt")
        assertTrue("外部設定の取得が Activity を掴んでいる", state.contains("RemoteConfigManager.autoCheck(appContext)"))
        val check = state.substringAfter("fun checkForUpdates()").substringBefore("updateCheckHandler.post")
        assertTrue("バージョン確認が Activity を掴んでいる", check.contains("UpdateState.checkNow(appContext,"))
        val main = source("MainActivity.kt")
        assertTrue(
            "引き継ぎの掃除が Activity を掴んでいる",
            main.contains("AtMusicTransfer.cleanupOldFiles(appContext)")
        )
    }

    @Test
    fun theCallbackRegistrationIdIsAtomic() {
        val src = source("MusicNotificationListener.kt")
        assertTrue("AtomicLong になっていない", src.contains("private val callbackRegistrationId = AtomicLong(0L)"))
        assertTrue(src.contains("callbackRegistrationId.get() == registrationId"))
        assertTrue(src.contains("callbackRegistrationId.incrementAndGet()"))
        assertFalse("古い ++ が残っている", src.contains("++callbackRegistrationId"))
        assertFalse("古い後置 ++ が残っている", src.contains("callbackRegistrationId++"))
    }

    @Test
    fun screenOnNeverSyncsANullPlaybackState() {
        val src = source("MusicNotificationListener.kt")
        val screen = src.substringAfter("Intent.ACTION_SCREEN_ON ->")
            .substringBefore("// v3.2-bate15: 画面 OFF")
        assertTrue("状態が読めないときに呼ばない判定が無い", screen.contains("val state = controller?.playbackState"))
        assertTrue(screen.contains("state != null"))
        assertTrue("世代の中で反映していない", screen.contains("NowPlaying.runIfSessionEpochCurrent(epoch)"))
    }

    @Test
    fun theCooldownCommentMatchesTheActualBehaviour() {
        val src = source("Lyrics.kt")
        assertFalse(
            "実装と違う説明（別の曲では使う）が残っている",
            src.contains("クールダウン期限は保存し、")
        )
        assertTrue(
            "期限が切れるまで別の曲も送らない、と書いていない",
            src.contains("その期限が切れるまでは別の曲も含めて一切")
        )
        // 実際に、期限中は送らない。
        LyricsRepository.resetCooldownForTest(context)
        LyricsRepository.beginCooldown(context, 30_000L, System.currentTimeMillis())
        assertTrue(LyricsRepository.isCoolingDown(context))
        assertNull(
            LyricsRepository.request(
                context,
                "https://lrclib.net/api/get/1",
                nowMs = System.currentTimeMillis(),
                sender = { error("クールダウン中に送った") }
            )
        )
        LyricsRepository.resetCooldownForTest(context)
    }

    @Test
    fun widgetPrefsNeverForcesAStringCast() {
        val src = source("WidgetPrefs.kt")
        assertFalse(
            "getString(...)!! が残っている",
            Regex("""getString\([^)]*\)!!""").containsMatchIn(src)
        )
        // 既定値へ落ちる。
        assertEquals(RemoteConfigStatus.NONE, WidgetPrefs.remoteConfigStatus(context))
        assertEquals("", WidgetPrefs.remoteConfigDigest(context))
    }

    // ==================================== 先行解析 F-01 / F-03 / F-09 --//

    private fun forceUpdate() {
        UpdateState.save(
            context,
            UpdateCheckResult(
                UpdateInfo("v9.9.9", "9.9.9", "[必須] 新しい版があります", "https://example.com"),
                false
            )
        )
        assertNotNull("強制アップデートの状態を作れない", UpdateState.forced(context))
    }

    @Test
    fun aForcedUpdateIsNotOverwrittenByTheBackgroundUpdate() {
        WidgetPrefs.setShowProgress(context, true)
        WidgetPrefs.setShowLyrics(context, true)
        val manager = AppWidgetManager.getInstance(context)
        val shadow = shadowOf(manager)
        val id = shadow.createWidget(MusicWidgetProvider::class.java, R.layout.widget_2x2)
        manager.updateAppWidgetOptions(id, Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 170)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 170)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 165)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 165)
        })
        forceUpdate()
        WidgetUpdater.updateAllQuiet(context)
        val view = shadow.getViewFor(id)
        assertNotNull("更新後の View が無い", view)
        assertNotNull(
            "強制アップデート中なのに、案内カードが通常の表示に戻った",
            view.findViewById<TextView>(R.id.widget_lock_title)
        )
    }

    @Test
    fun aForcedUpdateIsNotOverwrittenByThePerSecondProgressUpdate() {
        WidgetPrefs.setShowProgress(context, true)
        val manager = AppWidgetManager.getInstance(context)
        val shadow = shadowOf(manager)
        val id = shadow.createWidget(MusicWidgetProvider::class.java, R.layout.widget_2x2)
        manager.updateAppWidgetOptions(id, Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 170)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 170)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 165)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 165)
        })
        forceUpdate()
        WidgetUpdater.updateAllQuiet(context)   // 案内カードを置く
        var delivered = false
        WidgetUpdater.updateProgressOnly(context, lyricChanged = true) { delivered = it }
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertNotNull(
            "バーの更新で案内カードが消えた",
            shadow.getViewFor(id).findViewById<TextView>(R.id.widget_lock_title)
        )
    }

    @Test
    fun anExpiredConfigIsDroppedEvenWhenCached() {
        val expires = System.currentTimeMillis() + 300L
        val iso = java.time.Instant.ofEpochMilli(expires).toString()
        saveConfig(version = 7, expiresAt = iso)
        assertNotNull("有効期限内の設定が読めない", RemoteConfigManager.active(context))
        // 1回目でキャッシュに載る。期限を過ぎてから読み直すと使わない。
        Thread.sleep(450L)
        assertNull("期限切れの設定をキャッシュから返した", RemoteConfigManager.active(context))
        assertEquals(RemoteConfigStatus.EXPIRED, WidgetPrefs.remoteConfigStatus(context))
    }

    @Test
    fun aFullResetAlsoClearsTheUpdateHistoryAndNoticeRecords() {
        forceUpdate()
        UpdateNotifier.markNotified(context, "v9.9.9")
        assertTrue(hasPrefs("update_state"))
        assertTrue(hasPrefs("update_notice"))
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val state = AppState(activity)
        state.fullReset()
        assertFalse("完全初期化で update_state が残った", hasPrefs("update_state"))
        assertFalse("完全初期化で update_notice が残った", hasPrefs("update_notice"))
        assertNull(UpdateState.latest(context))
    }

    private fun hasPrefs(name: String): Boolean = try {
        context.getSharedPreferences(name, Context.MODE_PRIVATE).all.isNotEmpty()
    } catch (t: Throwable) {
        false
    }

    private fun saveConfig(version: Int, expiresAt: String) {
        val json = """
            {
              "schemaVersion": 1,
              "configVersion": $version,
              "generatedAt": "2026-12-17T00:00:00Z",
              "expiresAt": "$expiresAt",
              "minAppVersionCode": 56,
              "colorPresets": [],
              "labSettings": {},
              "tips": [],
              "lyricsTiming": {},
              "supportedApps": [],
              "titleNormalization": [],
              "lyricsNormalization": [],
              "widgetPresets": []
            }
        """.trimIndent()
        val raw = json.toByteArray(Charsets.UTF_8)
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(keys.private)
        signer.update(raw)
        val signature = Base64.getEncoder().encodeToString(signer.sign())
        assertTrue(RemoteConfigManager.saveAtomically(context, raw, signature))
    }

    // ==================================== 先行解析 F-04（プレビューの枠） --//

    @Test
    fun thePreviewUsesTheSameContainerShapeAsTheWidget() {
        val preview = source("WidgetPreviewView.kt")
        val switch = preview.substringAfter("val source = forced ?: WidgetPrefs.m3BgSource(context)")
            .substringBefore("else -> {")
        assertTrue("レガシー判定が無い", switch.contains("M3Style.isLegacyContainer(i.container)"))
        assertTrue(
            "新しい形を本番と同じ containerSurface で描いていない",
            switch.contains("WidgetBackground.containerSurface(")
        )
        // 本番側も同じ条件で分岐している。
        val updater = source("WidgetUpdater.kt")
        assertTrue(updater.contains("else if (M3Style.isLegacyContainer(container)) {"))
        assertTrue(updater.contains("WidgetBackground.containerSurface("))
    }

    // ============================================ 先行解析 F-08（幽霊ダイアログ） --//

    @Test
    fun closingTheReceivingDialogKeepsItClosedWhenTheCopyFinishes() {
        val bytes = backupBytes("曲D", "歌手D")
        val gate = CountDownLatch(1)
        val blocking = object : InputStream() {
            private var index = 0
            override fun read(): Int {
                if (index == 0) gate.await(3, TimeUnit.SECONDS)
                return if (index < bytes.size) bytes[index++].toInt() and 0xFF else -1
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (index == 0) gate.await(3, TimeUnit.SECONDS)
                if (index >= bytes.size) return -1
                val n = minOf(len, bytes.size - index)
                System.arraycopy(bytes, index, b, off, n)
                index += n
                return n
            }
        }
        val uri = Uri.parse("content://com.example.provider/slow")
        shadowOf(context.contentResolver).registerInputStream(uri, blocking)
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val state = AppState(activity)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, AtMusicBackup.MIME)
        }
        state.acceptBackupIntent(intent)
        assertTrue("読み込み中の表示になっていない", state.backupDialog is AppState.BackupDialog.Working)
        state.dismissBackupDialog()
        assertNull(state.backupDialog)
        gate.countDown()
        val deadline = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < deadline) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            if (state.backupDialog != null) break
        }
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertNull("閉じたダイアログが、読み込み完了後に再び出た", state.backupDialog)
        assertTrue(
            "受信した一時ファイルが残った",
            AtMusicTransfer.directory(context).listFiles()!!.none { it.name.startsWith("incoming-") }
        )
    }

    // ================================================= 新機能1: Markdown --//

    @Test
    fun theAnnouncementBodyRendersMarkdownAndStillLinksSafely() {
        val body = "## 見出し\n- **太字**の項目\nhttps://docs.google.com/forms/d/e/abc/viewform"
        val opened = ArrayList<String>()
        val text = AnnouncementGate.annotatedBody(body, androidx.compose.ui.graphics.Color(0xFF0000FF)) { opened += it }
        val plain = text.text
        assertFalse("見出しの # が残っている", plain.contains("## "))
        assertFalse("太字の ** が残っている", plain.contains("**"))
        assertTrue("箇条書きが整形されていない", plain.contains("• "))
        assertTrue("太字が消えた", plain.contains("太字"))
        // URL は文字として残り、リンクとして扱われる（判定は同じ許可リスト）。
        // v4.0-beta0.0: 旧 bodySegments は削除し、annotatedBody のリンク注釈で確認する。
        val links = text.getLinkAnnotations(0, text.length)
        assertEquals("安全なリンクが消えた", 1, links.size)
        val linkTag = (links[0].item as androidx.compose.ui.text.LinkAnnotation.Clickable).tag
        assertTrue(linkTag.startsWith("https://docs.google.com/forms/d/e/"))
        // 許可外のホストはリンクにしない（文字のまま）。
        val unsafeBody = "https://evil.example.com/x"
        val unsafe = AnnouncementGate.annotatedBody(unsafeBody, androidx.compose.ui.graphics.Color(0xFF0000FF)) { opened += it }
        assertTrue("許可外の URL を消している", unsafe.text.contains("https://evil.example.com/x"))
        assertTrue(
            "許可外の URL がリンクになっている",
            unsafe.getLinkAnnotations(0, unsafe.length).isEmpty()
        )
    }

    @Test
    fun theAnnouncementDialogUsesTheMarkdownRenderer() {
        val main = source("MainScreen.kt")
        val dialog = main.substringAfter("fun AnnouncementDialog(").substringBefore("AlertDialog(")
        assertTrue(dialog.contains("AnnouncementGate.annotatedBody("))
        val gate = source("AnnouncementGate.kt")
        assertTrue("Markdown を通していない", gate.contains("BoldText.annotated("))
        assertTrue(
            "お知らせの許可ホストでリンクを作っていない",
            gate.contains("allowedLinkHosts = RemoteConfigValidator.ANNOUNCEMENT_HOSTS")
        )
    }

    // ============================================== 新機能2: バーの密着 --//

    @Test
    fun everyOneUiProgressBarHugsTheBottomEdge() {
        // One UI の全面ジャケ（stock）も、実機で「バーの下に余白」と言われた箇所。
        // v3.3.4（本人決定）: 1行ピルだけはピル背景の内側下端に合わせて marginBottom=5dp。
        val oneRow = listOf("widget_1x2.xml", "widget_1x3.xml", "widget_1x4.xml")
        val twoRow = listOf(
            "widget_2x2.xml", "widget_2x2_stock.xml",
            "widget_2x3.xml", "widget_2x4.xml"
        )
        for (name in oneRow + twoRow) {
            val xml = File("src/main/res/layout/$name").readText()
            val block = xml.substringAfter("android:id=\"@+id/widget_progress\"")
                .substringBefore("/>")
            val expected = if (name in oneRow) "5dp" else "0dp"
            assertTrue(
                "$name: 下の余白が $expected でない: $block",
                block.contains("android:layout_marginBottom=\"$expected\"")
            )
            assertTrue("$name: 位置が下端でない", block.contains("android:layout_gravity=\"bottom\"") ||
                xml.substringBefore("android:id=\"@+id/widget_progress\"").contains("layout_gravity=\"bottom\""))
        }
    }
}
