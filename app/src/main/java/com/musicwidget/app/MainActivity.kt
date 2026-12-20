package com.musicwidget.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember

/**
 * v2.1-beta3.0.1: 画面はすべて Jetpack Compose + Material 3。
 *
 * Activity は Compose を置くだけの薄い器で、設定の読み書き・ウィジェットの
 * 更新・曲の取り直しは [AppState] が持つ。プレビューは本物のウィジェット
 * レイアウトを [WidgetPreviewView] で描き、Compose が 0.82 倍に縮める。
 *
 * v2.1-beta3 までは `AppCompatActivity` だったが、実機で正常に起動している
 * 決済 Now Bar（nowbar-pay-notifier）と同じ **`ComponentActivity` +
 * `enableEdgeToEdge()`** に揃えた。AppCompat の画面まわりの仕組み
 * （夜間モードの差し替え・動的カラー適用）は Compose 側で完結させている。
 */
class MainActivity : ComponentActivity() {

    /**
     * v4.0-beta1.0: 設定 > 言語 で選んだ言語で画面の文字列を読む。
     * AppCompat を使わないので、ここで Context を包んで資源を差し替える。
     */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.localized(newBase))
    }

    private var appState: AppState? = null

    /** v3.1.4 移植: 通知の許可を聞いた結果（許可の有無はその都度読む）。 */
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            Log.i("MainActivity", "notification permission granted=$granted")
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 前回落ちていて、まだエラー画面を見ていなければ、それを先に出す。
        // （クラッシュ直後の表示に失敗しても、開き直せば原因が読める）
        if (CrashStore.hasPending(this, BuildConfig.VERSION_NAME)) {
            CrashActivity.launch(this, null)
            finish()
            return
        }

        askForNotificationPermissionIfNeeded()

        // v3.2.2: 24時間より古い引き継ぎの一時ファイルを、起動時に裏で掃除する
        // （共有中のものは AtMusicTransfer 側が消さない）。
        // v3.3.2: 裏のスレッドへ Activity ではなく applicationContext を渡す。
        val appContext = applicationContext
        Thread({
            runCatching { AtMusicTransfer.cleanupOldFiles(appContext) }
        }, "at-music-cleanup").apply { isDaemon = true }.start()

        enableEdgeToEdge()
        setContent {
            // v3.3-beta7: 作り直し（表示モードの切替など）では、開いていたタブ・画面を
            // 保存値から戻す（以前はデザインタブへ戻ってしまっていた）。
            val state = remember { AppState(this, savedInstanceState) }
            appState = state
            // 曲の取り直しやウィジェット更新で失敗しても、画面は落とさない。
            LaunchedEffect(Unit) {
                runCatching { state.refresh() }
                // v3.2.2: Quick Share などで受信した .atmusicbackup を開いたとき。
                // （初回起動と、起動済みの onNewIntent の両方）
                runCatching { state.acceptBackupIntent(intent) }
            }
            AppRoot(state)
        }
    }

    /**
     * v3.1.4 移植: 初回起動で一度だけ、通知の許可を聞く。
     * すでに許可済み・Android 12 以下・一度聞いたあと（拒否を含む）は何もしない。
     */
    private fun askForNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (!NotificationPermission.shouldAsk(this)) {
            if (granted) Log.i("MainActivity", "notifications already allowed")
            return
        }
        // 許可ダイアログから戻る前にプロセスが死んでも、次の起動でまた出ないように
        // 「聞いた」を先に残す。
        NotificationPermission.markAsked(this)
        runCatching { notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }
            .onFailure { Log.w("MainActivity", "permission request failed", it) }
    }

    /**
     * v3.3-beta7: 表示モードの切替・完全初期化の `recreate()` で、開いていた画面を
     * 失わないようにタブ・ルートを保存する。
     */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        appState?.saveUiState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // v3.1.3 移植: ウィジェットの更新ドットから開かれたとき。
        setIntent(intent)
        runCatching { appState?.refresh() }
            .onFailure { Log.w("MainActivity", "refresh failed", it) }
        // v3.2.2: アプリが開いたまま受信した引き継ぎファイル。
        runCatching { appState?.acceptBackupIntent(intent) }
            .onFailure { Log.w("MainActivity", "backup intent failed", it) }
    }

    /**
     * v3.3-beta1: Android の自動バックアップは「保存済みの music_now.xml」を
     * 取得する。画面を離れる時点で未保存の集計を残さないよう、ここで書き切る。
     * 曲送り・一時停止では従来どおり5秒バッチ＋強制保存が走る。
     */
    override fun onStop() {
        super.onStop()
        runCatching { MusicNowRepository.flushOnStop(this) }
            .onFailure { Log.w("MainActivity", "music history flush failed", it) }
        // v3.3.1: アプリからホームへ戻ったとき、再生バー・歌詞のティッカーと
        // 表示を必ず再同期する（アプリを開いている間の全体更新で止まっても、
        // ここで位置を合わせ直して 1本だけ予約し直す）。
        runCatching { MusicNotificationListener.requestProgressSync(this) }
            .onFailure { Log.w("MainActivity", "progress sync request failed", it) }
    }

    override fun onDestroy() {
        // v3.3.5: 破棄後に定期確認や未処理のコールバックが残らないように解除する。
        runCatching { appState?.dispose() }
            .onFailure { Log.w("MainActivity", "app state dispose failed", it) }
        appState = null
        runCatching { MusicNowRepository.flushOnStop(this) }
            .onFailure { Log.w("MainActivity", "music history flush failed", it) }
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        // 通知へのアクセスの許可から戻ってきたとき、いまの曲に追いつく。
        runCatching { appState?.refresh() }
            .onFailure { Log.w("MainActivity", "refresh failed", it) }
    }

    companion object {
        /**
         * v3.1.3 移植: 「開いたら更新確認ダイアログを出す」合図。
         * ウィジェットの更新ドットの PendingIntent がこれを付けて起動する。
         */
        const val EXTRA_OPEN_UPDATE = "com.musicwidget.app.extra.OPEN_UPDATE"

        /** v3.3.4: 通知アクセス未許可の案内（準備画面）を開く。 */
        const val EXTRA_OPEN_PREPARE = "com.musicwidget.app.extra.OPEN_PREPARE"
    }
}
