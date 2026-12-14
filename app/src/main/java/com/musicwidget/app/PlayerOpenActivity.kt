package com.musicwidget.app

import android.app.Activity
import android.content.Context
import android.content.Intent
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
 * そこで、タップされたらこの Activity を一瞬だけ開き、その中で IntentSender を
 * 送って目的の音楽アプリへ移る。画面はほぼ描かない（テーマが透明・アニメ無し）ので、
 * 見た目は「タップしたらアプリが開く」だけになる。
 *
 * 外部からは開けない（`exported=false`）。開く先のパッケージ名しか受け取らず、
 * Intent を JSON などから受け取ることはない。
 */
class PlayerOpenActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val packageName = intent?.getStringExtra(EXTRA_PACKAGE)
        try {
            val sender = PlayerLaunch.intentSender(this, packageName)
            if (sender != null) {
                startIntentSender(sender, null, 0, 0, 0)
            } else {
                PlayerLaunch.launchIntent(this, packageName)?.let { startActivity(it) }
            }
        } catch (t: Throwable) {
            // 未インストール・ランチャー無し・起動の制限: 何も起きずに閉じる。
            Log.i(TAG, "open failed: ${t.javaClass.simpleName}")
        }
        finish()
        overridePendingTransition(0, 0)
    }

    companion object {
        private const val TAG = "PlayerOpenActivity"
        private const val EXTRA_PACKAGE = "com.musicwidget.app.extra.PLAYER_PACKAGE"

        fun intent(context: Context, packageName: String): Intent =
            Intent(context, PlayerOpenActivity::class.java)
                .putExtra(EXTRA_PACKAGE, packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
    }
}
