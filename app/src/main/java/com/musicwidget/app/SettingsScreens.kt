@file:OptIn(ExperimentalMaterial3Api::class)

package com.musicwidget.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * v2.2-beta 設定。
 *
 * 歯車 → **ModalBottomSheet**（ドラッグハンドルつき）でメニューを出し、
 * 項目を押すとシートが閉じながら **パララックス横スライド** で詳細画面へ。
 * 左上の戻る矢印（と端末の戻る）でメインに戻る。
 */
@Composable
fun SettingsSheet(state: AppState) {
    if (!state.sheetOpen) return
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()

    fun go(route: Route) {
        // 先に画面を進める: シートが下がりながら、奥で次の画面がスライドインする。
        state.open(route)
        scope.launch { sheetState.hide() }.invokeOnCompletion {
            if (!sheetState.isVisible) state.sheetOpen = false
        }
    }

    ModalBottomSheet(
        onDismissRequest = { state.sheetOpen = false },
        sheetState = sheetState,
        dragHandle = { BottomSheetDefaults.DragHandle() },
        // v2.1-beta3.0.4: シートは少しだけ明るいグレー（surfaceContainer）、
        // その上に「白い独立したカード」を並べる（参考画像のスタイル）。
        containerColor = MaterialTheme.colorScheme.surfaceContainer
    ) {
        // 端末の戻るでも、シートはバネで下がってから閉じる（パッと消さない）。
        BackHandler(enabled = true) {
            scope.launch { sheetState.hide() }.invokeOnCompletion {
                if (!sheetState.isVisible) state.sheetOpen = false
            }
        }
        val context = LocalContext.current
        val look = remember(state.revision, state.themeVersion) { Look.read(context) }
        Column(
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 30.dp)
        ) {
            Text(
                stringRes(R.string.settings_title),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(start = 8.dp, top = 8.dp, bottom = 18.dp)
            )

            // シートが上がってきたあと、カードが上からすこしずつ遅れて出てくる。
            var shown by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) { shown = true }
            // v3.2-bate9 と同じく、問い合わせは確認ダイアログを挟んでから開く。
            var confirmInquiry by remember { mutableStateOf(false) }

            // v3.2: 新しいバージョンが配信されているときだけ、最上位に
            // 「更新があります」を出す。最新・未確認・失敗のときは何も出さない
            // （元の先頭項目がそのまま先頭になる）。
            var showUpdateDialog by remember { mutableStateOf(false) }
            val availableUpdate = state.update
            val updateExtra = if (availableUpdate != null) 1 else 0
            if (availableUpdate != null) {
                SheetItem(
                    iconRes = R.drawable.ic_update_download,
                    title = stringRes(R.string.update_available_item),
                    subtitle = stringRes(
                        R.string.update_available_item_subtitle,
                        availableUpdate.versionName
                    ),
                    badge = SheetBadge.Update,
                    shown = shown,
                    index = 0
                ) { showUpdateDialog = true }
            }

            // v3.2-bate10: 設定タブと同じ「対応アプリ → アプリテーマ →
            // バグ報告・お問い合わせ → その他」の4項目に揃えた。
            SheetItem(
                iconRes = R.drawable.ic_apps,
                title = stringRes(R.string.players_label),
                subtitle = stringRes(R.string.sheet_players_subtitle) + " ・ ${look.players.size}/" +
                    NowPlaying.supportedPackages(state.activity).size,
                badge = SheetBadge.Players,
                shown = shown,
                index = updateExtra
            ) { go(Route.PLAYERS) }

            SheetItem(
                iconRes = R.drawable.ic_palette,
                title = stringRes(R.string.app_theme_label),
                subtitle = stringRes(R.string.sheet_theme_subtitle),
                badge = SheetBadge.Theme,
                shown = shown,
                index = 1 + updateExtra
            ) { go(Route.THEME) }

            // v4.0-beta1.0: 設定 > 言語。
            SheetItem(
                iconRes = R.drawable.ic_language,
                title = stringRes(R.string.language_title),
                subtitle = stringRes(R.string.language_sheet_subtitle),
                badge = SheetBadge.Theme,
                shown = shown,
                index = 2 + updateExtra
            ) { go(Route.LANGUAGE) }

            // v3.2-bate13: at Music の集計 ON / OFF を設定直下に追加。
            SheetItem(
                iconRes = R.drawable.ic_music_note,
                title = stringRes(R.string.at_music_label),
                subtitle = state.activity.getString(
                    R.string.at_music_collect_summary,
                    state.atMusicStateLabel()
                ),
                badge = SheetBadge.Theme,
                shown = shown,
                index = 3 + updateExtra
            ) { go(Route.AT_MUSIC) }

            SheetItem(
                iconRes = R.drawable.ic_mail,
                title = stringRes(R.string.inquiry_title),
                subtitle = stringRes(R.string.inquiry_subtitle),
                badge = SheetBadge.Inquiry,
                shown = shown,
                index = 4 + updateExtra
            ) { confirmInquiry = true }

            SheetItem(
                iconRes = R.drawable.ic_more,
                title = stringRes(R.string.misc_title),
                subtitle = null,
                badge = SheetBadge.Misc,
                shown = shown,
                index = 5 + updateExtra
            ) { go(Route.MISC) }

            // v3.2: 「更新があります」を押したら、既存の更新ダイアログ
            // （太字対応済みの要約・GitHub を開く）を出す。
            if (showUpdateDialog && availableUpdate != null) {
                UpdateAvailableDialog(
                    update = availableUpdate,
                    currentVersion = BuildConfig.VERSION_NAME,
                    onDismiss = { showUpdateDialog = false }
                )
            }

            if (confirmInquiry) {
                // v3.3-beta7: ダイアログ表示中の戻るジェスチャーで、シートごと閉じて
                // ホーム画面に戻らないよう、戻るはここで受ける（ダイアログだけ閉じる）。
                BackHandler { confirmInquiry = false }
                AlertDialog(
                    // v3.3: 範囲外をタップしても閉じない（誤操作で入力・確認を消さない）。
                    properties = DialogProperties(dismissOnClickOutside = false),
                    onDismissRequest = { confirmInquiry = false },
                    title = { Text(stringRes(R.string.inquiry_title)) },
                    text = { Text(stringRes(R.string.inquiry_confirm_message)) },
                    confirmButton = {
                        TextButton(onClick = {
                            confirmInquiry = false
                            state.openInquiry()
                        }) {
                            Text(stringRes(R.string.inquiry_confirm_open))
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { confirmInquiry = false }) {
                            Text(stringRes(R.string.reset_cancel))
                        }
                    }
                )
            }

            Spacer(Modifier.height(16.dp))
            Text(
                stringRes(R.string.settings_version, BuildConfig.VERSION_NAME),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp)
            )
        }
    }
}


/**
 * シートのカードの左に置く、パステルの丸バッジ。
 *
 * v2.1-beta3.0.4: 参考画像（天気アプリの設定）に合わせて、通常の4項目は
 * **ブルー → インディゴ → ラベンダー**の同系色のパステルで少しずつ色味を変え、
 * リセットだけは「危ない操作」と分かる淡い赤にした。
 */
enum class SheetBadge(val bg: Long, val ink: Long) {
    Theme(0xFFD8E6FF, 0xFF15305B), // 淡いブルー — アプリテーマ
    Prepare(0xFFD5DEFF, 0xFF1B2A66), // ブルー寄りのインディゴ — 準備
    Players(0xFFDCD8FF, 0xFF2A2670), // インディゴ寄りのラベンダー — 対応アプリ
    Usage(0xFFE7DBFF, 0xFF362068), // 淡いラベンダー — 使い方
    Misc(0xFFE3E0EC, 0xFF2C2937), // 淡いグレー — その他（v3.1.1）
    Reset(0xFFFDDBD7, 0xFF5B1411), // 淡いコーラル（赤系） — リセット
    Privacy(0xFFD9EDE6, 0xFF10453A), // 淡いミント — プライバシーポリシー（v3.1.1）
    Updates(0xFFE8E4D3, 0xFF413B1D), // 淡いサンド — 更新履歴（v3.1.1）
    Inquiry(0xFFD6EAF7, 0xFF0E3550), // 淡い水色 — バグ報告・お問い合わせ（v3.1.4 移植）
    Update(0xFFFFE2C2, 0xFF6B3400), // v3.2: 淡いアンバー — 更新があります
    Lab(0xFFE5E0F6, 0xFF2E2160) // v3.2.1: 淡いラベンダー — ラボ（試験的な機能）
}

/**
 * シートの1枚のカード。
 *
 * v2.1-beta3.0.4: 参考画像に合わせて、シートのグレーの上に **独立した白いカード**
 * を 10dp の隙間で並べる形にした。左にパステルの丸バッジ（濃いアイコン）、
 * 真ん中に大きめのタイトルと1行の薄いサブタイトル、右に「＞」。
 */
