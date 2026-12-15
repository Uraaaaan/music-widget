package com.musicwidget.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * v3.3: 更新前ダイアログ・更新履歴・リリースノートの Markdown 表示。
 *
 *  - 見出し `# ` / `## ` / `### `（記号を消して太字＋やや大きめ）
 *  - 箇条書き `- ` / `* ` / `+ `（`• `、入れ子は `◦` を一段下げて）
 *  - 番号付きリスト `1. `（番号は残し、入れ子はインデント）
 *  - 引用 `> `（`>` を消して色分け）
 *  - 水平線 `---` / `***` / `___`（記号を残さず区切り線）
 *  - 斜体 `*...*`・取り消し線 `~~...~~`・インラインコード `` `...` ``
 *  - 既存の `**太字**` の見た目・範囲が変わらないこと
 *
 * HTML・スクリプトを解釈しないこと、閉じていない記号がそのまま残ることも見る。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WidgetV33MarkdownTest {

    @Test
    fun headingsLoseTheirHashesAndGrowBold() {
        val annotated = BoldText.annotated("# 見出し1\n## 見出し2\n### 見出し3")
        assertFalse("# が残っている", annotated.text.contains("#"))
        assertEquals("見出し1\n見出し2\n見出し3", annotated.text)
        val sizes = annotated.spanStyles.map { it.item.fontSize.value }
        assertEquals("見出しの大きさが違う: $sizes", listOf(16f, 15f, 14f), sizes)
        assertTrue("見出しが太字でない", annotated.spanStyles.all { it.item.fontWeight == FontWeight.Bold })
    }

    @Test
    fun aHeadingCanContainBoldInline() {
        val annotated = BoldText.annotated("## **デザインを追加**")
        assertEquals("デザインを追加", annotated.text)
        // 見出しのスタイルと、行内の太字。どちらも太字で、# は消えている。
        assertEquals(2, annotated.spanStyles.size)
        assertTrue(annotated.spanStyles.all { it.item.fontWeight == FontWeight.Bold })
        assertTrue(
            "見出しの大きさが残っていない",
            annotated.spanStyles.any { it.item.fontSize.value == 15f }
        )
    }

    @Test
    fun bulletsBecomeDotsAndNestByIndent() {
        val annotated = BoldText.annotated("- 親\n  - 子\n    - 孫\n* 星\n+ 十字")
        assertEquals("• 親\n　◦ 子\n　　◦ 孫\n• 星\n• 十字", annotated.text)
        assertFalse("- が残っている", annotated.text.contains("- "))
    }

    @Test
    fun orderedListsKeepTheirNumbersAndIndent() {
        val annotated = BoldText.annotated("1. 一つ\n2. 二つ\n  1. 子")
        assertEquals("1. 一つ\n2. 二つ\n　1. 子", annotated.text)
    }

    @Test
    fun quotesAreMarkedAndColoured() {
        val style = BoldText.MarkdownStyle(quoteColor = Color.Red)
        val annotated = BoldText.annotated("> 引用です", style)
        assertEquals("│ 引用です", annotated.text)
        assertFalse("> が残っている", annotated.text.contains(">"))
        assertTrue(
            "引用の色が付いていない",
            annotated.spanStyles.any { it.item.color == Color.Red }
        )
    }

    @Test
    fun horizontalRulesBecomeALineWithoutMarkers() {
        for (rule in listOf("---", "***", "___")) {
            val annotated = BoldText.annotated("上\n$rule\n下")
            assertFalse("$rule が残っている: ${annotated.text}", annotated.text.contains(rule))
            assertTrue("区切り線になっていない", annotated.text.contains("─"))
            assertTrue("前の行が消えている", annotated.text.startsWith("上\n"))
            assertTrue("後の行が消えている", annotated.text.endsWith("\n下"))
        }
    }

    @Test
    fun italicStrikethroughAndCodeAreStyledAndLoseMarkers() {
        val annotated = BoldText.annotated("*斜体* と ~~取消~~ と `code`")
        assertEquals("斜体 と 取消 と code", annotated.text)
        assertTrue(
            "斜体になっていない",
            annotated.spanStyles.any { it.item.fontStyle == FontStyle.Italic }
        )
        assertTrue(
            "取り消し線になっていない",
            annotated.spanStyles.any { it.item.textDecoration == TextDecoration.LineThrough }
        )
        assertTrue(
            "等幅になっていない",
            annotated.spanStyles.any { it.item.fontFamily != null }
        )
    }

    @Test
    fun boldStillWinsOverItalicAndUnclosedMarkersStayText() {
        val annotated = BoldText.annotated("**太字**と*斜体*")
        assertEquals("太字と斜体", annotated.text)
        assertTrue(
            "太字が消えた",
            annotated.spanStyles.any { it.item.fontWeight == FontWeight.Bold }
        )
        assertTrue(
            "斜体が消えた",
            annotated.spanStyles.any { it.item.fontStyle == FontStyle.Italic }
        )
        // 閉じていない記号は、そのままの文字（既存の動きを変えない）。
        assertEquals("*これは斜体にならない", BoldText.annotated("*これは斜体にならない").text)
        assertEquals("**これも太字にならない", BoldText.annotated("**これも太字にならない").text)
        assertEquals("****", BoldText.annotated("****").text)
        assertTrue(BoldText.annotated("****").spanStyles.isEmpty())
    }

    @Test
    fun theExistingBoldRangesAndTextDoNotChange() {
        assertEquals(listOf(1..2, 4..5, 7..8), BoldText.boldRanges("a**ab**c**de**f**gh**"))
        val annotated = BoldText.annotated("a**ab**c**de**f**gh**")
        assertEquals("aabcdefgh", annotated.text)
        assertEquals(
            3,
            annotated.spanStyles.count { it.item.fontWeight == FontWeight.Bold }
        )
        // 更新履歴の文面（● と ・ の記号）は、そのまま残す。
        val body = "●**新デザイン**\n・**太字**を追加\n\n詳細はこちら↓↓↓"
        assertEquals(body.replace("**", ""), BoldText.annotated(body).text)
        assertTrue(BoldText.annotated(body).text.contains("●新デザイン"))
    }

    @Test
    fun htmlAndScriptsAreNeverInterpreted() {
        val annotated = BoldText.annotated("<b>タグ</b> **太字** <script>x</script>")
        assertEquals("<b>タグ</b> 太字 <script>x</script>", annotated.text)
        assertEquals(
            1,
            annotated.spanStyles.count { it.item.fontWeight == FontWeight.Bold }
        )
    }

    @Test
    fun markdownInRealSentencesStaysReadable() {
        val annotated = BoldText.annotated(
            "## 主な変更\n" +
                "- 新デザインを追加\n" +
                "  - 全面ジャケット\n" +
                "- 不具合を修正\n" +
                "\n" +
                "> 詳しくはリリースノートを見てください。\n" +
                "\n" +
                "1. 設定を開く\n" +
                "2. デザインを選ぶ\n" +
                "\n" +
                "---\n" +
                "`last_music_package` の扱いも更新しました。"
        )
        for (marker in listOf("##", "- ", "> ", "---")) {
            assertFalse("$marker が残っている: ${annotated.text}", annotated.text.contains(marker))
        }
        assertTrue(annotated.text.contains("主な変更"))
        assertTrue(annotated.text.contains("• 新デザインを追加"))
        assertTrue(annotated.text.contains("　◦ 全面ジャケット"))
        assertTrue(annotated.text.contains("1. 設定を開く"))
        assertTrue(annotated.text.contains("last_music_package"))
    }

    @Test
    fun theParsingIsStillBounded() {
        val huge = "a".repeat(BoldText.MAX_INPUT_CHARS + 5_000)
        assertEquals(BoldText.MAX_INPUT_CHARS, BoldText.annotated(huge).text.length)
    }

    @Test
    fun theDialogsAndTheChangelogUseTheThemeColours() {
        for (name in listOf("UpdateNotice.kt", "SettingsScreens.kt")) {
            val source = File("src/main/java/com/musicwidget/app/$name").readText()
            assertNotNull("$name が読めない", source)
            assertTrue(
                "$name が Markdown の表示色を渡していない",
                source.contains("BoldText.rememberMarkdownStyle()")
            )
            assertFalse(
                "$name に色を渡さない呼び出しが残っている",
                source.contains("BoldText.annotated(summary)") ||
                    source.contains("BoldText.annotated(forcedSummary)") ||
                    source.contains("BoldText.annotated(stringRes(notesRes))") ||
                    source.contains("BoldText.annotated(stringRes(Changelog.latestRes()))")
            )
        }
    }
}
