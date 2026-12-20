package com.musicwidget.app

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * v4.0-beta1.0: デザインタブの統合。
 *
 * - これまでの大きな「One UI / Material 3」切替（[StyleSwitch]）をやめ、
 *   同じ場所を「デザイン / カスタム（Coming soon…）」の切替にする。
 * - 「デザイン」側の先頭に、M3 系と One UI 系をまとめた1つのデザイン選択カードを置く。
 *   カードの中で「M3 / Others」に分類する。
 *     - M3     : 標準（M3 Expressive）・ぼかし・2色グラデーション
 *     - Others : One UI 標準・One UI ジャケットぼかし・円形・円形（丸ジャケ）・
 *                レコード・全面ジャケット
 * - 選んだデザインの系統（M3 / One UI）によって、下に出す設定カードを切り替える
 *   （既存のアコーディオンカードの構成・見た目はそのまま）。
 * - 「カスタム」側は v4.0-beta1.0 では「Coming soon」の案内だけ。
 */

internal const val DESIGN_MODE_DESIGN = "design"
internal const val DESIGN_MODE_CUSTOM = "custom"

internal const val DESIGN_GROUP_M3 = "m3"
internal const val DESIGN_GROUP_OTHERS = "others"

/** デザイン選択カードの1項目。 */
internal data class DesignChoice(
    val id: String,
    val labelRes: Int,
    val group: String,
    val style: WidgetUpdater.Style,
    val m3Design: String? = null,
    val oneUiBg: String? = null
)

internal val DESIGN_CHOICES_M3 = listOf(
    DesignChoice("m3_classic", R.string.design_choice_m3_classic, DESIGN_GROUP_M3, WidgetUpdater.Style.M3, m3Design = M3Design.CLASSIC),
    DesignChoice("m3_blur1", R.string.design_blur1, DESIGN_GROUP_M3, WidgetUpdater.Style.M3, m3Design = M3Design.BLUR1),
    DesignChoice("m3_twotone", R.string.design_twotone, DESIGN_GROUP_M3, WidgetUpdater.Style.M3, m3Design = M3Design.TWOTONE)
)

internal val DESIGN_CHOICES_OTHERS = listOf(
    DesignChoice("oneui_standard", R.string.design_choice_oneui_standard, DESIGN_GROUP_OTHERS, WidgetUpdater.Style.ONE_UI, oneUiBg = WidgetPrefs.BG_TRANSLUCENT),
    DesignChoice("oneui_album", R.string.design_choice_oneui_album, DESIGN_GROUP_OTHERS, WidgetUpdater.Style.ONE_UI, oneUiBg = WidgetPrefs.BG_ALBUM),
    DesignChoice("m3_circle", R.string.design_circle, DESIGN_GROUP_OTHERS, WidgetUpdater.Style.M3, m3Design = M3Design.CIRCLE),
    DesignChoice("m3_circle_art", R.string.design_circle_art, DESIGN_GROUP_OTHERS, WidgetUpdater.Style.M3, m3Design = M3Design.CIRCLE_ART),
    DesignChoice("m3_vinyl", R.string.design_vinyl, DESIGN_GROUP_OTHERS, WidgetUpdater.Style.M3, m3Design = M3Design.VINYL),
    DesignChoice("m3_full_cover", R.string.design_full_cover, DESIGN_GROUP_OTHERS, WidgetUpdater.Style.M3, m3Design = M3Design.FULL_COVER)
)

/** いまの選択（系統 + M3 デザイン / One UI の背景）に対応する項目の id。 */
internal fun selectedDesignChoiceId(
    style: WidgetUpdater.Style,
    m3DesignValue: String,
    oneUiBgMode: String
): String {
    if (style == WidgetUpdater.Style.ONE_UI) {
        return if (oneUiBgMode == WidgetPrefs.BG_ALBUM) "oneui_album" else "oneui_standard"
    }
    val normalized = M3Design.normalize(m3DesignValue)
    for (choice in DESIGN_CHOICES_M3 + DESIGN_CHOICES_OTHERS) {
        if (choice.style == WidgetUpdater.Style.M3 && choice.m3Design == normalized) return choice.id
    }
    // 未知の値は標準（M3）として扱う。
    return "m3_classic"
}

