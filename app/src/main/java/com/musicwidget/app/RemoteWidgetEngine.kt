package com.musicwidget.app

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.cos
import kotlin.math.sin

/**
 * v3.3-beta1: 外部 JSON の汎用ウィジェットデザイン（`renderer: canvas_v1`）を
 * 1枚の背景ビットマップに描くエンジン。
 *
 * 設計方針（ChatGPT 指示書 7-3）:
 *  - JSON をコードとして評価しない。描画要素は [RemoteConfigValidator.ELEMENT_TYPES]
 *    のホワイトリストだけ。
 *  - 座標は 0..1 の正規化座標。セル寸法に比例して変換する。
 *  - 要素数・Bitmap サイズ・色・透明度・線幅に上限を設ける（検証済み）。
 *  - 描画結果はサイズ・ジャケ写・プリセットでキャッシュし、過剰な再描画を防ぐ。
 *  - 曲名・歌詞・ボタンは RemoteViews の既存 View をそのまま使う
 *    （このエンジンは背景と装飾だけを描く。タップ操作は PendingIntent のまま）。
 */
object RemoteWidgetEngine {

    /** 生成するビットマップの長辺の上限（メモリ保護）。 */
    const val MAX_PX = 1080

    /**
     * v3.3.4 (1-5): ウィジェット背景として1枚に描くときの長辺の上限（px）。
     *
     * 全面ジャケット・外部プリセットは6サイズ分（最大 2×4 で約2MB/枚）を
     * 同時に RemoteViews へ同梱していた。M3 キャンバス（長辺 520px）と同方針で
     * 640px に抑え、6枚でも受け渡しが重すぎないようにする。
     */
    const val BACKGROUND_MAX_PX = 640

    private const val CACHE_BYTES_LIMIT = 12 * 1024 * 1024

    private val cache = LinkedHashMap<String, Bitmap>(8, 0.75f, true)
    private var cacheBytes = 0L

    private fun bytesOf(bitmap: Bitmap): Long =
        (bitmap.rowBytes.toLong() * bitmap.height).coerceAtLeast(1L)

    /** v3.3-beta3: 読み取りも書き込みと同じロックで守る（LinkedHashMap は読むと順序が変わる）。 */
    @Synchronized
    private fun get(key: String): Bitmap? = cache[key]

    @Synchronized
    private fun put(key: String, bitmap: Bitmap) {
        cache.remove(key)?.let { cacheBytes -= bytesOf(it) }
        cache[key] = bitmap
        cacheBytes += bytesOf(bitmap)
        val iterator = cache.entries.iterator()
        while (cacheBytes > CACHE_BYTES_LIMIT && iterator.hasNext()) {
            val eldest = iterator.next()
            cacheBytes -= bytesOf(eldest.value)
            iterator.remove()
        }
    }

