package com.musicwidget.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

/**
 * v3.2-bate6: 新機能「Music Now」。
 *
 *  - 上部ヒーロー: 期間（月 / 年間まとめ）と総再生時間を大きく出す。
 *  - よく聴いた曲（トップ5）: 回数つきのリスト（v3.2-bate14 で右のジャケ写を削除）。
 *  - よく聴いたアーティスト: 回数＋再生時間。
 *
 * 本人の指定で、ジャンル・シーンなどのカードは入れない（この3つだけ）。
 */
@Composable
fun MusicNowScreen(state: AppState) {
    val context = LocalContext.current
    // v3.3.5: 集計が OFF のときは 3 秒ごとの再読込を止める。
    val atMusicOn = remember(state.revision) { state.atMusicEnabled() }
    // 再生中は数秒おきに読み直して、ヒーローの数字を生かしておく。
    var tick by remember { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(state.tab, atMusicOn, lifecycleOwner) {
        if (state.tab != MainTab.MUSIC_NOW || !atMusicOn) return@LaunchedEffect
        // v3.3.5: 画面が前面（RESUMED）のときだけ回す（バックグラウンドでは止める）。
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                delay(3_000)
                tick++
            }
        }
    }
    val period = state.musicNowPeriod
    val snapshot = remember(period, tick, state.revision) {
        MusicNowRepository.snapshot(context, period)
    }
    val periods = remember(tick, state.revision) {
        MusicNowRepository.periods(context)
    }
    // v3.2-bate8: 右上のグラフ用に、直近7日の実データ（日ごとの秒数）も読む。
    val days = remember(tick, state.revision) {
        MusicNowRepository.recentDays(context)
    }
    // v3.3.2: トップ曲を長押ししたときの「集計から除外」確認。
    var excludeTarget by remember { mutableStateOf<MusicNowRepository.SongStat?>(null) }

    Box(Modifier.fillMaxSize()) {
        // v4.0-beta1.0: at Music 刷新。カラフルなメッシュ風グラデーションの背景。
        AtMusicBackdrop(Modifier.fillMaxSize())
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                // v3.2-bate8: 下部のフローティングバーが「よく聴いたアーティスト」の
                // 3〜5位に被らないよう、下の余白を 196 → 236dp に広げた。
                .padding(start = 18.dp, end = 18.dp, top = 0.dp, bottom = 236.dp)
        ) {
            Header(
                state,
                titleRes = R.string.music_now_title,
                subtitleRes = null,
                lightTitle = true
            )
            // v3.2-bate13: 集計が OFF のときは、その旨を先に案内する
            // （過去の保存データは消さないので、下の集計はそのまま見せる）。
            if (!atMusicOn) {
                AtMusicOffNotice()
            }
            // v3.2-bate9: 集計のリセットは「設定 > リセット」へ集約した（画面の ↻ は廃止）。
            MusicNowHero(snapshot, periods, days, state = state)
            if (snapshot.isEmpty) {
                MusicNowEmpty()
            } else {
                Spacer(Modifier.height(8.dp))
                TopSongsCard(snapshot, onExclude = { excludeTarget = it })
                Spacer(Modifier.height(10.dp))
                TopArtistsCard(snapshot)
            }
            Spacer(Modifier.height(12.dp))
            Text(
                stringRes(R.string.music_now_play_count_note),
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.8f),
                modifier = Modifier.padding(start = 6.dp)
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringRes(R.string.settings_version, BuildConfig.VERSION_NAME),
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.7f),
                modifier = Modifier.padding(start = 6.dp)
            )
        }
    }

    // v3.3.2: 集計から除外する前に、必ず確認する（誤操作でも履歴は消えない）。
    val target = excludeTarget
    if (target != null) {
        BackHandler { excludeTarget = null }
        AlertDialog(
            properties = DialogProperties(dismissOnClickOutside = false),
            onDismissRequest = { excludeTarget = null },
            title = { Text(stringRes(R.string.music_now_exclude_title)) },
            text = {
                Text(
                    stringRes(R.string.music_now_exclude_message, target.title),
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    excludeTarget = null
                    state.excludeMusicNowTrack(target.title, target.artist)
                }) {
                    Text(
                        stringRes(R.string.music_now_exclude_do),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { excludeTarget = null }) {
                    Text(stringRes(R.string.music_now_exclude_cancel))
                }
            }
        )
    }
}

