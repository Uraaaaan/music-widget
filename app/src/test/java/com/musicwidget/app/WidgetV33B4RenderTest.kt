package com.musicwidget.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.media.MediaMetadata
import android.view.View
import android.widget.FrameLayout
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/**
 * v3.3-beta4: 「形」の当てはめ（方式 A）の目視用プレビュー。
 *
 * `-Dwidget.render.out=/workspace/previews/v3.3-beta4` で PNG を書き出す。
 *
 *  - `shapes-2x2-160x184.png` … 全 24 種の枠の形（Galaxy の 2×2 実寸 160×184）
 *  - `shapes-1x4-340x78.png`  … 全 24 種の枠の形（1×4 実寸 340×78）
 *  - `widget-<shape>-2x2.png` / `widget-<shape>-1x4.png` … 実際のウィジェット
 *
 * ここで描くのは Robolectric の描画で、**実機の見た目ではない**。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WidgetV33B4RenderTest {

    private val dir = File(
        System.getProperty("widget.render.out") ?: "/workspace/previews/v3.3-beta4"
    ).apply { mkdirs() }

    private val pad = 10
    private val label = 22

    // --------------------------------------------------------- 形の一覧 --//

    @Test
    fun everyShapeAtTheTwoByTwoCell() {
        sheet(160f, 184f, 6, "shapes-2x2-160x184.png")
    }

    @Test
    fun everyShapeAtTheOneByFourCell() {
        sheet(340f, 78f, 6, "shapes-1x4-340x78.png")
    }

    @Test
    fun everyShapeAsACenteredSquare() {
        sheet(170f, 170f, 6, "shapes-square-170.png")
    }

    /**
     * 全 24 種の枠を、短辺の実寸で並べる（背景は暗いグレー、形は白）。
     * 1マス = セル1つぶん。上下左右の余白が「形の外」で、透明なら暗い背景が見える。
     */
    private fun sheet(cellW: Float, cellH: Float, columns: Int, name: String) {
        val density = 3f
        val w = (cellW * density).toInt()
        val h = (cellH * density).toInt()
        val items = WidgetShapes.IDS
        val rows = (items.size + columns - 1) / columns
        val outW = columns * (w + pad) + pad
        val outH = rows * (h + pad + label) + pad
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.rgb(32, 36, 44))
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(212, 218, 228)
            textSize = label * 0.62f
        }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        items.forEachIndexed { index, id ->
            val col = index % columns
            val row = index / columns
            val left = pad + col * (w + pad)
            val top = pad + row * (h + pad + label)
            ourRect(canvas, left, top, w, h, id, fill)
            canvas.drawText(id, left.toFloat(), top + h + label * 0.72f, text)
        }
        write(out, name)
    }

    private fun ourRect(
        canvas: Canvas,
        left: Int,
        top: Int,
        w: Int,
        h: Int,
        shape: String,
        paint: Paint
    ) {
        val rect = RectF(left.toFloat(), top.toFloat(), left + w.toFloat(), top + h.toFloat())
        // セルの下地（形の外が見えるよう、うっすらとした枠だけ引く）。
        val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(60, 66, 78)
            style = Paint.Style.STROKE
            strokeWidth = 1f
        }
        canvas.drawRect(rect, outline)
        canvas.drawPath(WidgetShapes.framePath(shape, rect), paint)
    }

    // ------------------------------------------------- 実際のウィジェット --//

    private fun play(context: android.content.Context) {
        WidgetPrefs.reset(context)
        LyricsRepository.clearCache(context)
        val art = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(art)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = LinearGradient(
            0f, 0f, 0f, 320f,
            0xFFF6EFE2.toInt(), 0xFFE9D9BE.toInt(), Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, 320f, 320f, paint)
        paint.shader = null
        paint.color = 0xFFD8C39B.toInt()
        canvas.drawCircle(200f, 115f, 52f, paint)
        paint.color = 0xFFBFA27A.toInt()
        canvas.drawRect(32f, 198f, 288f, 211f, paint)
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

    @Test
    fun theWidgetsUserReported() {
        val context = RuntimeEnvironment.getApplication()
        play(context)
        WidgetPrefs.setShowLyrics(context, false)
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)
        WidgetPrefs.setM3Color(context, M3Style.COLOR_ALBUM)
        WidgetPrefs.setM3BgSource(context, M3Background.ALBUM)
        WidgetPrefs.setM3ArtShape(context, WidgetShapes.SQUIRCLE)
        WidgetPrefs.setM3ButtonShape(context, WidgetShapes.ROUND)
        for (shape in listOf(
            WidgetShapes.TRIANGLE, WidgetShapes.PENTAGON, WidgetShapes.STAR5,
            WidgetShapes.HEART, WidgetShapes.HEXAGON, WidgetShapes.DOME,
            WidgetShapes.PIXEL, WidgetShapes.SQUIRCLE
        )) {
            WidgetPrefs.setM3Container(context, shape)
            render(context, "widget-$shape-2x2.png", WidgetUpdater.Style.M3, 3)
            render(context, "widget-$shape-1x4.png", WidgetUpdater.Style.M3, 2)
        }
        // 全面ジャケット（曲名 ON）も、同じ形で確認する（形は「ジャケットの形」を使う）。
        WidgetPrefs.setM3Design(context, M3Design.FULL_COVER)
        WidgetPrefs.setFullCoverTitle(context, true)
        for (shape in listOf(WidgetShapes.TRIANGLE, WidgetShapes.STAR5, WidgetShapes.SQUIRCLE)) {
            WidgetPrefs.setM3ArtShape(context, shape)
            WidgetPrefs.setM3Container(context, shape)
            render(context, "fullcover-$shape-2x2.png", WidgetUpdater.Style.M3, 3)
            render(context, "fullcover-$shape-1x4.png", WidgetUpdater.Style.M3, 2)
        }
    }

    private fun render(
        context: android.content.Context,
        name: String,
        style: WidgetUpdater.Style,
        index: Int
    ) {
        val variant = WidgetUpdater.variants(style)[index]
        val views = WidgetUpdater.boundViews(context, style, variant)
        val density = context.resources.displayMetrics.density
        val w = (variant.widthDp * density).toInt()
        val h = (variant.heightDp * density).toInt()
        val parent = FrameLayout(context)
        val view: View = views.apply(context, parent)
        parent.addView(view, FrameLayout.LayoutParams(w, h))
        parent.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        parent.layout(0, 0, w, h)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.rgb(52, 58, 68))
        parent.draw(canvas)
        write(out, name)
    }

    private fun write(bitmap: Bitmap, name: String) {
        FileOutputStream(File(dir, name)).use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
