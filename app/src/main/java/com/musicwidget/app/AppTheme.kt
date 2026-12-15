package com.musicwidget.app

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.WindowCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.google.android.material.tabs.TabLayout

/**
 * v2.0-beta2 アプリテーマ: 設定画面そのものの配色。
 *
 *  - 表示モード: 端末に合わせる / ライト / ダーク（[isNight] が判定。v2.1-beta3.0.1
 *    から AppCompat を使わず、ウィジェット側の [SystemTheme] もここを見る）
 *  - テーマカラー: ダイナミック（壁紙連動） / Apple Music レッド / ブルー /
 *    パープル / グリーン / モノクロ / カスタムRGB
 *
 * Android 12+ の壁紙連動は Material の DynamicColors に任せ、プリセットと
 * カスタムRGBは、選んだ色から M3 の役割（primary / container / surface …）を
 * ここで組み立てて、画面の View に直接塗り直す。こうすると Android 11 以下でも
 * 同じように色が変わり、RGB のどんな色でも扱える。
 */
object AppTheme {

    private const val PREFS = "app_theme"
    private const val KEY_MODE = "mode"
    private const val KEY_COLOR = "color"
    private const val KEY_R = "custom_r"
    private const val KEY_G = "custom_g"
    private const val KEY_B = "custom_b"
    /** v3.3-beta2: テーマカラーを濃くする（初期値 OFF）。 */
    private const val KEY_DEEP = "deep_colors"

    // ------------------------------------------------------------ 表示モード --
    const val MODE_SYSTEM = "system"
    const val MODE_LIGHT = "light"
    const val MODE_DARK = "dark"

    val MODES = listOf(MODE_SYSTEM, MODE_LIGHT, MODE_DARK)

    fun mode(context: Context): String {
        val stored = prefs(context).getString(KEY_MODE, MODE_SYSTEM)
        return if (stored != null && MODES.contains(stored)) stored else MODE_SYSTEM
    }

    fun setMode(context: Context, value: String) {
        if (!MODES.contains(value)) return
        prefs(context).edit().putString(KEY_MODE, value).apply()
    }

    /**
     * v2.1-beta3.0.1: 表示モードは AppCompat を通さず、ここで判定する。
     *
     * 以前は `AppCompatDelegate.setDefaultNightMode` で端末側の設定ごと
     * 差し替えていたが、画面が Compose（ComponentActivity）だけになると
     * その仕組みは効かない。Compose もウィジェットの描画もこの1か所を見る。
     */
    fun isNight(context: Context): Boolean = when (mode(context)) {
        MODE_LIGHT -> false
        MODE_DARK -> true
        else -> (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
    }

    // ---------------------------------------------------------- テーマカラー --
    const val COLOR_DYNAMIC = "dynamic"
    const val COLOR_RED = "red"
    const val COLOR_BLUE = "blue"
    const val COLOR_PURPLE = "purple"
    const val COLOR_GREEN = "green"
    const val COLOR_MONO = "mono"
    const val COLOR_CUSTOM = "custom"

    val COLORS = listOf(
        COLOR_DYNAMIC, COLOR_RED, COLOR_BLUE, COLOR_PURPLE, COLOR_GREEN, COLOR_MONO, COLOR_CUSTOM
    )

    /** Preset seeds: Apple Music の赤, 青, 紫, 緑, モノクロ（ほぼ無彩色）。 */
    private const val SEED_RED = 0xFFFA2D48.toInt()
    private const val SEED_BLUE = 0xFF0A7CFF.toInt()
    private const val SEED_PURPLE = 0xFF7C4DFF.toInt()
    private const val SEED_GREEN = 0xFF12B76A.toInt()

    /**
     * v3.3（指示書 8章）: モノクロの種。
     *
     * 以前は `0xFF3F444B`（青成分が強いグレー、hue ≈ 215°）だったため、
     * 「テーマカラーを濃くする」ON のとき、背景・カード・選択中の行が青色に
     * 寄っていた。完全な無彩色（R == G == B）にする。
     */
    private const val SEED_MONO = 0xFF424242.toInt()

    fun color(context: Context): String {
        val stored = prefs(context).getString(KEY_COLOR, COLOR_DYNAMIC)
        return if (stored != null && COLORS.contains(stored)) stored else COLOR_DYNAMIC
    }

    fun setColor(context: Context, value: String) {
        if (!COLORS.contains(value)) return
        prefs(context).edit().putString(KEY_COLOR, value).apply()
    }

    /**
     * v3.3-beta2: 「テーマカラーを濃くする」スイッチ。
     *
     * ON のときは、種の色から組んだ配色（ダイナミックのときはテーマから読んだ
     * 配色）のコントラストと濃さを上げる（[deepen]）。アプリ全体のアクセント・
     * コンテナ・背景・文字色が、一段濃い組み合わせになる。
     */
    fun isDeep(context: Context): Boolean =
        prefs(context).getBoolean(KEY_DEEP, false)

    fun setDeep(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_DEEP, enabled).apply()
    }

