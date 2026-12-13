package com.musicwidget.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * v3.3-beta1: 「形」の 5列グリッド（本人の参考スクショ相当）。
 *
 * 参考画像は 5列 × 7行のアイコンボタンで、選択中の形だけ濃い色のタイルに
 * 白い図形で示す。同じ見た目を Compose で作り、図形そのものは
 * [WidgetShapes] の正規化パスを実際に描いて見せる（アイコン画像は持たない）。
 *
 * 他社アプリの案内ボタン（参考画像の「Tomato+ を…」）は入れない（本人指定）。
 */
@Composable
internal fun M3ShapeGrid(
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val ids = WidgetShapes.IDS
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (row in ids.chunked(5)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                for (id in row) {
                    ShapeTile(
                        id = id,
                        selected = WidgetShapes.normalize(selected) == id,
                        onSelect = onSelect,
                        modifier = Modifier.weight(1f)
                    )
                }
                // 端数は同じ幅の空きで埋めて、列の位置を崩さない。
                repeat(5 - row.size) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
    Spacer(Modifier.height(6.dp))
    Text(
        stringRes(WidgetShapes.labelRes(selected)),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(top = 2.dp)
    )
}

@Composable
private fun ShapeTile(
    id: String,
    selected: Boolean,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val tile = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.62f)
    }
    val ink = if (selected) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }
    Box(
        modifier
            .height(58.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(tile)
            .clickable { onSelect(id) },
        contentAlignment = Alignment.Center
    ) {
        ShapeGlyph(
            id = id,
            color = ink,
            filled = selected,
            size = 27.dp
        )
    }
}

/**
 * 1つの形を、[WidgetShapes] のパスで描く。
 *
 * 選択中は塗りつぶし（白）、未選択は線（2dp）で、参考画像と同じ見え方にする。
 */
@Composable
internal fun ShapeGlyph(
    id: String,
    color: Color,
    filled: Boolean,
    size: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val path = WidgetShapes.path(id, android.graphics.RectF(0f, 0f, w, h))
        drawIntoCanvas { canvas ->
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            paint.color = color.toArgb()
            if (filled) {
                paint.style = android.graphics.Paint.Style.FILL
            } else {
                paint.style = android.graphics.Paint.Style.STROKE
                paint.strokeWidth = w * 0.075f
                paint.strokeJoin = android.graphics.Paint.Join.ROUND
            }
            canvas.nativeCanvas.drawPath(path, paint)
        }
    }
}

/** Compose の Color を ARGB の Int に（androidx の toArgb を使わない版）。 */
private fun Color.toArgb(): Int = (alpha * 255).toInt().shl(24) or
    (red * 255).toIntOrNullCompat().shl(16) or
    (green * 255).toIntOrNullCompat().shl(8) or
    (blue * 255).toIntOrNullCompat()

private fun Float.toIntOrNullCompat(): Int = (this * 255f).toInt().coerceIn(0, 255)
