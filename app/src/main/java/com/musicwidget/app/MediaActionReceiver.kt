package com.musicwidget.app

import android.app.PendingIntent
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
import java.util.Locale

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
 *
 * v3.3.5: Apple Music（com.apple.android.music）だけは MediaSession の transportControls を
 * 無視する。実機で確認したとおり、Apple Music 自身の通知 Action の PendingIntent を送る
 * 経路（前のアイテム / 一時停止・再生トグル / 次のアイテム）なら確実に動くため、
 * Apple Music のときだけ通知 Action を最優先し、見つからないときは従来の
 * transportControls → 起動フォールバックへ戻す。Spotify などは従来どおり。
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

        /**
         * v3.3.5: Apple Music の通知 Action の取り出し口（通常は
         * [MusicNotificationListener.activeAppleNotificationActions]）。
         */
        private val DEFAULT_APPLE_ACTIONS: () -> List<MusicNotificationListener.NotificationActionEntry>? = {
            MusicNotificationListener.activeAppleNotificationActions()
        }

        /** v3.3.5: テスト用の差し替え口（通常は [DEFAULT_APPLE_ACTIONS]）。 */
        @Volatile
        internal var appleActionsProvider: () -> List<MusicNotificationListener.NotificationActionEntry>? =
            DEFAULT_APPLE_ACTIONS

        /** テスト用: 差し替え口を本番の実装へ戻す。 */
        internal fun resetControlsProviderForTest() {
            controlsProvider = DEFAULT_CONTROLS
            appleActionsProvider = DEFAULT_APPLE_ACTIONS
        }

        /** 操作ボタンとして扱う action か（それ以外は何もしない）。 */
        internal fun isSupportedAction(action: String?): Boolean =
            action == WidgetUpdater.ACTION_PREVIOUS ||
                action == WidgetUpdater.ACTION_TOGGLE ||
                action == WidgetUpdater.ACTION_NEXT

        /**
         * action に必要な PlaybackState.actions のビット（再生中かどうかで変わる）。
         *
         * v3.3.5: トグルは ACTION_PLAY_PAUSE だけを広告するセッションも扱う
         * （再生/停止の向きに応じたビットか、ACTION_PLAY_PAUSE のどちらかがあれば可）。
         */
        internal fun requiredActions(action: String?, playing: Boolean): Long = when (action) {
            WidgetUpdater.ACTION_PREVIOUS -> PlaybackState.ACTION_SKIP_TO_PREVIOUS.toLong()
            WidgetUpdater.ACTION_NEXT -> PlaybackState.ACTION_SKIP_TO_NEXT.toLong()
            WidgetUpdater.ACTION_TOGGLE ->
                (if (playing) PlaybackState.ACTION_PAUSE else PlaybackState.ACTION_PLAY).toLong() or
                    PlaybackState.ACTION_PLAY_PAUSE.toLong()
            else -> 0L
        }

        /**
         * v3.3.5: Apple Music の通知 Action をタイトルで探すときの一致判定。
         *
         * NEXT: 次 / next / skip、PREV: 前 / prev / previous、
         * TOGGLE: 再生 / 一時停止 / play / pause。
         * （例: 「前のアイテム」「一時停止」「次のアイテム」）。
         */
        internal fun matchesAppleActionTitle(action: String?, title: String?): Boolean {
            val text = title?.trim()?.lowercase(Locale.ROOT) ?: return false
            if (text.isEmpty()) return false
            val prev = text.contains("前") || text.contains("prev")
            val next = text.contains("次") || text.contains("next") ||
                (text.contains("skip") && !prev)
            return when (action) {
                WidgetUpdater.ACTION_PREVIOUS -> prev
                WidgetUpdater.ACTION_NEXT -> next
                // v3.3.5: 前後スキップのタイトルは TOGGLE として拾わない。
                // 英語の play / pause は単語境界で判定する（"replay" などを拾わない）。
                WidgetUpdater.ACTION_TOGGLE -> !prev && !next && (
                    text.contains("再生") || text.contains("一時停止") ||
                        PLAY_WORD.containsMatchIn(text) || PAUSE_WORD.containsMatchIn(text)
                    )
                else -> false
            }
        }

        private val PLAY_WORD = Regex("\\bplay\\b")
        private val PAUSE_WORD = Regex("\\bpause\\b")

        /**
         * v3.3.5: Apple Music の通知 Action から、押されたボタンに対応するものを選ぶ。
         *
         * 1. タイトルの一致（日本語 / 英語）を優先する。
         * 2. 一致が無く actions が3つ以上なら位置で選ぶ（実機の並びは
         *    0=前のアイテム / 1=一時停止・再生 / 2=次のアイテム）。
         * 3. どちらも無ければ null（呼び出し側が従来の経路へ戻す）。
         */
        internal fun selectAppleNotificationAction(
            action: String?,
            actions: List<MusicNotificationListener.NotificationActionEntry>
        ): MusicNotificationListener.NotificationActionEntry? {
            if (actions.isEmpty()) return null
            actions.firstOrNull { matchesAppleActionTitle(action, it.title) }?.let { return it }
            if (actions.size >= 3) {
                val index = when (action) {
                    WidgetUpdater.ACTION_PREVIOUS -> 0
                    WidgetUpdater.ACTION_TOGGLE -> 1
                    WidgetUpdater.ACTION_NEXT -> 2
                    else -> return null
                }
                return actions.firstOrNull { it.index == index } ?: actions.getOrNull(index)
            }
            return null
        }

        /**
         * v4.0-beta1.0: おやすみタイマー用。Apple Music の通知 Action から
         * 「一時停止」のものだけを選ぶ（再生の Action は選ばない）。
         */
        internal fun matchesApplePauseTitle(title: String?): Boolean {
            val text = title?.trim()?.lowercase(Locale.ROOT) ?: return false
            if (text.isEmpty()) return false
            val prev = text.contains("前") || text.contains("prev")
            val next = text.contains("次") || text.contains("next") ||
                (text.contains("skip") && !prev)
            if (prev || next) return false
            return text.contains("一時停止") || PAUSE_WORD.containsMatchIn(text)
        }

        /**
         * v4.0-beta1.0: おやすみタイマー用の Apple Music 通知 Action 選択。
         * タイトルが「一時停止 / Pause」のものを優先し、見つからないときは
         * 再生中の並び（0=前 / 1=一時停止・再生 / 2=次）の 1 を使う。
         */
        internal fun selectApplePauseAction(
            actions: List<MusicNotificationListener.NotificationActionEntry>
        ): MusicNotificationListener.NotificationActionEntry? {
            if (actions.isEmpty()) return null
            actions.firstOrNull { matchesApplePauseTitle(it.title) }?.let { return it }
            // 「再生」の Action しか無い（一時停止中に再生へ戻す通知）ときは選ばない。
            val hasPlayTitle = actions.any { entry ->
                val text = entry.title?.trim()?.lowercase(Locale.ROOT) ?: ""
                text.isNotEmpty() && !matchesApplePauseTitle(entry.title) &&
                    (text.contains("再生") || PLAY_WORD.containsMatchIn(text))
            }
            if (hasPlayTitle) return null
            if (actions.size >= 3) {
                return actions.firstOrNull { it.index == 1 } ?: actions.getOrNull(1)
            }
            return null
        }

        /**
         * v3.3.5: Apple Music の通知 Action の PendingIntent を送る。
         *
         * API 34+ は送信側の BAL opt-in を付けて送り、失敗したら opt-in なしで
         * もう一度試す。戻り値は送れたかどうか。
         */
        internal fun sendAppleNotificationAction(context: Context, pending: PendingIntent): Boolean {
            val sender = PlayerLaunch.senderBalBundle()
            if (sender != null) {
                try {
                    pending.send(context.applicationContext, 0, null, null, null, null, sender)
                    DiagnosticLog.add("action", "apple send bal ok")
                    return true
                } catch (t: Throwable) {
                    Log.i(TAG, "apple notification action bal send failed: ${t.javaClass.simpleName}")
                    DiagnosticLog.add("action", "apple send bal failed: ${t.javaClass.simpleName}; retry plain")
                }
            }
            return try {
                pending.send()
                DiagnosticLog.add("action", "apple send plain ok")
                true
            } catch (t: Throwable) {
                Log.i(TAG, "apple notification action send failed: ${t.javaClass.simpleName}")
                DiagnosticLog.add("action", "apple send failed: ${t.javaClass.simpleName}")
                false
            }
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
            DiagnosticLog.add("action", "receive action=$action")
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
                DiagnosticLog.add("action", "ignored: notification access not granted")
                openNotificationGuide(app)
                scheduleRefresh(WAKE_DELAY_MS)
                return
            }

            val controls = try {
                controlsProvider(app)
            } catch (t: Throwable) {
                Log.i(TAG, "controller lookup failed: ${t.javaClass.simpleName}")
                DiagnosticLog.add("action", "controller lookup failed: ${t.javaClass.simpleName}")
                null
            }

            if (controls == null) {
                // セッションが無い: ビルドが落ちた / タスクキルされた直後など。
                // キーは送らず、最後に使った音楽アプリだけを起こす（v2.0-beta3）。
                // v3.3.4 (1-1): 起動前に再生中表示（⏸・進むバー）を消してから描き直す。
                DiagnosticLog.add("action", "action=$action no controller; wakeUp last player")
                NowPlaying.clear()
                wakeUpLastPlayer(app)
                WidgetUpdater.updateAllAsync(app)
                scheduleRefresh(WAKE_DELAY_MS)
                return
            }

            val state = controls.playbackState
            // 楽観値（連打で往復する向き）は、送る play / pause の向きを選ぶだけに使う。
            val playing = isPlayingForToggle(state)
            DiagnosticLog.add(
                "action",
                "action=$action pkg=${controls.packageName} state=${state?.state} " +
                    "actions=${state?.actions} playing=$playing"
            )
            if (!isValidState(state)) {
                // v3.3.4: controller はあるが STATE_NONE / STATE_ERROR。
                // 有効な再生・一時停止セッションではないのでアプリを開く方へ逃がす。
                Log.i(TAG, "session invalid (state=${state?.state}); fallback to wakeUp")
                DiagnosticLog.add("action", "session invalid state=${state?.state}; wakeUp")
                NowPlaying.clear()
                wakeUpLastPlayer(app)
                WidgetUpdater.updateAllAsync(app)
                scheduleRefresh(REFRESH_DELAY_MS)
                return
            }

            // v3.3.5: Apple Music だけは通知 Action の PendingIntent を最優先する。
            // （transportControls を無視するため。実機で通知 Action 経由なら
            //  前へ・一時停止/再生・次へが確実に動くことを確認済み。）
            // 通知が見つからない・リスナー未バインド・送信失敗のときだけ、
            // 下の従来の transportControls 経路へ戻す。
            if (controls.packageName == NowPlaying.APPLE_MUSIC_PACKAGE) {
                if (sendAppleNotificationActionOrNull(app, action)) {
                    WidgetPrefs.setLastMusicPackage(app, controls.packageName)
                    if (action == WidgetUpdater.ACTION_TOGGLE) {
                        // 通知の Action は再生中は「一時停止」、一時停止中は「再生」だが、
                        // 実機では PAUSED 中でも idx=1（「一時停止」）が再生再開トグルとして
                        // 動く。向きに依存せず、楽観表示だけ反転させる。
                        NowPlaying.markToggled(!playing)
                    }
                    WidgetUpdater.updateAllAsync(app)
                    scheduleRefresh(REFRESH_DELAY_MS)
                    return
                }
                Log.i(TAG, "apple notification action unavailable (action=$action); fallback to transport")
                DiagnosticLog.add("action", "apple action unavailable (action=$action); fallback to transport")
            }

            // v3.3.5: ビット判定は診断ログ用に残すが、不一致でも黙って return しない。
            // v3.3.4 で「ビットが無い」と判断したセッションでも、実際には
            // transportControls が通る場合があり、何も起きない（無反応）原因になっていた。
            // まず送ってみて、例外が出たときだけ起動フォールバックへ逃がす
            // （音楽アプリを勝手に前面へ出す誤爆は防ぐ）。
            val realPlaying = NowPlaying.isPlayingState(state?.state)
            val required = requiredActions(action, realPlaying)
            val actions = state?.actions ?: 0L
            if (required == 0L || (actions and required) == 0L) {
                Log.i(
                    TAG,
                    "action bit missing (action=$action actions=$actions required=$required " +
                        "realPlaying=$realPlaying); trying transportControls anyway"
                )
            }

            WidgetPrefs.setLastMusicPackage(app, controls.packageName)
            val sent = sendToSession(controls, action, playing)
            DiagnosticLog.add(
                "action",
                "transportControls action=$action sent=$sent required=$required actions=$actions realPlaying=$realPlaying"
            )
            if (!sent) {
                // transportControls の呼び出し失敗。例外はログに出して
                // フォールバックする。
                Log.i(TAG, "transport failed (action=$action); fallback to wakeUp")
                wakeUpLastPlayer(app)
            }

            WidgetUpdater.updateAllAsync(app)
            scheduleRefresh(REFRESH_DELAY_MS)
        }

        /**
         * v4.0-beta1.0 修正: おやすみタイマー用の一時停止。
         *
         * 以前はトグル（ACTION_TOGGLE）を呼んでいたため、一時停止中の曲変更や
         * 手動停止との競合で**再生を再開してしまう**ことがあった。
         * ここでは必ず「一時停止」だけを行い、再生中でなければ何もしない。
         *  - Apple Music: 通知 Action の「一時停止 / Pause」を優先（無ければ並びの 1）。
         *    送れないときだけ transportControls.pause() を試す。
         *  - ほかのアプリ: transportControls.pause() のみ。
         *  - セッションが無い・失敗時に音楽アプリを起動するフォールバックはしない。
         *
         * @return 一時停止を送れたら true
         */
        internal fun pauseForSleepTimer(context: Context): Boolean {
            val app = context.applicationContext
            val controls = try {
                controlsProvider(app)
            } catch (t: Throwable) {
                Log.i(TAG, "sleep pause controller lookup failed: ${t.javaClass.simpleName}")
                null
            } ?: return false
            val state = controls.playbackState
            if (!isValidState(state)) return false
            val playing = NowPlaying.isPlayingState(state?.state) ||
                (NowPlaying.isOptimisticHold() && NowPlaying.isPlaying)
            if (!playing) return false
            DiagnosticLog.add("action", "sleep pause pkg=${controls.packageName} state=${state?.state}")

            fun afterPause() {
                NowPlaying.markToggled(false)
                WidgetUpdater.updateAllAsync(app)
                try {
                    Handler(Looper.getMainLooper()).postDelayed({
                        try {
                            NowPlaying.refresh(app)
                            WidgetUpdater.updateAllAsync(app)
                        } catch (t: Throwable) {
                            // 次の更新で追いつく。
                        }
                    }, REFRESH_DELAY_MS)
                } catch (t: Throwable) {
                    // 予約できなくても表示は更新済み。
                }
            }

            if (controls.packageName == NowPlaying.APPLE_MUSIC_PACKAGE) {
                val actions = try {
                    appleActionsProvider.invoke()
                } catch (t: Throwable) {
                    Log.i(TAG, "sleep apple actions lookup failed: ${t.javaClass.simpleName}")
                    null
                }
                val chosen = actions?.let { selectApplePauseAction(it) }
                val pending = chosen?.pendingIntent
                if (chosen != null && pending != null) {
                    val sent = sendAppleNotificationAction(app, pending)
                    DiagnosticLog.add(
                        "action",
                        "sleep apple pause idx=${chosen.index} title=${DiagnosticLog.sanitizeActionTitle(chosen.title)} sent=$sent"
                    )
                    if (sent) {
                        afterPause()
                        return true
                    }
                }
                DiagnosticLog.add("action", "sleep apple pause unavailable; try transport")
            }

            return try {
                controls.pause()
                afterPause()
                true
            } catch (t: Throwable) {
                Log.i(TAG, "sleep pause failed: ${t.javaClass.simpleName}")
                DiagnosticLog.add("action", "sleep pause failed: ${t.javaClass.simpleName}")
                false
            }
        }

        /**
         * v3.3.5: Apple Music の現在の通知から対応する Action を探して送る。
         * 送れたら true。通知が無い・アクションが無い・送信失敗なら false。
         */
        private fun sendAppleNotificationActionOrNull(context: Context, action: String?): Boolean {
            val actions = try {
                appleActionsProvider.invoke()
            } catch (t: Throwable) {
                Log.i(TAG, "apple notification actions lookup failed: ${t.javaClass.simpleName}")
                DiagnosticLog.add("action", "apple actions lookup failed: ${t.javaClass.simpleName}")
                null
            }
            if (actions == null) {
                DiagnosticLog.add("action", "apple actions unavailable")
                return false
            }
            val chosen = selectAppleNotificationAction(action, actions)
            if (chosen == null) {
                DiagnosticLog.add(
                    "action",
                    "apple action not found action=$action candidates=${actions.size}"
                )
                return false
            }
            val pending = chosen.pendingIntent
            if (pending == null) {
                DiagnosticLog.add(
                    "action",
                    "apple action idx=${chosen.index} title=${DiagnosticLog.sanitizeActionTitle(chosen.title)} no pendingIntent"
                )
                return false
            }
            val sent = sendAppleNotificationAction(context, pending)
            Log.i(
                TAG,
                "apple notification action idx=${chosen.index} title=${DiagnosticLog.sanitizeActionTitle(chosen.title)} sent=$sent"
            )
            // v3.3.6: タイトルは既知の固定ラベルだけ（未知の文字列は長さのみ）。
            // インデックス・PendingIntent の有無・送信結果を残す。
            DiagnosticLog.add(
                "action",
                "apple action idx=${chosen.index} title=${DiagnosticLog.sanitizeActionTitle(chosen.title)} " +
                    "pendingIntent=true sent=$sent"
            )
            return sent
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
                DiagnosticLog.add("action", "transport failed: ${t.javaClass.simpleName}")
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
                Log.i(TAG, "wakeUp failed: ${t.javaClass.simpleName}: ${t.message}")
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