    fun isDynamic(context: Context): Boolean = color(context) == COLOR_DYNAMIC

    /** v3.3: モノクロのテーマか（濃くする・段の色味を無彩色にする判断に使う）。 */
    fun isMono(context: Context): Boolean = color(context) == COLOR_MONO

    /** カスタムRGB（0..255 ずつ）。 */
    fun customRgb(context: Context): IntArray = intArrayOf(
        prefs(context).getInt(KEY_R, 10).coerceIn(0, 255),
        prefs(context).getInt(KEY_G, 124).coerceIn(0, 255),
        prefs(context).getInt(KEY_B, 255).coerceIn(0, 255)
    )

    fun setCustomRgb(context: Context, r: Int, g: Int, b: Int) {
        prefs(context).edit()
            .putInt(KEY_R, r.coerceIn(0, 255))
            .putInt(KEY_G, g.coerceIn(0, 255))
            .putInt(KEY_B, b.coerceIn(0, 255))
            .apply()
    }

    /**
     * v3.2-bate9: 完全初期化用。表示モード（端末に合わせる）とテーマカラー
     * （ダイナミック）を初期値へ戻す。カスタムRGBの保存値も消す。
     */
    fun reset(context: Context) {
        prefs(context).edit().clear().apply()
    }

    /** The colour every role is derived from; null for ダイナミック. */
    fun seed(context: Context): Int? = when (color(context)) {
        COLOR_RED -> SEED_RED
        COLOR_BLUE -> SEED_BLUE
        COLOR_PURPLE -> SEED_PURPLE
        COLOR_GREEN -> SEED_GREEN
        COLOR_MONO -> SEED_MONO
        COLOR_CUSTOM -> {
            val rgb = customRgb(context)
            Color.rgb(rgb[0], rgb[1], rgb[2])
        }

        else -> null
    }

    // --------------------------------------------------------------- 配色 --

    /** The M3 colour roles the settings screen paints with. */
    data class Scheme(
        val primary: Int,
        val onPrimary: Int,
        val primaryContainer: Int,
        val onPrimaryContainer: Int,
        val secondaryContainer: Int,
        val onSecondaryContainer: Int,
        val surface: Int,
        val surfaceContainer: Int,
        val surfaceContainerHigh: Int,
        val surfaceVariant: Int,
        val onSurface: Int,
        val onSurfaceVariant: Int,
        val outline: Int,
        val outlineVariant: Int
    ) {
        /**
         * v3.3（指示書 8章）: すべての役割色を「同じ明るさのグレー」にする。
         *
         * モノクロのテーマで、種や段の計算に残ったわずかな色味（青み）を
         * 完全に消すための最後の砕き。色の輝度をそのままグレー（R == G == B）に
         * するので、明暗の段はそのままで色味だけが消える。
         */
        fun grayed(): Scheme = Scheme(
            primary = AppTheme.gray(primary),
            onPrimary = AppTheme.gray(onPrimary),
            primaryContainer = AppTheme.gray(primaryContainer),
            onPrimaryContainer = AppTheme.gray(onPrimaryContainer),
            secondaryContainer = AppTheme.gray(secondaryContainer),
            onSecondaryContainer = AppTheme.gray(onSecondaryContainer),
            surface = AppTheme.gray(surface),
            surfaceContainer = AppTheme.gray(surfaceContainer),
            surfaceContainerHigh = AppTheme.gray(surfaceContainerHigh),
            surfaceVariant = AppTheme.gray(surfaceVariant),
            onSurface = AppTheme.gray(onSurface),
            onSurfaceVariant = AppTheme.gray(onSurfaceVariant),
            outline = AppTheme.gray(outline),
            outlineVariant = AppTheme.gray(outlineVariant)
        )
    }

    /** いまの設定から配色を組む。ダイナミックならテーマの色をそのまま返す。 */
    fun scheme(context: Context, dark: Boolean = isNight(context)): Scheme {
        // v3.3（指示書 8章）: モノクロは、種から作る配色も「濃くする」も
        // 完全な無彩色（R == G == B）にする。
        val mono = isMono(context)
        val base = seed(context)?.let { fromSeed(it, dark, mono) } ?: fromTheme(context, dark)
        return if (isDeep(context)) deepen(base, dark, mono) else base
    }

