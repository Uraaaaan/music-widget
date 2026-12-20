package com.musicwidget.app

import android.content.Context
import android.graphics.Bitmap
import android.os.Looper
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
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.Calendar
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/**
 * v3.2-bate7（2026-12-08）の回帰テスト。
 *
 *  - One UI の2行系ウィジェットの標準角丸が 24dp（純正に揃える）／小さい角 8dp
 *  - プレビューが枠の実サイズに必ず収まる（古い scale を使わない・1×3 / 1×4）
 *  - デザインカードのタブ廃止（designGroup が無い・サマリーにタブ名を入れない）
 *  - Music Now が 250ms 間隔でも正確に積算される（0回・0分の重大バグ）
 *  - 同じ曲のメタデータ再送でセッションをリセットしない
 *  - 0回・0秒の空エントリをランキングに出さない
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class WidgetV32B7Test {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun reset() {
        WidgetPrefs.reset(context)
        NowPlaying.reset()
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
    }

    // ------------------------------------------------------------- 版 -------

    @Test
    fun theVersionIsTheCurrentBuild() {
        // v3.3-beta1
        assertEquals(70, BuildConfig.VERSION_CODE)
        assertEquals("4.0-beta1.0", BuildConfig.VERSION_NAME)
    }

    // --------------------------------------------------- One UI の角丸 24dp --//

    @Test
    fun twoRowWidgetsUseTheNativeTwentyFourDpRadius() {
        val variants = WidgetUpdater.variants(WidgetUpdater.Style.ONE_UI)
        val twoRows = variants.filter { it.heightDp >= 120f }
        assertEquals("2行系が3サイズそろっていない", 3, twoRows.size)
        for (variant in twoRows) {
            assertEquals(
                "2行系の角丸が24dpになっていない（${variant.widthDp}x${variant.heightDp}）",
                WidgetUpdater.TWO_ROW_RADIUS_DP,
                WidgetUpdater.containerRadiusDp(context, variant, m3 = false),
                0.001f
            )
        }
        assertEquals(24f, WidgetUpdater.TWO_ROW_RADIUS_DP, 0.001f)

        // 1行系は従来どおりカプセル（高さの半分）。
        for (variant in variants.filter { it.heightDp < 120f }) {
            assertEquals(
                variant.heightDp / 2f,
                WidgetUpdater.containerRadiusDp(context, variant, m3 = false),
                0.001f
            )
        }

        // M3 の角丸は触らない（カプセル44 / ラウンデッド28 / スクエア12）。
        val m3TwoRows = WidgetUpdater.variants(WidgetUpdater.Style.M3).first { it.heightDp >= 120f }
        WidgetPrefs.setM3Container(context, M3Style.CONTAINER_CARD)
        assertEquals(28f, WidgetUpdater.containerRadiusDp(context, m3TwoRows, m3 = true), 0.001f)
        WidgetPrefs.setM3Container(context, M3Style.CONTAINER_PILL)
        assertEquals(44f, WidgetUpdater.containerRadiusDp(context, m3TwoRows, m3 = true), 0.001f)
        WidgetPrefs.setM3Container(context, M3Style.CONTAINER_SQUARE)
        assertEquals(12f, WidgetUpdater.containerRadiusDp(context, m3TwoRows, m3 = true), 0.001f)
    }

    @Test
    fun theStandardBackgroundDrawableIsTwentyFourDp() {
        val file = sourceFile("src/main/res/drawable/widget_bg_card.xml")
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val corners = doc.getElementsByTagName("corners")
        assertTrue("corners が無い", corners.length > 0)
        val radius = corners.item(0).let { (it as org.w3c.dom.Element).getAttribute("android:radius") }
        assertEquals("標準の2行背景が24dpになっていない", "24dp", radius)
        val text = file.readText()
        assertTrue("36dp が残っている", !text.contains("36dp"))
    }

    @Test
    fun theSmallCornerIsSharperAndRoundStaysRound() {
        assertEquals(8f, OneUiShape.SMALL_DP, 0.001f)
        val base = WidgetUpdater.TWO_ROW_RADIUS_DP

        val leafA = OneUiShape.cornerRadiiDp(170f, 165f, base, OneUiShape.LEAF_A)
        assertEquals(base, leafA[0], 0.001f)
        assertEquals(8f, leafA[1], 0.001f)
        val leafB = OneUiShape.cornerRadiiDp(170f, 165f, base, OneUiShape.LEAF_B)
        assertEquals(8f, leafB[0], 0.001f)
        val dropRight = OneUiShape.cornerRadiiDp(170f, 165f, base, OneUiShape.DROP_RIGHT)
        assertEquals(8f, dropRight[1], 0.001f)

        // 標準は4角とも 24dp。
        val standard = OneUiShape.cornerRadiiDp(170f, 165f, base, OneUiShape.STANDARD)
        assertTrue(standard.all { it == base })

        // まるは従来どおり大きく丸い（base ではなく h/2.4）。
        val round = OneUiShape.cornerRadiiDp(170f, 165f, base, OneUiShape.ROUND)
        assertEquals(minOf(82.5f, maxOf(base, 165f / 2.4f)), round[0], 0.001f)
        assertTrue("まるが24dpのままになっている", round[0] > 60f)

        // 1行（base null）はピル。
        val pill = OneUiShape.cornerRadiiDp(340f, 78f, null, OneUiShape.STANDARD)
        assertTrue(pill.all { it == 39f })
    }

    // ------------------------------------------------------ プレビューの倍率 --//

    @Test
    fun thePreviewAlwaysFitsTheFrameEvenWithAStaleScale() {
        val preview = WidgetPreviewView(context)
        try {
            // 1×3（255×78dp）。Compose のバネ途中の古い倍率 1.35 を渡す。
            preview.render(
                style = WidgetUpdater.Style.ONE_UI,
                index = 1,
                alphaOverride = 100,
                scale = 1.35f,
                revision = 1
            )
            awaitChild(preview)
            val spec = WidgetUpdater.previewSpec(context, WidgetUpdater.Style.ONE_UI, 1)
            // 画面幅いっぱい・高さ上限つきの枠（MainScreen と同じ計算）。
            val frameW = 320
            val frameH = 98
            measure(preview, frameW, frameH)

            val child = preview.getChildAt(0)
            val expected = minOf(frameW / (spec.widthDp), frameH / (spec.heightDp))
            assertEquals("古い倍率のまま描いている", expected, child.scaleX, 0.02f)
            assertTrue(
                "子が枠からはみ出している（右端=${child.width * child.scaleX} 枠=$frameW）",
                child.width * child.scaleX <= frameW + 1f
            )
            assertTrue(child.height * child.scaleY <= frameH + 1f)

            // 倍率をさらに古い値で再描画しても、実サイズに合わせ直す。
            preview.render(
                style = WidgetUpdater.Style.ONE_UI,
                index = 1,
                alphaOverride = 100,
                scale = 0.42f,
                revision = 2
            )
            awaitChild(preview)
            measure(preview, frameW, frameH)
            assertEquals("再描画で古い倍率に戻った", expected, preview.getChildAt(0).scaleX, 0.02f)

            // 1×4（340×78dp）へ切り替え。幅が縮まず、右も切れない。
            val spec4 = WidgetUpdater.previewSpec(context, WidgetUpdater.Style.ONE_UI, 2)
            preview.render(
                style = WidgetUpdater.Style.ONE_UI,
                index = 2,
                alphaOverride = 100,
                scale = 1.35f,
                revision = 3
            )
            awaitChild(preview, spec4.layout)
            measure(preview, frameW, frameH)
            val child4 = preview.getChildAt(0)
            val expected4 = minOf(frameW / spec4.widthDp, frameH / spec4.heightDp)
            assertEquals(expected4, child4.scaleX, 0.02f)
            assertTrue(
                "1×4 が右で切れている（右端=${child4.width * child4.scaleX} 枠=$frameW）",
                child4.width * child4.scaleX <= frameW + 1f
            )
            assertTrue("1×4 の幅が縮んでいる（幅=${child4.width} 倍率=${child4.scaleX}）", child4.width * child4.scaleX >= frameW - 4f)
        } finally {
            preview.dispose()
        }
    }

    // ------------------------------------------------- デザインカード（タブ廃止） --//

    @Test
    fun theDesignCardSummaryHasNoTabName() {
        val activity = org.robolectric.Robolectric.buildActivity(MainActivity::class.java)
            .setup().get()
        val state = AppState(activity)
        state.refresh()
        state.chooseStyle(WidgetUpdater.Style.M3)
        val look = Look.read(activity)
        val summary = state.m3DesignLabel(look.design)
        assertEquals("ダイナミック（テーマ色）", summary)
        // タブ名（ウィジェット / ジャケ写 / ボタン）をサマリーに足していない。
        for (tab in listOf("ウィジェット", "ジャケ写", "ボタン")) {
            assertTrue("サマリーにタブ名が残っている: $tab", !summary.contains(tab))
        }
    }

    // ------------------------------------------------------------ Music Now --//

    @Test
    fun quarterSecondTicksAddUpToFortySeconds() {
        // 歌詞ON時のティック（250ms）で 40秒ぶん聴いた場合。
        // 以前は diff / 1000 = 0 秒が返り続け、0回・0分のままだった。
        val jan = timeOf(2026, 1, 15, 12)
        var position = 0L
        var elapsed = 0L
        var maxSeconds = 0L
        for (tick in 0..160) {
            MusicNowRepository.observe(
                context, "曲A", "歌手A", 60_000L, true, position,
                nowMs = jan + elapsed, elapsedMs = elapsed
            )
            maxSeconds = maxOf(
                maxSeconds,
                MusicNowRepository.sessionSnapshot().second
            )
            position += 250L
            elapsed += 250L
        }
        val snapshot = MusicNowRepository.snapshot(
            context, MusicNowRepository.Period.Month(MusicNowRepository.monthKey(jan))
        )
        assertEquals("40秒ぶん聴いても40秒になっていない", 40L, snapshot.totalSeconds)
        // v3.3.6: 60秒の曲の60%＝36秒。40秒で1回。
        assertEquals("40秒（60秒の曲の60%＝36秒超え）で1回になっていない", 1, snapshot.totalPlays)
        assertEquals(1, snapshot.songs.first().plays)
        assertEquals(40L, snapshot.songs.first().seconds)
        assertEquals(1, snapshot.artists.first().plays)
        assertTrue("セッションの秒数も40秒になっていない（$maxSeconds）", maxSeconds >= 40L)
    }

    @Test
    fun oneHundredMillisecondTicksAreExactToo() {
        val jan = timeOf(2026, 1, 15, 12)
        var position = 0L
        var elapsed = 0L
        for (tick in 0..100) { // 10秒ぶん
            MusicNowRepository.observe(
                context, "曲C", "歌手C", 240_000L, true, position,
                nowMs = jan + elapsed, elapsedMs = elapsed
            )
            position += 100L
            elapsed += 100L
        }
        val snapshot = MusicNowRepository.snapshot(
            context, MusicNowRepository.Period.Month(MusicNowRepository.monthKey(jan))
        )
        // 100ms の切り捨てで 0 秒にならず、10秒ぴったり。
        assertEquals(10L, snapshot.totalSeconds)
    }

    @Test
    fun resendingTheSameTrackDoesNotResetTheSession() {
        val jan = timeOf(2026, 1, 15, 12)
        var position = 0L
        var elapsed = 0L
        // v3.3.6: 55秒の曲の60%＝33秒。35秒聴けば1回。
        for (tick in 0..35) { // 35秒
            MusicNowRepository.observe(
                context, "曲B", "歌手B", 55_000L, true, position,
                nowMs = jan + elapsed, elapsedMs = elapsed
            )
            position += 1_000L
            elapsed += 1_000L
        }
        val before = MusicNowRepository.sessionSnapshot()
        assertEquals(35L, before.second)
        assertTrue("35秒で1回になっていない", before.third)

        // ジャケ写が遅れて届いた等で、同じ曲のメタデータが再送される。
        MusicNowRepository.onTrackChanged(context, "曲B", "歌手B", SampleArt.bitmap())
        val after = MusicNowRepository.sessionSnapshot()
        assertEquals("同じ曲の再送でセッションが0に戻った", 35L, after.second)
        assertTrue("同じ曲の再送で「1回」が消えた", after.third)

        // 続けて聴くと 36秒。2回目にはならない。
        MusicNowRepository.observe(
            context, "曲B", "歌手B", 55_000L, true, position,
            nowMs = jan + elapsed, elapsedMs = elapsed
        )
        val snapshot = MusicNowRepository.snapshot(
            context, MusicNowRepository.Period.Month(MusicNowRepository.monthKey(jan))
        )
        assertEquals(36L, snapshot.totalSeconds)
        assertEquals(1, snapshot.totalPlays)

        // 本当に別の曲に変わったら、そこから 0 で数え直す。
        MusicNowRepository.onTrackChanged(context, "曲D", "歌手D", null)
        val next = MusicNowRepository.sessionSnapshot()
        assertEquals(0L, next.second)
        assertTrue(!next.third)
    }

    @Test
    fun emptyEntriesStayOutOfTheRankings() {
        // ジャケ写だけ先に保存された等で、plays=0 seconds=0 の曲が残っていても
        // ランキング（曲・アーティスト）には出さない。
        val raw = """
            {"v":1,"months":{"2026-01":{"seconds":600,"plays":2,"last":0,
            "songs":[
              {"title":"空の曲","artist":"空の歌手","plays":0,"seconds":0},
              {"title":"本物の曲","artist":"本物の歌手","plays":1,"seconds":300},
              {"title":"本物の曲2","artist":"本物の歌手","plays":1,"seconds":300}],
            "artists":[
              {"name":"空の歌手","plays":0,"seconds":0},
              {"name":"本物の歌手","plays":2,"seconds":600}],
            "arts":{}}}}
        """.trimIndent()
        context.getSharedPreferences("music_now", Context.MODE_PRIVATE)
            .edit().putString("months", raw).commit()

        val snapshot = MusicNowRepository.snapshot(
            context, MusicNowRepository.Period.Month("2026-01")
        )
        assertEquals("0回の曲がランキングに出ている", 2, snapshot.songs.size)
        assertTrue(snapshot.songs.none { it.title == "空の曲" })
        assertTrue(snapshot.songs.all { it.plays > 0 || it.seconds > 0 })
        assertEquals(1, snapshot.artists.size)
        assertTrue(snapshot.artists.none { it.artist == "空の歌手" })
    }

    @Test
    fun savingWithAnArtOnlyTrackCreatesNoZeroSong() {
        val jan = timeOf(2026, 1, 15, 12)
        MusicNowRepository.onTrackChanged(context, "曲E", "歌手E", SampleArt.bitmap())
        val snapshot = MusicNowRepository.snapshot(
            context, MusicNowRepository.Period.Month(MusicNowRepository.monthKey(jan))
        )
        assertTrue("まだ再生していない曲がランキングに出ている", snapshot.songs.isEmpty())
        assertTrue(snapshot.artists.isEmpty())
        assertTrue(snapshot.isEmpty)
    }

    // ------------------------------------------------------ フェードアニメ --//

    @Test
    fun allThreeFadeSpeedsFadeAndScale() {
        // v3.2-bate12: フェードは合成フレーム（alpha の混色）で行う。anim XML は
        // 古いレイアウトとの互換のため残しているが、中身は **alpha だけ** に
        // そろえる（本人の「アニメーション自体がくそきもい」＝拡大縮小・スライド禁止）。
        val dir = sourceFile("src/main/res/anim")
        for ((speed, ms) in listOf("040" to 400, "070" to 700, "100" to 1000)) {
            val inn = File(dir, "widget_fade_in_$speed.xml").readText()
            assertTrue(inn.contains("fromAlpha=\"0.0\"") && inn.contains("toAlpha=\"1.0\""))
            assertTrue("出る側の長さが違う", inn.contains("duration=\"$ms\""))
            assertTrue("decelerate でない", inn.contains("decelerate"))
            assertFalse("出る側に scale が残っている", inn.contains("<scale"))
            assertFalse("出る側に translate が残っている", inn.contains("<translate"))
            assertFalse("標準タグ以外が入っている", inn.contains("<rotate"))

            val out = File(dir, "widget_fade_out_$speed.xml").readText()
            assertTrue(out.contains("fromAlpha=\"1.0\"") && out.contains("toAlpha=\"0.0\""))
            assertTrue("抜ける側の長さが違う", out.contains("duration=\"$ms\""))
            assertFalse("抜ける側に scale が残っている", out.contains("<scale"))
            assertFalse("抜ける側に translate が残っている", out.contains("<translate"))
        }
        // 合成フレームは2枚・decelerate 気味（最初の1枚で半分以上進む）。
        // v3.2-bate15: 3枚 → 2枚に短縮。
        val alphas = WidgetTransition.frameAlphas()
        assertEquals(2, alphas.size)
        assertTrue("decelerate でない: $alphas", alphas[0] > 1f / 3f && alphas.last() < 1f)
    }

    // ---------------------------------------------------------------- helpers --//

    private fun measure(view: android.view.View, widthPx: Int, heightPx: Int) {
        view.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(widthPx, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(heightPx, android.view.View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, widthPx, heightPx)
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** 裏のスレッドの描画が終わって、目当てのレイアウトの子が貼られるまで待つ。 */
    private fun awaitChild(preview: WidgetPreviewView, layout: Int? = null) {
        repeat(200) {
            shadowOf(Looper.getMainLooper()).idle()
            val child = preview.getChildAt(0)
            if (child != null && child.tag == (layout ?: child.tag)) return
            Thread.sleep(10)
        }
        assertNotNull("プレビューの子が貼られていない（error=${preview.lastError}）", preview.getChildAt(0))
    }

    private fun timeOf(year: Int, month: Int, day: Int, hour: Int): Long =
        Calendar.getInstance(Locale.JAPAN).apply {
            set(year, month - 1, day, hour, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    private fun sourceFile(relative: String): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            for (candidate in listOf(File(dir, relative), File(dir, "app/$relative"))) {
                if (candidate.exists()) return candidate
            }
            dir = dir.parentFile
        }
        throw AssertionError("$relative が見つからない（user.dir=${File("").absolutePath}）")
    }
}
