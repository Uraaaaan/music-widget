package com.musicwidget.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogProperties
import kotlin.math.min

/**
 * v2.2-beta メイン画面。
 *
 *  見出し（通知アクセスの状態）→ ライブプレビュー → サイズチップ（1×2〜2×4）
 *  → 曲名カード → 選んでいるデザインの設定カード（アコーディオン）
 *
 * 画面下には [FloatingIsland] が浮かぶ（設定画面では出さない）。
 */
@Composable
fun MainScreen(state: AppState) {
    // v3.3-beta6: 完全初期化で消せなかった項目があれば、項目を名指しして
    // 再試行できるダイアログを出す（どのタブにいても出す）。
    ResetFailureDialog(state)
    when (state.tab) {
        MainTab.DESIGN -> DesignTab(state)
        MainTab.MUSIC_NOW -> MusicNowScreen(state)
        MainTab.SETTINGS -> SettingsTab(state)
    }
}

/** v3.2-bate6: 「デザイン」タブ（プレビュー＋デザインの設定カード）。 */
@Composable
private fun DesignTab(state: AppState) {
    val context = LocalContext.current
    val look = remember(state.revision, state.style) { Look.read(context) }
    // 開いているアコーディオンとスクロール位置は AppState に持たせてある
    // （設定に入って戻っても、見ていた場所のまま）。
    val expanded = state.expandedCards
    val toggle: (String) -> Unit = { state.toggleCard(it) }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(state.mainScroll)
            // v3.1-beta10: 一番下の「バージョン」が下部のピルナビ（One UI /
            // Material 3）に半分隠れていた。スクロールの余白を 132 → 196dp に
            // 広げ、最後の行がバーの上に余裕で収まるようにした。
            .padding(start = 18.dp, end = 18.dp, top = 6.dp, bottom = 196.dp)
    ) {
        Header(state)
        PreviewSection(state, look)
        PreviewControls(state, look)

        // v3.2-bate9: カードの並びを「デザイン → 形 → ガラス/ぼかし・背景 →
        // 曲名・表示 → 歌詞 → 切り替えアニメ」に整理した（One UI / Material 3 共通）。
        // 見た目の「いちばん大きい決めごと」から順に、下へ行くほど細かい設定になる。
        //
        // v2.1-beta3.0.3: One UI ↔ Material 3 の切替は「リストがパッと入れ替わる」
        // のではなく、切替の向きに合わせて左右からすべり込み＋フェードする。
        // 高さの差は SizeTransform がバネで伸び縮みさせる。
        AnimatedContent(
            targetState = state.style,
            transitionSpec = {
                val forward = targetState == WidgetUpdater.Style.M3
                val enterFrom: (Int) -> Int = { if (forward) it / 4 else -it / 4 }
                val exitTo: (Int) -> Int = { if (forward) -it / 4 else it / 4 }
                val enter = slideInHorizontally(
                    animationSpec = spring(dampingRatio = 0.85f, stiffness = 380f),
                    initialOffsetX = enterFrom
                ) + fadeIn(spring(dampingRatio = 1f, stiffness = 700f))
                val exit = slideOutHorizontally(
                    animationSpec = spring(dampingRatio = 0.9f, stiffness = 420f),
                    targetOffsetX = exitTo
                ) + fadeOut(spring(dampingRatio = 1f, stiffness = 900f))
                (enter togetherWith exit).using(
                    SizeTransform(clip = true) { _, _ ->
                        spring(dampingRatio = 0.85f, stiffness = 320f)
                    }
                )
            },
            label = "styleSwitch"
        ) { style ->
            if (style == WidgetUpdater.Style.ONE_UI) {
                Column {
                    // v3.2-bate13: デザイン → 質感 → 表示（歌詞入り）。
                    // One UI の「形」と、独立した「歌詞」カードは廃止した。
                    // v3.3: 「アニメーション」カードも廃止し、「表示」の中へ。
                    OneUiDesignCard(state, look, expanded = "design" in expanded) {
                        toggle("design")
                    }
                    // v3.3-beta2: 旧「下部グラデーション」カードはデザインカードに統合した
                    // （背景と幕で同じ「ジャケット」が2か所に出て、どちらが効くのか
                    //  分かりにくかったため。本人の指摘 2026-12-13）。
                    OneUiGlassCard(state, look, expanded = "glass" in expanded) {
                        toggle("glass")
                    }
                    TitleCard(state, look, expanded = "text" in expanded) {
                        toggle("text")
                    }
                    // v3.3-beta7: 「表示」から歌詞を切り離し、独立した「歌詞」カードにした
                    // （本人の指定。デザイン → 形 → 表示 と並ぶ4枚目）。
                    LyricsCard(state, look, expanded = "lyrics" in expanded) {
                        toggle("lyrics")
                    }
                }
            } else {
                // v3.1-beta10: 選んでいるデザインで**実際に効く設定だけ**を出す。
                // 円形・円形（丸ジャケ）・レコードは枠・ジャケ写・ボタンの形を
                // 描画側が決めるので隠し、背景色は標準だけに出す（ほかの
                // スタイルは背景を自分で決める）。サイズで標準に落ちる
                // スタイル（レコードを 1×X で選んだときなど）は、実際に描く
                // 標準の項目を出す。
                val design = M3Design.resolve(
                    look.design,
                    previewWidthDp(state),
                    state.sizeIndex >= 3
                )
                Column {
                    // v3.2-bate14: M3 も One UI と同じ構成
                    //  デザイン → 形 → 表示（歌詞入り）
                    // v3.3: フェード切り替えは「表示」カードの中で設定する
                    // （「アニメーション」カードは廃止。本人の指定）。
                    M3DesignCard(state, look, design, expanded = "m3design" in expanded) {
                        toggle("m3design")
                    }
                    M3ShapeCard(state, look, design, expanded = "m3shape" in expanded) {
                        toggle("m3shape")
                    }
                    TitleCard(
                        state, look, expanded = "text" in expanded,
                        onToggle = { toggle("text") }
                    )
                    // v3.3-beta7: One UI と同じく、独立した「歌詞」カードを並べる。
                    LyricsCard(state, look, expanded = "lyrics" in expanded) {
                        toggle("lyrics")
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        Text(
            stringRes(R.string.settings_version, BuildConfig.VERSION_NAME),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 6.dp, top = 8.dp)
        )
    }
}

// ------------------------------------------- v3.2.1 2×2 の下部グラデ --

/**
 * v3.2.1: サイズチップの並び（1×2, 1×3, 1×4, 2×2, 2×3, 2×4）で 2×2 の位置。
 * 下部グラデーションのカードを、One UI かつ 2×2 のときだけ出すのに使う。
 */
internal const val TWO_BY_TWO_INDEX = 3

/** 下部グラデーションの色の名前（カードの1行目）。 */
@Composable
internal fun stockGradientLabel(mode: String): String = stringRes(
    when (mode) {
        // v3.2.2: ジャケットの色に応じて白 / 黒を自動で選ぶ「自動」。
        WidgetPrefs.STOCK_GRADIENT_AUTO -> R.string.stock_gradient_auto
        WidgetPrefs.STOCK_GRADIENT_WHITE -> R.string.stock_gradient_white
        WidgetPrefs.STOCK_GRADIENT_ALBUM -> R.string.stock_gradient_album
        WidgetPrefs.STOCK_GRADIENT_CUSTOM -> R.string.stock_gradient_custom
        else -> R.string.stock_gradient_black
    }
)

/**
 * v3.2.1: One UI 2×2 の「下部グラデーション」の設定。
 *
 * v3.2.2: 上から **自動 / 白 / 黒 / ジャケット / カスタム** の5つ。
 * 「自動」はジャケットの色に応じて白または黒の幕を選ぶ。カスタムだけ、
 * テーマのカスタムカラーと同じピッカー（HSV / RGB）を開いて色を選べる。
 * 文字色とボタンの色は、幕の明るさに合わせて自動で白 / 黒になる（[TintInk]）。
 *
 * v3.2.2: カード内の説明文は本人の指定で削除した（項目とスライダーだけを見せる）。
 * v3.3-beta2: v3.2.1 から独立していたカードをやめ、One UI の「デザイン」
 * カードの中に同じ項目としてまとめた（「ジャケット」が2か所に出ていたため）。
 */
@Composable
private fun StockGradientControls(state: AppState, mode: String) {
    val context = LocalContext.current
    SegmentGroup(
        options = listOf(
            SegmentOption(
                WidgetPrefs.STOCK_GRADIENT_AUTO,
                stringRes(R.string.stock_gradient_auto),
                leading = { AutoGradientSwatch() }
            ),
            SegmentOption(
                WidgetPrefs.STOCK_GRADIENT_WHITE,
                stringRes(R.string.stock_gradient_white),
                leading = { GradientSwatch(0xFFFFFFFF.toInt()) }
            ),
            SegmentOption(
                WidgetPrefs.STOCK_GRADIENT_BLACK,
                stringRes(R.string.stock_gradient_black),
                leading = { GradientSwatch(0xFF000000.toInt()) }
            ),
            SegmentOption(
                WidgetPrefs.STOCK_GRADIENT_ALBUM,
                stringRes(R.string.stock_gradient_album),
                leading = { AlbumGradientSwatch() }
            ),
            SegmentOption(
                WidgetPrefs.STOCK_GRADIENT_CUSTOM,
                stringRes(R.string.stock_gradient_custom),
                leading = { GradientSwatch(state.stockGradientColor()) }
            )
        ),
        selected = mode,
        onSelect = { state.setStockGradient(it) }
    )
    // v3.2.1: 幕の強さ（0〜100%）。0% は完全にグラデーションなし。
    Spacer(Modifier.height(10.dp))
    val strength = remember(state.revision) { state.stockGradientStrength() }
    LabeledSlider(
        label = stringRes(R.string.stock_gradient_strength_label),
        value = strength,
        valueText = stockGradientStrengthText(strength),
        onChange = { state.setStockGradientStrength(it) },
        onChangeFinished = { state.setStockGradientStrength(it) },
        range = WidgetPrefs.STOCK_GRADIENT_STRENGTH_RANGE
    )
    Text(
        stringRes(R.string.stock_gradient_strength_hint),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 6.dp, top = 2.dp)
    )
    if (mode == WidgetPrefs.STOCK_GRADIENT_CUSTOM) {
        Spacer(Modifier.height(10.dp))
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surfaceContainer
        ) {
            CustomColorPicker(
                // 色を選び直すたびに作り直されないよう、開いた時点の色だけを渡す。
                initial = remember { WidgetPrefs.stockGradientColor(context) },
                onChange = { argb -> state.setStockGradientColor(argb) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 10.dp)
            )
        }
    }
}