// ------------------------------------------------------------------- ヒーロー --

@Composable
private fun MusicNowHero(
    snapshot: MusicNowRepository.MonthSnapshot,
    periods: List<MusicNowRepository.PeriodLabel>,
    days: List<MusicNowRepository.DayStat>,
    state: AppState
) {
    var open by remember { mutableStateOf(false) }
    val title = periodTitle(state.musicNowPeriod, periods)
    // v3.2-bate13: 「毎月1日にリセット」は削除（本人の指定）。年間まとめの
    // 説明だけ残す。
    val subtitle = if (state.musicNowPeriod is MusicNowRepository.Period.Year) {
        stringRes(R.string.music_now_year_sub)
    } else {
        null
    }
    // v4.0-beta1.0: at Music 刷新。ヒーローは明るいアンバーのカード（濃色の文字）。
    Surface(
        modifier = Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 4.dp),
        shape = RoundedCornerShape(28.dp),
        color = AT_MUSIC_HERO_BG
    ) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp)) {
        Box(Modifier.fillMaxWidth()) {
            Row(
                Modifier
                    .clip(CircleShape)
                    .clickable { open = true }
                    .padding(vertical = 4.dp, horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = AT_MUSIC_HERO_INK
                )
                Spacer(Modifier.width(4.dp))
                Icon(
                    painter = painterResource(R.drawable.ic_chevron_down),
                    contentDescription = null,
                    tint = AT_MUSIC_HERO_INK,
                    modifier = Modifier.size(16.dp)
                )
                if (subtitle != null) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "· $subtitle",
                        style = MaterialTheme.typography.labelSmall,
                        color = AT_MUSIC_HERO_SUB
                    )
                }
            }
            androidx.compose.material3.DropdownMenu(
                expanded = open,
                onDismissRequest = { open = false },
                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest
            ) {
                for (entry in periods) {
                    val available = !(entry.period is MusicNowRepository.Period.Year) ||
                        MusicNowRepository.yearAvailable(
                            (entry.period as MusicNowRepository.Period.Year).year,
                            currentMonthKey = MusicNowRepository.monthKey()
                        )
                    androidx.compose.material3.DropdownMenuItem(
                        enabled = available,
                        text = {
                            Column {
                                Text(
                                    entry.title,
                                    fontWeight = if (entry.period == state.musicNowPeriod)
                                        FontWeight.SemiBold else FontWeight.Normal
                                )
                                Text(
                                    entry.subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AT_MUSIC_HERO_SUB
                                )
                            }
                        },
                        onClick = {
                            state.selectMusicNowPeriod(entry.period)
                            open = false
                        }
                    )
                }
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(top = 2.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        painter = painterResource(R.drawable.ic_headphones),
                        contentDescription = null,
                        tint = AT_MUSIC_HERO_INK,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringRes(R.string.music_now_hero_caption),
                        style = MaterialTheme.typography.bodyMedium,
                        color = AT_MUSIC_HERO_SUB
                    )
                }
                Spacer(Modifier.height(2.dp))
                val parts = durationParts(snapshot.totalSeconds)
                // v3.2.1: 数字と単位の**ベースライン**を揃える。
                // 以前は小さい単位を `padding(bottom = …)` で持ち上げていたため、
                // フォントや端末密度で底辺がずれて「35分」が浮いていた（実機スクショ）。
                // 同じ行の中でサイズが違っても、行の基準線で一直線に並べる。
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        parts.first.toString(),
                        style = MaterialTheme.typography.displayLarge.copy(fontSize = 52.sp),
                        fontWeight = FontWeight.Bold,
                        color = AT_MUSIC_HERO_INK,
                        modifier = Modifier.alignByBaseline()
                    )
                    Text(
                        stringRes(R.string.music_now_hours_unit),
                        style = MaterialTheme.typography.titleMedium,
                        color = AT_MUSIC_HERO_SUB,
                        modifier = Modifier.padding(start = 3.dp).alignByBaseline()
                    )
                    Text(
                        parts.second.toString(),
                        style = MaterialTheme.typography.displaySmall.copy(fontSize = 34.sp),
                        fontWeight = FontWeight.SemiBold,
                        color = AT_MUSIC_HERO_INK,
                        modifier = Modifier.padding(start = 10.dp).alignByBaseline()
                    )
                    Text(
                        stringRes(R.string.music_now_minutes_unit),
                        style = MaterialTheme.typography.titleMedium,
                        color = AT_MUSIC_HERO_SUB,
                        modifier = Modifier.padding(start = 3.dp).alignByBaseline()
                    )
                }
            }
            TrendGraph(
                days = days,
                plays = snapshot.totalPlays,
                seconds = snapshot.totalSeconds,
                // v3.3: 左の再生時間表示とぶつからない範囲で一回り大きくした
                // （104×94 → 122×106。7日分の棒と矢印が見やすくなる）。
                modifier = Modifier.width(122.dp).height(106.dp).padding(end = 2.dp),
                barInk = AT_MUSIC_HERO_INK,
                lineStart = AT_MUSIC_HERO_ACCENT,
                lineEnd = AT_MUSIC_HERO_ACCENT2
            )
        }
    }
    }
}

