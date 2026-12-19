package com.musicwidget.app

import android.graphics.Bitmap
import android.graphics.Color

/**
 * ジャケ写カラー: turns the current cover into a small Material 3 palette.
 *
 * The cover is downsampled to 24×24, every pixel becomes a hue vote weighted by
 * saturation and brightness (so a vivid accent beats a big beige background),
 * and the winning hue is re-expanded into four roles:
 *
 *  surface  — deep, low-brightness tint that white text stays crisp on
 *  alt      — a neighbouring deep tone, the second gradient stop
 *  accent   — the vibrant FAB colour
 *  onAccent — white or near-black, whichever reads better on the accent
 *
 * （v2.0-beta2: この抽出色を使うのは Material 3 の「ジャケ写カラー」だけ。
 * One UI は抽出せず、本物のジャケ写をぼかして敷く。）
 *
 * Grayscale or missing artwork gives null, and the caller falls back to the
 * fixed ダーク palette.
 */
object AlbumColors {

    /** v3.1-beta4: 明るいジャケ写カラーの面に乗せる濃い文字。 */
    private const val ON_SURFACE_LIGHT = 0xFF201D24.toInt()

    private var cachedSource: Bitmap? = null
    private var cachedPalette: M3Style.Palette? = null


    /**
     * v3.1-beta3: 新スタイル用の「鮮やかな色」。
     *
     * これまでの [palette] は白文字が乗る「深い面」（v=0.20）を作るためのもの
     * だったので、背景にそのまま使うと暗い紺色になってジャケ写の色が消えていた。
     * ここでは **ジャケ写のいちばん鮮やかな色** をそのまま明るく起こし、
     * 2色グラデ・カード・レコードのスリーブに使える4色にする。
     *
     *  - [primary]   いちばん票の多い鮮やかな色（明るく・彩度高め）
     *  - [secondary] 別の色相の2色目（無ければ色相を150°回した相方）
     *  - [deep]      primary の濃い版（カプセル・濃い面）
     *  - [pale]      primary を白に寄せた淡い版（カード・スリーブ）
     */
    class Vivid(
        val primary: Int,
        val secondary: Int,
        val deep: Int,
        val pale: Int
    )

    // v3.2-bate3: 本番の更新（ワーカー）とプレビュー（別スレッド）が同じ
    // キャッシュを触るため、抽出結果が混ざらないようロックする。
    @Synchronized
    fun vivid(art: Bitmap?): Vivid? {
        if (art == null) return null
        if (cachedVividFor === art) return cachedVivid
        val value = vividOf(art)
        cachedVividFor = art
        cachedVivid = value
        return value
    }

    private var cachedVividFor: Bitmap? = null
    private var cachedVivid: Vivid? = null