    /**
     * v3.3-beta2: 配色を「濃く」する。
     *
     * 種の色相はそのままに、主要な役割の明度・彩度だけを動かす。
     *  - アクセント（primary）はより深く（ダークはより明るく寄せる）、
     *  - コンテナはより濁りを強く、背景はより暗く（ライト）/ より暗く沈める
     *  - 本文の文字色とのコントラストは広げる。
     */
    fun deepen(base: Scheme, dark: Boolean, mono: Boolean = false): Scheme {
        /**
         * 色相はそのまま、彩度と明るさ（HSV の V）だけを動かす。
         *
         * 以前は「HSV の彩度」を「HSL の彩度」として渡していたため、淡い色の
         * わずかな色味まで落ちて灰色に見えていた。ここでは HSV のまま扱う。
         * v3.3（指示書 8章）: モノクロのときは彩度を 0 にする（青みを足さない）。
         */
        fun tone(color: Int, value: Float, satBoost: Float): Int {
            val hsv = FloatArray(3)
            Color.colorToHSV(color, hsv)
            hsv[1] = if (mono) 0f else (hsv[1] * satBoost).coerceIn(0f, 1f)
            hsv[2] = value.coerceIn(0f, 1f)
            return Color.HSVToColor(hsv)
        }
        return (if (!dark) {
            /**
             * v3.3-beta6: ライトモードの「濃く」を作り直した。
             *
             * 以前は背景 0.92 に対してカード 0.98・行 0.82・選択中 0.80 と、
             * 段の向きが揃っていなかった（カードだけが背景より明るく、行は
             * 背景とほぼ同じ）。さらに Compose 側は [surfaceLevels] が背景から
             * 段を作り直していたため、濃くすると行と背景の明度差がほぼ消え、
             * カードと選択肢の行が見えなくなっていた（「見づらい」の原因）。
             *
             * いまは下から順に「背景 → カード → 行 → 選択中」と明度・彩度が
             * はっきり分かれる値にし、[surfaceLevels] もこの値を使う。
             */
            val primary = tone(base.primary, 0.60f, 1.35f)
            /**
             * v3.3-beta6: 背景・カード・行は、**テーマ色の色相** で薄く染める。
             *
             * 以前は元の色の彩度を掛けるだけだったので、ほぼ無彩色の Surface は
             * 彩度を上げても灰色のままで、濃くすると画面全体が灰色の泥に見えていた。
             * いまは primary の色相を使い、濃さに応じた薄い色味を足す
             * （モノクロのテーマでは primary の彩度が低いので、ほぼ無彩色のまま）。
             * 段の表は [surfaceLevels]（Compose）と共通の [deepLightLevels] に置く。
             */
            val levels = deepLightLevels(primary, mono)
            val primaryHsv = FloatArray(3)
            Color.colorToHSV(primary, primaryHsv)
            val hue = primaryHsv[0]
            val chroma = primaryHsv[1]
            /**
             * v3.3-beta6: 選択中（primaryContainer）は、行と**色味**ではっきり
             * 分かれるようにする。以前は淡い容器（明度 0.90・彩度ほぼそのまま）を
             * 明度だけで調整していたため、行とほぼ同じ灰色の帯に見えていた。
             * テーマ色の色相を活かして、彩度を上げ・明度を少し下げる。
             */
            /**
             * v3.3-beta7: 選択中の行（選択肢の [SegmentGroup] や形のグリッド）は
             * `secondaryContainer` / `onSecondaryContainer` を使う。
             *
             * 以前は明度 0.91（淡い色）で、非選択行の `surfaceContainerHighest`
             * （明度 0.820）より **明るく薄い** ため、濃くすると選択中が背景に
             * 埋もれて見えなくなっていた（本人の指摘）。
             * 選択中はいちばん下の段より暗く、彩度を上げたテーマ色にする
             * （モノクロのテーマでは primary の彩度が低いので、灰色のまま段だけで
             * 区別できる）。文字は同じ色相の濃い色で、
             * `ColorMath.contrastRatio` が 4.5:1 以上になる値にしてある
             * （`WidgetV33B7UiTest` でテーマ色ごとに確かめる）。
             */
            fun accent(sat: Float, lightness: Float): Int =
                if (mono) hsl(0f, 0f, lightness)
                else hsl(hue, (chroma * sat).coerceIn(0f, 0.60f), lightness)
            Scheme(
                primary = primary,
                onPrimary = inkFor(primary),
                primaryContainer = accent(0.48f, 0.90f),
                onPrimaryContainer = accent(0.62f, 0.18f),
                secondaryContainer = accent(0.90f, 0.73f),
                onSecondaryContainer = accent(1.00f, 0.12f),
                surface = deepLightSurface(primary, mono),
                surfaceContainer = levels[2],
                surfaceContainerHigh = levels[3],
                surfaceVariant = deepLightVariant(primary, mono),
                onSurface = tone(base.onSurface, 0.05f, 1.0f),
                onSurfaceVariant = tone(base.onSurfaceVariant, 0.28f, 1.20f),
                outline = tone(base.outline, 0.48f, 1.20f),
                outlineVariant = tone(base.outlineVariant, 0.72f, 1.40f)
            )
        } else {
            val primary = tone(base.primary, 0.95f, 1.1f)
            Scheme(
                primary = primary,
                onPrimary = tone(base.onPrimary, 0.12f, 1.0f),
                // v3.3-beta6: ダークの段も [surfaceLevels] の値にそろえる
                // （カード・行・選択中の位置が View 側と Compose 側でずれない）。
                primaryContainer = tone(base.primaryContainer, 0.32f, 1.3f),
                onPrimaryContainer = tone(base.onPrimaryContainer, 0.92f, 1.0f),
                // v3.3-beta7: 選択中の行（SegmentGroup）が、非選択の行
                // （surfaceContainerHighest 0.215）と同じ明るさで色味だけの差に
                // なっていた。少し明るくして、テーマ色の帯として分かるようにする。
                secondaryContainer = tone(base.secondaryContainer, 0.34f, 1.3f),
                onSecondaryContainer = tone(base.onSecondaryContainer, 0.90f, 1.0f),
                surface = tone(base.surface, 0.055f, 1.6f),
                surfaceContainer = tone(base.surfaceContainer, 0.115f, 1.6f),
                surfaceContainerHigh = tone(base.surfaceContainerHigh, 0.17f, 1.6f),
                surfaceVariant = tone(base.surfaceVariant, 0.26f, 1.3f),
                onSurface = tone(base.onSurface, 0.94f, 1.0f),
                onSurfaceVariant = tone(base.onSurfaceVariant, 0.74f, 1.0f),
                outline = tone(base.outline, 0.58f, 1.0f),
                outlineVariant = tone(base.outlineVariant, 0.32f, 1.2f)
            )
        }).let { if (mono) it.grayed() else it }
    }