@Composable
internal fun SheetItem(
    iconRes: Int,
    title: String,
    subtitle: String? = null,
    badge: SheetBadge = SheetBadge.Theme,
    shown: Boolean = true,
    index: Int = 0,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.975f else 1f,
        animationSpec = ExpressiveMotion.pressSpec(),
        label = "sheetItemScale"
    )
    val chevron by animateFloatAsState(
        targetValue = if (pressed) -72f else -90f,
        animationSpec = ExpressiveMotion.pressSpec(),
        label = "sheetChevron"
    )
    // 押したときだけ、白いカードがほんのり沈む。
    val bg by animateColorAsState(
        targetValue = if (pressed) MaterialTheme.colorScheme.surfaceContainerHigh
        else MaterialTheme.colorScheme.surfaceContainerLowest,
        animationSpec = ExpressiveMotion.defaultEffectsSpec(),
        label = "sheetItemBg"
    )
    val badgeBg = Color(badge.bg)
    val badgeInk = Color(badge.ink)

    // 遅れて出てくる（0.04 秒ずつカスケード）。高さは変えないのでシートは伸びない。
    androidx.compose.animation.AnimatedVisibility(
        visible = shown,
        enter = fadeIn(animationSpec = tween(220, delayMillis = 40 * index)) +
            slideInVertically(animationSpec = tween(280, delayMillis = 40 * index)) { it / 4 }
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(vertical = 5.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .clip(RoundedCornerShape(24.dp))
                .background(bg)
                .clickable(
                    interactionSource = interaction,
                    indication = LocalIndication.current,
                    onClick = onClick
                )
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier
                    .size(50.dp)
                    .clip(CircleShape)
                    .background(badgeBg),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    tint = badgeInk,
                    modifier = Modifier.size(27.dp)
                )
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1
                )
                subtitle?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                    )
                }
            }
            Icon(
                painter = painterResource(R.drawable.ic_chevron_down),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp).graphicsLayer { rotationZ = chevron }
            )
        }
    }
}

/**
 * v3.3-beta2: シートの1枚のカード（右端がスイッチ）。
 *
 * 「外部設定」と同じ白いカード・同じパステルの丸バッジのまま、右端の「＞」を
 * スイッチにしたもの。ラボの「ベータ版に切り替え」で使う。
 */
@Composable
internal fun ToggleSheetItem(
    iconRes: Int,
    title: String,
    subtitle: String? = null,
    badge: SheetBadge = SheetBadge.Updates,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    index: Int = 0
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.975f else 1f,
        animationSpec = ExpressiveMotion.pressSpec(),
        label = "toggleSheetScale"
    )
    val bg by animateColorAsState(
        targetValue = if (pressed) MaterialTheme.colorScheme.surfaceContainerHigh
        else MaterialTheme.colorScheme.surfaceContainerLowest,
        animationSpec = ExpressiveMotion.defaultEffectsSpec(),
        label = "toggleSheetBg"
    )
    val badgeBg = Color(badge.bg)
    val badgeInk = Color(badge.ink)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(24.dp))
            .background(bg)
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                onClick = { onCheckedChange(!checked) }
            )
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(50.dp)
                .clip(CircleShape)
                .background(badgeBg),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = badgeInk,
                modifier = Modifier.size(27.dp)
            )
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1
            )
            subtitle?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

// --------------------------------------------------------------- 詳細画面 --

@Composable
fun SettingsScreen(state: AppState, route: Route) {
    val title = when (route) {
        Route.THEME -> stringRes(R.string.app_theme_label)
        Route.AT_MUSIC -> stringRes(R.string.at_music_label)
        Route.AT_MUSIC_TRANSFER -> stringRes(R.string.at_music_transfer_title)
        Route.PREPARE -> stringRes(R.string.section_prepare)
        Route.PLAYERS -> stringRes(R.string.players_label)
        Route.USAGE -> stringRes(R.string.steps_title)
        Route.MISC -> stringRes(R.string.misc_title)
        Route.PRIVACY -> stringRes(R.string.privacy_title)
        Route.UPDATES -> stringRes(R.string.updates_title)
        Route.LAB -> stringRes(R.string.lab_title)
        Route.LYRICS_PIN -> stringRes(R.string.lyrics_pin_title)
        Route.RESET -> stringRes(R.string.reset_title)
        Route.DEVELOPER -> stringRes(R.string.developer_title)
        Route.LANGUAGE -> stringRes(R.string.language_title)
        Route.PROXIMITY -> stringRes(R.string.proximity_title)
        Route.MAIN -> stringRes(R.string.settings_title)
    }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 18.dp, end = 18.dp, bottom = 40.dp)
    ) {
        DetailHeader(title = title, onBack = { state.back() })
        when (route) {
            Route.THEME -> ThemeDetail(state)
            Route.AT_MUSIC -> AtMusicDetail(state)
            Route.AT_MUSIC_TRANSFER -> AtMusicTransferDetail(state)
            Route.PREPARE -> PrepareDetail(state)
            Route.PLAYERS -> PlayersDetail(state)
            Route.USAGE -> UsageDetail(state)
            Route.MISC -> MiscDetail(state)
            Route.PRIVACY -> PrivacyDetail()
            Route.UPDATES -> UpdatesDetail(state)
            Route.LAB -> LabDetail(state)
            Route.LYRICS_PIN -> LyricsPinDetail(state)
            Route.RESET -> ResetDetail(state)
            Route.DEVELOPER -> DeveloperDetail(state)
            Route.LANGUAGE -> LanguageDetail(state)
            Route.PROXIMITY -> ProximityDetail(state)
            Route.MAIN -> Unit
        }
    }
}

// ------------------------------------------------------------------ テーマ --