/**
 * v3.2.1: 下部グラデーションの強さの表示。0% は「オフ（0%）」と分かりやすく出す。
 */
@Composable
internal fun stockGradientStrengthText(percent: Int): String =
    if (percent <= 0) {
        stringRes(R.string.stock_gradient_strength_off, 0)
    } else {
        stringRes(R.string.alpha_value_format, percent)
    }

/**
 * v3.2.2: 「自動」の見本。暗いジャケットなら黒、明るいジャケットなら白の幕を
 * 選ぶことを、黒と白の半分ずつの丸で示す。
 */
@Composable
private fun AutoGradientSwatch() {
    Box(
        Modifier
            .size(26.dp)
            .clip(CircleShape)
            .background(
                Brush.verticalGradient(
                    listOf(Color.Black.copy(alpha = 0.92f), Color.White.copy(alpha = 0.92f))
                )
            )
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
    )
}

/** 幕の色の小さな見本（上から下へ溶ける丸）。 */
@Composable
private fun GradientSwatch(argb: Int) {
    Box(
        Modifier
            .size(26.dp)
            .clip(CircleShape)
            .background(
                Brush.verticalGradient(
                    listOf(Color(argb).copy(alpha = 0.15f), Color(argb))
                )
            )
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
    )
}

/** 「ジャケット」の見本（いまのジャケ写の色）。 */
@Composable
private fun AlbumGradientSwatch() {
    val color = remember(NowPlaying.albumArt) {
        AlbumColors.stockTint(NowPlaying.albumArt)
    }
    GradientSwatch(color)
}

// ------------------------------------------------------------------- 見出し --

@Composable
internal fun Header(
    state: AppState,
    titleRes: Int = R.string.screen_title,
    subtitleRes: Int? = R.string.app_name
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                stringRes(titleRes),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            subtitleRes?.let {
                Text(
                    stringRes(it),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        // v3.1.2 / v3.1.3 移植: 許可済みなら、その場所をバージョン表示にする。
        // 新しい版があるときは「更新があります」。タップで確認ダイアログ。
        if (state.granted) {
            VersionPill(
                versionName = BuildConfig.VERSION_NAME,
                hasUpdate = state.update != null,
                onClick = { state.openVersionInfo() }
            )
        } else {
            StatusPill(granted = false, onClick = { state.open(Route.PREPARE) })
        }
    }
}

/** v3.1.2 移植: 右上のバージョン（更新があれば「更新があります」）。 */
@Composable
private fun VersionPill(versionName: String, hasUpdate: Boolean, onClick: () -> Unit) {
    val bg = if (hasUpdate) MaterialTheme.colorScheme.primaryContainer
    else MaterialTheme.colorScheme.surfaceContainerHigh
    val ink = if (hasUpdate) MaterialTheme.colorScheme.onPrimaryContainer
    else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier
            .clip(CircleShape)
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (hasUpdate) {
            Box(
                Modifier.size(7.dp).clip(CircleShape)
                    .background(MaterialTheme.colorScheme.error)
            )
            Spacer(Modifier.width(6.dp))
        }
        Text(
            stringRes(
                if (hasUpdate) R.string.status_update_available else R.string.status_version,
                versionName
            ),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = ink
        )
    }
}

