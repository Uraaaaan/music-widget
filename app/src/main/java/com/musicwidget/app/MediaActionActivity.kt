package com.musicwidget.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log

/**
 * v3.3.3: ウィジェットの再生/停止・前へ・次へボタンの中継役。
 *
 * 以前は [MediaActionReceiver]（BroadcastReceiver）へ `PendingIntent.getBroadcast` で
 * 送っていたが、Android 17（AQUOS R10 の実機）ではバックグラウンドの
 * ブロードキャストが制限され、ボタンを押しても Receiver が呼ばれず無反応に
 * なっていた。曲名・ジャケットのタップ（`PendingIntent.getActivity`）は動いて
 * いたため、操作ボタンも同じく `getActivity` でこの透明な Activity を一瞬だけ
 * 開き、その中で [MediaActionReceiver.handleAction] を実行してすぐ閉じる。
 *
 * 画面は描かない（テーマが透明・アニメ無し）。`excludeFromRecents`・
 * `noHistory`・`taskAffinity=""` で「最近使ったアプリ」にも履歴を残さない
 * （[PlayerOpenActivity] と同じ作り）。外からは開けない（exported=false）。
 */
class MediaActionActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val action = intent?.action
        if (action != null) {
            try {
                MediaActionReceiver.handleAction(this, action)
            } catch (t: Throwable) {
                Log.i(TAG, "action failed: ${t.javaClass.simpleName}")
            }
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
        private const val TAG = "MediaActionActivity"

        /**
         * 操作ボタンの PendingIntent に入れる Intent。
         *
         * 操作は action（[WidgetUpdater.ACTION_PREVIOUS] / [WidgetUpdater.ACTION_TOGGLE] /
         * [WidgetUpdater.ACTION_NEXT]）だけで決め、余計な値は渡さない。
         */
        fun intent(context: Context, action: String): Intent =
            Intent(context, MediaActionActivity::class.java)
                .setAction(action)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
    }
}
