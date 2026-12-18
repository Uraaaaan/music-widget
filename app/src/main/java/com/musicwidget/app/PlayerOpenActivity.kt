package com.musicwidget.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log

/**
 * v3.3-beta4: ウィジェットのタップで「見えない音楽アプリ」を開くための透明な起動役。
 *
 * Android 11 以降、`<queries>` に無いパッケージは `getLaunchIntentForPackage` が
 * null を返す（外部設定で追加したアプリがこれに当たる）。API 33 の
 * `getLaunchIntentSenderForPackage` はその制限を受けないが、返るのは
 * [android.content.IntentSender] で、RemoteViews のタップ（PendingIntent）には
 * 直接入れられない。
 *
 * そこで、タップされたらこの Activity を一瞬だけ開き、その中で目的の音楽アプリへ移る。
 * 画面はほぼ描かない（テーマが透明・アニメ無し）ので、見た目は「タップしたら
 * アプリが開く」だけになる。
 *
 * 外部からは開けない（`exported=false`）。開く先のパッケージ名しか受け取らず、
 * Intent を JSON などから受け取ることはない。
 *
 * v3.3-beta6（指示書 1-4）: ウィジェットのタップ（曲名・ジャケット・空き領域）は、
 * どの道順でもこの Activity を通るようにし、**開く直前に** もう一度確かめる。
 * ウィジェットを置いたままアプリを OFF にした・外部設定のアプリが削除／期限切れに
 * なった・アプリをアンインストールした場合、タップに残っている古い PendingIntent が
 * あっても [PlayerLaunch.openVerified] が何も起動せずに閉じる。
 */
class PlayerOpenActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val packageName = intent?.getStringExtra(EXTRA_PACKAGE)
        // 既定は「ストアへ逃げない」（明示的に true が入っているときだけストア可）。
        val allowStore = intent?.getBooleanExtra(EXTRA_ALLOW_STORE, false) == true
        try {
            PlayerLaunch.openVerified(this, packageName, allowStore)
        } catch (t: Throwable) {
            // 未インストール・ランチャー無し・起動の制限: 何も起きずに閉じる。
            Log.i(TAG, "open failed: ${t.javaClass.simpleName}")
        }
        finish()
        finishWithoutTransition()
    }

    /**
     * v3.3.4: 画面のアニメーションなしで閉じる。
     * `overridePendingTransition` は API 34 で非推奨になったため、
     * API 34 以上は `overrideActivityTransition` に分岐する。
     */
    private fun finishWithoutTransition() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
                overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            } else {
                @Suppress("DEPRECATION")
                overridePendingTransition(0, 0)
            }
        } catch (t: Throwable) {
            Log.i(TAG, "transition override skipped: ${t.javaClass.simpleName}")
        }
    }

    companion object {
        private const val TAG = "PlayerOpenActivity"
        private const val EXTRA_PACKAGE = "com.musicwidget.app.extra.PLAYER_PACKAGE"
        private const val EXTRA_ALLOW_STORE = "com.musicwidget.app.extra.ALLOW_STORE"

        /**
         * v3.3-beta6: 開く先と「ストアへ逃げてよいか」を渡す。
         *
         * @param allowStore 未インストールのときに Play ストアを開いてよいか
         *        （設定で OFF のアプリは false）
         */
        fun intent(context: Context, packageName: String, allowStore: Boolean = true): Intent =
            Intent(context, PlayerOpenActivity::class.java)
                .putExtra(EXTRA_PACKAGE, packageName)
                .putExtra(EXTRA_ALLOW_STORE, allowStore)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
    }
}
