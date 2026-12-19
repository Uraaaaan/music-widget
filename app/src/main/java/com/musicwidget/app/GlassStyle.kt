package com.musicwidget.app

import android.content.Context
import android.graphics.Bitmap

/**
 * v1.5 ガラス質感: the colours of the One UI widget's surface.
 *
 * RemoteViews cannot blur the home-screen wallpaper in real time, so instead of
 * 本物のすりガラス the widget builds the look from four things:
 *
 *   - a base tint (黒 / 白) that the transparency slider fades,
 *   - a milky white veil plus a fine frost grain that soften what shows through
 *     ([WidgetBackground.glass]),
 *   - a crisp 1dp フチ線 ([hasRim]) — a white specular gradient, never dark,
 *   - a very faint top-to-bottom sheen drawn on top of it.
 *
 * The text and icon colour ([onBase]) is chosen per base so contrast never
 * depends on whether the extracted jacket colour happens to be bright or dark:
 * 黒 surface is a dark surface with white ink, 白 surface is a dimmed grey-white
 * surface with near-black ink.
 *
 * v2.1-beta3.0.4: 選び方が「質感（ガラス / フラット）」×「色（自動 / 黒 / 白）」の
 * 2段になった。フラットも白 / 黒の両方を持ち、自動なら端末のライト / ダークに
 * 追従する（ライト = 白フラット、ダーク = 黒フラット）。フラットはツヤもフチ線も
 * 描かない、ただの塗り。
 */
object GlassStyle {

    /** 質感: ガラス（ミルク・ツヤ・フチ線あり）。 */
    const val TEXTURE_GLASS = "glass"

    /** 質感: フラット（塗りだけ。ツヤもしみも無し）。 */
    const val TEXTURE_FLAT = "flat"

    val TEXTURES = listOf(TEXTURE_GLASS, TEXTURE_FLAT)

    /** 色: 端末のライト / ダークに追従する。 */
    const val TONE_AUTO = "auto"

    /** 色: 黒（黒ガラス / 黒フラット）。 */
    const val TONE_BLACK = "black"

    /** 色: 白（白ガラス / 白フラット）。 */
    const val TONE_WHITE = "white"

    val TONES = listOf(TONE_AUTO, TONE_BLACK, TONE_WHITE)

    // ---- v2.1-beta3.0.3 以前の「oneui_glass」の値（引き継ぎ用） ----
    const val GLASS_AUTO = "auto"
    const val GLASS_OFF = "off"
    const val GLASS_BLACK = "black"
    const val GLASS_WHITE = "white"

    /** v2.0-beta2 で廃止: ジャケットから抽出した2色でガラスを染める見た目。 */
    const val GLASS_ALBUM_LEGACY = "album"

    private const val BLACK_BASE = 0xFF1C1D22.toInt()
    private const val BLACK_ALT = 0xFF2E3038.toInt()

    /** ジャケ写ぼかしでジャケットが無いときに使う、黒のベース色。 */
    const val FALLBACK_BASE = BLACK_BASE

    /**
     * v2.0: a dimmed, cool-neutral frosted white instead of pure #FFFFFF.
     *
     * Pure white glass looked chalky next to Samsung's 最適化 widget, whose glass
     * is a warm/cool grey-white that lets the wallpaper tint through. #D8DCE2
     * keeps the same near-black ink (#18191C, no drop shadow) fully readable —
     * about 10.5:1 — while sitting much closer to that dimmed look.
     */
    /**
     * v2.1-beta5: 白ガラスを一段落ち着かせた。
     *
     * #D8DCE2 まではサムスン純正（勉強 / 最適化 ピル）の前に置くと、まだ
     * 白浮きして壁紙から浮いて見えていた。少し暗いグレージュ寄りの
     * #C7CCD5 に下げ、ツヤも控えめにして「壁紙に馴染むフロスト」に寄せる。
     * 濃い文字 #18191C とのコントラストは約 10:1 で、読みやすさはそのまま。
     */
    private const val WHITE_BASE = 0xFFC7CCD5.toInt()
    private const val WHITE_ALT = 0xFFD5DAE1.toInt()
    private const val ON_DARK = 0xFFFFFFFF.toInt()
    private const val ON_LIGHT = 0xFF18191C.toInt()

    /**
     * One surface.
     *
     * @param base opaque fill colour (the alpha slider fades it)
     * @param alt second stop (旧グラデーション用。いまは塗りに使わない)
     * @param onBase text and icon colour that stays readable on [base]
     * @param darkSurface true when the base is dark, so the sheen gets a little
     *        extra weight at the bottom edge; the フチ線 is a white specular
     *        stroke on every surface
     * @param glass false for フラット, which paints only the flat fill
     */
    data class Surface(
        val base: Int,
        val alt: Int,
        val onBase: Int,
        val darkSurface: Boolean,
        val glass: Boolean
    )

    fun surface(context: Context, art: Bitmap?): Surface {
        val texture = WidgetPrefs.oneUiTexture(context)
        val dark = resolveTone(context) == TONE_BLACK
        return if (dark) {
            Surface(
                base = BLACK_BASE,
                alt = BLACK_ALT,
                onBase = ON_DARK,
                darkSurface = true,
                glass = texture == TEXTURE_GLASS
            )
        } else {
            Surface(
                base = WHITE_BASE,
                alt = WHITE_ALT,
                onBase = ON_LIGHT,
                darkSurface = false,
                glass = texture == TEXTURE_GLASS
            )
        }
    }

    /**
     * 保存されている「色」を、いま塗るべき黒 / 白に解決する。
     * 「自動」は端末のダークモードで振り分ける。
     */
    fun resolveTone(context: Context): String {
        val tone = WidgetPrefs.oneUiTone(context)
        return if (tone == TONE_AUTO) {
            if (SystemTheme.isNight(context)) TONE_BLACK else TONE_WHITE
        } else {
            tone
        }
    }

    /** いま実際に選ばれている質感（ガラス / フラット）。 */
    fun texture(context: Context): String = WidgetPrefs.oneUiTexture(context)

}
