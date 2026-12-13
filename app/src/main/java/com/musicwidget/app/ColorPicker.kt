package com.musicwidget.app

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * v3.2.1: カスタムカラーの HSV（色相 0..360° / 彩度・明度 0..1）。
 */
data class Hsv(val hue: Float, val saturation: Float, val value: Float)

/** v3.2.1: カスタムカラーのピッカーの切り替え（HSV / RGB）。 */
enum class ColorMode { HSV, RGB }

/**
 * v3.2.1: 色の計算（RGB ⇄ HSV・HEX・スライダーのグラデーション）。
 *
 * Android の `Color` に頼らずに書いてあるので、単体テストで端まで確かめられる。
 * アプリテーマのカスタムカラーと、One UI 2×2 の下部グラデーションの
 * カスタム色が、同じこの計算を使う（見た目と保存値が食い違わないように）。
 */
object ColorMath {

    fun clamp(value: Int): Int = value.coerceIn(0, 255)

    fun argb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or (clamp(r) shl 16) or (clamp(g) shl 8) or clamp(b)

    fun red(argb: Int): Int = (argb shr 16) and 0xFF

    fun green(argb: Int): Int = (argb shr 8) and 0xFF

    fun blue(argb: Int): Int = argb and 0xFF

    /** `#RRGGBB`（HEX 表記。透明度は出さない）。 */
    fun hex(argb: Int): String =
        String.format("#%02X%02X%02X", red(argb), green(argb), blue(argb))

    /**
     * HSV → ARGB。色相は 360° を超えても 0..360 に丸める（スライダーの端）。
     */
    fun hsvToArgb(hsv: Hsv): Int {
        val h = ((hsv.hue % 360f) + 360f) % 360f
        val s = hsv.saturation.coerceIn(0f, 1f)
        val v = hsv.value.coerceIn(0f, 1f)
        val c = v * s
        val x = c * (1f - abs((h / 60f) % 2f - 1f))
        val m = v - c
        val sector = ((h / 60f).toInt()) % 6
        val r: Float
        val g: Float
        val b: Float
        when (sector) {
            0 -> { r = c; g = x; b = 0f }
            1 -> { r = x; g = c; b = 0f }
            2 -> { r = 0f; g = c; b = x }
            3 -> { r = 0f; g = x; b = c }
            4 -> { r = x; g = 0f; b = c }
            else -> { r = c; g = 0f; b = x }
        }
        return argb(
            ((r + m) * 255f).roundToInt(),
            ((g + m) * 255f).roundToInt(),
            ((b + m) * 255f).roundToInt()
        )
    }

    /**
     * ARGB → HSV。灰色（彩度 0）のときの色相は 0°（赤）になる。
     * 明るさが 0 の黒でも、呼び出し側が持っている色相を上書きしないよう、
     * ピッカー側は返ってきた色相をそのまま使わない（[CustomColorPicker] を参照）。
     */
    fun argbToHsv(argb: Int): Hsv {
        val r = red(argb) / 255f
        val g = green(argb) / 255f
        val b = blue(argb) / 255f
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val delta = max - min
        val hue = when {
            delta <= 0f -> 0f
            max == r -> 60f * (((g - b) / delta) % 6f)
            max == g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }
        return Hsv(
            hue = ((hue % 360f) + 360f) % 360f,
            saturation = if (max <= 0f) 0f else (delta / max),
            value = max
        )
    }

    /** 色相バーの色（虹色）。0°, 60°, … 360° の7点。 */
    fun hueStops(): List<Int> = (0..6).map { hsvToArgb(Hsv(it * 60f, 1f, 1f)) }

    /**
     * 彩度バーの色。いまの色相・明度のまま、彩度だけ 0 → 1 に動かした両端。
     */
    fun saturationStops(hsv: Hsv): List<Int> = listOf(
        hsvToArgb(Hsv(hsv.hue, 0f, hsv.value)),
        hsvToArgb(Hsv(hsv.hue, 1f, hsv.value))
    )

    /**
     * 明度バーの色。いまの色相・彩度のまま、明度だけ 0 → 1 に動かした両端。
     */
    fun valueStops(hsv: Hsv): List<Int> = listOf(
        hsvToArgb(Hsv(hsv.hue, hsv.saturation, 0f)),
        hsvToArgb(Hsv(hsv.hue, hsv.saturation, 1f))
    )