// --------------------------------------------------------------- プレビュー --

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PreviewSection(state: AppState, look: Look) {
    val context = LocalContext.current
    // v2.1-beta5: 設定は SharedPreferences にあるので Compose は値の変化を知らない。
    // ここで revision を **直接読む** ことで、どの設定が変わってもこの節が
    // 作り直され、下の AndroidView の update / render が必ず走る
    // （これまでは style と sizeIndex しか見ておらず、色や枠や背景の変更が
    //   ライブプレビューに届いていなかった）。
    val revision = state.revision
    val configuration = LocalConfiguration.current
    val screenW = configuration.screenWidthDp.toFloat()
    val screenH = configuration.screenHeightDp.toFloat()
    val spec = remember(state.style, state.sizeIndex) {
        WidgetUpdater.previewSpec(context, state.style, state.sizeIndex)
    }
    // v3.2-bate6: 0.82 倍の縮小をやめ、左右 20dp の余白だけで画面幅いっぱいに
    // 実寸近くで見せる（本人の「小さすぎる」）。
    // v3.2-bate7: 横幅だけで決めると 2×2 などの縦長サイズが画面の1/3を占めて
    // 大きくなりすぎる。画面高の 28%（140〜240dp）を上限にして、横・縦の
    // どちらにも収まる倍率にする。
    val maxPreviewH = (screenH * 0.28f).coerceIn(140f, 240f)
    val fit = minOf(
        (screenW - 40f) / spec.widthDp.coerceAtLeast(1f),
        maxPreviewH / spec.heightDp.coerceAtLeast(1f)
    ).coerceIn(0.2f, 1.35f)
    val targetScale = fit
    // 枠の幅と高さを両方バネで動かす。片方だけ動かすと、縦横比の違うサイズ
    // （1×2 → 2×4 など）で枠が一瞬いびつに伸びてしまうため。
    // 中身は「両方に収まる倍率」で描くので、動いている途中でもはみ出さない。
    val frameHeight by animateDpAsState(
        targetValue = (spec.heightDp * targetScale).dp,
        animationSpec = ExpressiveMotion.slowSpatialSpec(),
        label = "previewFrameHeight"
    )
    val frameWidth by animateDpAsState(
        targetValue = (spec.widthDp * targetScale).dp,
        animationSpec = ExpressiveMotion.slowSpatialSpec(),
        label = "previewFrameWidth"
    )
    // 0 除算で無限大のサイズになると Compose 自体が落ちるので、必ず正の値にする。
    val contentScale = min(
        frameWidth.value / spec.widthDp.coerceAtLeast(1f),
        frameHeight.value / spec.heightDp.coerceAtLeast(1f)
    ).coerceIn(0.01f, 4f)

    Box(
        Modifier
            .fillMaxWidth()
            .height(frameHeight)
            .padding(top = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        // AndroidView 自体を縮小後の大きさにして、はみ出した子だけを
        // ホスト側で拡大率を掛けて描く（タップ範囲がプレビューに重ならない）。
        //
        // v2.1-beta3.0.1: プレビューの組み立て（レイアウトの inflate・背景の
        // ビットマップ）は落ちやすい。ここで例外が出ても **アプリ全体は落とさず**、
        // プレビューだけをエラー表示に差し替える。
        AndroidView(
            factory = { ctx ->
                try {
                    WidgetPreviewView(ctx)
                } catch (t: Throwable) {
                    WidgetPreviewFallback(ctx, t)
                }
            },
            update = { view ->
                if (view is WidgetPreviewView) {
                    try {
                        view.render(
                            style = state.style,
                            index = state.sizeIndex,
                            alphaOverride = state.liveAlpha,
                            scale = contentScale,
                            revision = revision,
                            saturationOverride = state.liveSaturationPercent,
                            densityOverride = state.liveAlphaPercent,
                            blurOverride = state.liveBlurPercent
                        )
                    } catch (t: Throwable) {
                        view.showError(t)
                    }
                }
            },
            onRelease = { view -> (view as? WidgetPreviewView)?.dispose() },
            modifier = Modifier.size(frameWidth.coerceAtLeast(1.dp), frameHeight.coerceAtLeast(1.dp))
        )
    }
}

// -------------------------------------------------------------- サイズ切替 --

@Composable
private fun PreviewControls(state: AppState, look: Look) {
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 左: M3 Expressive の Connected Button Group 風（選択側が濃色＋完全ピル）。
        StyleSwitch(
            selected = state.style,
            onSelect = { state.chooseStyle(it) },
            modifier = Modifier.weight(1f)
        )
        // 右: 「1×4 ▾」のコンパクトなドロップダウンピル。
        SizeDropdown(state)
    }
}

/**
 * v3.2-bate9: One UI / Material 3 の連結スイッチ。
 *
 * 選んでいる側を示す濃色のピルが、下部の `MainTabBar` と同じバネで **横へ
 * ぬるっとスライド** する（bate8 までは各項目が自分の背景をフェードさせて
 * いただけで、ピルは動いていなかった）。幅も 1 : 1.25 の比のまま一緒に伸び縮みする。
 */
@Composable
private fun StyleSwitch(
    selected: WidgetUpdater.Style,
    onSelect: (WidgetUpdater.Style) -> Unit,
    modifier: Modifier = Modifier
) {
    val m3 = selected == WidgetUpdater.Style.M3
    androidx.compose.foundation.layout.BoxWithConstraints(
        modifier
            .height(48.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(4.dp)
    ) {
        val gap = 4.dp
        val available = (maxWidth - gap).coerceAtLeast(0.dp)
        val firstWidth = available / 2.25f
        val secondWidth = available - firstWidth
        val pillWidth by animateDpAsState(
            targetValue = if (m3) secondWidth else firstWidth,
            animationSpec = spring(dampingRatio = 0.72f, stiffness = 620f),
            label = "stylePillWidth"
        )
        val pillOffset by animateDpAsState(
            targetValue = if (m3) firstWidth + gap else 0.dp,
            animationSpec = ExpressiveMotion.defaultSpatialSpec(),
            label = "stylePillOffset"
        )
        // 動くピル（選択中だけ）。中身より先に描くので、文字は上に乗る。
        Box(
            Modifier
                .offset(x = pillOffset)
                .width(pillWidth)
                .height(40.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary)
        )
        Row(
            Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            StyleSwitchItem(
                label = "One UI",
                iconRes = R.drawable.ic_m3shape_squircle,
                selected = !m3,
                width = firstWidth
            ) { onSelect(WidgetUpdater.Style.ONE_UI) }
            Spacer(Modifier.width(gap))
            StyleSwitchItem(
                label = "Material 3",
                iconRes = R.drawable.ic_m3shape_scallop,
                selected = m3,
                width = secondWidth
            ) { onSelect(WidgetUpdater.Style.M3) }
        }
    }
}

@Composable
private fun StyleSwitchItem(
    label: String,
    iconRes: Int,
    selected: Boolean,
    width: androidx.compose.ui.unit.Dp,
    onClick: () -> Unit
) {
    val ink by androidx.compose.animation.animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.onPrimary
        else MaterialTheme.colorScheme.onSurfaceVariant,
        label = "styleSwitchInk"
    )
    Box(
        modifier = Modifier
            .width(width)
            .height(40.dp)
            .clip(CircleShape)
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = ink,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = ink,
                maxLines = 1
            )
        }
    }
}

