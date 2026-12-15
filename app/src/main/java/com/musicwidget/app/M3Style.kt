package com.musicwidget.app

import android.content.Context
import android.graphics.Bitmap

/**
 * The look the user picked for the Material 3 widget: colours, the container
 * (ウィジェット枠), the album-art shape and the play/pause button frame.
 *
 * v1.4 adds two Material You Expressive ideas:
 *  - ジャケ写カラー: the surface and accent are derived from the current album art
 *    ([AlbumColors]), so every song paints the widget in its own colour.
 *  - スカラップ (scallop): the 12-lobe flower shape of Material 3 Expressive, for
 *    both the jacket and the FAB.
 */
object M3Style {

    // ------------------------------------------------------------- colours --
    /** System palette: Material You on Android 12+, the app's M3 palette below. */
    const val COLOR_DYNAMIC = "dynamic"

    /** Colours extracted from the current album art. */
    const val COLOR_ALBUM = "album"

    /** v2.0-beta3: 端末のダークモードに合わせて M3 のダーク / ライトを選ぶ。 */
    const val COLOR_AUTO = "auto"
    const val COLOR_DARK = "dark"
    const val COLOR_LIGHT = "light"

    val COLORS = listOf(COLOR_DYNAMIC, COLOR_AUTO, COLOR_ALBUM, COLOR_DARK, COLOR_LIGHT)

    // ------------------------------------------------------ container shape --
    const val CONTAINER_CARD = "card"
    const val CONTAINER_PILL = "pill"
    const val CONTAINER_SQUARE = "square"

    /**
     * v3.3-beta1: 枠も [WidgetShapes] のカタログから選べる。旧コンテナ名
     * （card / pill / square）は [containerShape] が近い形へ読み替える。
     */
    val CONTAINERS = listOf(CONTAINER_CARD, CONTAINER_PILL, CONTAINER_SQUARE)

    /** 選択中の枠を、図形カタログの ID に読み替える。 */
    fun containerShape(container: String?): String = when (container) {
        CONTAINER_CARD -> WidgetShapes.ROUND
        CONTAINER_PILL -> WidgetShapes.PILL
        CONTAINER_SQUARE -> WidgetShapes.SQUARE
        else -> WidgetShapes.normalize(container)
    }

    /** 旧コンテナ名か（＝既存の drawable をそのまま使えるか）。 */
    fun isLegacyContainer(container: String?): Boolean =
        container == CONTAINER_CARD || container == CONTAINER_PILL || container == CONTAINER_SQUARE

    // ------------------------------------------------------ album art shape --
    const val ART_CIRCLE = "circle"
    const val ART_SQUIRCLE = "squircle"
    const val ART_SQUARE = "square"
    const val ART_SCALLOP = "scallop"

    /** v3.3-beta1: ジャケットは 35 種類の形から選ぶ。 */
    val ART_SHAPES = WidgetShapes.IDS

    // --------------------------------------------------------- button frame --
    const val BUTTON_CIRCLE = "circle"
    const val BUTTON_ROUND = "round"
    const val BUTTON_SQUARE = "square"
    const val BUTTON_SCALLOP = "scallop"

    /** v3.3-beta1: ボタンの形も 35 種類から選ぶ。 */
    val BUTTON_SHAPES = WidgetShapes.IDS

    /** Corner radius of a rounded-square album art, as a fraction of its size. */
    const val ART_SQUIRCLE_RATIO = 0.2f
    const val ART_SQUARE_RATIO = 0.06f

    /** The colour roles the widget paints with. */
    data class Palette(
        val surface: Int,
        val onSurface: Int,
        val accent: Int,
        val onAccent: Int,
        /** 近い色の2つ目（v2.1-beta3.0.4 でグラデーションを廃止したので、未使用）。 */
        val alt: Int = surface
    )

    /**
     * ダイナミック reads the theme-aware resources (values-v34 / values-night-v34), so
     * it follows the wallpaper palette on Android 14+; Android 12-13 use compatible static fallbacks. ダーク and ライト are
     * fixed M3 baselines and stay the same whatever the system theme is.
     * ジャケ写 derives every role from [art] and falls back to ダーク when there is
     * no artwork (or the cover is basically grayscale).
     */
    fun palette(context: Context, mode: String, art: Bitmap? = null): Palette {
        // v3.3-beta1: 外部設定のカラープリセットを選んでいれば、それを優先する
        // （OFF・期限切れ・不正なら null が返るので、下の標準の色で描く）。
        RemoteConfigApplier.colorPreset(context, WidgetPrefs.remoteColorPreset(context))
            ?.let { return remotePalette(it) }
        return basePalette(context, mode, art)
    }