    /**
     * v3.3-beta6: ライトモードの「濃く」の Surface の5段（暗い順）。
     *
     * 背景（0.905）よりカード（0.945）が明るく、行（0.875）は背景・カードより
     * はっきり沈み、選択中（primaryContainer 0.86・彩度を上げた色）は明度と
     * 色味の両方で分かる（M3 の Surface の段と同じ向き）。
     * [deepen] と [surfaceLevels] が同じ [deepLightLevels] を使うので、View
     * （テーマの skin）と Compose のカード・行で段の位置・色味がずれない。
     */
    private val LIGHT_DEEP_LEVELS = floatArrayOf(0.985f, 0.965f, 0.945f, 0.875f, 0.820f)

    /** 段ごとの色味の増減（primary の色相に足す彩度）。 */
    private val LIGHT_DEEP_TINTS = floatArrayOf(0.00f, 0.01f, -0.04f, 0.03f, 0.06f)

    /** 濃くしたときに primary の彩度から作る、Surface の色味の上限。 */
    private const val DEEP_TINT_FACTOR = 0.32f
    private const val DEEP_TINT_MAX = 0.16f

    /** primary の色相に合わせた、Surface 用の薄い色味。 */
    private fun deepTint(primary: Int, mono: Boolean = false): Pair<Float, Float> {
        if (mono) return 0f to 0f
        val hsv = FloatArray(3)
        Color.colorToHSV(primary, hsv)
        // 無彩色（モノクロの濃くした primary）なら色味を足さない。
        if (hsv[1] <= 0.005f) return 0f to 0f
        return hsv[0] to (hsv[1] * DEEP_TINT_FACTOR).coerceIn(0f, DEEP_TINT_MAX)
    }

    /** v3.3-beta6: ライトの「濃く」の背景・カード・行（Lowest〜Highest の5段）。 */
    fun deepLightLevels(primary: Int, mono: Boolean = false): IntArray {
        val (hue, tint) = deepTint(primary, mono)
        return IntArray(5) {
            val t = if (tint <= 0f) 0f else (tint + LIGHT_DEEP_TINTS[it]).coerceIn(0f, 0.24f)
            hsl(hue, t, LIGHT_DEEP_LEVELS[it])
        }
    }