    private fun vividOf(art: Bitmap): Vivid? {
        if (art.width <= 0 || art.height <= 0) return null
        val small = if (art.width > 32 || art.height > 32) {
            Bitmap.createScaledBitmap(art, 32, 32, false)
        } else {
            art
        }
        val buckets = FloatArray(36)
        val hueSums = FloatArray(36)
        val satSums = FloatArray(36)
        var total = 0f
        val hsv = FloatArray(3)
        val pixels = IntArray(small.width * small.height)
        small.getPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
        for (pixel in pixels) {
            if (Color.alpha(pixel) < 40) continue
            Color.colorToHSV(pixel, hsv)
            if (hsv[1] < 0.14f || hsv[2] < 0.06f) continue
            val weight = hsv[1] * hsv[1] * (0.20f + 0.80f * hsv[2])
            val bucket = ((hsv[0] / 10f).toInt()).coerceIn(0, 35)
            buckets[bucket] += weight
            hueSums[bucket] += hsv[0] * weight
            satSums[bucket] += hsv[1] * weight
            total += weight
        }
        if (small !== art) small.recycle()
        if (total <= 0.0001f) return null

        var best = 0
        for (i in buckets.indices) if (buckets[i] > buckets[best]) best = i
        val primaryHue = (hueSums[best] / buckets[best] + 5f) % 360f
        val primarySat = (satSums[best] / buckets[best]).coerceIn(0.30f, 1f)

        // 2色目: primary から「ちゃんと違って見える」色相（80°以上）でいちばん票の
        // あるもの。参考画像のようなマゼンタ×ティールのコントラストを出すため、
        // 40°では近すぎる（橙とピンクが同じに見える）ので80°にした。
        fun pickSecond(minDistance: Float): Int {
            var found = -1
            var weight = 0f
            for (i in buckets.indices) {
                val hue = (i * 10f + 5f)
                if (hueDistance(hue, primaryHue) < minDistance) continue
                if (buckets[i] > weight) {
                    weight = buckets[i]
                    found = i
                }
            }
            return if (found >= 0 && weight / total > 0.04f) found else -1
        }
        var second = pickSecond(80f)
        if (second < 0) second = pickSecond(45f)
        var secondWeight = if (second >= 0) buckets[second] else 0f
        val secondaryHue = if (second >= 0 && secondWeight / total > 0.06f) {
            (hueSums[second] / buckets[second] + 5f) % 360f
        } else {
            (primaryHue + 150f) % 360f
        }
        val secondarySat = if (second >= 0 && buckets[second] > 0f) {
            (satSums[second] / buckets[second]).coerceIn(0.30f, 1f)
        } else {
            primarySat
        }

        // 「ジャケ写の色」として認識できる明るさまで持ち上げる（v=0.20 にしない）。
        val primary = hsv(primaryHue, (primarySat * 1.05f).coerceIn(0.52f, 0.95f), 0.84f)
        val secondary = hsv(secondaryHue, (secondarySat * 0.95f).coerceIn(0.46f, 0.90f), 0.74f)
        val deep = hsv(primaryHue, (primarySat * 1.05f).coerceIn(0.60f, 0.98f), 0.30f)
        val pale = M3Style.mix(primary, 0xFFFFFFFF.toInt(), 0.84f)
        return Vivid(primary, secondary, deep, pale)
    }

    private fun hueDistance(a: Float, b: Float): Float {
        val d = Math.abs(a - b) % 360f
        return if (d > 180f) 360f - d else d
    }

    @Synchronized
    fun palette(art: Bitmap?): M3Style.Palette? {
        if (art == null) return null
        if (cachedSource === art) return cachedPalette
        val hue = dominantHue(art)
        val palette = hue?.let {
            // v3.1-beta4: 「標準が暗いこげ茶に見える」との声を受けて、ジャケ写
            // カラーの面を明るく振り直した。
            //
            // v2.1 までは白文字が乗る前提で surface を v=0.20 の深い色にしていたが、
            // 実機ではジャケ写の色が黒ずんで見え、標準のカードが暗いこげ茶に
            // 落ちていた。いまは「ジャケ写の色を明るく・淡くしたカード」を面にし、
            // 文字は濃いインクにする（surface 約 0.9 / 文字 #201D24 で約 12:1）。
            val surface = hsv(it, 0.46f, 0.94f)
            val alt = hsv((it + 18f) % 360f, 0.50f, 0.86f)
            val accent = hsv(it, 0.80f, 0.62f)
            val onAccent = if (luminance(accent) > 0.40f) 0xFF1C1B1F.toInt() else Color.WHITE
            M3Style.Palette(surface, ON_SURFACE_LIGHT, accent, onAccent, alt)
        }
        cachedSource = art
        cachedPalette = palette
        return palette
    }

    /**
     * v3.2.1: One UI 2×2 の下部グラデーション「ジャケット」用の色。
     *
     * ジャケ写のいちばん鮮やかな色の色相を借りて、輝度を 0.05〜0.18 に
     * 収めた濃いトーンにする。暗すぎず（真っ黒に見えない）、明るすぎない
     * （白文字が読める）色。ジャケ写が無い・色が取れないときは濃いグレー。
     */
    @Synchronized
    fun stockTint(art: Bitmap?): Int {
        val vivid = vivid(art) ?: return STOCK_TINT_FALLBACK
        val hsv = FloatArray(3)
        Color.colorToHSV(vivid.primary, hsv)
        val base = Color.HSVToColor(
            floatArrayOf(hsv[0], hsv[1].coerceIn(0.45f, 0.85f), 0.45f)
        )
        return TintInk.tuned(base, 0.05f, 0.18f)
    }

    /** ジャケ写から色が取れないときの、下部グラデーションの色。 */
    private val STOCK_TINT_FALLBACK = 0xFF2A2430.toInt()

    private var averageSource: Bitmap? = null
    private var averageValue: Int? = null