/** 期間の見出し（月 / 年）。保存済みの一覧に名前があればそれを使う。 */
private fun periodTitle(
    period: MusicNowRepository.Period,
    periods: List<MusicNowRepository.PeriodLabel>
): String {
    periods.firstOrNull { it.period == period }?.title?.let { return it }
    return MusicNowRepository.periodTitle(period)
}

/** 「18時間 42分」用に、時間と分へ分ける。 */
internal fun durationParts(seconds: Long): Pair<Long, Long> {
    val safe = seconds.coerceAtLeast(0L)
    val hours = safe / 3600L
    val minutes = (safe % 3600L + 30L) / 60L
    return if (minutes >= 60L) hours + 1L to 0L else hours to minutes
}

/** 「4時間38分」「42分」の1行表記。 */
internal fun durationText(seconds: Long): String {
    val (h, m) = durationParts(seconds)
    return if (h > 0) "${h}時間${m}分" else "${m}分"
}

/**
 * v3.2-bate8: ヒーロー右のチャート（コンセプト mw_v32b8_concept_v3.png）。
 *
 *  - 曜日は出さない。
 *  - 背景に **今週（直近7日）の実データ** の薄い棒グラフを敷く。棒と棒の隙間は
 *    ゼロ（0dp）でピタッとつなげ、上の角だけ少し丸くする。
 *  - その上に、落ち着いた2色グラデーションの右上がり矢印を重ねる。先端の傘
 *    （矢尻の三角）は大きくハッキリさせる。
 *
 * 数字がまだ無い（旧データで日別を持っていない）ときは、棒をゆるい上り坂にして
 * 「増えていく」形だけを見せる（矢印は同じ）。
 */
