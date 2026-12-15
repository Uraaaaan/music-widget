package com.musicwidget.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer

/**
 * ルート。
 *
 * メイン ⇄ 設定詳細を [ParallaxHost] で重ね、前の画面が少し左へズレて
 * 暗くなりながら次の画面が右からスライドインする。設定画面では下部の島を
 * 隠し、戻る矢印 / 端末の戻るでメインへ戻る。
 *
 * v2.1-beta3.0.3:
 *  設定のサブ画面を閉じたときに「後ろのウィジェット設定の文字が透ける」ため、
 *  各画面を **完全不透明の surface の面** に載せるようにした（下の ParallaxHost）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppRoot(state: AppState) {
    WidgetAppTheme(themeVersion = state.themeVersion) {
        val annoContext = LocalContext.current
        val background = MaterialTheme.colorScheme.surface
        Surface(Modifier.fillMaxSize(), color = background) {
            // v3.2-bate10: `systemBars` は別ウィンドウ（共有シート）が前面に出ると
            // 「いま隠れている」とみなして 0 を返し、ステータスバーぶんの余白が
            // 消えて画面が上へ詰まっていた（実機スクショ 1000020768）。
            // 可視性を無視する insets にすると、共有シートを開いても
            // ステータスバー・ナビゲーションバーの高さは常に確保される。
            Box(
                Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility)
                    // v3.3-beta3: ソフトキーボードが出たときに、入力欄と
                    // 下のボタンが隠れないよう IME の余白を足す。
                    // systemBars の余白は先に消費しているので、ナビゲーションバーの
                    // ぶんが二重に足されることはない（キーボードを閉じれば 0 に戻る）。
                    .imePadding()
            ) {
                ParallaxHost(
                    route = state.route,
                    background = background,
                    // 設定シートから開いたときはシートが下がりながら詳細が現れるので、
                    // 画面自体はスライドさせない（シートの戻りと二重に動いてガタつく）。
                    instant = state.sheetOpen
                ) { route ->
                    if (route == Route.MAIN) {
                        MainScreen(state)
                    } else {
                        SettingsScreen(state, route)
                    }
                }

                // v3.2-bate8: 下部バーと「＋」を **同じ高さ・同じボトムライン** に
                // 並べた1つの塊（BottomDock）にした。これまでは「＋」がバーの右上に
                // 浮いていて、スクロール末尾の項目に重なっていた。
                //
                // 影のチラつき対策（設定の子項目から戻るとき）：出入りは
                // フェードだけにして、scale / slide はかけない。拡大縮小の途中で
                // Surface の影が「半透明の丸」として2枚に見えていたため。
                AnimatedVisibility(
                    visible = state.route == Route.MAIN,
                    modifier = Modifier.align(Alignment.BottomCenter),
                    enter = fadeIn(spring(stiffness = 900f)),
                    exit = fadeOut(spring(stiffness = 900f))
                ) {
                    BottomDock(state)
                }

                SettingsSheet(state)

                // v3.1.1: 起動ごとに一度だけ「更新しました」を出す（前回の versionCode と比較）。
                // v3.3: お知らせ（外部設定）と重ねないため、先に「出す予定か」を決める。
                // 親の composition で先に評価されるので、UpdateNoticeDialog が
                // 「見た」を保存する前の値で判定できる。
                //
                // v3.3（レビュー指摘1）: 出す予定を `val` で固定すると、閉じても
                // 「まだ出ている」ままになり、お知らせがその起動中ずっと出なかった。
                // 表示中かどうかを State で持ち、閉じたコールバックで false にする。
                val updateNotice = remember {
                    UpdateNoticeVisibility(UpdateNotice.shouldShowNow(annoContext))
                }
                UpdateNoticeDialog(
                    showing = updateNotice.showing,
                    onDismiss = { updateNotice.close() }
                )

                // v3.2.2: 受信した at Music の引き継ぎ（パスワード → 確認 → 結果）。
                BackupTransferDialogs(state)

                // v3.1.3 / v3.1.4 移植: 更新のお知らせと、キャンセルできない強制アップデート。
                UpdateDialogs(state)
                ForcedUpdateDialog(state)

                // v3.3: 外部設定で配信するお知らせ（強制アップデート・更新の
                // お知らせ・起動時の「更新しました」・引き継ぎより優先度は低い）。
                val announcementAllowed = AnnouncementGate.shouldShow(
                    pending = state.announcement,
                    forcedUpdate = state.forcedUpdate != null,
                    updateDialog = state.showUpdateDialog || state.showVersionDialog,
                    updateNotice = updateNotice.showing,
                    backupDialog = state.backupDialog != null
                )
                AnnouncementDialog(state, blocked = !announcementAllowed)
            }
        }
    }

    BackHandler(enabled = state.sheetOpen || state.route != Route.MAIN) {
        if (state.sheetOpen) state.sheetOpen = false else state.back()
    }
}

/**
 * v3.2-bate8: 下部のフローティングバーと右のボタンの塊。
 *
 * v3.2-bate9: 右のボタンをタブごとに統一した。
 *  - デザイン   : ＋（ウィジェット追加）
 *  - Music Now : 共有（共有カードの画像を作って共有シートを開く）
 *  - 設定       : ＋（ウィジェット追加）
 *
 * v3.2-bate11（本人の実機フィードバック）:
 *  - これまでは「バー＋ボタン」を1つの Row として中央寄せしていたため、
 *    タブでバーの幅が変わると、右の丸ボタンが押されて左右にズレていた。
 *    ボタンは **右端（CenterEnd）に完全固定** し、バーはその左の領域で
 *    中央寄せにする（バーが伸び縮みしてもボタンは1pxも動かない）。
 *  - 丸ボタンは「＋」と「共有」で同じ 60dp に揃える。
 *
 * v3.2-bate12（「右下の共有/+ボタンの影がバグってる」）:
 *  - 影は [Modifier.shadow] が "ビューの外側" に描くので、親が
 *    クリップすると四角く切れる。
 *
 * v3.2-bate15（「タブを切り替えると2つの丸ボタンが重なって透ける」）:
 *  - 丸い土台（60dp・背景色・影）は **1個だけ固定** で置き、フェードさせない。
 *    タブで変わるのは中のアイコン（＋ ↔ 共有）と押したときの動作だけにし、
 *    アイコンだけを [AnimatedContent] でクロスフェードする。土台ごと入れ替えると、
 *    切り替えのあいだ2枚が半透明で重なり、後ろのカードの文字が透けたり
 *    影が二重に見えていた。
 *  - 影は左の [MainTabBar] と同じ `Surface` + `shadowElevation = 14.dp` に揃え、
 *    外側に 16dp の余白を取って影が切れないようにした。
 *  - 押したときの形は「＋」と同じ（26% の角丸四角へモーフ）に統一した。
 */
