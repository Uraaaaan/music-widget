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
    @Test
    fun everyTextLineSharesTheSameAlignmentForAnOrganicShape() {
        WidgetPrefs.setShowLyrics(context, true)
        LyricsRepository.save(context, NowPlaying.title, NowPlaying.artist, lrc())
        WidgetPrefs.setM3Container(context, WidgetShapes.STAR5)
        val texts = textViews(WidgetUpdater.Style.M3, 3)
        val gravity = texts.title.gravity
        assertEquals("曲名だけ中央寄せになっていない", Gravity.CENTER_HORIZONTAL, gravity and Gravity.HORIZONTAL_GRAVITY_MASK)
        assertEquals("アーティスト名が曲名と揃っていない", gravity, texts.artist.gravity)
        assertEquals("歌詞（現在行）が曲名と揃っていない", gravity, texts.lyricNow.gravity)
        assertEquals("歌詞（前の行）が曲名と揃っていない", gravity, texts.lyricPrev.gravity)
        assertEquals("歌詞（次の行）が曲名と揃っていない", gravity, texts.lyricNext.gravity)
        // 曲名と歌詞の左端も 1px も違わない（形の内側へ同じだけ寄せる）。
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

    /** 横長セルの円は、引き伸ばした楕円ではなく、短辺の丸みのカプセルになる。 */
    @Test
    fun aWideCellWrapsAnEqualRatioShapeInACapsule() {
        val path = WidgetShapes.framePath(WidgetShapes.CIRCLE, RectF(0f, 0f, 340f, 78f))
        val bounds = RectF()
        path.computeBounds(bounds, true)
        assertEquals(0f, bounds.left, 0.01f)
        assertEquals(340f, bounds.right, 0.01f)
        assertEquals(0f, bounds.top, 0.01f)
        assertEquals(78f, bounds.bottom, 0.01f)

        val bitmap = WidgetBackground.containerSurface(340f, 78f, WidgetShapes.CIRCLE)
        val y = bitmap.height / 2
        assertEquals("横長の左端が塗られていない", 255, Color.alpha(bitmap.getPixel(1, y)))
        assertEquals("横長の右端が塗られていない", 255, Color.alpha(bitmap.getPixel(bitmap.width - 2, y)))
        // 角は落ちている（カプセル）。楕円なら角も塗られてしまう。
        assertEquals(0, Color.alpha(bitmap.getPixel(1, 1)))
        // 上端の中央はまっすぐ（カプセルの直線部分）。
        assertEquals(255, Color.alpha(bitmap.getPixel(bitmap.width / 2, 1)))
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
    fun everyShapeFillsItsBoundingBox() {
        for (id in WidgetShapes.IDS) {
            val bounds = RectF()
            WidgetShapes.unitPath(id).computeBounds(bounds, true)
            assertTrue("$id の左端に余白がある: $bounds", bounds.left <= 0.01f)
            assertTrue("$id の上端に余白がある: $bounds", bounds.top <= 0.01f)
            assertTrue("$id の右端に余白がある: $bounds", bounds.right >= 0.99f)
            assertTrue("$id の下端に余白がある: $bounds", bounds.bottom >= 0.99f)
        }
    }

    @Test
    fun aStarIsBiggerThanItWas() {
        // 以前は下側に 11% の余白があった（0.888 まで）。いまは 0.99 以上。
        val bounds = RectF()
        WidgetShapes.path(WidgetShapes.STAR5, RectF(0f, 0f, 200f, 200f))
            .computeBounds(bounds, true)
        assertTrue("星が枠いっぱいまで広がっていない: $bounds", bounds.bottom >= 199f)
        assertTrue("星の幅が枠いっぱいでない: $bounds", bounds.width() >= 199f)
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
        // 既存 9 アプリの順番・並びは先頭のまま。
        assertEquals(NowPlaying.SUPPORTED_PACKAGES, packages.take(9))
        // 有効判定・最後に使ったアプリ・ON/OFF も同じ一覧を通る。
        assertTrue(WidgetPrefs.enabledPlayers(context).contains(extra))
        WidgetPrefs.setPlayerEnabled(context, extra, false)
        assertFalse(WidgetPrefs.enabledPlayers(context).contains(extra))
        WidgetPrefs.setPlayerEnabled(context, extra, true)
        WidgetPrefs.setLastMusicPackage(context, extra)
        assertEquals(extra, WidgetPrefs.lastMusicPackage(context))
    }

    @Test
    fun aDisabledRemoteConfigLeavesOnlyTheBuiltInPlayers() {
        val extra = "com.example.music"
        applyRemoteConfig(preset("x", Color.BLACK), supportedApp = extra)
        WidgetPrefs.setRemoteConfigEnabled(context, false)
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