    /** RGB スライダーのチャンネル。 */
    const val CHANNEL_RED = 0
    const val CHANNEL_GREEN = 1
    const val CHANNEL_BLUE = 2

    /**
     * RGB スライダーのバーの色。
     *
     * v3.2.2（本人の実機動画）: 以前は「ほかの2色をいまの値に固定して、その
     * チャンネルだけ 0→255」にしていたため、赤のバーが水色→マゼンタ、緑が
     * ピンク→黄色のように **ほかの色が混ざってカラフル** に見えていた。
     * いまはチャンネルごとの単色グラデーションにする:
     *  赤 = 黒 → 純赤 / 緑 = 黒 → 純緑 / 青 = 黒 → 純青。
     * これで「どこを動かすと何が変わるか」がバーの色だけで分かる。
     * [argb] は互換のために受け取るが、バーの色には使わない。
     */
    @Suppress("UNUSED_PARAMETER")
    fun channelStops(channel: Int, argb: Int): List<Int> = when (channel) {
        CHANNEL_RED -> listOf(0xFF000000.toInt(), 0xFFFF0000.toInt())
        CHANNEL_GREEN -> listOf(0xFF000000.toInt(), 0xFF00FF00.toInt())
        else -> listOf(0xFF000000.toInt(), 0xFF0000FF.toInt())
    }
}

/**
 * v3.2.1: 幕（One UI 2×2 の下部グラデーション）の色から、文字色と濃さを決める。
 *
 * 幕は [WidgetBackground.stockHero] が **セルの下半分（[VEIL_FADE_START] = 5割）
 * から** 描く位置依存のグラデーション（[veilAlphaAt]）。上半分はジャケ写を
 * そのまま見せ、下へ行くほど自然に濃くなる。
 *
 * v3.2.1 の修正（本人の実機スクショ）:
 *  - 以前は幕が 2割の高さから始まり、さらに文字帯の上端で 4.5:1 を満たすために
 *    幕を自動で濃くしていたため、下8割がベタ塗りになっていた。**開始位置を5割に
 *    直し、文字帯の自動の吊り上げはやめた**（濃さは「強さ」スライダーで決める）。
 *  - 文字色は、設定で「白」「黒」が選ばれていれば **必ずその色** を使う
 *    （[WidgetUpdater.stockVeil]）。「自動」のときだけ、実際に描かれる背景
 *    （位置ごとの幕＋その位置のジャケ写の画素）で白 / 濃い色を比べて選ぶ。
 *
 * 4.5:1 を**常に**確保できるわけではない。幕の色そのもののコントラストが
 * 4.5:1 に届かない色（例: `#808080`）や、強さを下げて幕が薄いときは、届かない
 * ので、その中で最も高い比率の組み合わせを使う（[InkChoice.ratio] に実測値）。
 *
 * 文字・再生ボタン・前後ボタンの色はこの1つの結果を使う（プレビューも本番も同じ）。
 */
object TintInk {

    /** 白文字。 */
    val WHITE = 0xFFFFFFFF.toInt()

    /** 明るい幕の上に置く濃い文字（One UI 純正と同じ、わずかに青みのある黒）。 */
    val DARK = 0xFF1B1B1F.toInt()

    /** これ以上の輝度なら「明るい幕」とみなす（文字色の決定には使わない）。 */
    const val LIGHT_THRESHOLD = 0.45f

    /** 小さな文字でも読めるように目標とするコントラスト比（WCAG AA）。 */
    const val MIN_CONTRAST = 4.5f

    /**
     * ジャケ写が無いときの、幕の下の下地色。
     * `widget_bg_base` に近い暗い面（幕を重ねた結果の計算にだけ使う）。
     */
    const val DEFAULT_BACKDROP = 0xFF202124.toInt()

    /** 暗い幕の一番下の不透明度（従来の濃さ）。 */
    const val DARK_VEIL_ALPHA = 0xF2

    /**
     * 明るい幕の一番下の不透明度。
     *
     * 黒文字はアンチエイリアスが背景に混ざると輪郭がぼやけるので、明るい幕は
     * 濃いめにする（v3.2.1）。
     */
    const val LIGHT_VEIL_ALPHA = 0xF7

    // ------------------------------------- v3.2.1 幕の位置ごとの濃さと文字帯 --//

