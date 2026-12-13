package com.musicwidget.app

import android.content.Context
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * v3.1（正式版）の要件のうち、計算・XML・実寸描画で確かめられるもの。
 *
 *  1. M3 デザインのスタイル名称（標準 / ぼかし / 2色グラデ / 円形 1 / 円形 2 / レコード）
 *  2. M3 2×2: ジャケ写を少し右へ、アーティスト名を曲名のすぐ下へ
 *  3. M3 1×X と One UI 1×3 / 1×4: 曲名が短いときアーティスト名がすぐ右隣、
 *     長いときは曲名側が省略されてアーティスト名が潰れない
 *  4. versionCode 38 / versionName 3.2-bate3（現行）
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WidgetRelease31Test {

    // ------------------------------------------------------- 1. スタイル名称 --

    @Test
    fun theStyleNamesAreTheOnesTheUserChose() {
        val names = mapOf(
            "design_classic" to "ダイナミック（テーマ色）",
            "design_blur1" to "ジャケットぼかし",
            "design_twotone" to "2色グラデーション",
            "design_circle" to "円形 1",
            "design_circle_art" to "円形 2",
            "design_vinyl" to "レコード"
        )
        for ((key, expected) in names) {
            assertEquals(key, expected, string(key))
        }
        // 旧名称が設定画面のどこにも残っていない。
        val strings = File(valuesDir(), "strings.xml").readText()
        for (old in listOf("ぼかし V1", "2色背景", "円形（丸ジャケ）")) {
            assertFalse("旧名称が残っている: $old", strings.contains(old))
        }
        // ヒント文言も新しい名称に揃っている。
        assertTrue(string("design_twotone_hint").contains("2色グラデ"))
    }

    // ------------------------------------------------- 2. M3 2×2 の配置 ------

    @Test
    fun theTwoByTwoArtIsShiftedRightByThreeDp() {
        val card = metrics(160f, 184f, M3Style.CONTAINER_CARD, withArtist = true)
        // 左の余白だけ 3dp 増える（右端の位置は beta11 と同じ 103dp）。
        assertEquals(3f, WidgetUpdater.M3_SQUARE_START_SHIFT_DP, 0.001f)
        assertEquals(3f, card.paddingDp, 0.001f)
        assertEquals(3f, card.startExtraDp, 0.001f)
        val artLeft = card.paddingDp + card.startExtraDp
        assertEquals(6f, artLeft, 0.001f)
        assertEquals(103f, artLeft + card.artDp, 0.5f)
        // 幅はちょうど 160dp（はみ出さない）。
        val used = card.paddingDp + card.startExtraDp + card.artDp +
            WidgetUpdater.M3_SQUARE_ART_GAP_DP + card.controlsWidthDp + card.paddingDp
        assertEquals(160f, used, 0.01f)
        // XML の初期値も同じ（6 + 97 + 2 + 52 + 3 = 160）。
        assertEquals("6dp", attr("widget_m3_2x2.xml", "widget_root", "android:paddingStart"))
        assertEquals("97dp", attr("widget_m3_2x2.xml", "widget_art", "android:layout_width"))
    }

    @Test
    fun theTwoByTwoArtistIsUnderTheTitleAndBothFit() {
        assertEquals("vertical", attr("widget_m3_2x2.xml", "widget_title_row", "android:orientation"))
        assertEquals("match_parent", attr("widget_m3_2x2.xml", "widget_title", "android:layout_width"))
        assertEquals("match_parent", attr("widget_m3_2x2.xml", "widget_artist", "android:layout_width"))
        assertTrue(
            attr("widget_m3_2x2.xml", "widget_artist", "android:layout_marginTop") != ""
        )
        val m = metrics(160f, 184f, M3Style.CONTAINER_CARD, withArtist = true)
        assertFalse(m.artistInline)
        assertTrue(m.showArtist)
        // 曲名2行 + アーティスト名1行 + ジャケ写 + 余白が 184dp に収まる。
        val used = m.paddingDp * 2f + m.artDp + WidgetUpdater.M3_SQUARE_TITLE_GAP_DP +
            m.titleSp * 2f * 1.45f + m.artistSp * 1.45f + 1f
        assertTrue("used=$used", used <= 184f)
        // 曲名（最大2行）は 16.5sp を保てている。
        assertTrue("title=${m.titleSp}", m.titleSp >= 15f)
    }

    // --------------------------------- 3. 曲名のすぐ右隣にアーティスト名 ------

    @Test
    fun oneRowTitlesShrinkInsteadOfPushingTheArtistAway() {
        // XML: 曲名は wrap_content（weight なし）。
        assertEquals("wrap_content", attr("widget_m3_1row.xml", "widget_title", "android:layout_width"))
        assertEquals("", attr("widget_m3_1row.xml", "widget_title", "android:layout_weight"))
        for (name in listOf("widget_1x3.xml", "widget_1x4.xml")) {
            // One UI は曲名と影の2枚を重ねるので、曲名は FrameLayout 内で match_parent、
            // その FrameLayout が wrap_content（＝文字の幅ぴったり）になっている。
            assertEquals(name, "match_parent", attr(name, "widget_title", "android:layout_width"))
            assertEquals(name, "wrap_content", parentAttr(name, "widget_title", "android:layout_width"))
        }
        // metrics: M3 1×3 / 1×4 と One UI 1×3 / 1×4 は「曲名の横」モード。
        for (style in listOf(WidgetUpdater.Style.M3, WidgetUpdater.Style.ONE_UI)) {
            for (width in listOf(255f, 340f)) {
                val m = metrics(width, 78f, M3Style.CONTAINER_CARD, withArtist = true, style = style)
                assertTrue("style=$style width=$width", m.artistInline)
                val text = WidgetUpdater.inlineTextWidthDp(
                    width, false, style == WidgetUpdater.Style.M3, m.artDp, m.paddingDp,
                    m.startExtraDp, m.endPaddingDp
                )
                val artistMax = WidgetUpdater.inlineArtistMaxDp(
                    width, false, style == WidgetUpdater.Style.M3, m.artDp, m.paddingDp,
                    m.startExtraDp, m.endPaddingDp
                )
                val titleMax = WidgetUpdater.inlineTitleMaxDp(
                    width, false, style == WidgetUpdater.Style.M3, m.artDp, m.paddingDp,
                    m.startExtraDp, m.endPaddingDp, artistMax, showArtist = true
                )
                assertTrue("style=$style width=$width text=$text", text > 60f)
                // 曲名の上限 + アーティスト名の上限 + すき間 = 文字列の幅。
                assertEquals(
                    "style=$style width=$width",
                    text,
                    titleMax + artistMax + WidgetUpdater.INLINE_TEXT_GAP_DP,
                    0.01f
                )
                // 曲名の領域は半分以上残る。
                assertTrue("style=$style width=$width", titleMax >= text * 0.5f)
                // アーティスト名が消えているときは曲名が文字列の幅まで使える。
                val noArtist = WidgetUpdater.inlineTitleMaxDp(
                    width, false, style == WidgetUpdater.Style.M3, m.artDp, m.paddingDp,
                    m.startExtraDp, m.endPaddingDp, artistMax, showArtist = false
                )
                assertEquals(text, noArtist, 0.01f)
            }
        }
    }

    @Test
    fun aLongTitleIsEllipsizedAndTheArtistSitsRightNextToIt() {
        val context: Context = RuntimeEnvironment.getApplication()
        val longTitle = "ギターと孤独と蒼い惑星（Acoustic Ver.）"
        val artist = "結束バンド"
        renderAt(context, WidgetUpdater.Style.M3, 2, longTitle, artist, "release31-m3-1x4-long")

        val root = inflateAt(context, WidgetUpdater.Style.M3, 2, longTitle, artist)
        val title = root.findViewById<TextView>(R.id.widget_title)
        val artistView = root.findViewById<TextView>(R.id.widget_artist)
        assertEquals(View.VISIBLE, artistView.visibility)
        val density = context.resources.displayMetrics.density
        val spec = WidgetUpdater.previewSpec(context, WidgetUpdater.Style.M3, 2)
        val m = WidgetUpdater.metrics(
            WidgetUpdater.Variant(spec.widthDp, spec.heightDp, spec.layout, spec.capsule, spec.titleSp),
            m3 = true, lines = 1, container = WidgetPrefs.m3Container(context), withArtist = true
        )
        // アーティスト名の幅は実測（短い名前で曲名が必要以上に切れない）。
        val artistDp = minOf(
            WidgetUpdater.inlineArtistMaxDp(
                spec.widthDp, false, true, m.artDp, m.paddingDp, m.startExtraDp, m.endPaddingDp
            ),
            WidgetUpdater.artistWidthDp(context, artist, m.artistSp) + 1.5f
        )
        val titleMaxPx = WidgetUpdater.inlineTitleMaxDp(
            spec.widthDp, false, true, m.artDp, m.paddingDp, m.startExtraDp, m.endPaddingDp,
            artistDp,
            showArtist = true
        ) * density
        // 長い曲名は上限で止まる（＝省略される）。アーティスト名は隣に残る。
        assertTrue("title=${title.width} max=$titleMaxPx", title.width <= titleMaxPx + 2f)
        val gap = artistView.left - (title.left + title.width)
        assertTrue("gap=$gap", gap.toFloat() in -1f..(WidgetUpdater.INLINE_TEXT_GAP_DP * density + 2f))
        assertTrue("artist=${artistView.width}", artistView.width > 0)
    }

    @Test
    fun aShortTitleLeavesTheArtistRightNextToIt() {
        val context: Context = RuntimeEnvironment.getApplication()
        val shortTitle = "ハルジオン"
        val artist = "結束バンド"
        renderAt(context, WidgetUpdater.Style.M3, 2, shortTitle, artist, "release31-m3-1x4-short")

        val root = inflateAt(context, WidgetUpdater.Style.M3, 2, shortTitle, artist)
        val title = root.findViewById<TextView>(R.id.widget_title)
        val artistView = root.findViewById<TextView>(R.id.widget_artist)
        val density = context.resources.displayMetrics.density
        val spec = WidgetUpdater.previewSpec(context, WidgetUpdater.Style.M3, 2)
        val m = WidgetUpdater.metrics(
            WidgetUpdater.Variant(spec.widthDp, spec.heightDp, spec.layout, spec.capsule, spec.titleSp),
            m3 = true, lines = 1, container = WidgetPrefs.m3Container(context), withArtist = true
        )
        // 曲名が短いときは、テキスト列の半分より左で終わり、アーティスト名がすぐ右に来る。
        val textWidth = WidgetUpdater.inlineTextWidthDp(
            spec.widthDp, false, true, m.artDp, m.paddingDp, m.startExtraDp, m.endPaddingDp
        ) * density
        assertTrue("title=${title.width}", title.width < textWidth * 0.62f)
        val gap = artistView.left - (title.left + title.width)
        assertTrue("gap=$gap", gap.toFloat() in -1f..(WidgetUpdater.INLINE_TEXT_GAP_DP * density + 2f))
        // 曲名の後に大きな空白（weight=1 の名残）が残っていない。
        assertTrue("artistLeft=${artistView.left}", artistView.left < title.left + title.width + 12f * density)
    }

    @Test
    fun oneUiLongTitleKeepsTheHaloOverTheTitle() {
        val context: Context = RuntimeEnvironment.getApplication()
        val longTitle = "ギターと孤独と蒼い惑星（Acoustic Ver.）"
        val root = inflateAt(context, WidgetUpdater.Style.ONE_UI, 2, longTitle, "結束バンド")
        val title = root.findViewById<TextView>(R.id.widget_title)
        val halo = root.findViewById<TextView>(R.id.widget_title_halo)
        val artist = root.findViewById<TextView>(R.id.widget_artist)
        // 影あり／なしの2枚は同じ文字サイズ（重ねたときにずれない）。
        assertEquals(title.textSize, halo.textSize, 0.01f)
        // どちらか一方だけが出ている。
        assertTrue((title.visibility == View.VISIBLE) != (halo.visibility == View.VISIBLE))
        // 曲名の入れ物（FrameLayout）が文字の幅ぴったりになっていて、
        // アーティスト名がそのすぐ右（6dp）に来る＝weight で右端へ押されていない。
        val titleFrame = title.parent as View
        val artistFrame = artist.parent as View
        val density = context.resources.displayMetrics.density
        assertEquals(WidgetUpdater.INLINE_TEXT_GAP_DP * density, (artistFrame.left - titleFrame.right).toFloat(), 1.5f)
        assertTrue("frame=${titleFrame.width}", titleFrame.width > 0)
        // 長い曲名でもアーティスト名のぶんは空けている（曲名が右端まで伸びない）。
        val spec = WidgetUpdater.previewSpec(context, WidgetUpdater.Style.ONE_UI, 2)
        val m = WidgetUpdater.metrics(
            WidgetUpdater.Variant(spec.widthDp, spec.heightDp, spec.layout, spec.capsule, spec.titleSp),
            m3 = false, lines = 1, container = M3Style.CONTAINER_CARD, withArtist = true
        )
        val text = WidgetUpdater.inlineTextWidthDp(
            spec.widthDp, false, false, m.artDp, m.paddingDp, m.startExtraDp, m.endPaddingDp
        )
        assertTrue("frame=${titleFrame.width} text=${text * density}", titleFrame.width <= text * density + 2f)
    }

    // --------------------------------------------- 円形 2 の刷新（v3.1） ----

    @Test
    fun circleTwoFollowsTheFinalDesignImage() {
        val rects = M3Canvas.debugRects(circleInputs()).toMap()
        val r = minOf(160f, 184f) / 2f * M3Canvas.CIRCLE_ART_RADIUS_RATIO
        val art = rects.getValue("art")
        val title = rects.getValue("title")
        val artist = rects.getValue("artist")
        val play = rects.getValue("play")
        val prev = rects.getValue("prev")
        val next = rects.getValue("next")

        // 外円はセルの 94%、丸ジャケは外円の直径の約 58%（画像の 60% 相当）。
        assertEquals(2f * r * M3Canvas.CIRCLE_ART_ART_RATIO, art.width(), 0.6f)
        // 外円の上縁からしっかり余白（8%r 以上）を空ける。
        assertTrue("artTop=${art.top}", art.top - (92f - r) >= r * 0.08f)
        // リング（丸ジャケの外側 2.4dp + 線 2.2dp）と文字が重ならない。
        val ringBottom = art.centerY() + art.width() / 2f +
            M3Canvas.CIRCLE_ART_RING_GAP_DP + M3Canvas.CIRCLE_ART_RING_STROKE_DP
        assertTrue("ringBottom=$ringBottom titleTop=${title.top}", title.top >= ringBottom)
        // 曲名・アーティスト名は中央揃えで、ボタンの上。
        assertEquals(80f, title.centerX(), 0.01f)
        assertEquals(title.centerX(), artist.centerX(), 0.01f)
        assertTrue("artistBottom=${artist.bottom} playTop=${play.top}", artist.bottom <= play.top)
        // 独立3ボタン。▶ は ⏮ ⏭ より大きく、円の下縁に収まる。
        assertTrue(prev.right <= play.left && play.right <= next.left)
        assertTrue("play=${play.width()} skip=${prev.width()}", play.width() > prev.width())
        val cy = 92f
        for (b in listOf(prev, play, next)) {
            val dx = b.centerX() - 80f
            val dy = b.centerY() - cy
            val dist = kotlin.math.sqrt(dx * dx + dy * dy) + b.width() / 2f
            assertTrue("dist=$dist r=$r", dist <= r + 0.01f)
        }
        // 曲名は 9.5sp 以上（読める大きさ）。
        assertTrue("titleSize=${titleSizeOf(rects)}", titleSizeOf(rects) >= 9.5f)
    }

    @Test
    fun circleTwoDrawsTheProgressRingAroundTheArt() {
        val inputs = circleInputs()
        val rects = M3Canvas.debugRects(inputs).toMap()
        val art = rects.getValue("art")
        val scale = 2f
        val bitmap = M3Canvas.progressRing(inputs, 0.25f, scale)
        val ringR = art.width() / 2f +
            M3Canvas.CIRCLE_ART_RING_GAP_DP + M3Canvas.CIRCLE_ART_RING_STROKE_DP / 2f
        fun peak(xDp: Float, yDp: Float): Int {
            var best = 0
            for (dx in -2..2) for (dy in -2..2) {
                val x = (xDp * scale).toInt() + dx
                val y = (yDp * scale).toInt() + dy
                if (x < 0 || y < 0 || x >= bitmap.width || y >= bitmap.height) continue
                val p = bitmap.getPixel(x, y)
                val alpha = (p ushr 24) and 0xFF
                if (alpha > ((best ushr 24) and 0xFF)) best = p
            }
            return best
        }
        // 12時の開始点と 3時（25% の終点）は白、9時と6時は薄いトラックだけ。
        val top = peak(art.centerX(), art.centerY() - ringR)
        val right = peak(art.centerX() + ringR, art.centerY())
        val left = peak(art.centerX() - ringR, art.centerY())
        val bottom = peak(art.centerX(), art.centerY() + ringR)
        assertTrue("top=${Integer.toHexString(top)}", ((top ushr 24) and 0xFF) > 200)
        assertTrue("right=${Integer.toHexString(right)}", ((right ushr 24) and 0xFF) > 200)
        assertTrue("left=${Integer.toHexString(left)}", ((left ushr 24) and 0xFF) in 1..120)
        assertTrue("bottom=${Integer.toHexString(bottom)}", ((bottom ushr 24) and 0xFF) in 1..120)
        // リングは丸ジャケの外側（ジャケ写には掛からない）。
        assertTrue("ringR=$ringR artR=${art.width() / 2f}", ringR > art.width() / 2f)
    }

    @Test
    fun circleTwoShowsTheRingOnlyWhenTheProgressSettingIsOn() {
        val context: Context = RuntimeEnvironment.getApplication()
        WidgetPrefs.reset(context)
        WidgetPrefs.setM3Design(context, M3Design.CIRCLE_ART)
        WidgetPrefs.setShowProgress(context, true)
        val title = "ギターと孤独と蒼い惑星"
        val root = inflateAt(context, WidgetUpdater.Style.M3, 3, title, "結束バンド", M3Design.CIRCLE_ART)
        val ring = root.findViewById<android.widget.ImageView>(R.id.widget_progress)
        assertEquals(View.VISIBLE, ring.visibility)
        val bitmap = (ring.drawable as android.graphics.drawable.BitmapDrawable).bitmap
        // セル全体の透明な1枚（canvas と fitCenter で重なる）。リングは 1.5 倍で描く。
        assertEquals((160f * 1.5f).toInt(), bitmap.width)
        assertEquals((184f * 1.5f).toInt(), bitmap.height)
        assertEquals(
            "fitCenter",
            attr("widget_m3_canvas_ring.xml", "widget_progress", "android:scaleType")
        )
        assertEquals(
            "match_parent",
            attr("widget_m3_canvas_ring.xml", "widget_progress", "android:layout_height")
        )
        // 円形 2 の 2×2 はリング用のレイアウトを使う。
        val spec = WidgetUpdater.previewSpec(context, WidgetUpdater.Style.M3, 3)
        assertEquals(R.layout.widget_m3_canvas_ring, spec.layout)

        WidgetPrefs.setShowProgress(context, false)
        val hidden = inflateAt(context, WidgetUpdater.Style.M3, 3, title, "結束バンド", M3Design.CIRCLE_ART)
        assertEquals(View.GONE, hidden.findViewById<View>(R.id.widget_progress).visibility)
    }

    private fun circleInputs() = M3Canvas.Inputs(
        design = M3Design.CIRCLE_ART,
        widthDp = 160f,
        heightDp = 184f,
        twoRows = true,
        palette = M3Style.Palette(
            surface = 0xFFE8C66A.toInt(),
            onSurface = 0xFF1E1C22.toInt(),
            accent = 0xFF8A6B2E.toInt(),
            onAccent = 0xFFFFFFFF.toInt()
        ),
        bgSource = M3Background.DYNAMIC,
        manualColor = 0xFF6D4C9F.toInt(),
        container = M3Style.CONTAINER_CARD,
        artShape = M3Style.ART_SQUIRCLE,
        buttonShape = M3Style.BUTTON_CIRCLE,
        art = null,
        title = "ギターと孤独と蒼い惑星",
        artist = "結束バンド",
        showArtist = true,
        playing = true,
        saturation = 1.56f
    )

    /** 円形 2 の曲名サイズ（Geo は非公開なので、矩形の高さから逆算）。 */
    private fun titleSizeOf(rects: Map<String, android.graphics.RectF>): Float =
        rects.getValue("title").height() / 1.18f

    // ----------------------------------------------------------- 4. 版 ------

    @Test
    fun theVersionIsTheReleaseOne() {
        val gradle = gradleFile().readText()
        assertTrue(gradle.contains("versionCode = 55"))
        assertTrue(gradle.contains("versionName = \"3.3-beta1\""))
    }

    // ------------------------------------------------------------- helpers --

    private fun metrics(
        width: Float,
        height: Float,
        container: String,
        withArtist: Boolean,
        style: WidgetUpdater.Style = WidgetUpdater.Style.M3
    ): WidgetUpdater.Metrics = WidgetUpdater.metrics(
        WidgetUpdater.Variant(width, height, R.layout.widget_m3_1row, false, 17f),
        m3 = style == WidgetUpdater.Style.M3,
        lines = 1,
        container = container,
        withArtist = withArtist
    )

    /** 本番と同じ bind を通した RemoteViews を、実寸で inflate して返す。 */
    private fun inflateAt(
        context: Context,
        style: WidgetUpdater.Style,
        index: Int,
        title: String,
        artist: String,
        design: String = M3Design.CLASSIC
    ): View {
        WidgetPrefs.setShowArtist(context, true)
        WidgetPrefs.setM3Design(context, design)
        WidgetPrefs.setM3Container(context, M3Style.CONTAINER_CARD)
        setNowPlaying(title, artist)
        val spec = WidgetUpdater.previewSpec(context, style, index)
        val density = context.resources.displayMetrics.density
        val w = (spec.widthDp * density).toInt()
        val h = (spec.heightDp * density).toInt()
        val remote = WidgetUpdater.previewRemoteViews(context, style, index)
        val parent = FrameLayout(context)
        val view: View = remote.apply(context, parent)
        parent.addView(view, FrameLayout.LayoutParams(w, h))
        parent.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        parent.layout(0, 0, w, h)
        return parent
    }

    private fun renderAt(
        context: Context,
        style: WidgetUpdater.Style,
        index: Int,
        title: String,
        artist: String,
        name: String
    ) {
        val root = inflateAt(context, style, index, title, artist)
        val spec = WidgetUpdater.previewSpec(context, style, index)
        val density = context.resources.displayMetrics.density
        val w = (spec.widthDp * density).toInt()
        val h = (spec.heightDp * density).toInt()
        val out = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(out)
        canvas.drawColor(Color.rgb(52, 58, 68))
        root.draw(canvas)
        val dir = File(System.getProperty("widget.render.out") ?: "build/reports/widget-render")
        dir.mkdirs()
        java.io.FileOutputStream(File(dir, "$name.png")).use {
            out.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private fun setNowPlaying(title: String, artist: String) {
        val meta = android.media.MediaMetadata.Builder()
            .putString(android.media.MediaMetadata.METADATA_KEY_TITLE, title)
            .putString(android.media.MediaMetadata.METADATA_KEY_ARTIST, artist)
            .putLong(android.media.MediaMetadata.METADATA_KEY_DURATION, 213_000L)
            .putBitmap(android.media.MediaMetadata.METADATA_KEY_ALBUM_ART, SampleArt.bitmap())
            .build()
        NowPlaying.isPlaying = true
        NowPlaying.applyMetadata(meta)
        NowPlaying.applyPlaybackState(
            android.media.session.PlaybackState.Builder()
                .setState(android.media.session.PlaybackState.STATE_PLAYING, 78_000L, 1f)
                .build()
        )
    }

    private fun string(name: String): String {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(valuesDir(), "strings.xml"))
        val nodes = doc.getElementsByTagName("string")
        for (i in 0 until nodes.length) {
            val element = nodes.item(i) as? Element ?: continue
            if (element.getAttribute("name") == name) return element.textContent
        }
        throw IllegalStateException("strings.xml に $name が無い")
    }

    private fun parentAttr(name: String, idSuffix: String, attribute: String): String {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(layoutDir(), name))
        val nodes = doc.getElementsByTagName("*")
        for (i in 0 until nodes.length) {
            val element = nodes.item(i) as? Element ?: continue
            if (element.getAttribute("android:id").endsWith(idSuffix)) {
                val parent = element.parentNode as? Element ?: break
                return parent.getAttribute(attribute)
            }
        }
        throw IllegalStateException("$name に $idSuffix が無い")
    }

    private fun attr(name: String, idSuffix: String, attribute: String): String {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(layoutDir(), name))
        val nodes = doc.getElementsByTagName("*")
        for (i in 0 until nodes.length) {
            val element = nodes.item(i) as? Element ?: continue
            if (element.getAttribute("android:id").endsWith(idSuffix)) {
                return element.getAttribute(attribute)
            }
        }
        throw IllegalStateException("$name に $idSuffix が無い")
    }

    private fun layoutDir(): File =
        listOf(File("src/main/res/layout"), File("app/src/main/res/layout"))
            .firstOrNull { it.isDirectory }
            ?: throw IllegalStateException("レイアウトのフォルダが見つからない")

    private fun valuesDir(): File =
        listOf(File("src/main/res/values"), File("app/src/main/res/values"))
            .firstOrNull { it.isDirectory }
            ?: throw IllegalStateException("values のフォルダが見つからない")

    private fun gradleFile(): File =
        listOf(File("build.gradle.kts"), File("app/build.gradle.kts"))
            .firstOrNull { it.isFile }
            ?: throw IllegalStateException("build.gradle.kts が見つからない")
}
