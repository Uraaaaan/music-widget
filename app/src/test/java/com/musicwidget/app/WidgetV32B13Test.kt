package com.musicwidget.app

import android.content.Context
import org.junit.After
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

/**
 * v3.2-bate13 の仕様テスト。
 *
 *  1. フェードを 0.35〜0.4 秒へ短縮（3枚のまま・約95ms 間隔）
 *  2. 日本語の曲は英訳・ローマ字の歌詞を出さない（歌詞なし扱い）
 *  3. One UI 2×2 の ⏮ ▶ ⏭ を中央寄りに（20dp → 12dp）
 *  4. Music Now → at Music への改名（データは引き継ぐ）
 *  5. at Music の集計 ON / OFF（設定直下・既定 ON・過去データは消さない）
 *  6. One UI の「形」廃止（常に標準）
 *  7. Material 3 のスカラップ削除（保存値はラウンデッドへ）
 *  8. 設定＞その他＞「準備」は許可済みなら非表示
 *  9. デザインタブの文言・構成（質感・表示・アニメーション・歌詞の移動）
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class WidgetV32B13Test {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @After
    fun tearDown() {
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        NowPlaying.reset()
        WidgetTransition.resetForTest()
        WidgetPrefs.reset(context)
    }

    // ------------------------------------------------ 1. フェードの短縮 --//

    @Test
    fun theFadeFinishesInAboutQuarterOfASecond() {
        // v3.2-bate15: 0.38 秒 → 0.27 秒。
        assertEquals(270, WidgetPrefs.FADE_DEFAULT_MS)
        // 中間フレームは 2 枚（1/3・2/3）。
        assertEquals(2, WidgetTransition.FRAME_COUNT)
        // 270 / 3 = 90ms 間隔。
        assertEquals(90L, WidgetTransition.frameIntervalMs(270))
        // 2枚 + 最後の実物更新 = 90 × 3 = 270ms。
        assertEquals(270L, WidgetTransition.frameIntervalMs(270) * 3)
        // 後始末はアニメ + 100ms。
        assertEquals(370L, WidgetPrefs.fadeDurationMs(context) + 100L)
    }

    @Test
    fun oldFadeSpeedsAreRewrittenToTheShortOne() {
        val store = WidgetPrefs.store(context)
        for (old in listOf(300, 400, 500, 700, 800, 1000)) {
            store.edit().putInt("fade_duration_ms", old).commit()
            assertEquals(270, WidgetPrefs.fadeDurationMs(context))
            assertEquals(270, store.getInt("fade_duration_ms", 0))
        }
    }

    // -------------------------------------- 2. 日本語曲の英語歌詞を禁止 --//

    @Test
    fun aJapaneseSongWithOnlyEnglishLyricsReturnsNoLyrics() {
        val english = "[00:10.00]I love you so much\n[00:20.00]Never let me go"
        val result = LyricsRepository.fetchLyrics(
            "ラブソングが歌えない", "結束バンド", "", 213_000L
        ) { url ->
            when {
                url.contains("api/get") -> """{"syncedLyrics": "$english"}"""
                url.contains("api/search") -> """[{"syncedLyrics": "$english", "duration": 213.0}]"""
                else -> null
            }
        }
        assertNull("日本語の曲なのに英語の歌詞を返している: $result", result)
    }

    @Test
    fun aJapaneseSongStillUsesKanaLyrics() {
        val japanese = "[00:10.00]だまって聞いて\n[00:20.00]夜を越えて"
        val result = LyricsRepository.fetchLyrics(
            "ラブソングが歌えない", "結束バンド", "", 213_000L
        ) { url ->
            if (url.contains("api/get")) """{"syncedLyrics": "$japanese"}""" else null
        }
        assertNotNull(result)
        assertTrue(LyricsSource.hasKana(result))
    }

    @Test
    fun aNonJapaneseSongCanStillUseEnglishLyrics() {
        val english = "[00:10.00]I love you so much"
        val result = LyricsRepository.fetchLyrics(
            "Layla", "Eric Clapton", "", 213_000L
        ) { url ->
            if (url.contains("api/get")) """{"syncedLyrics": "$english"}""" else null
        }
        assertEquals(english, result)
    }

    @Test
    fun lyricsAreNeverWrittenToDiskAndOldCachesAreDeleted() {
        LyricsRepository.resetForTest()
        for (name in listOf("lyric_cache", "lyric_cache_v2", "lyric_cache_v3")) {
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
                .putString("k_" + LyricsRepository.key("ラブソングが歌えない", "結束バンド"), "x")
                .commit()
        }
        assertFalse(
            "旧キャッシュを取得済みとして使っている",
            LyricsRepository.hasEntry(context, "ラブソングが歌えない", "結束バンド")
        )
        LyricsRepository.hasEntry(context, "別の曲", "別の歌手")
        for (name in listOf("lyric_cache", "lyric_cache_v2", "lyric_cache_v3")) {
            assertTrue(
                "旧キャッシュ（$name）が消えていない",
                context.getSharedPreferences(name, Context.MODE_PRIVATE).all.isEmpty()
            )
        }
        // 新しく取得した歌詞も、ディスクには書かれない。
        NowPlaying.title = "ラブソングが歌えない"
        NowPlaying.artist = "結束バンド"
        LyricsRepository.save(context, "ラブソングが歌えない", "結束バンド", "[00:01.00]だまって聞いて")
        for (name in listOf("lyric_cache", "lyric_cache_v2", "lyric_cache_v3")) {
            assertTrue(
                "歌詞がディスク（$name）に書かれている",
                context.getSharedPreferences(name, Context.MODE_PRIVATE).all.isEmpty()
            )
        }
    }

    @Test
    fun theLyricsLiveInMemoryForOnlyTheCurrentSong() {
        LyricsRepository.resetForTest()
        NowPlaying.title = "ひとつめの曲"
        NowPlaying.artist = "歌手A"
        LyricsRepository.save(context, "ひとつめの曲", "歌手A", "[00:01.00]ひとつめの歌詞")
        assertEquals(1, LyricsRepository.lines(context)?.size)
        assertTrue(LyricsRepository.hasEntry(context, "ひとつめの曲", "歌手A"))

        // 曲が変わると、前の曲の歌詞は表示に使わない。
        NowPlaying.title = "ふたつめの曲"
        NowPlaying.artist = "歌手B"
        assertNull("前の曲の歌詞が残っている", LyricsRepository.lines(context))

        // 次の曲の歌詞を入れても、1曲ぶんだけ（前の曲は消える）。
        LyricsRepository.save(context, "ふたつめの曲", "歌手B", "[00:01.00]ふたつめの歌詞")
        assertEquals(1, LyricsRepository.lines(context)?.size)
        assertFalse(
            "2曲ぶん持っている",
            LyricsRepository.hasEntry(context, "ひとつめの曲", "歌手A")
        )
    }

    // ---------------------------------------- 3. 2×2 のボタンを中央寄り --//

    @Test
    fun theTwoByTwoPlayButtonIsCentredWithTwelveDpMargins() {
        val xml = File("src/main/res/layout/widget_2x2_stock.xml").readText()
        val play = xml.substringAfter("android:id=\"@+id/widget_play\"")
            .substringBefore("/>")
        assertTrue("▶ の左マージンが 12dp でない", play.contains("android:layout_marginStart=\"12dp\""))
        assertTrue("▶ の右マージンが 12dp でない", play.contains("android:layout_marginEnd=\"12dp\""))
        assertFalse("20dp のマージンが残っている", play.contains("android:layout_marginStart=\"20dp\""))
    }

    // ------------------------------------------ 4. Music Now → at Music --//

    @Test
    fun theNameIsAtMusicEverywhereTheUserSeesIt() {
        assertEquals("at Music", context.getString(R.string.music_now_title))
        assertEquals("at Music", context.getString(R.string.tab_music_now))
        assertEquals("at Music", context.getString(R.string.at_music_label))
        assertEquals("at Music のまとめ", context.getString(R.string.share_card_subject))
        assertEquals("at Music を共有", context.getString(R.string.share_card_chooser))
        assertTrue(context.getString(R.string.reset_music_now_title).startsWith("at Music"))
        assertTrue(context.getString(R.string.reset_subtitle).startsWith("at Music"))
    }

    @Test
    fun atMusicStillReadsTheExistingAggregateData() {
        val now = Calendar.getInstance().apply {
            set(Calendar.YEAR, 2026)
            set(Calendar.MONTH, Calendar.DECEMBER)
            set(Calendar.DAY_OF_MONTH, 8)
            set(Calendar.HOUR_OF_DAY, 12)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        // v3.3.6: 30秒の曲の60%＝18秒なので、20秒聴けば1回として集計に載る。
        for (step in 0..20) {
            MusicNowRepository.observe(
                context, "曲", "歌手", 30_000L, true,
                step * 1_000L, art = null,
                nowMs = now + step * 1_000L,
                elapsedMs = step * 1_000L
            )
        }
        val snapshot = MusicNowRepository.snapshot(
            context, MusicNowRepository.Period.Month("2026-12")
        )
        assertFalse("保存済みの集計が読めていない", snapshot.isEmpty)
        assertEquals(1, snapshot.songs.size)
        assertEquals("曲", snapshot.songs.first().title)
    }

    // --------------------------------------------- 5. at Music の ON/OFF --//

    @Test
    fun atMusicCanBeTurnedOnAndOff() {
        WidgetPrefs.reset(context)
        // v3.2-bate14: 既定は OFF（再生履歴を勝手に集めない）。
        WidgetPrefs.setAtMusicEnabled(context, true)
        assertTrue("オンにできない", WidgetPrefs.atMusicEnabled(context))
        WidgetPrefs.setAtMusicEnabled(context, false)
        assertFalse(WidgetPrefs.atMusicEnabled(context))
        WidgetPrefs.setAtMusicEnabled(context, true)
        assertTrue(WidgetPrefs.atMusicEnabled(context))
    }

    @Test
    fun turningAtMusicOffKeepsThePastAggregate() {
        val now = Calendar.getInstance().apply {
            set(Calendar.YEAR, 2026)
            set(Calendar.MONTH, Calendar.DECEMBER)
            set(Calendar.DAY_OF_MONTH, 8)
            set(Calendar.HOUR_OF_DAY, 12)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        for (step in 0..20) {
            MusicNowRepository.observe(
                context, "曲", "歌手", 240_000L, true,
                step * 1_000L, art = null,
                nowMs = now + step * 1_000L,
                elapsedMs = step * 1_000L
            )
        }
        WidgetPrefs.setAtMusicEnabled(context, false)
        val snapshot = MusicNowRepository.snapshot(
            context, MusicNowRepository.Period.Month("2026-12")
        )
        assertFalse("OFF にしたら過去の集計が消えた", snapshot.isEmpty)
    }

    @Test
    fun theListenerDoesNotAggregateWhileAtMusicIsOff() {
        val src = File("src/main/java/com/musicwidget/app/MusicNotificationListener.kt")
            .readText()
        assertTrue(
            "集計の前に ON/OFF を見ていない",
            src.contains("if (!WidgetPrefs.atMusicEnabled(this)) return")
        )
        // v3.2-bate15: ティッカーの判定は ProgressSync に切り出したが、
        // at Music が OFF ならティッカーも回さない（従来どおり）。
        assertTrue(
            "ティッカーが OFF でも回っている",
            src.contains("atMusicOn = WidgetPrefs.atMusicEnabled(this)")
        )
    }

    // ------------------------------------------------ 6. One UI の形廃止 --//

    @Test
    fun oneUiAlwaysDrawsTheStandardShape() {
        WidgetPrefs.setOneUiShape(context, OneUiShape.LEAF_A)
        assertEquals(OneUiShape.STANDARD, WidgetPrefs.oneUiShape(context))
        assertEquals(
            "保存値が標準に戻っていない",
            OneUiShape.STANDARD,
            WidgetPrefs.store(context).getString("oneui_shape", null)
        )
        // 旧値が直接残っていても標準として読む。
        WidgetPrefs.store(context).edit().putString("oneui_shape", OneUiShape.ROUND).commit()
        assertEquals(OneUiShape.STANDARD, WidgetPrefs.oneUiShape(context))
    }

    @Test
    fun theShapeCardIsGoneFromTheDesignTab() {
        val src = File("src/main/java/com/musicwidget/app/MainScreen.kt").readText()
        assertFalse("One UI の形カードが残っている", src.contains("private fun OneUiShapeCard("))
        assertFalse("形カードを並べている", src.contains("OneUiShapeCard(state"))
        assertFalse("シェイプ選択が残っている", src.contains("private fun ShapeRow("))
    }

    // ------------------------------------------ 7. M3 のスカラップ削除 --//

    @Test
    fun aSavedScallopFallsBackToTheNearestShape() {
        // v3.3-beta2: 12ローブのスカラップ（scallop）はカタログから外れたので、
        // 保存値は近い形（scallop16）へ読み替える。未知の値だけがスクワークルへ落ちる。
        WidgetPrefs.store(context).edit().putString("m3_art_shape", M3Style.ART_SCALLOP).commit()
        // 形のカタログから外れた保存値は、読み出しで既定（スクワークル）へ落ちる。
        assertEquals(WidgetShapes.SQUIRCLE, WidgetPrefs.m3ArtShape(context))
        // 形の ID としては、近い形（scallop16）へ読み替える（全面ジャケットなどで使う）。
        assertEquals(WidgetShapes.SCALLOP16, WidgetShapes.normalize(M3Style.ART_SCALLOP))
        WidgetPrefs.store(context).edit().putString("m3_art_shape", "unknown_shape").commit()
        assertEquals(M3Style.ART_SQUIRCLE, WidgetPrefs.m3ArtShape(context))
        // ボタンも同じ（知らない値だけ角丸へ）。
        WidgetPrefs.store(context).edit().putString("m3_button_shape", "unknown_shape").commit()
        assertEquals(M3Style.BUTTON_ROUND, WidgetPrefs.m3ButtonShape(context))
        // カタログに残っているスカラップは、新しく保存できる。
        WidgetPrefs.setM3ArtShape(context, WidgetShapes.SCALLOP16)
        WidgetPrefs.setM3ButtonShape(context, WidgetShapes.SCALLOP16)
        assertEquals(WidgetShapes.SCALLOP16, WidgetPrefs.m3ArtShape(context))
        assertEquals(WidgetShapes.SCALLOP16, WidgetPrefs.m3ButtonShape(context))
    }

    @Test
    fun theScallopIsNotInTheShapeChoices() {
        val src = File("src/main/java/com/musicwidget/app/MainScreen.kt").readText()
        val art = src.substringAfter("private fun M3ArtOptions(")
            .substringBefore("private fun M3ButtonOptions(")
        val button = src.substringAfter("private fun M3ButtonOptions(")
            .substringBefore("private fun previewWidthDp(")
        assertFalse("ジャケットの形にスカラップが残っている", art.contains("ART_SCALLOP"))
        assertFalse("ボタンの形にスカラップが残っている", button.contains("BUTTON_SCALLOP"))
    }

    // ---------------------------------------- 8. 準備は許可済みで非表示 --//

    @Test
    fun thePrepareRowIsHiddenOnceNotificationAccessIsGranted() {
        val src = File("src/main/java/com/musicwidget/app/SettingsScreens.kt").readText()
        val other = src.substringAfter("private fun MiscDetail(")
            .substringBefore("// -------------------------------------------------- プライバシーポリシー --")
        assertTrue("許可済みの判定が無い", other.contains("if (!state.granted)"))
        val guarded = other.substringAfter("if (!state.granted)")
            .substringBefore("SheetItem(")
        val prepare = other.substringAfter("if (!state.granted)")
            .substringBefore("R.string.steps_title")
        assertTrue("準備が条件の中に無い", prepare.contains("R.string.section_prepare"))
        assertTrue(guarded.isNotEmpty())
    }

    // --------------------------------- 9. デザインタブの文言・構成 --//

    @Test
    fun theDesignTabUsesTheNewWording() {
        assertEquals("ジャケットぼかし", context.getString(R.string.bg_album))
        assertEquals("質感", context.getString(R.string.texture_card_title))
        assertEquals("表示", context.getString(R.string.text_card_title))
        assertEquals("アニメーション", context.getString(R.string.transition_card_title))
        assertEquals("ジャケットぼかし", context.getString(R.string.design_blur1))
        assertEquals("2色グラデーション", context.getString(R.string.design_twotone))
        assertEquals("ダイナミック（テーマ色）", context.getString(R.string.design_classic))
        assertEquals("ジャケットの形", context.getString(R.string.m3_art_label))
    }

    @Test
    fun lyricsHaveTheirOwnCardForBothStyles() {
        val src = File("src/main/java/com/musicwidget/app/MainScreen.kt").readText()
        // v3.3-beta7: 本人の指定で、独立した「歌詞」カードを復活させた。
        assertTrue("独立した歌詞カードが無い", src.contains("private fun LyricsCard("))
        val title = src.substringAfter("private fun TitleCard(")
            .substringBefore("private fun LyricsCard(")
        assertFalse("表示カードに歌詞が残っている", title.contains("LyricsControls(state, look)"))
        val oneUi = src.substringAfter("if (style == WidgetUpdater.Style.ONE_UI) {")
            .substringBefore("} else {")
        assertTrue("One UI に歌詞カードが無い", oneUi.contains("LyricsCard("))
        val m3 = src.substringAfter("if (style == WidgetUpdater.Style.ONE_UI) {")
            .substringAfter("} else {")
            .substringBefore("Spacer(Modifier.height(8.dp))")
        assertTrue("M3 に歌詞カードが無い", m3.contains("LyricsCard("))
        // カードの中に、以前「表示」にあった4項目（表示・微調整・取り直し・指定）を入れる。
        val card = src.substringAfter("private fun LyricsCard(")
            .substringBefore("private fun LyricsControls(")
        assertTrue("歌詞カードが歌詞の設定を入れていない", card.contains("LyricsControls(state, look)"))
        val controls = src.substringAfter("private fun LyricsControls(")
            .substringBefore("private fun LyricsPinRow(")
        assertTrue("歌詞を表示が無い", controls.contains("setShowLyrics"))
        assertTrue("タイミング微調整が無い", controls.contains("setLyricOffset"))
        assertTrue("取り直しが無い", controls.contains("state.reloadLyrics()"))
        assertTrue("歌詞の指定が無い", controls.contains("LyricsPinRow(state)"))
        // v3.3-beta5: フェード切り替えは「表示」カードの中（独立カードは廃止）。
        assertFalse("M3 に独立したアニメーションが残っている", m3.contains("TransitionCard("))
        assertTrue("表示カードにフェードが入っていない", title.contains("setFadeEnabled"))
    }

    @Test
    fun theNewDescriptionsAreRemoved() {
        val src = File("src/main/java/com/musicwidget/app/MainScreen.kt").readText()
        for (gone in listOf(
            "R.string.progress_hint",
            "R.string.glass_texture_glass_hint",
            "R.string.glass_texture_flat_hint",
            "R.string.bg_hint",
            "R.string.saturation_hint",
            "R.string.blur_hint",
            "R.string.fade_hint",
            "R.string.design_classic_hint",
            "R.string.design_vinyl_hint"
        )) {
            assertFalse("$gone の説明文が残っている", src.contains(gone))
        }
        assertTrue(
            "タイミング微調整の説明文が短くなっていない",
            context.getString(R.string.lyric_offset_hint) == "歌詞が音より遅いときは ＋、早いときは － へ。"
        )
    }

    @Test
    fun atMusicScreenDropsTheOldCaptions() {
        val src = File("src/main/java/com/musicwidget/app/MusicNowScreen.kt").readText()
        assertFalse("「トップ5」が残っている", src.contains("music_now_top_songs_sub"))
        assertFalse("「回数と再生時間」が残っている", src.contains("music_now_top_artists_sub"))
        assertFalse("総再生回数が残っている", src.contains("music_now_total_plays"))
        assertFalse("「毎月1日にリセット」が残っている", src.contains("music_now_reset_note"))
        assertEquals("再生時間", context.getString(R.string.music_now_hero_caption))
        assertEquals("", context.getString(R.string.music_now_screen_sub))
    }

    @Test
    fun theSettingsWordingIsUpdated() {
        assertEquals(
            "オンになっているアプリのみ読み取り・操作します。\nオフになっているアプリは認識や起動もしません。",
            context.getString(R.string.players_hint)
        )
        assertEquals("Googleフォームでお問い合わせ", context.getString(R.string.inquiry_subtitle))
        assertEquals("レッド", context.getString(R.string.color_red))
        assertEquals(
            "at Musicに記録された情報（再生時間・再生回数・よく聴いた曲・アーティスト）を削除します。\nその他の設定は初期化されません。",
            context.getString(R.string.reset_music_now_body)
        )
        assertEquals(
            "アプリの設定・at Musicに記録された情報を、全て初期化します。",
            context.getString(R.string.reset_full_body)
        )
    }

    @Test
    fun theDockNeverOverlapsTheRoundButtonInAtMusic() {
        // 360dp 幅の端末: バーの領域は 360 − 16×2 − 68（丸ボタンぶん）＝ 260dp。
        val area = 260f
        val expanded = MainTabMetrics.expandedWidthDp(116f, area)
        val required = expanded + 52f * 2f + MainTabMetrics.ROW_PADDING_DP + MainTabMetrics.GAPS_DP
        assertTrue("バーが丸ボタンに重なる", required <= area)
        assertTrue("余白が 12dp 未満", area - required >= 12f)
        assertEquals(Route.AT_MUSIC.depth, 1)
    }
}
