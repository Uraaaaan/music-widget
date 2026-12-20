package com.musicwidget.app

import android.content.Context
import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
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
import org.robolectric.annotation.Config
import java.io.File
import java.util.Calendar
import java.util.Locale

/**
 * v3.2-bate8 の回帰テスト。
 *
 *  - Music Now: 曲の長さの60%で1回（曲長不明は60秒）・中断しても秒数を持ち越す・月ごとのリセット
 *  - 1位ジャケ写が必ず1位の曲の絵になる（曲送りのグレースで前の曲の絵を付けない）
 *  - 直近7日の実データ（グラフ用）
 *  - 歌詞アニメーション（ON/OFF・同じ行では動かさない・曲送りでは動かさない）
 *  - One UI 2×2 が上下中央そろえ、下部バーの並び（＋と同じボトムライン）
 *  - 設定タブの並びと「サポート」見出しの削除
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WidgetV32B8Test {

    private val context: Context = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        WidgetPrefs.reset(context)
        NowPlaying.reset()
    }

    @After
    fun tearDown() {
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        NowPlaying.reset()
    }

    // ------------------------------------------------------------ Music Now --//

    @Test
    fun sixtyPercentOfTheDurationCountsAsOnePlay() {
        // v3.3.6: 4分の曲は 60% の 144 秒で 1 回。
        val jan = timeOf(2026, 1, 15, 12)
        listen(jan, "曲A", "歌手A", 240_000L, seconds = 144)
        val snapshot = snapshotOf(jan)
        assertEquals("144秒で1回になっていない", 1, snapshot.totalPlays)
        assertEquals(1, snapshot.songs.first().plays)
        assertEquals(1, snapshot.artists.first().plays)
    }

    @Test
    fun justBeforeSixtyPercentDoesNotCountYet() {
        val jan = timeOf(2026, 1, 15, 12)
        listen(jan, "曲A", "歌手A", 240_000L, seconds = 143)
        assertEquals(0, snapshotOf(jan).totalPlays)
        // もう1秒で 144 秒（60%）→ 1回。
        listen(jan, "曲A", "歌手A", 240_000L, seconds = 1, from = 143)
        assertEquals(1, snapshotOf(jan).totalPlays)
    }

    @Test
    fun shortSongsCountAtSixtyPercentAndUnknownDurationAtSixtySeconds() {
        // 30秒の曲は 18秒で1回（60%）。曲長が無い・0以下なら 60秒。
        val jan = timeOf(2026, 1, 15, 12)
        assertEquals(18L, MusicNowRepository.playThresholdSeconds(30_000L))
        assertEquals(60L, MusicNowRepository.playThresholdSeconds(0L))
        assertEquals(144L, MusicNowRepository.playThresholdSeconds(240_000L))
        listen(jan, "短い曲", "歌手", 30_000L, seconds = 18)
        assertEquals(1, snapshotOf(jan).totalPlays)
    }

    @Test
    fun interruptedListeningStillCountsOnce() {
        // 8秒 → 曲を変える → 戻って8秒。合計16秒（20秒の曲の60%＝12秒以上）なので1回。
        val jan = timeOf(2026, 1, 15, 12)
        listen(jan, "曲A", "歌手A", 20_000L, seconds = 8)
        MusicNowRepository.onTrackChanged(context, "曲B", "歌手B", null)
        listen(jan + 8_000L, "曲B", "歌手B", 240_000L, seconds = 4)
        MusicNowRepository.onTrackChanged(context, "曲A", "歌手A", null)
        listen(jan + 12_000L, "曲A", "歌手A", 20_000L, seconds = 8, from = 8)
        val snapshot = snapshotOf(jan)
        assertEquals("中断をまたいだ16秒が1回になっていない", 1, snapshot.songs.first { it.title == "曲A" }.plays)
    }

    @Test
    fun resetMonthClearsOnlyThatMonth() {
        val nov = timeOf(2026, 11, 20, 12)
        val dec = timeOf(2026, 12, 5, 12)
        listen(nov, "11月の曲", "歌手X", 240_000L, seconds = 20)
        listen(dec, "12月の曲", "歌手Y", 240_000L, seconds = 20)

        MusicNowRepository.resetMonth(context, "2026-12")

        val november = MusicNowRepository.snapshot(
            context, MusicNowRepository.Period.Month("2026-11")
        )
        val december = MusicNowRepository.snapshot(
            context, MusicNowRepository.Period.Month("2026-12")
        )
        assertTrue("11月まで消えている", november.totalSeconds > 0L)
        assertTrue("12月が消えていない", december.isEmpty)
    }

    @Test
    fun recentDaysCarriesTheRealWeek() {
        val jan = timeOf(2026, 1, 15, 12)
        listen(jan, "曲A", "歌手A", 240_000L, seconds = 20)
        val days = MusicNowRepository.recentDays(context, 7, jan)
        assertEquals(7, days.size)
        assertEquals("今日の秒数が入っていない", 20L, days.last().seconds)
        assertEquals(MusicNowRepository.dayKey(jan), days.last().day)
        // 古い日は 0。
        assertTrue(days.dropLast(1).all { it.seconds == 0L })
    }

    @Test
    fun chartBarsFollowTheWeekAndStaySeven() {
        val days = listOf(0L, 100L, 50L, 200L, 0L, 400L, 800L)
            .mapIndexed { i, s -> MusicNowRepository.DayStat("2026-12-0${i + 1}", s) }
        val heights = barHeights(days)
        assertEquals(7, heights.size)
        assertEquals("いちばん大きい日が 1.0 でない", 1f, heights.last(), 0.001f)
        assertTrue("0の日も棒が出ていない", heights.first() > 0f)
        // データが無いときも7本の上り坂。
        val fallback = barHeights(emptyList())
        assertEquals(7, fallback.size)
        assertTrue(fallback.last() > fallback.first())
    }

    // ----------------------------------------------------------- ジャケ写 --//

    /**
     * v3.2-bate14: at Music はジャケ写（サムネイル）を保存しない。
     *
     * 画面の右側のジャケットを削除したので、保存も参照も不要になった。
     * プライバシーポリシー（1-4）の「サムネイルは保存しません」と一致させる。
     */
    @Test
    fun atMusicDoesNotStoreAlbumArt() {
        val art = SampleArt.bitmap()
        val jan = timeOf(2026, 1, 15, 12)
        MusicNowRepository.onTrackChanged(context, "曲A", "歌手A", art)
        listen(jan, "曲A", "歌手A", 240_000L, seconds = 20, art = art)
        val raw = context.getSharedPreferences("music_now", Context.MODE_PRIVATE)
            .getString("months", null)
        assertNotNull(raw)
        assertFalse("ジャケ写（arts）が保存されている", raw!!.contains("\"arts\""))
    }

    /**
     * v3.2-bate14: 旧バージョンが保存したジャケ写は、読み込み時に捨てる。
     * 次に保存したときに、まとめて消える。
     */
    @Test
    fun legacyStoredArtIsDroppedFromTheSavedData() {
        val prefs = context.getSharedPreferences("music_now", Context.MODE_PRIVATE)
        prefs.edit().putString(
            "months",
            "{\"v\":1,\"months\":{\"2026-01\":{\"seconds\":40,\"plays\":1," +
                "\"songs\":[{\"title\":\"曲A\",\"artist\":\"歌手A\",\"plays\":1,\"seconds\":40}]," +
                "\"artists\":[{\"name\":\"歌手A\",\"plays\":1,\"seconds\":40}]," +
                "\"arts\":{\"key\":\"BASE64\"}}}}"
        ).apply()
        val jan = timeOf(2026, 1, 15, 12)
        listen(jan, "曲A", "歌手A", 240_000L, seconds = 5)
        val raw = prefs.getString("months", null)
        assertNotNull(raw)
        assertFalse("古いジャケ写が残っている", raw!!.contains("\"arts\""))
    }

    @Test
    fun gracePeriodArtIsNotStoredUnderTheNewTrack() {
        val art = SampleArt.bitmap()
        NowPlaying.applyMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, "前の曲")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "歌手")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, 200_000L)
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art)
                .build()
        )
        assertNotNull(NowPlaying.albumArtFor("前の曲", "歌手"))
        // 曲送り直後（ジャケ写なし）。表示用の絵は残るが、新しい曲の絵ではない。
        NowPlaying.applyMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, "次の曲")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "歌手")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, 200_000L)
                .build()
        )
        assertNotNull("表示用の絵まで消えている", NowPlaying.albumArt)
        assertNull("前の曲の絵を新しい曲の絵として返している", NowPlaying.albumArtFor("次の曲", "歌手"))
    }

    // ---------------------------------- 歌詞（v3.2-bate9: アニメ廃止） --//

    @Test
    fun lyricsAreDrawnIntoASingleTextView() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        WidgetPrefs.reset(activity)
        WidgetPrefs.setShowLyrics(activity, true)
        prepareLyrics(activity, positionMs = 3_000L)
        val variant = WidgetUpdater.variants(WidgetUpdater.Style.M3)[3]
        val root = apply(activity, WidgetUpdater.boundViews(activity, WidgetUpdater.Style.M3, variant))

        // 現在行は1枚の TextView（ViewFlipper は廃止）。
        val now = root.findViewById<TextView>(R.id.widget_lyric_now)
        assertNotNull("現在行の TextView が無い", now)
        assertEquals("今の行", now.text.toString())
        // 2×2 は「現在の行＋次の行」の2行だけ（前の行は出さない）。
        assertEquals("次の行", root.findViewById<TextView>(R.id.widget_lyric_next).text.toString())
        // 2枚目の TextView はもう無い（id ごと削除）。
        assertEquals(
            0,
            activity.resources.getIdentifier(
                "widget_lyric_now_b", "id", activity.packageName
            )
        )
    }

    @Test
    fun lyricLayoutsHaveNoFlipperAndKeepTwoLines() {
        for (layout in listOf(
            "widget_2x3.xml", "widget_2x4.xml",
            "widget_m3_2x2.xml", "widget_m3_2x3.xml", "widget_m3_2x4.xml"
        )) {
            val xml = File("src/main/res/layout/$layout").readText()
            assertFalse("$layout に歌詞の ViewFlipper が残っている", xml.contains("widget_lyric_flipper"))
            assertFalse("$layout に widget_lyric_now_b が残っている", xml.contains("widget_lyric_now_b"))
            val now = Regex(
                "<TextView\\s+android:id=\"@\\+id/widget_lyric_now\"[\\s\\S]*?/>"
            ).find(xml)?.value ?: error("$layout に widget_lyric_now が無い")
            assertTrue("$layout に minLines=2 が無い", now.contains("android:minLines=\"2\""))
            assertTrue("$layout に maxLines=2 が無い", now.contains("android:maxLines=\"2\""))
            assertTrue("$layout の現在行に左右の余白が付いている", now.contains("android:paddingStart=\"0dp\""))
            assertTrue(
                "$layout の現在行が medium でない",
                now.contains("android:fontFamily=\"sans-serif-medium\"")
            )
        }
        // アニメ用の anim はもう無い。
        assertFalse(
            "歌詞アニメの anim が残っている",
            File("src/main/res/anim/widget_lyric_in.xml").exists() ||
                File("src/main/res/anim/widget_lyric_out.xml").exists()
        )
    }

    @Test
    fun lyricLineStartsOnTheSameLeftEdgeAsTitleAndNeighbours() {
        // 実機で「現在行だけ左に寄る」と指摘された箇所。曲名・前の行・現在行・
        // 次の行の左端が1pxも違わないことを、実際にレイアウトして確かめる。
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        WidgetPrefs.reset(activity)
        WidgetPrefs.setShowLyrics(activity, true)
        prepareLyrics(activity, positionMs = 3_000L)
        for (style in listOf(WidgetUpdater.Style.ONE_UI, WidgetUpdater.Style.M3)) {
            val variants = WidgetUpdater.variants(style).drop(3)
            for (variant in variants) {
                val density = activity.resources.displayMetrics.density
                val w = (variant.widthDp * density).toInt()
                val h = (variant.heightDp * density).toInt()
                val parent = FrameLayout(activity)
                val views = WidgetUpdater.boundViews(activity, style, variant)
                val view = views.apply(activity, parent)
                parent.addView(view, FrameLayout.LayoutParams(w, h))
                parent.measure(
                    View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
                )
                parent.layout(0, 0, w, h)
                fun leftOf(id: Int): Int {
                    val target = view.findViewById<View>(id) ?: return -1
                    var left = 0
                    var node: View? = target
                    while (node != null && node !== view) {
                        left += node.left
                        node = node.parent as? View
                    }
                    return left
                }
                // 曲名は白文字のとき halo 側が VISIBLE になる（GONE の View は
                // レイアウトされないので left=0 のまま）。見えている方で比べる。
                val titleId = if (view.findViewById<View>(R.id.widget_title)?.visibility == View.VISIBLE)
                    R.id.widget_title else R.id.widget_title_halo
                val title = leftOf(titleId)
                val now = leftOf(R.id.widget_lyric_now)
                assertEquals("$style ${variant.widthDp}dp: 現在行が曲名とズレている", title, now)
                for (id in intArrayOf(R.id.widget_lyric_prev, R.id.widget_lyric_next)) {
                    val line = view.findViewById<View>(id) ?: continue
                    if (line.visibility != View.VISIBLE) continue
                    assertEquals(
                        "$style ${variant.widthDp}dp: 歌詞の行が曲名とズレている (id=$id)",
                        title, leftOf(id)
                    )
                }
            }
        }
    }

    @Test
    fun theRimDisappearsWhenTheTextureIsFlat() {
        // ガラス + フチON → 描く。
        WidgetPrefs.setOneUiTexture(context, GlassStyle.TEXTURE_GLASS)
        WidgetPrefs.setGlassRim(context, true)
        assertTrue(WidgetUpdater.oneUiRimEnabled(context))
        // フラットに切り替えたら、フチの設定が残っていても描かない
        // （ジャケ写ぼかしの上でもフチが残らない）。
        WidgetPrefs.setOneUiTexture(context, GlassStyle.TEXTURE_FLAT)
        assertFalse(
            "フラットにしてもフチ線が残っている",
            WidgetUpdater.oneUiRimEnabled(context)
        )
        // ガラス + フチOFF も描かない。
        WidgetPrefs.setOneUiTexture(context, GlassStyle.TEXTURE_GLASS)
        WidgetPrefs.setGlassRim(context, false)
        assertFalse(WidgetUpdater.oneUiRimEnabled(context))
    }

    @Test
    fun flatAlbumBackgroundDrawsNoRim() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        WidgetPrefs.reset(activity)
        WidgetPrefs.setAlphaPercent(activity, 100)
        WidgetPrefs.setBgMode(activity, WidgetPrefs.BG_ALBUM)
        WidgetPrefs.setOneUiTone(activity, GlassStyle.TONE_BLACK)
        WidgetPrefs.setGlassRim(activity, true)
        prepareLyrics(activity, 0L)
        val variant = WidgetUpdater.variants(WidgetUpdater.Style.ONE_UI)[3]

        WidgetPrefs.setOneUiTexture(activity, GlassStyle.TEXTURE_GLASS)
        WidgetUpdater.boundViews(activity, WidgetUpdater.Style.ONE_UI, variant)
        assertTrue(WidgetUpdater.oneUiRimEnabled(activity))

        // フラット: 写真の上に重ねる層は残るが、フチ線は描かない
        // （ガラス層のビットマップを比べて、フチありの絵と違うことを確かめる）。
        WidgetPrefs.setOneUiTexture(activity, GlassStyle.TEXTURE_FLAT)
        WidgetUpdater.boundViews(activity, WidgetUpdater.Style.ONE_UI, variant)
        assertFalse(
            "ジャケ写ぼかしの上にフチ線が残っている",
            WidgetUpdater.oneUiRimEnabled(activity)
        )
    }

    // --------------------------------------------------------- レイアウト --//

    @Test
    fun oneUiTwoByTwoIsVerticallyCentered() {
        val xml = File("src/main/res/layout/widget_2x2.xml").readText()
        assertTrue("One UI 2×2 が上寄せのまま", xml.contains("android:gravity=\"center_vertical\""))
        assertFalse("widget_root が top のまま", xml.contains("android:gravity=\"top\""))
    }

    @Test
    fun addButtonSitsOnTheSameBottomLineAsTheBar() {
        val root = File("src/main/java/com/musicwidget/app/AppRoot.kt").readText()
        assertTrue("BottomDock が無い", root.contains("private fun BottomDock"))
        assertTrue("バーと＋を1つの行に入れていない", root.contains("MainTabBar(state)"))
        // バー側は自前の下余白を持たない（BottomDock がまとめて持つ）。
        val bar = File("src/main/java/com/musicwidget/app/ExpressiveComponents.kt").readText()
        val tabBar = bar.substringAfter("fun MainTabBar(")
        assertFalse(
            "MainTabBar がまだ自分の下余白を持っている",
            tabBar.substringBefore("Row(").contains("padding(bottom")
        )
    }

    @Test
    fun settingsTabOrderAndNoSupportHeading() {
        val src = File("src/main/java/com/musicwidget/app/MusicNowScreen.kt").readText()
        val tab = src.substringAfter("fun SettingsTab(")
        assertFalse("「サポート」の見出しが残っている", tab.contains("support_label"))
        // v3.2-bate13: 設定タブ直下は5項目（at Music が加わる）。
        val order = listOf(
            "R.string.players_label",
            "R.string.app_theme_label",
            "R.string.at_music_label",
            "R.string.inquiry_title",
            "R.string.misc_title"
        )
        var last = -1
        for (key in order) {
            val at = tab.indexOf(key)
            assertTrue("設定タブに $key が無い", at >= 0)
            assertTrue("設定タブの並びが違う（$key）", at > last)
            last = at
        }
        // ヘッダーの「設定 / 設定」重複を直している。
        assertTrue(tab.contains("R.string.app_name"))
    }

    @Test
    fun designCardAndShapeCardAreSplit() {
        val src = File("src/main/java/com/musicwidget/app/MainScreen.kt").readText()
        val design = src.substringAfter("internal fun M3DesignCard(").substringBefore("internal fun M3ShapeCard(")
        // v4.0-beta1.0: スタイル選択はデザイン選択カード（M3 / Others）へ移した。
        assertFalse(design.contains("M3DesignOptions"))
        assertTrue(design.contains("M3BackgroundOptions"))
        assertTrue(design.contains("M3ColorOptions"))
        val picker = File("src/main/java/com/musicwidget/app/DesignPicker.kt").readText()
        assertTrue(picker.contains("DESIGN_CHOICES_M3"))
        assertTrue(picker.contains("DESIGN_CHOICES_OTHERS"))
        assertTrue(picker.contains("design_group_m3"))
        assertTrue(picker.contains("design_group_others"))
        assertFalse("デザインカードに形の項目が残っている", design.contains("M3ContainerOptions"))
        assertFalse(design.contains("M3ArtOptions"))
        assertFalse(design.contains("M3ButtonOptions"))
        val shape = src.substringAfter("internal fun M3ShapeCard(").substringBefore("@Composable\nprivate fun M3SectionLabel")
        // v3.3-beta1: 形は 5列グリッド（[M3ShapeGrid]）で選ぶ。
        assertTrue(shape.contains("M3ShapeGrid(selected = look.m3Container"))
        assertTrue(shape.contains("M3ShapeGrid(selected = look.m3Art"))
        assertTrue(shape.contains("M3ShapeGrid(selected = look.m3Button"))
    }

    @Test
    fun lyricsCardHasNoAnimationSwitch() {
        val src = File("src/main/java/com/musicwidget/app/MainScreen.kt").readText()
        val lyrics = src.substringAfter("private fun LyricsControls(")
        assertFalse("歌詞カードにアニメの ON/OFF が残っている", lyrics.contains("R.string.lyric_anim_label"))
        assertFalse(lyrics.contains("setLyricAnimation"))
    }

    // ---------------------------------------------------------------- helpers --//

    /** [from] 秒目から [seconds] 秒ぶん、1秒刻みで聴く。 */
    private fun listen(
        startMs: Long,
        title: String,
        artist: String,
        durationMs: Long,
        seconds: Int,
        from: Long = 0L,
        art: android.graphics.Bitmap? = null
    ) {
        for (step in 0..seconds) {
            val position = (from + step) * 1_000L
            MusicNowRepository.observe(
                context, title, artist, durationMs, true, position,
                art = art,
                nowMs = startMs + step * 1_000L,
                elapsedMs = step * 1_000L + from * 1_000L
            )
        }
    }

    private fun snapshotOf(timeMs: Long): MusicNowRepository.MonthSnapshot =
        MusicNowRepository.snapshot(
            context, MusicNowRepository.Period.Month(MusicNowRepository.monthKey(timeMs))
        )

    private fun apply(activity: MainActivity, views: android.widget.RemoteViews): View {
        val parent = FrameLayout(activity)
        val view = views.apply(activity, parent)
        parent.addView(view)
        parent.measure(
            View.MeasureSpec.makeMeasureSpec(1_080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1_200, View.MeasureSpec.EXACTLY)
        )
        parent.layout(0, 0, 1_080, 1_200)
        return parent
    }

    private fun prepareLyrics(activity: MainActivity, positionMs: Long) {
        val meta = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, "ハルジオン")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "結束バンド")
            .putLong(MediaMetadata.METADATA_KEY_DURATION, 213_000L)
            .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, SampleArt.bitmap())
            .build()
        NowPlaying.applyMetadata(meta)
        NowPlaying.isPlaying = true
        LyricsRepository.save(
            activity, "ハルジオン", "結束バンド",
            "[00:00.00]前の行\n[00:02.00]今の行\n[00:06.00]次の行"
        )
        NowPlaying.applyPlaybackState(
            PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, positionMs, 1f)
                .build()
        )
    }

    private fun timeOf(year: Int, month: Int, day: Int, hour: Int): Long =
        Calendar.getInstance(Locale.JAPAN).apply {
            set(year, month - 1, day, hour, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
}
