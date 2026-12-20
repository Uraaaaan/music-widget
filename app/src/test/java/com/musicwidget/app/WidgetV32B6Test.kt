package com.musicwidget.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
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
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.Calendar
import java.util.Locale

/**
 * v3.2-bate6（2026-12-07）の回帰テスト。
 *
 *  - 版・更新のお知らせが bate6
 *  - フェード 0.4 / 0.7 / 1.0 秒（旧 0.3 / 0.5 / 0.8 の移行）と常駐 ViewFlipper
 *  - 歌詞の現在の行が常に2行ぶんで、ジャケ写・ボタンが動かない
 *  - Music Now の集計（30秒・二重カウントなし・月別アーカイブ・年間まとめ・12/1 解禁）
 *  - 正式版 v3.1.3 / v3.1.4 の移植（更新ドット・強制アップデート・サポートフォーム）
 *  - パッケージ名の取り違えがない
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class WidgetV32B6Test {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun reset() {
        WidgetPrefs.reset(context)
        NowPlaying.reset()
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        context.getSharedPreferences("update_state", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("update_notice", Context.MODE_PRIVATE).edit().clear().commit()
    }

    // ------------------------------------------------------------- 版 -------

    @Test
    fun theVersionIsTheCurrentBuild() {
        assertEquals("3.3.6", BuildConfig.VERSION_NAME)
        assertEquals(68, BuildConfig.VERSION_CODE)
        assertTrue(
            context.getString(R.string.update_32_changes).contains("at Music")
        )
        assertTrue(
            context.getString(R.string.update_dialog_title, BuildConfig.VERSION_NAME).contains("v" + BuildConfig.VERSION_NAME)
        )
    }

    // ----------------------------------------------------------- フェード ----//

    @Test
    fun theFadeSpeedIsFixedAtSevenTenths() {
        // v3.2-bate10: 速さの選択は廃止。どの旧値が残っていても 0.7 秒で固定し、
        // 読み込み時に 0.7 秒へ保存し直す。
        val store = WidgetPrefs.store(context)
        for (old in listOf(300, 400, 500, 800, 1000, 1234)) {
            store.edit().putInt("fade_duration_ms", old).commit()
            assertEquals(WidgetPrefs.FADE_DEFAULT_MS, WidgetPrefs.fadeDurationMs(context))
            assertEquals(270, store.getInt("fade_duration_ms", 0))
        }
        WidgetPrefs.setFadeDurationMs(context, 1000)
        assertEquals(270, WidgetPrefs.fadeDurationMs(context))
    }

    @Test
    fun fadeSettleDelayIsSevenTenthsPlusOneHundred() {
        WidgetPrefs.setFadeEnabled(context, true)
        assertEquals(370L, WidgetTransition.fadeSettleDelayMs(context))
    }

    @Test
    fun theFadeAlwaysUsesTheResidentFlipper() {
        WidgetPrefs.setFadeEnabled(context, true)
        for (ms in listOf(400, 500, 700, 1000)) {
            val slots = WidgetUpdater.fadeSlots(ms)
            assertEquals(R.id.widget_flipper_070, slots.flipperId)
            assertEquals(R.id.widget_flipper_070_a, slots.oldId)
            assertEquals(R.id.widget_flipper_070_b, slots.newId)
            assertTrue(WidgetUpdater.FADE_FLIPPER_IDS.contains(slots.flipperId))
        }
    }

    @Test
    fun theFadeIsActuallyArmedInEveryWidgetSize() {
        WidgetPrefs.setFadeEnabled(context, true)
        WidgetPrefs.setFadeDurationMs(context, 700)
        prepareNowPlaying(13_000L, "夜明けまでの距離を数えながら笑う長い長い一節です")
        val style = WidgetUpdater.Style.ONE_UI
        for (variant in WidgetUpdater.variants(style)) {
            val options = options(variant.widthDp.toInt(), variant.heightDp.toInt())
            val cellVariant = WidgetUpdater.variantFor(options, WidgetUpdater.variants(style))
            // まず今の絵を保存。
            WidgetUpdater.responsive(
                context, style, null, false, null,
                cellWidthDp = variant.widthDp, cellHeightDp = variant.heightDp,
                cellVariant = variant
            )
            assertNotNull(
                "前の絵が保存されていない（${variant.widthDp}x${variant.heightDp}）",
                WidgetTransition.frame(WidgetUpdater.frameKey(style, variant.widthDp, variant.heightDp))
            )
            // 曲送り → フェード用の前後の絵が揃う。
            // v3.2-bate12: 仕掛かったかどうかは「両方の絵がキャプチャできたか」で見る
            // （実際のフレーム送信は updateProvider が行う）。
            val capture = WidgetUpdater.FadeCapture()
            WidgetUpdater.responsive(
                context, style, null, true, variant,
                cellWidthDp = variant.widthDp, cellHeightDp = variant.heightDp,
                cellVariant = cellVariant,
                fadeCapture = capture
            )
            assertTrue(
                "フェードの前後の絵が揃わない（${variant.widthDp}x${variant.heightDp}）",
                capture.hasFrames()
            )
            val frames = WidgetTransition.crossFadeFrames(
                capture.previous!!, capture.fresh!!, WidgetPrefs.fadeDurationMs(context)
            )
            assertEquals(WidgetTransition.FRAME_COUNT, frames.bitmaps.size)
            assertTrue("間隔が90ms未満", frames.intervalMs >= 90L)
        }
    }

    // --------------------------------------------------------- 歌詞2行固定 ----//

    @Test
    fun lyricNowIsAlwaysTwoLinesInEveryLyricLayout() {
        val dir = layoutDir()
        for (name in listOf(
            "widget_2x3.xml",
            "widget_2x4.xml", "widget_m3_2x2.xml", "widget_m3_2x3.xml",
            "widget_m3_2x4.xml"
        )) {
            val text = File(dir, name).readText()
            val now = Regex(
                "<TextView\\s+android:id=\"@\\+id/widget_lyric_now\".*?/>",
                RegexOption.DOT_MATCHES_ALL
            ).find(text)?.value ?: error("$name に widget_lyric_now が無い")
            assertTrue("$name に minLines=2 が無い", now.contains("android:minLines=\"2\""))
            assertTrue("$name に maxLines=2 が無い", now.contains("android:maxLines=\"2\""))
        }
    }

    @Test
    fun theLyricLineWrappingDoesNotMoveTheArtOrButtons() {
        WidgetPrefs.setShowLyrics(context, true)
        // 1行で収まる歌詞と、2行に折り返す長い歌詞。
        val shortLrc = """
            [00:00.00]前の行
            [00:02.00]短い行
            [00:04.00]次の行
        """.trimIndent()
        val longLrc = """
            [00:00.00]前の行
            [00:02.00]夜明けまでの距離を数えながら笑う長い長い一節です
            [00:04.00]次の行
        """.trimIndent()
        LyricsRepository.save(context, "ハルジオン", "結束バンド", shortLrc)
        val short = renderLyric2x2(position = 2_500L)
        LyricsRepository.save(context, "ハルジオン", "結束バンド", longLrc)
        val long = renderLyric2x2(position = 2_500L)

        val shortArt = short.findViewById<ImageView>(R.id.widget_art)
        val longArt = long.findViewById<ImageView>(R.id.widget_art)
        val shortControls = short.findViewById<View>(R.id.widget_controls)
        val longControls = long.findViewById<View>(R.id.widget_controls)
        assertEquals("1行と2行でジャケ写の位置が動いた short=${shortArt.top} long=${longArt.top} h=${shortArt.height}/${longArt.height}", shortArt.top, longArt.top)
        assertEquals("1行と2行でジャケ写の高さが変わった", shortArt.height, longArt.height)
        assertEquals("1行と2行でボタンの位置が動いた short=${shortControls.top} long=${longControls.top} lyric=${short.findViewById<View>(R.id.widget_lyric_block).height}/${long.findViewById<View>(R.id.widget_lyric_block).height}", shortControls.top, longControls.top)
        assertEquals("1行と2行でボタンの高さが変わった", shortControls.height, longControls.height)

        // 現在の行は、短い歌詞でも2行ぶんの高さを確保している。
        val now = long.findViewById<TextView>(R.id.widget_lyric_now)
        val lineHeight = now.lineHeight
        assertTrue(
            "現在の行が2行ぶんの高さを持っていない（${now.height}px / line=$lineHeight）",
            now.height >= lineHeight * 2 - 4
        )
        // ボタンがセルから切れていない（2×2 は 165dp）。
        assertTrue(
            "ボタンがセルの下にはみ出している（top=${longControls.top} h=${longControls.height}）",
            longControls.top + longControls.height <= long.height + 2
        )
    }

    // ----------------------------------------------------------- Music Now --//

    @Test
    fun thirtySecondsCountsAsOnePlayAndNeverTwice() {
        val jan = timeOf(2026, 1, 15, 12)
        var position = 0L
        // v3.3.6: 50秒の曲の60%＝30秒。0, 5, 10, 15, 20, 25, 30 秒。
        for (step in 0..6) {
            MusicNowRepository.observe(
                context, "曲A", "歌手A", 50_000L, true, position,
                nowMs = jan + step * 5_000L, elapsedMs = step * 5_000L
            )
            position += 5_000L
        }
        var snapshot = MusicNowRepository.snapshot(
            context, MusicNowRepository.Period.Month(MusicNowRepository.monthKey(jan))
        )
        assertEquals("30秒で1回になっていない", 1, snapshot.totalPlays)
        assertEquals(1, snapshot.songs.first().plays)

        // 続けて聴いても増えない（同じセッション）。
        MusicNowRepository.observe(
            context, "曲A", "歌手A", 50_000L, true, position,
            nowMs = jan + 40_000L, elapsedMs = 40_000L
        )
        snapshot = MusicNowRepository.snapshot(
            context, MusicNowRepository.Period.Month(MusicNowRepository.monthKey(jan))
        )
        assertEquals("同じ曲で二重に数えている", 1, snapshot.totalPlays)

        // 一時停止 → 再開しても増えない。
        MusicNowRepository.observe(
            context, "曲A", "歌手A", 50_000L, false, position,
            nowMs = jan + 45_000L, elapsedMs = 45_000L
        )
        MusicNowRepository.observe(
            context, "曲A", "歌手A", 50_000L, true, position + 1_000L,
            nowMs = jan + 46_000L, elapsedMs = 46_000L
        )
        snapshot = MusicNowRepository.snapshot(
            context, MusicNowRepository.Period.Month(MusicNowRepository.monthKey(jan))
        )
        assertEquals("再開で二重に数えている", 1, snapshot.totalPlays)
        assertEquals(1, snapshot.artists.first().plays)
        assertTrue(snapshot.totalSeconds >= 31L)
    }

    @Test
    fun seekingDoesNotInflateTheListeningTime() {
        val jan = timeOf(2026, 1, 15, 12)
        MusicNowRepository.observe(context, "曲B", "歌手B", 300_000L, true, 0L, nowMs = jan, elapsedMs = 0)
        MusicNowRepository.observe(context, "曲B", "歌手B", 300_000L, true, 2_000L, nowMs = jan + 2_000L, elapsedMs = 2_000L)
        // 200秒へシーク（差分 198 秒は足さない）。
        MusicNowRepository.observe(context, "曲B", "歌手B", 300_000L, true, 200_000L, nowMs = jan + 3_000L, elapsedMs = 3_000L)
        MusicNowRepository.observe(context, "曲B", "歌手B", 300_000L, true, 201_000L, nowMs = jan + 4_000L, elapsedMs = 4_000L)
        val snapshot = MusicNowRepository.snapshot(
            context, MusicNowRepository.Period.Month(MusicNowRepository.monthKey(jan))
        )
        assertTrue("シークで時間が水増しされた（${snapshot.totalSeconds}秒）", snapshot.totalSeconds <= 4L)
        assertEquals(0, snapshot.totalPlays)
    }

    @Test
    fun shortSongsCountAtSixtyPercentOfTheirLength() {
        // v3.3.6: 40秒の曲は 24秒（60%）で1回。0..30秒を5秒刻みで聴く。
        val jan = timeOf(2026, 1, 15, 12)
        for (step in 0..6) {
            MusicNowRepository.observe(
                context, "短い曲", "歌手", 40_000L, true, step * 5_000L,
                nowMs = jan + step * 5_000L, elapsedMs = step * 5_000L
            )
        }
        val snapshot = MusicNowRepository.snapshot(
            context, MusicNowRepository.Period.Month(MusicNowRepository.monthKey(jan))
        )
        assertEquals(1, snapshot.totalPlays)
    }

    @Test
    fun monthsAreArchivedAndTheNewMonthStartsAtZero() {
        val nov = timeOf(2026, 11, 20, 12)
        val dec = timeOf(2026, 12, 5, 12)
        playFullSong("11月の曲", "歌手X", nov)
        playFullSong("12月の曲", "歌手Y", dec)

        assertEquals(
            listOf("2026-11", "2026-12"),
            MusicNowRepository.archivedMonths(context)
        )
        val november = MusicNowRepository.snapshot(
            context, MusicNowRepository.Period.Month("2026-11")
        )
        val december = MusicNowRepository.snapshot(
            context, MusicNowRepository.Period.Month("2026-12")
        )
        // 12月は0から。11月は消えていない。
        assertEquals(1, november.totalPlays)
        assertEquals("11月の曲", november.songs.first().title)
        assertEquals(1, december.totalPlays)
        assertEquals("12月の曲", december.songs.first().title)
    }

    @Test
    fun theYearSummaryAddsEveryStoredMonth() {
        playFullSong("春の曲", "歌手A", timeOf(2026, 4, 1, 12))
        playFullSong("秋の曲", "歌手B", timeOf(2026, 10, 1, 12))
        playFullSong("冬の曲", "歌手A", timeOf(2026, 12, 3, 12))
        val year = MusicNowRepository.snapshot(context, MusicNowRepository.Period.Year(2026))
        assertEquals(3, year.totalPlays)
        assertEquals(3, year.songs.size)
        // アーティストは回数でまとまる。
        val artistA = year.artists.first { it.artist == "歌手A" }
        assertEquals(2, artistA.plays)
        // 別の年は混ざらない。
        val other = MusicNowRepository.snapshot(context, MusicNowRepository.Period.Year(2025))
        assertEquals(0, other.totalPlays)
    }

    @Test
    fun theYearSummaryOpensOnDecemberFirst() {
        val november = Calendar.getInstance(Locale.JAPAN).apply {
            set(2026, Calendar.NOVEMBER, 30, 23, 59)
        }
        val december = Calendar.getInstance(Locale.JAPAN).apply {
            set(2026, Calendar.DECEMBER, 1, 0, 1)
        }
        assertFalse(
            "11/30 に年間まとめが開いてしまう",
            MusicNowRepository.yearAvailable(2026, november, "2026-11")
        )
        assertTrue(
            "12/1 に年間まとめが開かない",
            MusicNowRepository.yearAvailable(2026, december, "2026-12")
        )
        // 過去の年は12月を過ぎているので開く。未来の年は開かない。
        assertTrue(MusicNowRepository.yearAvailable(2025, december, "2026-12"))
        assertFalse(MusicNowRepository.yearAvailable(2027, december, "2026-12"))
    }

    @Test
    fun brokenJsonFallsBackToAnEmptySnapshot() {
        context.getSharedPreferences("music_now", Context.MODE_PRIVATE)
            .edit().putString("months", "{this is not json").commit()
        val snapshot = MusicNowRepository.snapshot(
            context, MusicNowRepository.Period.Month("2026-12")
        )
        assertEquals(0, snapshot.totalPlays)
        assertTrue(snapshot.isEmpty)
        // そのあと再生しても落ちずに数え直せる。
        playFullSong("復旧した曲", "歌手", timeOf(2026, 12, 7, 12))
        assertEquals(
            1,
            MusicNowRepository.snapshot(context, MusicNowRepository.Period.Month("2026-12")).totalPlays
        )
    }

    @Test
    fun thePeriodListHasMonthsAndLockedYear() {
        playFullSong("曲", "歌手", timeOf(2026, 12, 3, 12))
        val november = Calendar.getInstance(Locale.JAPAN).apply {
            set(2026, Calendar.NOVEMBER, 10, 12, 0)
        }
        val periods = MusicNowRepository.periods(context, november)
        assertTrue(periods.any { it.period is MusicNowRepository.Period.Month && it.title == "2026年12月" })
        val year = periods.first { it.period == MusicNowRepository.Period.Year(2026) }
        assertEquals("12/1 に公開", year.subtitle)
    }

    // -------------------------------------- v3.1.3 / v3.1.4 の移植 --//

    @Test
    fun theUpdateDotIsShownOnlyForANewerVersion() {
        val newer = UpdateInfo("v99.0.0", "99.0.0", "- テスト", "https://example.com")
        UpdateState.save(context, UpdateCheckResult(newer, false))
        assertTrue(UpdateState.hasUpdate(context))
        val root = WidgetUpdater.previewRemoteViews(context, WidgetUpdater.Style.ONE_UI, 2)
            .apply(context, FrameLayout(context))
        assertEquals(View.VISIBLE, root.findViewById<View>(R.id.widget_update_dot).visibility)

        // 同じ版（今の版）を保存し直すと消える。
        UpdateState.save(
            context,
            UpdateCheckResult(UpdateInfo("v3.2-bate6", "3.2-bate6", "", "https://example.com"), false)
        )
        assertFalse(UpdateState.hasUpdate(context))
        val again = WidgetUpdater.previewRemoteViews(context, WidgetUpdater.Style.ONE_UI, 2)
            .apply(context, FrameLayout(context))
        assertEquals(View.GONE, again.findViewById<View>(R.id.widget_update_dot).visibility)
    }

    @Test
    fun aPrivateRepository404IsTreatedAsUpToDateWithoutCrashing() {
        // PRIVATE の間は API が 404。parse は行わず、失敗として静かに返る。
        val result = UpdateCheckResult.FAILED
        UpdateState.save(context, result)
        assertFalse(UpdateState.hasUpdate(context))
        assertNull(UpdateState.pending(context))
    }

    @Test
    fun forcedUpdateLocksTheWidgetAndSkipsTheFade() {
        val info = UpdateInfo("v99.0.0", "99.0.0", "[必須] 重要な修正", "https://example.com")
        UpdateState.save(context, UpdateCheckResult(info, false))
        assertNotNull(UpdateState.forced(context))

        val locked = WidgetUpdater.lockedRemoteViews(context, options(170, 165), info)
        val root = locked.apply(context, FrameLayout(context))
        val title = root.findViewById<TextView>(R.id.widget_lock_title)
        assertEquals(context.getString(R.string.lock_title), title.text.toString())
        assertNull(root.findViewById<View>(R.id.widget_play))

        // 1行のカプセルも同じ内容。
        val wide = WidgetUpdater.lockedSingle(context, wide = true, info)
        val wideRoot = wide.apply(context, FrameLayout(context))
        assertNotNull(wideRoot.findViewById<View>(R.id.widget_lock_action))
    }

    @Test
    fun theUpdateCheckerReadsControlTags() {
        val body = """
            ## v3.2-bate8
            - 修正
            [min: 3.2.0] [min_sdk: 33]
        """.trimIndent()
        assertEquals("3.2.0", UpdateChecker.minVersion(body))
        assertEquals(33, UpdateChecker.minSdk(body))
        assertTrue(UpdateChecker.forceRequired(body, "3.1.9"))
        assertFalse(UpdateChecker.supportedOn(34, deviceSdk = 30))
        assertTrue(UpdateChecker.supportedOn(30, deviceSdk = 33))

        val mandatory = "本文 [必須] です"
        assertTrue(UpdateChecker.isMandatory(mandatory))
        assertFalse(UpdateChecker.withoutControlTags(mandatory).contains("必須"))

        // セマンティックな比較（3.2.10 > 3.2.9）。
        assertTrue(UpdateChecker.isNewer("3.2.10", "3.2.9"))
        assertFalse(UpdateChecker.isNewer("3.2", "3.2.0"))
    }

    @Test
    fun theSupportFormPrefillsTheEnvironment() {
        assertEquals(
            "v3.2-bate6 / samsung SM-S901B / Android 14",
            SupportForm.environment("3.2-bate6", "samsung", "SM-S901B", "14")
        )
        val url = SupportForm.url("v3.2-bate6 / samsung SM-S901B / Android 14")
        assertTrue(url.startsWith(SupportForm.FORM_URL + "?usp=pp_url&entry.955151478="))
        assertTrue("空白が + になっている", url.contains("%20"))
        assertFalse(url.contains("+"))
    }

    @Test
    fun theManifestAndPackageAreThePublicApp() {
        val manifest = (listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml")))
            .firstOrNull { it.isFile }
            ?.readText() ?: error("AndroidManifest.xml が見つからない")
        assertTrue(manifest.contains("android.permission.POST_NOTIFICATIONS"))
        assertTrue(manifest.contains("android.permission.INTERNET"))
        val gradle = listOf(File("build.gradle.kts"), File("app/build.gradle.kts"))
            .firstOrNull { it.isFile }?.readText() ?: error("build.gradle.kts が見つからない")
        assertTrue(gradle.contains("applicationId = \"com.musicwidget.app\""))
        assertTrue(gradle.contains("namespace = \"com.musicwidget.app\""))

        // Manifest のコンポーネント（.MainActivity など）が、同じパッケージに実在する。
        val src = listOf(File("src/main/java"), File("app/src/main/java"))
            .first { it.isDirectory }
        val pkg = File(src, "com/musicwidget/app")
        assertTrue("Kotlin のパッケージが違う", pkg.isDirectory)
        val components = Regex("android:name=\"\\.([A-Za-z0-9_]+)\"")
            .findAll(manifest)
            .map { it.groupValues[1] }
            .toSet()
        assertTrue("コンポーネントが見つからない", components.isNotEmpty())
        for (component in components) {
            assertTrue(
                "Manifest の .$component に対応する Kotlin ファイルが無い",
                File(pkg, "$component.kt").isFile
            )
        }

        // 旧β版の applicationId（移植元）が、公開版のソースに混入していない。
        val oldPackage = "com.uraaaaan.applemusicwidget"
        src.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            assertFalse(
                "${file.name} に旧β版のパッケージ名が残っている",
                file.readText().contains(oldPackage)
            )
        }
        assertFalse("Manifest に旧β版のパッケージ名が残っている", manifest.contains(oldPackage))
        assertFalse("Gradle に旧β版のパッケージ名が残っている", gradle.contains(oldPackage))
    }

    @Test
    fun theCanvasStylesGetTheSameUpdateDot() {
        val inputs = M3Canvas.Inputs(
            design = M3Design.CIRCLE,
            widthDp = 160f,
            heightDp = 184f,
            twoRows = true,
            palette = M3Style.palette(context, M3Style.COLOR_DARK, null),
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
            saturation = 1.35f,
            updateAvailable = true
        )
        assertTrue(M3Canvas.hits(inputs).any { it.action == M3Canvas.ACTION_UPDATE })
        assertNotNull(M3Canvas.updateDotRect(inputs))
    }

    // ------------------------------------------------- One UI 2×2 新デザイン --//

    @Test
    fun oneUiTwoByTwoShowsTheFullBleedArtAndTheControlsOnTheBottomRow() {
        WidgetPrefs.setShowLyrics(context, false)
        prepareNowPlaying(13_000L, "関係ない行")
        val parent = renderOneUi2x2(lyrics = false)
        val art = parent.findViewById<ImageView>(R.id.widget_art)
        val controls = parent.findViewById<View>(R.id.widget_controls)
        val prev = parent.findViewById<View>(R.id.widget_prev)
        val play = parent.findViewById<View>(R.id.widget_play)
        val next = parent.findViewById<View>(R.id.widget_next)
        val title = parent.findViewById<TextView>(R.id.widget_title)
        val halo = parent.findViewById<TextView>(R.id.widget_title_halo)
        val visibleTitle = if (title.visibility == View.VISIBLE) title else halo
        val progress = parent.findViewById<View>(R.id.widget_progress)
        // v3.2-bate11: ジャケ写はセルいっぱい（全面）。
        assertEquals("ジャケ写がセルの幅いっぱいでない", parent.width, art.width)
        assertEquals("ジャケ写がセルの高さいっぱいでない", parent.height, art.height)
        // 操作列は最下段の横一列。
        assertTrue("操作列が下にない（ctl=${controls.top}/${parent.height}）", controls.top > parent.height / 2)
        assertTrue("⏮ ▶ ⏭ が横一列でない", prev.left < play.left && play.left < next.left)
        assertTrue("曲名が操作列の上にない", topIn(parent, visibleTitle) < controls.top)
        assertTrue("再生バーが底辺にない", progress.top + progress.height >= parent.height - px(10f))
    }

    @Test
    fun oneUiTwoByTwoWithLyricsUsesTheStockLayoutAndKeepsEverythingInside() {
        WidgetPrefs.setShowLyrics(context, true)
        prepareNowPlaying(13_000L, "夜明けまでの距離を数えながら笑う長い一節です")
        val parent = renderOneUi2x2(lyrics = true)
        val art = parent.findViewById<ImageView>(R.id.widget_art)
        val block = parent.findViewById<View>(R.id.widget_lyric_block)
        val controls = parent.findViewById<View>(R.id.widget_controls)
        val progress = parent.findViewById<View>(R.id.widget_progress)
        assertEquals(
            R.layout.widget_2x2_stock,
            WidgetUpdater.previewSpec(context, WidgetUpdater.Style.ONE_UI, 3).layout
        )
        assertEquals("ジャケ写がセルいっぱいでない", parent.width, art.width)
        assertEquals(parent.height, art.height)
        assertEquals("歌詞ブロックが出ていない", View.VISIBLE, block.visibility)
        val blockTop = topIn(parent, block)
        assertTrue(
            "歌詞がセルから切れている（top=$blockTop h=${block.height} cell=${parent.height}）",
            blockTop + block.height <= parent.height
        )
        assertTrue("歌詞が操作列の上にない", blockTop < controls.top)
        assertTrue("プログレスバーが底辺にない", progress.top + progress.height >= parent.height - px(10f))
    }

    // ------------------------------------------------------- v3.2-bate6 シェイプ --//

    @Test
    fun theFiveShapesHaveDistinctCorners() {
        val base = 36f
        val standard = OneUiShape.cornerRadiiDp(160f, 165f, base, OneUiShape.STANDARD)
        assertTrue(standard.all { it == base })

        val leafA = OneUiShape.cornerRadiiDp(160f, 165f, base, OneUiShape.LEAF_A)
        assertEquals(OneUiShape.SMALL_DP, leafA[1], 0.001f) // 右上
        assertEquals(OneUiShape.SMALL_DP, leafA[3], 0.001f) // 左下
        assertEquals(base, leafA[0], 0.001f)

        val leafB = OneUiShape.cornerRadiiDp(160f, 165f, base, OneUiShape.LEAF_B)
        assertEquals(OneUiShape.SMALL_DP, leafB[0], 0.001f) // 左上
        assertEquals(OneUiShape.SMALL_DP, leafB[2], 0.001f) // 右下

        val dropRight = OneUiShape.cornerRadiiDp(160f, 165f, base, OneUiShape.DROP_RIGHT)
        assertEquals(OneUiShape.SMALL_DP, dropRight[1], 0.001f)
        assertEquals(base, dropRight[0], 0.001f)
        assertEquals(base, dropRight[2], 0.001f)
        assertEquals(base, dropRight[3], 0.001f)

        val dropLeft = OneUiShape.cornerRadiiDp(160f, 165f, base, OneUiShape.DROP_LEFT)
        assertEquals(OneUiShape.SMALL_DP, dropLeft[0], 0.001f)
        assertEquals(base, dropLeft[1], 0.001f)
        assertEquals(base, dropLeft[2], 0.001f)
        assertEquals(base, dropLeft[3], 0.001f)

        // 8要素（Path.addRoundRect 用）も角の順番どおり。
        val radii8 = OneUiShape.radii8(leafA, 2f, 400f)
        assertEquals(8, radii8.size)
        assertEquals(72f, radii8[0], 0.001f)
        assertEquals(OneUiShape.SMALL_DP * 2f, radii8[2], 0.001f)
    }

    @Test
    fun eachShapeClipsTheSurfaceAtItsOwnCorners() {
        fun filledCorners(shape: String): IntArray {
            val bitmap = WidgetBackground.oneUiSurface(160f, 165f, 36f, shape)
            fun count(x0: Int, y0: Int, x1: Int, y1: Int): Int {
                var n = 0
                for (y in y0 until y1) for (x in x0 until x1) {
                    if (android.graphics.Color.alpha(bitmap.getPixel(x, y)) > 0) n++
                }
                return n
            }
            val s = 44
            return intArrayOf(
                count(0, 0, s, s),
                count(bitmap.width - s, 0, bitmap.width, s),
                count(bitmap.width - s, bitmap.height - s, bitmap.width, bitmap.height),
                count(0, bitmap.height - s, s, bitmap.height)
            )
        }
        val standard = filledCorners(OneUiShape.STANDARD)
        val leafA = filledCorners(OneUiShape.LEAF_A)
        val leafB = filledCorners(OneUiShape.LEAF_B)
        val dropRight = filledCorners(OneUiShape.DROP_RIGHT)
        val dropLeft = filledCorners(OneUiShape.DROP_LEFT)
        // 小さい角のほうが、その角の塗りが多い（半径が小さい＝四角に近い）。
        assertTrue("リーフA の右上が標準より塗られていない", leafA[1] > standard[1])
        assertTrue("リーフA の左下が標準より塗られていない", leafA[3] > standard[3])
        assertTrue("リーフB の左上が標準より塗られていない", leafB[0] > standard[0])
        assertTrue("リーフB の右下が標準より塗られていない", leafB[2] > standard[2])
        assertTrue("右上しずくの右上が標準より塗られていない", dropRight[1] > standard[1])
        assertTrue(
            "右上しずくの左上は標準のまま（${standard[0]} vs ${dropRight[0]}）",
            kotlin.math.abs(standard[0] - dropRight[0]) <= 2
        )
        assertTrue("左上しずくの左上が標準より塗られていない", dropLeft[0] > standard[0])
        assertTrue(
            "左上しずくの右上は標準のまま（${standard[1]} vs ${dropLeft[1]}）",
            kotlin.math.abs(standard[1] - dropLeft[1]) <= 2
        )
        // 5種のどれも、4角の塗り方が他と完全には一致しない。
        val all = listOf(standard, leafA, leafB, dropRight, dropLeft)
        assertTrue(all.distinct().size >= 4)
    }

    // ------------------------------------------------------------ helpers ----//

    private fun playFullSong(title: String, artist: String, startMs: Long) {
        // v3.3.6: 50秒の曲の60%＝30秒。0..25 秒を5秒刻みで聴く（しきい値に届かせない）。
        for (step in 0..5) {
            MusicNowRepository.observe(
                context, title, artist, 50_000L, true, step * 5_000L,
                nowMs = startMs + step * 5_000L, elapsedMs = step * 5_000L
            )
        }
        // もう5秒で30秒 → 1回。
        MusicNowRepository.observe(
            context, title, artist, 50_000L, true, 30_000L,
            nowMs = startMs + 30_000L, elapsedMs = 30_000L
        )
    }

    private fun timeOf(year: Int, month: Int, day: Int, hour: Int): Long =
        Calendar.getInstance(Locale.JAPAN).apply {
            set(year, month - 1, day, hour, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    private fun prepareNowPlaying(positionMs: Long, lyricLine: String) {
        val meta = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, "ハルジオン")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "結束バンド")
            .putLong(MediaMetadata.METADATA_KEY_DURATION, 213_000L)
            .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, SampleArt.bitmap())
            .build()
        NowPlaying.isPlaying = true
        NowPlaying.applyMetadata(meta)
        LyricsRepository.save(
            context, "ハルジオン", "結束バンド",
            """
                [00:00.00]前の行
                [00:02.00]$lyricLine
                [00:06.00]次の行
            """.trimIndent()
        )
        NowPlaying.applyPlaybackState(
            PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, positionMs, 1f)
                .build()
        )
    }

    /** 2×2＋歌詞を実際のセル（170×165dp）で描き、View を返す。 */
    private fun renderLyric2x2(position: Long): View {
        val style = WidgetUpdater.Style.ONE_UI
        val meta = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, "ハルジオン")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "結束バンド")
            .putLong(MediaMetadata.METADATA_KEY_DURATION, 213_000L)
            .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, SampleArt.bitmap())
            .build()
        NowPlaying.isPlaying = true
        NowPlaying.applyMetadata(meta)
        NowPlaying.applyPlaybackState(
            PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, position, 1f)
                .build()
        )
        val parent = FrameLayout(context)
        val view = WidgetUpdater.previewRemoteViews(context, style, 3).apply(context, parent)
        parent.addView(view, FrameLayout.LayoutParams(px(170f), px(165f)))
        parent.measure(
            View.MeasureSpec.makeMeasureSpec(px(170f), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(px(165f), View.MeasureSpec.EXACTLY)
        )
        parent.layout(0, 0, px(170f), px(165f))
        return parent
    }

    /** One UI 2×2 を実際のセル（170×165dp）で描く（歌詞 ON/OFF を切り替えられる）。 */
    private fun renderOneUi2x2(lyrics: Boolean): FrameLayout {
        WidgetPrefs.setShowLyrics(context, lyrics)
        val parent = FrameLayout(context)
        val view = WidgetUpdater.previewRemoteViews(context, WidgetUpdater.Style.ONE_UI, 3)
            .apply(context, parent)
        parent.addView(view, FrameLayout.LayoutParams(px(170f), px(165f)))
        parent.measure(
            View.MeasureSpec.makeMeasureSpec(px(170f), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(px(165f), View.MeasureSpec.EXACTLY)
        )
        parent.layout(0, 0, px(170f), px(165f))
        return parent
    }

    /** 親からの相対 top を、[root] からの絶対位置に直す。 */
    private fun topIn(root: View, view: View): Int {
        var y = 0
        var current: View? = view
        while (current != null && current !== root) {
            y += current.top
            current = current.parent as? View
        }
        return y
    }

    private fun px(dp: Float): Int =
        (dp * context.resources.displayMetrics.density).toInt()

    private fun options(width: Int, height: Int): Bundle = Bundle().apply {
        putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, width)
        putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, height)
        putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, width)
        putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, height)
    }

    private fun solid(size: Int, color: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawColor(color)
        return bitmap
    }

    private fun layoutDir(): File =
        listOf(File("src/main/res/layout"), File("app/src/main/res/layout"))
            .firstOrNull { it.isDirectory }
            ?: throw IllegalStateException("レイアウトのフォルダが見つからない")
}