@Composable
private fun TrendGraph(
    days: List<MusicNowRepository.DayStat>,
    plays: Int,
    seconds: Long,
    modifier: Modifier = Modifier,
    // v4.0-beta1.0: カードの背景色に合わせて色を差し替えられるようにした。
    barInk: Color = MaterialTheme.colorScheme.onSurface,
    lineStart: Color = MaterialTheme.colorScheme.primary,
    lineEnd: Color = lerp(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.tertiary, 0.55f)
) {
    // 2色グラデーション（既定は青〜紫系）。虹色にはしない。
    val start = lineStart
    val end = lineEnd
    val heights = remember(days, plays, seconds) { barHeights(days, seconds) }
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas
        val bottom = h - 1.dp.toPx()
        val barW = w / heights.size
        val maxBar = h * TREND_BAR_MAX_FRACTION
        // ---- 背景の棒グラフ（隙間 0dp・上だけ丸い） ----
        val barPaint = barInk.copy(alpha = 0.13f)
        heights.forEachIndexed { index, value ->
            val bh = (maxBar * value).coerceAtLeast(1.dp.toPx())
            val left = index * barW
            val top = bottom - bh
            val radius = minOf(barW * 0.5f, 4.dp.toPx())
            val path = Path().apply {
                moveTo(left, bottom)
                lineTo(left, top + radius)
                quadraticTo(left, top, left + radius, top)
                lineTo(left + barW - radius, top)
                quadraticTo(left + barW, top, left + barW, top + radius)
                lineTo(left + barW, bottom)
                close()
            }
            drawPath(path, barPaint)
        }
        // ---- 右上がり矢印 ----
        val arrow = arrowPoints(heights, w, h, bottom)
        if (arrow.size < 2) return@Canvas
        val stroke = 3.6f.dp.toPx()
        val tip = arrow.last()
        val prev = arrow[arrow.size - 2]
        val dx = tip.x - prev.x
        val dy = tip.y - prev.y
        val len = kotlin.math.sqrt(dx * dx + dy * dy).coerceAtLeast(0.001f)
        val ux = dx / len
        val uy = dy / len
        val headLen = 12.dp.toPx()
        val headHalf = 7f.dp.toPx()
        // 傘の根本（先端から headLen 戻った点）を軸に、左右へ headHalf。
        val baseX = tip.x - ux * headLen
        val baseY = tip.y - uy * headLen
        val brush = Brush.linearGradient(
            colors = listOf(start, end),
            start = Offset(arrow.first().x, arrow.first().y),
            end = Offset(tip.x, tip.y)
        )
        // 線は傘の根本まで引く（先端で切れて、傘が浮いて見えないように）。
        val line = Path().apply {
            moveTo(arrow.first().x, arrow.first().y)
            for (i in 1 until arrow.size - 1) lineTo(arrow[i].x, arrow[i].y)
            lineTo(baseX, baseY)
        }
        drawPath(
            line,
            brush,
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        // 先端の傘（大きめの三角）。
        val nx = -uy
        val ny = ux
        val head = Path().apply {
            moveTo(tip.x, tip.y)
            lineTo(baseX + nx * headHalf, baseY + ny * headHalf)
            lineTo(baseX - nx * headHalf, baseY - ny * headHalf)
            close()
        }
        drawPath(head, brush)
    }
}

/**
 * v3.2-bate8: 棒の高さ（0..1、古い日→今日の7本）。
 *
 * 実データがある日はその比率。全部 0（まだ日別を保存していない旧データ）の
 * ときは、ゆるい上り坂にして「今週の流れ」の形だけを見せる。
 */
internal fun barHeights(days: List<MusicNowRepository.DayStat>, fallbackSeconds: Long = 0L): List<Float> {
    val values = days.map { it.seconds.coerceAtLeast(0L) }
    if (values.isEmpty()) return listOf(0.18f, 0.26f, 0.3f, 0.44f, 0.38f, 0.62f, 0.8f)
    val max = values.maxOrNull() ?: 0L
    if (max <= 0L) {
        // 日別がまだ無い: 月の合計があれば、その月の雰囲気に合わせた上り坂。
        val lift = if (fallbackSeconds > 0L) 0.22f else 0.14f
        return values.indices.map { i -> (0.2f + lift * i / (values.size - 1).coerceAtLeast(1)) }
    }
    return values.map { v ->
        // 最小でも 12% は出して、0 の日も棒の存在が分かるようにする。
        val ratio = v.toFloat() / max
        (ratio * 0.85f + 0.15f).coerceIn(0.15f, 1f)
    }
}

/** v3.3.1: 棒グラフの高さの上限（Canvas の高さに対する割合）。 */
internal const val TREND_BAR_MAX_FRACTION = 0.72f

/**
 * v3.2-bate8: 矢印の折れ線。各バーの「上端」をたどる。
 * 最初の点は左下の外れ、最後の点は右上（傘の先）。
 *
 * v3.3: 最後の点だけを右上へ飛ばす処理（以前の `width * 0.85f`, `height * 0.24f`）を
 * やめた。そのせいで7日目の値が低い日でも矢印だけが右上へ跳ね、最後の棒と向きが
 * ちぐはぐになっていた。いまは7日分すべて、実データの高さ（[barHeights]）を
 * そのままなぞる。先端は最後の棒の中央に置き、傘は「前の点 → 最後の点」の向きに
 * 合わせて描く（呼び出し側）。全0日のフォールバック（ゆるい上り坂）でも同じ。
 *
 * v3.3.1: 棒の高さは `height * [TREND_BAR_MAX_FRACTION]`（0.72h）なのに、
 * 矢印だけ 0.80h ＋ 0.06h 上を通していたため、棒とずれて浮いて見えていた
 * （本人の「矢印がグラフの中央を通ってない」）。棒と同じ式（上端）に合わせる。
 */
