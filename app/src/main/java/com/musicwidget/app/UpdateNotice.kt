package com.musicwidget.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

/**
 * v3.1.1: 「Music Widget v3.1.1 に更新しました」のお知らせ。
 *
 * 本人の「アプデ時に『ーーを更新しました』みたいな画面出ると神」「v3.0→v3.1.1 の
 * 変化を記載してくれるとたすかる 今後は毎アプデ事にね」から。
 *
 * 前回起動したときの versionCode を [WidgetPrefs] に残しておき、今回の
 * [BuildConfig.VERSION_CODE] より小さければ1回だけ出す。出したらすぐ現在の値を
 * 保存するので、同じバージョンでは二度目以降は出ない。新規インストール
 * （設定が1つも保存されていない）では出さない。
 */
object UpdateNotice {

    /**
     * 更新のお知らせを出すか。
     *
     * @param lastSeen 前回起動時の versionCode（未保存は 0）
     * @param current いまの versionCode
     * @param hasStoredSettings このアプリが設定を一度でも保存しているか
     */
    fun shouldShow(lastSeen: Int, current: Int, hasStoredSettings: Boolean): Boolean {
        if (current <= 0) return false
        // 同じ・新しい・戻した（apk を入れ直した等）ときは出さない。
        if (lastSeen >= current) return false
        return lastSeen > 0 || hasStoredSettings
    }

    /**
     * v3.2.1（追加レビュー）: 「この版を見た」の基準値を書き込むべきか。
     *
     * 新規インストールの初回起動では [shouldShow] が false（設定がまだ無い）
     * なので、ここで基準値を書かないと、2回目の起動では設定ができていて
     * `lastSeen == 0` のまま「更新しました」が誤って出る。初回起動の版を
     * 「見た」として残し、新規インストールでは出さない。
     */
    fun shouldRecordBaseline(lastSeen: Int, current: Int, hasStoredSettings: Boolean): Boolean =
        lastSeen == 0 && current > 0 && !shouldShow(lastSeen, current, hasStoredSettings)

    /**
     * v3.3: いまの保存値で「更新しました」を出すか（保存は変えない）。
     *
     * 外部設定のお知らせと重ねないための優先順位の判定に使う。
     * [UpdateNoticeDialog] が「見た」を書き込む前に、表示中フラグ（
     * [UpdateNoticeVisibility]）を作るときに呼ぶこと。
     */
    fun shouldShowNow(context: Context): Boolean = try {
        shouldShow(
            WidgetPrefs.lastSeenVersionCode(context),
            BuildConfig.VERSION_CODE,
            WidgetPrefs.hasStoredSettings(context)
        )
    } catch (t: Throwable) {
        false
    }
}

/**
 * v3.3（レビュー指摘1）: 起動時の「更新しました」の表示中フラグ。
 *
 * 以前は親（`AppRoot`）が `remember { UpdateNotice.shouldShowNow(...) }` で
 * **出した時点の値** を固定していたため、このダイアログを閉じても「まだ出ている」
 * とみなされ、お知らせ（外部設定）がその起動中ずっと出なかった。
 *
 * 表示中かどうかをここで1か所に持ち、閉じたときに [close] で `false` にすると、
 * Compose の State として親が読み直し、閉じた直後にお知らせを出せる。
 */
class UpdateNoticeVisibility(initialShowing: Boolean) {

    /** いま「更新しました」を出しているか。 */
    var showing by mutableStateOf(initialShowing)
        private set

    /** ダイアログを閉じた（「OK」・戻るジェスチャー）。 */
    fun close() {
        showing = false
    }
}

/**
 * 起動したときに一度だけ出すダイアログ。AppRoot から呼ぶ。
 *
 * 表示中かどうかは親が [UpdateNoticeVisibility] で持つ（[showing]）。
 * 閉じたことは [onDismiss] で親へ返す。
 */