    /** v3.3-beta6: ライトの「濃く」の背景（カードより暗く、行より明るい）。 */
    fun deepLightSurface(primary: Int, mono: Boolean = false): Int {
        val (hue, tint) = deepTint(primary, mono)
        return hsl(hue, tint, DEEP_LIGHT_SURFACE)
    }

    /** v3.3-beta6: ライトの「濃く」の surfaceVariant（スイッチの溝など）。 */
    fun deepLightVariant(primary: Int, mono: Boolean = false): Int {
        val (hue, tint) = deepTint(primary, mono)
        val t = if (tint <= 0f) 0f else (tint + 0.06f).coerceIn(0f, 0.24f)
        return hsl(hue, t, 0.855f)
    }

    /**
     * v3.3-beta6: ライトの「濃く」の背景（surface）の明度。
     *
     * カード（[LIGHT_DEEP_LEVELS] の 0.940）より暗く、行（0.875）より明るい。
     * この3つが揃って初めて「背景 → カード → 行」の段が見える。
     */
    private const val DEEP_LIGHT_SURFACE = 0.905f


    /**
     * 種の色から役割を組む。彩度はそのまま活かし、明度だけ M3 のトーンに寄せる
     * （primary はライト 48% / ダーク 76%）。無彩色の種ならモノクロになる。
     */
    fun fromSeed(seed: Int, dark: Boolean, mono: Boolean = false): Scheme {
        val hsv = FloatArray(3)
        Color.colorToHSV(seed, hsv)
        val h = hsv[0]
        val s = hsv[1]

        val scheme = if (!dark) {
            val primary = hsl(h, (s * 0.95f).coerceAtLeast(if (s < 0.06f) 0f else 0.42f), 0.48f)
            val primaryContainer = hsl(h, (s * 0.55f).coerceIn(0f, 0.55f), 0.91f)
            val secondaryContainer = hsl(h, (s * 0.28f).coerceIn(0f, 0.32f), 0.93f)
            Scheme(
                primary = primary,
                onPrimary = inkFor(primary),
                primaryContainer = primaryContainer,
                onPrimaryContainer = hsl(h, (s * 0.70f).coerceIn(0f, 0.75f), 0.22f),
                secondaryContainer = secondaryContainer,
                onSecondaryContainer = hsl(h, (s * 0.40f).coerceIn(0f, 0.45f), 0.24f),
                surface = hsl(h, (s * 0.07f).coerceIn(0f, 0.10f), 0.965f),
                surfaceContainer = hsl(h, (s * 0.05f).coerceIn(0f, 0.08f), 0.995f),
                surfaceContainerHigh = hsl(h, (s * 0.05f).coerceIn(0f, 0.08f), 0.94f),
                surfaceVariant = hsl(h, (s * 0.06f).coerceIn(0f, 0.09f), 0.90f),
                onSurface = hsl(h, 0.10f, 0.09f),
                onSurfaceVariant = hsl(h, (s * 0.10f).coerceIn(0f, 0.10f) + 0.02f, 0.42f),
                outline = hsl(h, 0.05f, 0.58f),
                outlineVariant = hsl(h, 0.05f, 0.87f)
            )
        } else {
            val primary = hsl(h, (s * 0.90f).coerceAtLeast(if (s < 0.06f) 0f else 0.40f), 0.76f)
            Scheme(
                primary = primary,
                onPrimary = hsl(h, (s * 0.70f).coerceIn(0f, 0.70f), 0.16f),
                primaryContainer = hsl(h, (s * 0.60f).coerceIn(0f, 0.60f), 0.30f),
                onPrimaryContainer = hsl(h, (s * 0.40f).coerceIn(0f, 0.45f), 0.92f),
                secondaryContainer = hsl(h, (s * 0.22f).coerceIn(0f, 0.28f), 0.27f),
                onSecondaryContainer = hsl(h, (s * 0.35f).coerceIn(0f, 0.40f), 0.90f),
                surface = hsl(h, (s * 0.10f).coerceIn(0f, 0.12f), 0.075f),
                surfaceContainer = hsl(h, (s * 0.08f).coerceIn(0f, 0.10f), 0.115f),
                surfaceContainerHigh = hsl(h, (s * 0.08f).coerceIn(0f, 0.10f), 0.17f),
                surfaceVariant = hsl(h, (s * 0.07f).coerceIn(0f, 0.09f), 0.24f),
                onSurface = hsl(h, 0.05f, 0.93f),
                onSurfaceVariant = hsl(h, 0.05f, 0.74f),
                outline = hsl(h, 0.05f, 0.55f),
                outlineVariant = hsl(h, 0.06f, 0.30f)
            )
        }
        // v3.3（指示書 8章）: モノクロは、役割ごとに残る色味（onSurface の
        // 0.10、surface の 0.07 など）も消して、純粋なグレーの濃淡にする。
        return if (mono) scheme.grayed() else scheme
    }