    /**
     * 幕が溶け始める高さ（セルの高さに対する割合）。
     *
     * v3.2.1: 0.20（下8割）→ 0.50（下半分）。
     *
     * v3.3-beta1: **0.50 → 0.34**。本人の実機スクショ（2026-12-13）で、
     * 曲名（帯の上端 0.26）の上半分が明るいジャケ写に埋もれて読めなかった。
     * 幕の始まりを曲名のすぐ上まで上げ、[VEIL_EASE] も 0.72 → 0.45 にして
     * 曲名の位置（0.5 前後）で十分な濃さになるようにした。
     * 一番下は今までどおり不透明（見た目の濃さは変えない）。
     */
    const val VEIL_FADE_START = 0.34f

    /**
     * 文字が乗る帯の上端（セルの高さに対する割合）。
     *
     * One UI 2×2（設計 170×165dp）の実測値から決めた、**最も上に出る文字**の位置。
     * 幕は5割から始まるので、この位置では幕はまだ 0（ジャケ写そのまま）。
     * 自動の文字色は、この帯の「幕をかけたあとの画素」で比べる。
     */
    const val TEXT_BAND_TOP = 0.26f

    /** 文字・ボタンが乗る帯の下端（操作列の下端。シークバーの上）。 */
    const val TEXT_BAND_BOTTOM = 0.94f

    /**
     * 幕の濃さのカーブ（`fadeStart` を 0、セルの下端を 1 としたときの指数）。
     *
     * 1 より大きいと上のほうが薄く、下へ行くほど濃くなる。5割から始まる幕が
     * 自然なランプに見える値（1.0 = 直線、2.0 = 下だけ急）。
     */
    private const val VEIL_EASE = 0.45f

    /**
     * 幕のグラデーションの止め値の位置（`fadeStart` を 0、セルの下端を 1 とした値）。
     *
     * [WidgetBackground.stockHero] の LinearGradient はこの位置に色を置くので、
     * 描かれた幕と [veilAlphaAt] の計算が完全に一致する（評価と見た目がずれない）。
     */
    internal val VEIL_STOPS = floatArrayOf(0f, 0.15f, 0.3f, 0.45f, 0.6f, 0.75f, 0.9f, 1f)

    /**
     * sRGB のガンマを外した値（0..1）。
     *
     * WCAG 2.x の相対輝度の式のとおり、しきい値は `0.04045`（sRGB の規格。).
     */
    private fun linear(channel: Int): Float {
        val c = channel / 255f
        return if (c <= 0.04045f) {
            c / 12.92f
        } else {
            ((c + 0.055f) / 1.055f).pow(2.4f)
        }
    }

    /** WCAG の相対輝度（0 = 黒、1 = 白）。 */
    fun luminance(argb: Int): Float =
        0.2126f * linear(ColorMath.red(argb)) +
            0.7152f * linear(ColorMath.green(argb)) +
            0.0722f * linear(ColorMath.blue(argb))

    fun isLight(argb: Int, threshold: Float = LIGHT_THRESHOLD): Boolean =
        luminance(argb) >= threshold

    /**
     * 幕の色を不透明度 [alpha] で下地 [backdrop] に重ねた、実際に見える色。
     *
     * Android の Canvas と同じ src-over（整数で十分な精度）。
     */
    fun composite(color: Int, alpha: Int, backdrop: Int): Int {
        val a = alpha.coerceIn(0, 255)
        fun mix(fg: Int, bg: Int): Int =
            (fg * a + bg * (255 - a) + 127) / 255
        return ColorMath.argb(
            mix(ColorMath.red(color), ColorMath.red(backdrop)),
            mix(ColorMath.green(color), ColorMath.green(backdrop)),
            mix(ColorMath.blue(color), ColorMath.blue(backdrop))
        )
    }

    /** WCAG のコントラスト比（1:1〜21:1）。 */
    fun contrastRatio(foreground: Int, background: Int): Float {
        val a = luminance(foreground)
        val b = luminance(background)
        val lighter = max(a, b)
        val darker = min(a, b)
        return (lighter + 0.05f) / (darker + 0.05f)
    }

    /** 幕を重ねた背景に対する、文字色のコントラスト比。 */
    fun contrastOnVeil(
        ink: Int,
        tint: Int,
        alpha: Int,
        backdrop: Int = DEFAULT_BACKDROP
    ): Float = contrastRatio(ink, composite(tint, alpha, backdrop))