    /** 外部設定のプリセットから作る色。 */
    private fun remotePalette(preset: RemoteColorPreset): Palette {
        val surface = preset.backgroundColor ?: preset.gradient?.colors?.firstOrNull() ?: 0xFF202124.toInt()
        val accent = preset.accentColor ?: mix(surface, 0xFFFFFFFF.toInt(), 0.35f)
        return Palette(
            surface = surface,
            onSurface = preset.textColor ?: TintInk.ink(surface),
            accent = accent,
            // 記号はアクセントの明るさで白 / 黒を決める（プリセットに指定が無い場合）。
            onAccent = TintInk.ink(accent),
            alt = preset.gradient?.colors?.getOrNull(1) ?: surface
        )
    }

    private fun basePalette(context: Context, mode: String, art: Bitmap?): Palette = when (mode) {
        COLOR_DARK -> darkPalette(context)

        COLOR_LIGHT -> lightPalette(context)

        // v2.0-beta3: 自動は端末のダークモードで M3 のダーク / ライトを選ぶ。
        COLOR_AUTO -> if (SystemTheme.isNight(context)) darkPalette(context) else lightPalette(context)

        COLOR_ALBUM -> AlbumColors.palette(art) ?: darkPalette(context)

        else -> Palette(
            surface = context.getColor(R.color.m3_surface),
            onSurface = context.getColor(R.color.m3_on_surface),
            accent = context.getColor(R.color.m3_accent),
            onAccent = context.getColor(R.color.m3_on_accent),
            alt = mix(
                context.getColor(R.color.m3_surface),
                context.getColor(R.color.m3_accent),
                0.28f
            )
        )
    }

    private fun lightPalette(context: Context) = Palette(
        surface = context.getColor(R.color.m3_light_surface),
        onSurface = context.getColor(R.color.m3_light_on_surface),
        accent = context.getColor(R.color.m3_light_accent),
        onAccent = context.getColor(R.color.m3_light_on_accent),
        alt = mix(
            context.getColor(R.color.m3_light_surface),
            context.getColor(R.color.m3_light_accent),
            0.28f
        )
    )

    private fun darkPalette(context: Context) = Palette(
        surface = context.getColor(R.color.m3_dark_surface),
        onSurface = context.getColor(R.color.m3_dark_on_surface),
        accent = context.getColor(R.color.m3_dark_accent),
        onAccent = context.getColor(R.color.m3_dark_on_accent),
        alt = mix(
            context.getColor(R.color.m3_dark_surface),
            context.getColor(R.color.m3_dark_accent),
            0.34f
        )
    )

    /**
     * Container drawable: a white shape whose corners carry the radius the user
     * picked. The surface colour is applied as a colour filter in
     * [WidgetUpdater], which keeps one drawable per shape instead of one per
     * shape and colour.
     */
    fun containerDrawable(container: String, twoRows: Boolean = false): Int = when (container) {
        CONTAINER_PILL ->
            if (twoRows) R.drawable.widget_bg_m3_pill_2row else R.drawable.widget_bg_m3_pill

        CONTAINER_SQUARE -> R.drawable.widget_bg_m3_square
        else -> R.drawable.widget_bg_m3_card
    }

    /** Placeholder jacket drawn while nothing is playing. */
    fun placeholder(shape: String): Int = when (shape) {
        ART_CIRCLE -> R.drawable.art_placeholder
        ART_SQUARE -> R.drawable.art_placeholder_m3_square
        ART_SCALLOP -> R.drawable.art_placeholder_m3_scallop
        else -> R.drawable.art_placeholder_m3
    }


    /** Blends two ARGB colours; [ratio] is how much of [to] the result carries. */
    fun mix(from: Int, to: Int, ratio: Float): Int {
        val r = ratio.coerceIn(0f, 1f)
        fun channel(shift: Int): Int {
            val a = (from shr shift) and 0xFF
            val b = (to shr shift) and 0xFF
            return (a + (b - a) * r).toInt().coerceIn(0, 255)
        }
        return (channel(24) shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }
}
