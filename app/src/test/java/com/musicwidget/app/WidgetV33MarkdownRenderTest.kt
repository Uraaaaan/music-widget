package com.musicwidget.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/**
 * v3.3: 更新前ダイアログ・更新履歴で使う Markdown 表示の実寸プレビュー。
 *
 * `-Dwidget.render.out=<dir>`（既定は `/workspace/previews/v3.3`）に
 * `markdown-sample.png` を書き出す。Robolectric で実際に
 * [BoldText.annotated] を描いたもので、**実機の見た目ではない**。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WidgetV33MarkdownRenderTest {

    private val dir = File(
        System.getProperty("widget.render.out") ?: "/workspace/previews/v3.3"
    ).apply { mkdirs() }

    /** 見出し・太字・斜体・取り消し線・コード・箇条書き・引用・水平線を1枚に。 */
    @Test
    fun theMarkdownSampleRendersWithoutMarkers() {
        val markdown = """
            ## 主な変更

            - **新デザイン**を追加
              - 全面ジャケット
              - *斜体*と~~取り消し線~~
            - 不具合を修正
            * `last_music_package` の扱いを修正

            ### 使い方

            1. 設定を開く
            2. デザインを選ぶ
              1. 形を選ぶ

            > 詳しくはリリースノートを見てください。

            ---

            これまでの版からの変更は以上です。
        """.trimIndent()
        val annotated = BoldText.annotated(markdown)
        // 記号が残っていないこと（プレビューの前提）。
        for (marker in listOf("##", "###", "- ", "> ", "---", "**", "`")) {
            assertFalse("記号が残っている: $marker", annotated.text.contains(marker))
        }
        assertTrue("見出しが消えている", annotated.text.contains("主な変更"))
        assertTrue("箇条書きが消えている", annotated.text.contains("• 新デザインを追加"))

        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        WidgetPrefs.reset(activity)
        val view = ComposeView(activity)
        view.setContent { Sample(annotated) }
        activity.setContentView(view)
        drawTo(activity.window.decorView, "markdown-sample.png")
        activity.finish()
    }

    @Composable
    private fun Sample(annotated: androidx.compose.ui.text.AnnotatedString) {
        WidgetAppTheme(themeVersion = 0) {
            Surface(Modifier.fillMaxSize()) {
                Text(
                    annotated,
                    modifier = Modifier.padding(20.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    lineHeight = MaterialTheme.typography.bodyMedium.lineHeight
                )
            }
        }
    }

    private fun drawTo(view: View, name: String) {
        shadowOf(Looper.getMainLooper()).idle()
        val dm = view.context.resources.displayMetrics
        val w = if (view.width > 0) view.width else dm.widthPixels
        val h = dm.heightPixels
        view.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, w, h)
        shadowOf(Looper.getMainLooper()).idle()
        val bitmap = Bitmap.createBitmap(w.coerceAtLeast(1), h.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(52, 58, 68))
        view.draw(canvas)
        FileOutputStream(File(dir, name)).use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