    /** 幕の下に敷かれる色（ジャケ写の代表色。無ければ [DEFAULT_BACKDROP]）。 */
    fun veilBackdrop(art: Bitmap?): Int = AlbumColors.averageColor(art) ?: DEFAULT_BACKDROP

    /**
     * 幕に置く文字色と、そのときの幕の不透明度。
     *
     * @param ratio 選んだ文字色の、合成後の背景に対する最低コントラスト比
     * @param whiteRatio 白文字のコントラスト比（根拠として残す）
     * @param darkRatio 濃い文字のコントラスト比（根拠として残す）
     */
    data class InkChoice(
        val ink: Int,
        /** 幕の一番下（セルの下端）の不透明度。 */
        val alpha: Int,
        /**
         * 文字帯で測った、選んだ文字色の**最低**コントラスト比。
         * [art] が null のときは、幕の一番濃いところ（[alpha]）での比率。
         */
        val ratio: Float,
        val whiteRatio: Float,
        val darkRatio: Float,
        val darkInk: Boolean
    )

    /**
     * 白文字と濃い文字のコントラスト比を計算し、高い方を選ぶ。
     *
     * 幕の濃さは [baseAlpha] のまま（自動で濃くしない）。
     *
     * @param tint 幕の色（0xRRGGBB）
     * @param baseAlpha 幕の一番下の不透明度（0..255）。0 なら幕なし。
     * @param backdrop 幕の下に敷かれる色（[art] が無いときだけ使う）
     * @param art いま描くジャケ写。渡すと、文字帯の位置ごとの幕の濃さと、
     *            その位置に対応するジャケ写の画素（最も明るい／暗い色）で
     *            **帯の中で最も低いコントラスト**を評価する。
     *            null のときは幕の一番濃いところと [backdrop] の1点で比べる。
     */
    fun chooseInk(
        tint: Int,
        baseAlpha: Int,
        backdrop: Int = DEFAULT_BACKDROP,
        art: Bitmap? = null
    ): InkChoice {
        val base = baseAlpha.coerceIn(0, 255)

        if (art == null) {
            val background = composite(tint, base, backdrop)
            val white = contrastRatio(WHITE, background)
            val dark = contrastRatio(DARK, background)
            return if (dark >= white) {
                InkChoice(DARK, base, dark, white, dark, true)
            } else {
                InkChoice(WHITE, base, white, white, dark, false)
            }
        }

        // 文字帯の画素は、実際に描く下地（白文字＝ぼかしあり / 濃い文字＝なし）
        // から読む。サンプリング漏れで最低コントラストを高く見積もらないよう、
        // 帯の中の全画素（96×93 の評価用画像の横1px 刻み）の最小・最大を見る。
        val bandWithBlur = band(art, veilArt = true)
        val bandNoBlur = band(art, veilArt = false)
        return bandChoice(tint, base, bandWithBlur, bandNoBlur)
    }

    /** 文字帯の1行ぶんの、実際に描かれる下地のいちばん暗い画素・明るい画素。 */
    private class BandRow(val fraction: Float, val darkest: Int, val lightest: Int)

    /** 文字帯の全行（上から下へ）。 */
    private class Band(val rows: List<BandRow>)

    private val bandLock = Any()
    private var bandArt: Bitmap? = null
    private var bandWithBlur: Band? = null
    private var bandNoBlur: Band? = null

    /**
     * ジャケ写 [art] の、文字帯の下地（ぼかしあり / なし）。
     * 同じジャケ写の間は使い回す（プレビューのスライダーを動かしても作り直さない）。
     */
    private fun band(art: Bitmap, veilArt: Boolean): Band = synchronized(bandLock) {
        if (bandArt !== art) {
            bandArt = art
            bandWithBlur = null
            bandNoBlur = null
        }
        val cached = if (veilArt) bandWithBlur else bandNoBlur
        if (cached != null) return cached
        val built = buildBand(art, veilArt)
        if (veilArt) bandWithBlur = built else bandNoBlur = built
        built
    }