/**
 * v4.0-beta1.0: PreviewControls の左側に置く「デザイン / カスタム」の切り替え。
 *
 * 見た目は従来の [StyleSwitch]（高さ 48dp・surfaceContainerHigh のピル・
 * 選んだ側が primary でぬるっと横へ動く）をそのまま引き継ぐ。
 */
@Composable
internal fun DesignModeSwitch(
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val design = selected != DESIGN_MODE_CUSTOM
    Box(
        modifier
            .height(48.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(4.dp)
    ) {
        val gap = 4.dp
        val pillWidthFraction = 0.56f
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
            val available = (maxWidth - gap).coerceAtLeast(0.dp)
            val firstWidth = available * (1f - pillWidthFraction)
            val secondWidth = available - firstWidth
            val pillWidth by animateDpAsState(
                targetValue = if (design) firstWidth else secondWidth,
                animationSpec = ExpressiveMotion.defaultSpatialSpec(),
                label = "designModePillWidth"
            )
            val pillOffset by animateDpAsState(
                targetValue = if (design) 0.dp else firstWidth + gap,
                animationSpec = ExpressiveMotion.defaultSpatialSpec(),
                label = "designModePillOffset"
            )
            Box(
                Modifier
                    .padding(start = pillOffset)
                    .width(pillWidth)
                    .height(40.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
            )
            Row(
                Modifier.fillMaxWidth().height(40.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                DesignModeItem(
                    label = stringRes(R.string.design_mode_design),
                    caption = null,
                    selected = design,
                    width = firstWidth,
                    onClick = { onSelect(DESIGN_MODE_DESIGN) }
                )
                Spacer(Modifier.width(gap))
                DesignModeItem(
                    label = stringRes(R.string.design_mode_custom),
                    caption = stringRes(R.string.design_coming_soon_short),
                    selected = !design,
                    width = secondWidth,
                    onClick = { onSelect(DESIGN_MODE_CUSTOM) }
                )
            }
        }
    }
}

@Composable
private fun DesignModeItem(
    label: String,
    caption: String?,
    selected: Boolean,
    width: androidx.compose.ui.unit.Dp,
    onClick: () -> Unit
) {
    val ink by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.onPrimary
        else MaterialTheme.colorScheme.onSurfaceVariant,
        label = "designModeInk"
    )
    Box(
        modifier = Modifier
            .width(width)
            .height(40.dp)
            .clip(CircleShape)
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = ink,
                maxLines = 1
            )
            if (caption != null) {
                Text(
                    caption,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (selected) ink.copy(alpha = 0.85f)
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/** v4.0-beta1.0: デザイン選択カード（M3 / Others の分類つき）。 */
@Composable
internal fun DesignPickerCard(state: AppState, look: Look) {
    var group by remember { mutableStateOf(DESIGN_GROUP_M3) }
    val selectedId = selectedDesignChoiceId(state.style, look.design, look.bgMode)
    // いま選んでいるデザインが属する分類を最初は開く。
    remember(selectedId) {
        val owner = (DESIGN_CHOICES_M3 + DESIGN_CHOICES_OTHERS).firstOrNull { it.id == selectedId }
        if (owner != null && owner.group != group) group = owner.group
        selectedId
    }
    val current = (DESIGN_CHOICES_M3 + DESIGN_CHOICES_OTHERS).firstOrNull { it.id == selectedId }
    Surface(
        modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 16.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        stringRes(R.string.design_picker_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        current?.let { stringRes(it.labelRes) } ?: "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            // 分類タブ（M3 / Others）。既存の CompactSegment と同じ見た目の横並び。
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                GroupTab(
                    label = stringRes(R.string.design_group_m3),
                    selected = group == DESIGN_GROUP_M3,
                    modifier = Modifier.weight(1f)
                ) { group = DESIGN_GROUP_M3 }
                GroupTab(
                    label = stringRes(R.string.design_group_others),
                    selected = group == DESIGN_GROUP_OTHERS,
                    modifier = Modifier.weight(1f)
                ) { group = DESIGN_GROUP_OTHERS }
            }
            Spacer(Modifier.height(10.dp))
            val choices = if (group == DESIGN_GROUP_M3) DESIGN_CHOICES_M3 else DESIGN_CHOICES_OTHERS
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (row in choices.chunked(3)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        for (choice in row) {
                            DesignChoiceTile(
                                choice = choice,
                                selected = choice.id == selectedId,
                                modifier = Modifier.weight(1f)
                            ) {
                                if (choice.style == WidgetUpdater.Style.ONE_UI) {
                                    state.selectOneUiDesign(choice.oneUiBg ?: WidgetPrefs.BG_TRANSLUCENT)
                                } else {
                                    state.selectM3Design(choice.m3Design ?: M3Design.CLASSIC)
                                }
                            }
                        }
                        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun GroupTab(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val bg by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.secondaryContainer
        else MaterialTheme.colorScheme.surfaceContainerHighest,
        label = "designGroupBg"
    )
    Box(
        modifier
            .height(40.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer
            else MaterialTheme.colorScheme.onSurface,
            maxLines = 1
        )
    }
}

@Composable
private fun DesignChoiceTile(
    choice: DesignChoice,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val bg by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.secondaryContainer
        else MaterialTheme.colorScheme.surfaceContainerHighest,
        label = "designTileBg"
    )
    val ink = if (selected) MaterialTheme.colorScheme.onSecondaryContainer
    else MaterialTheme.colorScheme.onSurface
    Column(
        modifier
            .height(92.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(bg)
            .then(
                if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(20.dp))
                else Modifier
            )
            .clickable { onClick() }
            .padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        DesignChoiceBadge(choice)
        Spacer(Modifier.height(6.dp))
        Text(
            stringRes(choice.labelRes),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = ink,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** デザインの小さな見本（ジャケ写の形と色の雰囲気だけを表す）。 */
@Composable
private fun DesignChoiceBadge(choice: DesignChoice) {
    val scheme = MaterialTheme.colorScheme
    val gradient = Brush.linearGradient(
        listOf(scheme.primary, scheme.tertiary, scheme.secondary)
    )
    val id = choice.id
    if (id == "m3_circle") {
        Box(Modifier.size(34.dp).clip(CircleShape).background(gradient))
    } else if (id == "m3_vinyl") {
        Box(
            Modifier.size(34.dp).clip(CircleShape).background(Color(0xFF1B1B1F)),
            contentAlignment = Alignment.Center
        ) {
            Box(Modifier.size(12.dp).clip(CircleShape).background(gradient))
        }
    } else if (id == "m3_full_cover") {
        Box(Modifier.size(34.dp).clip(RoundedCornerShape(9.dp)).background(gradient))
    } else if (choice.style == WidgetUpdater.Style.ONE_UI) {
        val shape = if (id == "oneui_album") RoundedCornerShape(12.dp) else RoundedCornerShape(17.dp)
        Box(
            Modifier.size(34.dp).clip(shape).background(
                if (id == "oneui_album") {
                    Brush.linearGradient(listOf(scheme.surfaceVariant, scheme.primary))
                } else {
                    Brush.linearGradient(listOf(scheme.surfaceVariant, scheme.surfaceContainerHighest))
                }
            ),
            contentAlignment = Alignment.Center
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                Box(Modifier.size(5.dp).clip(CircleShape).background(scheme.onSurfaceVariant))
                Box(Modifier.size(5.dp).clip(CircleShape).background(scheme.primary))
                Box(Modifier.size(5.dp).clip(CircleShape).background(scheme.onSurfaceVariant))
            }
        }
    } else {
        // M3 標準 / ぼかし / 2色。
        val shape = RoundedCornerShape(10.dp)
        Box(
            Modifier.size(34.dp).clip(shape).background(
                if (id == "m3_twotone") Brush.linearGradient(listOf(scheme.primary, scheme.tertiary))
                else gradient
            ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_music_note),
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.9f),
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

/** v4.0-beta1.0: 「カスタム」側の中身（v4.0-beta1.0 では Coming soon のみ）。 */
@Composable
internal fun CustomDesignComingSoon() {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                Modifier.size(56.dp).clip(CircleShape)
                    .background(MaterialTheme.colorScheme.secondaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_add),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(26.dp)
                )
            }
            Spacer(Modifier.height(14.dp))
            Text(
                stringRes(R.string.design_custom_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(8.dp))
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Text(
                    stringRes(R.string.design_coming_soon),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(
                stringRes(R.string.design_custom_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}
