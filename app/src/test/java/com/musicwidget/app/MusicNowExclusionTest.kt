package com.musicwidget.app

import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * v3.3.2: at Music の「特定の曲を集計から除外」。
 *
 * 保存データ（`music_now`）は消さず、読み出すときに外すだけ。
 * そのため「除外 → 表示と合計から消える」「戻す → 元の数字に戻る」
 * 「完全初期化で除外リストも消える」を、実際の集計で確かめる。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MusicNowExclusionTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        WidgetPrefs.reset(context)
        MusicNowExclusions.resetForTest(context)
    }

    @After
    fun tearDown() {
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        WidgetPrefs.reset(context)
        MusicNowExclusions.resetForTest(context)
    }

    /** 20秒ずつ聴いた曲を作る（1回に数える）。 */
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

    @Test
    fun excludingOneSongRemovesItFromTheRankingAndTheTotals() {
        listen("曲A", "歌手A")
        listen("曲B", "歌手B")
        val before = snapshot()
        assertEquals("2曲が集計されていない: ${before.songs}", 2, before.songs.size)
        val secondsBefore = before.totalSeconds
        val playsBefore = before.totalPlays

        assertTrue(MusicNowExclusions.exclude(context, "曲A", "歌手A"))
        val after = snapshot()
        assertFalse("除外した曲が残っている", after.songs.any { it.title == "曲A" })
        assertTrue("ほかの曲まで消えた", after.songs.any { it.title == "曲B" })
        val songA = before.songs.first { it.title == "曲A" }
        assertEquals(
            "合計の回数から除外分を引いていない",
            playsBefore - songA.plays,
            after.totalPlays
        )
        assertEquals(
            "合計の再生時間から除外分を引いていない",
            secondsBefore - songA.seconds,
            after.totalSeconds
        )
        // 保存データは消していない（除外を外せば戻る）。
        assertTrue(MusicNowRepository.hasStoredData(context))
    }

    @Test
    fun restoringTheSongBringsBackTheExactNumbers() {
        listen("曲A", "歌手A")
        listen("曲B", "歌手B")
        val before = snapshot()
        MusicNowExclusions.exclude(context, "曲A", "歌手A")
        assertTrue(snapshot().totalSeconds < before.totalSeconds)
        val key = MusicNowExclusions.entries(context).first().key
        assertTrue(MusicNowExclusions.restore(context, key))
        val after = snapshot()
        assertEquals("戻したのに回数が違う", before.totalPlays, after.totalPlays)
        assertEquals("戻したのに再生時間が違う", before.totalSeconds, after.totalSeconds)
        assertTrue(after.songs.any { it.title == "曲A" })
        assertTrue(MusicNowExclusions.entries(context).isEmpty())
    }

    @Test
    fun theSameSongIsNeverAddedTwiceAndCanBeExcludedByKey() {
        listen("曲A", "歌手A")
        assertTrue(MusicNowExclusions.exclude(context, "曲A", "歌手A"))
        assertFalse("同じ曲を二重に足した", MusicNowExclusions.exclude(context, "曲A", "歌手A"))
        assertFalse("大文字・小文字を区別して別の曲にした", MusicNowExclusions.exclude(context, "曲a", "歌手a"))
        assertEquals(1, MusicNowExclusions.entries(context).size)
        assertTrue(MusicNowExclusions.isExcluded(context, "曲A", "歌手A"))
    }

    @Test
    fun restoreAllClearsEveryExclusion() {
        listen("曲A", "歌手A")
        listen("曲B", "歌手B")
        listen("曲C", "歌手C")
        MusicNowExclusions.exclude(context, "曲A", "歌手A")
        MusicNowExclusions.exclude(context, "曲B", "歌手B")
        assertEquals(2, MusicNowExclusions.entries(context).size)
        assertTrue(MusicNowExclusions.restoreAll(context))
        assertTrue(MusicNowExclusions.entries(context).isEmpty())
        assertEquals(3, snapshot().songs.size)
        assertFalse("空のときに true を返した", MusicNowExclusions.restoreAll(context))
    }

    @Test
    fun theStateExposesTheExclusionActionsForTheScreens() {
        listen("曲A", "歌手A")
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val state = AppState(activity)
        state.excludeMusicNowTrack("曲A", "歌手A")
        assertEquals(1, state.musicNowExcluded().size)
        assertFalse(snapshot().songs.any { it.title == "曲A" })
        state.restoreAllMusicNowTracks()
        assertTrue(state.musicNowExcluded().isEmpty())
        assertTrue(snapshot().songs.any { it.title == "曲A" })
    }

    @Test
    fun aFullResetAlsoClearsTheExclusionList() {
        listen("曲A", "歌手A")
        MusicNowExclusions.exclude(context, "曲A", "歌手A")
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val state = AppState(activity)
        state.fullReset()
        assertTrue("完全初期化で除外リストが残った", MusicNowExclusions.entries(context).isEmpty())
    }

    @Test
    fun theExclusionListIsNotPartOfTheBackupOrTransfer() {
        // 自動バックアップの対象は music_now だけ（除外リストは別の保存領域）。
        val extract = File("src/main/res/xml/data_extraction_rules.xml").readText()
        assertFalse("除外リストが自動バックアップの対象に入っている", extract.contains("music_now_excluded"))
        val full = File("src/main/res/xml/full_backup_content.xml").readText()
        assertFalse(full.contains("music_now_excluded"))
        // 引き継ぎの JSON にも入れない（履歴だけを渡す）。
        val backup = File("src/main/java/com/musicwidget/app/AtMusicBackup.kt").readText()
        assertFalse("引き継ぎに除外リストを入れている", backup.contains("music_now_excluded"))
        // 画面と設定に導線がある。
        val screen = File("src/main/java/com/musicwidget/app/MusicNowScreen.kt").readText()
        assertTrue("トップ曲から除外できない", screen.contains("state.excludeMusicNowTrack(target.title, target.artist)"))
        val settings = File("src/main/java/com/musicwidget/app/SettingsScreens.kt").readText()
        assertTrue("設定に解除の一覧が無い", settings.contains("AtMusicExcludedCard(state)"))
        assertNotNull(MusicNowExclusions.entries(context))
    }
}