internal fun arrowPoints(
    heights: List<Float>,
    width: Float,
    height: Float,
    bottomPx: Float = height - 1f
): List<Offset> {
    if (heights.isEmpty()) return listOf(Offset(0f, bottomPx), Offset(width, 0f))
    // v3.3.5: 棒グラフと同じ基準（h - 1dp）を共有できるよう bottomPx を受け取る。
    val bottom = bottomPx.coerceIn(0f, height)
    val maxBar = height * TREND_BAR_MAX_FRACTION
    val barW = width / heights.size
    return heights.mapIndexed { index, value ->
        val x = barW * index + barW * 0.5f
        val y = (bottom - maxBar * value).coerceIn(0f, bottom)
        Offset(x, y)
    }
}

/**
 * v3.2-bate13: at Music の集計が OFF のときの案内。
 *
 * 過去に保存した集計は消していないので、下の数字はそのまま見せる。
 */
@Composable
private fun AtMusicOffNotice() {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = AT_MUSIC_INDIGO_CARD,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_music_note),
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(22.dp)
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    stringRes(R.string.at_music_off_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    stringRes(R.string.at_music_off_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White
                )
            }
        }
    }
}

@Composable
private fun MusicNowEmpty() {
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = AT_MUSIC_INDIGO_CARD,
        modifier = Modifier.fillMaxWidth().padding(top = 10.dp)
    ) {
        Column(
            Modifier.fillMaxWidth().padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF4B3A8A)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_music_note),
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(30.dp)
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(
                stringRes(R.string.music_now_empty_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = Color.White
            )
            Spacer(Modifier.height(4.dp))
            Text(
                stringRes(R.string.music_now_empty_body),
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.8f),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
        }
    }
}

// --------------------------------------------------------------- トップソング --

@Composable
private fun TopSongsCard(
    snapshot: MusicNowRepository.MonthSnapshot,
    onExclude: (MusicNowRepository.SongStat) -> Unit
) {
    val songs = snapshot.songs.take(5)
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = AT_MUSIC_SONGS_BG,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.fillMaxWidth().padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringRes(R.string.music_now_top_songs),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White
                )
            }
            Spacer(Modifier.height(12.dp))
            // v3.2-bate14: 右側のジャケ写（音符の枠）を削除し、曲名が横幅いっぱい
            // 使えるようにした（本人の実機フィードバック）。1〜5位だけを縦に並べる。
            Column(Modifier.fillMaxWidth()) {
                for ((index, song) in songs.withIndex()) {
                    SongRow(rank = index + 1, song = song, onLongPress = { onExclude(song) })
                    if (index != songs.lastIndex) Spacer(Modifier.height(10.dp))
                }
            }
            // v3.3.5: 長押しの案内テキストは削除した（本人の指定）。長押しで集計から
            // 除外できる機能自体は SongRow の onLongPress としてそのまま残している。
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SongRow(
    rank: Int,
    song: MusicNowRepository.SongStat,
    onLongPress: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = { /* タップでは何もしない（曲の画面は開かない）。 */ },
                onLongClick = onLongPress
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // v4.0-beta1.0: 順位はカラフルな丸チップに。
        val rankBg = when (rank) {
            1 -> AT_MUSIC_RANK_1
            2 -> AT_MUSIC_RANK_2
            3 -> AT_MUSIC_RANK_3
            else -> Color.White.copy(alpha = 0.16f)
        }
        val rankInk = if (rank <= 3) Color(0xFF2A1400) else Color.White
        Box(
            Modifier.size(24.dp).clip(CircleShape).background(rankBg),
            contentAlignment = Alignment.Center
        ) {
            Text(
                rank.toString(),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (rank == 1) FontWeight.Bold else FontWeight.Medium,
                color = rankInk
            )
        }
        Spacer(Modifier.width(6.dp))
        Column(Modifier.weight(1f)) {
            Text(
                song.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (rank == 1) FontWeight.SemiBold else FontWeight.Normal,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                song.artist,
                style = MaterialTheme.typography.labelSmall,
                color = AT_MUSIC_LAVENDER,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(6.dp))
        Text(
            stringRes(R.string.music_now_plays, song.plays),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = AT_MUSIC_AMBER_TEXT
        )
    }
}