/** v3.2-bate6: 「1×4 ▾」をタップして 1×2〜2×4 を選ぶ、コンパクトなピル。 */
@Composable
private fun SizeDropdown(state: AppState) {
    val labels = listOf(
        R.string.size_1x2, R.string.size_1x3, R.string.size_1x4,
        R.string.size_2x2, R.string.size_2x3, R.string.size_2x4
    )
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier
                .height(48.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .clickable { open = true }
                .padding(start = 14.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                stringRes(labels[state.sizeIndex.coerceIn(0, labels.lastIndex)]),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1
            )
            Spacer(Modifier.width(4.dp))
            Icon(
                painter = painterResource(R.drawable.ic_chevron_down),
                contentDescription = stringRes(R.string.size_dropdown_desc),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
        androidx.compose.material3.DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest
        ) {
            labels.forEachIndexed { index, label ->
                androidx.compose.material3.DropdownMenuItem(
                    text = {
                        Text(
                            stringRes(label),
                            fontWeight = if (index == state.sizeIndex) FontWeight.SemiBold
                            else FontWeight.Normal
                        )
                    },
                    onClick = {
                        state.setSize(index)
                        open = false
                    }
                )
            }
        }
    }
}

// ------------------------------------------------------------------- 曲名 --

@Composable
private fun TitleCard(
    state: AppState,
    look: Look,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    val lines = if (look.lines == 2) stringRes(R.string.title_lines_2) else stringRes(R.string.title_lines_1)
    val artist = stringRes(if (look.artist) R.string.artist_on_short else R.string.artist_off_short)
    val progress = stringRes(if (look.progress) R.string.progress_on_short else R.string.progress_off_short)
    val ink = stringRes(
        when (look.textInk) {
            WidgetPrefs.INK_WHITE -> R.string.text_ink_white
            WidgetPrefs.INK_BLACK -> R.string.text_ink_black
            else -> R.string.text_ink_auto
        }
    )
    // v3.3: 「アニメーション」カードを廃止し、フェード切り替えをこの「表示」カードへ
    // 入れた（One UI / M3 共通。閉じているときのまとめにも出す）。
    val fadeOn = look.transition == WidgetPrefs.TRANSITION_FADE
    val fade = stringRes(if (fadeOn) R.string.fade_on_short else R.string.fade_off_summary)
    ExpandableCard(
        title = stringRes(R.string.text_card_title),
        summary = "$lines ・ $artist ・ $progress ・ $ink ・ $fade",
        expanded = expanded,
        onToggle = onToggle,
        modifier = Modifier.padding(top = 10.dp)
    ) {
        // v3.2.1: 「文字色」をカードの先頭へ（本人の指定）。
        // One UI・M3 の全スタイルに効く。3択なので横並びの小さな選択肢。
        Text(
            stringRes(R.string.text_ink_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 8.dp, top = 2.dp, bottom = 2.dp)
        )
        CompactSegment(
            options = listOf(
                WidgetPrefs.INK_AUTO to stringRes(R.string.text_ink_auto),
                WidgetPrefs.INK_WHITE to stringRes(R.string.text_ink_white),
                WidgetPrefs.INK_BLACK to stringRes(R.string.text_ink_black)
            ),
            selected = look.textInk,
            onSelect = { state.setTextInk(it) }
        )
        // v3.2.1: 1行 / 2行 は **曲名** の行数（歌詞ではない）。見出しを付けて、
        // 何の行数か分かるようにする。文字色と同じ見出しスタイル。
        Text(
            stringRes(R.string.title_lines_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 8.dp, top = 10.dp, bottom = 2.dp)
        )
        SegmentGroup(
            options = listOf(
                SegmentOption("1", stringRes(R.string.title_lines_1)),
                SegmentOption("2", stringRes(R.string.title_lines_2))
            ),
            selected = look.lines.toString(),
            onSelect = { state.setLines(it.toIntOrNull() ?: 1) }
        )
        SwitchRow(
            label = stringRes(R.string.artist_label),
            checked = look.artist,
            onCheckedChange = { state.setShowArtist(it) }
        )
        // v2.1-beta5: 曲の進み具合の極細バー。One UI / Material 3 の両方に出る。
        SwitchRow(
            label = stringRes(R.string.progress_label),
            checked = look.progress,
            onCheckedChange = { state.setShowProgress(it) }
        )
        // v3.2-bate14: フェード切り替えは、One UI と同じ独立した「アニメーション」
        // カードへ戻した（この「表示」カードの中には置かない）。
        // v3.3-beta7: 歌詞の設定は独立した「歌詞」カード（[LyricsCard]）へ移した。
        // v3.3: 「アニメーション」カードは廃止した（本人の指定）。フェード切り替えは
        // この「表示」カードの最後に、見出し付きで置く。
        TransitionControls(state, look)
    }
}

/**
 * v3.2-bate10: 切り替えアニメの設定。
 *
 * v3.3: 独立したカードではなく、この中身（[TransitionControls] 相当）を
 * 「表示」カードの最後に置く。ここではカードを使わず、見出しとスイッチだけを返す。
 */
@Composable
private fun TransitionControls(state: AppState, look: Look) {
    val fadeOn = look.transition == WidgetPrefs.TRANSITION_FADE
    Text(
        stringRes(R.string.transition_card_title),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 8.dp, top = 12.dp, bottom = 2.dp)
    )
    SwitchRow(
        label = stringRes(R.string.fade_label),
        checked = fadeOn,
        onCheckedChange = { state.setFadeEnabled(it) }
    )
}

/**
 * v3.3-beta7: 独立した「歌詞」カード（本人の指定）。
 *
 * 「デザイン」「形」「表示」と並ぶ折りたたみカードとして置き、以前「表示」の
 * 中にあった「歌詞を表示」「タイミング微調整」「この曲の歌詞を取り直す」
 * 「歌詞の指定」をすべてここへ移した。閉じているときのまとめには、歌詞の
 * ON / OFF と「歌詞の指定」の件数を出す。
 */
@Composable
private fun LyricsCard(
    state: AppState,
    look: Look,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    val context = LocalContext.current
    // 件数は画面へ戻ってきたときに数え直す（スクロールのたびには読まない）。
    val pins = remember(state.route, state.revision) { LyricsPin.all(context) }
    val enabled = stringRes(
        if (look.lyrics) R.string.lyrics_card_summary_on else R.string.lyrics_card_summary_off
    )
    ExpandableCard(
        title = stringRes(R.string.lyrics_card_title),
        summary = "$enabled ・ " + stringRes(R.string.lyrics_card_summary_pins, pins.size),
        expanded = expanded,
        onToggle = onToggle,
        modifier = Modifier.padding(top = 10.dp)
    ) {
        LyricsControls(state, look)
    }
}

