package com.musicwidget.app

import android.content.Context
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.io.Reader
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * v3.2.1 の最終レビュー（2周目）で指摘された6項目のテスト。
 *
 *  1. 歌詞取得のセッションを曲ごとに分ける（曲切替で古い検索を送らない）
 *  2. 更新確認の「解析失敗」と「最新版だった」を区別する
 *  3. at Music の保存を 5秒ごとにまとめ、区切りのよいところで確実に書く
 *  4. 診断情報（CrashStore）の保存・読み込みに上限を設ける
 *  5. 応答の読み込み失敗とサイズ超過を区別する（重大な Error は握らない）
 *  6. 強制アップデートは `[min: 3.2]` だけを使い、v3.2 は対象外にする
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WidgetV321FinalReviewTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        WidgetPrefs.reset(context)
        LyricsRepository.resetForTest()
        LyricsRepository.resetCooldownForTest(context)
        MusicNowRepository.clear(context)
        NowPlaying.reset()
    }

    @After
    fun tearDown() {
        LyricsRepository.transportForTest = null
        LyricsRepository.resetForTest()
        LyricsRepository.resetCooldownForTest(context)
        MusicNowRepository.clear(context)
        NowPlaying.reset()
        WidgetPrefs.reset(context)
    }

    // ------------------------------------------- 1. 曲ごとの取得セッション --//

    @Test
    fun switchingSongsStopsTheOldSongsSearchAndKeepsTheCountersApart() {
        WidgetPrefs.setShowLyrics(context, true)
        val calls = Collections.synchronizedList(mutableListOf<String>())
        val firstGetStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val secondDone = CountDownLatch(1)
        LyricsRepository.transportForTest = { _, url ->
            calls += url
            when {
                // 曲Aの /api/get は、曲Bへ切り替えるまで返さない。
                url.contains("/api/get") && url.contains("SongA") -> {
                    firstGetStarted.countDown()
                    releaseFirst.await(5, TimeUnit.SECONDS)
                    // 同期歌詞なし → 本来なら /api/search へ進む応答。
                    "{}"
                }
                // 曲Bはそのまま同期歌詞を返す。
                url.contains("/api/get") && url.contains("SongB") -> {
                    secondDone.countDown()
                    "[00:00.00]B line one\n[00:05.00]B line two"
                }
                else -> null
            }
        }

        NowPlaying.title = "SongA"
        NowPlaying.artist = "ArtistA"
        LyricsRepository.maybeFetch(context)
        assertTrue(
            "曲Aの /api/get が送られていない",
            firstGetStarted.await(5, TimeUnit.SECONDS)
        )

        // 曲Aの応答を待っている間に曲Bへ切り替える。
        NowPlaying.title = "SongB"
        NowPlaying.artist = "ArtistB"
        LyricsRepository.maybeFetch(context)
        releaseFirst.countDown()
        assertTrue("曲Bの取得が終わらない", secondDone.await(5, TimeUnit.SECONDS))

        val snapshot = synchronized(calls) { calls.toList() }
        val aSearches = snapshot.filter {
            it.contains("/api/search") && it.contains("SongA")
        }
        assertTrue("曲切替後に曲Aの /api/search が送られた: $snapshot", aSearches.isEmpty())
        // 曲Aの /api/get は1回だけ。曲Bも1回だけ（曲Aのカウントを使っていない）。
        assertEquals(1, snapshot.count { it.contains("/api/get") && it.contains("SongA") })
        assertEquals(1, snapshot.count { it.contains("/api/get") && it.contains("SongB") })
        assertEquals("曲Bのセッションのリクエスト数", 1, LyricsRepository.sessionRequestCountForTest())

        // 曲Bの歌詞が反映され、曲Aの結果は上書きしない。
        waitUntil {
            LyricsRepository.hasEntry(context, "SongB", "ArtistB")
        }
        assertTrue("曲Bの歌詞が入っていない", LyricsRepository.hasEntry(context, "SongB", "ArtistB"))
        assertFalse("曲Aの歌詞が入っている", LyricsRepository.hasEntry(context, "SongA", "ArtistA"))
    }

    @Test
    fun eachSongHasItsOwnRequestBudget() {
        // 曲Aは2回で上限。そのあと曲Bへ切り替えると、曲Aは中止になる。
        val a = LyricsRepository.sessionForTest("song-a")
        assertTrue(a.takeRequestSlot())
        assertTrue(a.takeRequestSlot())
        assertFalse("曲Aの上限が効いていない", a.takeRequestSlot())
        val b = LyricsRepository.sessionForTest("song-b")
        assertTrue("曲切替で曲Aが中止になっていない", a.cancelled)
        assertFalse("中止された曲Aがまだ送れる", a.takeRequestSlot())
        // 曲Bは自分のカウンターで0から数える。
        assertEquals(0, b.requests.get())
        assertTrue(b.takeRequestSlot())
        assertTrue(b.takeRequestSlot())
        assertFalse(b.takeRequestSlot())
        assertEquals(2, b.requests.get())
    }

    @Test
    fun theSessionLimitAndThrottleAreUnchanged() {
        // 429 / 503 の扱い（クールダウン）と 300ms の間隔は従来のまま。
        assertEquals(2, LyricsSource.MAX_REQUESTS_PER_SESSION)
        assertEquals(300L, LyricsSource.THROTTLE_MS)
        assertTrue(LyricsSource.isRetryable(429))
        assertTrue(LyricsSource.isRetryable(503))
        assertFalse(LyricsSource.isRetryable(404))
    }

    // ------------------------------------- 2. 更新確認の解析失敗の区別 --//

    @Test
    fun aBrokenJsonIsAFailureNotUpToDate() {
        val result = UpdateChecker.parseResult("{not json", "3.2")
        assertTrue("壊れた JSON が失敗になっていない", result.failed)
        assertNull(result.info)
    }

    @Test
    fun aMissingOrEmptyTagIsAFailure() {
        assertTrue(UpdateChecker.parseResult("""{"body":"x"}""", "3.2").failed)
        assertTrue(UpdateChecker.parseResult("""{"tag_name":"   "}""", "3.2").failed)
    }

    @Test
    fun anUnreadableVersionStringIsAFailure() {
        val result = UpdateChecker.parseResult("""{"tag_name":"vNext","body":"x"}""", "3.2")
        assertTrue("バージョンとして読めない tag が失敗になっていない", result.failed)
    }

    @Test
    fun aValidReleaseIsInfoAndAnOlderOneIsUpToDate() {
        val newer = UpdateChecker.parseResult(
            """{"tag_name":"v3.2.1","body":"変更点","html_url":"https://github.com/Uraaaaan/music-widget/releases/tag/v3.2.1"}""",
            "3.2"
        )
        assertFalse(newer.failed)
        assertNotNull(newer.info)
        assertEquals("3.2.1", newer.info!!.versionName)

        val older = UpdateChecker.parseResult("""{"tag_name":"v3.2","body":"x"}""", "3.2.1")
        assertFalse("最新版なのに失敗扱い", older.failed)
        assertNull(older.info)
    }

    @Test
    fun aFailedCheckKeepsTheStoredUpdate() {
        val info = UpdateInfo("v3.2.1", "3.2.1", "変更点", UpdateChecker.RELEASES_URL)
        UpdateState.save(context, UpdateCheckResult(info, false))
        assertEquals("3.2.1", UpdateState.latest(context)?.versionName)
        // 通信・解析に失敗しても、保存済みの更新情報は消さない。
        UpdateState.save(context, UpdateCheckResult.FAILED)
        assertEquals(
            "解析失敗で更新情報が消えた",
            "3.2.1",
            UpdateState.latest(context)?.versionName
        )
    }

    // --------------------------------- 3. at Music のまとめ書き --//

    @Test
    fun atMusicBatchesWritesAndFlushesOnStop() {
        val start = timeOf(2026, 12, 12, 12)
        MusicNowRepository.onTrackChanged(context, "バッチ曲", "歌手", null)
        // 1秒ずつ4回。最初の1回で書き、そのあとは 5秒まで書かない。
        for (step in 0..3) {
            MusicNowRepository.observe(
                context, "バッチ曲", "歌手", 240_000L, true, step * 1_000L,
                nowMs = start + step * 1_000L,
                elapsedMs = step * 1_000L
            )
        }
        val storedAfterTicks = storedSeconds(start)
        assertEquals("5秒前に何度も書いている（1秒目で書いたあと止まるはず）", 1L, storedAfterTicks)
        // メモリ上は最新。
        assertEquals(3L, MusicNowRepository.snapshot(
            context, MusicNowRepository.Period.Month(MusicNowRepository.monthKey(start))
        ).totalSeconds)
        // 停止（force）では、未保存の分も必ず書く。
        MusicNowRepository.observe(
            context, "バッチ曲", "歌手", 240_000L, false, 4_000L,
            nowMs = start + 4_000L,
            elapsedMs = 4_000L
        )
        assertEquals("停止しても書いていない", 4L, storedSeconds(start))
    }

    @Test
    fun flushingKeepsTheOtherMonths() {
        val november = timeOf(2026, 11, 20, 12)
        val december = timeOf(2026, 12, 12, 12)
        MusicNowRepository.observe(
            context, "11月の曲", "歌手X", 240_000L, true, 0L,
            nowMs = november, elapsedMs = 0L
        )
        MusicNowRepository.observe(
            context, "11月の曲", "歌手X", 240_000L, true, 1_000L,
            nowMs = november + 1_000L, elapsedMs = 1_000L
        )
        MusicNowRepository.flush(context)
        // 月をまたぐ前にセッションを閉じる（実際は曲送り・停止がここに入る）。
        MusicNowRepository.resetSessionForTest()
        MusicNowRepository.observe(
            context, "12月の曲", "歌手Y", 240_000L, true, 0L,
            nowMs = december, elapsedMs = 3_000L
        )
        MusicNowRepository.observe(
            context, "12月の曲", "歌手Y", 240_000L, true, 1_000L,
            nowMs = december + 1_000L, elapsedMs = 4_000L
        )
        MusicNowRepository.flush(context)
        val raw = context.getSharedPreferences("music_now", Context.MODE_PRIVATE)
            .getString("months", null)
        assertNotNull(raw)
        val months = JSONObject(raw!!).getJSONObject("months")
        assertTrue("11月の集計が消えた", months.has("2026-11"))
        assertTrue("12月の集計が無い", months.has("2026-12"))
        assertEquals(1L, months.getJSONObject("2026-11").getLong("seconds"))
        assertEquals(1L, months.getJSONObject("2026-12").getLong("seconds"))
    }

    private fun storedSeconds(timeMs: Long): Long {
        val raw = context.getSharedPreferences("music_now", Context.MODE_PRIVATE)
            .getString("months", null) ?: return -1L
        val months = JSONObject(raw).optJSONObject("months") ?: return -1L
        val month = months.optJSONObject(MusicNowRepository.monthKey(timeMs)) ?: return -1L
        return month.getLong("seconds")
    }

    // ---------------------------------------- 4. 診断情報のサイズ上限 --//

    @Test
    fun aHugeCrashIsSavedWithinTheLimit() {
        val huge = "x".repeat(200_000)
        assertTrue(CrashStore.save(context, "3.2.1", huge))
        val file = File(File(context.filesDir, "crash"), "last-crash.txt")
        assertTrue("ファイルが無い", file.isFile)
        assertTrue(
            "保存ファイルが上限を超えている（${file.length()} bytes）",
            file.length() <= CrashStore.MAX_SAVE_BYTES
        )
        val read = CrashStore.read(context)
        assertNotNull(read)
        assertTrue("バージョン行が壊れている", read!!.startsWith("APP_VERSION=3.2.1"))
        assertEquals("3.2.1", read.substringAfter("APP_VERSION=").substringBefore("\n"))
        assertTrue("本文が空になっている", CrashStore.body(read).isNotBlank())
        assertTrue("読み込みが上限を超えている", read.length <= CrashStore.MAX_READ_CHARS)
        assertTrue("切った印が無い", read.contains("省略"))
    }

    @Test
    fun aCorruptedCrashFileDoesNotCrash() {
        val dir = File(context.filesDir, "crash")
        assertTrue(dir.mkdirs() || dir.isDirectory)
        val file = File(dir, "last-crash.txt")
        file.writeBytes(byteArrayOf(0x00, 0xFF.toByte(), 0x7F, 0x0A, 0x01))
        // どれも例外を出さない（バージョン行が読めなければ「無い」と同じ）。
        CrashStore.read(context)
        assertFalse(CrashStore.hasPending(context, "3.2.1"))
        assertEquals("", CrashStore.body(""))
        // 壊れていても、次の保存で上書きできる。
        assertTrue(CrashStore.save(context, "3.2.1", "ok"))
        assertTrue(CrashStore.hasPending(context, "3.2.1"))
    }

    @Test
    fun checkingForACrashReadsOnlyTheVersionLine() {
        assertTrue(CrashStore.save(context, "3.2.1", "y".repeat(100_000)))
        assertTrue(CrashStore.hasPending(context, "3.2.1"))
        assertFalse("別バージョンの診断情報を出している", CrashStore.hasPending(context, "3.2.0"))
        CrashStore.markSeen(context)
        assertFalse(CrashStore.hasPending(context, "3.2.1"))
    }

    // ------------------------------------ 5. 読み込み失敗と切り詰めの区別 --//

    @Test
    fun aReadErrorIsDistinguishedFromTruncation() {
        val throwing = object : Reader() {
            override fun read(cbuf: CharArray, off: Int, len: Int): Int =
                throw IOException("broken pipe")
            override fun close() {}
        }
        val failed = SafeInput.read(throwing, 100)
        assertTrue("読み込みエラーが Failed になっていない", failed is SafeInput.ReadResult.Failed)

        val ok = SafeInput.read("abcdef".reader(), 3)
        assertTrue(ok is SafeInput.ReadResult.Ok)
        ok as SafeInput.ReadResult.Ok
        assertEquals("abc", ok.text)
        assertTrue("上限で切れたことが分からない", ok.truncated)

        val complete = SafeInput.read("abc".reader(), 3)
        complete as SafeInput.ReadResult.Ok
        assertFalse("切れていないのに truncated", complete.truncated)
    }

    @Test
    fun aSevereErrorIsNotSwallowed() {
        val oom = object : Reader() {
            override fun read(cbuf: CharArray, off: Int, len: Int): Int =
                throw OutOfMemoryError("boom")
            override fun close() {}
        }
        try {
            SafeInput.read(oom, 100)
            throw AssertionError("OutOfMemoryError を握りつぶしている")
        } catch (expected: OutOfMemoryError) {
            // そのまま上へ返る（アプリの状態が壊れている可能性があるため）。
        }
    }

    // ------------------------------- 6. 強制アップデートの対象範囲 --//

    @Test
    fun onlyVersionsBelowThreeTwoAreForced() {
        val body = "変更点\n[min: 3.2]"
        assertTrue("v3.1.4 が強制対象でない", UpdateChecker.forceRequired(body, "3.1.4"))
        assertFalse("v3.2 が強制対象になっている", UpdateChecker.forceRequired(body, "3.2"))
        assertFalse("v3.2.1 が強制対象になっている", UpdateChecker.forceRequired(body, "3.2.1"))
        // 確認用: [必須] は全旧版が対象（だから使わない）。
        assertTrue(UpdateChecker.forceRequired("[必須]", "3.2"))
    }

    @Test
    fun theDocsUseMinOnlyNotMandatory() {
        val readme = File("../README.md").readText()
        // v3.3-beta1: 版番号・強制アップデートの方針・外部設定の説明が
        // 現在の実装と一致している。
        assertTrue("README が v3.3-beta1 になっていない", readme.contains("3.3-beta2"))
        assertTrue("versionCode が 55 でない", readme.contains("versionCode = 56"))
        assertTrue("強制アップデートを使わない方針が無い", readme.contains("[必須]` を付けると"))
        assertTrue("外部設定の説明が無い", readme.contains("外部設定"))
        assertTrue("署名検証の説明が無い", readme.contains("署名"))
    }

    // ------------------------------------------------------------ helpers --//

    private fun timeOf(year: Int, month: Int, day: Int, hour: Int): Long {
        val calendar = java.util.Calendar.getInstance()
        calendar.set(year, month - 1, day, hour, 0, 0)
        calendar.set(java.util.Calendar.MILLISECOND, 0)
        return calendar.timeInMillis
    }

    private fun waitUntil(timeoutMs: Long = 4_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
    }
}
