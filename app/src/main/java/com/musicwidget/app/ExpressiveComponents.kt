package com.musicwidget.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp


/*
 * v2.1-beta3: M3 Expressive の部品。
 *
 *  - 2dp の隙間で「上端大丸・中・下端大丸」になるセグメントリスト
 *  - スプリングでぬるっと開くアコーディオンカード
 *  - 3タブの下部バー（[MainTabBar]）
 *
 * バネは ComposeTheme.kt の [ExpressiveMotion]（1.5.0 の MotionScheme.expressive()
 * と同じ値）を使う。material3 1.4.0 では MotionScheme が internal のため。
 *
 * v4.0-beta0.0: 旧「もふボタン」「フローティング島」「サイズチップ」は
 * 3タブ下部バー刷新（v3.2-bate6）で使われなくなっていたため削除した。
 */
// ---------------------------------------------------------- 3タブの下部バー --

/**
 * v3.2-bate6: 下部の3タブ（デザイン / Music Now / 設定）。
 *
 * 選んでいるタブだけが横に伸びてラベルを出す（Nowbar Hub と同じ硬めのバネ）。
 * 設定は歯車ではなく「設定」タブそのもの。デザインタブの「＋」は、バーとは
 * 別の独立した FAB として右下に置く（[AppRoot]）。
 */
/**
 * v3.2-bate12: 下部タブバーの幅の決め方（テストできるよう純粋な計算にした）。
 *
 * 選ばれているタブを expanded に広げるが、残りの幅が足りなければ黙って詰める。
 * アイコン（22dp）は絶対に縮めない（[MainTabItem] は requiredSize(22.dp)）。
 */
internal object MainTabMetrics {

    /** 縮んだタブの幅（dp）。 */
    const val COLLAPSED_DP = 52f

    /** Row の内側余白（8dp × 2）。 */
    const val ROW_PADDING_DP = 16f

    /** タブ間の間隔（6dp × 2）。 */
    const val GAPS_DP = 12f

    /**
     * 選ばれているタブに使える幅（dp）。
     *
     * @param preferred 本来の幅（デザイン 116 / at Music 116 / 設定 104）
     * @param maxWidth バーに渡された最大幅（分からなければ Infinity）
     */
    fun expandedWidthDp(preferred: Float, maxWidth: Float): Float {
        if (!maxWidth.isFinite()) return preferred
        val room = maxWidth - ROW_PADDING_DP - GAPS_DP - COLLAPSED_DP * 2f
        return preferred.coerceAtMost(room).coerceAtLeast(COLLAPSED_DP)
    }
}

