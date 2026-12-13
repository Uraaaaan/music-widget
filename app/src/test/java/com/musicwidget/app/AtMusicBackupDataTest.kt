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

/**
 * v3.2.2: 引き継ぎのデータ（エクスポート / インポート）のテスト。
 *
 * 仕様書の「データ」9項目を、画面を出さずに確かめる。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AtMusicBackupDataTest {

    private lateinit var context: Context
    private val base = 1_797_000_000_000L

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        WidgetPrefs.reset(context)
    }

    @After
    fun tearDown() {
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        WidgetPrefs.reset(context)
    }

    /** 曲を [seconds] 秒ぶん聴いたことにする（1秒ごとの観測ではなく1回で）。 */
    private fun listen(title: String, artist: String, seconds: Long, atMs: Long, duration: Long = 200_000L) {
        MusicNowRepository.observe(
            context, title, artist, duration,
            isPlaying = true,
            positionMs = 0,
            nowMs = atMs,
            elapsedMs = 0,
            positionUpdatedAtMs = 0
        )
        MusicNowRepository.observe(
            context, title, artist, duration,
            isPlaying = true,
            positionMs = seconds * 1000,
            nowMs = atMs + seconds * 1000,
            elapsedMs = seconds * 1000,
            positionUpdatedAtMs = 0
        )
    }

    @Test
    fun aNormalHistorySurvivesExportAndImport() {
        val at = base
        listen("夜に駆ける", "YOASOBI", 20, at)
        listen("夜に駆ける", "YOASOBI", 18, at + 25_000)
        listen("アイドル", "YOASOBI", 16, at + 50_000)
        MusicNowRepository.flush(context)
        val month = MusicNowRepository.monthKey(at)
        val before = MusicNowRepository.snapshot(
            context, MusicNowRepository.Period.Month(month)
        )
        assertTrue("集計が空", before.totalSeconds >= 50)

        val daysBefore = MusicNowRepository.recentDays(context, 7, at + 50_000)
        val exported = MusicNowRepository.exportForTransfer(context)
        // 置き換え（一度消してから、同じデータを入れる）。
        MusicNowRepository.clear(context)
        assertTrue(MusicNowRepository.importForTransfer(context, exported.monthsJson, exported.lastActiveMonth))

        val after = MusicNowRepository.snapshot(
            context, MusicNowRepository.Period.Month(month)
        )
        assertEquals(before.totalSeconds, after.totalSeconds)
        assertEquals(before.totalPlays, after.totalPlays)
        assertEquals(before.songs.map { it.title to it.plays }, after.songs.map { it.title to it.plays })
        assertEquals(before.songs.map { it.seconds }, after.songs.map { it.seconds })
        assertEquals(before.artists.map { it.artist to it.plays }, after.artists.map { it.artist to it.plays })
        // 日別（グラフ用）も同じ。
        assertEquals(
            daysBefore.map { it.seconds },
            MusicNowRepository.recentDays(context, 7, at + 50_000).map { it.seconds }
        )
        // 曲ごとの持ち越し（pending / carryMs）も JSON に残っている。
        assertTrue(exported.monthsJson.contains("\"pending\""))
        assertTrue(exported.monthsJson.contains("\"carryMs\""))
        assertTrue(exported.monthsJson.contains("\"days\""))
    }

    @Test
    fun anEmptyHistoryExportsAndImports() {
        val exported = MusicNowRepository.exportForTransfer(context)
        val root = JSONObject(exported.monthsJson)
        assertEquals(1, root.getInt("v"))
        assertEquals(0, root.getJSONObject("months").length())
        assertTrue(MusicNowRepository.importForTransfer(context, exported.monthsJson, null))
        assertTrue(MusicNowRepository.archivedMonths(context).isEmpty())
    }

    @Test
    fun dataFromTheLastFiveSecondsIsFlushedIntoTheBackup() {
        listen("曲A", "歌手A", 6, base)
        // 5秒の保存間隔のうちに、さらに2秒。ディスクにはまだ書かれていない。
        listen("曲A", "歌手A", 2, base + 8_000)
        val exported = MusicNowRepository.exportForTransfer(context)
        val months = JSONObject(exported.monthsJson).getJSONObject("months")
        val month = months.getJSONObject(MusicNowRepository.monthKey(base))
        assertEquals("未保存の2秒が入っていない", 8L, month.getLong("seconds"))
    }

    @Test
    fun theInMemoryCacheIsRefreshedByImport() {
        listen("古い曲", "古い歌手", 20, base)
        MusicNowRepository.flush(context)
        val month = MusicNowRepository.monthKey(base)
        assertEquals(
            1,
            MusicNowRepository.snapshot(context, MusicNowRepository.Period.Month(month)).totalPlays
        )

        val newHistory = """{"v":1,"months":{"$month":{"seconds":999,"plays":7,"last":0,""" +
            """"songs":[{"title":"新しい曲","artist":"新しい歌手","plays":7,"seconds":999,"pending":0,"carryMs":0}],""" +
            """"artists":[{"name":"新しい歌手","plays":7,"seconds":999}],"days":{}}}}"""
        assertTrue(MusicNowRepository.importForTransfer(context, newHistory, month))

        // prefs を読み直さなくても、インポート後の値がすぐ返る（古いキャッシュを見ない）。
        val after = MusicNowRepository.snapshot(context, MusicNowRepository.Period.Month(month))
        assertEquals(7, after.totalPlays)
        assertEquals(999L, after.totalSeconds)
        assertEquals("新しい曲", after.songs.first().title)
    }

    @Test
    fun theCountingSessionIsResetAfterImport() {
        listen("曲A", "歌手A", 20, base)
        val (key, seconds, counted) = MusicNowRepository.sessionSnapshot()
        assertNotNull(key)
        assertTrue(seconds > 0)
        assertTrue(counted)
        val exported = MusicNowRepository.exportForTransfer(context)
        assertTrue(
            MusicNowRepository.importForTransfer(
                context, exported.monthsJson, exported.lastActiveMonth
            )
        )
        assertEquals(Triple(null, 0L, false), MusicNowRepository.sessionSnapshot())
    }

    @Test
    fun invalidJsonAndMonthKeysAreRejected() {
        listen("守る曲", "守る歌手", 20, base)
        MusicNowRepository.flush(context)
        val month = MusicNowRepository.monthKey(base)
        val before = MusicNowRepository.snapshot(context, MusicNowRepository.Period.Month(month))

        val broken = listOf(
            "not json",
            """{"v":1,"months":{"2026-13":{"seconds":1,"plays":1,"songs":[],"artists":[],"days":{}}}}""",
            """{"v":1,"months":{"26-01":{"seconds":1,"plays":1,"songs":[],"artists":[],"days":{}}}}""",
            """{"v":1,"months":{"2026-01":{"seconds":-5,"plays":1,"songs":[],"artists":[],"days":{}}}}""",
            """{"v":1,"months":[]}"""
        )
        for (json in broken) {
            assertFalse("不正な JSON を保存してしまった: $json", MusicNowRepository.importForTransfer(context, json, null))
        }
        val after = MusicNowRepository.snapshot(context, MusicNowRepository.Period.Month(month))
        assertEquals(before.totalSeconds, after.totalSeconds)
        assertEquals(before.totalPlays, after.totalPlays)
    }

    @Test
    fun aFailedImportKeepsTheOriginalHistory() {
        listen("守る曲", "守る歌手", 20, base)
        MusicNowRepository.flush(context)
        val month = MusicNowRepository.monthKey(base)
        val before = MusicNowRepository.snapshot(context, MusicNowRepository.Period.Month(month))
        // 認証に失敗する（＝壊れた）バックアップを読み込もうとした場合と同じ経路。
        val badJson = """{"v":1,"months":{"$month":{"seconds":-1,"plays":-1,"songs":[],"artists":[],"days":{}}}}"""
        assertFalse(MusicNowRepository.importForTransfer(context, badJson, null))
        val after = MusicNowRepository.snapshot(context, MusicNowRepository.Period.Month(month))
        assertEquals(before.totalSeconds, after.totalSeconds)
        assertEquals(before.totalPlays, after.totalPlays)
        assertTrue(after.totalPlays > 0)
    }

    @Test
    fun copyingTheHistoryDoesNotChangeTheCollectSetting() {
        WidgetPrefs.setAtMusicEnabled(context, true)
        val exported = MusicNowRepository.exportForTransfer(context)
        assertTrue(MusicNowRepository.importForTransfer(context, exported.monthsJson, null))
        assertTrue(WidgetPrefs.atMusicEnabled(context))
    }

    @Test
    fun theBackupJsonContainsOnlyTheHistory() {
        listen("曲A", "歌手A", 20, base)
        val snapshot = MusicNowRepository.exportForTransfer(context)
        val json = AtMusicBackup.buildJson(snapshot.monthsJson, snapshot.lastActiveMonth, base)
        val parsed = AtMusicBackup.parse(json)
        assertEquals(AtMusicBackup.APP_ID, JSONObject(json).getString("appId"))
        assertEquals(1, JSONObject(json).getInt("schemaVersion"))
        assertEquals(snapshot.monthsJson, parsed.monthsJson)
        assertEquals(snapshot.lastActiveMonth, parsed.lastActiveMonth)
        // ウィジェット設定・テーマ・歌詞・最後に再生した曲・クラッシュの文字列は入らない。
        val keys = JSONObject(json).keys().asSequence().toSet()
        assertEquals(setOf("appId", "schemaVersion", "exportedAt", "sourceVersion", "history"), keys)
        assertFalse(json.contains("stock_gradient"))
        assertFalse(json.contains("app_theme"))
        assertFalse(json.contains("lyrics"))
        assertFalse(json.contains("crash"))
    }

    @Test
    fun anUnsupportedSchemaVersionIsRejected() {
        val snapshot = MusicNowRepository.exportForTransfer(context)
        val json = JSONObject(
            AtMusicBackup.buildJson(snapshot.monthsJson, snapshot.lastActiveMonth)
        ).put("schemaVersion", 2).toString()
        assertTrue(runCatching { AtMusicBackup.parse(json) }.isFailure)
        // 別アプリの JSON も読み込まない。
        val otherApp = JSONObject(
            AtMusicBackup.buildJson(snapshot.monthsJson, snapshot.lastActiveMonth)
        ).put("appId", "com.example.other").toString()
        assertTrue(runCatching { AtMusicBackup.parse(otherApp) }.isFailure)
    }

    @Test
    fun lastActiveMonthMustBeNullOrAValidMonth() {
        val snapshot = MusicNowRepository.exportForTransfer(context)
        val bad = JSONObject(
            AtMusicBackup.buildJson(snapshot.monthsJson, snapshot.lastActiveMonth)
        ).getJSONObject("history").put("lastActiveMonth", "2026-13").toString()
        assertTrue(runCatching { AtMusicBackup.parse(bad) }.isFailure)
        val nullMonth = AtMusicBackup.buildJson(snapshot.monthsJson, null)
        assertNull(AtMusicBackup.parse(nullMonth).lastActiveMonth)
    }
}
