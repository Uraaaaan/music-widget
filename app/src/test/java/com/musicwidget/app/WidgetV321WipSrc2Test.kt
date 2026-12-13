package com.musicwidget.app

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadata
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
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * v3.2.1 wip-src-2（追加レビュー）の指摘 1〜8 と、自分で見つけた不具合の回帰テスト。
 *
 *  1. コントラストを実際の描画（CENTER_CROP・ぼかし・位置ごとの幕）で測る
 *  2. SafeInput の truncated（上限で切れた応答）を取得失敗として扱う
 *  3. parseVersion の厳格化
 *  4. 歌詞取得セッションの切替・中止のスレッド安全性
 *  7. at Music の「最後に集計した月」を月が変わったときだけ保存する
 *  ・Lrc.window の shown=1（次の行が無い）での IndexOutOfBounds
 *  ・新規インストールで「更新しました」が2回目に出る
 *  ・曲が変わった直後（ジャケ写が届く前）に前の曲のジャケ写を保存する
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WidgetV321WipSrc2Test {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        WidgetPrefs.reset(context)
        LyricsRepository.resetForTest()
        LyricsRepository.resetCooldownForTest(context)
        MusicNowRepository.clear(context)
        NowPlaying.reset()
        LastTrack.clear(context)
    }

    @After
    fun tearDown() {
        LyricsRepository.transportForTest = null
        LyricsRepository.resetForTest()
        LyricsRepository.resetCooldownForTest(context)
        MusicNowRepository.clear(context)
        NowPlaying.reset()
        LastTrack.clear(context)
        WidgetPrefs.reset(context)
    }

    // ============================================ 1. 実際の描画との一致 ==//

    private fun solid(size: Int, color: Int): Bitmap =
        Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    /**
     * 実際に描いたヒーロー（[WidgetBackground.stockHero]）の文字帯で、選んだ文字色の
     * **最低コントラスト**を測る。透明な画素（角の外側）は見ない。
     */
    private fun renderedBandMin(veil: WidgetUpdater.StockVeil, art: Bitmap): Float {
        val hero = WidgetBackground.stockHero(
            widthDp = 170f,
            heightDp = 165f,
            radiusDp = WidgetUpdater.TWO_ROW_RADIUS_DP,
            shape = OneUiShape.STANDARD,
            art = art,
            saturation = 1f,
            tint = veil.tint,
            tintAlpha = veil.alpha,
            veilArt = veil.veilArt
        )
        var worst = 21f
        // v3.2.1: 評価と同じく、幕がかかる下半分の帯だけを見る。
        val y0 = (hero.height * TintInk.VEIL_FADE_START).toInt().coerceIn(0, hero.height - 1)
        val y1 = (hero.height * TintInk.TEXT_BAND_BOTTOM).toInt().coerceIn(y0, hero.height - 1)
        val x0 = (hero.width * 0.10f).toInt()
        val x1 = (hero.width * 0.90f).toInt()
        for (y in y0..y1) {
            for (x in x0..x1) {
                val pixel = hero.getPixel(x, y)
                if (((pixel ushr 24) and 0xFF) < 250) continue
                val ratio = TintInk.contrastRatio(veil.ink, pixel)
                if (ratio < worst) worst = ratio
            }
        }
        return worst
    }

    private fun assertVeilMatchesTheDrawing(veil: WidgetUpdater.StockVeil, art: Bitmap, label: String) {
        val measured = renderedBandMin(veil, art)
        // v3.2.1: 幕は5割から下へ急に濃くなるので、8bit の丸めと止め値の補間で
        // 0.3 程度は平気で動く（同じ位置でも 1/255 の差が比率に効く）。
        // ここで見たいのは「別の場所を測っていないこと」なので、幅を 0.6 にする。
        val tolerance = 0.60f
        assertTrue(
            "$label: 評価が実際の描画より高い（評価=${veil.contrast} 実測=$measured）",
            veil.contrast <= measured + tolerance
        )
        assertTrue(
            "$label: 評価が実際の描画より低すぎる（評価=${veil.contrast} 実測=$measured）",
            veil.contrast >= measured - tolerance
        )
    }

    @Test
    fun theContrastIsMeasuredOnThePixelsThatAreActuallyDrawn() {
        val arts = mapOf(
            "明るい画像" to solid(48, Color.rgb(238, 238, 238)),
            "暗い画像" to solid(48, Color.rgb(16, 16, 18)),
            "高コントラスト" to Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888).apply {
                for (y in 0 until 48) for (x in 0 until 48) {
                    setPixel(x, y, if ((x / 6 + y / 6) % 2 == 0) Color.WHITE else Color.BLACK)
                }
            }
        )
        val modes = listOf(
            WidgetPrefs.STOCK_GRADIENT_WHITE,
            WidgetPrefs.STOCK_GRADIENT_BLACK,
            WidgetPrefs.STOCK_GRADIENT_ALBUM
        )
        for ((name, art) in arts) {
            for (mode in modes) {
                WidgetPrefs.setStockGradient(context, mode)
                val veil = WidgetUpdater.stockVeil(context, art)
                assertVeilMatchesTheDrawing(veil, art, "$name / $mode")
            }
            // カスタム色（白・黒に近い色）も同じ評価を使う。
            for (rgb in listOf(0xFFFFFF, 0x000000, 0x201030)) {
                WidgetPrefs.setStockGradientColor(context, rgb or (0xFF shl 24))
                WidgetPrefs.setStockGradient(context, WidgetPrefs.STOCK_GRADIENT_CUSTOM)
                val veil = WidgetUpdater.stockVeil(context, art)
                assertVeilMatchesTheDrawing(veil, art, "$name / #${ColorMath.hex(veil.tint)}")
            }
        }
    }

    @Test
    fun theBackdropContainsTheBlurredLayerOnlyWhenItIsDrawn() {
        // 白文字（暗い幕）のときだけ、下側にぼかしたジャケ写を重ねる。
        // 評価用の下地も、実際の描画と同じく「ぼかしあり / なし」で別物になる。
        val art = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888).apply {
            for (y in 0 until 48) for (x in 0 until 48) {
                setPixel(x, y, if ((x / 3 + y / 3) % 2 == 0) Color.WHITE else Color.BLACK)
            }
        }
        val withBlur = WidgetBackground.stockBackdrop(art, veilArt = true)
        val noBlur = WidgetBackground.stockBackdrop(art, veilArt = false)
        val y = (withBlur.height * 0.9f).toInt().coerceAtMost(withBlur.height - 1)
        var difference = 0
        for (x in 0 until withBlur.width) {
            val a = withBlur.getPixel(x, y)
            val b = noBlur.getPixel(x, y)
            difference += kotlin.math.abs(Color.red(a) - Color.red(b))
        }
        assertTrue("ぼかしレイヤーが下地に重なっていない（差=$difference）", difference > 300)
    }

    @Test
    fun aSmallBrightPatchInsideTheBandIsNotMissed() {
        // 文字帯の中にだけ、小さな白い塊を置く。粗いサンプリング（8×12点）だと
        // 取りこぼして「暗い画像」と判定してしまう。密に測れば拾える。
        val art = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(12, 12, 14))
            // 幕がかかる下半分（0.5〜0.94）の中に置く。
            for (y in 32 until 38) for (x in 30 until 36) setPixel(x, y, Color.WHITE)
        }
        WidgetPrefs.setStockGradient(context, WidgetPrefs.STOCK_GRADIENT_BLACK)
        val veil = WidgetUpdater.stockVeil(context, art)
        assertVeilMatchesTheDrawing(veil, art, "小さな白い塊")
    }

    @Test
    fun theVeilIsNoLongerBoostedToChaseTheTextBand() {
        // v3.2.1: 文字帯の上端を自動で濃くする処理はやめた（下8割がベタ塗りに
        // なっていた原因）。幕の濃さは「強さ」スライダーだけで決まる。
        val art = solid(48, Color.rgb(240, 240, 240))
        WidgetPrefs.setStockGradient(context, WidgetPrefs.STOCK_GRADIENT_BLACK)
        val veil = WidgetUpdater.stockVeil(context, art)
        assertEquals(
            "強さ 70% なのに幕が濃くなっている",
            (TintInk.DARK_VEIL_ALPHA * 70 / 100f).toInt(),
            veil.alpha
        )
        // 曲名より上はジャケ写そのまま（幕 0）。v3.3-beta1 で 0.34 から。
        assertEquals(0, TintInk.veilAlphaAt(0.30f, veil.alpha))
        assertEquals(0, TintInk.veilAlphaAt(0.34f, veil.alpha))
        assertTrue("曲名の位置で幕がかかっていない", TintInk.veilAlphaAt(0.50f, veil.alpha) > 0)
        assertTrue("下ほど濃くなっていない", TintInk.veilAlphaAt(0.60f, veil.alpha) > 0)
        assertVeilMatchesTheDrawing(veil, art, "明るい画像・黒い幕")
    }

    @Test
    fun coloursThatCannotReachTheTargetRecordTheirBestRatio() {
        // 高コントラストのジャケ写（白と黒の市松）に中間色を重ねると、白文字は
        // 明るい画素の上、濃い文字は暗い画素の上で 4.5:1 に届かない。
        // 幕を濃くしても届かないので、その中で最も高い比率を記録して使う。
        val checker = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply {
            for (y in 0 until 32) for (x in 0 until 32) {
                setPixel(x, y, if ((x / 4 + y / 4) % 2 == 0) Color.WHITE else Color.BLACK)
            }
        }
        for (rgb in listOf(0x0A7CFF, 0x808080)) {
            WidgetPrefs.setStockGradientColor(context, rgb or (0xFF shl 24))
            WidgetPrefs.setStockGradient(context, WidgetPrefs.STOCK_GRADIENT_CUSTOM)
            val veil = WidgetUpdater.stockVeil(context, checker)
            assertTrue(
                "#${ColorMath.hex(veil.tint)}: 届かないのに 4.5:1 を確保したことになっている（${veil.contrast}）",
                veil.contrast < TintInk.MIN_CONTRAST
            )
            assertTrue(
                "#${ColorMath.hex(veil.tint)}: 実測値が記録されていない（${veil.contrast}）",
                veil.contrast in 1f..TintInk.MIN_CONTRAST
            )
            assertVeilMatchesTheDrawing(veil, checker, "#${ColorMath.hex(veil.tint)} / 市松")
        }

        // 白いジャケ写の上なら、幕を濃くして 4.5:1 以上にできる。
        // （同じ色でも「下に何があるか」で結果が変わる＝実際の描画を見ている証拠）
        val bright = solid(32, Color.rgb(245, 245, 245))
        val onWhite = WidgetUpdater.stockVeil(context, bright)
        assertTrue("明るい画像で 4.5:1 にできていない（${onWhite.contrast}）", onWhite.contrast >= TintInk.MIN_CONTRAST)
        assertVeilMatchesTheDrawing(onWhite, bright, "#808080 / 明るい画像")
    }

    // ================================== 2. truncated を取得失敗として扱う ==//

    @Test
    fun safeInputDetectsTruncationWhenTheChunkWasLargerThanTheLimit() {
        // 1回の read が上限より多く返したときに「切れていない」と誤認していた。
        val cut = SafeInput.read("abcdef".reader(), 3)
        cut as SafeInput.ReadResult.Ok
        assertEquals("abc", cut.text)
        assertTrue("上限で切れたことが分からない", cut.truncated)

        val exact = SafeInput.read("abc".reader(), 3) as SafeInput.ReadResult.Ok
        assertFalse("ちょうど上限で切れていないのに truncated", exact.truncated)

        val big = SafeInput.read(("{\"a\":1}" + "x".repeat(200_000)).reader(), 1_000)
        big as SafeInput.ReadResult.Ok
        assertTrue("大きな本文の切り詰めが分からない", big.truncated)

        val valid = SafeInput.read("{\"tag_name\":\"v3.2.1\"}".reader(), 1_000)
        valid as SafeInput.ReadResult.Ok
        assertFalse("上限内の正常な JSON が切れている", valid.truncated)

        // 有効な本文の後ろに大量データ（8KB のチャンク境界をまたぐ）。
        val trailing = "{\"tag_name\":\"v3.2.1\"}" + " ".repeat(20_000) + "trailing"
        val withTail = SafeInput.read(trailing.reader(), 100) as SafeInput.ReadResult.Ok
        assertTrue("後ろに続くデータを見落としている", withTail.truncated)
    }

    @Test
    fun lyricsRejectATruncatedBody() {
        val truncated = SafeInput.ReadResult.Ok("[00:01.00]途中で切れた", true)
        assertNull("切れた歌詞を正常取得している", LyricsRepository.lyricsBodyOrNull(truncated))
        assertEquals(
            "[00:01.00]ok",
            LyricsRepository.lyricsBodyOrNull(SafeInput.ReadResult.Ok("[00:01.00]ok", false))
        )
        assertNull(
            LyricsRepository.lyricsBodyOrNull(
                SafeInput.ReadResult.Failed(IOException("broken"))
            )
        )
        val source = File("src/main/java/com/musicwidget/app/Lyrics.kt").readText()
        assertTrue(
            "send() が truncated を見ていない",
            source.contains("lyricsBodyOrNull(read)")
        )
    }

    @Test
    fun aTruncatedReleaseIsAFailedCheckAndKeepsTheStoredUpdate() {
        assertNull(
            "切れた JSON を本文にしている",
            UpdateChecker.releaseBodyOrNull(SafeInput.ReadResult.Ok("{\"tag_name\":\"v3.2.1\"", true))
        )
        assertEquals(
            "{\"tag_name\":\"v3.2.1\"}",
            UpdateChecker.releaseBodyOrNull(SafeInput.ReadResult.Ok("{\"tag_name\":\"v3.2.1\"}", false))
        )

        val info = UpdateInfo("v3.2.1", "3.2.1", "変更点", UpdateChecker.RELEASES_URL)
        UpdateState.save(context, UpdateCheckResult(info, false))
        assertEquals("3.2.1", UpdateState.latest(context)?.versionName)

        // fetch が null を返した（上限で切れた・404・読み込み失敗）＝ FAILED。
        val result = UpdateChecker.checkFromJson(null, "3.2")
        assertTrue("取得失敗が FAILED になっていない", result.failed)
        UpdateState.save(context, result)
        assertEquals(
            "失敗で保存済みの更新情報が消えた",
            "3.2.1",
            UpdateState.latest(context)?.versionName
        )
        // 失敗したときは再試行の間隔（1時間）が使われる。
        assertTrue(UpdateState.lastCheckFailed(context))
    }

    // ============================================= 3. バージョン解析の厳格化 ==//

    @Test
    fun theExistingReleaseTagsStillParse() {
        assertEquals(listOf(3, 2, 0), UpdateChecker.parseVersion("3.2")!!.core)
        assertEquals(listOf(3, 2, 1), UpdateChecker.parseVersion("3.2.1")!!.core)
        assertEquals(listOf(3, 2, 0), UpdateChecker.parseVersion("v3.2")!!.core)
        assertEquals(listOf("bate13"), UpdateChecker.parseVersion("3.2-bate13")!!.pre)
        assertEquals(listOf("beta", "2"), UpdateChecker.parseVersion("3.2.0-beta.2")!!.pre)
        assertEquals(listOf(3, 2, 0), UpdateChecker.parseVersion("3.2.0+build.7")!!.core)
        assertTrue(UpdateChecker.isNewer("3.10.0", "3.9.9"))
        assertTrue(UpdateChecker.isNewer("3.2.0", "3.2-bate13"))
        assertTrue(UpdateChecker.isNewer("3.2-bate14", "3.2-bate13"))
        assertFalse(UpdateChecker.isNewer("3.2-bate13", "3.2.0"))
    }

    @Test
    fun malformedVersionsAreRejectedEverywhere() {
        for (bad in listOf("3.x.2", "3.2.1garbage", "3..2", "3.2.1.2", "bext", "")) {
            assertNull("不正な形式を読めてしまう: $bad", UpdateChecker.parseVersion(bad))
            assertFalse("不正な形式を新しいと判定している: $bad", UpdateChecker.isNewer(bad, "3.2"))
            assertTrue(
                "不正な tag が FAILED になっていない: $bad",
                UpdateChecker.parseResult("""{"tag_name":"$bad","body":"x"}""", "3.2").failed
            )
        }
        // 正常な tag は従来どおり。
        assertFalse(UpdateChecker.parseResult("""{"tag_name":"v3.2.1","body":"x"}""", "3.2").failed)
    }

    // ================================== 4. セッション切替のスレッド安全性 ==//

    @Test
    fun concurrentSongSwitchesLeaveExactlyOneLiveSession() {
        val threads = 8
        val start = CountDownLatch(1)
        val done = CountDownLatch(threads)
        val sessions = Collections.synchronizedList(mutableListOf<LyricsRepository.FetchSession>())
        for (index in 0 until threads) {
            Thread {
                start.await(5, TimeUnit.SECONDS)
                sessions += LyricsRepository.sessionForTest("concurrent-$index")
                done.countDown()
            }.start()
        }
        start.countDown()
        assertTrue("切替が終わらない", done.await(5, TimeUnit.SECONDS))

        val snapshot = synchronized(sessions) { sessions.toList() }
        val live = snapshot.filter { !it.cancelled }
        assertEquals("生存しているセッションが1つでない: ${snapshot.map { it.key }}", 1, live.size)
        assertEquals("currentKey と生存セッションが食い違う", live[0].key, LyricsRepository.currentKeyForTest())
        for (session in snapshot) {
            if (session === live[0]) continue
            assertFalse("中止されたセッションが送れる: ${session.key}", session.takeRequestSlot())
            assertEquals("中止されたセッションのカウンターが動いた", 0, session.requests.get())
        }
    }

    @Test
    fun cancellingAndTakingASlotNeverExceedTheBudget() {
        repeat(40) { round ->
            val session = LyricsRepository.sessionForTest("race-$round")
            val taker = Thread {
                repeat(8) { session.takeRequestSlot() }
            }
            taker.start()
            session.cancel()
            assertFalse("中止したのに枠が取れる", session.takeRequestSlot())
            taker.join(5_000)
            assertTrue(
                "上限2を超えて送っている（${session.requests.get()}）",
                session.requests.get() <= LyricsSource.MAX_REQUESTS_PER_SESSION
            )
        }
    }

    @Test
    fun aCancelledSessionNeverStartsAnotherRequest() {
        val session = LyricsRepository.sessionForTest("cancelled")
        session.cancel()
        repeat(5) { assertFalse(session.takeRequestSlot()) }
        assertEquals(0, session.requests.get())
    }

    @Test
    fun switchingSongsStillStopsTheOldSongsSearch() {
        // 既存の挙動（曲Aの検索を送らない）を、ロックを入れても維持している。
        WidgetPrefs.setShowLyrics(context, true)
        val calls = Collections.synchronizedList(mutableListOf<String>())
        val firstStarted = CountDownLatch(1)
        val release = CountDownLatch(1)
        LyricsRepository.transportForTest = { _, url ->
            calls += url
            when {
                url.contains("/api/get") && url.contains("SongA") -> {
                    firstStarted.countDown()
                    release.await(5, TimeUnit.SECONDS)
                    "{}"
                }
                url.contains("/api/get") && url.contains("SongB") -> "[00:00.00]B"
                else -> null
            }
        }
        NowPlaying.title = "SongA"
        NowPlaying.artist = "ArtistA"
        LyricsRepository.maybeFetch(context)
        assertTrue(firstStarted.await(5, TimeUnit.SECONDS))
        NowPlaying.title = "SongB"
        NowPlaying.artist = "ArtistB"
        LyricsRepository.maybeFetch(context)
        release.countDown()
        waitUntil { LyricsRepository.hasEntry(context, "SongB", "ArtistB") }
        val snapshot = synchronized(calls) { calls.toList() }
        assertTrue(
            "曲切替後に曲Aの検索が送られた: $snapshot",
            snapshot.none { it.contains("/api/search") && it.contains("SongA") }
        )
        assertEquals(1, snapshot.count { it.contains("/api/get") && it.contains("SongA") })
        assertEquals(1, snapshot.count { it.contains("/api/get") && it.contains("SongB") })
    }

    // =========================== 7. at Music の「最後に集計した月」の保存 ==//

    @Test
    fun theActiveMonthIsSavedOnlyWhenTheMonthChanges() {
        val prefs = context.getSharedPreferences("music_now", Context.MODE_PRIVATE)
        var writes = 0
        var lastName: String? = null
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "last_active_month") writes++
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        try {
            val december = timeOf(2026, 12, 12, 12)
            MusicNowRepository.onTrackChanged(context, "月の曲", "歌手", null, 240_000L)
            for (step in 0..6) {
                MusicNowRepository.observe(
                    context, "月の曲", "歌手", 240_000L, true, step * 1_000L,
                    nowMs = december + step * 1_000L,
                    elapsedMs = step * 1_000L
                )
            }
            assertEquals("12月の記録", "2026-12", prefs.getString("last_active_month", null))
            assertTrue("毎秒 last_active_month を書いている（$writes 回）", writes <= 1)
            lastName = prefs.getString("last_active_month", null)

            // 月が変わったら、新しい月を記録する。
            MusicNowRepository.resetSessionForTest()
            val january = timeOf(2027, 1, 1, 10)
            MusicNowRepository.onTrackChanged(context, "年明けの曲", "歌手", null, 240_000L)
            for (step in 0..2) {
                MusicNowRepository.observe(
                    context, "年明けの曲", "歌手", 240_000L, true, step * 1_000L,
                    nowMs = january + step * 1_000L,
                    elapsedMs = 100_000L + step * 1_000L
                )
            }
            assertEquals("1月の記録", "2027-01", prefs.getString("last_active_month", null))
            assertTrue("月替わりを記録していない", writes >= 1)
        } finally {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }

    @Test
    fun flushingStillRecordsTheMonth() {
        val december = timeOf(2026, 12, 20, 9)
        MusicNowRepository.observe(
            context, "フラッシュの曲", "歌手", 200_000L, true, 0L,
            nowMs = december, elapsedMs = 0L
        )
        MusicNowRepository.observe(
            context, "フラッシュの曲", "歌手", 200_000L, true, 1_000L,
            nowMs = december + 1_000L, elapsedMs = 1_000L
        )
        MusicNowRepository.flush(context)
        val prefs = context.getSharedPreferences("music_now", Context.MODE_PRIVATE)
        assertEquals("2026-12", prefs.getString("last_active_month", null))
        // 5秒まとめ保存は維持（メモリ上の値が snapshot に出る）。
        assertEquals(
            1L,
            MusicNowRepository.snapshot(
                context, MusicNowRepository.Period.Month("2026-12")
            ).totalSeconds
        )
    }

    // ============================== 見つけた不具合: Lrc.window の shown=1 ==//

    @Test
    fun showingOneLineBeforeTheFirstLyricDoesNotCrash() {
        val lines = Lrc.parse("[00:05.00]\n[00:10.00]最初の歌詞")
        val before = Lrc.window(lines, 0L, shown = 1)
        assertNotNull(before)
        assertEquals("最初の歌詞", before!!.current)
        assertEquals("1行表示なのに次を出している", "", before.next)

        val blankNow = Lrc.window(lines, 7_000L, shown = 1)
        assertNotNull("空行で落ちた", blankNow)
        assertEquals("最初の歌詞", blankNow!!.current)
        assertEquals("", blankNow.next)

        val after = Lrc.window(lines, 11_000L, shown = 1)
        assertNotNull(after)
        assertEquals("最初の歌詞", after!!.current)
    }

    // ==================== 見つけた不具合: 新規インストールの「更新しました」 ==//

    @Test
    fun aFreshInstallDoesNotShowTheUpdateNoticeOnTheSecondLaunch() {
        // 初回起動（設定がまだ無い）では出さない。ここで基準値を書かないと、
        // 2回目に設定ができていて lastSeen=0 のまま誤って出る。
        assertFalse(UpdateNotice.shouldShow(0, 53, hasStoredSettings = false))
        assertTrue("初回起動で基準値を残していない", UpdateNotice.shouldRecordBaseline(0, 53, false))
        WidgetPrefs.setLastSeenVersionCode(context, 53)
        assertFalse(
            "次の起動で「更新しました」が出る",
            UpdateNotice.shouldShow(WidgetPrefs.lastSeenVersionCode(context), 53, true)
        )
        // 旧バージョンからの更新では、従来どおり1回だけ出す。
        assertTrue(UpdateNotice.shouldShow(52, 53, true))
        assertFalse("更新のときまで基準値だけ書いている", UpdateNotice.shouldRecordBaseline(52, 53, true))
    }

    // ============ 見つけた不具合: 曲が変わった直後の前の曲のジャケ写の保存 ==//

    @Test
    fun aNewSongWithoutArtworkDropsThePreviousJacket() {
        val art = solid(24, Color.rgb(200, 40, 40))
        LastTrack.save(context, "SongA", "ArtistA", art)
        assertTrue("ジャケ写が保存されない", waitFor { LastTrack.art(context) != null })

        LastTrack.save(context, "SongB", "ArtistB", null)
        assertEquals("SongB", LastTrack.title(context))
        assertTrue(
            "前の曲のジャケ写が新しい曲に残っている",
            waitFor { LastTrack.art(context) == null }
        )
    }

    @Test
    fun nowPlayingPassesOnlyTheCurrentTracksArtToTheDiskCache() {
        NowPlaying.reset()
        NowPlaying.attach(context)
        val art = solid(24, Color.rgb(30, 120, 220))
        val first = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, "曲A")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "歌手A")
            .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art)
            .build()
        NowPlaying.applyMetadata(first)
        assertTrue("曲Aのジャケ写が保存されない", waitFor { LastTrack.art(context) != null })

        // 曲送り直後（ジャケ写はまだ届かない＝前の曲の絵を表示だけ残す）。
        val second = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, "曲B")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "歌手B")
            .build()
        NowPlaying.applyMetadata(second)
        assertEquals("曲B", LastTrack.title(context))
        assertTrue(
            "前の曲（曲A）のジャケ写を曲Bとして保存している",
            waitFor { LastTrack.art(context) == null }
        )
        assertEquals("表示用のジャケ写はグレース中そのまま", art, NowPlaying.albumArt)
        assertNull("曲Bの絵として曲Aの絵を返している", NowPlaying.albumArtFor("曲B", "歌手B"))
    }

    // ------------------------------------------------------------ helpers --//

    private fun waitFor(timeoutMs: Long = 3_000L, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(20)
        }
        return condition()
    }

    private fun waitUntil(timeoutMs: Long = 4_000L, condition: () -> Boolean) {
        waitFor(timeoutMs, condition)
    }

    private fun timeOf(year: Int, month: Int, day: Int, hour: Int): Long {
        val calendar = java.util.Calendar.getInstance()
        calendar.set(year, month - 1, day, hour, 0, 0)
        calendar.set(java.util.Calendar.MILLISECOND, 0)
        return calendar.timeInMillis
    }
}