/**
 * v3.2-bate13: 歌詞の設定。
 *
 * v3.3-beta7: 「表示」カードの中から独立した「歌詞」カード（[LyricsCard]）へ移した。
 * 説明文は削らず、「歌詞を表示」の ON/OFF、タイミング微調整、「この曲の歌詞を
 * 取り直す」、「歌詞の指定」を置く。
 */
@Composable
private fun LyricsControls(state: AppState, look: Look) {
    SwitchRow(
        label = stringRes(R.string.lyrics_label),
        checked = look.lyrics,
        onCheckedChange = { state.setShowLyrics(it) }
    )
    if (look.lyrics) {
        LabeledSlider(
            label = stringRes(R.string.lyric_offset_label),
            value = look.lyricOffset,
            valueText = lyricOffsetText(look.lyricOffset),
            onChange = { state.setLyricOffset(it) },
            onChangeFinished = { state.setLyricOffset(it) },
            range = WidgetPrefs.LYRIC_OFFSET_RANGE,
            modifier = Modifier.padding(top = 10.dp)
        )
        Text(
            stringRes(R.string.lyric_offset_hint),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 6.dp, top = 2.dp)
        )
        TextButton(
            onClick = { state.reloadLyrics() },
            modifier = Modifier.padding(top = 2.dp)
        ) {
            Text(stringRes(R.string.lyrics_reload))
        }
    }
    // v3.3: ラボにあった「歌詞の指定」を、この「表示」カードの歌詞の設定へ移した。
    // 登録画面は行をタップして開く（カードをごちゃつかせないため）。
    LyricsPinRow(state)
}

/**
 * v3.3: 「歌詞の指定（〇件）」の行。タップで登録画面（[Route.LYRICS_PIN]）を開く。
 *
 * 件数は画面へ戻ってきたときに数え直す（[AppState.route] と [AppState.revision] が
 * 変わったときだけ JSON を読み直す。スクロールのたびには読まない）。
 */
@Composable
private fun LyricsPinRow(state: AppState) {
    val context = LocalContext.current
    val pins = remember(state.route, state.revision) { LyricsPin.all(context) }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .clip(RoundedCornerShape(18.dp))
            .clickable { state.open(Route.LYRICS_PIN) }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                stringRes(R.string.lyrics_pin_row_label, pins.size),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                stringRes(R.string.lyrics_pin_subtitle),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Icon(
            painter = painterResource(R.drawable.ic_chevron_down),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp).graphicsLayer { rotationZ = -90f }
        )
    }
}

/** v3.2-bate2: 「+0.3 秒」のような表示（0 のときも符号を付けて向きを分かりやすく）。 */
private fun lyricOffsetText(tenths: Int): String {
    val seconds = tenths / 10.0
    val sign = if (seconds > 0) "+" else if (seconds < 0) "−" else "±"
    return sign + String.format(java.util.Locale.JAPAN, "%.1f", kotlin.math.abs(seconds)) + " 秒"
}

// ------------------------------------------------------ One UI: デザイン --//

/**
 * v3.2-bate9: One UI の「デザイン」カード（並びの1番上）。
 *
 * 背景の種類（標準 / ジャケ写ぼかし）と、ガラスの色（自動 / 黒 / 白）だけ。
 * v3.2-bate13: 「形」は廃止した（常に標準）。濃さ・ぼかし・フチは
 * [OneUiGlassCard]（カード名は「質感」）にある。
 */
@Composable
private fun OneUiDesignCard(
    state: AppState,
    look: Look,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    val summary = buildString {
        append(if (look.bgAlbum) stringRes(R.string.bg_album) else stringRes(R.string.bg_standard))
        append(" ・ ").append(state.glassToneLabel(look.glassTone))
    }
    ExpandableCard(
        title = stringRes(R.string.design_card_title),
        summary = summary,
        expanded = expanded,
        onToggle = onToggle,
        modifier = Modifier.padding(top = 10.dp)
    ) {
        Text(
            stringRes(R.string.bg_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 8.dp, bottom = 4.dp)
        )
        SegmentGroup(
            options = listOf(
                SegmentOption(
                    WidgetPrefs.BG_TRANSLUCENT,
                    stringRes(R.string.bg_standard),
                    leading = { StandardSwatch() }
                ),
                SegmentOption(
                    WidgetPrefs.BG_ALBUM,
                    stringRes(R.string.bg_album),
                    leading = { AlbumSwatch() }
                )
            ),
            selected = look.bgMode,
            onSelect = { state.setBgMode(it) }
        )
        Spacer(Modifier.height(12.dp))
        Text(
            stringRes(R.string.glass_tone_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 8.dp, bottom = 4.dp)
        )
        SegmentGroup(
            options = listOf(
                SegmentOption(
                    GlassStyle.TONE_AUTO,
                    stringRes(R.string.glass_auto),
                    leading = {
                        GlassSwatch(
                            Brush.linearGradient(listOf(Color(0xFF2A2B31), Color(0xFFF2F3F5))),
                            ring = true
                        )
                    }
                ),
                SegmentOption(
                    GlassStyle.TONE_BLACK,
                    stringRes(R.string.tone_black),
                    leading = {
                        GlassSwatch(
                            Brush.linearGradient(listOf(Color(0xFF3A3D44), Color(0xFF14151A))),
                            ring = true
                        )
                    }
                ),
                SegmentOption(
                    GlassStyle.TONE_WHITE,
                    stringRes(R.string.tone_white),
                    leading = {
                        GlassSwatch(
                            Brush.linearGradient(listOf(Color(0xFFFFFFFF), Color(0xFFD9DCE2))),
                            ring = true
                        )
                    }
                )
            ),
            selected = look.glassTone,
            onSelect = { state.setOneUiTone(it) }
        )
        // v3.3-beta2: 2×2 の「下部グラデーション」は、独立したカードをやめて
        // ここにまとめた（「デザイン」と項目が重なって見えていたため）。
        if (state.sizeIndex == TWO_BY_TWO_INDEX) {
            val gradientMode = remember(state.revision) { state.stockGradient() }
            Spacer(Modifier.height(14.dp))
            Text(
                stringRes(R.string.stock_gradient_title),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp, bottom = 4.dp)
            )
            Text(
                stringRes(R.string.stock_gradient_in_design_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp, bottom = 6.dp)
            )
            StockGradientControls(state, gradientMode)
        }
    }
}

/**
 * v3.2-bate9: One UI の「ガラス・ぼかし」カード。
 *
 * 質感（ガラス / フラット）・濃さ・フチ線・彩度・ぼかし具合。
 * 背景そのもの（標準 / ジャケ写）はデザインカードにある。
 */
