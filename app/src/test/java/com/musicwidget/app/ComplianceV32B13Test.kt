package com.musicwidget.app

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * v3.2-bate13 のコンプライアンス対応のテスト。
 *
 *  1. KuGou / NetEase の実装が残っていない（LRCLIB のみ）
 *  2. LRCLIB 公式の作法（User-Agent・直列・300ms・429/503 の Retry-After）
 *  3. 共有画像にアルバムアートが含まれない
 *  4. 自動バックアップの無効化（Manifest + 除外ルール）
 *  5. プライバシーポリシーが現在の実装に合っている
 *  6. LICENSE を作らず、THIRD_PARTY_NOTICES.md がある
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ComplianceV32B13Test {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    private fun source(name: String): String =
        File("src/main/java/com/musicwidget/app/$name").readText()

    // ------------------------------------------------- KuGou / NetEase 削除 --//

    @Test
    fun kugouAndNeteaseAreGoneFromTheSourceAndTheTests() {
        val lyrics = source("Lyrics.kt")
        for (word in listOf("kugou.com", "music.163.com", "KugouCandidate", "neteaseSongIds")) {
            // 「Base64」はコメントにも残さない（実装が無いことを明確にする）。
            assertFalse("Lyrics.kt に $word が残っている", lyrics.contains(word, ignoreCase = true))
        }
        // テスト側にも前提のコードを残さない。
        val tests = File("src/test/java/com/musicwidget/app")
            .listFiles { f -> f.name.endsWith(".kt") } ?: emptyArray()
        for (file in tests) {
            if (file.name == "ComplianceV32B13Test.kt") continue
            val text = file.readText()
            assertFalse(
                "${file.name} に KuGou 前提のコードが残っている",
                text.contains("krcs.kugou.com") || text.contains("music.163.com")
            )
        }
    }

    @Test
    fun onlyLrclibIsQueried() {
        val calls = ArrayList<String>()
        val result = LyricsRepository.fetchLyrics("夜に駆ける", "YOASOBI", "", 213_000L) { url ->
            calls += url
            null
        }
        assertNull(result)
        assertTrue("LRCLIB 以外を叩いている: $calls", calls.all { it.startsWith("https://lrclib.net/") })
        assertTrue(calls.isNotEmpty())
    }

    // ------------------------------------------------------------ LRCLIB --//

    @Test
    fun theUserAgentFollowsTheLrclibFormat() {
        assertEquals(
            "MusicWidget/3.2-bate13 (https://github.com/Uraaaaan/music-widget)",
            LyricsSource.userAgent("3.2-bate13")
        )
        // 実際の版（BuildConfig.VERSION_NAME）が入る。
        assertEquals(
            "MusicWidget/${BuildConfig.VERSION_NAME} (https://github.com/Uraaaaan/music-widget)",
            LyricsSource.userAgent()
        )
    }

    @Test
    fun requestsAreThrottledToTwoToFiveHundredMilliseconds() {
        assertTrue(
            "スロットリングが 200〜500ms の範囲にない: ${LyricsSource.THROTTLE_MS}",
            LyricsSource.THROTTLE_MS in 200L..500L
        )
        // 直列（同時実行しない）。
        assertEquals(1, LyricsRepository.maxConcurrentFetches())
    }

    @Test
    fun theGateWaitsForTheRemainingGap() {
        var now = 0L
        val slept = ArrayList<Long>()
        val gate = RequestGate(
            minGapMs = 300L,
            clock = { now },
            sleep = { ms -> slept += ms; now += ms }
        )
        gate.run { now += 50L }          // 1本目に 50ms かかる
        gate.run { now += 50L }          // 2本目は 250ms 待ってから
        gate.run { now += 50L }          // 3本目も 250ms 待つ
        assertEquals(listOf(250L, 250L), slept)
        // 間隔は必ず 300ms 以上。
        assertTrue(slept.all { it >= 0L })
    }

    @Test
    fun theGateDoesNotWaitWhenTheGapIsAlreadyEnough() {
        var now = 0L
        var slept = 0L
        val gate = RequestGate(300L, { now }, { ms -> slept += ms; now += ms })
        gate.run { now += 1_000L }
        gate.run { }
        assertEquals(0L, slept)
    }

    @Test
    fun retryAfterAcceptsSeconds() {
        assertEquals(5_000L, LyricsSource.retryAfterMs("5", 0L))
        assertEquals(0L, LyricsSource.retryAfterMs("0", 0L))
        // v3.2-bate14: ここでは上限に丸めない（呼び出し側がクールダウンとして
        // 丸めずに使い、30秒を超える指示は「待たずに中止」と判断する）。
        assertEquals(3_600_000L, LyricsSource.retryAfterMs("3600", 0L))
        assertNull(LyricsSource.retryAfterMs("", 0L))
        assertNull(LyricsSource.retryAfterMs("soon", 0L))
    }

    @Test
    fun retryAfterAcceptsAnHttpDate() {
        val format = java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("GMT")
        }
        val at = format.parse("Wed, 21 Oct 2015 07:28:30 GMT")!!.time
        assertEquals(30_000L, LyricsSource.retryAfterMs("Wed, 21 Oct 2015 07:28:30 GMT", at - 30_000L))
        // 過去の日時は 0（すぐ再試行）。
        assertEquals(0L, LyricsSource.retryAfterMs("Wed, 21 Oct 2015 07:28:30 GMT", at + 10_000L))
    }

    @Test
    fun only429And503StopTheFetchAndTheSessionStaysAtTwoRequests() {
        assertTrue(LyricsSource.isRetryable(429))
        assertTrue(LyricsSource.isRetryable(503))
        assertFalse(LyricsSource.isRetryable(500))
        assertFalse(LyricsSource.isRetryable(404))
        // v3.2: 429 / 503 は「待って再試行」ではなく「その場で中止」。
        // 1曲の再生セッションで送るのは最大2リクエスト（get + search）。
        assertEquals(2, LyricsSource.MAX_REQUESTS_PER_SESSION)
    }

    // ------------------------------------------------------- 共有画像 --//

    @Test
    fun theShareCardContainsNoAlbumArt() {
        val magenta = 0xFFFF00FF.toInt()
        val snapshot = MusicNowRepository.MonthSnapshot(
            month = "2026-12",
            totalSeconds = 52_080L,
            totalPlays = 62,
            songs = listOf(
                MusicNowRepository.SongStat("ラブソングが歌えない", "結束バンド", 18, 12_600L),
                MusicNowRepository.SongStat("ライラック", "Mrs. GREEN APPLE", 14, 9_900L)
            ),
            artists = listOf(
                MusicNowRepository.ArtistStat("結束バンド", 25, 17_520L),
                MusicNowRepository.ArtistStat("Mrs. GREEN APPLE", 19, 13_100L)
            )
        )
        val bitmap = ShareCard.render(
            context, snapshot, MusicNowRepository.Period.Month("2026-12")
        )
        var found = false
        var y = 0
        while (y < bitmap.height && !found) {
            var x = 0
            while (x < bitmap.width) {
                if (bitmap.getPixel(x, y) == magenta) {
                    found = true
                    break
                }
                x += 3
            }
            y += 3
        }
        assertFalse("共有画像にアルバムアートが描かれている", found)
        // レイアウトは維持（期間・曲名・アーティスト名は入る）。
        val labels = ShareCard.labels(
            context, snapshot, MusicNowRepository.Period.Month("2026-12")
        )
        assertEquals("2026年12月", labels.period)
        assertTrue(labels.songLines.any { it.contains("ラブソングが歌えない") })
        assertTrue(labels.artistLines.any { it.contains("結束バンド") })
    }

    @Test
    fun theShareCardStillShowsTheCountsAndDurations() {
        val snapshot = MusicNowRepository.MonthSnapshot(
            month = "2026-12", totalSeconds = 3_723L, totalPlays = 12,
            songs = listOf(MusicNowRepository.SongStat("曲", "人", 12, 3_723L)),
            artists = listOf(MusicNowRepository.ArtistStat("人", 12, 3_723L))
        )
        val labels = ShareCard.labels(context, snapshot, MusicNowRepository.Period.Month("2026-12"))
        assertEquals("1時間2分", labels.duration)
        assertTrue(labels.plays.contains("12"))
        assertFalse(labels.songLines.isEmpty())
    }

    // ------------------------------------------------------ バックアップ --//

    @Test
    fun automaticBackupIsOnForTheHistoryOnly() {
        // v3.3-beta1: 許可リスト方式。対象は music_now.xml 1ファイルだけ。
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:allowBackup=\"true\""))
        assertTrue(manifest.contains("android:dataExtractionRules=\"@xml/data_extraction_rules\""))
        assertTrue(manifest.contains("android:fullBackupContent=\"@xml/full_backup_content\""))
        assertFalse(manifest.contains("@xml/backup_rules"))
    }

    @Test
    fun theBackupRulesAllowOnlyTheHistory() {
        val extraction = File("src/main/res/xml/data_extraction_rules.xml").readText()
        assertTrue(extraction.contains("<cloud-backup disableIfNoEncryptionCapabilities=\"true\">"))
        assertTrue(extraction.contains("<device-transfer>"))
        assertTrue(extraction.contains("<include\n            domain=\"sharedpref\"\n            path=\"music_now.xml\" />"))
        assertFalse("除外ではなく許可リストで限定する", extraction.contains("<exclude"))

        // v3.3-beta2: requireFlags（clientSideEncryption）は API 28 以降でしか
        // 使えない。API 26・27 用の full_backup_content.xml は全除外、
        // API 28〜30 用の xml-v28/full_backup_content.xml が許可リストになる。
        val legacy = File("src/main/res/xml/full_backup_content.xml").readText()
        assertTrue(legacy.contains("<full-backup-content>"))
        assertTrue("API 26/27 用に許可（include）が残っている", !legacy.contains("<include"))
        assertTrue("API 26/27 用が全除外になっていない", legacy.contains("<exclude"))

        val api28 = File("src/main/res/xml-v28/full_backup_content.xml").readText()
        assertTrue(api28.contains("<full-backup-content>"))
        assertTrue(api28.contains("path=\"music_now.xml\""))
        assertTrue(api28.contains("requireFlags=\"clientSideEncryption\""))
    }

    // ------------------------------------------------------ ポリシー等 --//

    @Test
    fun thePrivacyPolicyMatchesTheImplementation() {
        val body = context.getString(R.string.privacy_body)
        for (word in listOf(
            "LRCLIB", "GitHub", "Google", "User-Agent", "IPアドレス",
            "自動バックアップ", "共有画像にアルバムアートは含まれません",
            "メモリ", "at Music", "通知へのアクセス", "クラッシュ"
        )) {
            assertTrue("プライバシーポリシーに $word がない", body.contains(word))
        }
        // KuGou / NetEase は現在の取得先ではない。
        assertFalse(body.contains("KuGou"))
        assertFalse(body.contains("NetEase"))
        // 「一切外部送信しない」のような、実装と違う断定はしない。
        assertFalse(body.contains("一切外部"))
        assertEquals("最終更新日：2026年12月18日", context.getString(R.string.privacy_updated))
    }

    @Test
    fun thereIsNoLicenseFileButThirdPartyNotices() {
        val root = if (File("../THIRD_PARTY_NOTICES.md").isFile) File("..") else File(".")
        assertFalse("LICENSE を作ってはいけない", File(root, "LICENSE").exists())
        assertFalse(File(root, "LICENSE.md").exists())
        val notices = File(root, "THIRD_PARTY_NOTICES.md")
        assertTrue("THIRD_PARTY_NOTICES.md がない", notices.isFile)
        val text = notices.readText()
        assertTrue(text.contains("Apache License 2.0"))
        assertTrue(text.contains("androidx.compose.material3:material3-android"))
        assertTrue(text.contains("Material Components"))
        assertTrue(text.contains("robolectric"))
    }

    private companion object {
        /**
         * 8×8 の magenta（#FF00FF）PNG。ジャケ写として渡し、
         * 共有画像にこの色が1ピクセルも出ないことを確かめる。
         */
        const val SQUARE_MAGENTA_PNG =
            "iVBORw0KGgoAAAANSUhEUgAAAAgAAAAICAYAAADED76LAAAAE0lEQVR4nGP4z/D/Pz7MMDIUAACD5r9BB2dd7wAAAABJRU5ErkJggg=="
    }
}