    /**
     * [WidgetBackground.stockBackdrop] の画素から、文字帯の行ごとの
     * 「最も暗い画素」「最も明るい画素」を取る。
     *
     * 濃い文字は明るい画素の上で、白文字は暗い画素の上でコントラストが
     * 最も低くなる（同じ幕の不透明度なら、背景の輝度に対して単調）ので、
     * 行ごとの両端だけを残せば、帯の中の最低値を取りこぼさない。
     */
    private fun buildBand(art: Bitmap, veilArt: Boolean): Band {
        val bitmap = try {
            WidgetBackground.stockBackdrop(art, veilArt = veilArt)
        } catch (t: Throwable) {
            return Band(emptyList())
        }
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return Band(emptyList())
        val y0 = (height * TEXT_BAND_TOP).toInt().coerceIn(0, height - 1)
        val y1 = (height * TEXT_BAND_BOTTOM).toInt().coerceIn(y0, height - 1)
        val span = (height - 1).coerceAtLeast(1)
        val rows = ArrayList<BandRow>(y1 - y0 + 1)
        for (y in y0..y1) {
            var darkest = 0
            var lightest = 0
            var minLuminance = Float.MAX_VALUE
            var maxLuminance = -1f
            for (x in 0 until width) {
                val color = bitmap.getPixel(x, y)
                val value = luminance(color)
                if (value < minLuminance) {
                    minLuminance = value
                    darkest = color
                }
                if (value > maxLuminance) {
                    maxLuminance = value
                    lightest = color
                }
            }
            if (maxLuminance >= 0f) {
                rows += BandRow(y.toFloat() / span, darkest, lightest)
            }
        }
        return Band(rows)
    }

    /**
     * 文字帯のうち、幕がかかる側（[VEIL_FADE_START] より下）の行だけ。
     *
     * 文字のほとんどは下半分に乗り、グラデーションもそこから下にしか無いので、
     * 文字色の判定もここで行う（幕を消した 0% でも、ジャケ写の下半分の明るさで
     * 白 / 黒を選ぶ）。
     */
    private fun lowerRows(band: Band): List<BandRow> {
        val lower = band.rows.filter { it.fraction >= VEIL_FADE_START - 0.001f }
        return if (lower.isEmpty()) band.rows else lower
    }

    /**
     * 文字帯の各位置で、暗い画素と明るい画素に対する最低コントラストを比べる。
     *
     * 文字色によって、評価に使う下地が違う:
     *  - 濃い文字 → ぼかしなしの下地（実際に描くのは、明るい幕のときはぼかしなし）
     *  - 白文字   → ぼかしありの下地
     */
    private fun bandChoice(
        tint: Int,
        baseAlpha: Int,
        bandWithBlur: Band,
        bandNoBlur: Band
    ): InkChoice {
        val peak = baseAlpha.coerceIn(0, 255)
        var darkWorst = 21f
        var whiteWorst = 21f
        // v3.2.1: 評価するのは **下半分**（幕がかかる側）の行だけ。文字のほとんど
        // （曲名・アーティスト名・歌詞・ボタン）がここに乗り、グラデーションも
        // ここから下にしか無い。上まで含めると「幕の無い画素」で判定が決まって
        // しまい、幕の色と文字色がちぐはぐになる。
        // 濃い文字: いちばん**暗い**画素で測る（暗い文字は、暗い背景の上で
        // いちばん読めなくなる）。
        for (row in lowerRows(bandNoBlur)) {
            val alpha = veilAlphaAt(row.fraction, peak)
            darkWorst = minOf(
                darkWorst,
                contrastRatio(DARK, composite(tint, alpha, row.darkest))
            )
        }
        // 白文字: いちばん**明るい**画素で測る（白い文字は、明るい背景の上で
        // いちばん読めなくなる）。
        for (row in lowerRows(bandWithBlur)) {
            val alpha = veilAlphaAt(row.fraction, peak)
            whiteWorst = minOf(
                whiteWorst,
                contrastRatio(WHITE, composite(tint, alpha, row.lightest))
            )
        }
        return if (darkWorst >= whiteWorst) {
            InkChoice(DARK, peak, darkWorst, whiteWorst, darkWorst, true)
        } else {
            InkChoice(WHITE, peak, whiteWorst, whiteWorst, darkWorst, false)
        }
    }

