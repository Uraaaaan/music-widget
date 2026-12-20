package com.musicwidget.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.media.MediaMetadata
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * v3.3-beta3: 実機のスクショ（2026-12-13）で報告された表示の不具合と、
 * 指示書 1〜8 章の修正を確かめるテスト。
 *
 *  - 形を変えたときの曲名・アーティスト名・歌詞の揃え
 *  - 1×X（横長）で円・星などの枠を楕円に引き伸ばさないこと
 *  - 2×2 の「ピル」などで枠の外に半透明が残らないこと
 *  - 全面ジャケットの曲名の位置（左下 / 中央 / 右下）
 *  - 星・多角形・花びらの形を枠いっぱいまで広げること
 *  - 外部デザインの枠での切り抜き・キャッシュの並列アクセス・歌詞の非表示
 *  - 外部設定の対応アプリの一元化・期限切れ
 *  - NotificationListenerService の終了時の後片付け
 *
 * 実機の見た目はここでは確かめない（プレビューと実機確認は別）。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WidgetV33B3Test {

    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var keys: KeyPair

    @Before
    fun setUp() {
        WidgetPrefs.reset(context)
        RemoteConfigManager.clear(context)
        RemoteWidgetEngine.clearCache()
        M3Canvas.clearSurfaceCache()
        LyricsRepository.clearCache(context)
        keys = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        RemoteConfigManager.verificationKeys = listOf(keys.public)
        play()
    }

    @After
    fun tearDown() {
        RemoteConfigManager.verificationKeys = null
        RemoteWidgetManagerRestore()
    }

    private fun RemoteWidgetManagerRestore() {
        RemoteConfigManager.clear(context)
    }

    // ============================================ 1. 形と文字の揃え --//

    /**
     * 形を変えたとき、曲名・アーティスト名・歌詞の Gravity がすべて同じで
     * あること（beta2 は曲名だけ中央寄せで、歌詞が左に残っていた）。
     */
    /**
     * v3.3-beta5: 形が円・星などの等比でも、曲名・アーティスト名・歌詞は
     * **通常の位置（左寄せ）** に固定する（指示書 2 章。beta3〜beta4 の
     * 「形の内側へ寄せて中央寄せ」を廃止した）。
     */
    @Test
    fun everyTextLineKeepsTheNormalLeftAlignmentForAnOrganicShape() {
        WidgetPrefs.setShowLyrics(context, true)
        LyricsRepository.save(context, NowPlaying.title, NowPlaying.artist, lrc())
        WidgetPrefs.setM3Container(context, WidgetShapes.STAR5)
        val texts = textViews(WidgetUpdater.Style.M3, 3)
        val gravity = texts.title.gravity
        assertEquals(
            "曲名が中央寄せになっている",
            Gravity.LEFT,
            gravity and Gravity.HORIZONTAL_GRAVITY_MASK
        )
        assertEquals("アーティスト名が曲名と揃っていない", gravity, texts.artist.gravity)
        assertEquals("歌詞（現在行）が曲名と揃っていない", gravity, texts.lyricNow.gravity)
        assertEquals("歌詞（前の行）が曲名と揃っていない", gravity, texts.lyricPrev.gravity)
        assertEquals("歌詞（次の行）が曲名と揃っていない", gravity, texts.lyricNext.gravity)
        // 曲名と歌詞の左端も 1px も違わない（同じ通常の余白）。
        assertEquals(leftIn(texts.root, R.id.widget_title), leftIn(texts.root, R.id.widget_lyric_now))
        assertEquals(
            leftIn(texts.root, R.id.widget_artist),
            leftIn(texts.root, R.id.widget_lyric_prev)
        )
    }

    /** 長方形系の枠へ戻したら、左寄せ・XML の余白へ戻ること（前の形の設定が残らない）。 */
    @Test
    fun aRectangularFrameResetsTheTextAlignment() {
        WidgetPrefs.setShowLyrics(context, true)
        LyricsRepository.save(context, NowPlaying.title, NowPlaying.artist, lrc())
        WidgetPrefs.setM3Container(context, WidgetShapes.STAR5)
        textViews(WidgetUpdater.Style.M3, 3) // 星で一度描く（中央寄せが付く）
        WidgetPrefs.setM3Container(context, WidgetShapes.SQUIRCLE)
        val texts = textViews(WidgetUpdater.Style.M3, 3)
        assertEquals(
            "長方形系に戻しても中央寄せが残っている",
            Gravity.LEFT,
            texts.title.gravity and Gravity.HORIZONTAL_GRAVITY_MASK
        )
        assertEquals(Gravity.LEFT, texts.lyricNow.gravity and Gravity.HORIZONTAL_GRAVITY_MASK)
    }

    // ================================= 2. 1×X の枠（楕円にしない） --//

    /**
     * v3.3-beta4: 横長セルの等比の形（星・三角など）は、セルいっぱいの
     * 「スタジアム」ではなく、中央の正方形に等比で収まる（セルからはみ出さない）。
     *
     * 旧 beta3 は短辺のキャップ＋真ん中の長方形でセル全体を埋めていたが、
     * 三角形の途中に四角い帯が出る・五角形が「家」の形になる原因だった。
     */
    @Test
    fun aWideCellFitsAnEqualRatioShapeInTheCenteredSquare() {
        val star = WidgetShapes.framePath(WidgetShapes.STAR5, RectF(0f, 0f, 340f, 78f))
        val bounds = RectF()
        star.computeBounds(bounds, true)
        // 短辺 78 の正方形に収まり、セルの中央に置かれる（横に伸ばさない）。
        assertEquals("星の幅が正方形を超えている: $bounds", 78f, bounds.width(), 1f)
        assertEquals("星がセルの中央からずれている: $bounds", 170f, bounds.centerX(), 0.8f)
        assertEquals("星がセルの中央からずれている: $bounds", 39f, bounds.centerY(), 0.8f)

        val bitmap = WidgetBackground.containerSurface(340f, 78f, WidgetShapes.STAR5)
        val y = bitmap.height / 2
        // 形の外（左端・右端）は透明のまま。
        assertEquals("形の左外が塗られている", 0, Color.alpha(bitmap.getPixel(1, y)))
        assertEquals("形の右外が塗られている", 0, Color.alpha(bitmap.getPixel(bitmap.width - 2, y)))
        assertEquals("形の中心が塗られていない", 255, Color.alpha(bitmap.getPixel(bitmap.width / 2, y)))
    }

    /**
     * v3.3-beta4: Galaxy の 2×2（160×184）でも、等比の形はセルの中央の
     * 正方形に収まる（三角形の途中に四角い帯が出ない。実機スクショ 1000021853）。
     */
    @Test
    fun aTwoByTwoCellFitsTheShapeInASquare() {
        val triangle = WidgetShapes.framePath(WidgetShapes.TRIANGLE, RectF(0f, 0f, 160f, 184f))
        val bounds = RectF()
        triangle.computeBounds(bounds, true)
        // 幅はいっぱい、高さは比率のまま（三角形は 0.92 : 0.84 なので少し低い）。
        assertEquals(0f, bounds.left, 0.6f)
        assertEquals(160f, bounds.right, 0.6f)
        assertTrue("三角形が縦に潰れている: $bounds", bounds.height() > 140f)
        assertTrue("三角形がセルをはみ出している: $bounds", bounds.top >= 12f - 0.6f)
        // セルの中心に線対称（上下の余白が同じ。横にもずれていない）。
        assertEquals("上下の余白が違う: $bounds", bounds.top, 184f - bounds.bottom, 0.6f)
        assertEquals("左右の余白が違う: $bounds", bounds.left, 160f - bounds.right, 0.6f)
    }

    /** ジャケットぼかしの面（M3Canvas）も、枠と同じ形で切り抜く。 */
    @Test
    fun theBlurSurfaceUsesTheSameFrameAsTheContainer() {
        WidgetPrefs.setM3Container(context, WidgetShapes.PILL)
        val variant = WidgetUpdater.variants(WidgetUpdater.Style.M3)[3]
        val palette = M3Style.palette(context, M3Style.COLOR_ALBUM, NowPlaying.albumArt)
        val inputs = WidgetUpdater.canvasInputs(
            context, variant, M3Design.BLUR1, palette,
            "曲", "アーティスト", true, 1, M3Background.BLUR
        )
        val surface = M3Canvas.surfaceBitmap(context, inputs, 2f)
        // 44dp のピルの角（四隅）は完全に透明。beta2 はカプセルで切り抜いていた
        // ため、四隅が半透明になり、背後が透けて見えていた。
        assertEquals(0, Color.alpha(surface.getPixel(1, 1)))
        assertEquals(0, Color.alpha(surface.getPixel(surface.width - 2, surface.height - 2)))
        // 角のすぐ内側（5dp,20dp 相当）は不透明（半透明の隙間を作らない）。
        val density = context.resources.displayMetrics.density
        assertEquals(
            255,
            Color.alpha(surface.getPixel((6 * density).toInt(), (30 * density).toInt()))
        )
    }

    // ================================ 3. 全面ジャケットの曲名の位置 --//

    @Test
    fun theFullCoverTitleFollowsTheChosenPosition() {
        WidgetPrefs.setM3Design(context, M3Design.FULL_COVER)
        WidgetPrefs.setFullCoverTitle(context, true)
        WidgetPrefs.setM3ArtShape(context, WidgetShapes.SQUIRCLE)
        WidgetPrefs.setFullCoverTitleAlign(context, WidgetPrefs.FULL_COVER_TITLE_LEFT)
        assertEquals(
            Gravity.START or Gravity.BOTTOM,
            fullCoverTitleView(WidgetUpdater.Style.M3, 2).gravity
        )
        WidgetPrefs.setFullCoverTitleAlign(context, WidgetPrefs.FULL_COVER_TITLE_RIGHT)
        assertEquals(
            Gravity.END or Gravity.BOTTOM,
            fullCoverTitleView(WidgetUpdater.Style.M3, 2).gravity
        )
        WidgetPrefs.setFullCoverTitleAlign(context, WidgetPrefs.FULL_COVER_TITLE_CENTER)
        assertEquals(
            Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM,
            fullCoverTitleView(WidgetUpdater.Style.M3, 2).gravity
        )
    }

    @Test
    fun theFullCoverTitleAlignIsStoredSafely() {
        WidgetPrefs.setFullCoverTitleAlign(context, "diagonal")
        assertEquals(WidgetPrefs.FULL_COVER_TITLE_CENTER, WidgetPrefs.fullCoverTitleAlign(context))
        WidgetPrefs.setFullCoverTitleAlign(context, WidgetPrefs.FULL_COVER_TITLE_LEFT)
        assertEquals(WidgetPrefs.FULL_COVER_TITLE_LEFT, WidgetPrefs.fullCoverTitleAlign(context))
        WidgetPrefs.reset(context)
        assertEquals(WidgetPrefs.FULL_COVER_TITLE_CENTER, WidgetPrefs.fullCoverTitleAlign(context))
    }

    /** 全面ジャケットは、4×1 でも写真がセル全体を埋める（中央だけにしない）。 */
    @Test
    fun theFullCoverFillsAWideCell() {
        val bitmap = WidgetBackground.fullCover(
            art = NowPlaying.albumArt, widthDp = 340f, heightDp = 78f,
            shape = WidgetShapes.CIRCLE, scrim = true
        )
        assertEquals(255, Color.alpha(bitmap.getPixel(2, bitmap.height / 2)))
        assertEquals(255, Color.alpha(bitmap.getPixel(bitmap.width - 2, bitmap.height / 2)))
        assertEquals(0, Color.alpha(bitmap.getPixel(1, 1)))
        // 曲名の余白は、形の内側（左右とも 0 以上、下も 0 以上）。
        val inset = WidgetBackground.fullCoverTitleInsetDp(340f, 78f, WidgetShapes.CIRCLE)
        assertTrue(inset.left >= 0f && inset.right >= 0f && inset.bottom >= 0f)
        assertTrue(inset.left < 340f * 0.5f && inset.right < 340f * 0.5f)
    }

    // ============================== 4. 星・多角形・花びらを最大化 --//

    @Test
    fun everyShapeKeepsItsAspectRatioAndIsCentered() {
        // v3.3-beta4: 縦横 **同じ** 倍率で 0..1 に広げ、中心を 0.5 にそろえる。
        // （以前は縦横別々の倍率で、星・多角形が潰れていた）
        for (id in WidgetShapes.IDS) {
            if (WidgetShapes.isFullBleed(id)) continue
            val bounds = RectF()
            WidgetShapes.unitPath(id).computeBounds(bounds, true)
            // 中心が 0.5（左右・上下の余白が同じ）。
            assertEquals("$id の中心が横にずれている: $bounds", 0.5f, bounds.centerX(), 0.01f)
            assertEquals("$id の中心が縦にずれている: $bounds", 0.5f, bounds.centerY(), 0.01f)
            // 少なくとも片方の軸はいっぱいまで広がっている（小さいままでない）。
            assertTrue(
                "$id が 0..1 のどちらの軸も埋めていない: $bounds",
                bounds.width() >= 0.99f || bounds.height() >= 0.99f
            )
            assertTrue("$id が枠からはみ出している: $bounds", bounds.left >= -0.01f && bounds.right <= 1.01f)
        }
    }

    @Test
    fun aStarIsBiggerThanItWasButNotSquashed() {
        // 以前は下側に 11% の余白があった（0.888 まで）。縦横同じ倍率で広げ、
        // 幅は 0..1 いっぱい、高さは比率のまま（上下に 2% ずつ）。
        val bounds = RectF()
        WidgetShapes.path(WidgetShapes.STAR5, RectF(0f, 0f, 200f, 200f))
            .computeBounds(bounds, true)
        assertTrue("星の幅が枠いっぱいでない: $bounds", bounds.width() >= 199f)
        assertTrue("星が縦に潰れている: $bounds", bounds.height() > 185f)
        assertEquals("星が上下で偏っている: $bounds", 100f, bounds.centerY(), 1f)
    }

    // ======================================= 4-2. サイズごとのレイアウト --//

    /**
     * 1×2 / 1×3 / 1×4 / 2×2 / 2×3 / 2×4 が、それぞれ別のレイアウトに解決されること。
     * サイズを変えたときに前のサイズのレイアウトが残らない（RemoteViews の
     * layoutId が変われば、ホーム側は View を作り直す）。
     */
    @Test
    fun eachSizeResolvesToItsOwnLayout() {
        for (style in listOf(WidgetUpdater.Style.ONE_UI, WidgetUpdater.Style.M3)) {
            val layouts = (0..5).map { WidgetUpdater.previewSpec(context, style, it).layout }
            assertEquals("$style: 1×2 と 1×3 が同じレイアウト", false, layouts[0] == layouts[1])
            assertEquals("$style: 2×2 と 2×3 が同じレイアウト", false, layouts[3] == layouts[4])
            assertEquals("$style: 2×3 と 2×4 が同じレイアウト", false, layouts[4] == layouts[5])
        }
    }

    /** ホームから渡される実寸（dp）から、対応する設計サイズを選ぶ。 */
    @Test
    fun theCellSizePicksTheRightVariant() {
        val options = android.os.Bundle()
        fun variantFor(width: Int, height: Int): WidgetUpdater.Variant {
            options.putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, width)
            options.putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, height)
            return WidgetUpdater.variantFor(options, WidgetUpdater.variants(WidgetUpdater.Style.M3))
        }
        assertEquals(170f, variantFor(170, 78).widthDp)
        assertEquals(255f, variantFor(255, 78).widthDp)
        assertEquals(340f, variantFor(340, 78).widthDp)
        assertEquals(160f, variantFor(170, 184).widthDp)
        assertEquals(255f, variantFor(255, 165).widthDp)
        assertEquals(340f, variantFor(340, 165).widthDp)
        // 極端に広い/高いセルでも、近い設計サイズへ丸める。
        assertEquals(340f, variantFor(600, 78).widthDp)
        assertEquals(340f, variantFor(600, 400).widthDp)
    }

    // ============================================ 5. 形のグリッド --//

    @Test
    fun theShapeGridFallsBackToFourColumnsOnNarrowScreens() {
        assertEquals(4, shapeGridColumns(320f))
        assertEquals(4, shapeGridColumns(329f))
        assertEquals(5, shapeGridColumns(330f))
        assertEquals(5, shapeGridColumns(411f))
    }

    // ==================================== 6. 外部デザイン・キャッシュ --//

    @Test
    fun theExternalPresetIsClippedByTheContainerShape() {
        val preset = preset("clip", Color.rgb(12, 34, 56))
        val bitmap = RemoteWidgetEngine.render(
            preset, 170f, 170f, art = null, containerShape = WidgetShapes.STAR5
        )
        assertEquals("星の外（角）に背景が残っている", 0, Color.alpha(bitmap.getPixel(2, 2)))
        assertEquals(255, Color.alpha(bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)))
    }

    @Test
    fun theCacheIsSafeUnderParallelAccessAndClearing() {
        val pool = Executors.newFixedThreadPool(4)
        val failure = AtomicReference<Throwable?>(null)
        val start = CountDownLatch(1)
        val done = CountDownLatch(4)
        repeat(4) { worker ->
            pool.execute {
                try {
                    start.await()
                    repeat(30) { i ->
                        val color = Color.rgb(10 + worker, 20 + i, 30)
                        val bitmap = RemoteWidgetEngine.render(
                            preset("p${i % 3}", color), 170f, 170f, art = null
                        )
                        assertNotNull(bitmap)
                        assertEquals(170 * 3, bitmap.width)
                        if (i % 7 == 0) RemoteWidgetEngine.clearCache()
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                } finally {
                    done.countDown()
                }
            }
        }
        start.countDown()
        assertTrue(done.await(60, TimeUnit.SECONDS))
        pool.shutdownNow()
        failure.get()?.let { throw AssertionError("並列アクセスで失敗", it) }
    }

    @Test
    fun aPresetThatHidesLyricsDoesNotShowThem() {
        WidgetPrefs.setShowLyrics(context, true)
        LyricsRepository.save(context, NowPlaying.title, NowPlaying.artist, lrc())
        val hiding = preset("no_lyrics", Color.rgb(9, 9, 9), lyrics = false)
        val showing = preset("with_lyrics", Color.rgb(9, 9, 9), lyrics = true)
        assertEquals(false, hiding.components.lyrics)
        assertEquals(true, showing.components.lyrics)
        // 実際のウィジェットでも、外部プリセットを選ぶと歌詞ブロックが隠れる。
        applyRemoteConfig(hiding)
        WidgetPrefs.setRemoteConfigEnabled(context, true)
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)
        WidgetPrefs.setM3Color(context, M3Style.COLOR_DARK)
        WidgetPrefs.setRemoteWidgetPreset(context, hiding.id)
        val views = remoteViews(WidgetUpdater.Style.M3, 3)
        assertEquals(View.GONE, views.lyricBlock.visibility)
        WidgetPrefs.setRemoteWidgetPreset(context, showing.id)
        assertEquals(View.VISIBLE, remoteViews(WidgetUpdater.Style.M3, 3).lyricBlock.visibility)
    }

    // ======================================== 7. システム処理の修正 --//

    @Test
    fun anExternalSupportedAppJoinsThePlayerListAfterTheBuiltIns() {
        val extra = "com.example.music"
        applyRemoteConfig(preset("x", Color.BLACK), supportedApp = extra)
        WidgetPrefs.setRemoteConfigEnabled(context, true)
        val packages = NowPlaying.supportedPackages(context)
        assertTrue("外部設定のアプリが対応一覧に入っていない", packages.contains(extra))
        // 標準 10 アプリの順番・並びは先頭のまま。
        assertEquals(NowPlaying.SUPPORTED_PACKAGES, packages.take(10))
        // 有効判定・最後に使ったアプリ・ON/OFF も同じ一覧を通る。
        assertTrue(WidgetPrefs.enabledPlayers(context).contains(extra))
        WidgetPrefs.setPlayerEnabled(context, extra, false)
        assertFalse(WidgetPrefs.enabledPlayers(context).contains(extra))
        WidgetPrefs.setPlayerEnabled(context, extra, true)
        WidgetPrefs.setLastMusicPackage(context, extra)
        assertEquals(extra, WidgetPrefs.lastMusicPackage(context))
    }

    @Test
    fun aClearedRemoteConfigLeavesOnlyTheBuiltInPlayers() {
        val extra = "com.example.music"
        applyRemoteConfig(preset("x", Color.BLACK), supportedApp = extra)
        assertTrue("外部設定のアプリが対応一覧に入っていない", NowPlaying.supportedPackages(context).contains(extra))
        // v3.3-beta7: 「利用する」の ON/OFF を廃止したので、代わりに設定を消した状態
        // （未取得・期限切れ・検証失敗と同じ扱い）で確かめる。
        RemoteConfigManager.clear(context)
        val packages = NowPlaying.supportedPackages(context)
        assertEquals(NowPlaying.SUPPORTED_PACKAGES, packages)
        assertFalse(packages.contains(extra))
    }

    @Test
    fun destroyingTheListenerTwiceIsSafe() {
        val controller = Robolectric.buildService(MusicNotificationListener::class.java)
        val service = controller.create().get()
        service.onListenerConnected()
        service.onListenerDisconnected()
        service.onDestroy()
        // 2回目の破棄（onListenerDisconnected → onDestroy の両方が来る端末）でも落ちない。
        service.onDestroy()
        controller.destroy()
    }

    // ------------------------------------------------------------ helpers --//

    private class Texts(
        val root: View,
        val title: TextView,
        val artist: TextView,
        val lyricNow: TextView,
        val lyricPrev: TextView,
        val lyricNext: TextView,
        val titleRow: View,
        val lyricBlock: View
    )

    private class Views(
        val lyricBlock: View
    )

    private fun applyRemoteViews(style: WidgetUpdater.Style, index: Int): View {
        val variant = WidgetUpdater.variants(style)[index]
        val views = WidgetUpdater.boundViews(context, style, variant)
        val parent = FrameLayout(context)
        return views.apply(context, parent).also { parent.addView(it) }
    }

    private fun textViews(style: WidgetUpdater.Style, index: Int): Texts {
        val root = applyRemoteViews(style, index)
        return Texts(
            root,
            root.findViewById(R.id.widget_title),
            root.findViewById(R.id.widget_artist),
            root.findViewById(R.id.widget_lyric_now),
            root.findViewById(R.id.widget_lyric_prev),
            root.findViewById(R.id.widget_lyric_next),
            root.findViewById(R.id.widget_title_row),
            root.findViewById(R.id.widget_lyric_block)
        )
    }

    private fun leftIn(root: View, id: Int): Int {
        var left = 0
        var node: View? = root.findViewById<View>(id) ?: return -1
        while (node != null && node !== root) {
            left += node.left
            node = node.parent as? View
        }
        return left
    }

    private fun fullCoverTitleView(style: WidgetUpdater.Style, index: Int): TextView =
        applyRemoteViews(style, index).findViewById(R.id.widget_title)

    private fun remoteViews(style: WidgetUpdater.Style, index: Int): Views {
        val root = applyRemoteViews(style, index)
        return Views(root.findViewById(R.id.widget_lyric_block))
    }

    private fun preset(id: String, color: Int, lyrics: Boolean = false) = RemoteWidgetPreset(
        id = id,
        name = id,
        renderer = "canvas_v1",
        background = null,
        backgroundColor = color,
        elements = emptyList(),
        components = RemoteDesignComponents(
            title = true, artist = true, lyrics = lyrics,
            albumArt = false, progress = true, playPause = true
        )
    )

    private fun lrc(): String = """
        [00:00.00]前の行
        [01:10.00]いまの行
        [03:10.00]次の行
    """.trimIndent()

    private fun play() {
        val art = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
        art.eraseColor(Color.rgb(200, 120, 60))
        val meta = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, "素直になれたら")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "JUJU")
            .putLong(MediaMetadata.METADATA_KEY_DURATION, 240_000L)
            .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art)
            .build()
        NowPlaying.isPlaying = true
        NowPlaying.applyMetadata(meta)
        NowPlaying.applyPlaybackState(
            android.media.session.PlaybackState.Builder()
                .setState(android.media.session.PlaybackState.STATE_PLAYING, 80_000L, 1f)
                .build()
        )
    }

    /**
     * テスト用の外部設定（署名は本物の検証を通さず、保存済みの組として置く）。
     * 既存の [RemoteConfigManager] のテスト用差し替え口（verificationKeys）と
     * 同じやり方で、検証済みの JSON を保存する。
     */
    private fun applyRemoteConfig(
        preset: RemoteWidgetPreset,
        supportedApp: String? = null
    ) {
        val json = buildString {
            append(
                """
                {
                  "schemaVersion": 1,
                  "configVersion": 5,
                  "generatedAt": "2026-12-01T00:00:00Z",
                  "expiresAt": "2029-11-01T00:00:00Z",
                  "minAppVersionCode": 50,
                  "colorPresets": [],
                  "labSettings": {},
                  "tips": [],
                  "lyricsTiming": {},
                  "supportedApps": ${if (supportedApp != null) "[{\"packageName\": \"$supportedApp\", \"name\": \"Test\", \"enabled\": true, \"metadataStrategy\": \"media_session\"}]" else "[]"},
                  "titleNormalization": [],
                  "lyricsNormalization": [],
                  "widgetPresets": [
                    {
                      "id": "${preset.id}",
                      "name": "${preset.name}",
                      "renderer": "canvas_v1",
                      "backgroundColor": "#${Integer.toHexString(preset.backgroundColor ?: 0).padStart(6, '0')}",
                      "elements": [],
                      "components": {
                        "title": true, "artist": true, "lyrics": ${preset.components.lyrics},
                        "albumArt": false, "progress": true, "playPause": true
                      }
                    }
                  ]
                }
                """.trimIndent()
            )
        }
        val raw = json.toByteArray(Charsets.UTF_8)
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(keys.private)
        signer.update(raw)
        val signature = java.util.Base64.getEncoder().encodeToString(signer.sign())
        assertTrue(RemoteConfigManager.saveAtomically(context, raw, signature))
    }
}
