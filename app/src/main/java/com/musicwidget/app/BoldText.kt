package com.musicwidget.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp

/**
 * v3.2: 更新ダイアログ・リリースノートの `**太字**` だけを、安全に太字表示にする。
 *
 * v3.3: 更新前に出すダイアログ・更新履歴・リリースノートで、基本の Markdown
 * 記法を記号のまま出さずに整えて表示する。
 *
 *  - 見出し `# ` / `## ` / `### `（`#` を消し、太字＋やや大きめ）
 *  - 太字 `**...**`
 *  - 斜体 `*...*`（`**` とは競合しない）
 *  - 取り消し線 `~~...~~`
 *  - インラインコード `` `...` ``（等幅・薄い背景）
 *  - 箇条書き `- ` / `* ` / `+ `（`• `、入れ子は `◦` を一段下げて）
 *  - 番号付きリスト `1. ` / `2. `（入れ子はインデント）
 *  - 引用 `> `（`>` を消して色分け）
 *  - 水平線 `---` / `***` / `___`（区切り線）
 *
 * HTML・WebView・スクリプトは一切使わない。`**` で囲んだ範囲を
 * [SpanStyle]（太字）にするだけの、単純な文字列処理。
 *
 *  - 閉じていない記号・空の `****` は、そのままの文字として表示する。
 *  - 入力は [MAX_INPUT_CHARS] で切る（外部のリリースノートが異常に長くても固まらない）。
 */
object BoldText {

    /** 太字として解釈する入力の上限（文字数）。 */
    const val MAX_INPUT_CHARS = 20_000

    /** 水平線として描く文字（Markdown の記号を残さない）。 */
    private const val RULE = "──────────────"

    /** 箇条書きの記号（1段目・2段目以降）。 */
    private const val BULLET = "• "
    private const val BULLET_NESTED = "◦ "

    /** 引用の頭に付ける縦線。 */
    private const val QUOTE_BAR = "│ "

    /** 行頭の見出し（`#`〜`###`）。 */
    private val HEADING = Regex("^\\s*(#{1,3})\\s+(.*)$")

    /** 水平線（`---` / `***` / `___`）。箇条書きより先に見る。 */
    private val RULE_LINE = Regex("^\\s*(?:-{3,}|_{3,}|\\*{3})\\s*$")

    /** 箇条書き（`- ` / `* ` / `+ `、先頭の空白は入れ子の深さ）。 */
    private val BULLET_LINE = Regex("^(\\s*)[-*+]\\s+(.*)$")

    /** 番号付きリスト（`1. ` / `2) `）。 */
    private val ORDERED_LINE = Regex("^(\\s*)(\\d{1,3})[.)]\\s+(.*)$")

    /** 引用（`> `）。 */
    private val QUOTE_LINE = Regex("^(\\s*)>\\s?(.*)$")

    /**
     * 表示に使う色（テーマから渡す）。テストでは既定（指定なし）を使う。
     */
    data class MarkdownStyle(
        val headingColor: Color = Color.Unspecified,
        val mutedColor: Color = Color.Unspecified,
        val quoteColor: Color = Color.Unspecified,
        val codeColor: Color = Color.Unspecified,
        val codeBackground: Color = Color.Unspecified
    )

    /** 画面のテーマ色から、Markdown の表示色を作る。 */
    @Composable
    fun rememberMarkdownStyle(): MarkdownStyle {
        val scheme = MaterialTheme.colorScheme
        return MarkdownStyle(
            headingColor = scheme.onSurface,
            mutedColor = scheme.onSurfaceVariant,
            quoteColor = scheme.onSurfaceVariant,
            codeColor = scheme.tertiary,
            codeBackground = scheme.surfaceVariant
        )
    }

    /**
     * 本文を、基本の Markdown を解釈した [AnnotatedString] にする。
     *
     * 記号だけで中身が無いもの（`****`・閉じていない `**`・`*`）は、そのままの
     * 文字として表示する。HTML はタグとして解釈しない。
     */
    fun annotated(raw: String?, style: MarkdownStyle = MarkdownStyle()): AnnotatedString {
        if (raw.isNullOrEmpty()) return AnnotatedString("")
        val text = if (raw.length > MAX_INPUT_CHARS) raw.take(MAX_INPUT_CHARS) else raw
        return buildAnnotatedString {
            val lines = text.split('\n')
            for ((index, line) in lines.withIndex()) {
                if (index > 0) append('\n')
                appendBlock(line, style)
            }
        }
    }

    /**
     * 太字の範囲（開始・終了の文字位置）。テストと、必要な画面での確認用。
     * `[start, end)` の範囲が太字になる。
     */
    fun boldRanges(raw: String?): List<IntRange> {
        if (raw.isNullOrEmpty()) return emptyList()
        val text = if (raw.length > MAX_INPUT_CHARS) raw.take(MAX_INPUT_CHARS) else raw
        val ranges = ArrayList<IntRange>()
        var index = 0
        var outIndex = 0
        while (index < text.length) {
            val open = text.indexOf("**", index)
            if (open < 0) break
            val close = text.indexOf("**", open + 2)
            if (close < 0) break
            val before = if (open > index) open - index else 0
            outIndex += before
            val bold = text.substring(open + 2, close)
            if (bold.isEmpty()) {
                outIndex += 4
            } else {
                ranges += outIndex until (outIndex + bold.length)
                outIndex += bold.length
            }
            index = close + 2
        }
        return ranges
    }