    /**
     * [ink] を [tint] の幕（一番下の不透明度 [peakAlpha]）の上に置いたときの、
     * 文字帯で最も低いコントラスト比。
     *
     * 文字色を設定で固定したとき（白 / 黒）に、実際の読みやすさを残すために使う。
     */
    fun contrastFor(
        ink: Int,
        tint: Int,
        peakAlpha: Int,
        backdrop: Int = DEFAULT_BACKDROP,
        art: Bitmap? = null,
        veilArt: Boolean = false
    ): Float {
        val peak = peakAlpha.coerceIn(0, 255)
        if (art == null) return contrastRatio(ink, composite(tint, peak, backdrop))
        val rows = lowerRows(band(art, veilArt))
        if (rows.isEmpty()) return contrastRatio(ink, composite(tint, peak, backdrop))
        var worst = 21f
        for (row in rows) {
            val alpha = veilAlphaAt(row.fraction, peak)
            val pixel = if (ink == WHITE) row.lightest else row.darkest
            worst = minOf(worst, contrastRatio(ink, composite(tint, alpha, pixel)))
        }
        return worst
    }

    /**
     * 幕のグラデーションの、高さ [fraction] での不透明度（0..255）。
     *
     * [WidgetBackground.stockHero] が描く LinearGradient と同じ形:
     * [fadeStart]（0）からセルの下端（[peakAlpha]）まで、下へ行くほど濃くなる
     * （[VEIL_EASE] 乗のカーブ）。[fadeStart] より上は 0（ジャケ写そのまま）。
     */
    fun veilAlphaAt(
        fraction: Float,
        peakAlpha: Int,
        fadeStart: Float = VEIL_FADE_START
    ): Int {
        val peak = peakAlpha.coerceIn(0, 255)
        if (peak == 0) return 0
        val start = fadeStart.coerceIn(0f, 0.95f)
        val f = fraction.coerceIn(0f, 1f)
        if (f <= start) return 0
        val t = ((f - start) / (1f - start)).coerceIn(0f, 1f)
        return (peak * curveAt(t)).roundToInt().coerceIn(0, peak)
    }

    /**
     * [VEIL_STOPS] を折れ線で結んだ、位置 [t]（0..1）の濃さ（0..1）。
     *
     * 描画（LinearGradient）と同じ補間で返す。
     */
    private fun curveAt(t: Float): Float {
        val stops = VEIL_STOPS
        var index = 0
        while (index < stops.lastIndex && t > stops[index + 1]) index++
        if (index >= stops.lastIndex) return curve(stops[stops.lastIndex])
        val from = stops[index]
        val to = stops[index + 1]
        val span = to - from
        if (span <= 0f) return curve(to)
        val valueFrom = curve(from)
        val valueTo = curve(to)
        return valueFrom + (valueTo - valueFrom) * (t - from) / span
    }

    /** 幕の濃さのカーブ（`t^[VEIL_EASE]`）。 */
    private fun curve(t: Float): Float = t.coerceIn(0f, 1f).pow(VEIL_EASE)

    /** 幕の色に合う文字色（暗い幕→白、明るい幕→黒。従来の単純な判定）。 */
    fun ink(argb: Int): Int = if (isLight(argb)) DARK else WHITE

    /** 幕の一番下の不透明度（従来の目安。実際の決定は [chooseInk]）。 */
    fun veilAlpha(argb: Int): Int = if (isLight(argb)) LIGHT_VEIL_ALPHA else DARK_VEIL_ALPHA

    /**
     * ジャケットから取った色を、幕に向いた「暗すぎず・明るすぎない」トーンにする。
     *
     * 色相と彩度は保ち、明度だけを動かして相対輝度を
     * [minLuminance]..[maxLuminance] に収める。
     */
    fun tuned(
        argb: Int,
        minLuminance: Float = 0.05f,
        maxLuminance: Float = 0.20f
    ): Int {
        val hsv = ColorMath.argbToHsv(argb)
        var low = 0f
        var high = 1f
        var best = ColorMath.hsvToArgb(Hsv(hsv.hue, hsv.saturation, maxLuminance))
        repeat(24) {
            val mid = (low + high) / 2f
            val color = ColorMath.hsvToArgb(Hsv(hsv.hue, hsv.saturation, mid))
            best = color
            val lum = luminance(color)
            if (lum > maxLuminance) {
                high = mid
            } else if (lum < minLuminance) {
                low = mid
            } else {
                return color
            }
        }
        return best
    }
}
