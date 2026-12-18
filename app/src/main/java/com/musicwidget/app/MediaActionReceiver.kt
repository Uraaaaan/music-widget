package com.musicwidget.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.session.MediaController
import android.os.Handler
import android.os.Looper

/**
 * Handles the widget's previous / play-pause / next buttons.
 *
 * v2.0-beta2 の再生安定化:
 *
 *  - タップしたら [NowPlaying.markToggled] でアイコンを即座に切り替え、0.8 秒は
 *    セッションの一時的な BUFFERING / 古い PAUSED で戻さない（バタつき防止）。
 *  - 0.9 秒後にセッションを読み直して、本物の状態に必ず追いつかせる。
 *
 * v2.0-beta3: アプリを間違って起こさない。
 *
 *  - 送り先は必ず「いま選ばれているセッション」1つだけ。セッションが無いときに
 *    どこかのアプリへメディアキーを投げる（AudioManager.dispatchMediaKeyEvent）のを
 *    やめた。Apple Music を落としたあと、そのキーが Amazon Music に届いて
 *    勝手に鳴り出すことがあったため。
 *  - セッションが無いときに開くのは [WidgetPrefs.lastMusicPackage]（既定は
 *    Apple Music）だけ。他のアプリは開かない。
 *
 * v3.3.3: 操作の中身を [handleAction] にまとめ、本番の経路は透明な中継
 * Activity [MediaActionActivity] からの呼び出しに変えた（Android 17 の
 * バックグラウンドブロードキャスト制限で、ウィジェットからの
 * `PendingIntent.getBroadcast` がこの Receiver に届かず無反応になっていたため）。
 * この Receiver は旧版の PendingIntent と、中継 Activity を作れない環境の保険として
 * 残す。
 */
class MediaActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        // goAsync() の結果は 0.9 秒後の描き直しが終わってから finish する。
        val pending = goAsync()
        try {
            handleAction(context.applicationContext, action) {
                try {
                    pending.finish()
                } catch (ignored: Throwable) {
                    // すでに終わっていても落とさない。
                }
            }
        } catch (t: Throwable) {
            pending.finish()
        }
    }

    companion object {
        /** アプリを起こしてから、セッションが戻るのを待つ時間。 */
        private const val WAKE_DELAY_MS = 900L

        /** タップ後、本物の再生状態を読み直すまでの時間。 */
        private const val REFRESH_DELAY_MS = 900L

        /** 操作ボタンとして扱う action か（それ以外は何もしない）。 */
        internal fun isSupportedAction(action: String?): Boolean =
            action == WidgetUpdater.ACTION_PREVIOUS ||
                action == WidgetUpdater.ACTION_TOGGLE ||
                action == WidgetUpdater.ACTION_NEXT

        /**
         * v3.3.3: 操作ボタンの本体。BroadcastReceiver（旧経路・保険）と
         * [MediaActionActivity]（本番の経路）の両方から呼ぶ。
         *
         * @param onFinished 後始末（[WAKE_DELAY_MS] / [REFRESH_DELAY_MS] 後の
         *        描き直し）が終わったときにメインスレッドで1回呼ぶ。
         *        BroadcastReceiver は goAsync() の結果を finish するために使う。
         */
        internal fun handleAction(
            context: Context,
            action: String?,
            onFinished: (() -> Unit)? = null
        ) {
            if (!isSupportedAction(action)) {
                onFinished?.invoke()
                return
            }
            val app = context.applicationContext
            val controller = SessionAccess.activeController(app)
            val handler = Handler(Looper.getMainLooper())

            if (controller == null) {
                // セッションが無い: ビルドが落ちた / タスクキルされた直後など。
                // キーは送らず、最後に使った音楽アプリだけを起こす（v2.0-beta3）。
                wakeUpLastPlayer(app)
                WidgetUpdater.updateAllAsync(app)

                handler.postDelayed({
                    try {
                        NowPlaying.refresh(app)
                        WidgetUpdater.updateAllAsync(app)
                    } catch (t: Throwable) {
                        // 次の更新で追いつく。
                    } finally {
                        onFinished?.invoke()
                    }
                }, WAKE_DELAY_MS)
                return
            }

            WidgetPrefs.setLastMusicPackage(app, controller.packageName)
            sendToSession(app, controller, action)

            WidgetUpdater.updateAllAsync(app)

            // 本物の再生状態が届くのを待って、もう一度だけ描き直す。
            handler.postDelayed({
                try {
                    NowPlaying.refresh(app)
                    WidgetUpdater.updateAllAsync(app)
                } catch (t: Throwable) {
                    // 次の更新で追いつく。
                } finally {
                    onFinished?.invoke()
                }
            }, REFRESH_DELAY_MS)
        }

        private fun sendToSession(context: Context, controller: MediaController, action: String?) {
            try {
                when (action) {
                    WidgetUpdater.ACTION_PREVIOUS -> controller.transportControls.skipToPrevious()
                    WidgetUpdater.ACTION_NEXT -> controller.transportControls.skipToNext()
                    WidgetUpdater.ACTION_TOGGLE -> {
                        val playing = NowPlaying.isPlayingState(controller.playbackState?.state)
                        if (playing) {
                            controller.transportControls.pause()
                        } else {
                            controller.transportControls.play()
                        }
                        // アイコンは即座に。本物の STATE_PLAYING が来たらそちらが優先。
                        NowPlaying.markToggled(!playing)
                    }
                }
            } catch (e: Exception) {
                // v2.0-beta3: ここでメディアキーに逃げると、別のアプリ（Amazon Music
                // など）が反応してしまう。0.9 秒後の読み直しで状態を合わせるだけにする。
            }
        }

        /**
         * タスクキルでセッションごと消えている場合の最後の手段。
         *
         * 開く先の決め方は [NowPlaying.startPackage]（①再生中のセッション
         * →②最後に使ったアプリ→③安全なフォールバック）。実際の起動は [PlayerLaunch.open]
         * が PendingIntent で [PlayerOpenActivity] を起動し、音楽アプリを開く直前に
         * 対応・有効状態をもう一度確認する。ユーザーがオフにしたアプリは開かない。
         */
        private fun wakeUpLastPlayer(context: Context) {
            val packageName = NowPlaying.startPackage(context)
            if (!WidgetPrefs.isPlayerEnabled(context, packageName)) return
            PlayerLaunch.open(context, packageName)
        }
    }
}