    // -------------------------------------------------------------- 行の処理 --//

    /** 1行を、行頭の記法（見出し・箇条書き・引用・水平線）を見て描く。 */
    private fun AnnotatedString.Builder.appendBlock(
        line: String,
        style: MarkdownStyle
    ) {
        // 水平線は、記号を残さず区切り線にする（前後に空行が無くても詰まらない）。
        if (RULE_LINE.matches(line)) {
            withStyle(SpanStyle(color = style.mutedColor)) { append(RULE) }
            return
        }

        HEADING.matchEntire(line)?.let { match ->
            val level = match.groupValues[1].length
            val content = match.groupValues[2]
            val size = when (level) {
                1 -> 16.sp
                2 -> 15.sp
                else -> 14.sp
            }
            withStyle(
                SpanStyle(
                    fontWeight = FontWeight.Bold,
                    fontSize = size,
                    color = style.headingColor
                )
            ) {
                appendInline(content, style, depth = 0)
            }
            return
        }

        BULLET_LINE.matchEntire(line)?.let { match ->
            val level = indentLevel(match.groupValues[1])
            append("　".repeat(level))
            append(if (level == 0) BULLET else BULLET_NESTED)
            appendInline(match.groupValues[2], style, depth = 0)
            return
        }

        ORDERED_LINE.matchEntire(line)?.let { match ->
            val level = indentLevel(match.groupValues[1])
            append("　".repeat(level))
            append(match.groupValues[2])
            append(". ")
            appendInline(match.groupValues[3], style, depth = 0)
            return
        }

        QUOTE_LINE.matchEntire(line)?.let { match ->
            // 縦線と本文を同じ色に。斜体にすると「│」が斜めに見えるので使わない。
            withStyle(SpanStyle(color = style.quoteColor)) {
                append(QUOTE_BAR)
                appendInline(match.groupValues[2], style, depth = 0)
            }
            return
        }

        // 本文（記法の無い行は、そのままの文字として描く）。
        appendInline(line, style, depth = 0)
    }

    /** 先頭の空白から入れ子の深さを出す（タブは2文字ぶん、最大3段）。 */
    private fun indentLevel(spaces: String): Int {
        var width = 0
        for (c in spaces) {
            width += if (c == '\t') 2 else 1
        }
        return (width / 2).coerceIn(0, 3)
    }

    // ------------------------------------------------------ 行内の記法（装飾） --//

    /**
     * 行内の記法を、安全に [SpanStyle] へ変えながら描く。
     *
     * [depth] は入れ子の深さ（`**太字の中の斜体**` などを、無限に再帰しないよう
     * 3段までにする）。
     */
    private fun AnnotatedString.Builder.appendInline(
        text: String,
        style: MarkdownStyle,
        depth: Int
    ) {
        var index = 0
        while (index < text.length) {
            val c = text[index]

            // インラインコード: `code`
            if (c == '`') {
                val close = text.indexOf('`', index + 1)
                if (close > index + 1) {
                    withStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            color = style.codeColor,
                            background = style.codeBackground
                        )
                    ) {
                        append(text.substring(index + 1, close))
                    }
                    index = close + 1
                    continue
                }
            }

            // 太字: **text**
            if (text.startsWith("**", index)) {
                val close = text.indexOf("**", index + 2)
                if (close == index + 2) {
                    // 空の **** は、そのままの記号として残す。
                    append("****")
                    index += 4
                    continue
                }
                if (close > index + 2) {
                    val inner = text.substring(index + 2, close)
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                        if (depth < 3) appendInline(inner, style, depth + 1) else append(inner)
                    }
                    index = close + 2
                    continue
                }
                // 閉じていない ** は、記号のまま表示する。
                append("**")
                index += 2
                continue
            }

            // 取り消し線: ~~text~~
            if (text.startsWith("~~", index)) {
                val close = text.indexOf("~~", index + 2)
                if (close > index + 2) {
                    val inner = text.substring(index + 2, close)
                    withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) {
                        append(inner)
                    }
                    index = close + 2
                    continue
                }
                append("~~")
                index += 2
                continue
            }

            // 斜体: *text*（** と競合しないよう、単独の * のときだけ）
            if (c == '*') {
                val close = italicClose(text, index + 1)
                if (close > index + 1) {
                    val inner = text.substring(index + 1, close)
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                        append(inner)
                    }
                    index = close + 1
                    continue
                }
                append('*')
                index++
                continue
            }

            append(c)
            index++
        }
    }

    /** 斜体の閉じ `*` を探す（`**` の一部になっている `*` は閉じとしない）。 */
    private fun italicClose(text: String, from: Int): Int {
        var i = from
        while (i < text.length) {
            if (text[i] == '*') {
                val previousIsStar = i > 0 && text[i - 1] == '*'
                val nextIsStar = i + 1 < text.length && text[i + 1] == '*'
                if (!previousIsStar && !nextIsStar) return i
                // `**` の並びは、斜体の閉じではない。次の文字から続ける。
                i += 2
                continue
            }
            i++
        }
        return -1
    }
}
