package com.musicwidget.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * v4.0-beta1.0: おやすみタイマーのダイアログ。
 *
 * 作動中は残り時間（または残り曲数）を1秒ごとに更新して表示し、キャンセルできる。
 * 作動していないときは「あと◯分」（5/15/30/45/60/90）と「あと◯曲」（1/2/3/5/10）を選ぶ。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SleepTimerDialog(state: AppState) {
    if (!state.showSleepTimer) return
    val context = LocalContext.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(state.showSleepTimer) {
        if (!state.showSleepTimer) return@LaunchedEffect
        while (true) {
            now = System.currentTimeMillis()
            tick++
            delay(1_000)
        }
    }
    val timer = remember(tick, now) { SleepTimer.state(context) }

    AlertDialog(
        onDismissRequest = { state.closeSleepTimer() },
        title = { Text(stringRes(R.string.sleep_timer_title)) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                if (timer.active) {
                    val headline = if (timer.mode == SleepTimer.MODE_MINUTES) {
                        val remaining = SleepTimer.remainingMs(timer, now)
                        val minutesLeft = ((remaining + 59_999L) / 60_000L).coerceAtLeast(1L).toInt()
                        stringRes(
                            R.string.sleep_timer_remaining_time,
                            minutesLeft,
                            SleepTimer.formatRemaining(remaining)
                        )
                    } else {
                        stringRes(R.string.sleep_timer_remaining_tracks, timer.remainingTracks)
                    }
                    Text(
                        headline,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        stringRes(R.string.sleep_timer_active_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        stringRes(R.string.sleep_timer_minutes_label),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        for (minutes in SleepTimer.MINUTE_CHOICES) {
                            FilledTonalButton(onClick = {
                                SleepTimer.startMinutes(context, minutes)
                                MusicNotificationListener.requestProgressSync(context)
                                now = System.currentTimeMillis()
                                tick++
                            }) {
                                Text(stringRes(R.string.sleep_timer_minutes_option, minutes))
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Text(
                        stringRes(R.string.sleep_timer_tracks_label),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        for (tracks in SleepTimer.TRACK_CHOICES) {
                            FilledTonalButton(onClick = {
                                SleepTimer.startTracks(context, tracks)
                                MusicNotificationListener.requestProgressSync(context)
                                now = System.currentTimeMillis()
                                tick++
                            }) {
                                Text(stringRes(R.string.sleep_timer_tracks_option, tracks))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { state.closeSleepTimer() }) {
                Text(stringRes(R.string.sleep_timer_close))
            }
        },
        dismissButton = if (timer.active) {
            {
                TextButton(onClick = {
                    SleepTimer.cancel(context)
                    now = System.currentTimeMillis()
                    tick++
                }) {
                    Text(
                        stringRes(R.string.sleep_timer_cancel),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        } else {
            null
        }
    )
}

/** ヘッダー右上（バージョンの右隣）に置く、おやすみタイマーのボタン。 */
@Composable
fun SleepTimerHeaderButton(state: AppState) {
    val context = LocalContext.current
    val active = remember(state.revision, state.showSleepTimer) { SleepTimer.isActive(context) }
    Box(
        modifier = Modifier
            .padding(start = 6.dp)
            .size(40.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable { state.openSleepTimer() },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_sleep_timer),
            contentDescription = stringRes(R.string.cd_sleep_timer),
            tint = if (active) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp)
        )
        if (active) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 7.dp, end = 7.dp)
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.error)
            )
        }
    }
}