@Composable
private fun OneUiGlassCard(
    state: AppState,
    look: Look,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    val alphaText = state.liveAlphaPercent?.let { "$it%" }
        ?: stringRes(R.string.alpha_value_format, look.alpha)
    val saturationPercent = state.liveSaturationPercent ?: look.saturation
    val saturationText = stringRes(R.string.alpha_value_format, saturationPercent)
    val summary = state.glassSummary() +
        (if (look.rim && look.glassTexture == GlassStyle.TEXTURE_GLASS) {
            " ・ " + stringRes(R.string.glass_rim_label)
        } else {
            ""
        })
    ExpandableCard(
        title = stringRes(R.string.texture_card_title),
        summary = summary,
        expanded = expanded,
        onToggle = onToggle,
        modifier = Modifier.padding(top = 10.dp)
    ) {
        // v2.1-beta3.0.4: 「質感」はガラス / フラットの2択。
        Text(
            stringRes(R.string.glass_texture_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 8.dp, top = 2.dp, bottom = 4.dp)
        )
        SegmentGroup(
            options = listOf(
                SegmentOption(
                    GlassStyle.TEXTURE_GLASS,
                    stringRes(R.string.glass_texture_glass),
                    leading = {
                        GlassSwatch(
                            Brush.linearGradient(listOf(Color(0x66FFFFFF), Color(0x22FFFFFF))),
                            ring = true
                        )
                    }
                ),
                SegmentOption(
                    GlassStyle.TEXTURE_FLAT,
                    stringRes(R.string.glass_texture_flat),
                    leading = {
                        GlassSwatch(
                            Brush.linearGradient(listOf(Color(0xFFE9EAEE), Color(0xFFCFD2D8)))
                        )
                    }
                )
            ),
            selected = look.glassTexture,
            onSelect = { state.setGlassTexture(it) }
        )
        if (look.glassTexture == GlassStyle.TEXTURE_GLASS) {
            Spacer(Modifier.height(4.dp))
            SwitchRow(
                label = stringRes(R.string.glass_rim_label),
                checked = look.rim,
                onCheckedChange = { state.setRim(it) }
            )
        }
        Spacer(Modifier.height(10.dp))
        LabeledSlider(
            label = stringRes(R.string.alpha_label),
            value = state.liveAlphaPercent ?: look.alpha,
            valueText = alphaText,
            onChange = { percent ->
                state.touchPreview(WidgetPrefs.alphaForPercent(percent), percent)
            },
            onChangeFinished = { percent -> state.setAlpha(percent) },
            // v3.1-beta4: 100% を超えて 300% まで。
            range = WidgetPrefs.ALPHA_RANGE
        )
        // v2.1-beta5: ジャケットぼかしの彩度（0% = モノクロ、300% = ビビッド）。
        if (look.bgAlbum) {
            Spacer(Modifier.height(12.dp))
            LabeledSlider(
                label = stringRes(R.string.saturation_label),
                value = saturationPercent,
                valueText = saturationText,
                onChange = { percent -> state.touchSaturation(percent) },
                onChangeFinished = { percent -> state.setSaturation(percent) },
                range = WidgetPrefs.SATURATION_RANGE
            )
            // v3.2: ぼかし具合（0% = くっきり / 100% = 強ぼかし）。
            Spacer(Modifier.height(12.dp))
            LabeledSlider(
                label = stringRes(R.string.blur_label),
                value = state.liveBlurPercent ?: look.blur,
                valueText = stringRes(
                    R.string.alpha_value_format,
                    state.liveBlurPercent ?: look.blur
                ),
                onChange = { percent -> state.touchBlur(percent) },
                onChangeFinished = { percent -> state.setBlur(percent) },
                range = WidgetPrefs.BLUR_RANGE
            )
        }
    }
}

// ------------------------------------------------------------ Material 3 --

/**
 * v3.2-bate8: Material 3 の「デザイン」カード。
 *
 * 中身は **スタイル → 背景色 → テーマ色** だけ。ウィジェットの枠・ジャケ写の形・
 * ボタンの枠は独立した「形」カード（[M3ShapeCard]）へ移した。
 * 円形・レコードなどで効かない項目（背景）はこれまでどおり出さない。
 */