// ------------------------------------------------------------ トップアーティスト --

@Composable
private fun TopArtistsCard(snapshot: MusicNowRepository.MonthSnapshot) {
    val artists = snapshot.artists.take(5)
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = AT_MUSIC_INDIGO_CARD,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.fillMaxWidth().padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringRes(R.string.music_now_top_artists),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White
                )
            }
            Spacer(Modifier.height(10.dp))
            for ((index, artist) in artists.withIndex()) {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        (index + 1).toString(),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (index == 0) FontWeight.Bold else FontWeight.Medium,
                        color = if (index == 0) AT_MUSIC_AMBER_TEXT
                        else AT_MUSIC_LAVENDER,
                        modifier = Modifier.width(24.dp)
                    )
                    Text(
                        artist.artist,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (index == 0) FontWeight.SemiBold else FontWeight.Normal,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringRes(
                            R.string.music_now_plays_time,
                            artist.plays,
                            durationText(artist.seconds)
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = AT_MUSIC_LAVENDER
                    )
                }
            }
        }
    }
}

// ------------------------------------------------------------------- 設定タブ --

/**
 * v3.2-bate6: 下部バーの「設定」タブ。
 *
 * v3.2-bate8: 並びを分かりやすく組み直した（準備 → 対応アプリ → アプリテーマ →
 * 使い方 → バグ報告・お問い合わせ → その他）。「サポート」の見出しは削除し、
 * ヘッダー直下の「設定」の重複（見出しもサブタイトルも「設定」）も直した。
 */
