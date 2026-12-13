package com.musicwidget.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * v3.3-beta1: 設定 > その他 > ラボ > 外部設定。
 *
 * ChatGPT 指示書 6 のレイアウト:
 *   - 外部設定を利用する（初期 OFF）
 *   - 設定データの取得先（固定 URL。変更はできない）
 *   - 今すぐ更新（手動のみ。更新中はプログレス）
 *   - 現在の設定データのバージョン / 最終取得日時 / 状態
 *
 * OFF のときは外部データを参照せず、APK 内の標準設定で動く。ラボ機能の
 * 個別 ON/OFF と、外部設定の利用 ON/OFF は別物として扱う。
 */
@Composable
internal fun RemoteConfigDetail(state: AppState) {
    val revision = state.revision
    val remoteVersion = state.remoteVersion
    val snapshot = remember(revision, remoteVersion) { state.remoteState() }
    val updating = state.remoteUpdating
    val presets = remember(revision, remoteVersion) { state.remoteWidgetPresets() }
    val tips = remember(revision, remoteVersion) { state.remoteTips() }

    Text(
        stringRes(R.string.remote_screen_hint),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 2.dp, bottom = 10.dp)
    )

    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            SwitchRow(
                label = stringRes(R.string.remote_enable_label),
                checked = snapshot.enabled,
                onCheckedChange = { state.setRemoteConfigEnabled(it) },
                hint = stringRes(R.string.remote_enable_hint)
            )
        }
    }

    Spacer(Modifier.height(14.dp))
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            InfoRow(stringRes(R.string.remote_source_label), stringRes(R.string.remote_source_value))
            Spacer(Modifier.height(10.dp))
            InfoRow(
                stringRes(R.string.remote_version_label),
                if (snapshot.version > 0) "v${snapshot.version}"
                else stringRes(R.string.remote_not_fetched)
            )
            Spacer(Modifier.height(10.dp))
            InfoRow(
                stringRes(R.string.remote_fetched_label),
                formatTime(snapshot.fetchedAt)
            )
            if (snapshot.expiresAt > 0) {
                Spacer(Modifier.height(10.dp))
                InfoRow(stringRes(R.string.remote_expires_label), formatTime(snapshot.expiresAt))
            }
            Spacer(Modifier.height(10.dp))
            InfoRow(stringRes(R.string.remote_status_label), statusText(snapshot.status))

            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = { state.updateRemoteConfig() },
                    enabled = snapshot.enabled && !updating,
                    shape = RoundedCornerShape(16.dp)
                ) {
                    if (updating) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(Modifier.size(10.dp))
                        Text(stringRes(R.string.remote_updating))
                    } else {
                        Text(stringRes(R.string.remote_update_button))
                    }
                }
            }
        }
    }

    if (!snapshot.enabled) {
        Spacer(Modifier.height(10.dp))
        Text(
            stringRes(R.string.remote_off_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 6.dp)
        )
    } else if (snapshot.applied) {
        Spacer(Modifier.height(10.dp))
        Text(
            stringRes(R.string.remote_cached_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 6.dp)
        )
    }

    // ------------------------------------------------------------ プリセット --//
    if (snapshot.enabled && presets.isNotEmpty()) {
        Spacer(Modifier.height(16.dp))
        Text(
            stringRes(R.string.remote_available_designs),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(start = 6.dp, bottom = 6.dp)
        )
        SegmentGroup(
            options = listOf(
                SegmentOption("", stringRes(R.string.remote_use_builtin))
            ) + presets.map { SegmentOption(it.id, it.name) },
            selected = WidgetPrefs.remoteWidgetPreset(state.activity),
            onSelect = { state.setRemoteWidgetPreset(it) }
        )
        // v3.3-beta3: 円形・円形（丸ジャケ）・レコード・全面ジャケットは
        // 描画の仕組みが別で、外部のデザインプリセットは適用されない。
        // 選べるのに変わらない、という状態を作らないよう、ここではっきり書く。
        val design = WidgetPrefs.m3Design(state.activity)
        if (!RemoteConfigApplier.widgetPresetSupported(design)) {
            Spacer(Modifier.height(6.dp))
            Text(
                stringRes(R.string.remote_design_not_supported),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 6.dp)
            )
        }
    }

    if (tips.isNotEmpty()) {
        Spacer(Modifier.height(18.dp))
        for (tip in tips) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
            ) {
                Column(Modifier.padding(18.dp)) {
                    Text(
                        tip.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (tip.body.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            tip.body,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun statusText(status: String): String = stringRes(
    when (status) {
        RemoteConfigStatus.OK -> R.string.remote_status_ok
        RemoteConfigStatus.FETCH_FAILED -> R.string.remote_status_fetch_failed
        RemoteConfigStatus.SIGNATURE_FAILED -> R.string.remote_status_signature_failed
        RemoteConfigStatus.INVALID -> R.string.remote_status_invalid
        RemoteConfigStatus.EXPIRED -> R.string.remote_status_expired
        RemoteConfigStatus.ROLLBACK -> R.string.remote_status_rollback
        RemoteConfigStatus.OLD_APP -> R.string.remote_status_old_app
        RemoteConfigStatus.TOO_LARGE -> R.string.remote_status_too_large
        RemoteConfigStatus.DISABLED -> R.string.remote_status_disabled
        else -> R.string.remote_status_none
    }
)

private val TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm")

private fun formatTime(millis: Long): String {
    if (millis <= 0L) return "—"
    return try {
        TIME_FORMAT.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))
    } catch (t: Throwable) {
        "—"
    }
}