@Composable
internal fun M3DesignCard(
    state: AppState,
    look: Look,
    design: String,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    ExpandableCard(
        title = stringRes(R.string.design_card_title),
        summary = state.m3DesignLabel(look.design),
        expanded = expanded,
        onToggle = onToggle,
        modifier = Modifier.padding(top = 10.dp)
    ) {
        M3SectionLabel(stringRes(R.string.m3_style_label))
        M3DesignOptions(state, look)
        if (M3Design.showsBackground(design)) {
            Spacer(Modifier.height(12.dp))
            M3SectionLabel(stringRes(R.string.m3_bg_label))
            M3BackgroundOptions(state, look)
        }
        if (M3Design.showsFullCoverTitle(design)) {
            Spacer(Modifier.height(10.dp))
            SwitchRow(
                label = stringRes(R.string.full_cover_title_label),
                checked = look.fullCoverTitle,
                onCheckedChange = { state.setFullCoverTitle(it) }
            )
            // v3.3-beta3: 曲名の位置（左下 / 中央 / 右下）。曲名を出すときだけ。
            // v3.3: 縦並びの [SegmentGroup] から、「文字色（自動 / 白 / 黒）」と
            // 同じ横並び3択の [CompactSegment] に変えた（本人の指定。スクショ
            // 1000021874 と同じ見た目）。
            if (look.fullCoverTitle) {
                Spacer(Modifier.height(8.dp))
                M3SectionLabel(stringRes(R.string.full_cover_title_align_label))
                CompactSegment(
                    options = listOf(
                        WidgetPrefs.FULL_COVER_TITLE_LEFT to
                            stringRes(R.string.full_cover_title_align_left),
                        WidgetPrefs.FULL_COVER_TITLE_CENTER to
                            stringRes(R.string.full_cover_title_align_center),
                        WidgetPrefs.FULL_COVER_TITLE_RIGHT to
                            stringRes(R.string.full_cover_title_align_right)
                    ),
                    selected = look.fullCoverTitleAlign,
                    onSelect = { state.setFullCoverTitleAlign(it) }
                )
            }
            // v3.3: 枠で切り抜かず、ジャケット全体を表示する（既定 OFF）。
            // v3.3-beta7: 説明文は削除（本人の指定）。
            Spacer(Modifier.height(10.dp))
            SwitchRow(
                label = stringRes(R.string.full_cover_fit_all_label),
                checked = look.fullCoverFitAll,
                onCheckedChange = { state.setFullCoverFitAll(it) }
            )
            // v3.3-beta6: 四隅に少し透明な余白を入れて、ホーム画面の角丸で
            // 四角の角が丸められないようにする（既定 OFF）。
            // v3.3-beta7: ラベルを「少し小さく表示する」に変更し、説明文を削除。
            // 「ジャケット全体を表示」を ON にしたときだけ出す（枠で切り抜く設定では
            // 四隅の余白が意味を持たないため）。
            if (look.fullCoverFitAll) {
                Spacer(Modifier.height(10.dp))
                SwitchRow(
                    label = stringRes(R.string.full_cover_shrink_label),
                    checked = look.fullCoverShrink,
                    onCheckedChange = { state.setFullCoverShrink(it) }
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        M3SectionLabel(stringRes(R.string.m3_color_label))
        M3ColorOptions(state, look)
        RemoteColorPresetOptions(state, look)
    }
}

/**
 * v3.3-beta1: 外部設定（署名済み JSON）のカラープリセット。
 * 配信されているときだけ、テーマ色の下に選択肢を出す。
 */
@Composable
private fun RemoteColorPresetOptions(state: AppState, look: Look) {
    val presets = remember(state.revision, state.remoteVersion) { state.remoteColorPresets() }
    if (presets.isEmpty()) return
    Spacer(Modifier.height(12.dp))
    M3SectionLabel(stringRes(R.string.remote_available_colors))
    SegmentGroup(
        options = listOf(
            SegmentOption("", stringRes(R.string.remote_use_builtin))
        ) + presets.map { preset ->
            SegmentOption(
                preset.id,
                preset.name,
                leading = {
                    Box(
                        Modifier.size(22.dp).clip(CircleShape)
                            .background(Color(preset.backgroundColor ?: preset.accentColor ?: 0xFF6D4C9F.toInt()))
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                    )
                }
            )
        },
        selected = look.remoteColorPreset,
        onSelect = { state.setRemoteColorPreset(it) }
    )
}

/**
 * v3.2-bate8: Material 3 の「形」カード。
 *
 * ウィジェットの形（枠）・ジャケ写の形・ボタンの形（枠）をここにまとめる。
 * 円形・レコードは形を自分で決めるので、枠の項目は出さない。
 */
@Composable
internal fun M3ShapeCard(
    state: AppState,
    look: Look,
    design: String,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    ExpandableCard(
        title = stringRes(R.string.shape_card_title),
        summary = state.m3ContainerLabel(look.m3Container),
        expanded = expanded,
        onToggle = onToggle,
        modifier = Modifier.padding(top = 10.dp)
    ) {
        // v3.3-beta1: 参考スクショと同じ 5列のアイコングリッドに刷新。
        // 枠・ジャケット・ボタンの形を、35 種類のカタログから選ぶ。
        if (M3Design.showsShapeSettings(design)) {
            M3SectionLabel(stringRes(R.string.m3_container_label))
            M3ShapeGrid(selected = look.m3Container, onSelect = { state.setM3Container(it) })
            Spacer(Modifier.height(14.dp))
        }
        M3SectionLabel(stringRes(R.string.m3_art_label))
        M3ShapeGrid(selected = look.m3Art, onSelect = { state.setM3Art(it) })
        Spacer(Modifier.height(14.dp))
        M3SectionLabel(stringRes(R.string.m3_button_label))
        M3ShapeGrid(selected = look.m3Button, onSelect = { state.setM3Button(it) })
    }
}

@Composable
private fun M3SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 8.dp, bottom = 4.dp)
    )
}

@Composable
private fun M3DesignOptions(state: AppState, look: Look) {
    SegmentGroup(
        options = listOf(
            SegmentOption(M3Design.CLASSIC, stringRes(R.string.design_classic)),
            SegmentOption(M3Design.BLUR1, stringRes(R.string.design_blur1)),
            SegmentOption(M3Design.TWOTONE, stringRes(R.string.design_twotone)),
            SegmentOption(M3Design.CIRCLE, stringRes(R.string.design_circle)),
            SegmentOption(M3Design.CIRCLE_ART, stringRes(R.string.design_circle_art)),
            SegmentOption(M3Design.VINYL, stringRes(R.string.design_vinyl)),
            // v3.3-beta1: 試験的機能の「全面ジャケット」。
            SegmentOption(M3Design.FULL_COVER, stringRes(R.string.design_full_cover))
        ),
        selected = look.design,
        onSelect = { state.setM3Design(it) }
    )
    if (!M3Design.supports(look.design, previewWidthDp(state), state.sizeIndex >= 3)) {
        Text(
            stringRes(R.string.design_square_only),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 8.dp, top = 6.dp)
        )
    }
}

@Composable
private fun M3ColorOptions(state: AppState, look: Look) {
    SegmentGroup(
        options = listOf(
            SegmentOption(M3Style.COLOR_DYNAMIC, stringRes(R.string.m3_color_dynamic), leading = { M3Swatch(M3Style.COLOR_DYNAMIC) }),
            SegmentOption(M3Style.COLOR_AUTO, stringRes(R.string.m3_color_auto), leading = { M3Swatch(M3Style.COLOR_AUTO) }),
            SegmentOption(M3Style.COLOR_ALBUM, stringRes(R.string.m3_color_album), leading = { M3Swatch(M3Style.COLOR_ALBUM) }),
            SegmentOption(M3Style.COLOR_DARK, stringRes(R.string.m3_color_dark), leading = { M3Swatch(M3Style.COLOR_DARK) }),
            SegmentOption(M3Style.COLOR_LIGHT, stringRes(R.string.m3_color_light), leading = { M3Swatch(M3Style.COLOR_LIGHT) })
        ),
        selected = look.m3Color,
        onSelect = { state.setM3Color(it) }
    )
}

private fun previewWidthDp(state: AppState): Float = when (state.sizeIndex) {
    0, 3 -> 170f
    1, 4 -> 255f
    else -> 340f
}

@Composable
private fun M3BackgroundOptions(state: AppState, look: Look) {
    SegmentGroup(
        // 「ぼかし背景」は「ぼかし V1」と同じ見た目になるので外している。
        options = listOf(
            SegmentOption(M3Background.DYNAMIC, stringRes(R.string.m3_bg_dynamic),
                leading = { M3Swatch(M3Style.COLOR_DYNAMIC) }),
            SegmentOption(M3Background.ALBUM, stringRes(R.string.m3_bg_album),
                leading = { M3Swatch(M3Style.COLOR_ALBUM) }),
            SegmentOption(M3Background.TWOTONE, stringRes(R.string.m3_bg_twotone),
                leading = { AlbumSwatch() }),
            SegmentOption(M3Background.NONE, stringRes(R.string.m3_bg_none),
                leading = { GlassSwatch(Brush.linearGradient(listOf(Color(0x22FFFFFF), Color(0x08FFFFFF))), ring = true) }),
            SegmentOption(M3Background.MANUAL, stringRes(R.string.m3_bg_manual),
                leading = {
                    Box(
                        Modifier.size(22.dp).clip(CircleShape)
                            .background(Color(look.m3Manual))
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                    )
                })
        ),
        selected = look.m3Bg,
        onSelect = { state.setM3BgSource(it) }
    )
    Text(
        stringRes(R.string.m3_bg_hint),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 8.dp, top = 6.dp)
    )

    if (look.m3Bg == M3Background.MANUAL) {
        val rgb = listOf((look.m3Manual shr 16) and 0xFF, (look.m3Manual shr 8) and 0xFF, look.m3Manual and 0xFF)
        var r by remember(rgb) { mutableIntStateOf(rgb[0]) }
        var g by remember(rgb) { mutableIntStateOf(rgb[1]) }
        var b by remember(rgb) { mutableIntStateOf(rgb[2]) }
        Spacer(Modifier.height(10.dp))
        M3RgbSlider(label = stringRes(R.string.rgb_r), value = r) {
            r = it; state.setM3ManualColor(r, g, b)
        }
        M3RgbSlider(label = stringRes(R.string.rgb_g), value = g) {
            g = it; state.setM3ManualColor(r, g, b)
        }
        M3RgbSlider(label = stringRes(R.string.rgb_b), value = b) {
            b = it; state.setM3ManualColor(r, g, b)
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(30.dp).clip(CircleShape)
                    .background(Color(r, g, b))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
            )
            Spacer(Modifier.width(12.dp))
            Text(
                String.format("#%02X%02X%02X", r, g, b),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun M3RgbSlider(label: String, value: Int, onChange: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            Text(
                value.toString(),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
        }
        androidx.compose.material3.Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.toInt()) },
            valueRange = 0f..255f,
            steps = 254
        )
    }
}