    /**
     * プリセットを1枚の背景にする。
     *
     * @param art ジャケ写（`components.albumArt` が true のときだけ描く）
     * @param artShape ジャケ写を切り抜く形（[WidgetShapes]）
     * @param containerShape ウィジェットの枠の形（背景と装飾をこの形で切り抜く）
     */
    fun render(
        preset: RemoteWidgetPreset,
        widthDp: Float,
        heightDp: Float,
        art: Bitmap?,
        artShape: String = WidgetShapes.SQUIRCLE,
        containerShape: String = WidgetShapes.SQUIRCLE,
        scale: Float = 3f,
        /**
         * v3.3-beta2: 外部設定の `configVersion`。プリセット内容のハッシュと
         * あわせてキャッシュキーに入れる（同じ ID のまま色・配置を変えても、
         * 古い Bitmap を使い回さない）。
         */
        configVersion: Int = 0
    ): Bitmap {
        val rawWidth = (widthDp * scale).toInt().coerceIn(120, MAX_PX)
        val rawPerDp = rawWidth / widthDp.coerceAtLeast(1f)
        val rawHeight = (heightDp * rawPerDp).toInt().coerceIn(60, MAX_PX)
        // v3.3.4 (1-5): 長辺を BACKGROUND_MAX_PX 以内に収める（縦横の比率は保つ）。
        val shrink = minOf(1f, BACKGROUND_MAX_PX.toFloat() / maxOf(rawWidth, rawHeight))
        val width = (rawWidth * shrink).toInt().coerceAtLeast(120)
        val perDp = width / widthDp.coerceAtLeast(1f)
        val height = (heightDp * perDp).toInt().coerceAtLeast(60)
        val key = "${preset.id}|${presetSignature(preset)}|v$configVersion|$width|$height|" +
            "${art?.let { System.identityHashCode(it) } ?: 0}|" +
            "${WidgetShapes.normalize(artShape)}|${WidgetShapes.normalize(containerShape)}"
        get(key)?.let { return it }

        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val w = width.toFloat()
        val h = height.toFloat()

        // v3.3-beta3: 外部デザインでも、選んでいるウィジェットの形で背景を
        // 切り抜く（星・円・角丸の外側に矩形の背景が残らないように）。
        // 形の外は透明なので、透過部分から背景色が漏れない。
        canvas.save()
        canvas.clipPath(
            WidgetShapes.framePath(containerShape, RectF(0f, 0f, w, h))
        )

        // 1. 背景（単色 or 線形グラデーション）。
        drawBackground(canvas, w, h, preset)

        // 2. ジャケ写（既存の形で切り抜き・中央基準の 8% 内側）。
        if (preset.components.albumArt && art != null) {
            val inset = minOf(w, h) * 0.08f
            val rect = RectF(inset, inset, w - inset, h - inset)
            val size = minOf(rect.width(), rect.height())
            // 正方形のジャケ写を、矩形の中央に置く（縦長でも歪ませない）。
            val square = RectF(
                rect.centerX() - size / 2f,
                rect.centerY() - size / 2f,
                rect.centerX() + size / 2f,
                rect.centerY() + size / 2f
            )
            drawArt(canvas, art, square, artShape)
        }

        // 3. 装飾要素（許可された種類だけ）。
        for (element in preset.elements.take(RemoteConfigValidator.MAX_ELEMENTS)) {
            drawElement(canvas, element, w, h)
        }

        canvas.restore()
        put(key, output)
        return output
    }

    /** テスト・診断用: キャッシュを空にする。 */
    @Synchronized
    fun clearCache() {
        cache.clear()
        cacheBytes = 0L
    }

    /**
     * v3.3-beta2: プリセットの内容から作る、安定した鍵（キャッシュキー用）。
     *
     * 同じ ID のまま背景色・配置・グラデーションだけが変わったときに、
     * 古い Bitmap を出さないためのもの。JSON は検証済みの値だけを持つので、
     * ここでは単純に文字列へ並べてハッシュする（JSON を評価しない）。
     */
    internal fun presetSignature(preset: RemoteWidgetPreset): String {
        val text = buildString {
            append(preset.id).append('|').append(preset.renderer).append('|')
            append(preset.backgroundColor ?: "-").append('|')
            append(gradientKey(preset.background)).append('|')
            val c = preset.components
            append(c.title).append(c.artist).append(c.lyrics)
            append(c.albumArt).append(c.progress).append(c.playPause).append('|')
            for (e in preset.elements) {
                append(e.type).append(':').append(e.x).append(',').append(e.y)
                append(',').append(e.width).append(',').append(e.height)
                append(',').append(e.radius).append(',').append(e.color)
                append(',').append(e.alpha).append(',').append(e.strokeWidth)
                append(',').append(gradientKey(e.gradient)).append(';')
            }
        }
        return RemoteConfigManager.sha256(text.toByteArray(Charsets.UTF_8)).take(16)
    }

    private fun gradientKey(gradient: RemoteGradient?): String = if (gradient == null) "-" else
        "${gradient.type}:${gradient.colors.joinToString(",")}:${gradient.angle}"

    // ------------------------------------------------------------ 背景・要素 --//

