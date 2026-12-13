package com.musicwidget.app

import android.appwidget.AppWidgetManager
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * v3.2-bate12 の不具合修正テスト。
 *
 *  1. 曲変わりの「白飛び」: ジャケ写が届くまで描かない（[ArtGate]）
 *  2. フェード: 合成フレーム方式（alpha だけ・110ms 以上あける）
 *  3. 右下の＋/共有ボタンの影（BottomDock の余白）
 *  4. Music Now で歯車が縮む（[MainTabMetrics]）
 *  5. One UI 2×2 のボタンの上下が欠ける（行の高さ）
 *  6. 2×2 のグラデ・歌詞（現在行だけ）・四隅の白い隙間
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class WidgetV32B12Test {

    private val context get() = RuntimeEnvironment.getApplication()

    // ------------------------------------------------- 1. ジャケ写待ち --//

    @Test
    fun theWidgetWaitsForTheArtworkInsteadOfDrawingAWhiteFrame() {
        // フェードON・ジャケ写なし → まだ描かない（白飛び防止）。
        assertEquals(ArtGate.Action.WAIT, ArtGate.decide(fade = true, hasArt = false, attempt = 0))
        assertEquals(ArtGate.Action.WAIT, ArtGate.decide(fade = true, hasArt = false, attempt = 5))
        // 6回（180ms × 6 ≒ 1.1秒）待っても来なければ、あきらめて描く。
        assertEquals(ArtGate.Action.DRAW, ArtGate.decide(fade = true, hasArt = false, attempt = 6))
        // ジャケ写が届いたらすぐ描く。
        assertEquals(ArtGate.Action.DRAW, ArtGate.decide(fade = true, hasArt = true, attempt = 0))
        // フェードOFFなら待たない（今までどおり）。
        assertEquals(ArtGate.Action.DRAW, ArtGate.decide(fade = false, hasArt = false, attempt = 0))
        assertEquals(180L, ArtGate.RETRY_MS)
        assertEquals(6, ArtGate.MAX_RETRIES)
    }

    @Test
    fun aTrackChangeWithoutArtworkDoesNotArmTheFadeYet() {
        WidgetTransition.resetForTest()
        WidgetPrefs.reset(context)
        WidgetPrefs.setFadeEnabled(context, true)
        NowPlaying.reset()
        NowPlaying.applyMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, "曲A")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "歌手")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, 200_000L)
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, solid(48, Color.BLUE))
                .build()
        )
        WidgetTransition.observe()
        // 曲名だけ先に届いた状態（ジャケ写なし）。
        NowPlaying.applyMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, "曲B")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "歌手")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, 210_000L)
                .build()
        )
        assertNull(NowPlaying.albumArtFor("曲B", "歌手"))
        WidgetUpdater.updateAll(context)
        assertTrue("ジャケ写が無いのに描いてしまっている", WidgetUpdater.isWaitingForArt())
        assertFalse("白飛びする絵でフェードを仕掛けている", WidgetTransition.isFadeActive())
        WidgetUpdater.clearArtWaitForTest()
        WidgetTransition.resetForTest()
        NowPlaying.reset()
    }

    // ------------------------------------------------- 2. 合成フレーム --//

    @Test
    fun theBlendFramesOnlyMixTheTwoPictures() {
        val previous = solid(24, Color.RED)
        val fresh = solid(24, Color.GREEN)
        val fade = WidgetTransition.crossFadeFrames(previous, fresh, 700)
        // alpha は増えていく（ease-out なので等間隔 1/3・2/3 より前寄り）。
        // v3.2-bate15: 中間フレームは 2 枚。
        val alphas = fade.alphas
        assertEquals(2, alphas.size)
        assertTrue("alpha が増えていない: $alphas", alphas[0] < alphas[1])
        assertTrue("decelerate になっていない: $alphas", alphas[0] > 1f / 3f)
        assertTrue("最後まで溶けきっていない: $alphas", alphas.last() < 1f)
        // どのフレームも「赤と緑が両方ある」＝拡大・移動ではなく混ざっているだけ。
        for ((index, bitmap) in fade.bitmaps.withIndex()) {
            val c = bitmap.getPixel(12, 12)
            assertTrue("フレーム$index に赤が無い", Color.red(c) > 0)
            assertTrue("フレーム$index に緑が無い", Color.green(c) > 0)
        }
        assertTrue(fade.intervalMs >= 90L)
    }

    @Test
    fun aFadeFrameIsOneFullScreenPictureNotTheWholeWidgetLayout() {
        val frame = solid(40, Color.GRAY)
        val views = WidgetUpdater.fadeFrameSingle(context, frame)
        assertEquals(R.layout.widget_fade_frame, views.layoutId)
        val root: View = views.apply(context, FrameLayout(context))
        val image = root.findViewById<ImageView>(R.id.widget_fade_image)
        assertNotNull("フル画面の ImageView が無い", image)
    }

    @Test
    fun aFrameThatIsNeverSentStillEndsAtTheRealWidget() {
        // フレームが1枚も描かれないランチャーでも、最後の実物更新で戻る。
        // （sendCrossFade は最後に必ず updateAppWidget(id, finalViews) を送る）
        val source = java.io.File(
            "src/main/java/com/musicwidget/app/WidgetUpdater.kt"
        ).readText()
        val send = source.substringAfter("private fun sendCrossFade(")
            .substringBefore("private val frameHandler")
        assertTrue("最後の実物更新が無い", send.contains("manager.updateAppWidget(appWidgetId, finalViews)"))
        assertTrue("フレームの合間に全体更新を送っている", !send.contains("sendCrossFade(finalViews)"))
    }

    // ------------------------------------------------- 3. 下部ボタンの影 --//

    @Test
    fun theDockLeavesRoomForTheShadowOnEverySide() {
        val root = java.io.File("src/main/java/com/musicwidget/app/AppRoot.kt")
            .readText()
        val dock = root.substringAfter("private fun BottomDock(")
            .substringBefore("private fun DockActionButton(")
        assertTrue("上の余白が無い（バーの影が切れる）", dock.contains("top = 16.dp"))
        assertTrue("下の余白が無い（丸ボタンの影が切れる）", dock.contains("bottom = 22.dp"))
        // v3.2.2: バーとボタンをまとめて中央に置くので、外側の左右 16dp が
        // 14dp の影の余白になる。
        assertTrue("左右の影の余白が無い", dock.contains("padding(start = 16.dp, end = 16.dp"))
    }

    // ------------------------------------------------- 4. タブのアイコン --//

    @Test
    fun theMusicNowTabShrinksItsLabelInsteadOfTheGearIcon() {
        // Galaxy S22（360dp）: 画面 − 左右16 − ボタン68 = 260dp。
        // 52 + 52 + 16 + 12 = 132dp が縮んだタブ以外で使われる。
        assertEquals(128f, MainTabMetrics.expandedWidthDp(132f, 260f), 0.01f)
        assertEquals(116f, MainTabMetrics.expandedWidthDp(132f, 248f), 0.01f)
        // 余裕のある画面（411dp）では今までどおり 132dp。
        assertEquals(132f, MainTabMetrics.expandedWidthDp(132f, 299f), 0.01f)
        // どんなに狭くても 52dp（アイコン 22 + 左右 12）は残す。
        assertEquals(52f, MainTabMetrics.expandedWidthDp(132f, 180f), 0.01f)
        // 設定タブ・デザインタブも同じ規則。
        assertEquals(104f, MainTabMetrics.expandedWidthDp(104f, 248f), 0.01f)
        assertEquals(116f, MainTabMetrics.expandedWidthDp(116f, 248f), 0.01f)
        // アイコンは requiredSize で 22dp 固定。
        val src = java.io.File("src/main/java/com/musicwidget/app/ExpressiveComponents.kt")
            .readText()
        assertTrue("アイコンが requiredSize になっていない", src.contains("Modifier.requiredSize(22.dp)"))
    }

    // ------------------------------------------------- 5. 2×2 のボタン --//

    @Test
    fun theTwoByTwoControlsRowIsTallerThanThePlayButton() {
        val xml = java.io.File("src/main/res/layout/widget_2x2_stock.xml").readText()
        val row = xml.substringAfter("android:id=\"@+id/widget_controls\"")
            .substringBefore(">")
        assertTrue("行の高さが 48dp でない: $row", row.contains("android:layout_height=\"48dp\""))
        // 中の ▶ は 46dp なので、48dp の行なら上下が欠けない。
        val play = xml.substringAfter("android:id=\"@+id/widget_play\"")
            .substringBefore(">")
        assertTrue("▶ が 46dp でない", play.contains("android:layout_height=\"46dp\""))

        val variant = WidgetUpdater.variantFor(options(170, 165), WidgetUpdater.variants(WidgetUpdater.Style.ONE_UI))
        val root = apply(WidgetUpdater.boundViews(context, WidgetUpdater.Style.ONE_UI, variant))
        val controls = root.findViewById<View>(R.id.widget_controls)
        val playView = root.findViewById<View>(R.id.widget_play)
        assertTrue(
            "ボタンが行からはみ出している",
            playView.layoutParams.height <= controls.layoutParams.height
        )
    }

    // ------------------------------------------------- 6. 2×2 の見た目 --//

    @Test
    fun theTwoByTwoShowsOnlyTheCurrentLyricLine() {
        WidgetPrefs.reset(context)
        WidgetPrefs.setShowLyrics(context, true)
        prepareLyrics()
        val variant = WidgetUpdater.variantFor(options(170, 165), WidgetUpdater.variants(WidgetUpdater.Style.ONE_UI))
        val root = apply(WidgetUpdater.boundViews(context, WidgetUpdater.Style.ONE_UI, variant))
        assertEquals("今の行", root.findViewById<TextView>(R.id.widget_lyric_now).text.toString())
        assertEquals(
            "次の歌詞を出している",
            View.GONE,
            root.findViewById<View>(R.id.widget_lyric_next).visibility
        )
        // 現在行は2行ぶん表示できる。
        assertEquals(2, root.findViewById<TextView>(R.id.widget_lyric_now).maxLines)
    }

    @Test
    fun theStrongerVeilMakesTheBottomDarker() {
        val art = solid(64, Color.WHITE)
        fun hero(tintAlpha: Int) = WidgetBackground.stockHero(
            widthDp = 170f,
            heightDp = 165f,
            radiusDp = WidgetUpdater.TWO_ROW_RADIUS_DP,
            shape = OneUiShape.STANDARD,
            art = art,
            saturation = 1f,
            tint = 0x000000,
            tintAlpha = tintAlpha
        )
        // 一番下（幕が最大）で比べる。旧 0xE6 → 新 0xF2。
        val old = hero(0xE6)
        val new = hero(0xF2)
        val y = old.height - 3
        val x = old.width / 2
        assertTrue(
            "幕が濃くなっていない: ${Color.red(old.getPixel(x, y))} vs ${Color.red(new.getPixel(x, y))}",
            Color.red(new.getPixel(x, y)) < Color.red(old.getPixel(x, y))
        )
    }

    @Test
    fun theCornersOfTheTwoByTwoAreTransparent() {
        // 全面ジャケ写の1枚絵は、角の外側が透明（壁紙が見える）。
        val art = solid(64, Color.rgb(240, 80, 40))
        val hero = WidgetBackground.stockHero(
            widthDp = 170f,
            heightDp = 165f,
            radiusDp = WidgetUpdater.TWO_ROW_RADIUS_DP,
            shape = OneUiShape.STANDARD,
            art = art,
            saturation = 1f,
            tint = 0x000000,
            tintAlpha = 0xF2
        )
        assertEquals("左上の角が透明でない", 0, Color.alpha(hero.getPixel(0, 0)))
        assertEquals("右上の角が透明でない", 0, Color.alpha(hero.getPixel(hero.width - 1, 0)))
        assertEquals("左下の角が透明でない", 0, Color.alpha(hero.getPixel(0, hero.height - 1)))
        assertEquals(
            "右下の角が透明でない",
            0,
            Color.alpha(hero.getPixel(hero.width - 1, hero.height - 1))
        )
        // 中央は不透明（ジャケ写）。
        assertEquals(255, Color.alpha(hero.getPixel(hero.width / 2, hero.height / 2)))

        // ジャケ写があるときは、後ろの白いカードを出さない（角に白が透けない）。
        WidgetPrefs.reset(context)
        NowPlaying.applyMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, "曲")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "歌手")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, 200_000L)
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art)
                .build()
        )
        val variant = WidgetUpdater.variantFor(
            options(170, 165), WidgetUpdater.variants(WidgetUpdater.Style.ONE_UI)
        )
        val root = apply(WidgetUpdater.boundViews(context, WidgetUpdater.Style.ONE_UI, variant))
        val bg = root.findViewById<ImageView>(R.id.widget_bg_image)
        assertEquals("後ろのカードが透けている（角が白くなる）", 0, bg.imageAlpha)
        // 親も透明（白い背景を敷かない）。
        val bgDrawable = root.background
        if (bgDrawable is android.graphics.drawable.ColorDrawable) {
            assertEquals("ルートの背景が透明でない", 0, Color.alpha(bgDrawable.color))
        }
    }

    @Test
    fun theSizeMapKeepsTheTwoByThreeAndTwoByTwoApart() {
        val variants = WidgetUpdater.variants(WidgetUpdater.Style.ONE_UI)
        // One UI の 2×3 は幅255dp、2×2 は幅170dp。取り違えると絵を引き伸ばす。
        assertEquals(255f, WidgetUpdater.variantFor(options(255, 165), variants).widthDp, 0.01f)
        assertEquals(170f, WidgetUpdater.variantFor(options(170, 165), variants).widthDp, 0.01f)
        assertEquals(
            R.layout.widget_2x2_stock,
            WidgetUpdater.previewSpec(context, WidgetUpdater.Style.ONE_UI, 3).layout
        )
        assertEquals(
            R.layout.widget_2x3,
            WidgetUpdater.previewSpec(context, WidgetUpdater.Style.ONE_UI, 4).layout
        )
    }

    @Test
    fun everyWidgetLayoutKeepsItsRootTransparent() {
        for (layout in listOf(
            "widget_1x2.xml", "widget_1x3.xml", "widget_1x4.xml",
            "widget_2x2.xml", "widget_2x3.xml", "widget_2x4.xml", "widget_2x2_stock.xml"
        )) {
            val xml = java.io.File("src/main/res/layout/$layout").readText()
            val root = xml.substringAfter("<FrameLayout").substringBefore(">")
            assertTrue(
                "$layout のルートに透明な背景が無い",
                root.contains("android:background=\"@android:color/transparent\"")
            )
        }
    }

    // ------------------------------------------------------------- helper --//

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

    private fun apply(views: android.widget.RemoteViews): View {
        val parent = FrameLayout(context)
        val root = views.apply(context, parent)
        parent.addView(root)
        parent.measure(
            View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY)
        )
        parent.layout(0, 0, 1000, 1000)
        return root
    }

    private fun prepareLyrics() {
        NowPlaying.applyMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, "No.7")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "Mrs. GREEN APPLE")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, 213_000L)
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, solid(32, Color.DKGRAY))
                .build()
        )
        LyricsRepository.save(
            context, "No.7", "Mrs. GREEN APPLE",
            "[00:00.00]前の行\n[00:02.00]今の行\n[00:04.00]次の行"
        )
        NowPlaying.applyPlaybackState(
            PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 3_000L, 1f).build()
        )
    }
}