// ------------------------------------------------------------- 小さな見本 --

/**
 * v3.2: 3択までの短い選択肢を、横一列の小さなチップで選ぶ。
 *
 * [SegmentGroup] は1行 54dp の縦並びなので、文字色・切り替えのような短い
 * 3択が 3 行ぶんの高さを占めてしまう。ここでは 44dp の横並びにして、
 * 「項目をごちゃつかせない」ようにしている。
 */
@Composable
private fun CompactSegment(
    options: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit
) {
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        options.forEach { (value, label) ->
            val isSelected = value == selected
            val bg by androidx.compose.animation.animateColorAsState(
                if (isSelected) MaterialTheme.colorScheme.secondaryContainer
                else MaterialTheme.colorScheme.surfaceContainerHighest,
                label = "compactSegmentBg"
            )
            Box(
                Modifier
                    .weight(1f)
                    .height(44.dp)
                    .clip(RoundedCornerShape(15.dp))
                    .background(bg)
                    .clickable { onSelect(value) },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (isSelected) MaterialTheme.colorScheme.onSecondaryContainer
                    else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun StandardSwatch() {
    Box(
        Modifier
            .size(22.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(7.dp))
    )
}

@Composable
private fun AlbumSwatch() {
    Box(
        Modifier
            .size(22.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(
                Brush.linearGradient(
                    listOf(
                        MaterialTheme.colorScheme.primary,
                        MaterialTheme.colorScheme.tertiary,
                        MaterialTheme.colorScheme.secondary
                    )
                )
            )
    )
}

@Composable
private fun GlassSwatch(brush: Brush, ring: Boolean = false) {
    Box(
        Modifier
            .size(22.dp)
            .clip(CircleShape)
            .background(brush)
            .then(
                if (ring) Modifier.border(1.dp, Color.White.copy(alpha = 0.55f), CircleShape) else Modifier
            )
    )
}

@Composable
private fun M3Swatch(kind: String) {
    val scheme = MaterialTheme.colorScheme
    val brush = when (kind) {
        M3Style.COLOR_DYNAMIC -> Brush.sweepGradient(
            listOf(scheme.primary, scheme.tertiary, scheme.secondary, scheme.primary)
        )

        M3Style.COLOR_AUTO -> Brush.linearGradient(listOf(Color(0xFFF2F3F5), Color(0xFF1B1C20)))
        M3Style.COLOR_ALBUM -> Brush.linearGradient(listOf(scheme.primaryContainer, scheme.tertiaryContainer))
        M3Style.COLOR_DARK -> Brush.linearGradient(listOf(Color(0xFF2A2B31), Color(0xFF121316)))
        else -> Brush.linearGradient(listOf(Color(0xFFFFFFFF), Color(0xFFE6E7EA)))
    }
    Box(Modifier.size(22.dp).clip(CircleShape).background(brush))
}

@Composable
private fun ShapeIcon(res: Int) {
    Icon(
        painter = painterResource(res),
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(22.dp)
    )
}


/**
 * v3.3: 外部設定（`config.json` + `config.sig`）で配信するお知らせ。
 *
 * 未読のお知らせがあるときだけ出す。APK を更新せずに、運営からの連絡
 * （不具合のお知らせ・新しい版の案内など）を届けるためのもの。
 *
 * - 範囲外をタップしても閉じない（誤操作で読み逃さない）。
 * - 戻るジェスチャーでは、このダイアログだけを閉じる（既読にする）。
 * - v3.3: 本文中のリンクも「詳細を見る」も、ブラウザを開くだけで、
 *   ダイアログは閉じず既読にもしない（続けて複数のリンクを開ける）。
 *   既読になって閉じるのは「閉じる」・戻る（`state.dismissAnnouncement()`）だけ。
 * - [blocked] が true の間（強制アップデート・更新のお知らせ・起動時の
 *   「更新しました」・at Music の引き継ぎが先に出ている間）は重ねて出さない。
 *   閉じたあとに画面が更新されると、まだ未読なら出す。
 */
@Composable
fun AnnouncementDialog(state: AppState, blocked: Boolean) {
    val announcement = state.announcement ?: return
    if (blocked) return
    BackHandler { state.dismissAnnouncement() }
    val url = AnnouncementGate.safeUrl(announcement.url)
    // v3.3（レビュー指摘3）: 本文中の https の URL もタップで開ける。
    // リンクにするのは [AnnouncementGate.safeUrl] を通るもの（https かつ
    // github.com / www.github.com）だけ。http・別ドメイン・偽装は本文の文字のまま。
    // v3.3: 開いてもダイアログは閉じず、既読にもしない（[AppState.openAnnouncementUrl]）。
    val linkColor = MaterialTheme.colorScheme.primary
    val body = remember(announcement.body, linkColor) {
        AnnouncementGate.annotatedBody(
            body = announcement.body,
            linkColor = linkColor,
            onLink = { target -> state.openAnnouncementUrl(target) }
        )
    }
    AlertDialog(
        onDismissRequest = { state.dismissAnnouncement() },
        // v3.3: 範囲外のタップでは閉じない（他のポップアップと同じ）。
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(announcement.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        },
        confirmButton = {
            if (url != null) {
                // v3.3: 開くだけで、ダイアログは閉じず既読にもしない。
                TextButton(onClick = { state.openAnnouncement() }) {
                    Text(announcement.urlLabel ?: stringRes(R.string.announcement_open))
                }
            } else {
                TextButton(onClick = { state.dismissAnnouncement() }) {
                    Text(stringRes(R.string.announcement_close))
                }
            }
        },
        dismissButton = if (url != null) {
            {
                TextButton(onClick = { state.dismissAnnouncement() }) {
                    Text(stringRes(R.string.announcement_close))
                }
            }
        } else {
            null
        }
    )
}