@Composable
fun SettingsTab(state: AppState) {
    val context = LocalContext.current
    val look = remember(state.revision, state.themeVersion) { Look.read(context) }
    // v3.2-bate9: 「バグ報告・お問い合わせ」は、いきなりブラウザを開かず確認してから。
    var confirmInquiry by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 18.dp, end = 18.dp, top = 0.dp, bottom = 212.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    stringRes(R.string.tab_settings),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                // v3.2-bate8: ここが「設定 / 設定」と重複していたので、アプリ名にした。
                Text(
                    stringRes(R.string.app_name),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            StatusPill(granted = state.granted, onClick = { state.open(Route.PREPARE) })
        }

        Spacer(Modifier.height(4.dp))
        // v3.2-bate10: 設定タブ直下は「対応アプリ → アプリテーマ →
        // バグ報告・お問い合わせ → その他」の4項目だけにした（本人の指定）。
        // 「準備」「使い方」「リセット」は「その他」の中へ移した。
        SheetItem(
            iconRes = R.drawable.ic_apps,
            title = stringRes(R.string.players_label),
            subtitle = stringRes(
                R.string.sheet_players_count_subtitle,
                look.players.size,
                // v3.3-beta4: 分母は外部設定で追加されたアプリも含めた人数。
                NowPlaying.supportedPackages(context).size
            ),
            badge = SheetBadge.Players,
            index = 0
        ) { state.open(Route.PLAYERS) }
        SheetItem(
            iconRes = R.drawable.ic_palette,
            title = stringRes(R.string.app_theme_label),
            subtitle = stringRes(R.string.sheet_theme_subtitle),
            badge = SheetBadge.Theme,
            index = 1
        ) { state.open(Route.THEME) }
        // v4.0-beta1.0: 設定 > 言語。
        SheetItem(
            iconRes = R.drawable.ic_language,
            title = stringRes(R.string.language_title),
            subtitle = stringRes(R.string.language_sheet_subtitle),
            badge = SheetBadge.Theme,
            index = 2
        ) { state.open(Route.LANGUAGE) }
        // v3.2-bate13: at Music の集計 ON / OFF を設定直下に追加。
        SheetItem(
            iconRes = R.drawable.ic_music_note,
            title = stringRes(R.string.at_music_label),
            subtitle = stringRes(
                R.string.at_music_collect_summary,
                state.atMusicStateLabel()
            ),
            badge = SheetBadge.Theme,
            index = 3
        ) { state.open(Route.AT_MUSIC) }
        SheetItem(
            iconRes = R.drawable.ic_mail,
            title = stringRes(R.string.inquiry_title),
            subtitle = stringRes(R.string.inquiry_subtitle),
            badge = SheetBadge.Inquiry,
            index = 4
        ) { confirmInquiry = true }
        SheetItem(
            iconRes = R.drawable.ic_more,
            title = stringRes(R.string.misc_title),
            subtitle = null,
            badge = SheetBadge.Misc,
            index = 5
        ) { state.open(Route.MISC) }

        if (confirmInquiry) {
            // v3.3-beta7: ダイアログを出したまま戻るジェスチャーをすると、シートごと
            // 閉じてホーム画面に戻ってしまっていた。ダイアログを出している間は、
            // 戻るをここで受けてダイアログだけを閉じる。
            BackHandler { confirmInquiry = false }
            AlertDialog(
                // v3.3: 範囲外をタップしても閉じない（誤操作で入力・確認を消さない）。
                properties = DialogProperties(dismissOnClickOutside = false),
                onDismissRequest = { confirmInquiry = false },
                title = { Text(stringRes(R.string.inquiry_title)) },
                text = { Text(stringRes(R.string.inquiry_confirm_message)) },
                confirmButton = {
                    androidx.compose.material3.TextButton(onClick = {
                        confirmInquiry = false
                        state.openInquiry()
                    }) {
                        Text(stringRes(R.string.inquiry_confirm_open))
                    }
                },
                dismissButton = {
                    androidx.compose.material3.TextButton(onClick = { confirmInquiry = false }) {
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


// ------------------------------------------------------ v4.0-beta1.0: 背景と色 --//

/** at Music 刷新の固定配色（ライト / ダークどちらでも高コントラストになる）。 */
private val AT_MUSIC_HERO_BG = Color(0xFFFFE7B3)
private val AT_MUSIC_HERO_INK = Color(0xFF2A1A00)
private val AT_MUSIC_HERO_SUB = Color(0xFF6B5230)
private val AT_MUSIC_HERO_ACCENT = Color(0xFFD9480F)
private val AT_MUSIC_HERO_ACCENT2 = Color(0xFF8B2FD6)
private val AT_MUSIC_SONGS_BG = Color(0xFF6D28D9)
private val AT_MUSIC_INDIGO_CARD = Color(0xFF24164E)
private val AT_MUSIC_LAVENDER = Color(0xFFE4D8FF)
private val AT_MUSIC_AMBER_TEXT = Color(0xFFFFD58A)
private val AT_MUSIC_RANK_1 = Color(0xFFFFC857)
private val AT_MUSIC_RANK_2 = Color(0xFFFF9E6B)
private val AT_MUSIC_RANK_3 = Color(0xFFFF7AB6)

/**
 * v4.0-beta1.0: at Music の背景。Apple Music Replay 風のカラフルなメッシュ／ぼかし風グラデ。
 *
 * ぼかし（RenderEffect）は API 31 以降でしか使えないので、大きな放射グラデを
 * 重ねて「にじんだ色の面」を作る（リキッドグラスなどの半透明ガラス表現は使わない）。
 */
@Composable
private fun AtMusicBackdrop(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas
        // 下地: 紫がかった濃色。
        drawRect(color = Color(0xFF3A1560))
        fun blob(cx: Float, cy: Float, radius: Float, color: Color, alpha: Float) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(color.copy(alpha = alpha), color.copy(alpha = 0f)),
                    center = Offset(cx, cy),
                    radius = radius
                ),
                radius = radius,
                center = Offset(cx, cy)
            )
        }
        blob(w * 0.10f, h * 0.06f, w * 0.85f, Color(0xFFFF5E62), 0.85f) // コーラル
        blob(w * 0.95f, h * 0.18f, w * 0.80f, Color(0xFFE040FB), 0.70f) // マゼンタ
        blob(w * 0.50f, h * 0.52f, w * 0.95f, Color(0xFF7C2AE8), 0.80f) // バイオレット
        blob(w * 0.08f, h * 0.90f, w * 0.80f, Color(0xFFFF9A3C), 0.75f) // アンバー
        blob(w * 0.95f, h * 0.98f, w * 0.75f, Color(0xFFFF4E8B), 0.55f) // ピンク
    }
}