@Composable
private fun ThemeDetail(state: AppState) {
    val context = LocalContext.current
    val look = remember(state.revision, state.themeVersion) { Look.read(context) }

    Text(
        stringRes(R.string.app_theme_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, bottom = 4.dp)
    )

    SectionLabel(stringRes(R.string.theme_mode_label))
    SegmentGroup(
        options = listOf(
            SegmentOption(AppTheme.MODE_SYSTEM, stringRes(R.string.mode_system)),
            SegmentOption(AppTheme.MODE_LIGHT, stringRes(R.string.mode_light)),
            SegmentOption(AppTheme.MODE_DARK, stringRes(R.string.mode_dark))
        ),
        selected = look.themeMode,
        onSelect = { state.setThemeMode(it) }
    )

    SectionLabel(stringRes(R.string.theme_color_label))
    SegmentGroup(
        options = listOf(
            SegmentOption(AppTheme.COLOR_DYNAMIC, stringRes(R.string.color_dynamic), leading = { ThemeSwatch(AppTheme.COLOR_DYNAMIC) }),
            SegmentOption(AppTheme.COLOR_ALBUM, stringRes(R.string.color_album), leading = { ThemeSwatch(AppTheme.COLOR_ALBUM) }),
            SegmentOption(AppTheme.COLOR_RED, stringRes(R.string.color_red), leading = { ThemeSwatch(AppTheme.COLOR_RED) }),
            SegmentOption(AppTheme.COLOR_BLUE, stringRes(R.string.color_blue), leading = { ThemeSwatch(AppTheme.COLOR_BLUE) }),
            SegmentOption(AppTheme.COLOR_PURPLE, stringRes(R.string.color_purple), leading = { ThemeSwatch(AppTheme.COLOR_PURPLE) }),
            SegmentOption(AppTheme.COLOR_GREEN, stringRes(R.string.color_green), leading = { ThemeSwatch(AppTheme.COLOR_GREEN) }),
            SegmentOption(AppTheme.COLOR_MONO, stringRes(R.string.color_mono), leading = { ThemeSwatch(AppTheme.COLOR_MONO) }),
            SegmentOption(AppTheme.COLOR_CUSTOM, stringRes(R.string.color_custom), leading = { ThemeSwatch(AppTheme.COLOR_CUSTOM) })
        ),
        selected = look.themeColor,
        onSelect = { state.setThemeColor(it) }
    )

    SectionLabel(stringRes(R.string.theme_deep_label))
    Surface(
        shape = RoundedCornerShape(26.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            SwitchRow(
                label = stringRes(R.string.theme_deep_switch),
                checked = remember(state.themeVersion) { AppTheme.isDeep(context) },
                onCheckedChange = { state.setDeepTheme(it) },
                hint = stringRes(R.string.theme_deep_hint)
            )
        }
    }

    if (look.themeColor == AppTheme.COLOR_CUSTOM) {
        val rgb = look.rgb
        val initial = ColorMath.argb(
            rgb.getOrElse(0) { 10 },
            rgb.getOrElse(1) { 124 },
            rgb.getOrElse(2) { 255 }
        )

        SectionLabel(stringRes(R.string.theme_custom_rgb))
        Surface(
            shape = RoundedCornerShape(26.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            CustomColorPicker(
                initial = initial,
                onChange = { argb ->
                    state.setCustomRgb(
                        ColorMath.red(argb),
                        ColorMath.green(argb),
                        ColorMath.blue(argb)
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 12.dp)
            )
        }
    }
}

// ------------------------------------------------- v3.2.1 カスタムカラー --

/**
 * v3.2.1: カスタムカラーのピッカー（HSV / RGB）。
 *
 * アプリテーマ（設定 > アプリテーマ > カスタム）と、One UI 2×2 の下部
 * グラデーションの「カスタム」が、この1つを共有する（同じ操作感・同じ保存値）。
 *
 * - HSV: 色相は虹色のバー、彩度と明度は「いまの色相での実際の色」のグラデーション。
 * - RGB: 赤・青・緑のバーのトラック自体が、ほかの2色を現在値に固定して
 *   そのチャンネルだけを 0→255 に動かしたときの色になっている。
 * - どちらも動かした瞬間に [onChange]（プレビュー・HEX・テーマ適用に連動）。
 */
@Composable
internal fun CustomColorPicker(
    initial: Int,
    onChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    /** v3.2.2: プレビュー用。実機の画面は HSV から始まる（既定）。 */
    initialMode: ColorMode = ColorMode.HSV
) {
    // 中では ARGB を1つだけ持ち、HSV / RGB はその見せ方として使う。
    // HSV の色相は「明度 0・彩度 0」でも失われないよう、HSV モードのあいだは
    // hsv 側を正にして、そこから ARGB を作る（毎フレーム RGB から戻すと、
    // 暗い色を選んだときに色相が 0° へ飛ぶ）。
    var mode by remember { mutableStateOf(initialMode) }
    var argb by remember { mutableIntStateOf(initial or (0xFF shl 24)) }
    var hsv by remember { mutableStateOf(ColorMath.argbToHsv(initial)) }

    // v3.2.2: 外から色が変わったとき（保存値を別画面で変えた・完全初期化した等）は、
    // ピッカーの表示をその色に合わせる。以前は開いた時点の色を握ったままだったため、
    // 実際に保存されているカスタムカラーと、バー・丸・HEX の表示がずれることがあった。
    // 自分で動かしているときは initial も同じ値になるので、何もしない。
    LaunchedEffect(initial) {
        val next = initial or (0xFF shl 24)
        if (next != argb) {
            argb = next
            hsv = ColorMath.argbToHsv(next)
        }
    }

    fun emit(next: Int) {
        argb = next or (0xFF shl 24)
        onChange(argb)
    }

    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            ColorModeSwitch(mode) { mode = it }
            Spacer(Modifier.weight(1f))
            Text(
                ColorMath.hex(argb),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(Modifier.height(4.dp))

        if (mode == ColorMode.HSV) {
            val hue = hsv.hue.roundToInt().coerceIn(0, 360)
            val saturation = (hsv.saturation * 100f).roundToInt().coerceIn(0, 100)
            val value = (hsv.value * 100f).roundToInt().coerceIn(0, 100)
            GradientSlider(
                label = stringRes(R.string.color_hue),
                valueText = stringRes(R.string.color_degree, hue),
                value = hue,
                range = 0..360,
                steps = 359,
                stops = ColorMath.hueStops()
            ) { next ->
                val changed = hsv.copy(hue = next.toFloat())
                hsv = changed
                emit(ColorMath.hsvToArgb(changed))
            }
            GradientSlider(
                label = stringRes(R.string.color_saturation),
                valueText = stringRes(R.string.color_percent, saturation),
                value = saturation,
                range = 0..100,
                steps = 99,
                stops = ColorMath.saturationStops(hsv)
            ) { next ->
                val changed = hsv.copy(saturation = next / 100f)
                hsv = changed
                emit(ColorMath.hsvToArgb(changed))
            }
            GradientSlider(
                label = stringRes(R.string.color_value),
                valueText = stringRes(R.string.color_percent, value),
                value = value,
                range = 0..100,
                steps = 99,
                stops = ColorMath.valueStops(hsv)
            ) { next ->
                val changed = hsv.copy(value = next / 100f)
                hsv = changed
                emit(ColorMath.hsvToArgb(changed))
            }
        } else {
            val r = ColorMath.red(argb)
            val g = ColorMath.green(argb)
            val b = ColorMath.blue(argb)
            GradientSlider(
                label = stringRes(R.string.rgb_r),
                valueText = r.toString(),
                value = r,
                range = 0..255,
                steps = 254,
                stops = ColorMath.channelStops(ColorMath.CHANNEL_RED, argb)
            ) { next ->
                val changed = ColorMath.argb(next, g, b)
                hsv = ColorMath.argbToHsv(changed)
                emit(changed)
            }
            GradientSlider(
                label = stringRes(R.string.rgb_g),
                valueText = g.toString(),
                value = g,
                range = 0..255,
                steps = 254,
                stops = ColorMath.channelStops(ColorMath.CHANNEL_GREEN, argb)
            ) { next ->
                val changed = ColorMath.argb(r, next, b)
                hsv = ColorMath.argbToHsv(changed)
                emit(changed)
            }
            GradientSlider(
                label = stringRes(R.string.rgb_b),
                valueText = b.toString(),
                value = b,
                range = 0..255,
                steps = 254,
                stops = ColorMath.channelStops(ColorMath.CHANNEL_BLUE, argb)
            ) { next ->
                val changed = ColorMath.argb(r, g, next)
                hsv = ColorMath.argbToHsv(changed)
                emit(changed)
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(Color(argb))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
            )
            Spacer(Modifier.width(12.dp))
            Text(
                ColorMath.hex(argb),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.weight(1f))
            Text(
                stringRes(R.string.rgb_live_hint),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** v3.2.1: HSV / RGB の切り替え（丸いセグメント）。 */
@Composable
private fun ColorModeSwitch(mode: ColorMode, onSelect: (ColorMode) -> Unit) {
    Row(
        Modifier
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .padding(3.dp)
    ) {
        ColorModeChip(stringRes(R.string.color_mode_hsv), mode == ColorMode.HSV) {
            onSelect(ColorMode.HSV)
        }
        ColorModeChip(stringRes(R.string.color_mode_rgb), mode == ColorMode.RGB) {
            onSelect(ColorMode.RGB)
        }
    }
}

@Composable
private fun ColorModeChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val bg by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
        animationSpec = ExpressiveMotion.defaultEffectsSpec(),
        label = "colorModeBg"
    )
    val ink by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.onPrimary
        else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = ExpressiveMotion.defaultEffectsSpec(),
        label = "colorModeInk"
    )
    Text(
        label,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = ink,
        modifier = Modifier
            .clip(CircleShape)
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 7.dp)
    )
}

/**
 * v3.2.1: バーの背景が色グラデーションになったスライダー。
 *
 * Material 3 の Slider のトラックを差し替え、つまみだけ動かす。
 * 動かすと [onChange]（1 目盛り単位）。
 */
@Composable
private fun GradientSlider(
    label: String,
    valueText: String,
    value: Int,
    range: IntRange,
    steps: Int,
    stops: List<Int>,
    onChange: (Int) -> Unit
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp)) {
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
            onValueChange = { onChange(it.roundToInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = steps,
            colors = SliderDefaults.colors(
                thumbColor = Color.White,
                activeTrackColor = Color.Transparent,
                inactiveTrackColor = Color.Transparent,
                activeTickColor = Color.Transparent,
                inactiveTickColor = Color.Transparent
            ),
            track = { GradientTrack(stops) }
        )
    }
}

/** v3.2.1: スライダーのトラック（丸い色グラデーションのバー）。 */
@Composable
private fun GradientTrack(stops: List<Int>) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(12.dp)
            .clip(CircleShape)
            .background(Brush.horizontalGradient(stops.map { Color(it) }))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
    )
}

/**
 * v3.2.2: テーマカラーの見本。
 *
 * 「ダイナミック（壁紙連動）」は、選択中のテーマ色（カスタム RGB など）に
 * 引っ張られないよう、端末の壁紙連動パレット（Android 12+ の system_accent1〜3）
 * を直接読む。以前は scheme.primary などを使っていたため、カスタムを選ぶと
 * ダイナミックの丸までカスタム色になり「ダイナミックがカスタムに反映されて
 * いる」ように見えていた（本人の実機動画 1000021478）。
 * 「カスタム（RGB）」は、トーン変換後の primary ではなく、保存している実の RGB を出す。
 */