@Composable
fun UpdateNoticeDialog(showing: Boolean, onDismiss: () -> Unit) {
    val context = LocalContext.current

    // 「見た」の保存は、出したかどうかにかかわらず起動ごとに1回だけ行う。
    // 出すかどうかの判定（[UpdateNotice.shouldShowNow]）は、この保存より前に
    // 親が済ませている（その結果が [showing]）。
    LaunchedEffect(Unit) {
        val last = WidgetPrefs.lastSeenVersionCode(context)
        val current = BuildConfig.VERSION_CODE
        val hasSettings = WidgetPrefs.hasStoredSettings(context)
        if (showing) {
            // 出した時点で「見た」として保存する（同じ版では二度と出さない）。
            WidgetPrefs.setLastSeenVersionCode(context, current)
        } else if (UpdateNotice.shouldRecordBaseline(last, current, hasSettings)) {
            // v3.2.1: 新規インストールの初回起動。この版を基準にして、次の起動で
            // 「更新しました」が誤って出ないようにする。
            WidgetPrefs.setLastSeenVersionCode(context, current)
        }
    }

    if (!showing) return
    // v3.3-beta7: 戻るジェスチャーでは、このお知らせだけを閉じる。
    BackHandler { onDismiss() }
    AlertDialog(
        // v3.3: 範囲外をタップしても閉じない（誤操作で入力・確認を消さない）。
        properties = DialogProperties(dismissOnClickOutside = false),
        onDismissRequest = onDismiss,
        title = {
            Text(
                // v3.2: タイトルも **太字** を安全に太字表示にする。
                BoldText.annotated(
                    stringRes(R.string.update_dialog_title, BuildConfig.VERSION_NAME),
                    BoldText.rememberMarkdownStyle()
                ),
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                // v3.2: update_dialog_body は空（表示しない）。変更点だけを出す。
                // v3.3-beta2: この版の変更点を出す（beta2 以降は専用の文面）。
                // v3.3-beta7: 「更新履歴」と同じ [Changelog] を見る（片方だけ古くならない）。
                val notesRes = Changelog.latestRes()
                // v3.3.1: 変更点に含まれる許可済み HTTPS URL をタップで開けるようにする。
                val notes = stringRes(notesRes)
                val mdStyle = BoldText.rememberMarkdownStyle()
                val annotated = remember(notes, mdStyle) {
                    BoldText.annotated(
                        notes, mdStyle,
                        onLink = { url -> openSafeExternalUrl(context, url) }
                    )
                }
                Text(
                    annotated,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringRes(R.string.update_dialog_ok))
            }
        }
    )
}

// ------------------------------------------------------- v3.1.3 移植: 更新確認 --

/** v3.1.2: 「新しいバージョン vX が利用可能です」＋リリースノートの概要。 */
@Composable
fun UpdateAvailableDialog(
    update: UpdateInfo,
    currentVersion: String,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val summary = remember(update.body) { UpdateChecker.summary(update.body) }
    // v3.3-beta7: 戻るジェスチャーでは、このダイアログだけを閉じる。
    BackHandler { onDismiss() }
    AlertDialog(
        // v3.3: 範囲外をタップしても閉じない（誤操作で入力・確認を消さない）。
        properties = DialogProperties(dismissOnClickOutside = false),
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringRes(R.string.update_available_title, update.versionName),
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    stringRes(R.string.update_available_current, currentVersion),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (summary.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        // v3.2: リリースノートの **太字** だけを安全に太字表示。
                        BoldText.annotated(summary, BoldText.rememberMarkdownStyle()),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        lineHeight = MaterialTheme.typography.bodyMedium.lineHeight
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                // v3.3.6: APK の直リンクがあればそれを開く（ブラウザでダウンロードが始まる）。
                // 無い・開けないときは従来どおりリリースページ（htmlUrl）へ戻す。
                val target = update.apkUrl ?: update.htmlUrl
                val opened = openExternalUrl(context, target)
                if (!opened && update.apkUrl != null) {
                    if (openExternalUrl(context, update.htmlUrl)) {
                        onDismiss()
                        return@TextButton
                    }
                }
                if (!opened) {
                    Toast.makeText(context, R.string.update_open_failed, Toast.LENGTH_SHORT).show()
                }
                onDismiss()
            }) {
                // v3.3.6: 直リンクがあるときは「APK をダウンロード」、無ければ従来の文言。
                Text(
                    stringRes(
                        if (update.apkUrl != null) R.string.update_open_apk
                        else R.string.update_open_github
                    )
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringRes(R.string.update_close))
            }
        }
    )
}