    /**
     * v3.2.1: ジャケ写の代表色（不透明なピクセルの平均）。
     *
     * One UI 2×2 の幕（下部グラデーション）の下に何が敷かれるかを、文字色の
     * コントラスト計算に使う。幕は不透明ではないので、幕の色だけではなく
     * 「幕をジャケ写の上に重ねた結果」で白文字・濃い文字を選ぶ必要がある。
     * ぼかしを敷く場合も平均色はほぼ同じなので、この1色で代表させる。
     *
     * ジャケ写が無い・透明だけのときは null（呼び出し側が固定の下地色を使う）。
     */
    @Synchronized
    fun averageColor(art: Bitmap?): Int? {
        if (art == null || art.width <= 0 || art.height <= 0) return null
        if (averageSource === art) return averageValue
        val small = if (art.width > 16 || art.height > 16) {
            Bitmap.createScaledBitmap(art, 16, 16, false)
        } else {
            art
        }
        val pixels = IntArray(small.width * small.height)
        small.getPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
        if (small !== art) small.recycle()
        var r = 0L
        var g = 0L
        var b = 0L
        var count = 0
        for (pixel in pixels) {
            if (Color.alpha(pixel) < 40) continue
            r += Color.red(pixel)
            g += Color.green(pixel)
            b += Color.blue(pixel)
            count++
        }
        val value = if (count == 0) {
            null
        } else {
            Color.rgb((r / count).toInt(), (g / count).toInt(), (b / count).toInt())
        }
        averageSource = art
        averageValue = value
        return value
    }

    /**
     * v2.0-beta2: One UI はジャケットから2色を作るのをやめた。
     * ジャケ写の色は [WidgetBackground.albumBlur] が本物の写真で出すので、
     * 抽出した色で面を塗るのは Material 3 の「ジャケ写カラー」([palette]) だけ。
     */

    /** Dominant hue in degrees, or null when the cover has no usable colour. */
    @Synchronized
    fun dominantHue(art: Bitmap?): Float? {
        if (art == null || art.width <= 0 || art.height <= 0) return null
        val small = if (art.width > 24 || art.height > 24) {
            Bitmap.createScaledBitmap(art, 24, 24, false)
        } else {
            art
        }

        val buckets = FloatArray(36)   // 10° per bucket
        val hueSums = FloatArray(36)
        var total = 0f
        val hsv = FloatArray(3)
        val pixels = IntArray(small.width * small.height)
        small.getPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
        // v3.2.1（追加レビュー）: 縮小のために作ったビットマップを解放する
        // （曲が変わるたびに 24×24 が残り続けていた）。
        if (small !== art) small.recycle()
        var opaque = 0

        for (pixel in pixels) {
            if (Color.alpha(pixel) < 40) continue
            opaque++
            Color.colorToHSV(pixel, hsv)
            if (hsv[1] < 0.12f) continue          // near-grey, no hue to vote for
            val weight = hsv[1] * hsv[1] * (0.25f + 0.75f * hsv[2])
            val bucket = (hsv[0] / 10f).toInt().coerceIn(0, 35)
            buckets[bucket] += weight
            hueSums[bucket] += hsv[0] * weight
            total += weight
        }

        if (opaque == 0 || total <= 0.0001f) return null

        var best = 0
        for (i in buckets.indices) if (buckets[i] > buckets[best]) best = i
        if (buckets[best] / total < 0.12f) return null   // no clear winner: keep it neutral
        return ((hueSums[best] / buckets[best]) + 5f) % 360f

    }

    fun hsv(hue: Float, saturation: Float, value: Float): Int =
        Color.HSVToColor(floatArrayOf(hue % 360f, saturation.coerceIn(0f, 1f), value.coerceIn(0f, 1f)))

    /** 2色の混ざり具合から、その上に置く文字の色を選ぶ。 */
    fun inkOn(from: Int, to: Int): Int {
        val mixed = M3Style.mix(from, to, 0.5f)
        return if (luminance(mixed) > 0.42f) 0xFF1B1B1F.toInt() else 0xFFFFFFFF.toInt()
    }

    fun luminance(color: Int): Float {
        fun channel(c: Int): Float {
            val v = c / 255f
            return if (v <= 0.03928f) v / 12.92f else Math.pow(((v + 0.055) / 1.055).toDouble(), 2.4).toFloat()
        }
        return 0.2126f * channel(Color.red(color)) +
            0.7152f * channel(Color.green(color)) +
            0.0722f * channel(Color.blue(color))
    }
}
