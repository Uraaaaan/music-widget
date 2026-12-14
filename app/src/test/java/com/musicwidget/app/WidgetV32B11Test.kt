package com.musicwidget.app

import android.appwidget.AppWidgetManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import android.widget.ViewFlipper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * v3.2-bate11 の回帰テスト。
 *
 *  - 中国語（漢字だけ）の歌詞を日本語の曲に使わない
 *  - フェードの2段階送信（1枚目→2枚目）
 *  - One UI 2×2 の純正寄りデザイン
 *  - 下部の丸ボタンの位置固定・M3 のフェード切り替えの移設
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WidgetV32B11Test {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    // ------------------------------------------------------- 中国語の歌詞 --//

    @Test
    fun lyricsInJapaneseNeedKanaNotJustKanji() {
        // かながあれば日本語。
        assertTrue(LyricsSource.hasKana("夜明けまでの距離を"))
        assertTrue(LyricsSource.hasKana("ラブソングが歌えない"))
        assertTrue(LyricsSource.hasKana("ｺﾝﾆﾁﾊ"))
        // 漢字だけの中国語は日本語ではない。
        assertFalse(LyricsSource.hasKana("[00:12.00]请各位后退然后闭好嘴"))
        assertTrue(LyricsSource.isChineseOnly("[00:12.00]请各位后退然后闭好嘴"))
        assertTrue(LyricsSource.isChineseOnly("你常年走夜路在河边上难不保遇到鬼"))
        // ローマ字は「中国語」ではなく、最後の手段として使える。
        assertFalse(LyricsSource.isChineseOnly("Suwaipu sa reru nichijō"))
        assertFalse(LyricsSource.isChineseOnly("I love you so much"))
        // 曲名・アーティスト名の判定は漢字も含める（「花」のような曲名）。
        assertTrue(LyricsSource.isJapaneseSong("オトモノガタリ", "Melo:ok"))
        assertTrue(LyricsSource.isJapaneseSong("花", "誰か"))
        assertFalse(LyricsSource.isJapaneseSong("Layla", "Eric Clapton"))
    }

    @Test
    fun lrclibSearchPrefersTheCandidateWithKanaOverChinese() {
        val body = """
            [
              {"syncedLyrics": "[00:01.00]请各位后退然后闭好嘴\n[00:05.00]你常年走夜路", "duration": 212.0},
              {"syncedLyrics": "[00:01.00]だまって聞いて\n[00:05.00]夜を越えて", "duration": 214.0}
            ]
        """.trimIndent()
        val picked = LyricsSource.parseSearchResponse(body, 213_000L, "オトモノガタリ", "Melo:ok")
        assertNotNull(picked)
        assertTrue("中国語の歌詞を選んでいる: $picked", LyricsSource.hasKana(picked))
    }

    @Test
    fun chineseLyricsFromGetFallThroughToTheSearchResult() {
        // v3.2-bate13: LRCLIB だけ。ただし /api/get が中国語だったら、
        // /api/search で かな を含む候補を探す（同じ情報源の中で次へ進む）。
        val chinese = "[00:01.00]请各位后退然后闭好嘴\\n[00:05.00]你常年走夜路"
        val japanese = "[00:01.00]だまって聞いて\\n[00:05.00]夜を越えて"
        val calls = ArrayList<String>()
        val fetcher: (String) -> String? = { url ->
            calls.add(url)
            when {
                url.contains("/api/get") -> "{\"syncedLyrics\":\"$chinese\"}"
                url.contains("/api/search") -> "[{\"syncedLyrics\":\"$japanese\",\"duration\":213.0}]"
                else -> null
            }
        }
        val result = LyricsRepository.fetchLyrics("オトモノガタリ", "Melo:ok", "", 213_000L, fetcher)
        assertNotNull(result)
        assertTrue("中国語のまま返している: $result", LyricsSource.hasKana(result))
        assertTrue(result!!.contains("夜を越えて"))
        assertTrue(calls.all { it.startsWith("https://lrclib.net/") })
    }

    @Test
    fun oldChineseLyricsOnDiskAreDeletedAndNeverUsed() {
        // v3.2-bate13: 歌詞はディスクに保存しない。旧ファイルに何が入っていても
        // 「取得済み」とみなさず、最初のアクセスで消す。
        LyricsRepository.resetForTest()
        for (name in listOf("lyric_cache", "lyric_cache_v2", "lyric_cache_v3")) {
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
                .putString("k_" + LyricsRepository.key("オトモノガタリ", "Melo:ok"), "x")
                .commit()
        }
        assertFalse(
            "旧キャッシュを取得済みとして使っている",
            LyricsRepository.hasEntry(context, "オトモノガタリ", "Melo:ok")
        )
        LyricsRepository.hasEntry(context, "別の曲", "別の歌手")
        for (name in listOf("lyric_cache", "lyric_cache_v2", "lyric_cache_v3")) {
            assertTrue(
                "旧キャッシュ（$name）が消えていない",
                context.getSharedPreferences(name, Context.MODE_PRIVATE).all.isEmpty()
            )
        }
    }

    // ------------------------------------------------ フェード（合成フレーム） --//

    /**
     * v3.2-bate12: 旧「2段階 ViewFlipper」のテストの意図を引き継ぐ。
     * 前の絵から始まって、少しずつ新しい絵に寄っていく3枚が作られること。
     */
    @Test
    fun theCrossFadeStartsFromTheOldFrameAndEndsAtTheNewOne() {
        WidgetPrefs.setFadeEnabled(context, true)
        val previous = solid(32, Color.RED)
        val fresh = solid(32, Color.GREEN)
        val fade = WidgetTransition.crossFadeFrames(previous, fresh, 700)

        assertEquals("中間フレームが3枚でない", WidgetTransition.FRAME_COUNT, fade.bitmaps.size)
        // 1枚目は前の絵寄り、3枚目は新しい絵寄り（赤が減って緑が増える）。
        val first = fade.bitmaps.first().getPixel(16, 16)
        val last = fade.bitmaps.last().getPixel(16, 16)
        val firstRed = Color.red(first)
        val lastRed = Color.red(last)
        val firstGreen = Color.green(first)
        val lastGreen = Color.green(last)
        assertTrue("1枚目が前の絵寄りでない: r=$firstRed g=$firstGreen", firstRed > lastRed)
        assertTrue("3枚目が新しい絵寄りでない: r=$lastRed g=$lastGreen", lastGreen > firstGreen)
        // どの中間フレームも「前の絵でも新しい絵でもない」混ざった色。
        for (bitmap in fade.bitmaps) {
            val c = bitmap.getPixel(16, 16)
            assertTrue("混ざっていない", Color.red(c) in 1..254 && Color.green(c) in 1..254)
        }
        // 拡大縮小しない（大きさが変わらない）。
        for (bitmap in fade.bitmaps) {
            assertEquals(previous.width, bitmap.width)
            assertEquals(previous.height, bitmap.height)
        }
    }

    /**
     * v3.2-bate12: 旧「80ms 後に2段階目を送る」テストの意図を引き継ぐ。
     * v3.2-bate15: 全体 0.27 秒・2枚（間隔は全体の 1/3）。
     */
    @Test
    fun theFramesAreSpacedAtLeastNinetyMillisecondsApart() {
        assertTrue(
            "間隔が90ms未満",
            WidgetTransition.frameIntervalMs(700) >= WidgetTransition.MIN_FRAME_INTERVAL_MS
        )
        // 400 / 3 = 133ms、700 / 3 = 233ms、1000 / 3 = 333ms。
        assertEquals(133L, WidgetTransition.frameIntervalMs(400))
        assertEquals(233L, WidgetTransition.frameIntervalMs(700))
        assertEquals(333L, WidgetTransition.frameIntervalMs(1000))
        // 短すぎる指定は 90ms に丸める（One UI Home に間引かれない範囲）。
        assertEquals(90L, WidgetTransition.frameIntervalMs(270))
        assertEquals(90L, WidgetTransition.frameIntervalMs(100))
    }

    /**
     * v3.2-bate12: 旧「解除したら2段階目を送らない」テストの意図を引き継ぐ。
     * 曲が連続で変わったら、古いフレーム列は捨てられる。
     */
    @Test
    fun aNewFadeDropsTheFramesOfThePreviousOne() {
        WidgetTransition.resetForTest()
        val key = WidgetTransition.sequenceKey("ONE_UI", 7)
        val first = WidgetTransition.beginFrameSequence(key, 700)
        assertTrue(WidgetTransition.frameAlive(key, first))
        val second = WidgetTransition.beginFrameSequence(key, 700)
        assertFalse("新しい曲の列を始めても古い列が生きている", WidgetTransition.frameAlive(key, first))
        assertTrue(WidgetTransition.frameAlive(key, second))
        WidgetTransition.abort()
        assertFalse("解除したのに列が生きている", WidgetTransition.frameAlive(key, second))
        assertFalse(WidgetTransition.hasActiveSequence())
    }

    /**
     * v3.2-bate12: 旧「組み立てがステップ2を持ち帰る」テストの意図を引き継ぐ。
     * 実際に置かれているサイズで前の絵と新しい絵の両方をキャプチャすること。
     */
    @Test
    fun theLoadedWidgetsBuildCarriesBothFramesForTheCrossFade() {
        WidgetPrefs.setFadeEnabled(context, true)
        val style = WidgetUpdater.Style.ONE_UI
        val variant = WidgetUpdater.variantFor(options(170, 165), WidgetUpdater.variants(style))
        // 前の絵を用意する（通常の更新と同じ）。
        WidgetUpdater.responsive(
            context, style, null, false, null,
            cellWidthDp = 170f, cellHeightDp = 165f, cellVariant = variant
        )
        val capture = WidgetUpdater.FadeCapture()
        WidgetUpdater.responsive(
            context, style, null, true, variant,
            cellWidthDp = 170f, cellHeightDp = 165f, cellVariant = variant,
            fadeCapture = capture
        )
        assertTrue("前の絵と新しい絵が揃っていない", capture.hasFrames())
        assertEquals(170f, capture.widthDp, 0.01f)
        assertEquals(165f, capture.heightDp, 0.01f)
        val frames = WidgetTransition.crossFadeFrames(
            capture.previous!!, capture.fresh!!, WidgetPrefs.fadeDurationMs(context)
        )
        assertEquals(WidgetTransition.FRAME_COUNT, frames.bitmaps.size)
    }

    // ------------------------------------------------ One UI 2×2 の新デザイン --//

    @Test
    fun oneUiTwoByTwoUsesTheStockLayout() {
        val spec = WidgetUpdater.previewSpec(context, WidgetUpdater.Style.ONE_UI, 3)
        assertEquals(R.layout.widget_2x2_stock, spec.layout)
        val metrics = WidgetUpdater.metrics(
            WidgetUpdater.Variant(170f, 165f, R.layout.widget_2x2_stock, false, 19.5f),
            m3 = false, lines = 2, container = M3Style.CONTAINER_CARD, withArtist = true
        )
        // ジャケ写はセルいっぱい（実行時の寸法上書きをしない）。
        assertEquals(0f, metrics.artDp, 0.001f)
        assertEquals(0f, metrics.controlsDp, 0.001f)
        assertTrue("曲名が小さすぎる: ${metrics.titleSp}", metrics.titleSp >= 16f)
    }

    @Test
    fun theStockHeroFillsTheCellAndFadesTowardsTheBottom() {
        val art = SolidArt.bitmap(Color.rgb(240, 240, 240))
        val hero = WidgetBackground.stockHero(
            widthDp = 170f,
            heightDp = 165f,
            radiusDp = WidgetUpdater.TWO_ROW_RADIUS_DP,
            shape = OneUiShape.STANDARD,
            art = art,
            saturation = 1f,
            tint = 0x000000,
            tintAlpha = 0xE6
        )
        assertTrue("横がセルいっぱいでない", hero.width >= 500)
        assertTrue("縦がセルいっぱいでない", hero.height >= 480)
        // 上の方（30%）はジャケ写のまま明るい。
        val top = hero.getPixel(hero.width / 2, (hero.height * 0.2f).toInt())
        assertTrue("上まで暗くなっている", Color.red(top) > 200)
        // 下（95%）はグラデーションで暗い。
        val bottom = hero.getPixel(hero.width / 2, (hero.height * 0.95f).toInt())
        assertTrue("下が暗くなっていない", Color.red(bottom) < 60)
        // 角の外側は透明（ウィジェットの角丸からはみ出さない）。
        val corner = hero.getPixel(0, 0)
        assertEquals("角が透明でない", 0, Color.alpha(corner))
    }

    @Test
    fun theStockLayoutHasTheControlsRowAndNoOuterMargin() {
        val xml = File("src/main/res/layout/widget_2x2_stock.xml").readText()
        // 最下段の横一列（⏮ ▶ ⏭）。
        assertTrue("操作列が横並びでない", xml.contains("android:orientation=\"horizontal\""))
        // ジャケ写は全面（margin を付けない）。
        val art = xml.substringAfter("android:id=\"@+id/widget_art\"")
            .substringBefore("/>")
        assertFalse("ジャケ写に余白が付いている", art.contains("layout_margin"))
        // 曲名・歌詞・操作列は下寄せ。
        assertTrue("中身が下寄せでない", xml.contains("android:gravity=\"bottom\""))
    }

    @Test
    fun stockTwoByTwoShowsTheCurrentAndNextLyric() {
        prepareNowPlaying()
        WidgetPrefs.setShowLyrics(context, true)
        val views = WidgetUpdater.previewRemoteViews(context, WidgetUpdater.Style.ONE_UI, 3)
        val parent = FrameLayout(context)
        val root: View = views.apply(context, parent)
        parent.addView(root, FrameLayout.LayoutParams(px(170f), px(165f)))
        parent.measure(
            View.MeasureSpec.makeMeasureSpec(px(170f), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(px(165f), View.MeasureSpec.EXACTLY)
        )
        parent.layout(0, 0, px(170f), px(165f))
        val now = parent.findViewById<android.widget.TextView>(R.id.widget_lyric_now)
        assertNotNull("歌詞の現在行が無い", now)
        assertEquals("夜明けまでの距離を", now.text.toString())
        val title = parent.findViewById<android.widget.TextView>(R.id.widget_title)
        assertEquals("ハルジオン", title.text.toString())
    }

    // ---------------------------------------------------------- 下部のボタン --//

    @Test
    fun theDockIsCentredAsOneGroup() {
        // v3.2.2（本人の実機スクショ 1000021481）: 以前の「右端固定」だと、
        // バー＋丸ボタンの塊が画面の左に寄って見えていた。いまは Row ごと中央。
        val root = File("src/main/java/com/musicwidget/app/AppRoot.kt").readText()
        val dock = root.substringAfter("private fun BottomDock(")
            .substringBefore("private fun DockActionButton(")
        assertTrue("塊を中央寄せにしていない", dock.contains("Alignment.CenterHorizontally"))
        assertTrue("バーとボタンの間隔が無い", dock.contains("spacedBy(12.dp"))
        assertFalse("右端固定の余白が残っている", dock.contains("padding(end = 80.dp)"))
        // 影が切れないよう、外側に上下左右の余白を取る。
        assertTrue("上下的余白が足りない", dock.contains("top = 16.dp, bottom = 22.dp"))
        assertTrue("左右の余白が足りない", dock.contains("padding(start = 16.dp, end = 16.dp"))
        assertTrue("タブでボタンごと入れ替えている", !dock.contains("AnimatedContent("))
    }

    @Test
    fun theShareButtonIsTheSameSizeAsTheAddButton() {
        val root = File("src/main/java/com/musicwidget/app/AppRoot.kt").readText()
        val dock = root.substringAfter("private fun DockActionButton(")
            .substringBefore("fun ParallaxHost(")
        // v3.2-bate15: ＋ と共有で同じ1個の土台（60dp）。
        assertTrue("52dp になっていない", dock.contains("size(DOCK_ACTION_SIZE)"))
    }

    // -------------------------------------------------------- M3 の設定カード --//

    /**
     * v3.3-beta5: 独立した「アニメーション」カードを廃止し、フェード切り替えを
     * 「表示」カードの中へ入れた（本人の指定。One UI / M3 共通）。
     */
    @Test
    fun theAnimationSettingLivesInTheDisplayCard() {
        val src = File("src/main/java/com/musicwidget/app/MainScreen.kt").readText()
        val m3 = src.substringAfter("v3.2-bate14: M3 も One UI と同じ構成")
            .substringBefore("Spacer(Modifier.height(8.dp))")
        assertTrue("M3 に曲名・表示が無い", m3.contains("TitleCard("))
        assertFalse("M3 に独立したアニメーションカードが残っている", m3.contains("TransitionCard("))
        val card = src.substringAfter("private fun TitleCard(")
            .substringBefore("private fun LyricsControls(")
        assertTrue("表示カードがアニメーションの設定を呼んでいない", card.contains("TransitionControls(state, look)"))
        val controls = src.substringAfter("private fun TransitionControls(")
            .substringBefore("private fun LyricsControls(")
        assertTrue("フェードのスイッチが無い", controls.contains("setFadeEnabled"))
        assertTrue("アニメーションの見出しが無い", controls.contains("transition_card_title"))
    }

    @Test
    fun oneUiAlsoUsesTheDisplayCardForTheAnimation() {
        val src = File("src/main/java/com/musicwidget/app/MainScreen.kt").readText()
        val oneUi = src.substringAfter("if (style == WidgetUpdater.Style.ONE_UI) {")
            .substringBefore("} else {")
        assertFalse("One UI に独立したアニメーションカードが残っている", oneUi.contains("TransitionCard("))
        assertTrue("One UI の表示カードが無い", oneUi.contains("TitleCard(state"))
    }

    @Test
    fun theTrackKeyIgnoresEverythingButTheTrackItself() {
        // 曲名・アーティスト・長さが同じなら同じキー（再フェードしない）。
        val a = WidgetTransition.trackKey("No.7", "Mrs. GREEN APPLE", 213_000L)
        val b = WidgetTransition.trackKey("No.7", "Mrs. GREEN APPLE", 213_000L)
        assertEquals(a, b)
        assertFalse(a == WidgetTransition.trackKey("No.7", "Mrs. GREEN APPLE", 214_000L))
        assertFalse(a == WidgetTransition.trackKey("ライラック", "Mrs. GREEN APPLE", 213_000L))
        assertFalse(a == WidgetTransition.trackKey("No.7", "別の人", 213_000L))
    }

    @Test
    fun observeDetectsAChangeOnlyAfterTheFirstTrack() {
        WidgetTransition.resetForTest()
        NowPlaying.applyMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, "曲A")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "歌手")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, 200_000L)
                .build()
        )
        assertFalse("最初の観測でフェードを仕掛けている", WidgetTransition.observe().changed)
        assertFalse("同じ曲でフェードを仕掛けている", WidgetTransition.observe().changed)
        NowPlaying.applyMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, "曲B")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "歌手")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, 200_000L)
                .build()
        )
        assertTrue("曲が変わったのに検知していない", WidgetTransition.observe().changed)
        assertFalse("同じ曲Bで二重にフェードしている", WidgetTransition.observe().changed)
        WidgetTransition.resetForTest()
    }

    // --------------------------------------------------------------- helper --//

    private fun px(dp: Float): Int =
        (dp * context.resources.displayMetrics.density).toInt()

    private fun options(width: Int, height: Int): Bundle = Bundle().apply {
        putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, width)
        putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, height)
        putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, width)
        putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, height)
    }

    private fun solid(size: Int, color: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawColor(color)
        return bitmap
    }

    private fun prepareNowPlaying() {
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
            [00:00.00]夢の中で君と
            [00:06.00]手をつないで歩いた
            [00:12.00]夜明けまでの距離を
            [00:18.00]数えながら笑う
            """.trimIndent()
        )
        NowPlaying.applyPlaybackState(
            PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, 13_000L, 1f)
                .build()
        )
    }

    /** 単色ジャケ写（角の透明だけを見るため、色を自由に決められるように）。 */
    private object SolidArt {
        fun bitmap(color: Int): Bitmap {
            val bitmap = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
            Canvas(bitmap).drawColor(color)
            return bitmap
        }
    }
}
