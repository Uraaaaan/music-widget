package com.musicwidget.app

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log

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
 * v3.3.3: 操作の中身を [handleAction] にまとめ、透明な中継 Activity
 * [MediaActionActivity] からの呼び出しにも対応した。
 *
 * v3.3.4: Galaxy Android 16 の実機で中継 Activity 方式だとボタンが全滅したため、
 * 本番の経路は `PendingIntent.getBroadcast(MediaActionReceiver)` ＋
 * `Intent.FLAG_RECEIVER_FOREGROUND` に戻した（[WidgetUpdater.actionIntent] の
 * `useRelay = false`）。中継 Activity は保険・検証用として残す。
 *
 * あわせて死角の対策:
 *  - セッションが消えているときは、起動前に再生状態をクリアする（⏸ が残らない）
 *  - `controller != null` でも STATE_NONE / STATE_ERROR、対応アクション欠如、
 *    transportControls の失敗時は [wakeUpLastPlayer] へフォールバックする
 *  - 通知へのアクセスが未許可なら、音楽アプリを起こさず案内（設定画面）を開く
 *  - 連打時は楽観表示（[NowPlaying.isOptimisticHold]）中なら [NowPlaying.isPlaying] を
 *    基準に反転する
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

    /**
     * v3.3.4: テスト用の差し替え口。本番は [SessionAccess.activeController] を
     * [MediaController] で包んだものを返す。テストでは play/pause/skip が呼ばれた
     * ことを記録する偽物に差し替える。
     */
    internal interface PlayerControls {
        val packageName: String
        val playbackState: PlaybackState?
        fun play()
        fun pause()
        fun skipToNext()
        fun skipToPrevious()
    }

    private class MediaControllerControls(
        private val controller: MediaController
    ) : PlayerControls {
        override val packageName: String get() = controller.packageName
        override val playbackState: PlaybackState? get() = controller.playbackState
        override fun play() { controller.transportControls.play() }
        override fun pause() { controller.transportControls.pause() }
        override fun skipToNext() { controller.transportControls.skipToNext() }
        override fun skipToPrevious() { controller.transportControls.skipToPrevious() }
    }

    companion object {
        private const val TAG = "MediaActionReceiver"

        /** アプリを起こしてから、セッションが戻るのを待つ時間。 */
        private const val WAKE_DELAY_MS = 900L

        /** タップ後、本物の再生状態を読み直すまでの時間。 */
        private const val REFRESH_DELAY_MS = 900L

        private val DEFAULT_CONTROLS: (Context) -> PlayerControls? = { ctx ->
            SessionAccess.activeController(ctx)?.let { MediaControllerControls(it) }
        }

        /** v3.3.4: テスト用の差し替え口（通常は [DEFAULT_CONTROLS]）。 */
        @Volatile
        internal var controlsProvider: (Context) -> PlayerControls? = DEFAULT_CONTROLS

        /** テスト用: 差し替え口を本番の実装へ戻す。 */
        internal fun resetControlsProviderForTest() {
            controlsProvider = DEFAULT_CONTROLS
        }

        /** 操作ボタンとして扱う action か（それ以外は何もしない）。 */
        internal fun isSupportedAction(action: String?): Boolean =
            action == WidgetUpdater.ACTION_PREVIOUS ||
                action == WidgetUpdater.ACTION_TOGGLE ||
                action == WidgetUpdater.ACTION_NEXT

        /** action に必要な PlaybackState.actions のビット（再生中かどうかで変わる）。 */
        internal fun requiredActions(action: String?, playing: Boolean): Long = when (action) {
            WidgetUpdater.ACTION_PREVIOUS -> PlaybackState.ACTION_SKIP_TO_PREVIOUS.toLong()
            WidgetUpdater.ACTION_NEXT -> PlaybackState.ACTION_SKIP_TO_NEXT.toLong()
            WidgetUpdater.ACTION_TOGGLE ->
                (if (playing) PlaybackState.ACTION_PAUSE else PlaybackState.ACTION_PLAY).toLong()
            else -> 0L
        }

        /**
         * v3.3.4 (1-6.3): トグル時にどちら向きへ反転するか。
         * 楽観ホールド中は [NowPlaying.isPlaying] を基準にし、連打で往復できるようにする。
         */
        internal fun isPlayingForToggle(state: PlaybackState?): Boolean {
            if (NowPlaying.isOptimisticHold()) return NowPlaying.isPlaying
            return NowPlaying.isPlayingState(state?.state)
        }

        /** PlaybackState が有効なセッションか（STATE_NONE / STATE_ERROR は無効）。 */
        internal fun isValidState(state: PlaybackState?): Boolean {
            val code = state?.state ?: return false
            return code != PlaybackState.STATE_NONE && code != PlaybackState.STATE_ERROR
        }

        /**
         * v3.3.3 / v3.3.4: 操作ボタンの本体。BroadcastReceiver（本番・標準）と
         * [MediaActionActivity]（保険・検証用）の両方から呼ぶ。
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
            val handler = Handler(Looper.getMainLooper())

            fun scheduleRefresh(delayMs: Long) {
                handler.postDelayed({
                    try {
                        NowPlaying.refresh(app)
                        WidgetUpdater.updateAllAsync(app)
                    } catch (t: Throwable) {
                        // 次の更新で追いつく。
                    } finally {
                        onFinished?.invoke()
                    }
                }, delayMs)
            }

            // v3.3.4 (1-6.5): 通知へのアクセスが未許可なら、音楽アプリを勝手に
            // 起動せず、案内（このアプリの通知リスナー詳細設定）を開く。
            val hasAccess = try {
                SessionAccess.hasNotificationAccess(app)
            } catch (t: Throwable) {
                true
            }
            if (!hasAccess) {
                Log.i(TAG, "action ignored: notification access not granted")
                openNotificationGuide(app)
                scheduleRefresh(WAKE_DELAY_MS)
                return
            }

            val controls = try {
                controlsProvider(app)
            } catch (t: Throwable) {
                Log.i(TAG, "controller lookup failed: ${t.javaClass.simpleName}")
                null
            }

            if (controls == null) {
                // セッションが無い: ビルドが落ちた / タスクキルされた直後など。
                // キーは送らず、最後に使った音楽アプリだけを起こす（v2.0-beta3）。
                // v3.3.4 (1-1): 起動前に再生中表示（⏸・進むバー）を消してから描き直す。
                NowPlaying.clear()
                wakeUpLastPlayer(app)
                WidgetUpdater.updateAllAsync(app)
                scheduleRefresh(WAKE_DELAY_MS)
                return
            }

            val state = controls.playbackState
            // 楽観値（連打で往復する向き）は、送る play / pause の向きを選ぶだけに使う。
            val playing = isPlayingForToggle(state)
            if (!isValidState(state)) {
                // v3.3.4: controller はあるが STATE_NONE / STATE_ERROR。
                // 有効な再生・一時停止セッションではないのでアプリを開く方へ逃がす。
                Log.i(TAG, "session invalid (state=${state?.state}); fallback to wakeUp")
                NowPlaying.clear()
                wakeUpLastPlayer(app)
                WidgetUpdater.updateAllAsync(app)
                scheduleRefresh(REFRESH_DELAY_MS)
                return
            }

            // v3.3.4 監査 (P0): 対応ビットの判定は **実セッションの再生状態** で行う。
            // 楽観反転後の NowPlaying.isPlaying で判定すると、連打の2回目に
            // 「まだ実セッションは再生中なのに ACTION_PLAY を要求」してしまい、
            // ビットが立っていない再生専用/停止専用アプリで wakeUpLastPlayer() が
            // 誤爆して音楽アプリが前面に出ていた。
            val realPlaying = NowPlaying.isPlayingState(state?.state)
            val required = requiredActions(action, realPlaying)
            val actions = state!!.actions
            if (required == 0L || (actions and required) == 0L) {
                val toggleBits =
                    PlaybackState.ACTION_PLAY.toLong() or PlaybackState.ACTION_PAUSE.toLong()
                val specialToggle = action == WidgetUpdater.ACTION_TOGGLE &&
                    (actions and toggleBits) == 0L
                if (specialToggle) {
                    // 再生・停止のどちらのビットも持たない特殊なセッションだけ、
                    // 従来どおりアプリを開くフォールバックへ逃がす。
                    Log.i(
                        TAG,
                        "toggle has no play/pause bit (actions=$actions); fallback to wakeUp"
                    )
                    wakeUpLastPlayer(app)
                    WidgetUpdater.updateAllAsync(app)
                } else {
                    // 対応していない操作（スキップ不可・連打中に必要なビットが無い等）。
                    // 音楽アプリを勝手に前面へ出さず、ログを残して描き直しだけ行う。
                    Log.i(
                        TAG,
                        "action unsupported (action=$action actions=$actions " +
                            "required=$required realPlaying=$realPlaying)"
                    )
                }
                scheduleRefresh(REFRESH_DELAY_MS)
                return
            }

            WidgetPrefs.setLastMusicPackage(app, controls.packageName)
            val sent = sendToSession(controls, action, playing)
            if (!sent) {
                // v3.3.4: transportControls の呼び出し失敗。例外はログに出して
                // フォールバックする。
                Log.i(TAG, "transport failed (action=$action); fallback to wakeUp")
                wakeUpLastPlayer(app)
            }

            WidgetUpdater.updateAllAsync(app)
            scheduleRefresh(REFRESH_DELAY_MS)
        }

        /**
         * 操作を送る。成功したら true。
         * v3.3.4: 例外を握りつぶさずログを出して false を返す（呼び出し側でフォールバック）。
         * 再生/停止は成功時だけ楽観表示を切り替える。
         */
        private fun sendToSession(
            controls: PlayerControls,
            action: String?,
            playing: Boolean
        ): Boolean {
            return try {
                when (action) {
                    WidgetUpdater.ACTION_PREVIOUS -> controls.skipToPrevious()
                    WidgetUpdater.ACTION_NEXT -> controls.skipToNext()
                    WidgetUpdater.ACTION_TOGGLE -> {
                        if (playing) {
                            controls.pause()
                        } else {
                            controls.play()
                        }
                        // アイコンは即座に。本物の STATE_PLAYING が来たらそちらが優先。
                        NowPlaying.markToggled(!playing)
                    }
                }
                true
            } catch (t: Throwable) {
                // v3.3.4: 以前はここで黙っていた。別のアプリへメディアキーを逃がすことは
                // しない（v2.0-beta3）が、失敗はログに残して起動へフォールバックする。
                Log.i(TAG, "sendToSession failed: ${t.javaClass.simpleName}")
                false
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
            if (!WidgetPrefs.isPlayerEnabled(context, packageName)) {
                Log.i(TAG, "wakeUp skipped: player disabled ($packageName)")
                return
            }
            // v3.3.4: 起動できたか（PendingIntent を送れたか）をログに残す。
            val opened = try {
                PlayerLaunch.open(context, packageName)
            } catch (t: Throwable) {
                Log.i(TAG, "wakeUp failed: ${t.javaClass.simpleName}")
                false
            }
            Log.i(TAG, "wakeUp last player: $packageName opened=$opened")
        }

        /**
         * v3.3.4 (1-6.5 / 監査 P0): 通知へのアクセスが未許可のときの案内。
         * API 30+ はこのアプリの通知リスナー詳細設定へ直接飛ばす。
         * 開けない環境では自アプリの準備画面（通知アクセスの案内）、最後に設定一覧へ。
         *
         * v3.3.4 監査 (P0): BroadcastReceiver からの直接 startActivity は BAL で
         * ブロックされる恐れがあるため、専用 requestCode [WidgetUpdater.RC_NOTIFICATION_GUIDE]
         * の PendingIntent を作成側 opt-in（第5引数）付きで作り、送信側 opt-in 付きの
         * send で開く。[PlayerOpenActivity] と同じく BAL の扱いを統一する。
         */
        private fun openNotificationGuide(context: Context) {
            val app = context.applicationContext
            val candidates = ArrayList<Intent>(3)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                candidates.add(
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                        .putExtra(
                            Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                            ComponentName(app, MusicNotificationListener::class.java)
                                .flattenToString()
                        )
                )
            }
            candidates.add(
                Intent(app, MainActivity::class.java)
                    .putExtra(MainActivity.EXTRA_OPEN_PREPARE, true)
            )
            candidates.add(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            for (raw in candidates) {
                val intent = Intent(raw).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val pending = PlayerLaunch.activityIntent(
                    app,
                    intent,
                    WidgetUpdater.RC_NOTIFICATION_GUIDE,
                    PlayerLaunch.creatorBalBundle()
                )
                if (pending == null) {
                    Log.i(TAG, "notification guide pending could not be created")
                    continue
                }
                if (PlayerLaunch.sendPendingIntent(app, pending)) return
                Log.i(TAG, "notification guide pending could not be sent")
            }
        }
    }
}