@Composable
fun MainTabBar(state: AppState, modifier: Modifier = Modifier) {
    // v3.2-bate12: 選ばれているタブの幅を「実際に空いている幅」から逆算する。
    //
    // これまでは Music Now のときに 132dp 固定で、360dp 幅の Galaxy S22 では
    // 「バーの領域 248dp −（16 + 12 + 52×2）= 116dp」しか残らないのに
    // 132dp を要求してしまうため、3つ目のタブが 16dp 押し込まれ、歯車アイコン
    // （22dp）が縮んでいた（実機報告「Music Now を開くと設定アイコンが小さくなる」）。
    val preferred = when (state.tab) {
        MainTab.DESIGN -> 116.dp
        // v3.2-bate13: 「Music Now」→「at Music」に短くなったので 132 → 116dp。
        // 右の丸ボタン（60dp + 余白）とは 12dp 以上あけて、絶対に重ならない。
        MainTab.MUSIC_NOW -> 116.dp
        MainTab.SETTINGS -> 104.dp
    }
    BoxWithConstraints(modifier) {
        val expanded = MainTabMetrics
            .expandedWidthDp(preferred.value, maxWidth.value)
            .dp

        Surface(
            // v3.2-bate8: 下の余白は BottomDock（AppRoot）がまとめて持つ。
            // ここで持つと「＋」と同じボトムラインに揃えられない。
            shape = RoundedCornerShape(34.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 4.dp,
            shadowElevation = 14.dp
        ) {
            Row(
                modifier = Modifier.padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                MainTabItem(
                    label = stringRes(R.string.tab_design),
                    iconRes = R.drawable.ic_palette,
                    selected = state.tab == MainTab.DESIGN,
                    expandedWidth = expanded
                ) { state.selectTab(MainTab.DESIGN) }
                MainTabItem(
                    label = stringRes(R.string.tab_music_now),
                    iconRes = R.drawable.ic_music_note,
                    selected = state.tab == MainTab.MUSIC_NOW,
                    expandedWidth = expanded
                ) { state.selectTab(MainTab.MUSIC_NOW) }
                MainTabItem(
                    label = stringRes(R.string.tab_settings),
                    iconRes = R.drawable.ic_settings,
                    selected = state.tab == MainTab.SETTINGS,
                    expandedWidth = expanded
                ) { state.selectTab(MainTab.SETTINGS) }
            }
        }
    }
}

@Composable
private fun MainTabItem(
    label: String,
    iconRes: Int,
    selected: Boolean,
    expandedWidth: Dp,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val width by animateDpAsState(
        targetValue = if (selected) expandedWidth else 52.dp,
        animationSpec = spring(dampingRatio = 0.64f, stiffness = 700f),
        label = "tabWidth"
    )
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = spring(dampingRatio = 0.60f, stiffness = 800f),
        label = "tabPress"
    )
    Surface(
        modifier = Modifier
            .width(width)
            .height(52.dp)
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .clip(CircleShape)
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                onClick = onClick
            ),
        shape = CircleShape,
        color = if (selected) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = if (selected) MaterialTheme.colorScheme.onPrimary
        else MaterialTheme.colorScheme.onSurfaceVariant
    ) {
        Box(contentAlignment = Alignment.Center) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = label,
                    // v3.2-bate12: 幅が足りない端末でもアイコンは絶対に縮めない
                    // （requiredSize は親の制約を無視して 22dp を保つ）。
                    modifier = Modifier.requiredSize(22.dp)
                )
                AnimatedVisibility(
                    visible = selected,
                    enter = fadeIn(tween(180)),
                    exit = fadeOut(tween(120))
                ) {
                    Row {
                        Spacer(Modifier.width(7.dp))
                        Text(
                            label,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            // v3.2-bate12: 狭い端末ではラベルだけを「…」で詰める
                            // （アイコン 22dp は requiredSize で守る）。
                            overflow = TextOverflow.Ellipsis,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

// ------------------------------------------------------------- セグメントリスト --

/** セグメントリストの1項目。[leading] は色見本や形の見本。 */
data class SegmentOption(
    val value: String,
    val label: String,
    val caption: String? = null,
    val leading: (@Composable () -> Unit)? = null
)

/**
 * セグメントリストの角丸（dp、topStart / topEnd / bottomStart / bottomEnd）。
 *
 * 上端の行は上だけ大きく（26dp）、下端の行は下だけ大きく、中は 10dp。
 * [inflate] は「選択中」の度合い（0〜1）。選んだ行だけ内側の角が
 * 10dp → 20dp へふくらむ（外側の 26dp はそのまま）。バネで動かすので、
 * 選んだ行が「むにっ」と丸くなる。
 */
internal fun segmentCorners(index: Int, count: Int, inflate: Float): FloatArray {
    val big = 26f
    val small = 10f
    val mid = 20f
    val t = inflate.coerceIn(0f, 1f)
    fun roll(base: Float) = if (base >= mid) base else base + (mid - base) * t
    if (count <= 1) return floatArrayOf(big, big, big, big)
    val top = if (index == 0) big else small
    val bottom = if (index == count - 1) big else small
    return floatArrayOf(roll(top), roll(top), roll(bottom), roll(bottom))
}

/** 上端大丸・中は小丸・下端大丸の形（間は 2dp 空ける）。 */
fun segmentShape(index: Int, count: Int, inflate: Float = 0f): Shape {
    val corners = segmentCorners(index, count, inflate)
    return RoundedCornerShape(
        topStart = corners[0].dp,
        topEnd = corners[1].dp,
        bottomStart = corners[2].dp,
        bottomEnd = corners[3].dp
    )
}

/**
 * M3 Expressive のセグメントリスト。2dp の隙間で区切り、選んだ項目は
 * secondaryContainer で満たしてチェックを出す。
 */
@Composable
fun SegmentGroup(
    options: List<SegmentOption>,
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        options.forEachIndexed { index, option ->
            val isSelected = option.value == selected
            // 選択の変化を 0→1 のバネにして、角丸・背景・チェックの出方をそろえる。
            val morph by animateFloatAsState(
                targetValue = if (isSelected) 1f else 0f,
                animationSpec = ExpressiveMotion.defaultSpatialSpec(),
                label = "segmentMorph"
            )
            val interaction = remember { MutableInteractionSource() }
            val pressed by interaction.collectIsPressedAsState()
            val pressScale by animateFloatAsState(
                targetValue = if (pressed) 0.975f else 1f,
                animationSpec = ExpressiveMotion.pressSpec(),
                label = "segmentScale"
            )
            val bg by animateColorAsState(
                if (isSelected) MaterialTheme.colorScheme.secondaryContainer
                else MaterialTheme.colorScheme.surfaceContainerHighest,
                label = "segmentBg"
            )
            val ink by animateColorAsState(
                if (isSelected) MaterialTheme.colorScheme.onSecondaryContainer
                else MaterialTheme.colorScheme.onSurface,
                label = "segmentInk"
            )
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 54.dp)
                    .graphicsLayer {
                        scaleX = pressScale
                        scaleY = pressScale
                    }
                    .clip(segmentShape(index, options.size, morph))
                    .background(bg)
                    .clickable(interactionSource = interaction, indication = LocalIndication.current) {
                        onSelect(option.value)
                    }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                option.leading?.let {
                    Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) { it() }
                    Spacer(Modifier.width(14.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        option.label,
                        style = MaterialTheme.typography.bodyLarge,
                        color = ink,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    option.caption?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                // チェックは幅を確保したまま、出るときだけバネでふくらむ
                // （レイアウトが押し出されないので、切り替えがガタつかない）。
                Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                    androidx.compose.animation.AnimatedVisibility(
                        visible = isSelected,
                        enter = androidx.compose.animation.scaleIn(
                            initialScale = 0.3f,
                            animationSpec = ExpressiveMotion.pressSpec()
                        ) + androidx.compose.animation.fadeIn(ExpressiveMotion.fastEffectsSpec()),
                        exit = androidx.compose.animation.scaleOut(
                            targetScale = 0.5f,
                            animationSpec = ExpressiveMotion.fastEffectsSpec()
                        ) + androidx.compose.animation.fadeOut(ExpressiveMotion.fastEffectsSpec())
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_check),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}

// ------------------------------------------------------------ アコーディオン --

/** スプリングでぬるっと開くカード。閉じているときは今の値を1行で出す。 */
@Composable
fun ExpandableCard(
    title: String,
    summary: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    // シェブロンもバネで回す（少し行き過ぎてから戻る）。
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = 360f),
        label = "chevron"
    )
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.99f else 1f,
        animationSpec = ExpressiveMotion.pressSpec(),
        label = "cardScale"
    )
    Surface(
        // v2.1-beta3.0.3: animateContentSize と AnimatedVisibility の高さアニメーションを
        // 二重にかけていたため、開いた直後に中身が見切れていた。高さを動かすのは
        // AnimatedVisibility ひとつだけにして、外側はそれに追従させる。
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            },
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(interactionSource = interaction, indication = LocalIndication.current, onClick = onToggle)
                    .padding(start = 20.dp, end = 16.dp, top = 18.dp, bottom = 18.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Icon(
                    painter = painterResource(R.drawable.ic_chevron_down),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp).rotate(rotation)
                )
            }
            AnimatedVisibilityCompat(expanded) {
                Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 18.dp)) {
                    content()
                }
            }
        }
    }
}

