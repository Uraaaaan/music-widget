package com.musicwidget.app

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import org.json.JSONObject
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
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.lang.reflect.Proxy
import java.util.Calendar

/**
 * v3.3.3: ChatGPT・Gemini の静的解析指摘（全17件）の反映を確かめる回帰テスト。
 *
 * 壊れた入力・失敗した削除・境界値で落ちないことと、既存の正常データと
 * 互換性が保たれていることを、実コードを通して確かめる。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class WidgetV333AuditTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        MusicNowRepository.editorDecorator = null
        MusicNowExclusions.editorDecorator = null
        MusicNowExclusions.resetForTest(context)
        WidgetPrefs.reset(context)
        ResetCleanup.clear(context)
        AtMusicTransfer.clearInUseForTest()
        AtMusicTransfer.directory(context).listFiles()?.forEach { it.delete() }
        RemoteWidgetEngine.clearCache()
        WidgetTransition.resetForTest()
    }

    @After
    fun tearDown() {
        MusicNowRepository.editorDecorator = null
        MusicNowExclusions.editorDecorator = null
        MusicNowExclusions.resetForTest(context)
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        WidgetPrefs.reset(context)
        ResetCleanup.clear(context)
        AtMusicTransfer.clearInUseForTest()
        AtMusicTransfer.directory(context).listFiles()?.forEach { it.delete() }
        RemoteWidgetEngine.clearCache()
        WidgetTransition.resetForTest()
    }

    private fun source(name: String): String =
        File("src/main/java/com/musicwidget/app/$name").readText()

    /** commit() だけ失敗する Editor（SharedPreferences の保存・削除失敗の再現）。 */
    private fun failingCommitEditor(real: SharedPreferences.Editor): SharedPreferences.Editor =
        Proxy.newProxyInstance(
            SharedPreferences.Editor::class.java.classLoader,
            arrayOf(SharedPreferences.Editor::class.java)
        ) { _, method, args ->
            if (method.name == "commit") false
            else method.invoke(real, *(args ?: emptyArray<Any?>()))
        } as SharedPreferences.Editor

    /** 20秒（または [seconds] 秒）聴いた曲を作る。 */
    private fun listen(title: String, artist: String, seconds: Long = 20) {
        MusicNowRepository.observe(
            context, title, artist, 200_000L,
            isPlaying = true, positionMs = 0, nowMs = 1_797_000_000_000L,
            elapsedMs = 0, positionUpdatedAtMs = 0
        )
        MusicNowRepository.observe(
            context, title, artist, 200_000L,
            isPlaying = true, positionMs = seconds * 1000,
            nowMs = 1_797_000_000_000L + seconds * 1000,
            elapsedMs = seconds * 1000, positionUpdatedAtMs = 0
        )
    }

    private fun snapshot(): MusicNowRepository.MonthSnapshot =
        MusicNowRepository.snapshot(context, MusicNowRepository.currentPeriod())

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(20)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    // ======================================== 1. 完全初期化の除外リスト削除 --//

    @Test
    fun exclusionSaveFailureIsReportedAndLeavesNothingHalfSaved() {
        listen("曲A", "歌手A")
        MusicNowExclusions.editorDecorator = { real -> failingCommitEditor(real) }
        assertFalse("保存失敗を成功扱いした", MusicNowExclusions.exclude(context, "曲A", "歌手A"))
        assertTrue("保存に失敗したのに記録が残った", MusicNowExclusions.entries(context).isEmpty())
        MusicNowExclusions.editorDecorator = null
        assertTrue("正常時に保存できない", MusicNowExclusions.exclude(context, "曲A", "歌手A"))
        assertEquals(1, MusicNowExclusions.entries(context).size)
    }

    @Test
    fun exclusionDeleteFailureIsReportedAndRetried() {
        listen("曲A", "歌手A")
        assertTrue(MusicNowExclusions.exclude(context, "曲A", "歌手A"))
        MusicNowExclusions.editorDecorator = { real -> failingCommitEditor(real) }
        assertFalse("削除失敗を成功扱いした", MusicNowExclusions.clear(context))
        assertEquals("削除に失敗したのに記録が消えた", 1, MusicNowExclusions.entries(context).size)
        MusicNowExclusions.editorDecorator = null
        assertTrue("再試行で削除できない", MusicNowExclusions.clear(context))
        assertTrue(MusicNowExclusions.entries(context).isEmpty())
    }

    @Test
    fun fullResetRecordsFailedExclusionClearAndRetryFinishesIt() {
        listen("曲A", "歌手A")
        assertTrue(MusicNowExclusions.exclude(context, "曲A", "歌手A"))
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        MusicNowExclusions.editorDecorator = { real -> failingCommitEditor(real) }
        val state = AppState(activity)
        state.fullReset()
        assertTrue(
            "完全初期化で除外リストを消せなかったのに記録されていない: ${ResetCleanup.pending(activity)}",
            ResetCleanup.pending(activity).contains(ResetCleanup.MUSIC_NOW_EXCLUDED)
        )
        assertTrue(
            "画面の失敗項目に除外リストが無い: ${state.resetFailureItems}",
            state.resetFailureItems.contains(ResetCleanup.MUSIC_NOW_EXCLUDED)
        )
        assertEquals("除外リストが消えてしまった", 1, MusicNowExclusions.entries(activity).size)
        assertNotNull(ResetCleanup.labelRes(ResetCleanup.MUSIC_NOW_EXCLUDED))

        MusicNowExclusions.editorDecorator = null
        state.retryResetCleanup()
        assertTrue("再試行で除外リストが消えない", MusicNowExclusions.entries(activity).isEmpty())
        assertFalse(
            "再試行後も失敗項目に残っている",
            ResetCleanup.pending(activity).contains(ResetCleanup.MUSIC_NOW_EXCLUDED)
        )
        assertFalse(state.resetFailureItems.contains(ResetCleanup.MUSIC_NOW_EXCLUDED))
        activity.finish()
    }

    // ============================== 2. 除外した曲をアーティスト集計にも反映 --//

    @Test
    fun excludedSongIsSubtractedFromItsArtistTotals() {
        listen("曲A", "歌手A", 20)
        listen("曲B", "歌手A", 30)
        listen("曲C", "歌手B", 25)
        val before = snapshot()
        val artistABefore = before.artists.first { it.artist == "歌手A" }
        val songA = before.songs.first { it.title == "曲A" }
        val songB = before.songs.first { it.title == "曲B" }

        assertTrue(MusicNowExclusions.exclude(context, "曲A", "歌手A"))
        val afterOne = snapshot()
        val artistA = afterOne.artists.firstOrNull { it.artist == "歌手A" }
        assertNotNull("除外しても歌手Aが消えた（曲Bは残っているはず）", artistA)
        assertEquals(
            "アーティスト別の回数から除外分が引かれていない",
            artistABefore.plays - songA.plays, artistA!!.plays
        )
        assertEquals(
            "アーティスト別の再生時間から除外分が引かれていない",
            artistABefore.seconds - songA.seconds, artistA.seconds
        )
        assertTrue("歌手Bまで変わった", afterOne.artists.any { it.artist == "歌手B" })

        // 歌手Aの全曲を除外すると、一覧からも外れる。
        assertTrue(MusicNowExclusions.exclude(context, "曲B", "歌手A"))
        val afterAll = snapshot()
        assertFalse("全曲除外した歌手Aが一覧に残った", afterAll.artists.any { it.artist == "歌手A" })
        assertTrue(afterAll.artists.any { it.artist == "歌手B" })
        assertEquals("歌手Aの曲がランキングに残った", 1, afterAll.songs.size)

        // 戻すと元の数字に戻る。
        val entries = MusicNowExclusions.entries(context)
        for (entry in entries) MusicNowExclusions.restore(context, entry.key)
        val restored = snapshot()
        val artistARestored = restored.artists.first { it.artist == "歌手A" }
        assertEquals(artistABefore.plays, artistARestored.plays)
        assertEquals(artistABefore.seconds, artistARestored.seconds)
        assertTrue(songB.plays > 0)
    }

    // ==================================== 3. 復号失敗時に世代が違えば一時ファイル削除 --//

    @Test
    fun failedDecryptAfterDismissingTheDialogDiscardsTheTemporaryFile() {
        listen("曲A", "歌手A")
        val source = AtMusicTransfer.createEncryptedBackup(context, "long enough password")
        val uri = Uri.fromFile(source)
        shadowOf(context.contentResolver).registerInputStream(uri, source.inputStream())
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val state = AppState(activity)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, AtMusicBackup.MIME)
        }
        state.acceptBackupIntent(intent)
        waitUntil(8_000L) { state.backupDialog is AppState.BackupDialog.Password }
        val dialog = state.backupDialog as? AppState.BackupDialog.Password
        assertNotNull("パスワード入力が出ていない: ${state.backupDialog}", dialog)
        val temp = dialog!!.file
        assertTrue(temp.exists())

        state.submitBackupPassword("wrong password 123")
        assertTrue("復号中の表示になっていない", state.backupDialog is AppState.BackupDialog.Working)
        // 復号が終わる前に閉じる（世代が進む）。
        state.dismissBackupDialog()
        assertNull(state.backupDialog)
        // 裏のスレッドが復号失敗を返すまで待つ。
        waitUntil(20_000L) { !temp.exists() }
        assertFalse("閉じたあとの復号失敗で一時ファイルが残った: ${temp.name}", temp.exists())
        assertNull("閉じたダイアログが再び出た", state.backupDialog)
        activity.finish()
    }

    // ================================= 4. プライバシーポリシーの削除タイミング文言 --//

    @Test
    fun privacyPolicySaysOldFilesAreDeletedOnTheNextLaunch() {
        val privacy = context.getString(R.string.privacy_body)
        assertTrue(
            "起動時削除であることが書かれていない",
            privacy.contains("作成から24時間経過後、次回のアプリ起動時に自動削除されます")
        )
        assertFalse("古い文言（自動削除）が残っている", privacy.contains("作成から24時間を経過した古いファイルは自動削除されます"))
        assertFalse(privacy.contains("作成から24時間を過ぎた古いファイルは自動的に削除されます"))
        assertFalse(privacy.contains("一定時間経過後に自動削除されます"))
        // 実際に起動時に掃除していることと整合する。
        assertTrue(source("MainActivity.kt").contains("AtMusicTransfer.cleanupOldFiles(appContext)"))
    }

    @Test
    fun updateNotesAndReadmeDescribeTheAuditFixes() {
        val changes = context.getString(R.string.update_333_changes)
        assertTrue("アーティスト集計の修正が更新履歴に無い", changes.contains("アーティスト別の集計"))
        assertTrue("安定性向上の記載が更新履歴に無い", changes.contains("安定性"))
        assertFalse("内部の検証状況を書いている", changes.contains("テスト") || changes.contains("検証"))
        val readme = File("../README.md").readText()
        assertTrue("README にアーティスト集計の修正が無い", readme.contains("アーティスト別の集計"))
        assertTrue("README に24時間の起動時削除が無い", readme.contains("次回のアプリ起動時に自動削除"))
    }

    // ============================ 5. 制御文字を含む曲名・アーティスト名の除外 --//

    @Test
    fun controlCharactersInTitleAndArtistDoNotBreakExclusionIds() {
        val title = "曲\u0002A\u0001B\n改行"
        val artist = "歌手\u0002B"
        listen(title, artist)
        listen("曲C", "歌手C")
        assertTrue("除外できない", MusicNowExclusions.exclude(context, title, artist))
        val entry = MusicNowExclusions.entries(context).single()
        assertFalse("曲名に区切り文字が残った", entry.title.contains('\u0002'))
        assertFalse("アーティスト名に区切り文字が残った", entry.artist.contains('\u0002'))
        assertFalse("ID に区切り文字が残った", entry.key.contains('\u0002'))
        assertEquals("ID の区切りが壊れた", 1, entry.key.count { it == '\u0001' })
        assertTrue("除外として判定されない", MusicNowExclusions.isExcluded(context, title, artist))
        val after = snapshot()
        assertFalse("除外した曲が残っている", after.songs.any { it.title == title })
        assertFalse("除外した曲のアーティストが残っている", after.artists.any { it.artist == artist })
        assertTrue("ほかの曲まで消えた", after.songs.any { it.title == "曲C" })
        assertTrue("戻せない", MusicNowExclusions.restore(context, entry.key))
        assertTrue("戻したのに曲が無い", snapshot().songs.any { it.title == title })
    }

    @Test
    fun legacyNormalExclusionEntriesStillDecode() {
        val title = "曲A"
        val artist = "歌手A"
        val key = MusicNowRepository.songKey(title, artist)
        val legacy = key + "\u0002" + title + "\u0002" + artist
        context.getSharedPreferences("music_now_excluded", Context.MODE_PRIVATE)
            .edit().putStringSet("entries", setOf(legacy)).commit()
        val entries = MusicNowExclusions.entries(context)
        assertEquals(listOf(MusicNowExclusions.Entry(key, title, artist)), entries)
        assertTrue(MusicNowExclusions.isExcluded(context, title, artist))
    }

    // ================================== 6. 単色グラデーションで落ちない --//

    @Test
    fun singleColorGradientRendersWithoutCrashing() {
        val color = Color.rgb(10, 20, 30)
        val preset = RemoteWidgetPreset(
            id = "single-color-${System.nanoTime()}",
            name = "single",
            renderer = "canvas_v1",
            background = RemoteGradient("linear", listOf(color), 90),
            backgroundColor = null,
            elements = emptyList(),
            components = RemoteDesignComponents(
                title = false, artist = false, lyrics = false,
                albumArt = false, progress = false, playPause = false
            )
        )
        val bitmap = RemoteWidgetEngine.render(preset, 170f, 170f, art = null)
        assertEquals("単色グラデーションの色が描かれていない", color, bitmap.getPixel(bitmap.width / 2, bitmap.height / 2))
    }

    // ==================================== 7. Retry-After の Long オーバーフロー --//

    @Test
    fun retryAfterSecondsOverflowIsCappedInsteadOfTurningNegative() {
        val huge = LyricsSource.retryAfterMs("9223372036854775807", 0L)
        assertNotNull(huge)
        assertEquals((Long.MAX_VALUE / 1_000L) * 1_000L, huge)
        assertTrue("負の待ち時間になった", huge!! > 0L)
        assertTrue(LyricsSource.exceedsMaxWait(huge))
        assertEquals(120_000L, LyricsSource.retryAfterMs("120", 0L))
        assertEquals(0L, LyricsSource.retryAfterMs("-5", 0L))
        assertNull(LyricsSource.retryAfterMs("not a value", 0L))
    }

    // ======================= 8. 本文を切る前の制御タグ（min_sdk / 必須 等） --//

    @Test
    fun controlTagsAfterTheBodyCutAreStillHonoured() {
        val padding = "あ".repeat(SafeInput.MAX_RELEASE_BODY_CHARS + 50)
        val rawBody = padding + "\n[必須]\n[min_sdk: 33]\n[min: 9.0.0]"
        val json = JSONObject()
            .put("tag_name", "v9.9.9")
            .put("draft", false)
            .put("prerelease", false)
            .put("body", rawBody)
            .put("html_url", "https://github.com/Uraaaaan/music-widget/releases/tag/v9.9.9")
            .toString()

        // 切断後ろに書かれた [min_sdk: 33] も読むので、API 30 の端末には知らせない。
        assertNull("切断後の min_sdk を見落とした", UpdateChecker.parse(json, "3.3.3", 30))

        val info = UpdateChecker.parse(json, "3.3.3", 34)
        assertNotNull(info)
        assertEquals(33, UpdateChecker.minSdk(info!!.body))
        assertTrue("切断後の [必須] が失われた", UpdateChecker.isMandatory(info.body))
        assertEquals("9.0.0", UpdateChecker.minVersion(info.body))
        assertTrue(UpdateChecker.forceRequired(info.body, "3.3.3"))
        // 表示用の要約には制御タグが出ない。
        val summary = UpdateChecker.summary(info.body)
        assertFalse(summary.contains("[必須]"))
        assertFalse(summary.contains("[min_sdk"))
    }

    // ============================ 9. yearAvailable の年と月の取得元を統一 --//

    @Test
    fun yearAvailabilityUsesTheSameMonthKeyForYearAndMonth() {
        val december = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 15, 12, 0, 0) }
        val november = Calendar.getInstance().apply { set(2026, Calendar.NOVEMBER, 15, 12, 0, 0) }
        // 月キーが11月なら、now が12月でも今年の年間まとめはまだ非公開。
        assertFalse(MusicNowRepository.yearAvailable(2026, december, "2026-11"))
        // 月キーが12月なら、now が11月でも公開済み。
        assertTrue(MusicNowRepository.yearAvailable(2026, november, "2026-12"))
        // 年・月キーがともに読めないときだけ now に落ちる。
        assertFalse(MusicNowRepository.yearAvailable(2026, november, "invalid"))
        assertTrue(MusicNowRepository.yearAvailable(2026, december, "invalid"))
        assertTrue(MusicNowRepository.yearAvailable(2025, december, "2026-12"))
        assertFalse(MusicNowRepository.yearAvailable(2027, december, "2026-12"))
    }

    // ===================================== 10. クラッシュ時終了のフォールバック --//

    @Test
    fun crashHandlerExitHasAFallbackWhenTheExitThreadCannotStart() {
        val app = source("WidgetApp.kt")
        val handler = app.substringAfter("private fun installCrashHandler()")
            .substringBefore("private fun handleCrash")
        val catchBlock = handler.substringAfter("could not schedule the process exit")
        assertTrue("前のハンドラへ渡すフォールバックが無い", catchBlock.contains("uncaughtException(thread, error)"))
        assertTrue("プロセスを終了するフォールバックが無い", catchBlock.contains("Process.killProcess(android.os.Process.myPid())"))
    }

    // ==================================== 11. WidgetTransition.observe のロック --//

    @Test
    fun observeUsesTheSameLockAsTheOtherTransitionMethods() {
        val src = source("WidgetTransition.kt")
        val iface = src.substringAfter("internal interface").substringBefore("private val lock")
        assertFalse(iface.contains("@Synchronized\n    fun observe"))
        val observe = src.substringAfter("fun observe(): Observation")
            .substringBefore("internal fun trackKey")
        assertTrue("observe が同じ lock を使っていない", observe.contains("synchronized(lock)"))
        // 動作: 同じ曲なら changed=false、曲が変われば changed=true。
        WidgetTransition.resetForTest()
        val first = WidgetTransition.observe()
        assertFalse(first.changed)
        assertFalse(WidgetTransition.observe().changed)
        NowPlaying.artist = "別の歌手"
        assertTrue(WidgetTransition.observe().changed)
    }

    // ==================================== 12. M3Canvas の Bitmap サイズ上限 --//

    @Test
    fun m3CanvasCapsBitmapSizeAtTheSharedLimit() {
        val inputs = M3Canvas.Inputs(
            design = M3Design.CLASSIC,
            widthDp = 2000f,
            heightDp = 600f,
            twoRows = true,
            palette = M3Style.Palette(
                surface = 0xFFE8C66A.toInt(),
                onSurface = 0xFF1E1C22.toInt(),
                accent = 0xFF8A6B2E.toInt(),
                onAccent = 0xFFFFFFFF.toInt()
            ),
            bgSource = M3Background.DYNAMIC,
            manualColor = 0xFF6D4C9F.toInt(),
            container = M3Style.CONTAINER_CARD,
            artShape = M3Style.ART_SQUIRCLE,
            buttonShape = M3Style.BUTTON_CIRCLE,
            art = null,
            title = "曲",
            artist = "歌手",
            showArtist = true,
            playing = true,
            saturation = 1f
        )
        val bitmap = M3Canvas.render(context, inputs, 3f)
        assertTrue("幅が上限を超えた: ${bitmap.width}", bitmap.width <= RemoteWidgetEngine.MAX_PX)
        assertTrue("高さが上限を超えた: ${bitmap.height}", bitmap.height <= RemoteWidgetEngine.MAX_PX)
        assertTrue(bitmap.width >= 8 && bitmap.height >= 8)
    }

    // ===================== 14. 再生バーの余白ガード / shaped の 0 除算ガード --//

    @Test
    fun progressStripHandlesNarrowWidthsAndShapedGuardsAgainstZeroSize() {
        // 左右の余白（14×2=28）より幅が狭くても落ちない。
        val strip = WidgetUpdater.progressStrip(
            widthDp = 5f, fraction = 0.5f, track = 0xFF000000.toInt(),
            fill = 0xFFFFFFFF.toInt(), scale = 1f, insetDp = 14f
        )
        assertTrue(strip.width >= 8)
        assertTrue(strip.height >= 4)
        val shaped = source("WidgetUpdater.kt")
            .substringAfter("internal fun shaped(")
            .substringBefore("cachedSource = source")
        assertTrue(
            "shaped に 0 サイズ対策が無い",
            shaped.contains("min(source.width, source.height).coerceAtLeast(1)")
        )
    }

    // ==================== 15. allowedUrl の .. 正規化とポート確認 --//

    @Test
    fun allowedUrlNormalizesDotSegmentsAndChecksThePort() {
        assertTrue(RemoteConfigRepository.allowedUrl(RemoteConfigRepository.CONFIG_URL))
        assertTrue(RemoteConfigRepository.allowedUrl(RemoteConfigRepository.SIGNATURE_URL))
        assertTrue(
            "443 は許可する",
            RemoteConfigRepository.allowedUrl(
                "https://raw.githubusercontent.com:443/Uraaaaan/music-widget/main/remote-config/config.json"
            )
        )
        assertFalse(
            "443 以外のポートを通した",
            RemoteConfigRepository.allowedUrl(
                "https://raw.githubusercontent.com:444/Uraaaaan/music-widget/main/remote-config/config.json"
            )
        )
        assertFalse(
            ".. で許可パスから抜けられた",
            RemoteConfigRepository.allowedUrl(
                "https://raw.githubusercontent.com/Uraaaaan/music-widget/main/remote-config/../../../evil/config.json"
            )
        )
        assertFalse(
            "正規化後に別リポジトリへ移るパスを通した",
            RemoteConfigRepository.allowedUrl(
                "https://raw.githubusercontent.com/Uraaaaan/music-widget/../other/main/config.json"
            )
        )
        assertFalse(
            "userinfo 付きを通した",
            RemoteConfigRepository.allowedUrl(
                "https://user@raw.githubusercontent.com/Uraaaaan/music-widget/main/remote-config/config.json"
            )
        )
        assertTrue(
            "含まれる . 区切りは正規化して通す",
            RemoteConfigRepository.allowedUrl(
                "https://raw.githubusercontent.com/Uraaaaan/music-widget/main/remote-config/./config.json"
            )
        )
    }

    // ================== 16. createUniqueFile のフォールバックを有限にする --//

    @Test
    fun uniqueBackupFileNameFallbackIsBounded() {
        val src = source("AtMusicTransfer.kt")
        val fn = src.substringAfter("private fun createUniqueFile")
            .substringBefore("/**\n     * 共有画面")
        assertFalse("無限ループが残っている", fn.contains("while (true)"))
        assertTrue("UUID のランダムな印を使っていない", fn.contains("UUID.randomUUID()"))
        assertTrue("有限回で諦めていない", fn.contains("for (attempt in 1..16)"))
        assertTrue("失敗を例外で返していない", fn.contains("throw IOException"))
        // 通常の作成は従来どおり1回目で成功する。
        listen("曲A", "歌手A")
        val file = AtMusicTransfer.createEncryptedBackup(context, "long enough password")
        assertTrue(file.exists())
        assertTrue(file.name.startsWith("at-music-backup-"))
    }

    // ============================ 13. frostGrain の同期 --//

    @Test
    fun frostGrainIsSynchronized() {
        val src = source("WidgetBackground.kt")
        assertTrue(
            "frostGrain が同期されていない",
            src.contains("@Synchronized\n    private fun frostGrain(): Bitmap")
        )
    }

    // ============================ 17. lint ベースラインの件数コメント --//

    @Test
    fun lintBaselineCommentMatchesTheActualIssueCount() {
        val baseline = File("lint-baseline.xml").readText()
        val actual = Regex("<issue id=").findAll(baseline).count()
        assertEquals("ベースラインの件数が想定と違う", 5, actual)
        val gradle = File("build.gradle.kts").let { if (it.isFile) it else File("app/build.gradle.kts") }.readText()
        val comment = gradle.substringAfter("lint {").substringBefore("baseline = file")
        assertTrue("実数（5件）に合っていない", comment.contains("5件"))
        assertFalse("古い件数（15件）が残っている", comment.contains("15件"))
    }

    // ============= 18. WidgetTransition の fadeUntilMs / settleGeneration のロック統一 --//

    /** synchronized(lock) { ... } のブロックを全部取り除いた文字列を返す。 */
    private fun withoutLockBlocks(src: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < src.length) {
            val start = src.indexOf("synchronized(lock)", i)
            if (start < 0) {
                out.append(src, i, src.length)
                break
            }
            out.append(src, i, start)
            val open = src.indexOf('{', start)
            require(open >= 0) { "synchronized(lock) にブロックが無い" }
            var depth = 0
            var j = open
            while (j < src.length) {
                when (src[j]) {
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) break
                    }
                }
                j++
            }
            require(depth == 0) { "synchronized(lock) の閉じ括弧が無い" }
            i = j + 1
        }
        return out.toString()
    }

    /** Kotlin のコメント（ブロック・行）を取り除く。 */
    private fun stripKotlinComments(src: String): String =
        src.replace(Regex("/\\*.*?\\*/", setOf(RegexOption.DOT_MATCHES_ALL)), "")
            .replace(Regex("//[^\n]*"), "")

    @Test
    fun fadeDeadlineAndSettleGenerationAreAlwaysTouchedUnderTheTransitionLock() {
        val src = source("WidgetTransition.kt")
        // settleGeneration は @Volatile（lock の外から誤って読んでも見えるように）。
        val decl = src.substringAfter("/** 標準フェードの後始末の世代")
            .substringBefore("private var settleGeneration = 0")
        assertTrue("settleGeneration に @Volatile が無い", decl.contains("@Volatile"))

        fun body(start: String, end: String): String =
            src.substringAfter(start).substringBefore(end)

        val methods = mapOf(
            "abort" to body("fun abort() {", "fun armFade()"),
            "markFadeShown" to body("fun markFadeShown(context: Context) {", "fun isFadeActive()"),
            "isFadeActive" to body("fun isFadeActive(): Boolean =", "private val refreshScheduled"),
            "refreshAfterFade" to body("fun refreshAfterFade(context: Context) {", "fun settleAfterFade"),
            "settleAfterFade" to body("fun settleAfterFade(context: Context) {", "\n}\n"),
            "resetForTest" to body("internal fun resetForTest() {", "fun consumeFade()")
        )
        for ((name, methodBody) in methods) {
            assertTrue("$name に synchronized(lock) が無い", methodBody.contains("synchronized(lock)"))
            val outside = stripKotlinComments(withoutLockBlocks(methodBody))
            for (field in listOf("fadeUntilMs", "settleGeneration")) {
                assertFalse(
                    "$name の $field が lock の外で使われている: $outside",
                    Regex("\\b$field\\b").containsMatchIn(outside)
                )
            }
        }
        // resetForTest は曲のキーも lock の中で戻す。
        val reset = methods.getValue("resetForTest")
        assertFalse(
            "resetForTest の lastKey が lock の外",
            Regex("\\blastKey\\b").containsMatchIn(stripKotlinComments(withoutLockBlocks(reset)))
        )

        // 動作: markFadeShown で期限内になり、abort で解除される。
        WidgetTransition.resetForTest()
        assertFalse(WidgetTransition.isFadeActive())
        WidgetTransition.markFadeShown(context)
        assertTrue("markFadeShown のあともフェード中にならない", WidgetTransition.isFadeActive())
        WidgetTransition.abort()
        assertFalse("abort のあともフェード中が続く", WidgetTransition.isFadeActive())
    }

    // ==================== 19. プライバシーポリシー 5 節の除外リスト --//

    @Test
    fun privacyPolicyListsTheExclusionListAsDeletedByFullReset() {
        assertEquals("最終更新日：2026年12月18日", context.getString(R.string.privacy_updated))
        val privacy = context.getString(R.string.privacy_body)
        val section5 = privacy.substringAfter("アプリ内の完全初期化")
            .substringBefore("at Musicの集計は初期設定のOFFに戻ります。")
        assertTrue(
            "完全初期化で削除される一覧に at Musicの除外リストが無い",
            section5.contains("- at Musicの除外リスト（集計から除外した曲の記録）")
        )
        assertTrue("集計データの行が消えた", section5.contains("- at Musicの集計データ\n"))
        assertTrue("完全初期化の一覧が壊れた", section5.contains("- at Musicの集計データ\n- at Musicの除外リスト（集計から除外した曲の記録）\n- 最後に再生した楽曲とジャケット画像"))
    }
}
