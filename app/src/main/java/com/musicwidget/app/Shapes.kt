package com.musicwidget.app

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.cos
import kotlin.math.sin

/**
 * Shared geometry.
 *
 * v3.3-beta1: 形は [WidgetShapes] のカタログ（35 種類）に移した。ここは
 * これまでの呼び出し（ジャケット・ボタン・枠・プレビュー）をそのまま
 * 受けるための薄い入口で、スカラップの式は昔のテスト・互換のために残す。
 */
object Shapes {

    const val SCALLOP_LOBES = 12
    private const val SCALLOP_BASE = 0.91f
    private const val SCALLOP_AMPLITUDE = 0.09f
    private const val SCALLOP_STEPS = 360

    /** Circle radius that makes a scallop fill the same square as its bounding box. */
    const val SCALLOP_RADIUS_RATIO = 0.985f

    fun scallopPath(cx: Float, cy: Float, radius: Float, path: Path = Path()): Path {
        path.reset()
        val r = radius * SCALLOP_RADIUS_RATIO
        for (i in 0 until SCALLOP_STEPS) {
            val theta = Math.PI.toFloat() * 2f * i / SCALLOP_STEPS
            val rr = r * (SCALLOP_BASE + SCALLOP_AMPLITUDE * cos(SCALLOP_LOBES * theta))
            val x = cx + rr * cos(theta)
            val y = cy + rr * sin(theta)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        return path
    }

    /**
     * Fills one of the widget shapes inside [rect].
     *
     * 形の ID は [WidgetShapes] のカタログ。古い値（`scallop` など）も
     * [WidgetShapes.normalize] が読み替える。未知の値はスクワークルへ落とす。
     */
    fun drawShape(canvas: Canvas, shape: String, rect: RectF, paint: Paint) {
        WidgetShapes.draw(canvas, shape, rect, paint)
    }
}
