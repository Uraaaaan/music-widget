package com.musicwidget.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * v4.0-beta1.0: 設定 > その他 > すれ違い共有。
 *
 * - 既定は OFF。スイッチを ON にしたときだけ、Android 12 以上の対応端末で
 *   権限（近くのデバイスの検索・発信）を確認してから BLE の広告とスキャンを始める。
 * - 権限を拒否したときは OFF のまま、理由を表示する。
 * - 画面の説明文は、実際に送るもの（匿名IDと楽曲タグだけ）・保存するもの
 *   （短縮コード・タグ・時刻のみ、24時間で自動消去）と一致させる。
 */
@Composable
internal fun ProximityDetail(state: AppState) {
    val context = LocalContext.current
    var revision by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (ProximityShare.hasPermissions(context)) {
            val ok = ProximityShare.setEnabled(context, true)
            message = if (ok) null else context.getString(R.string.proximity_permission_needed)
        } else {
            ProximityShare.setEnabled(context, false)
            message = context.getString(R.string.proximity_permission_needed)
        }
        revision++
    }

    LaunchedEffect(Unit) {
        // 前回 ON のままなら、画面を開いたときに広告とスキャンを再開する。
        if (ProximityShare.isEnabled(context) && ProximityShare.hasPermissions(context)) {
            runCatching { ProximityShare.start(context) }
            revision++
        }
    }

    val enabled = remember(revision) { ProximityShare.isEnabled(context) && ProximityShare.isRunning }
    val encounters = remember(revision) {
        if (ProximityShare.isSupported()) ProximityShare.encounters(context) else emptyList()
    }

    Column(Modifier.fillMaxWidth()) {
        Text(
            stringRes(R.string.proximity_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
        )

        Surface(
            shape = RoundedCornerShape(26.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                SwitchRow(
                    label = stringRes(R.string.proximity_switch_label),
                    checked = enabled,
                    onCheckedChange = { want ->
                        message = null
                        if (want) {
                            if (!ProximityShare.isSupported()) {
                                message = context.getString(R.string.proximity_unavailable_android)
                            } else if (!ProximityShare.hasPermissions(context)) {
                                launcher.launch(ProximityShare.requiredPermissions())
                            } else {
                                val ok = ProximityShare.setEnabled(context, true)
                                if (!ok) message = context.getString(R.string.proximity_permission_needed)
                            }
                        } else {
                            ProximityShare.setEnabled(context, false)
                        }
                        revision++
                    },
                    hint = stringRes(
                        if (enabled) R.string.proximity_enabled_status
                        else R.string.proximity_disabled_status
                    )
                )
            }
        }

        message?.let {
            Spacer(Modifier.height(8.dp))
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(start = 6.dp)
            )
        }

        Spacer(Modifier.height(12.dp))
        Surface(
            shape = RoundedCornerShape(26.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.fillMaxWidth().padding(18.dp)) {
                Text(
                    stringRes(R.string.proximity_privacy_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }

        Spacer(Modifier.height(14.dp))
        SectionLabel(stringRes(R.string.proximity_nearby_title))
        Surface(
            shape = RoundedCornerShape(26.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.fillMaxWidth().padding(18.dp)) {
                if (encounters.isEmpty()) {
                    Text(
                        stringRes(R.string.proximity_nearby_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    val format = remember { SimpleDateFormat("MM/dd HH:mm", Locale.getDefault()) }
                    for (entry in encounters) {
                        val track = if (entry.trackTag.isBlank()) {
                            stringRes(R.string.proximity_nearby_unknown_track)
                        } else {
                            "#" + entry.trackTag.take(4).uppercase(Locale.ROOT)
                        }
                        Text(
                            stringRes(
                                R.string.proximity_nearby_entry,
                                entry.code,
                                format.format(Date(entry.seenAtMs)) + " ・ " + track
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(vertical = 4.dp)
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = {
                        ProximityShare.clearEncounters(context)
                        revision++
                    }) {
                        Text(stringRes(R.string.proximity_clear))
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Text(
            stringRes(R.string.proximity_channel_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 6.dp)
        )
    }
}
