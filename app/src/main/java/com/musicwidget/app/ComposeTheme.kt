package com.musicwidget.app

import android.app.Activity
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

/**
 * v4.0-beta1.0: ジャケット画像が変わったことを Compose に知らせる合図。
 *
 * [NowPlaying] は通常の変数なので Compose が変化を追えない。ジャケ写が
 * 入れ替わったときにこの [version] を進め、アルバムカラー連動のテーマが
 * 描き直し＆色の補間アニメーションを始められるようにする。
 */
object AlbumThemeSignal {
    var version by mutableIntStateOf(0)
        private set

    fun bump() {
        try {
            version++
        } catch (t: Throwable) {
            // テストなどで Compose の状態が使えない環境でも落とさない。
        }
    }
}

/**
 * v4.0-beta1.0: ジャケット画像からテーマの種色を取る。
 *
 * 鮮やかな色（[AlbumColors.vivid] の primary）が取れなければ紫に戻す。
 */
internal fun albumThemeSeed(art: Bitmap?): Int =
    AlbumColors.vivid(art)?.primary ?: AppTheme.ALBUM_FALLBACK_SEED

/**
 * v2.1-beta3: Material 3 Expressive のモーショントークン。
 *
 * v2.2-beta は material3 1.4.0-alpha14 の `MotionScheme.expressive()` を使っていたが、
 * その alpha は compose 1.8 世代で、compose ui/foundation 1.9.4 と混ぜると実機の
 * 起動直後に落ちた。v2.1-beta3 からは material3 1.4.0 正式版に揃え、1.4.0 では
 * internal に戻っている `MotionScheme` の代わりに、1.5.0 の Expressive と同じ
 * バネ値（defaultSpatial 0.8/380、fastSpatial 0.6/800、slowSpatial 0.8/200、
 * effects 1.0/1600・1.0/3800）をここに写して使う。
 */
object ExpressiveMotion {

    /** 通常の移動（画面・サイズ・シェイプ変化）。 */
    fun <T> defaultSpatialSpec(): FiniteAnimationSpec<T> =
        spring(dampingRatio = 0.8f, stiffness = 380f)

    /** ゆったりした移動（大きなレイアウト変化）。 */
    fun <T> slowSpatialSpec(): FiniteAnimationSpec<T> =
        spring(dampingRatio = 0.8f, stiffness = 200f)

    /** 色・フェード（跳ねない）。 */
    fun <T> defaultEffectsSpec(): FiniteAnimationSpec<T> =
        spring(dampingRatio = 1f, stiffness = 1600f)

    /** すばやい色・フェード。 */
    fun <T> fastEffectsSpec(): FiniteAnimationSpec<T> =
        spring(dampingRatio = 1f, stiffness = 3800f)

    /**
     * v2.1-beta3.0.3: 押し込み → 離したときの跳ね返り。
     *
     * damping を 1 未満にしてあるので、指を離すと少し行き過ぎてから戻る
     * （0.94 → 1.0 のときに 1.02 くらいまで跳ねる）。
     */
    fun <T> pressSpec(): FiniteAnimationSpec<T> =
        spring(dampingRatio = 0.42f, stiffness = 700f)

    /** 画面・大きな面積の移動（跳ねすぎない程度の余韻）。 */
    fun <T> parallaxSpec(): FiniteAnimationSpec<T> =
        spring(dampingRatio = 0.9f, stiffness = 380f)
}

/** Expressive らしい、大きめの角丸。 */
private val ExpressiveShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(26.dp),
    extraLarge = RoundedCornerShape(34.dp)
)

/**
 * v2.1-beta3: the app's Material 3 Expressive theme.
 *
 * 配色の元は、これまでどおり [AppTheme]（表示モード / テーマカラー / カスタムRGB）。
 * ダイナミック（壁紙連動）のときだけ Compose のダイナミックカラーを使い、
 * プリセット・RGB のときは [AppTheme.Scheme] の役割色をそのまま流し込む。
 * モーションは全画面で [ExpressiveMotion]。
 */