    /** テーマ（DynamicColors 適用後）の色を、そのまま役割として読む。 */
    fun fromTheme(context: Context, dark: Boolean): Scheme {
        fun attr(id: Int, fallback: Int): Int {
            val ta = context.obtainStyledAttributes(intArrayOf(id))
            return try {
                ta.getColor(0, fallback)
            } finally {
                ta.recycle()
            }
        }
        val onSurface = attr(com.google.android.material.R.attr.colorOnSurface, if (dark) 0xFFE6E1E5.toInt() else 0xFF1C1B1F.toInt())
        return Scheme(
            primary = attr(com.google.android.material.R.attr.colorPrimary, 0xFF0A7CFF.toInt()),
            onPrimary = attr(com.google.android.material.R.attr.colorOnPrimary, 0xFFFFFFFF.toInt()),
            primaryContainer = attr(com.google.android.material.R.attr.colorPrimaryContainer, 0xFFD7E8FF.toInt()),
            onPrimaryContainer = attr(com.google.android.material.R.attr.colorOnPrimaryContainer, 0xFF00284F.toInt()),
            secondaryContainer = attr(com.google.android.material.R.attr.colorSecondaryContainer, 0xFFE8DEF8.toInt()),
            onSecondaryContainer = attr(com.google.android.material.R.attr.colorOnSecondaryContainer, 0xFF1D192B.toInt()),
            surface = attr(com.google.android.material.R.attr.colorSurface, if (dark) 0xFF121316.toInt() else 0xFFF2F3F5.toInt()),
            surfaceContainer = attr(com.google.android.material.R.attr.colorSurfaceContainerLow, if (dark) 0xFF1B1C20.toInt() else 0xFFFFFFFF.toInt()),
            surfaceContainerHigh = attr(com.google.android.material.R.attr.colorSurfaceContainerHigh, if (dark) 0xFF2A2B31.toInt() else 0xFFE6E7EA.toInt()),
            surfaceVariant = attr(com.google.android.material.R.attr.colorSurfaceVariant, if (dark) 0xFF43464E.toInt() else 0xFFE0E3E8.toInt()),
            onSurface = onSurface,
            onSurfaceVariant = attr(com.google.android.material.R.attr.colorOnSurfaceVariant, if (dark) 0xFFC4C7CF.toInt() else 0xFF6C737C.toInt()),
            outline = attr(com.google.android.material.R.attr.colorOutline, 0xFF8E9099.toInt()),
            outlineVariant = attr(com.google.android.material.R.attr.colorOutlineVariant, if (dark) 0xFF3A3D44.toInt() else 0xFFE0E3E8.toInt())
        )
    }

    /**
     * 画面に塗る。`previous` は前回塗った配色（初回はテーマの色）。
     * 塗ったあとの配色を返すので、次に呼ぶときはそれを渡す。
     */
    fun applyTo(activity: Activity, previous: Scheme? = null): Scheme {
        val dark = isNight(activity)
        val next = scheme(activity, dark)
        val old = previous ?: fromTheme(activity, dark)
        // v3.3-beta2: 濃くするスイッチが入っていると、以前の配色から全役割が
        // 変わるので、テーマ色との一致で塗り直すだけでは追いつかない。
        // 画面は Compose が主なので、ここはウィンドウの色だけを合わせる。
        if (old == next) return next

        skin(activity.window.decorView, old, next)
        activity.window?.let { window ->
            window.statusBarColor = next.surface
            window.navigationBarColor = next.surface
            window.setBackgroundDrawable(ColorDrawable(next.surface))
            WindowCompat.getInsetsController(window, window.decorView)
                .isAppearanceLightStatusBars = !dark
            WindowCompat.getInsetsController(window, window.decorView)
                .isAppearanceLightNavigationBars = !dark
        }
        return next
    }