@Composable
private fun AnimatedVisibilityCompat(visible: Boolean, content: @Composable () -> Unit) {
    androidx.compose.animation.AnimatedVisibility(
        visible = visible,
        enter = expandVertically(
            animationSpec = spring(dampingRatio = 0.72f, stiffness = 340f),
            expandFrom = Alignment.Top
        ) + fadeIn(ExpressiveMotion.defaultEffectsSpec()),
        exit = shrinkVertically(
            animationSpec = spring(dampingRatio = 0.9f, stiffness = 480f),
            shrinkTowards = Alignment.Top
        ) + fadeOut(ExpressiveMotion.fastEffectsSpec()),
        content = { content() }
    )
}

// ------------------------------------------------------------- 行・スイッチ --

/** ラベル＋スイッチの1行。 */
@Composable
fun SwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    hint: String? = null
) {
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            hint?.let {
                Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/**
 * v3.2-bate3: スライダーの「最後に触っていた値」。
 *
 * Material3 の Slider は値を持たない（呼び出し側の state が正）。素早く離すと、
 * onValueChangeFinished が呼ばれた時点の `value` が1つ前の目盛りのまま
 * 残っていることがあり、その値を保存すると「1目盛り前に戻る」ように見えた。
 * onValueChange で必ず最新値を控え、離した瞬間はそれを保存する。
 */
internal class SliderValueBuffer(initial: Int) {
    var latest: Int = initial
        private set

    fun onChanged(value: Int) {
        latest = value
    }

    /** 離したときに保存する値（引数の state は使わない）。 */
    @Suppress("UNUSED_PARAMETER")
    fun commit(valueFromState: Int): Int = latest

    /** 外から値が変わったとき（別の設定を読み直した等）は追従する。 */
    fun syncExternal(value: Int, dragging: Boolean) {
        if (!dragging) latest = value
    }
}

/** 濃さスライダー。0% = 透明、100% = 最大。 */
@Composable
fun LabeledSlider(
    label: String,
    value: Int,
    valueText: String,
    onChange: (Int) -> Unit,
    onChangeFinished: (Int) -> Unit,
    modifier: Modifier = Modifier,
    range: IntRange = 0..100
) {
    // v3.2-bate3: 素早く離しても最新値を保存する。
    val buffer = remember { SliderValueBuffer(value) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(value, dragging) {
        buffer.syncExternal(value, dragging)
    }
    Column(modifier.fillMaxWidth().padding(horizontal = 6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            Text(
                valueText,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Slider(
            value = value.toFloat(),
            onValueChange = {
                dragging = true
                val next = it.toInt()
                buffer.onChanged(next)
                onChange(next)
            },
            onValueChangeFinished = {
                onChangeFinished(buffer.commit(value))
                dragging = false
            },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = (range.last - range.first - 1).coerceAtLeast(0)
        )
    }
}

/** セクション見出し（カードの外）。 */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier = modifier.padding(start = 4.dp, top = 18.dp, bottom = 8.dp),
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/** 戻る矢印つきの見出し（詳細画面）。 */
@Composable
fun DetailHeader(title: String, onBack: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(60.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val backInteraction = remember { MutableInteractionSource() }
        val backPressed by backInteraction.collectIsPressedAsState()
        val backScale by animateFloatAsState(
            targetValue = if (backPressed) 0.88f else 1f,
            animationSpec = ExpressiveMotion.pressSpec(),
            label = "backScale"
        )
        Box(
            Modifier
                .size(44.dp)
                .graphicsLayer {
                    scaleX = backScale
                    scaleY = backScale
                }
                .clip(CircleShape)
                .clickable(interactionSource = backInteraction, indication = LocalIndication.current, onClick = onBack),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_arrow_back),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(24.dp)
            )
        }
        Spacer(Modifier.width(6.dp))
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

/** 通知アクセスの状態を示す小さなピル。 */
@Composable
fun StatusPill(granted: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val bg = if (granted) MaterialTheme.colorScheme.secondaryContainer
    else MaterialTheme.colorScheme.errorContainer
    val ink = if (granted) MaterialTheme.colorScheme.onSecondaryContainer
    else MaterialTheme.colorScheme.onErrorContainer
    val dot = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.95f else 1f,
        animationSpec = ExpressiveMotion.pressSpec(),
        label = "statusPillScale"
    )
    Row(
        modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .background(bg)
            .clickable(interactionSource = interaction, indication = LocalIndication.current, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
        Spacer(Modifier.width(6.dp))
        Text(
            stringRes(if (granted) R.string.status_short_granted else R.string.status_short_denied),
            style = MaterialTheme.typography.labelMedium,
            color = ink
        )
    }
}

/*
 * v2.1-beta3.0.2: 引数なしのときは「書式なし」の getString を使う。
 *
 *  - これまでは常に getString(id, *args)（Object... の書式つきオーバーロード）を
 *    呼んでいたため、args が空でも String.format が走っていた。
 *  - そのため "濃さ 0% で透明…"（bg_hint）のような % を含む引数なしの文字列が
 *    UnknownFormatConversionException: Conversion = 'で' で即クラッシュしていた。
 *  - いまは args が空なら getString(id) だけを呼ぶ。引数があるときだけ書式をかける。
 */
@Composable
fun stringRes(id: Int, vararg args: Any): String {
    val resources = androidx.compose.ui.platform.LocalContext.current.resources
    return resolveStringRes(
        id = id,
        args = args,
        raw = { resources.getString(it) },
        formatted = { target, values -> resources.getString(target, *values) }
    )
}

/**
 * stringRes の分岐そのもの。Compose を通さずにユニットテストできるよう切り出している。
 * args が空なら書式なしで読む（% を含む文字列を壊さない）。
 */
internal fun resolveStringRes(
    id: Int,
    args: Array<out Any>,
    raw: (Int) -> String,
    formatted: (Int, Array<out Any>) -> String
): String = if (args.isEmpty()) raw(id) else formatted(id, args)