    private fun drawBackground(canvas: Canvas, w: Float, h: Float, preset: RemoteWidgetPreset) {
        val gradient = preset.background
        if (gradient == null) {
            val color = preset.backgroundColor ?: 0xFF202124.toInt()
            canvas.drawColor(color)
            return
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = linearGradient(gradient, 0f, 0f, w, h)
        canvas.drawRect(0f, 0f, w, h, paint)
    }

    private fun drawElement(canvas: Canvas, element: RemoteDesignElement, w: Float, h: Float) {
        val left = element.x * w
        val top = element.y * h
        val right = left + element.width * w
        val bottom = top + element.height * h
        if (right <= left || bottom <= top) {
            // 幅・高さ 0 の要素は線としてのみ意味がある（line だけ許可）。
            if (element.type != "line") return
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.alpha = element.alpha
        if (element.gradient != null) {
            paint.shader = linearGradient(element.gradient, left, top, right, bottom)
        } else {
            paint.color = element.color
        }
        val stroke = (element.strokeWidth * minOf(w, h)).coerceAtLeast(1f)
        when (element.type) {
            "rect" -> canvas.drawRect(left, top, right, bottom, paint)
            "rounded_rect" -> {
                val radius = (element.radius * minOf(w, h)).coerceAtLeast(0f)
                canvas.drawRoundRect(RectF(left, top, right, bottom), radius, radius, paint)
            }
            "circle" -> canvas.drawOval(RectF(left, top, right, bottom), paint)
            "line" -> {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = stroke
                paint.strokeCap = Paint.Cap.ROUND
                canvas.drawLine(left, top, right, bottom, paint)
            }
            "ring" -> {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = stroke
                canvas.drawOval(RectF(left, top, right, bottom), paint)
            }
            "progress_bar" -> {
                // 装飾のバー。実際の再生位置は既存の progress ビューが描く。
                val radius = (bottom - top) / 2f
                canvas.drawRoundRect(RectF(left, top, right, bottom), radius, radius, paint)
            }
            else -> Unit // 未知の種類は描かない（検証で拒否済み）
        }
    }

    /** 角度（0..360、90 = 上から下）から線形グラデーションを作る。 */
    private fun linearGradient(
        gradient: RemoteGradient,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float
    ): LinearGradient {
        val raw = gradient.colors.toIntArray()
        // v3.3.3: 単色（1色）のグラデーションでも LinearGradient が落ちないように、
        // 同じ色を2つ並べた停止点を作る（以前は colors.plus(...) の戻り値を捨てていた）。
        val colors = when (raw.size) {
            0 -> intArrayOf(0xFF202124.toInt(), 0xFF202124.toInt())
            1 -> intArrayOf(raw[0], raw[0])
            else -> raw
        }
        val angle = Math.toRadians(gradient.angle.toDouble())
        val cx = (left + right) / 2f
        val cy = (top + bottom) / 2f
        val halfW = (right - left) / 2f
        val halfH = (bottom - top) / 2f
        val dx = (cos(angle) * halfW).toFloat()
        val dy = (sin(angle) * halfH).toFloat()
        val x0 = cx - dx
        val y0 = cy - dy
        val x1 = cx + dx
        val y1 = cy + dy
        // v3.3.4 (Grok 指摘): 幅・高さ 0 の要素や角度の組み合わせで始点と終点が
        // 同じ（ゼロ長線分）になると LinearGradient が例外を投げる。
        // そのときは最初の色の単色として描く（1px ぶんの長さで同じ色を2つ並べる）。
        if (x0 == x1 && y0 == y1) {
            val solid = colors[0]
            return LinearGradient(
                x0, y0, x0 + 1f, y0,
                intArrayOf(solid, solid), null, Shader.TileMode.CLAMP
            )
        }
        return LinearGradient(
            x0, y0, x1, y1,
            colors, null, Shader.TileMode.CLAMP
        )
    }

    /** ジャケ写を形に切り抜いて置く。 */
    private fun drawArt(canvas: Canvas, art: Bitmap, rect: RectF, shape: String) {
        val size = minOf(rect.width(), rect.height())
        if (size <= 0f) return
        val output = Bitmap.createBitmap(
            size.toInt().coerceAtLeast(8),
            size.toInt().coerceAtLeast(8),
            Bitmap.Config.ARGB_8888
        )
        val artCanvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val scale = size / minOf(art.width, art.height).coerceAtLeast(1)
        paint.shader = BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(
                Matrix().apply {
                    setScale(scale, scale)
                    postTranslate(
                        (size - art.width * scale) / 2f,
                        (size - art.height * scale) / 2f
                    )
                }
            )
        }
        artCanvas.drawPath(
            WidgetShapes.path(shape, RectF(0f, 0f, size, size)),
            paint
        )
        canvas.drawBitmap(output, rect.centerX() - size / 2f, rect.centerY() - size / 2f, null)
        output.recycle()
    }
}