@Composable
private fun ThemeSwatch(kind: String) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val custom = remember(kind) {
        val rgb = AppTheme.customRgb(context)
        Color(0xFF shl 24 or (rgb[0] shl 16) or (rgb[1] shl 8) or rgb[2])
    }
    val color = when (kind) {
        AppTheme.COLOR_RED -> Color(0xFFFA2D48)
        AppTheme.COLOR_BLUE -> Color(0xFF0A7CFF)
        AppTheme.COLOR_PURPLE -> Color(0xFF7C4DFF)
        AppTheme.COLOR_GREEN -> Color(0xFF12B76A)
        AppTheme.COLOR_MONO -> Color(0xFF424242)
        AppTheme.COLOR_CUSTOM -> custom
        else -> scheme.primary
    }
    if (kind == AppTheme.COLOR_ALBUM) {
        // v4.0-beta1.0: ジャケットから取った色に連動するスウォッチ（カラフルな見本）。
        val albumColors = remember(kind) {
            runCatching {
                val vivid = AlbumColors.vivid(NowPlaying.albumArt)
                if (vivid != null) {
                    listOf(vivid.primary, vivid.secondary, vivid.deep, vivid.pale)
                } else {
                    listOf(0xFFFF6B6B.toInt(), 0xFFF7B267.toInt(), 0xFF7C4DFF.toInt(), 0xFF4ECDC4.toInt())
                }
            }.getOrElse {
                listOf(0xFFFF6B6B.toInt(), 0xFFF7B267.toInt(), 0xFF7C4DFF.toInt(), 0xFF4ECDC4.toInt())
            }
        }
        Box(
            Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(Brush.sweepGradient(albumColors.map { Color(it) }))
                .border(1.dp, scheme.outlineVariant, CircleShape)
        )
    } else if (kind == AppTheme.COLOR_DYNAMIC) {
        val wallpaper = remember {
            runCatching {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                    listOf(
                        context.getColor(android.R.color.system_accent1_200),
                        context.getColor(android.R.color.system_accent2_200),
                        context.getColor(android.R.color.system_accent3_200),
                        context.getColor(android.R.color.system_accent1_200)
                    )
                } else {
                    listOf(0xFFC7BFFF.toInt(), 0xFFB9E6D3.toInt(), 0xFFFFD8E4.toInt(), 0xFFC7BFFF.toInt())
                }
            }.getOrElse {
                // 端末から読めない（Robolectric など）ときも、カスタム色には染めない。
                listOf(0xFFC7BFFF.toInt(), 0xFFB9E6D3.toInt(), 0xFFFFD8E4.toInt(), 0xFFC7BFFF.toInt())
            }
        }
        Box(
            Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(Brush.sweepGradient(wallpaper.map { Color(it) }))
        )
    } else {
        Box(
            Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(color)
                .border(1.dp, scheme.outlineVariant, CircleShape)
        )
    }
}

// ------------------------------------------------------------------ 準備 --

// ------------------------------------------------------------- at Music --//

/**
 * v3.2-bate13: 設定 > at Music。集計の ON / OFF をここで切り替える。
 *
 * OFF のあいだは通知リスナーが [MusicNowRepository.observe] を呼ばず、集計を
 * 止める。これまでに保存した集計は消さない（本人の指定）。
 */