@Composable
private fun BottomDock(state: AppState) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 22.dp),
        contentAlignment = Alignment.Center
    ) {
        // v3.2.2（本人の実機スクショ 1000021481）: 以前は「バーは左の領域で中央寄せ、
        // 丸ボタンは右端」だったため、全体が画面の左に寄って見えていた。
        // バーと丸ボタンを1つの Row にして、**まとめて画面の中央**に置く。
        // タブでバーの幅が変わっても、塊の中心は動かない（左右の余白が均等）。
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            MainTabBar(state)
            DockActionButton(state, sharing = state.tab == MainTab.MUSIC_NOW)
        }
    }
}

/**
 * v3.2-bate15: 右下の丸ボタン。土台は1個だけで、中身（アイコンと動作）だけを切り替える。
 *
 *  - 影は [MainTabBar] と同じ `Surface` + `shadowElevation = 14.dp`。
 *  - 押すと「＋」（[MorphIconButton]）と同じ 26% の角丸四角へモーフし、0.9 倍に沈む。
 *  - デザイン / 設定タブは＋（ウィジェットの追加）、at Music タブは共有。
 */
@Composable
private fun DockActionButton(state: AppState, sharing: Boolean) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    // 押したときは丸（50%）から、＋と同じ 26% の角丸四角へ。
    val corner by animateFloatAsState(
        targetValue = if (pressed) DOCK_PRESSED_CORNER_PERCENT else 50f,
        animationSpec = ExpressiveMotion.defaultSpatialSpec(),
        label = "dockCorner"
    )
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.9f else 1f,
        animationSpec = ExpressiveMotion.pressSpec(),
        label = "dockScale"
    )
    val shape = RoundedCornerShape(percent = corner.coerceIn(0f, 50f).toInt())
    Surface(
        modifier = Modifier
            .size(DOCK_ACTION_SIZE)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
        shape = shape,
        color = MaterialTheme.colorScheme.primary,
        shadowElevation = 14.dp
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(shape)
                .clickable(
                    interactionSource = interaction,
                    indication = LocalIndication.current
                ) {
                    if (sharing) state.shareMusicNow() else state.pinCurrentWidget()
                },
            contentAlignment = Alignment.Center
        ) {
            // 土台はそのまま、アイコンだけをフェードで入れ替える。
            AnimatedContent(
                targetState = sharing,
                transitionSpec = {
                    (fadeIn(spring(stiffness = 900f)) togetherWith fadeOut(spring(stiffness = 900f)))
                        .using(SizeTransform(clip = false))
                },
                label = "dockIcon"
            ) { share ->
                Icon(
                    painter = painterResource(if (share) R.drawable.ic_share else R.drawable.ic_add),
                    contentDescription = state.activity.getString(
                        if (share) R.string.share_card_action else R.string.cd_add_widget
                    ),
                    tint = MaterialTheme.colorScheme.onPrimary,
                    // v3.2: 土台 52dp に合わせてアイコンも 22.4dp（タブの 22dp と同じ）。 
                    modifier = Modifier.size(DOCK_ACTION_SIZE * 0.43f)
                )
            }
        }
    }
}

