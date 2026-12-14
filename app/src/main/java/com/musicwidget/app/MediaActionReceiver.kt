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
 */
class MediaActionReceiver : BroadcastReceiver() {

    private val handler = Handler(Looper.getMainLooper())

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val action = intent.action ?: return
        val controller = SessionAccess.activeController(app)

        if (controller == null) {
            // セッションが無い: ビルドが落ちた / タスクキルされた直後など。
            // キーは送らず、最後に使った音楽アプリだけを起こす（v2.0-beta3）。
            wakeUpLastPlayer(app)
            WidgetUpdater.updateAllAsync(app)

            val pending = goAsync()
            handler.postDelayed({
                NowPlaying.refresh(app)
                WidgetUpdater.updateAllAsync(app)
                pending.finish()
            }, WAKE_DELAY_MS)
            return
        }

        WidgetPrefs.setLastMusicPackage(app, controller.packageName)
        sendToSession(app, controller, action)

        WidgetUpdater.updateAllAsync(app)

        // 本物の再生状態が届くのを待って、もう一度だけ描き直す。
        val pending = goAsync()
        handler.postDelayed({
            NowPlaying.refresh(app)
            WidgetUpdater.updateAllAsync(app)
            pending.finish()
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
     * v3.3-beta4: 開く先の決め方は [NowPlaying.startPackage]（①再生中のセッション
     * →②最後に使ったアプリ→③安全なフォールバック）。実際の起動は [PlayerLaunch] が
     * 行う（API 33+ は可視性の制限を受けない IntentSender、既存 9 アプリは
     * ランチャーの Intent、どちらも無ければセッションの画面）。
     * ユーザーがオフにしたアプリは開かない。
     */
    private fun wakeUpLastPlayer(context: Context) {
        val packageName = NowPlaying.startPackage(context)
        if (!WidgetPrefs.isPlayerEnabled(context, packageName)) return
        PlayerLaunch.open(context, packageName)
    }

    companion object {
        /** アプリを起こしてから、セッションが戻るのを待つ時間。 */
        private const val WAKE_DELAY_MS = 900L

        /** タップ後、本物の再生状態を読み直すまでの時間。 */
        private const val REFRESH_DELAY_MS = 900L
    }
}