/** v3.1.2: 最新版のとき・確認できなかったときに出す、いまのバージョンのダイアログ。 */
@Composable
fun VersionInfoDialog(
    state: AppState,
    onOpenUpdate: () -> Unit,
    onDismiss: () -> Unit
) {
    val update = state.update
    // 確認中に結果が出たら「更新があります」に切り替わる（そのまま押せる）。
    if (update != null) {
        LaunchedEffect(Unit) { onOpenUpdate() }
        return
    }
    val checking = state.updateChecking
    // v3.3-beta7: 戻るジェスチャーでは、このダイアログだけを閉じる。
    BackHandler { onDismiss() }
    AlertDialog(
        // v3.3: 範囲外をタップしても閉じない（誤操作で入力・確認を消さない）。
        properties = DialogProperties(dismissOnClickOutside = false),
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringRes(R.string.status_version, BuildConfig.VERSION_NAME),
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Text(
                when {
                    checking -> stringRes(R.string.update_checking)
                    state.updateCheckFailed -> stringRes(R.string.update_check_failed)
                    else -> stringRes(R.string.update_latest)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        confirmButton = {
            TextButton(
                onClick = { state.checkForUpdates() },
                enabled = !checking
            ) {
                Text(stringRes(R.string.update_check_again))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringRes(R.string.update_close))
            }
        }
    )
}

/**
 * v3.1.4 移植: 強制アップデートのお知らせ（キャンセル不可）。
 *
 * リリースノートの `[必須]` / `[min: ...]` が当てはまるときだけ出る。
 * 外側タップ・戻るキーでも閉じない。新しい APK を入れて版が上がれば条件が
 * 外れて自然に消える。
 */
@Composable
fun ForcedUpdateDialog(state: AppState) {
    val context = LocalContext.current
    val forced = state.forcedUpdate ?: return
    // v3.3-beta7: 閉じる道を作らない（タップ外・戻るキーとも無効）。
    // 戻るジェスチャーで画面（Activity）ごと閉じてしまわないよう、ここで受け止める。
    BackHandler { }
    AlertDialog(
        // v3.3: 範囲外をタップしても閉じない（誤操作で入力・確認を消さない）。
        properties = DialogProperties(dismissOnClickOutside = false),
        // 閉じる道を作らない（タップ外・戻るキーとも無効）。
        onDismissRequest = { },
        title = {
            Text(
                stringRes(R.string.forced_title),
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    stringRes(R.string.forced_body, forced.versionName),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                // v3.2: なぜ更新が必要かをリリースノートから示す（**太字** は
                // 安全なパースで太字にする）。
                val forcedSummary = remember(forced.body) { UpdateChecker.summary(forced.body) }
                if (forcedSummary.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        BoldText.annotated(forcedSummary, BoldText.rememberMarkdownStyle()),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        lineHeight = MaterialTheme.typography.bodyMedium.lineHeight
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    stringRes(R.string.forced_current, BuildConfig.VERSION_NAME),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                // v3.3.6: APK の直リンクがあればそれを開く。開けなければ htmlUrl へ戻す。
                val target = forced.apkUrl ?: forced.htmlUrl
                val opened = openExternalUrl(context, target)
                if (!opened && forced.apkUrl != null && openExternalUrl(context, forced.htmlUrl)) {
                    return@TextButton
                }
                if (!opened) {
                    Toast.makeText(context, R.string.update_open_failed, Toast.LENGTH_SHORT).show()
                }
            }) {
                Text(stringRes(R.string.forced_action))
            }
        }
    )
}

/**
 * v3.3.6: 更新ダイアログのリンク（APK の直リンク / リリースページ）をブラウザで開く。
 * 開けなければ false（呼び出し側でフォールバック・トースト）。
 */
private fun openExternalUrl(context: Context, url: String): Boolean = try {
    context.startActivity(
        Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )
    true
} catch (t: Throwable) {
    false
}

/**
 * v3.3.1: 更新履歴・更新後ポップアップの URL を開く（許可リストを通ったものだけ）。
 *
 * リンク生成時にも [SafeInput.safeHttpsUrl] で確かめているが、タップの瞬間に
 * もう一度確かめてからブラウザへ渡す（表示後に保存値が壊れていても開かない）。
 */
internal fun openSafeExternalUrl(context: Context, rawUrl: String?): Boolean {
    val url = SafeInput.safeHttpsUrl(rawUrl, RemoteConfigValidator.ANNOUNCEMENT_HOSTS)
        ?: return false
    return try {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true
    } catch (t: Throwable) {
        Toast.makeText(context, R.string.update_open_failed, Toast.LENGTH_SHORT).show()
        false
    }
}