@Composable
private fun AtMusicDetail(state: AppState) {
    val enabled = remember(state.revision) { state.atMusicEnabled() }
    Text(
        stringRes(R.string.at_music_screen_hint),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 2.dp, bottom = 10.dp)
    )
    // v3.3-beta7: 下の「引き継ぎ」（SheetItem・白いカード）と揃えて、白にする
    // （以前は surfaceContainerLow で、同じ画面のカードなのに色が違っていた）。
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest
    ) {
        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            SwitchRow(
                label = stringRes(R.string.at_music_collect_label),
                checked = enabled,
                onCheckedChange = { state.setAtMusicEnabled(it) },
                hint = stringRes(R.string.at_music_collect_hint)
            )
        }
    }

    // v3.3-beta1: Android の自動バックアップの説明（独自のスイッチや
    // 「バックアップ完了」表示は出さない。完了はアプリから確認できないため）。
    Spacer(Modifier.height(14.dp))
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Text(
                stringRes(R.string.at_music_backup_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringRes(R.string.at_music_backup_scope),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringRes(R.string.at_music_backup_off),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    // v3.3.2: 「集計から除外した曲」の一覧と解除。保存データは消していないので、
    // ここから戻すと元の数字に戻る。
    Spacer(Modifier.height(14.dp))
    AtMusicExcludedCard(state)

    // v3.2.2: 端末引き継ぎは、at Music の設定の中に置く（独立した設定項目にしない）。
    Spacer(Modifier.height(8.dp))
    SheetItem(
        iconRes = R.drawable.ic_restart,
        title = stringRes(R.string.at_music_transfer_row_title),
        subtitle = stringRes(R.string.at_music_transfer_row_subtitle),
        badge = SheetBadge.Theme,
        index = 1
    ) { state.open(Route.AT_MUSIC_TRANSFER) }
}

/**
 * v3.3.2: 設定 > at Music の「除外した曲」。
 *
 * 長押しで除外した曲をここに並べ、1曲ずつ・まとめて戻せる。除外は保存データを
 * 消さずに読み出し時に外しているだけなので、戻すと回数・再生時間も元に戻る。 *
 * v3.3.5: 長押しだけでなく、このカードの「＋ 曲を除外する」から記録されている
 * 曲を選んで除外できるようにした（一覧はダイアログ）。
 */
@Composable
private fun AtMusicExcludedCard(state: AppState) {
    val entries = remember(state.revision) { state.musicNowExcluded() }
    var picking by remember { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Text(
                stringRes(R.string.at_music_excluded_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(6.dp))
            Text(
                stringRes(R.string.at_music_excluded_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(10.dp))
            if (entries.isEmpty()) {
                Text(
                    stringRes(R.string.at_music_excluded_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                for ((index, entry) in entries.withIndex()) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                entry.title,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (entry.artist.isNotBlank()) {
                                Text(
                                    entry.artist,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        TextButton(onClick = { state.restoreMusicNowTrack(entry.key) }) {
                            Text(stringRes(R.string.at_music_excluded_restore))
                        }
                    }
                    if (index != entries.lastIndex) Spacer(Modifier.height(2.dp))
                }
                Spacer(Modifier.height(4.dp))
                TextButton(onClick = { state.restoreAllMusicNowTracks() }) {
                    Text(stringRes(R.string.at_music_excluded_restore_all))
                }
            }
            // v3.3.5: 記録されている曲から選んで除外する導線。
            Spacer(Modifier.height(4.dp))
            TextButton(onClick = { picking = true }) {
                Text(stringRes(R.string.at_music_exclude_add))
            }
        }
    }
    if (picking) {
        AtMusicExcludePicker(state = state, onDismiss = { picking = false })
    }
}

/**
 * v3.3.5: 記録されている曲から、集計から除外する曲を選ぶダイアログ。
 *
 * 一覧は [MusicNowRepository.recordedSongs]（再生回数の多い順、除外済みは出さない）。
 * 曲名・アーティスト名で絞り込める。曲をタップすると、長押しと同じ
 * [AppState.excludeMusicNowTrack] で除外リストに追加して閉じる。
 *
 * 導線が「曲を除外する」ボタンなので、タップのたびの確認ダイアログは挟まない
 * （誤って除外しても、このカードの一覧からすぐ戻せる）。
 */
@Composable
private fun AtMusicExcludePicker(state: AppState, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val songs = remember(state.revision) { MusicNowRepository.recordedSongs(context) }
    var query by remember { mutableStateOf("") }
    val shown = remember(songs, query) {
        MusicNowRepository.filterRecordedSongs(songs, query)
    }
    BackHandler { onDismiss() }
    AlertDialog(
        // v3.3: 範囲外をタップしても閉じない（誤操作で入力・確認を消さない）。
        properties = DialogProperties(dismissOnClickOutside = false),
        onDismissRequest = onDismiss,
        title = { Text(stringRes(R.string.at_music_exclude_pick_title)) },
        text = {
            Column(Modifier.fillMaxWidth().imePadding()) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    placeholder = { Text(stringRes(R.string.at_music_exclude_pick_search)) },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                when {
                    songs.isEmpty() -> Text(
                        stringRes(R.string.at_music_exclude_pick_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    shown.isEmpty() -> Text(
                        stringRes(R.string.at_music_exclude_pick_no_match),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    else -> Column(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 300.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        for ((index, song) in shown.withIndex()) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onDismiss()
                                        state.excludeMusicNowTrack(song.title, song.artist)
                                    }
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        song.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (song.artist.isNotBlank()) {
                                        Text(
                                            song.artist,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    stringRes(R.string.music_now_plays, song.plays),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            if (index != shown.lastIndex) {
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .height(1.dp)
                                        .background(MaterialTheme.colorScheme.outlineVariant)
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringRes(R.string.at_music_exclude_pick_close))
            }
        }
    )
}

// ---------------------------------------------------------------- ラボ --

/**
 * v3.2.1: 設定 > その他 > ラボ。
 *
 * v3.3-beta2: 「間奏を自動検知する」は標準機能になり、ラボから外した。
 * 残るのは「ベータ版に切り替え」と「外部設定」の2つで、どちらも同じ形の
 * 独立したカード（アイコン＋スイッチ / ＞）にして並べる。
 */
@Composable
private fun LabDetail(state: AppState) {
    val beta = remember(state.revision) { state.betaChannel() }
    Text(
        stringRes(R.string.lab_screen_hint),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 2.dp, bottom = 10.dp)
    )
    // v3.3-beta1: ベータ版チャネル（プレリリースも更新のお知らせに含める）。
    // v3.3-beta2: 「外部設定」と同じ独立したカードに揃える。
    ToggleSheetItem(
        iconRes = R.drawable.ic_restart,
        title = stringRes(R.string.lab_beta_label),
        subtitle = stringRes(R.string.lab_beta_hint),
        badge = SheetBadge.Updates,
        checked = beta,
        onCheckedChange = { state.setBetaChannel(it) },
        index = 0
    )
    // v3.3-beta7: 外部設定は標準機能になり、専用画面と ON/OFF を廃止した。
    // ラボに残るのは「ベータ版に切り替え」だけ。
    // v3.3: 「歌詞の指定」は通常機能にし、デザインタブの独立した「歌詞」カードへ
    // 移した。ラボには残さない（本人の指定）。
}

/**
 * v3.3-beta2: 設定 > その他 > ラボ > 歌詞の指定。
 *
 * 曲名と LRCLIB の URL を登録すると、その曲は自動検索をせずに指定した
 * トラックの歌詞を使う。受け付ける URL は `https://lrclib.net/tracks/{数字}`
 * と `https://lrclib.net/api/get/{数字}` だけ（[LyricsPin] が検査する）。
 */
@Composable
private fun LyricsPinDetail(state: AppState) {
    val context = LocalContext.current
    var title by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var version by remember { mutableIntStateOf(0) }
    val pins = remember(version) { LyricsPin.all(context) }

    Text(
        stringRes(R.string.lyrics_pin_hint),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 2.dp, bottom = 10.dp)
    )

    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            OutlinedTextField(
                value = title,
                onValueChange = {
                    title = it
                    error = null
                },
                singleLine = true,
                label = { Text(stringRes(R.string.lyrics_pin_song)) },
                modifier = Modifier.fillMaxWidth()
            )
            if (NowPlaying.title.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                FilledTonalButton(
                    onClick = { title = NowPlaying.title },
                    shape = CircleShape
                ) {
                    Text(stringRes(R.string.lyrics_pin_use_now, NowPlaying.title))
                }
            }
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = url,
                onValueChange = {
                    url = it
                    error = null
                },
                singleLine = true,
                label = { Text(stringRes(R.string.lyrics_pin_url)) },
                isError = error != null,
                modifier = Modifier.fillMaxWidth()
            )
            error?.let {
                Spacer(Modifier.height(6.dp))
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = {
                        val result = LyricsPin.add(context, title, url)
                        if (result.ok) {
                            title = ""
                            url = ""
                            error = null
                            version++
                        } else {
                            error = result.error
                        }
                    },
                    shape = CircleShape
                ) {
                    Text(stringRes(R.string.lyrics_pin_add))
                }
            }
        }
    }

    Spacer(Modifier.height(14.dp))
    Text(
        stringRes(R.string.lyrics_pin_list),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 8.dp, bottom = 4.dp)
    )
    if (pins.isEmpty()) {
        Text(
            stringRes(R.string.lyrics_pin_empty),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 8.dp, top = 4.dp)
        )
    } else {
        for (pin in pins) {
            key(pin.title, pin.trackId) {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                pin.title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1
                            )
                            Text(
                                stringRes(R.string.lyrics_pin_track, pin.trackId),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        TextButton(
                            onClick = {
                                LyricsPin.remove(context, pin.title)
                                version++
                            }
                        ) {
                            Text(stringRes(R.string.lyrics_pin_remove))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PrepareDetail(state: AppState) {
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(
                            if (state.granted) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.error
                        )
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    stringRes(if (state.granted) R.string.status_granted else R.string.status_denied),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Spacer(Modifier.height(14.dp))
            Text(
                stringRes(R.string.prepare_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = { state.openNotificationAccess() },
                shape = CircleShape
            ) {
                Text(stringRes(R.string.btn_grant))
            }
        }
    }
}

// -------------------------------------------------------------- 対応アプリ --

/**
 * v3.1.1: 対応アプリの並び（表示名・パッケージ・読み）。
 * 機能追加が同じ並びになるよう、画面側はこのリストだけを見る。
 *
 * v3.2-bate4: 設定画面では「オンにしているアプリが上 → 残り。各グループ内は
 * アルファベット → 五十音順」に並べる（公開用 v3.1.3 と同じ）。並べ替えに
 * 表示名（ロケールで変わる）を使わず、読みを固定で持つ。
 */
internal data class PlayerEntry(
    /** 標準 10 アプリの名前（文字列リソース）。外部追加アプリは null。 */
    val labelRes: Int? = null,
    /** 外部設定で追加されたアプリの表示名（[labelRes] が null のとき使う）。 */
    val label: String? = null,
    val packageName: String,
    /** 並べ替え用の読み（英字は小文字の名前、日本語はひらがなの読み）。 */
    val reading: String,
    /** 外部設定で追加されたアプリか（一覧では「外部設定」のヒントを出す）。 */
    val remote: Boolean = false
)

internal val PLAYER_ROWS = listOf(
    PlayerEntry(labelRes = R.string.player_apple, packageName = NowPlaying.APPLE_MUSIC_PACKAGE, reading = "apple music"),
    PlayerEntry(labelRes = R.string.player_spotify, packageName = NowPlaying.SPOTIFY_PACKAGE, reading = "spotify"),
    PlayerEntry(labelRes = R.string.player_youtubemusic, packageName = NowPlaying.YOUTUBE_MUSIC_PACKAGE, reading = "youtube music"),
    PlayerEntry(labelRes = R.string.player_amazon, packageName = NowPlaying.AMAZON_MUSIC_PACKAGE, reading = "amazon music"),
    PlayerEntry(labelRes = R.string.player_line, packageName = NowPlaying.LINE_MUSIC_PACKAGE, reading = "line music"),
    PlayerEntry(labelRes = R.string.player_awa, packageName = NowPlaying.AWA_PACKAGE, reading = "awa"),
    PlayerEntry(labelRes = R.string.player_soundcloud, packageName = NowPlaying.SOUNDCLOUD_PACKAGE, reading = "soundcloud"),
    PlayerEntry(labelRes = R.string.player_nintendo, packageName = NowPlaying.NINTENDO_MUSIC_PACKAGE, reading = "nintendo music"),
    // 五十音順は「ほかこれ」（ボカコレ）。英字の名前より後ろに並ぶ。
    PlayerEntry(labelRes = R.string.player_bokacolle, packageName = NowPlaying.BOKACOLLE_PACKAGE, reading = "ほかこれ"),
    // v3.3.6: 楽天ミュージックを標準対応に追加（五十音順は「らくてんみゅーじっく」）。
    PlayerEntry(labelRes = R.string.player_rakuten, packageName = NowPlaying.RAKUTEN_MUSIC_PACKAGE, reading = "らくてんみゅーじっく")
)

/**
 * v3.2-bate9: 対応アプリの表示順は **つねに固定**（「アルファベット → 五十音順」）。
 *
 * 以前はオンにしたアプリを先頭のグループへ移していたが、トグルを押した瞬間に
 * 行が上へワープして「いま何を触ったのか」が分からなくなるため、本人の指定で
 * 並び替えを廃止した。オン/オフはスイッチの見た目だけで示す。
 *
 * v3.3-beta4: 外部設定で追加されたアプリは **標準 10 アプリの後ろ** に並べる
 * （既存の並び順は 1 行も変えない）。名前は JSON の `displayName`、無ければ
 * パッケージ名。ヒントにパッケージ名を出して、どのアプリか分かるようにする。
 */
internal fun orderedPlayerEntries(remote: List<RemoteSupportedApp> = emptyList()): List<PlayerEntry> {
    fun isLatin(entry: PlayerEntry): Boolean =
        entry.reading.firstOrNull()?.let { it.code < 0x0080 } ?: true
    val builtIn = PLAYER_ROWS.sortedWith(
        compareBy(
            { if (isLatin(it)) 0 else 1 },
            { it.reading.lowercase() }
        )
    )
    if (remote.isEmpty()) return builtIn
    val known = builtIn.map { it.packageName }.toSet()
    val extras = remote
        .filterNot { known.contains(it.packageName) }
        .distinctBy { it.packageName }
        .sortedBy { it.displayName.lowercase() }
        .map { app ->
            PlayerEntry(
                label = app.displayName.ifBlank { app.packageName },
                packageName = app.packageName,
                reading = app.displayName.lowercase(),
                remote = true
            )
        }
    return builtIn + extras
}

@Composable
private fun PlayersDetail(state: AppState) {
    val context = LocalContext.current
    val look = remember(state.revision) { Look.read(context) }
    // v3.3-beta4: 外部設定で追加されたアプリも一覧に出す（標準 10 アプリの後ろ）。
    val entries = remember(state.revision) {
        orderedPlayerEntries(RemoteConfigApplier.remoteApps(context))
    }
    Text(
        stringRes(R.string.players_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 2.dp, bottom = 10.dp)
    )
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            for (entry in entries) {
                key(entry.packageName) {
                    PlayerRow(
                        // v3.3-beta4: 外部追加アプリは JSON の表示名。欠落時はパッケージ名。
                        label = entry.labelRes?.let { stringRes(it) }
                            ?: entry.label.orEmpty().ifBlank { entry.packageName },
                        hint = if (entry.remote) entry.packageName else null,
                        checked = look.players.contains(entry.packageName),
                        onCheckedChange = { state.togglePlayer(entry.packageName, it) }
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayerRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    hint: String? = null
) {
    SwitchRow(label = label, checked = checked, onCheckedChange = onCheckedChange, hint = hint)
}

// ------------------------------------------------------------------ 使い方 --

@Composable
private fun UsageDetail(state: AppState) {
    val context = LocalContext.current
    // v3.2-bate13: 本人指定の文面へ全面刷新。■の見出しだけを少し強める
    // （本文・改行・番号はそのまま）。
    val body = stringRes(R.string.steps_body)
    val styled = buildAnnotatedString {
        body.split("\n").forEachIndexed { index, line ->
            if (index > 0) append("\n")
            if (line.startsWith("■")) {
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(line) }
            } else {
                append(line)
            }
        }
    }
    // v3.3.6: 隠しメニュー「開発者オプション」。この本文を 7 回続けてタップすると
    // 公開鍵認証（チャレンジ＆レスポンス）のダイアログを開く。3 回目からは残りの
    // 回数をトーストで知らせる。すでに認証済み（発行から72時間以内・プロセス内）なら
    // そのまま開く。
    var tapCount by remember { mutableIntStateOf(0) }
    var lastTapAt by remember { mutableLongStateOf(0L) }
    var showAuth by remember { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null
        ) {
            val now = System.currentTimeMillis()
            val next = DeveloperOptions.nextTapCount(tapCount, lastTapAt, now)
            lastTapAt = now
            if (DeveloperOptions.isTapComplete(next)) {
                tapCount = 0
                lastTapAt = 0L
                if (DeveloperOptions.isUnlocked(now)) {
                    state.open(Route.DEVELOPER)
                } else {
                    showAuth = true
                }
            } else {
                tapCount = next
                if (next >= 3) {
                    Toast.makeText(
                        context,
                        context.getString(
                            R.string.developer_tap_remaining,
                            DeveloperOptions.TAP_COUNT - next
                        ),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    ) {
        Text(
            styled,
            modifier = Modifier.fillMaxWidth().padding(20.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            lineHeight = MaterialTheme.typography.bodyMedium.lineHeight
        )
    }
    if (showAuth) {
        DeveloperAuthDialog(
            onDismiss = { showAuth = false },
            onUnlocked = {
                showAuth = false
                state.open(Route.DEVELOPER)
            }
        )
    }
}

// ------------------------------------------------------ 開発者オプション --

/**
 * v3.3.6: 公開鍵認証（チャレンジ＆レスポンス）のダイアログ。
 *
 * ランダムなチャレンジコードを表示し（コピー可）、手元の秘密鍵で署名された署名コードを
 * 貼り付けてもらう。検証は [DeveloperOptions.verifyAndUnlock]（EC P-256 + SHA256withECDSA、
 * 72時間の有効期限、使い回し防止）だけを使う。失敗時は短い固定文言だけを出し、
 * チャレンジが新しくなったときは表示を差し替える。
 */
@Composable
private fun DeveloperAuthDialog(
    onDismiss: () -> Unit,
    onUnlocked: () -> Unit
) {
    val context = LocalContext.current
    var challenge by remember { mutableStateOf(DeveloperOptions.ensureChallenge()) }
    var token by remember { mutableStateOf("") }
    var errorRes by remember { mutableStateOf<Int?>(null) }
    val timeFormat = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US) }
    val copiedLabel = stringRes(R.string.developer_auth_challenge_copied)
    val copyFailedLabel = stringRes(R.string.developer_log_copy_failed)
    val errorMessage = errorRes
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(stringRes(R.string.developer_auth_title)) },
        text = {
            Column {
                Text(
                    stringRes(R.string.developer_auth_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                ) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Text(
                            stringRes(R.string.developer_auth_challenge_label),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(4.dp))
                        SelectionContainer {
                            Text(
                                challenge.text,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            stringRes(
                                R.string.developer_auth_issued,
                                timeFormat.format(Date(challenge.issuedAtMs))
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            stringRes(
                                R.string.developer_auth_expires,
                                timeFormat.format(Date(challenge.expiresAtMs))
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                        FilledTonalButton(
                            onClick = {
                                val copied = try {
                                    val clipboard = context.getSystemService(
                                        Context.CLIPBOARD_SERVICE
                                    ) as ClipboardManager
                                    clipboard.setPrimaryClip(
                                        ClipData.newPlainText(
                                            "Music Widget developer challenge",
                                            challenge.text
                                        )
                                    )
                                    true
                                } catch (t: Throwable) {
                                    false
                                }
                                Toast.makeText(
                                    context,
                                    if (copied) copiedLabel else copyFailedLabel,
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        ) {
                            Text(stringRes(R.string.developer_auth_copy_challenge))
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = token,
                    onValueChange = { value ->
                        token = value.replace("\n", "").replace("\r", "").trim()
                        errorRes = null
                    },
                    label = { Text(stringRes(R.string.developer_auth_token_label)) },
                    singleLine = false,
                    maxLines = 3,
                    isError = errorMessage != null,
                    supportingText = if (errorMessage != null) {
                        { Text(stringRes(errorMessage)) }
                    } else {
                        null
                    },
                    textStyle = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    when (val result = DeveloperOptions.verifyAndUnlock(token)) {
                        DeveloperOptions.VerifyResult.OK -> onUnlocked()
                        else -> {
                            errorRes = when (result) {
                                DeveloperOptions.VerifyResult.EXPIRED ->
                                    R.string.developer_auth_expired
                                DeveloperOptions.VerifyResult.NOT_YET_VALID ->
                                    R.string.developer_auth_not_yet
                                DeveloperOptions.VerifyResult.NO_CHALLENGE ->
                                    R.string.developer_auth_no_challenge
                                DeveloperOptions.VerifyResult.USED ->
                                    R.string.developer_auth_used
                                else -> R.string.developer_auth_wrong
                            }
                            // 期限切れ・失敗続きでチャレンジが作り直されたときは表示も更新する。
                            val next = DeveloperOptions.ensureChallenge()
                            if (next.nonce != challenge.nonce) {
                                challenge = next
                                if (result == DeveloperOptions.VerifyResult.BAD_SIGNATURE ||
                                    result == DeveloperOptions.VerifyResult.INVALID_TOKEN
                                ) {
                                    errorRes = R.string.developer_auth_regenerated
                                }
                            }
                            token = ""
                        }
                    }
                },
                enabled = token.isNotBlank()
            ) {
                Text(stringRes(R.string.developer_auth_open))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringRes(R.string.update_close)) }
        }
    )
}

/**
 * v3.3.6: 開発者オプション画面（隠しメニュー）。
 *
 * 実機デバッグ向けの情報だけを出す。ここに表示・コピーする内容は、端末に保存しない
 * メモリ上の診断ログと、端末・アプリの基本情報・外部設定の状態・at Music の
 * カウント状態（曲名等は含まない）に限る。外部へ送信するボタンは置かない。
 */
@Composable
private fun DeveloperDetail(state: AppState) {
    val context = LocalContext.current
    // 画面を開いている間だけ、診断ログと状態を1.5秒おきに読み直す。
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_500L)
            tick++
        }
    }
    val config = remember(state.revision, tick) { RemoteConfigManager.state(context) }
    val atMusicOn = remember(state.revision, tick) { state.atMusicEnabled() }
    val session = remember(tick) { MusicNowRepository.sessionSnapshot() }
    val logText = remember(tick) { DiagnosticLog.text() }
    val timeFormat = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US) }
    val noneLabel = stringRes(R.string.developer_value_none)
    val logCopiedLabel = stringRes(R.string.developer_log_copied)
    val logCopyFailedLabel = stringRes(R.string.developer_log_copy_failed)
    val logClearedLabel = stringRes(R.string.developer_log_cleared)
    fun time(ms: Long): String = if (ms > 0L) timeFormat.format(Date(ms)) else noneLabel

    Text(
        stringRes(R.string.developer_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
    )

    SectionLabel(stringRes(R.string.developer_section_info))
    DeveloperInfoCard(
        rows = listOf(
            stringRes(R.string.developer_label_app) to "v" + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")",
            stringRes(R.string.developer_label_device) to (Build.MANUFACTURER + " " + Build.MODEL).trim(),
            stringRes(R.string.developer_label_android) to ("Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")"),
            stringRes(R.string.developer_label_access) to stringRes(
                if (state.granted) R.string.developer_access_granted else R.string.developer_access_denied
            )
        )
    )

    SectionLabel(stringRes(R.string.developer_section_config))
    DeveloperInfoCard(
        rows = listOf(
            stringRes(R.string.developer_label_status) to config.status,
            stringRes(R.string.developer_label_version) to config.version.toString(),
            stringRes(R.string.developer_label_fetched) to time(config.fetchedAt),
            stringRes(R.string.developer_label_expires) to time(config.expiresAt)
        )
    )

    SectionLabel(stringRes(R.string.developer_section_at_music))
    val durationMs = NowPlaying.durationMs
    DeveloperInfoCard(
        rows = listOf(
            stringRes(R.string.developer_label_at_music) to stringRes(
                if (atMusicOn) R.string.developer_value_on else R.string.developer_value_off
            ),
            stringRes(R.string.developer_label_session) to (session.second.toString() + "s"),
            stringRes(R.string.developer_label_counted) to stringRes(
                if (session.third) R.string.developer_value_yes else R.string.developer_value_no
            ),
            stringRes(R.string.developer_label_duration) to (
                if (durationMs > 0L) "${durationMs / 1000L}s" else noneLabel
            ),
            stringRes(R.string.developer_label_threshold) to (
                MusicNowRepository.playThresholdSeconds(durationMs).toString() + "s"
            )
        )
    )

    SectionLabel(stringRes(R.string.developer_section_log))
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Text(
                if (logText.isNotEmpty()) logText else stringRes(R.string.developer_log_empty),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 260.dp)
                    .verticalScroll(rememberScrollState()),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    onClick = {
                        val copied = try {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(
                                ClipData.newPlainText(
                                    "Music Widget diagnostic log",
                                    DiagnosticLog.text()
                                )
                            )
                            true
                        } catch (t: Throwable) {
                            false
                        }
                        Toast.makeText(
                            context,
                            if (copied) logCopiedLabel else logCopyFailedLabel,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                ) {
                    Text(stringRes(R.string.developer_log_copy))
                }
                FilledTonalButton(
                    onClick = {
                        DiagnosticLog.clear()
                        // 次の巡回（1.5秒後）を待たずに、いま空の表示へ切り替える。
                        tick++
                        Toast.makeText(context, logClearedLabel, Toast.LENGTH_SHORT).show()
                    }
                ) {
                    Text(stringRes(R.string.developer_log_clear))
                }
            }
        }
    }
}

/** 開発者オプションの「項目名 : 値」のカード。 */
@Composable
private fun DeveloperInfoCard(rows: List<Pair<String, String>>) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            for ((label, value) in rows) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        label,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        value,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}

// ------------------------------------------------------------------ その他 --

/**
 * v3.2-bate10: 設定の親項目「その他」。
 *
 * 設定タブ直下にあった「準備」「使い方」「リセット」を、すべてこの中へ移した
 * （本人の「設定直下は4項目にスッキリ、細かいものはその他へ」）。
 *
 * v3.2.2（本人指定）: 並びを上から **プライバシーポリシー / 使い方 / ラボ /
 * 更新履歴 / リセット** に変更（未許可のときだけ「準備」が先頭に残る）。
 *
 * リセットは「Music Now をリセット」「クラッシュ診断情報を削除」「完全初期化」を
 * この1画面で、確認ダイアログ付きで扱う（[ResetDetail]）。
 */
@Composable
private fun MiscDetail(state: AppState) {
    // v3.2-bate13: 通知へのアクセスが許可済みなら「準備」は出さない
    // （本人の「許可済みの場合は出ないように」）。未許可のときだけ先頭に出す。
    var index = 0
    if (!state.granted) {
        SheetItem(
            iconRes = R.drawable.ic_bell,
            title = stringRes(R.string.section_prepare),
            subtitle = stringRes(R.string.sheet_prepare_subtitle) + " ・ " + stringRes(
                R.string.status_short_denied
            ),
            badge = SheetBadge.Prepare,
            index = index++
        ) { state.open(Route.PREPARE) }
    }

    // v3.3-beta7: 上から 使い方 → ラボ → 更新履歴 → プライバシーポリシー → リセット
    // （本人の指定）。リセットは取り返せない操作なので、いちばん下に置く。
    SheetItem(
        iconRes = R.drawable.ic_book,
        title = stringRes(R.string.steps_title),
        subtitle = stringRes(R.string.sheet_usage_subtitle),
        badge = SheetBadge.Usage,
        index = index++
    ) { state.open(Route.USAGE) }

    // v3.2.1: 試験的な機能は「ラボ」にまとめる（いまはベータ版の切替だけ）。
    SheetItem(
        iconRes = R.drawable.ic_lab,
        title = stringRes(R.string.lab_title),
        subtitle = stringRes(R.string.lab_subtitle),
        badge = SheetBadge.Lab,
        index = index++
    ) { state.open(Route.LAB) }

    // v4.0-beta1.0: すれ違い共有（BLE、既定 OFF）。
    SheetItem(
        iconRes = R.drawable.ic_proximity_share,
        title = stringRes(R.string.proximity_title),
        subtitle = stringRes(R.string.proximity_subtitle),
        badge = SheetBadge.Lab,
        index = index++
    ) { state.open(Route.PROXIMITY) }

    SheetItem(
        iconRes = R.drawable.ic_history,
        title = stringRes(R.string.updates_title),
        // v3.3-beta7: 「v3.2.2 の変更点」の固定をやめ、いまの版を出す。
        subtitle = stringRes(R.string.updates_subtitle, BuildConfig.VERSION_NAME),
        badge = SheetBadge.Updates,
        index = index++
    ) { state.open(Route.UPDATES) }

    SheetItem(
        iconRes = R.drawable.ic_shield,
        title = stringRes(R.string.privacy_title),
        subtitle = stringRes(R.string.privacy_subtitle),
        badge = SheetBadge.Privacy,
        index = index++
    ) { state.open(Route.PRIVACY) }

    // リセットは取り返せない操作なので、いちばん下に置く（誤タップしにくくする）。
    SheetItem(
        iconRes = R.drawable.ic_restart,
        title = stringRes(R.string.reset_title),
        subtitle = stringRes(R.string.reset_subtitle),
        badge = SheetBadge.Reset,
        index = index++
    ) { state.open(Route.RESET) }
}

// -------------------------------------------------- プライバシーポリシー --

/**
 * v3.1.1: プライバシーポリシー。
 *
 * このアプリが実際に扱うもの（通知へのアクセス・メディアセッション・
 * 端末内の設定と最後の曲）だけを書く。「使い方」と同じカードの形にして、
 * 長文でも折り返し・行間が崩れないよう、画面自体のスクロールに任せる。
 */
@Composable
private fun PrivacyDetail() {
    val context = LocalContext.current
    // v3.3.5: 本文は aapt2 の1文字列 32KB 上限を避けるため3つのリソースに分かれている。
    val body = remember { PrivacyPolicy.body(context) }
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                lineHeight = MaterialTheme.typography.bodyMedium.lineHeight
            )
            Spacer(Modifier.height(18.dp))
            Text(
                stringRes(R.string.privacy_updated),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

// -------------------------------------------------------------- 更新履歴 --

/**
 * v3.1.1: 更新履歴（起動時のダイアログと同じ内容を、いつでも見返せる）。
 *
 * v3.3.1: この画面から最新バージョンを確認できるようにした（本人の
 * 「設定 > その他 > 更新履歴で最新のVerを確認できるようにしたい」）。
 * 通信中・取得失敗・最新・新しい版ありを1行の状態表示で示し、新しい版が
 * 見つかったら既存の [UpdateAvailableDialog] を開ける。変更点の URL は
 * タップでブラウザを開ける。
 */
@Composable
private fun UpdatesDetail(state: AppState) {
    val context = LocalContext.current
    val mdStyle = BoldText.rememberMarkdownStyle()
    val notes = stringRes(Changelog.latestRes())
    val annotated = remember(notes, mdStyle) {
        BoldText.annotated(
            notes, mdStyle,
            onLink = { url -> openSafeExternalUrl(context, url) }
        )
    }
    var showAvailable by remember { mutableStateOf(false) }
    // この画面で「確認」を押して新しい版が見つかったら、そのまま案内を出す。
    var checkRequested by remember { mutableStateOf(false) }
    val update = state.update
    LaunchedEffect(update, state.updateChecking, checkRequested) {
        if (checkRequested && !state.updateChecking) {
            checkRequested = false
            if (update != null) showAvailable = true
        }
    }
    val status = when {
        state.updateChecking -> stringRes(R.string.update_checking)
        update != null -> stringRes(R.string.update_available_title, update.versionName)
        state.updateCheckFailed -> stringRes(R.string.update_check_failed)
        state.updateChecked -> stringRes(R.string.updates_latest, BuildConfig.VERSION_NAME)
        else -> stringRes(R.string.updates_not_checked)
    }
    val statusColor = when {
        state.updateChecking -> MaterialTheme.colorScheme.onSurfaceVariant
        update != null -> MaterialTheme.colorScheme.primary
        state.updateCheckFailed -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Text(
                "v" + BuildConfig.VERSION_NAME,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(10.dp))
            Text(
                // v3.2: **太字** を安全に太字表示にする。
                // v3.3-beta7: 起動時のお知らせと同じ [Changelog] から取る
                // （以前は v3.2.2 の文面が固定で入っていた）。
                annotated,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                lineHeight = MaterialTheme.typography.bodyMedium.lineHeight
            )
            Spacer(Modifier.height(18.dp))
            Text(
                status,
                style = MaterialTheme.typography.bodySmall,
                color = statusColor
            )
            Spacer(Modifier.height(10.dp))
            FilledTonalButton(
                onClick = {
                    if (!state.updateChecking) {
                        checkRequested = true
                        state.checkForUpdates()
                    }
                },
                enabled = !state.updateChecking,
                shape = CircleShape
            ) {
                if (state.updateChecking) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(stringRes(R.string.updates_check_button))
            }
            if (update != null && !state.updateChecking) {
                Spacer(Modifier.height(6.dp))
                TextButton(onClick = { showAvailable = true }) {
                    Text(stringRes(R.string.updates_open_details))
                }
            }
        }
    }
    if (showAvailable && update != null) {
        UpdateAvailableDialog(
            update = update,
            currentVersion = BuildConfig.VERSION_NAME,
            onDismiss = { showAvailable = false }
        )
    }
}

// ---------------------------------------------------------------- リセット --

/**
 * v3.2-bate9: 「設定 > リセット」。
 *
 *  - Music Now をリセット : 集計データ（再生時間・回数・ランキング）だけを消す
 *  - クラッシュ診断情報を削除 : 落ちたときのエラー文（端末内の1ファイル）を消す
 *                          （v3.2-bate15: エラー画面のボタンから、ここへ移した）
 *  - 完全初期化          : アプリ設定・テーマ・Music Now・歌詞キャッシュ・
 *                          最後に聴いた曲まですべて初期状態へ戻し、画面と
 *                          ウィジェットを組み直す
 *
 * どれも取り返せないので、必ず確認ダイアログを挟む。
 */
@Composable
private fun ResetDetail(state: AppState) {
    var confirmMusicNow by remember { mutableStateOf(false) }
    var confirmCrash by remember { mutableStateOf(false) }
    var confirmFull by remember { mutableStateOf(false) }

    Text(
        stringRes(R.string.reset_hint),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 4.dp, bottom = 14.dp)
    )

    // ---- 1) Music Now をリセット（集計だけ） ----
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Text(
                stringRes(R.string.reset_music_now_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(4.dp))
            Text(
                stringRes(R.string.reset_music_now_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(14.dp))
            FilledTonalButton(
                onClick = { confirmMusicNow = true },
                shape = CircleShape
            ) {
                Text(stringRes(R.string.reset_music_now_do))
            }
        }
    }

    Spacer(Modifier.height(12.dp))

    // ---- 2) エラーログを削除（v3.2-bate15: エラー画面から移動） ----
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Text(
                stringRes(R.string.reset_crash_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(4.dp))
            Text(
                stringRes(R.string.reset_crash_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            // 保存されているログが無いときは押せない（押しても何も起きない）。
            if (!state.crashLogPresent) {
                Spacer(Modifier.height(6.dp))
                Text(
                    stringRes(R.string.reset_crash_empty),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(14.dp))
            FilledTonalButton(
                onClick = { confirmCrash = true },
                shape = CircleShape,
                enabled = state.crashLogPresent
            ) {
                Text(stringRes(R.string.reset_crash_do))
            }
        }
    }

    Spacer(Modifier.height(12.dp))

    // ---- 3) 完全初期化 ----
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Text(
                stringRes(R.string.reset_full_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(4.dp))
            Text(
                stringRes(R.string.reset_full_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(14.dp))
            Button(
                onClick = { confirmFull = true },
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                )
            ) {
                Text(stringRes(R.string.reset_full_do))
            }
        }
    }

    if (confirmMusicNow) {
        // v3.3-beta7: ポップアップ中の戻るで画面（Activity）ごと閉じない。
        BackHandler { confirmMusicNow = false }
        AlertDialog(
            // v3.3: 範囲外をタップしても閉じない（誤操作で入力・確認を消さない）。
            properties = DialogProperties(dismissOnClickOutside = false),
            onDismissRequest = { confirmMusicNow = false },
            title = { Text(stringRes(R.string.reset_music_now_title)) },
            text = { Text(stringRes(R.string.reset_music_now_message)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmMusicNow = false
                    state.resetMusicNow()
                }) {
                    Text(
                        stringRes(R.string.music_now_reset_do),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmMusicNow = false }) {
                    Text(stringRes(R.string.reset_cancel))
                }
            }
        )
    }

    if (confirmCrash) {
        BackHandler { confirmCrash = false }
        AlertDialog(
            // v3.3: 範囲外をタップしても閉じない（誤操作で入力・確認を消さない）。
            properties = DialogProperties(dismissOnClickOutside = false),
            onDismissRequest = { confirmCrash = false },
            title = { Text(stringRes(R.string.reset_crash_title)) },
            text = { Text(stringRes(R.string.reset_crash_message)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmCrash = false
                    state.deleteCrashDiagnostics()
                }) {
                    Text(
                        stringRes(R.string.reset_crash_confirm),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmCrash = false }) {
                    Text(stringRes(R.string.reset_crash_cancel))
                }
            }
        )
    }

    if (confirmFull) {
        BackHandler { confirmFull = false }
        AlertDialog(
            // v3.3: 範囲外をタップしても閉じない（誤操作で入力・確認を消さない）。
            properties = DialogProperties(dismissOnClickOutside = false),
            onDismissRequest = { confirmFull = false },
            title = { Text(stringRes(R.string.reset_full_title)) },
            text = { Text(stringRes(R.string.reset_full_message)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmFull = false
                    state.fullReset()
                }) {
                    Text(
                        stringRes(R.string.reset_full_do),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmFull = false }) {
                    Text(stringRes(R.string.reset_cancel))
                }
            }
        )
    }
}

/**
 * v3.3-beta6（指示書 1-3）: 完全初期化で消せなかったものの案内と再試行。
 *
 * 以前は `LastTrack.clear()` の戻り値を捨て、文件名指しもせずに成功扱いに
 * していた。今は消せなかった項目を並べ、「再試行」で同じ削除をもう一度行う。
 * 全部消せたらこの案内は消える。*** どうしても消せない**（端末側がファイルを
 * 開いている等）限りは残るので、またアプリを開いたときに再び出す。
 */
@Composable
internal fun ResetFailureDialog(state: AppState) {
    val items = state.resetFailureItems
    if (items.isEmpty() || state.resetFailureDismissed) return
    val labels = items.mapNotNull { ResetCleanup.labelRes(it) }
        .map { stringRes(it) }
    // v3.3-beta7: 戻るジェスチャーでは、この案内だけを閉じる。
    BackHandler { state.dismissResetFailure() }
    AlertDialog(
        // v3.3: 範囲外をタップしても閉じない（誤操作で入力・確認を消さない）。
        properties = DialogProperties(dismissOnClickOutside = false),
        onDismissRequest = { state.dismissResetFailure() },
        title = { Text(stringRes(R.string.reset_full_partial_title)) },
        text = {
            Text(
                stringRes(R.string.reset_full_partial_message, labels.joinToString("\n・"))
            )
        },
        confirmButton = {
            TextButton(onClick = { state.retryResetCleanup() }) {
                Text(stringRes(R.string.reset_full_partial_retry))
            }
        },
        dismissButton = {
            TextButton(onClick = { state.dismissResetFailure() }) {
                Text(stringRes(R.string.reset_full_partial_later))
            }
        }
    )
}
