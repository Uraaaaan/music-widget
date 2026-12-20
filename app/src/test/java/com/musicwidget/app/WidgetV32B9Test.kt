package com.musicwidget.app

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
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
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * v3.2-bate9 の回帰テスト。
 *
 *  - デザインタブのカード順（デザイン → 形 → ガラス/ぼかし → 曲名 → 歌詞 → 切替）
 *  - One UI / Material 3 切替のスライドするピル
 *  - 設定変更のトースト全廃
 *  - Music Now: 0回（1回に満たない）の曲・アーティストをランキングに出さない
 *  - 日本語の曲でローマ字・英訳より日本語の歌詞を優先（情報源をまたぐ）
 *  - 歌詞は1枚の TextView・曲名と左端がそろう・アニメ廃止
 *  - フェードは透明度だけ・実寸で後始末・歌詞は部分更新
 *  - 完全初期化・リセット画面・問い合わせの確認ダイアログ
 *  - 共有カード（Music Now の文字を入れない・PNG 保存）
 *  - 対応アプリの並びは固定（トグルで動かない）
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class WidgetV32B9Test {

    private val context: Context = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        WidgetPrefs.reset(context)
        NowPlaying.reset()
        WidgetTransition.resetForTest()
        AppTheme.reset(context)
    }

    @After
    fun tearDown() {
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        NowPlaying.reset()
        WidgetTransition.resetForTest()
        AppTheme.reset(context)
    }

    // ------------------------------------------------------ デザインの並び --//

    @Test
    fun designTabCardsAreInTheNewOrder() {
        val src = File("src/main/java/com/musicwidget/app/MainScreen.kt").readText()
        val body = src.substringAfter("private fun DesignTab(")
            .substringBefore("// ------------------------------------------------------------------- 見出し")
        // v3.2-bate13: One UI: デザイン → 質感 → 表示（歌詞入り）。
        // 「形」と独立した「歌詞」カードは廃止。
        // v3.3-beta5: 「アニメーション」カードも廃止（表示カードの中へ）。
        val oneUi = listOf(
            "OneUiDesignCard(state",
            "OneUiGlassCard(state",
            "TitleCard(state"
        )
        var last = -1
        for (key in oneUi) {
            val at = body.indexOf(key)
            assertTrue("並びに $key が無い", at >= 0)
            assertTrue("並びが違う（$key）", at > last)
            last = at
        }
        // 曲名・歌詞・切り替えは One UI / M3 の外（共通）にある。
        assertTrue(
            "曲名カードがデザイン/形の切替ブロックより上にある",
            body.indexOf("TitleCard(state") > body.indexOf("AnimatedContent(")
        )
        // Material 3: デザイン → 形。
        assertTrue(
            body.indexOf("M3DesignCard(state") < body.indexOf("M3ShapeCard(state")
        )
    }

    @Test
    fun oneUiCardsHoldTheRightSettings() {
        val src = File("src/main/java/com/musicwidget/app/MainScreen.kt").readText()
        val design = src.substringAfter("private fun OneUiDesignCard(")
            .substringBefore("private fun OneUiGlassCard(")
        assertTrue("デザインに背景の選択が無い", design.contains("setBgMode"))
        assertTrue("デザインに色（トーン）が無い", design.contains("setOneUiTone"))
        assertFalse("デザインにシェイプが残っている", design.contains("setOneUiShape"))
        assertFalse("デザインに濃さが残っている", design.contains("setAlpha"))

        // v3.2-bate13: 「形」カードは廃止した。
        assertFalse("One UI の形カードが残っている", src.contains("private fun OneUiShapeCard("))

        val glass = src.substringAfter("private fun OneUiGlassCard(")
            .substringBefore("// ------------------------------------------------------------ Material 3 --")
        assertTrue("質感の選択が無い", glass.contains("setGlassTexture"))
        assertTrue("濃さが無い", glass.contains("setAlpha"))
        assertTrue("ぼかしが無い", glass.contains("setBlur"))
        assertFalse("質感カードに背景の選択が残っている", glass.contains("setBgMode"))
    }

    @Test
    fun styleSwitchSlidesItsPill() {
        // v4.0-beta1.0: One UI / Material 3 の切替は「デザイン / カスタム」の
        // DesignModeSwitch（DesignPicker.kt）に引き継いだ。ピルの動きはそのまま。
        val src = File("src/main/java/com/musicwidget/app/DesignPicker.kt").readText()
        val switch = src.substringAfter("internal fun DesignModeSwitch(")
            .substringBefore("private fun DesignModeItem(")
        assertTrue("ピルの位置がアニメしていない", switch.contains("animateDpAsState"))
        assertTrue("ピルを offset で動かしていない", switch.contains("pillOffset"))
        assertTrue("ピルの幅がアニメしていない", switch.contains("pillWidth"))
        assertTrue("横幅の計算に BoxWithConstraints が無い", switch.contains("BoxWithConstraints"))
    }

    @Test
    fun settingsNoLongerShowAConfirmationToast() {
        val src = File("src/main/java/com/musicwidget/app/AppState.kt").readText()
        for (res in listOf(
            "R.string.m3_changed", "R.string.shape_changed",
            "R.string.bg_changed", "R.string.title_lines_changed",
            "R.string.artist_changed", "R.string.text_ink_changed", "R.string.m3_bg_changed",
            "R.string.glass_texture_changed", "R.string.glass_tone_changed"
        )) {
            assertFalse("設定変更のトーストが残っている: $res", src.contains("toast(activity.getString($res"))
        }
        // 設定値を変える関数の中に toast(...) が無いこと。
        val design = src.substringAfter("fun setM3Color(").substringBefore("fun setThemeMode(")
        assertFalse("setM3Color〜 にトーストが残っている", design.contains("toast("))
    }

    // ---------------------------------------------------------- Music Now --//

    @Test
    fun aSongThatNeverReachedOnePlayIsNotRanked() {
        val start = timeOf(2026, 12, 8, 12)
        // 3秒だけ再生（1回のしきい値 15秒には届かない）。
        MusicNowRepository.observe(
            context, "一瞬だけ聴いた曲", "歌手A", 240_000L, true, 0L, null,
            nowMs = start, elapsedMs = start
        )
        MusicNowRepository.observe(
            context, "一瞬だけ聴いた曲", "歌手A", 240_000L, true, 3_000L, null,
            nowMs = start + 3_000L, elapsedMs = start + 3_000L
        )
        val snapshot = MusicNowRepository.snapshot(
            context, MusicNowRepository.Period.Month("2026-12")
        )
        assertEquals("聴いた秒数は総再生時間に入る", 3L, snapshot.totalSeconds)
        assertEquals(0, snapshot.totalPlays)
        assertTrue("0回の曲がランキングに出ている", snapshot.songs.isEmpty())
        assertTrue("0回のアーティストがランキングに出ている", snapshot.artists.isEmpty())
    }

    @Test
    fun aSongThatReachedOnePlayIsRankedAndAFleetingOneIsNot() {
        val start = timeOf(2026, 12, 8, 12)
        // 0→18秒は「シーク」とみなされるので、1秒ずつ聴いたことにする。
        // v3.3.6: 30秒の曲の 60% は 18 秒なので、18秒で1回になる。
        for (second in 0..18) {
            MusicNowRepository.observe(
                context, "ちゃんと聴いた曲", "歌手B", 30_000L, true, second * 1_000L, null,
                nowMs = start + second * 1_000L, elapsedMs = start + second * 1_000L
            )
        }
        assertEquals(1, MusicNowRepository.snapshot(
            context, MusicNowRepository.Period.Month("2026-12")
        ).totalPlays)
        MusicNowRepository.onTrackChanged(context, "一瞬の曲", "歌手C", null)
        for (second in 0..2) {
            MusicNowRepository.observe(
                context, "一瞬の曲", "歌手C", 30_000L, true, second * 1_000L, null,
                nowMs = start + 20_000L + second * 1_000L,
                elapsedMs = start + 20_000L + second * 1_000L
            )
        }
        val snapshot = MusicNowRepository.snapshot(
            context, MusicNowRepository.Period.Month("2026-12")
        )
        assertEquals(1, snapshot.totalPlays)
        assertEquals(listOf("ちゃんと聴いた曲"), snapshot.songs.map { it.title })
        assertEquals(listOf("歌手B"), snapshot.artists.map { it.artist })
    }

    // ------------------------------------------------------------ 歌詞 --//

    @Test
    fun japaneseIsDetectedOnlyWhenTheLyricsHaveJapanese() {
        assertTrue(LyricsSource.hasJapanese("夜明けまでの距離を"))
        assertTrue(LyricsSource.hasJapanese("ラブソングが歌えない"))
        assertTrue(LyricsSource.hasJapanese("ｺﾝﾆﾁﾊ"))
        assertFalse(LyricsSource.hasJapanese("Suwaipu sa reru nichijō sukurōru shite"))
        assertFalse(LyricsSource.hasJapanese("[00:12.00]I love you\n[00:16.00]so much"))
        assertTrue(LyricsSource.isJapaneseSong("ラブソングが歌えない", "結束バンド"))
        assertFalse(LyricsSource.isJapaneseSong("Layla", "Eric Clapton"))
    }

    @Test
    fun lrclibSearchPrefersTheJapaneseCandidate() {
        val body = """
            [
              {"duration": 213, "syncedLyrics": "[00:10.00]Suwaipu sa reru nichijō sukurōru shite"},
              {"duration": 214, "syncedLyrics": "[00:10.00]スワイプされる日常 スクロールして"},
              {"duration": 400, "syncedLyrics": "[00:10.00]日本語の別候補"}
            ]
        """.trimIndent()
        val picked = LyricsSource.parseSearchResponse(
            body, durationMs = 213_000L, title = "ラブソングが歌えない", artist = "結束バンド"
        )
        assertNotNull(picked)
        assertTrue("ローマ字の歌詞を選んでいる: $picked", LyricsSource.hasJapanese(picked))
        assertTrue("長さの近い日本語の候補を選んでいない: $picked", picked!!.contains("スワイプされる"))

        // 日本語の曲でなければ、これまでどおり長さ優先（先頭＝ローマ字）。
        val latin = LyricsSource.parseSearchResponse(
            body, durationMs = 213_000L, title = "Layla", artist = "Eric Clapton"
        )
        assertTrue(latin!!.contains("Suwaipu"))
    }

    @Test
    fun fetchLyricsKeepsLookingForKanaWithinLrclib() {
        val title = "ラブソングが歌えない"
        val artist = "結束バンド"
        val romaji = "[00:10.00]Suwaipu sa reru nichijō sukurōru shite\\n[00:14.00]mō modorenai"
        val japanese = "[00:10.00]スワイプされる日常 スクロールして\\n[00:14.00]もう戻れない"

        // v3.2-bate13: /api/get がローマ字でも、/api/search に かな の候補があれば
        // そちらを採用する（LRCLIB の中だけで探し続ける）。
        val asked = mutableListOf<String>()
        val result = LyricsRepository.fetchLyrics(title, artist, "", 213_000L) { url ->
            asked += url
            when {
                url.contains("/api/get") -> "{\"syncedLyrics\": \"$romaji\"}"
                url.contains("/api/search") ->
                    "[{\"syncedLyrics\": \"$japanese\", \"duration\": 213.0}]"
                else -> null
            }
        }
        assertNotNull(result)
        assertTrue("ローマ字のまま返している: $result", LyricsSource.hasKana(result))
        assertTrue(result!!.contains("スワイプされる日常"))
        assertTrue("LRCLIB 以外を叩いている: $asked", asked.all { it.startsWith("https://lrclib.net/") })
    }

    @Test
    fun romajiIsNotUsedForAJapaneseSong() {
        // v3.2-bate13: かなを含む歌詞がどこにも無ければ、ローマ字・英訳は
        // 返さない（歌詞なし扱い）。
        val romaji = "[00:10.00]Suwaipu sa reru nichijō"
        val result = LyricsRepository.fetchLyrics(
            "ラブソングが歌えない", "結束バンド", "", 213_000L
        ) { url ->
            if (url.contains("api/get")) """{"syncedLyrics": "$romaji"}""" else null
        }
        assertEquals(null, result)
    }

    // -------------------------------------------------------------- 歌詞 --//

    @Test
    fun lyricNowIsASingleAlignedTextView() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        WidgetPrefs.setShowLyrics(activity, true)
        prepareLyrics(activity, 3_000L)
        val variant = WidgetUpdater.variants(WidgetUpdater.Style.M3)[3]
        val parent = FrameLayout(activity)
        val root = WidgetUpdater.boundViews(activity, WidgetUpdater.Style.M3, variant)
            .apply(activity, parent)
        val now = root.findViewById<TextView>(R.id.widget_lyric_now)
        assertNotNull(now)
        assertEquals("今の行", now.text.toString())
        assertEquals(View.VISIBLE, now.visibility)
        // 1枚だけ（同じ id の TextView が複数無い）。
        var count = 0
        fun walk(view: View) {
            if (view.id == R.id.widget_lyric_now) count++
            if (view is android.view.ViewGroup) {
                for (i in 0 until view.childCount) walk(view.getChildAt(i))
            }
        }
        walk(root)
        assertEquals(1, count)
    }

    @Test
    fun lyricUpdateUsesTheSameSizeMapAsTheWidget() {
        // v3.2-bate10: 歌詞は「いま出ているレイアウトへの部分更新」ではなく、
        // bate4〜bate8 で実機に届いていた **サイズ別 map の updateAppWidget** で送る。
        val src = File("src/main/java/com/musicwidget/app/WidgetUpdater.kt").readText()
        assertFalse(
            "部分更新（lyricPartialViews）が残っている",
            src.contains("fun lyricPartialViews")
        )
        val progress = src.substring(src.indexOf("private fun updateProgressProvider("))
        assertTrue(
            "歌詞の更新がサイズ別 map になっていない",
            progress.contains("lyricUpdateViews(context, style, options)")
        )
        assertTrue(
            "updateAppWidget で送っていない",
            progress.contains("manager.updateAppWidget(")
        )

        // 実際にサイズ別 map が組み立てられる（本番と同じ形）。
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        WidgetPrefs.setShowLyrics(activity, true)
        val variant = WidgetUpdater.variants(WidgetUpdater.Style.M3)[4]
        val options = android.os.Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, variant.widthDp.toInt())
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, variant.widthDp.toInt())
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, variant.heightDp.toInt())
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, variant.heightDp.toInt())
        }
        val views = WidgetUpdater.lyricUpdateViews(activity, WidgetUpdater.Style.M3, options)
        val field = android.widget.RemoteViews::class.java
            .getDeclaredField("mSizedRemoteViews")
        field.isAccessible = true
        val sizes = field.get(views) as? List<*>
        assertFalse("歌詞の更新がサイズ別 map になっていない", sizes.isNullOrEmpty())
    }

    @Test
    fun oneRowWidgetsStillGetNoLyricBlock() {
        WidgetPrefs.setShowLyrics(context, true)
        val variant = WidgetUpdater.variants(WidgetUpdater.Style.M3)[0]
        val parent = FrameLayout(context)
        val root = WidgetUpdater.boundViews(context, WidgetUpdater.Style.M3, variant)
            .apply(context, parent)
        assertNull("1行のウィジェットに歌詞欄がある", root.findViewById<TextView>(R.id.widget_lyric_now))
    }

    // -------------------------------------------------------------- フェード --//

    @Test
    fun fadeAnimationsHaveScaleAndAlphaAgain() {
        // v3.2-bate12: 拡大縮小・スライドは廃止（alpha だけのクロスフェード）。
        for (code in listOf("040", "070", "100")) {
            for (kind in listOf("in", "out")) {
                val xml = File("src/main/res/anim/widget_fade_${kind}_$code.xml").readText()
                assertTrue("$kind$code に alpha が無い", xml.contains("<alpha"))
                assertFalse("$kind$code に scale が残っている", xml.contains("<scale"))
                assertFalse("$kind$code に translate が残っている", xml.contains("<translate"))
                assertTrue("$kind$code が decelerate でない", xml.contains("decelerate"))
            }
        }
    }

    @Test
    fun noFullRebuildWhileTheFadeIsShowing() {
        WidgetPrefs.setShowLyrics(context, true)
        prepareLyrics(context, 3_000L)
        WidgetTransition.markFadeShown(context)
        assertTrue(WidgetTransition.isFadeActive())
        // 途中で来た「曲は変わっていない」更新では、全体を作り直さずに戻る。
        val src = File("src/main/java/com/musicwidget/app/WidgetUpdater.kt").readText()
        val updateAll = src.substringAfter("fun updateAll(context: Context) {")
            .substringBefore("internal fun updateAllQuiet(")
        assertTrue(
            "フェード中に全体更新を送っている",
            updateAll.contains("WidgetTransition.isFadeActive()") &&
                updateAll.contains("WidgetTransition.hasActiveSequence()") &&
                updateAll.contains("return")
        )
        assertFalse("フェード中に abort して作り直している", updateAll.contains("WidgetTransition.abort()"))
        // v3.2-bate12: フェード中に来た更新は、終わってから1回だけ送り直す。
        assertTrue("フェード後の送り直しが無い", updateAll.contains("WidgetTransition.refreshAfterFade(app)"))
    }

    @Test
    fun fadeOverlayIsBuiltPerWidgetAtItsOwnSize() {
        val src = File("src/main/java/com/musicwidget/app/WidgetUpdater.kt").readText()
        val provider = src.substringAfter("private fun updateProvider(")
            .substringBefore("fun update(context: Context, manager: AppWidgetManager, appWidgetId")
        assertTrue("ウィジェットごとの寸法を使っていない", provider.contains("cellWidthDp(options"))
        assertTrue("ウィジェットごとの options を読んでいない", provider.contains("getAppWidgetOptions(id)"))
        // v4.0-beta0.0: 旧フェード後始末（settleAfterFade / hideFadeOverlay /
        // hideFadeOverlayProvider）は refreshAfterFade 方式に置き換わって使われて
        // いなかったため削除した。
        assertFalse("旧 hideFadeOverlay が残っている", src.contains("hideFadeOverlay"))
    }

    @Test
    fun fadeIsNoLongerSkippedByTheCellSize() {
        // v3.2-bate10: 「設計サイズと15%以上違うセルはフェードしない」制限を撤廃。
        // One UI Home の報告するセル寸法は設計値とよくずれるため、この制限が
        // 実機でフェードをほぼ毎回止めていた。
        val src = File("src/main/java/com/musicwidget/app/WidgetUpdater.kt").readText()
        assertFalse("サイズ差でフェードを止めるガードが残っている", src.contains("sizeMatches"))
    }

    // ---------------------------------------------------------- リセット --//

    @Test
    fun resetScreenHasBothResetsWithConfirmations() {
        val src = File("src/main/java/com/musicwidget/app/SettingsScreens.kt").readText()
        val reset = src.substringAfter("private fun ResetDetail(")
        assertTrue("Music Now をリセットが無い", reset.contains("reset_music_now_title"))
        assertTrue("完全初期化が無い", reset.contains("reset_full_title"))
        assertTrue("Music Now の確認ダイアログが無い", reset.contains("confirmMusicNow"))
        assertTrue("完全初期化の確認ダイアログが無い", reset.contains("confirmFull"))
        assertTrue("AppState.resetMusicNow を呼んでいない", reset.contains("state.resetMusicNow()"))
        assertTrue("AppState.fullReset を呼んでいない", reset.contains("state.fullReset()"))
    }

    @Test
    fun musicNowScreenNoLongerHasItsOwnResetButton() {
        val src = File("src/main/java/com/musicwidget/app/MusicNowScreen.kt").readText()
        val hero = src.substringAfter("private fun MusicNowHero(")
            .substringBefore("/** 期間の見出し")
        assertFalse("Music Now 画面にリセットのアイコンが残っている", hero.contains("ic_restart"))
        assertFalse("Music Now 画面にリセットのダイアログが残っている", hero.contains("confirmReset"))
        // v3.2-bate10: リセットは「設定 > その他 > リセット」へ入れる。
        val other = File("src/main/java/com/musicwidget/app/SettingsScreens.kt").readText()
            .substringAfter("private fun MiscDetail(")
        assertTrue("その他にリセットの項目が無い", other.contains("R.string.reset_title"))
        assertTrue(other.contains("Route.RESET"))
        val settings = src.substringAfter("fun SettingsTab(")
        assertFalse("設定タブ直下にリセットが残っている", settings.contains("R.string.reset_title"))
    }

    @Test
    fun fullResetPutsEverythingBackToTheInitialState() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        WidgetPrefs.setShowLyrics(activity, true)
        WidgetPrefs.setAlphaPercent(activity, 42)
        AppTheme.setMode(activity, AppTheme.MODE_DARK)
        AppTheme.setColor(activity, AppTheme.COLOR_RED)
        LyricsRepository.save(activity, "曲", "歌手", "[00:01.00]歌詞")
        MusicNowRepository.clear(activity)
        MusicNowRepository.observe(
            activity, "曲", "歌手", 200_000L, true, 0L, null,
            nowMs = timeOf(2026, 12, 8, 12), elapsedMs = 5_000L
        )
        assertTrue(LyricsRepository.hasEntry(activity, "曲", "歌手"))

        val state = AppState(activity)
        state.fullReset()

        assertEquals(WidgetPrefs.DEFAULT_ALPHA_PERCENT, WidgetPrefs.alphaPercent(activity))
        assertEquals(OneUiShape.STANDARD, WidgetPrefs.oneUiShape(activity))
        assertFalse(WidgetPrefs.showLyrics(activity))
        assertEquals(AppTheme.MODE_SYSTEM, AppTheme.mode(activity))
        assertEquals(AppTheme.COLOR_DYNAMIC, AppTheme.color(activity))
        assertFalse("歌詞のキャッシュが残っている", LyricsRepository.hasEntry(activity, "曲", "歌手"))
        assertTrue(
            "Music Now の集計が残っている",
            MusicNowRepository.snapshot(
                activity, MusicNowRepository.Period.Month("2026-12")
            ).isEmpty
        )
        assertEquals(MainTab.DESIGN, state.tab)
        assertEquals(Route.MAIN, state.route)
    }

    @Test
    fun resetMusicNowLeavesTheLookAlone() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        WidgetPrefs.setAlphaPercent(activity, 77)
        MusicNowRepository.observe(
            activity, "曲", "歌手", 200_000L, true, 0L, null,
            nowMs = timeOf(2026, 12, 8, 12), elapsedMs = 5_000L
        )
        MusicNowRepository.resetSessionForTest()
        val state = AppState(activity)
        state.resetMusicNow()
        assertEquals("見た目の設定まで消している", 77, WidgetPrefs.alphaPercent(activity))
        assertTrue(
            MusicNowRepository.snapshot(
                activity, MusicNowRepository.Period.Month("2026-12")
            ).isEmpty
        )
    }

    @Test
    fun inquiryShowsAConfirmationDialogFirst() {
        val src = File("src/main/java/com/musicwidget/app/MusicNowScreen.kt").readText()
        val settings = src.substringAfter("fun SettingsTab(")
        assertTrue("問い合わせの確認ダイアログが無い", settings.contains("confirmInquiry"))
        assertTrue(
            "確認なしでフォームを開いている",
            settings.contains("inquiry_confirm_message") && settings.contains("inquiry_confirm_open")
        )
        // v3.2-bate13: 設定直下は5項目になり、問い合わせの index は 3。
        assertFalse(
            "問い合わせの項目が直接 openInquiry を呼んでいる",
            settings.contains("badge = SheetBadge.Inquiry,") &&
                settings.substringAfter("badge = SheetBadge.Inquiry,")
                    .substringBefore("}").contains("state.openInquiry()")
        )
        assertTrue(
            "問い合わせの項目が確認ダイアログを開いていない",
            settings.substringAfter("badge = SheetBadge.Inquiry,")
                .substringBefore("}").contains("confirmInquiry = true")
        )
    }

    // ------------------------------------------------------------ 共有 --//

    @Test
    fun shareCardHasNoMusicNowLogo() {
        val snapshot = fakeSnapshot()
        val labels = ShareCard.labels(context, snapshot, MusicNowRepository.Period.Month("2026-12"))
        assertEquals("2026年12月", labels.period)
        assertFalse("「Music Now」が入っている", labels.period.contains("Music Now"))
        assertFalse(labels.footer.contains("Music Now"))
        assertFalse(labels.songsTitle.contains("Music Now"))
        assertFalse(labels.duration.contains("Music Now"))
        assertTrue(labels.songLines.any { it.contains("ラブソングが歌えない") })
        assertTrue(labels.artistLines.any { it.contains("結束バンド") })
    }

    @Test
    fun shareCardRendersAndSavesAPng() {
        val snapshot = fakeSnapshot()
        val period = MusicNowRepository.Period.Month("2026-12")
        val bitmap = ShareCard.render(context, snapshot, period)
        assertNotNull(bitmap)
        assertEquals(ShareCard.WIDTH, bitmap.width)
        assertTrue("カードの高さが低すぎる: ${bitmap.height}", bitmap.height > 900)
        // 左上は背景色、カードの内側は白。
        assertEquals(0xFFF4F6FB.toInt(), bitmap.getPixel(8, 8))
        assertEquals(0xFFFFFFFF.toInt(), bitmap.getPixel(120, 700))

        val file = ShareCard.save(context, bitmap, period)
        assertTrue("PNG が保存されていない", file.exists() && file.length() > 5_000)
        assertTrue(file.name.endsWith(".png"))
        assertTrue(file.parentFile!!.absolutePath.endsWith("share"))
        file.delete()
    }

    @Test
    fun shareIntentIsAnImageSend() {
        clearFileProviderCache()
        val file = File(context.cacheDir, "share/test.png")
        file.parentFile!!.mkdirs()
        file.writeBytes(byteArrayOf(1, 2, 3))
        val intent = ShareCard.shareIntent(context, file)
        assertEquals(Intent.ACTION_CHOOSER, intent.action)
        val send = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertNotNull(send)
        assertEquals(Intent.ACTION_SEND, send!!.action)
        assertEquals("image/png", send.type)
        assertNotNull(send.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM))
    }

    @Test
    fun theDockShowsTheShareButtonOnlyInMusicNow() {
        val root = File("src/main/java/com/musicwidget/app/AppRoot.kt").readText()
        val dock = root.substringAfter("private fun BottomDock(")
            .substringBefore("private fun DockActionButton(")
        // v3.2-bate15: 土台は1個のまま、タブでアイコンと動作が変わる。
        assertTrue(dock.contains("sharing = state.tab == MainTab.MUSIC_NOW"))
        val share = root.substringAfter("private fun DockActionButton(")
            .substringBefore("fun ParallaxHost(")
        assertTrue("共有アイコンが無い", share.contains("R.drawable.ic_share"))
        assertTrue("＋アイコンが無い", share.contains("R.drawable.ic_add"))
        assertTrue("共有ボタンが共有を呼んでいない", share.contains("state.shareMusicNow()"))
        assertTrue("＋ボタンが追加を呼んでいない", share.contains("state.pinCurrentWidget()"))
        // v3.2.1: 実装の定数（DOCK_ACTION_SIZE = 52dp）を正とする。
        // 共有も「＋」と同じ正円・アイコンのみ（文字を出さない）。
        assertEquals(52f, DOCK_ACTION_SIZE.value)
        assertTrue("共有ボタンが DOCK_ACTION_SIZE を使っていない", share.contains("size(DOCK_ACTION_SIZE)"))
        assertTrue("共有ボタンがアイコンだけになっていない", share.contains("Icon("))
        assertFalse(
            "共有ボタンに「共有」の文字が残っている",
            share.contains("stringRes(R.string.share_card_action)")
        )
    }

    // -------------------------------------------------------------- helpers --//

    private fun fakeSnapshot(): MusicNowRepository.MonthSnapshot =
        MusicNowRepository.MonthSnapshot(
            month = "2026-12",
            totalSeconds = 52_080L,
            totalPlays = 62,
            songs = listOf(
                MusicNowRepository.SongStat("ラブソングが歌えない", "結束バンド", 18, 12_600L),
                MusicNowRepository.SongStat("ライラック", "Mrs. GREEN APPLE", 14, 9_900L),
                MusicNowRepository.SongStat("晴る", "ヨルシカ", 11, 7_800L),
                MusicNowRepository.SongStat("又三郎", "ヨルシカ", 9, 6_300L),
                MusicNowRepository.SongStat("ハルジオン", "結束バンド", 7, 4_900L)
            ),
            artists = listOf(
                MusicNowRepository.ArtistStat("結束バンド", 25, 17_520L),
                MusicNowRepository.ArtistStat("Mrs. GREEN APPLE", 19, 13_100L),
                MusicNowRepository.ArtistStat("ヨルシカ", 16, 11_000L),
                MusicNowRepository.ArtistStat("ずとまよ", 9, 6_300L),
                MusicNowRepository.ArtistStat("Vaundy", 6, 4_100L)
            )
        )

    private fun prepareLyrics(context: Context, positionMs: Long) {
        val meta = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, "ハルジオン")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "結束バンド")
            .putLong(MediaMetadata.METADATA_KEY_DURATION, 213_000L)
            .build()
        NowPlaying.isPlaying = true
        NowPlaying.applyMetadata(meta)
        LyricsRepository.save(
            context, "ハルジオン", "結束バンド",
            "[00:00.00]前の行\n[00:02.00]今の行\n[00:06.00]次の行"
        )
        NowPlaying.applyPlaybackState(
            PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, positionMs, 1f)
                .build()
        )
    }

    private fun timeOf(year: Int, month: Int, day: Int, hour: Int): Long {
        val c = java.util.Calendar.getInstance()
        c.set(year, month - 1, day, hour, 0, 0)
        c.set(java.util.Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }
    /**
     * Robolectric はテストメソッドごとにデータディレクトリを作り直すが、
     * FileProvider は解決済みのパスを static に覚えている。2つ以上のテストで
     * FileProvider を使うと、前のテストのディレクトリが残って
     * 「Failed to find configured root」になるため、毎回消してから使う。
     */
    private fun clearFileProviderCache() {
        try {
            val field = androidx.core.content.FileProvider::class.java
                .getDeclaredField("sCache")
            field.isAccessible = true
            (field.get(null) as? MutableMap<*, *>)?.clear()
        } catch (ignored: Throwable) {
            // 内部名が変わっても、テストを落とさない。
        }
    }

}