/** 右下の丸ボタンを押したときの角丸（%）。「＋」と同じ 26%。 */
internal const val DOCK_PRESSED_CORNER_PERCENT = 26f

/**
 * v3.2: 右下の丸ボタンの大きさ。
 *
 * 左のタブバーの「内枠」（[MainTabItem] の 52dp）と同じにして、バーと
 * 並べたときに大きく見えないようにする。影（14dp）は外側の 16dp の余白に収める。
 */
internal val DOCK_ACTION_SIZE = 52.dp

/**
 * パララックス横スライド。
 *
 *  - 進む: 前の画面は左へ 24% ズレて少し縮み、黒いスクリムで暗くなる。
 *          次の画面は右 32% から、**完全不透明の surface のまま** 入ってくる。
 *  - 戻る: 逆再生（サブ画面は右へ抜けるが、背景は透けない）。
 *
 * 前の画面に `alpha` をかけていた v2.1-beta3.0.2 までは、透過したぶん
 * 奥のカードや文字が見えて「重なって透ける」ように見えていた。いまは
 * 画面そのものは不透明のまま、上にスクリムを重ねて暗くしている。
 */
@Composable
fun ParallaxHost(
    route: Route,
    background: Color = MaterialTheme.colorScheme.surface,
    instant: Boolean = false,
    content: @Composable (Route) -> Unit
) {
    var current by remember { mutableStateOf(route) }
    var previous by remember { mutableStateOf<Route?>(null) }
    var forward by remember { mutableStateOf(true) }
    val progress = remember { Animatable(1f) }

    LaunchedEffect(route) {
        if (route == current) return@LaunchedEffect
        if (instant) {
            // 設定シートから開いたとき: シートが下がりながら詳細が現れるので、
            // 画面自体はアニメーションさせない（ガタつきの元になる）。
            previous = null
            current = route
            progress.snapTo(1f)
            return@LaunchedEffect
        }
        forward = route.depth >= current.depth
        previous = current
        current = route
        progress.snapTo(0f)
        progress.animateTo(
            targetValue = 1f,
            animationSpec = ExpressiveMotion.parallaxSpec()
        )
        previous = null
    }

    Box(Modifier.fillMaxSize().background(background)) {
        previous?.let { prev ->
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val p = progress.value.coerceIn(0f, 1f)
                        translationX = (if (forward) -1f else 1f) * size.width * 0.24f * p
                        scaleX = 1f - 0.05f * p
                        scaleY = 1f - 0.05f * p
                    }
            ) {
                // 前の画面も不透明の面に載せる（下の背景が透けない）。
                Box(Modifier.fillMaxSize().background(background)) {
                    content(prev)
                }
                // 暗くなるのは前の画面の上に重ねたスクリムだけ。
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = 0.32f * progress.value.coerceIn(0f, 1f) }
                        .background(Color.Black)
                )
            }
        }

        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val p = progress.value.coerceIn(0f, 1f)
                    translationX = (if (forward) 1f else -1f) * size.width * 0.32f * (1f - p)
                }
        ) {
            // 入ってくる画面は最後まで不透明（面の上に載せる）。
            // 透けバグの直し。フェードは「面」にはかけず、中身にだけかけるので、
            // 後ろの画面が透けることはない。
            Box(Modifier.fillMaxSize().background(background)) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = progress.value.coerceIn(0f, 1f) }
                ) {
                    content(current)
                }
            }
        }
    }
}


// ------------------------------------------------------- v3.1.3 移植: ダイアログ --

/**
 * 更新ドット / 右上のバージョンから開く2種類のダイアログ。
 *  - 新しい版あり → リリースノートの概要と「GitHub を開く」
 *  - 最新 / 確認失敗 → いまのバージョンと「もう一度確認」
 */
@Composable
private fun UpdateDialogs(state: AppState) {
    // ウィジェットの更新ドットから開かれたときは、そのまま確認ダイアログを出す。
    LaunchedEffect(state.openUpdateOnLaunch) {
        if (state.openUpdateOnLaunch) {
            state.openVersionInfo()
            state.consumeUpdateDialogRequest()
        }
    }
    val update = state.update
    if (state.showUpdateDialog && update != null) {
        UpdateAvailableDialog(
            update = update,
            currentVersion = BuildConfig.VERSION_NAME,
            onDismiss = { state.closeUpdateDialog() }
        )
    }
    if (state.showVersionDialog) {
        VersionInfoDialog(
            state = state,
            onOpenUpdate = { state.showAvailableUpdate() },
            onDismiss = { state.closeUpdateDialog() }
        )
    }
}