@Composable
fun WidgetAppTheme(
    themeVersion: Int,
    // v4.0-beta1.0: at Music は常に濃色グラデ背景なので、その画面のときだけ
    // ステータスバーのアイコンを白（濃い背景向け）にする。
    darkStatusBar: Boolean = false,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val dark = runCatching { AppTheme.isNight(context) }.getOrDefault(false)
    // v4.0-beta1.0: 「ジャケット画像から抽出したカラーと連動」モード。
    val albumMode = remember(themeVersion) {
        runCatching { AppTheme.color(context) == AppTheme.COLOR_ALBUM }.getOrDefault(false)
    }
    // ジャケットが変わるたびに再計算する（Compose の状態を読んで購読する）。
    val albumTick = if (albumMode) AlbumThemeSignal.version else 0
    // 設定の読み取りやテーマ属性の解決に失敗しても、既定の配色で画面は出す。
    val core = remember(themeVersion, dark, albumMode, albumTick) {
        runCatching {
            if (albumMode) {
                val seed = albumThemeSeed(NowPlaying.albumArt)
                val base = AppTheme.fromSeed(seed, dark)
                if (AppTheme.isDeep(context)) AppTheme.deepen(base, dark) else base
            } else {
                AppTheme.scheme(context, dark)
            }
        }.getOrNull()
    }
    val dynamic = remember(themeVersion, albumMode) {
        runCatching { AppTheme.isDynamic(context) && !albumMode }.getOrDefault(false)
    }
    // v3.3-beta2: 「テーマカラーを濃くする」が ON のときは、ダイナミックでも
    // テーマから読んだ配色を濃くして使う（このスイッチが効くように）。
    val deep = remember(themeVersion) {
        runCatching { AppTheme.isDeep(context) }.getOrDefault(false)
    }

    val scheme: ColorScheme = remember(themeVersion, dark, dynamic, deep, core) {
        runCatching {
            val materialDynamic = dynamic && !deep && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            val base = if (materialDynamic) {
                if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            } else if (dark) {
                darkColorScheme()
            } else {
                lightColorScheme()
            }
            if (materialDynamic || core == null) base else {
                // v3.3-beta3: secondary / tertiary / on 系と、Surface の5段の
                // 階層をテーマ色から組む（標準テーマの色が一部だけ残って、
                // カスタムテーマでコンポーネントの色が合わない問題の修正）。
                val secondary = AppTheme.secondaryOf(core, dark)
                val tertiary = AppTheme.tertiaryOf(core, dark)
                // v3.3-beta6: 「テーマカラーを濃くする」のライトは、背景から段を
                // 作り直さず、[AppTheme.deepen] が決めた段（背景・カード・行）を
                // そのまま使う（以前は行と背景の明度差が消えて見づらかった）。
                val levels = AppTheme.surfaceLevels(core, dark, deep)
                val tertiaryContainer = AppTheme.hsl(
                    AppTheme.hueOf(tertiary),
                    if (deep) 0.42f else 0.30f,
                    if (dark) 0.30f else if (deep) 0.86f else 0.90f
                )
                base.copy(
                    primary = Color(core.primary),
                    onPrimary = Color(core.onPrimary),
                    primaryContainer = Color(core.primaryContainer),
                    onPrimaryContainer = Color(core.onPrimaryContainer),
                    secondary = Color(secondary),
                    onSecondary = Color(AppTheme.inkFor(secondary)),
                    secondaryContainer = Color(core.secondaryContainer),
                    onSecondaryContainer = Color(core.onSecondaryContainer),
                    tertiary = Color(tertiary),
                    onTertiary = Color(AppTheme.inkFor(tertiary)),
                    tertiaryContainer = Color(tertiaryContainer),
                    onTertiaryContainer = Color(
                        if (deep) AppTheme.inkFor(tertiaryContainer)
                        else AppTheme.inkFor(core.secondaryContainer)
                    ),
                    background = Color(core.surface),
                    onBackground = Color(core.onSurface),
                    surface = Color(core.surface),
                    onSurface = Color(core.onSurface),
                    surfaceVariant = Color(core.surfaceVariant),
                    onSurfaceVariant = Color(core.onSurfaceVariant),
                    surfaceContainerLowest = Color(levels[0]),
                    surfaceContainerLow = Color(levels[1]),
                    surfaceContainer = Color(levels[2]),
                    surfaceContainerHigh = Color(levels[3]),
                    surfaceContainerHighest = Color(levels[4]),
                    outline = Color(core.outline),
                    outlineVariant = Color(core.outlineVariant)
                )
            }
        }.getOrElse {
            if (dark) darkColorScheme() else lightColorScheme()
        }
    }

    // v4.0-beta1.0: ジャケットから取った色に切り替わるとき、主要な色を滑らかに補間する。
    val colorSpec = tween<Color>(durationMillis = 650)
    val animPrimary by animateColorAsState(scheme.primary, colorSpec, label = "themePrimary")
    val animOnPrimary by animateColorAsState(scheme.onPrimary, colorSpec, label = "themeOnPrimary")
    val animPrimaryContainer by animateColorAsState(scheme.primaryContainer, colorSpec, label = "themePrimaryContainer")
    val animOnPrimaryContainer by animateColorAsState(scheme.onPrimaryContainer, colorSpec, label = "themeOnPrimaryContainer")
    val animSecondary by animateColorAsState(scheme.secondary, colorSpec, label = "themeSecondary")
    val animOnSecondary by animateColorAsState(scheme.onSecondary, colorSpec, label = "themeOnSecondary")
    val animSecondaryContainer by animateColorAsState(scheme.secondaryContainer, colorSpec, label = "themeSecondaryContainer")
    val animOnSecondaryContainer by animateColorAsState(scheme.onSecondaryContainer, colorSpec, label = "themeOnSecondaryContainer")
    val animTertiary by animateColorAsState(scheme.tertiary, colorSpec, label = "themeTertiary")
    val animOnTertiary by animateColorAsState(scheme.onTertiary, colorSpec, label = "themeOnTertiary")
    val animTertiaryContainer by animateColorAsState(scheme.tertiaryContainer, colorSpec, label = "themeTertiaryContainer")
    val animOnTertiaryContainer by animateColorAsState(scheme.onTertiaryContainer, colorSpec, label = "themeOnTertiaryContainer")
    val animBackground by animateColorAsState(scheme.background, colorSpec, label = "themeBackground")
    val animOnBackground by animateColorAsState(scheme.onBackground, colorSpec, label = "themeOnBackground")
    val animSurface by animateColorAsState(scheme.surface, colorSpec, label = "themeSurface")
    val animOnSurface by animateColorAsState(scheme.onSurface, colorSpec, label = "themeOnSurface")
    val animOnSurfaceVariant by animateColorAsState(scheme.onSurfaceVariant, colorSpec, label = "themeOnSurfaceVariant")
    val animSurfaceContainerLow by animateColorAsState(scheme.surfaceContainerLow, colorSpec, label = "themeSurfaceLow")
    val animSurfaceContainer by animateColorAsState(scheme.surfaceContainer, colorSpec, label = "themeSurfaceContainer")
    val animSurfaceContainerHigh by animateColorAsState(scheme.surfaceContainerHigh, colorSpec, label = "themeSurfaceHigh")
    val animSurfaceContainerHighest by animateColorAsState(scheme.surfaceContainerHighest, colorSpec, label = "themeSurfaceHighest")
    val animOutline by animateColorAsState(scheme.outline, colorSpec, label = "themeOutline")
    val shownScheme = scheme.copy(
        primary = animPrimary,
        onPrimary = animOnPrimary,
        primaryContainer = animPrimaryContainer,
        onPrimaryContainer = animOnPrimaryContainer,
        secondary = animSecondary,
        onSecondary = animOnSecondary,
        secondaryContainer = animSecondaryContainer,
        onSecondaryContainer = animOnSecondaryContainer,
        tertiary = animTertiary,
        onTertiary = animOnTertiary,
        tertiaryContainer = animTertiaryContainer,
        onTertiaryContainer = animOnTertiaryContainer,
        background = animBackground,
        onBackground = animOnBackground,
        surface = animSurface,
        onSurface = animOnSurface,
        onSurfaceVariant = animOnSurfaceVariant,
        surfaceContainerLow = animSurfaceContainerLow,
        surfaceContainer = animSurfaceContainer,
        surfaceContainerHigh = animSurfaceContainerHigh,
        surfaceContainerHighest = animSurfaceContainerHighest,
        outline = animOutline
    )

    MaterialTheme(
        colorScheme = shownScheme,
        shapes = ExpressiveShapes,
        content = content
    )

    // ステータスバー / ナビゲーションバーも画面の色に合わせる。
    if (activity != null) {
        val view = LocalView.current
        SideEffect {
            val window = activity.window
            // v4.0-beta1.0: at Music（darkStatusBar）は濃色グラデの背景色に合わせ、
            // ステータスバーのアイコンを白にする。
            window.statusBarColor = if (darkStatusBar) 0xFF3A1560.toInt() else shownScheme.surface.toArgb()
            window.navigationBarColor = shownScheme.surface.toArgb()
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = if (darkStatusBar) false else !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
}