    /** View の木をたどって、テーマ色に一致する色だけを新しい役割色に差し替える。 */
    private fun skin(view: View, old: Scheme, next: Scheme) {
        if (view is TextView) {
            val current = view.currentTextColor
            val mapped = when (current) {
                old.onSurface -> next.onSurface
                old.onSurfaceVariant -> next.onSurfaceVariant
                old.primary -> next.primary
                old.onPrimary -> next.onPrimary
                old.onPrimaryContainer -> next.onPrimaryContainer
                old.onSecondaryContainer -> next.onSecondaryContainer
                else -> null
            }
            if (mapped != null) view.setTextColor(mapped)
        }

        when (view) {
            is MaterialButton -> {
                view.backgroundTintList?.defaultColor?.let { tint ->
                    when (tint) {
                        old.primary -> view.backgroundTintList = ColorStateList.valueOf(next.primary)
                        old.primaryContainer ->
                            view.backgroundTintList = ColorStateList.valueOf(next.primaryContainer)
                        old.secondaryContainer ->
                            view.backgroundTintList = ColorStateList.valueOf(next.secondaryContainer)
                    }
                }
                view.strokeColor?.defaultColor?.let { stroke ->
                    if (stroke == old.outline || stroke == old.primary) {
                        view.strokeColor = ColorStateList.valueOf(next.outline)
                    }
                }
            }

            is MaterialSwitch -> {
                view.thumbTintList = ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(next.onPrimary, next.outline)
                )
                view.trackTintList = ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(next.primary, next.surfaceVariant)
                )
            }

            is Slider -> {
                view.thumbTintList = ColorStateList.valueOf(next.primary)
                view.trackActiveTintList = ColorStateList.valueOf(next.primary)
                view.trackInactiveTintList = ColorStateList.valueOf(next.surfaceVariant)
                view.haloTintList = ColorStateList.valueOf(withAlpha(next.primary, 0x26))
            }

