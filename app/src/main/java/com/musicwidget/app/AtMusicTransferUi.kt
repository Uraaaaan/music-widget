@file:OptIn(ExperimentalMaterial3Api::class)

package com.musicwidget.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.text.KeyboardOptions

/**
 * v3.2.2: 設定 > at Music > 引き継ぎ（送信側）。
 *
 * 説明 → パスワード（12〜128文字・確認入力）→「別の端末へ共有」。
 * 押すと 600,000 回の KDF を IO スレッドで行い、暗号化ファイルを Android
 * 標準の共有画面（Quick Share など）へ渡す。保存先を選ばせない。
 *
 * パスワードは前後の空白も含めてそのまま使う（トリム・正規化をしない）。
 * この画面の外（設定・ログ・バックアップ）には保存しない。
 */
@Composable
internal fun AtMusicTransferDetail(state: AppState) {
    val intro1 = stringRes(R.string.at_music_transfer_intro_1)
    val intro2 = stringRes(R.string.at_music_transfer_intro_2)
    val intro3 = stringRes(R.string.at_music_transfer_intro_3)
    val intro4 = stringRes(R.string.at_music_transfer_intro_4)
    val quickShare = stringRes(R.string.at_music_transfer_quick_share_hint)

    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    val tooShort = password.isNotEmpty() && password.length < AtMusicBackup.MIN_PASSWORD_CHARS
    val tooLong = password.length > AtMusicBackup.MAX_PASSWORD_CHARS
    val mismatch = confirm.isNotEmpty() && confirm != password

    Column(Modifier.fillMaxWidth()) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.fillMaxWidth().padding(20.dp)) {
                Text(
                    intro1,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    intro2,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    intro3,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    intro4,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.fillMaxWidth().padding(20.dp)) {
                Text(
                    stringRes(R.string.at_music_transfer_password),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    stringRes(R.string.at_music_transfer_password_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = password,
                    onValueChange = {
                        password = it
                        error = null
                    },
                    singleLine = true,
                    label = { Text(stringRes(R.string.at_music_transfer_password)) },
                    isError = tooShort || tooLong,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Next
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = confirm,
                    onValueChange = {
                        confirm = it
                        error = null
                    },
                    singleLine = true,
                    label = { Text(stringRes(R.string.at_music_transfer_password_confirm)) },
                    isError = mismatch,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                val lengthProblem = tooShort || tooLong
                if (lengthProblem || mismatch || error != null) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        when {
                            error != null -> error!!
                            lengthProblem -> stringRes(R.string.at_music_transfer_password_length)
                            else -> stringRes(R.string.at_music_transfer_password_mismatch)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        onClick = {
                            when {
                                !AtMusicBackup.isValidPassword(password) -> {
                                    error = state.activity.getString(
                                        R.string.at_music_transfer_password_length
                                    )
                                }
                                confirm != password -> {
                                    error = state.activity.getString(
                                        R.string.at_music_transfer_password_mismatch
                                    )
                                }
                                else -> {
                                    error = null
                                    state.shareAtMusicHistory(password)
                                }
                            }
                        },
                        shape = CircleShape,
                        enabled = !state.transferSharing
                    ) {
                        if (state.transferSharing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(stringRes(R.string.at_music_transfer_encrypting))
                        } else {
                            Text(stringRes(R.string.at_music_transfer_share))
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))
                Text(
                    quickShare,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * v3.2.2: 受信したファイルのパスワード入力 → 置き換え確認 → 結果。
 *
 * キャンセル・パスワード違い・破損・未対応の版では、現在の履歴を一切変えない。
 */
@Composable
internal fun BackupTransferDialogs(state: AppState) {
    when (val dialog = state.backupDialog) {
        null -> Unit

        is AppState.BackupDialog.Working -> {
            // v3.3-beta7: 処理中は戻るでも閉じない（画面ごと閉じないよう受け止める）。
            BackHandler { }
            AlertDialog(
                // v3.3: 範囲外をタップしても閉じない（誤操作で入力・確認を消さない）。
                properties = DialogProperties(dismissOnClickOutside = false),
                onDismissRequest = { /* 処理中は閉じない */ },
                title = { Text(stringRes(R.string.at_music_transfer_title)) },
                text = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(14.dp))
                        Text(dialog.message)
                    }
                },
                confirmButton = {}
            )
        }

        is AppState.BackupDialog.Password -> {
            var password by remember(dialog.file.name, dialog.error) { mutableStateOf("") }
            // v3.3-beta7: 戻るでこのダイアログだけを閉じる（ホーム画面に戻らない）。
            BackHandler { state.dismissBackupDialog() }
            AlertDialog(
                // v3.3: 範囲外をタップしても閉じない（誤操作で入力・確認を消さない）。
                properties = DialogProperties(dismissOnClickOutside = false),
                onDismissRequest = { state.dismissBackupDialog() },
                title = { Text(stringRes(R.string.at_music_transfer_receive_password_title)) },
                text = {
                    // v3.3-beta3: キーボードが出ても、パスワード欄・確認欄と
                    // 確定／キャンセルが隠れないように IME の余白を足す
                    // （スクロールはそのまま）。
                    Column(
                        Modifier
                            .verticalScroll(rememberScrollState())
                            .imePadding()
                    ) {
                        Text(
                            stringRes(R.string.at_music_transfer_receive_password_body),
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Spacer(Modifier.height(12.dp))
                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it },
                            singleLine = true,
                            label = { Text(stringRes(R.string.at_music_transfer_password)) },
                            isError = dialog.error != null,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Password,
                                imeAction = ImeAction.Done
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                        dialog.error?.let {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                it,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { state.submitBackupPassword(password) }) {
                        Text(stringRes(R.string.at_music_transfer_receive_decrypt))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { state.dismissBackupDialog() }) {
                        Text(stringRes(R.string.at_music_transfer_cancel))
                    }
                }
            )
        }

        is AppState.BackupDialog.Confirm -> {
            BackHandler { state.dismissBackupDialog() }
            AlertDialog(
                // v3.3: 範囲外をタップしても閉じない（誤操作で入力・確認を消さない）。
                properties = DialogProperties(dismissOnClickOutside = false),
                onDismissRequest = { state.dismissBackupDialog() },
                title = { Text(stringRes(R.string.at_music_transfer_title)) },
                // v3.3.2: 説明文も Markdown（太字・箇条書き）で表示する。
                text = {
                    Text(
                        BoldText.annotated(
                            stringRes(R.string.at_music_transfer_confirm_message),
                            BoldText.rememberMarkdownStyle()
                        )
                    )
                },
                confirmButton = {
                    TextButton(onClick = { state.confirmBackupImport() }) {
                        Text(
                            stringRes(R.string.at_music_transfer_confirm_replace),
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                },
                dismissButton = {
                    TextButton(onClick = { state.dismissBackupDialog() }) {
                        Text(stringRes(R.string.at_music_transfer_cancel))
                    }
                }
            )
        }

        is AppState.BackupDialog.Message -> {
            BackHandler { state.dismissBackupDialog() }
            AlertDialog(
                // v3.3: 範囲外をタップしても閉じない（誤操作で入力・確認を消さない）。
                properties = DialogProperties(dismissOnClickOutside = false),
                onDismissRequest = { state.dismissBackupDialog() },
                title = { Text(stringRes(R.string.at_music_transfer_title)) },
                // v3.3.2: 結果の案内も Markdown で表示する。
                text = {
                    Text(BoldText.annotated(dialog.text, BoldText.rememberMarkdownStyle()))
                },
                confirmButton = {
                    TextButton(onClick = { state.dismissBackupDialog() }) {
                        Text(stringRes(R.string.update_dialog_ok))
                    }
                }
            )
        }
    }
}
