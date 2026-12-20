package com.musicwidget.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/**
 * v4.0-beta1.0: 設定 > 言語。
 *
 * 端末に合わせる / 日本語 / English / 简体中文 / 한국어。
 * 選ぶと保存して画面を作り直す（[AppState.setAppLanguage]）。
 * 言語の資源は values / values-en / values-zh-rCN / values-ko。
 */
@Composable
internal fun LanguageDetail(state: AppState) {
    val context = LocalContext.current
    val current = remember(state.themeVersion) { AppLanguage.setting(context) }
    Column(Modifier.fillMaxWidth()) {
        Text(
            stringRes(R.string.language_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
        )
        SectionLabel(stringRes(R.string.language_subtitle))
        SegmentGroup(
            options = listOf(
                SegmentOption(AppLanguage.SYSTEM, stringRes(R.string.language_system)),
                SegmentOption(AppLanguage.JA, stringRes(R.string.language_ja)),
                SegmentOption(AppLanguage.EN, stringRes(R.string.language_en)),
                SegmentOption(AppLanguage.ZH, stringRes(R.string.language_zh)),
                SegmentOption(AppLanguage.KO, stringRes(R.string.language_ko))
            ),
            selected = current,
            onSelect = { state.setAppLanguage(it) }
        )
    }
}
