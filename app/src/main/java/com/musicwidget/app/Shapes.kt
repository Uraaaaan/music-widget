package com.musicwidget.app

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF

/**
 * Shared geometry.
 *
 * v3.3-beta1: 形は [WidgetShapes] のカタログに移した。ここはこれまでの
 * 呼び出し（ジャケット・ボタン・枠・プレビュー）をそのまま受けるための
 * 薄い入口。
 *
 * v4.0-beta0.0: 使われなくなっていた旧スカラップ式（scallopPath と
 * SCALLOP_* 定数）は削除した。形の描画はすべて [WidgetShapes] が行う。
 */
object Shapes {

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