            is TabLayout -> {
                view.setSelectedTabIndicatorColor(next.primary)
                view.setTabTextColors(next.onSurfaceVariant, next.primary)
                view.setTabRippleColor(ColorStateList.valueOf(withAlpha(next.primaryContainer, 0x66)))
                view.setBackgroundColor(next.surface)
            }
        }

        if (view is MaterialCardView) {
            val card = view.cardBackgroundColor.defaultColor
            when (card) {
                old.surfaceContainer -> view.setCardBackgroundColor(next.surfaceContainer)
                old.surfaceContainerHigh -> view.setCardBackgroundColor(next.surfaceContainerHigh)
                old.surface -> view.setCardBackgroundColor(next.surface)
            }
            // MaterialCardView.getStrokeColor() は int（ColorStateList ではない）。
            val stroke = view.strokeColor
            if (stroke == old.outlineVariant) view.strokeColor = next.outlineVariant
        }

        val background = view.background
        if (background is ColorDrawable) {
            when (background.color) {
                old.surface -> view.setBackgroundColor(next.surface)
                old.surfaceContainer -> view.setBackgroundColor(next.surfaceContainer)
            }
        } else if (background is GradientDrawable) {
            // badge_bg / value_pill のような「テーマ色の塗り」の形。
            when (background.color?.defaultColor) {
                old.primaryContainer ->
                    view.backgroundTintList = ColorStateList.valueOf(next.primaryContainer)
                old.secondaryContainer ->
                    view.backgroundTintList = ColorStateList.valueOf(next.secondaryContainer)
            }
        }

        if (view is ViewGroup) {
            for (i in 0 until view.childCount) skin(view.getChildAt(i), old, next)
        }
    }

    // ------------------------------------------------------------- helpers --

    /** White or near-black, whichever reads better on [color]. */
    internal fun inkFor(color: Int): Int =
        if (luminance(color) > 0.34f) 0xFF12141A.toInt() else Color.WHITE

    // ---------------------------------------- v3.3-beta3: M3 の色の役割 --//

    /**
     * v3.3-beta3: カスタムテーマでも secondary が標準テーマのままでいたため、
     * 一部のコンポーネントだけ色が合わなかった。primary の色相を活かして
     * 控えめな secondary（彩度を落とし、明度を寄せた色）を作る。
     */
    fun secondaryOf(scheme: Scheme, dark: Boolean): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(scheme.primary, hsv)
        val sat = (hsv[1] * 0.45f).coerceIn(0f, 0.45f)
        val value = if (dark) (hsv[2] * 0.92f).coerceIn(0.62f, 0.92f)
        else (hsv[2] * 0.78f).coerceIn(0.30f, 0.50f)
        return hsl(hsv[0], sat, value)
    }

    /**
     * v3.3-beta3: tertiary は primary から色相を 60° ずらした第三の色。
     * ダイナミックのときは使わない（標準の dynamic を維持する）。
     */
    fun tertiaryOf(scheme: Scheme, dark: Boolean): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(scheme.primary, hsv)
        val sat = (hsv[1] * 0.60f).coerceIn(0f, 0.60f)
        val value = if (dark) 0.80f else 0.42f
        return hsl(hsv[0] + 60f, sat, value)
    }

    /**
     * v3.3-beta3: surfaceContainerLowest〜Highest の階層。
     *
     * これまでは Lowest〜Container がすべて同じ値で、カスタムテーマのときに
     * カードの段差が見えなかった。surface を基準に、ダークは上へ、ライトは
     * 下へ少しずつ明度をずらして 5 段を作る（文字色とのコントラストは
     * onSurface のまま維持できる幅に収める）。
     */
    fun surfaceLevels(
        scheme: Scheme,
        dark: Boolean,
        deep: Boolean = false,
        mono: Boolean = false
    ): IntArray {
        val hsv = FloatArray(3)
        Color.colorToHSV(scheme.surface, hsv)
        val h = hsv[0]
        val s = hsv[1]
        return if (dark) {
            intArrayOf(
                hsl(h, s, 0.055f),
                hsl(h, s, 0.085f),
                hsl(h, s, 0.115f),
                hsl(h, s, 0.165f),
                hsl(h, s, 0.215f)
            )
        } else if (deep) {
            // v3.3-beta6: 「濃くする」ON のライトは、[deepen] が決めた段を
            // そのまま使う（背景の色から作り直すと、行と背景の差も色味も
            // 消えていた）。色味は primary の色相から作る。
            // v3.3: モノクロ（または無彩色に濃くした primary）ならグレーの段。
            deepLightLevels(scheme.primary, mono)
        } else {
            intArrayOf(
                hsl(h, s, 1.0f),
                hsl(h, s, 0.985f),
                hsl(h, s, 0.965f),
                hsl(h, s, 0.935f),
                hsl(h, s, 0.905f)
            )
        }
    }

    fun luminance(color: Int): Float {
        fun channel(c: Int): Float {
            val v = c / 255f
            return if (v <= 0.03928f) v / 12.92f
            else Math.pow(((v + 0.055) / 1.055).toDouble(), 2.4).toFloat()
        }
        return 0.2126f * channel(Color.red(color)) +
            0.7152f * channel(Color.green(color)) +
            0.0722f * channel(Color.blue(color))
    }

    fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or ((alpha.coerceIn(0, 255)) shl 24)

    /**
     * v3.3（指示書 8章）: 色を、同じ明るさのグレー（R == G == B）にする。
     *
     * [luminance] はリニア値なので、sRGB へ戻してから丸める（明るさを保ったまま
     * 色味だけを消す）。モノクロのテーマで青みが残らないことを保証する。
     */
    internal fun gray(color: Int): Int {
        val y = luminance(color).coerceIn(0f, 1f)
        val linear = if (y <= 0.0031308f) y * 12.92f
        else (1.055f * Math.pow(y.toDouble(), 1.0 / 2.4) - 0.055).toFloat()
        val c = (linear * 255f).toInt().coerceIn(0, 255)
        return Color.rgb(c, c, c)
    }

    /** HSL → ARGB。M3 のトーンを明度で近似するための小さな変換。 */
    /** v3.3-beta3: 色の色相（0..360）。ComposeTheme の tertiaryContainer 用。 */
    fun hueOf(color: Int): Float {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        return hsv[0]
    }

    fun hsl(hue: Float, saturation: Float, lightness: Float): Int {
        val h = ((hue % 360f) + 360f) % 360f
        val s = saturation.coerceIn(0f, 1f)
        val l = lightness.coerceIn(0f, 1f)
        val c = (1f - Math.abs(2f * l - 1f)) * s
        val x = c * (1f - Math.abs(((h / 60f) % 2f) - 1f))
        val m = l - c / 2f
        val r: Float
        val g: Float
        val b: Float
        when {
            h < 60f -> { r = c; g = x; b = 0f }
            h < 120f -> { r = x; g = c; b = 0f }
            h < 180f -> { r = 0f; g = c; b = x }
            h < 240f -> { r = 0f; g = x; b = c }
            h < 300f -> { r = x; g = 0f; b = c }
            else -> { r = c; g = 0f; b = x }
        }
        fun ch(value: Float): Int = ((value + m) * 255f).toInt().coerceIn(0, 255)
        return Color.argb(255, ch(r), ch(g), ch(b))
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
