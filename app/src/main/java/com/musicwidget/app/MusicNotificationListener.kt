package com.musicwidget.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.service.notification.NotificationListenerService
import android.util.Log
import android.service.notification.StatusBarNotification

/**
 * Watches the media session of the supported players (Apple Music, Spotify,
 * Amazon Music, LINE MUSIC) and pushes a widget refresh on every metadata /
 * playback-state change.
 *
 * The service is only active while the user has granted notification access;
 * that same grant is what allows MediaSessionManager.getActiveSessions().
 */
class MusicNotificationListener : NotificationListenerService() {

    private var controller: MediaController? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * v3.1-beta1 / v3.1-beta8 / v3.2-bate2: 再生バーと歌詞の定期更新。
     *
     * 「再生中（STATE_PLAYING）・バーまたは歌詞が ON・画面 ON・ウィジェット設置済み」
     * を満たすときだけ動き、ウィジェット全体ではなくバー（widget_progress）と
     * 歌詞（widget_lyric_*）だけを部分的に差し替える。
     *
     * v3.2-bate2: 歌詞が ON のときは **0.25 秒おき** に再生位置を見て、
     * **表示する行が変わった瞬間だけ** 描き直す。バーは従来どおり約1秒おき
     * （見えるペースで十分なので、IPC を増やさない）。これまで 1秒に1回
     * だけだったため、行の切り替わりが最大1秒以上遅れていた。
     */
    private var lastLineKey: String? = null
    private var lastBarAt = 0L

    /** v3.2.1: 直前の更新が届かなかったか（ログと再試行の判断用）。 */
    private var lastUpdateFailed = false

    /** v3.2.1: 1本だけ予約するための入れもの（二重起動の防止）。 */
    private val ticker by lazy { TickerScheduler(mainHandler, progressTicker) }

    /** 表示用: ティッカーが予約済みか。 */
    private val tickerRunning: Boolean get() = ticker.isScheduled

    /** v3.2.1: onDestroy 後は何も予約しない。 */
    @Volatile
    private var destroyed = false

    private val progressTicker = object : Runnable {
        override fun run() {
            if (destroyed) return
            var progressTicking = false
            var lyrics = false
            try {
                if (!shouldTick()) {
                    stopProgressTicker("nothing to update")
                    return
                }
                // 毎ティック、本物の再生位置へ合わせる（ドリフト防止）。
                NowPlaying.syncPosition(controller?.playbackState)
                // v3.2-bate6: Music Now は、ウィジェットの設定（バー・歌詞）に
                // 関係なく、再生中は1秒ごとに集計する。
                observeAtMusic()
                val app = this@MusicNotificationListener
                // v3.2-bate15: 画面 OFF 中（や、バー・歌詞が両方 OFF のとき）は
                // 描き直さないが、at Music の集計のため 1秒ティックは続ける。
                progressTicking = shouldTickProgress()
                lyrics = WidgetPrefs.showLyrics(app)
                if (progressTicking) {
                    val progress = WidgetPrefs.showProgress(app)
                    val now = android.os.SystemClock.elapsedRealtime()
                    val lineKey = if (lyrics) LyricsRepository.lineKey(app) else null
                    val lineChanged = lineKey != null && lineKey != lastLineKey
                    val barDue = progress &&
                        (lastBarAt == 0L || now - lastBarAt >= ProgressSync.TICK_MS)
                    if (lineChanged || barDue) {
                        if (progress) lastBarAt = now
                        Log.i(
                            TAG,
                            "lyric update request (changed=$lineChanged, bar=$barDue)"
                        )
                        // v3.2.1: 「出した行」は、実際にウィジェットへ届いたときだけ
                        // 確定する。届かなかったときは lineKey を進めないので、
                        // 次のティックで同じ行をもう一度要求する（歌詞が止まらない）。
                        WidgetUpdater.updateProgressOnly(
                            app,
                            lyricChanged = lineChanged
                        ) { delivered ->
                            if (destroyed) return@updateProgressOnly
                            if (delivered) {
                                if (lineChanged) {
                                    lastLineKey = PlaybackUpdatePolicy.committedLineKey(
                                        lastLineKey, lineKey, delivered = true
                                    )
                                }
                                if (lastUpdateFailed) {
                                    Log.i(TAG, "widget update recovered")
                                }
                                lastUpdateFailed = false
                            } else {
                                if (!lastUpdateFailed) {
                                    Log.i(TAG, "widget update not delivered; retrying next tick")
                                }
                                lastUpdateFailed = true
                            }
                        }
                    }
                }
            } catch (t: Throwable) {
                // 一時的な失敗（セッションの読み直し・更新の例外）でも、
                // 必要なら次のティックを必ず予約する。
                Log.i(TAG, "tick failed: ${t.javaClass.simpleName}")
            } finally {
                if (!destroyed) {
                    val again = try {
                        shouldTick()
                    } catch (t: Throwable) {
                        false
                    }
                    if (PlaybackUpdatePolicy.canScheduleNextTick(destroyed, again)) {
                        scheduleNextTick(ProgressSync.nextTickDelayMs(progressTicking, lyrics))
                    } else {
                        stopProgressTicker("no longer needed")
                    }
                }
            }
        }
    }

    /** 再生中で、ウィジェットのバー／歌詞を更新する条件を満たすか。 */
    private fun shouldTickProgress(): Boolean = ProgressSync.shouldTick(
        playing = NowPlaying.isPlaying && NowPlaying.hasSession,
        // v3.2: 歌詞だけ ON（再生バーは OFF）でも、行が進むように1秒ティックを回す。
        showProgress = WidgetPrefs.showProgress(this) || WidgetPrefs.showLyrics(this),
        interactive = isInteractive(),
        hasPlacedWidgets = WidgetUpdater.hasPlacedWidgets(this)
    )

    /**
     * v3.2-bate6: Music Now の集計だけを続けるか。
     * 画面が消えていても、再生中なら数える（Doze では遅くなるが、位置の差で補う）。
     */
    private fun shouldTickMusicNow(): Boolean = ProgressSync.shouldTrackMusicNow(
        atMusicOn = WidgetPrefs.atMusicEnabled(this),
        playing = NowPlaying.isPlaying,
        hasSession = NowPlaying.hasSession,
        hasTitle = NowPlaying.title.isNotBlank()
    )

    /**
     * v3.2-bate13: at Music の集計を1回進める。
     *
     * 設定 > at Music が OFF のときは [MusicNowRepository.observe] を呼ばない
     * （集計を止める）。保存済みの集計には触らない。
     */
    private fun observeAtMusic() {
        if (!WidgetPrefs.atMusicEnabled(this)) return
        try {
            // v3.2: 集計は NowPlaying が補正した位置ではなく、セッションが返す
            // **生の PlaybackState**（位置・その更新時刻・速度・状態）で行う。
            // 位置を書いた時刻からの経過を足せるので、Doze でティックが数十秒
            // 遅れても、その間に実際に進んだ分を数えられる。
            val state = controller?.playbackState
            val playing = state?.state == PlaybackState.STATE_PLAYING
            val speed = state?.playbackSpeed ?: 1f
            MusicNowRepository.observe(
                this,
                NowPlaying.title,
                NowPlaying.artist,
                NowPlaying.durationMs,
                playing,
                state?.position ?: -1L,
                NowPlaying.albumArtFor(NowPlaying.title, NowPlaying.artist),
                positionUpdatedAtMs = state?.lastPositionUpdateTime ?: -1L,
                playbackSpeed = if (speed > 0f) speed else 1f
            )
        } catch (t: Throwable) {
            // 集計の失敗で再生監視を止めない。
        }
    }

    private fun shouldTick(): Boolean = shouldTickProgress() || shouldTickMusicNow()

    /** Music Now も止めてよければ、ティッカーを止める。 */
    private fun stopProgressTickerIfNoTracking() {
        if (!shouldTickMusicNow()) stopProgressTicker()
    }

    /**
     * 画面の ON / OFF・省電力モードの切替で、1秒更新をすぐ止める／再開する。
     *
     * v3.2.1: `ACTION_POWER_SAVE_MODE_CHANGED` も受ける（Galaxy の省電力モードで
     * ホームへ戻ったときに歌詞が止まる問題の対策）。省電力の制限そのものを
     * 無効化するような操作はしない（検知して、位置を合わせ直し、更新を再開するだけ）。
     */
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON -> {
                    // v3.2-bate14: 長時間の画面 OFF（Doze）明けは、再生位置の基準が
                    // ずれている。ここでセッションの実値に合わせ直してから
                    // ティッカーを回す（以前は基準が古いままで、歌詞の行が
                    // 進まない・止まったように見えることがあった）。
                    val service = this@MusicNotificationListener
                    NowPlaying.syncPosition(controller?.playbackState)
                    // プロセスが回収されていれば歌詞も消えている。取り直す。
                    try {
                        LyricsRepository.ensure(service)
                    } catch (t: Throwable) {
                        // 取得の失敗で画面 ON の処理を止めない。
                    }
                    syncProgressTicker()
                }
                // v3.2-bate15: 画面 OFF でも、at Music の集計中（再生中・ON）なら
                // ティッカーは止めない。止めるのは集計も不要なときだけ。
                Intent.ACTION_SCREEN_OFF -> stopProgressTickerIfNoTracking()
                // v3.2.1: 省電力モードの ON / OFF（Galaxy の省電力から戻ったとき）。
                PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> {
                    val power = getSystemService(Context.POWER_SERVICE) as? PowerManager
                    val saving = power?.isPowerSaveMode ?: false
                    Log.i(TAG, "power save mode changed: on=$saving")
                    // 省電力中は位置の更新が遅れることがある。実値に合わせ直す。
                    NowPlaying.syncPosition(controller?.playbackState)
                    try {
                        LyricsRepository.ensure(this@MusicNotificationListener)
                    } catch (t: Throwable) {
                        Log.i(TAG, "lyrics ensure skipped: ${t.javaClass.simpleName}")
                    }
                    // 止まっていれば再開し、動いていれば1本に整える（多重起動しない）。
                    syncProgressTicker()
                    WidgetUpdater.updateAllAsync(this@MusicNotificationListener)
                }
            }
        }
    }

    private fun isInteractive(): Boolean {
        val power = getSystemService(Context.POWER_SERVICE) as? PowerManager
        return power?.isInteractive ?: true
    }

    /** 条件を満たすときだけティックを走らせる（何度呼んでもよい）。 */
    private fun syncProgressTicker() {
        if (destroyed) return
        // 二重起動を防ぐ（画面復帰・省電力切替・サービス再接続で何度呼ばれても1本）。
        ticker.cancel()
        if (shouldTick()) {
            // 再開した直後は、状態が変わっていなくても1回は描き直す。
            lastLineKey = null
            lastBarAt = 0L
            Log.i(TAG, "ticker started")
            scheduleNextTick(ProgressSync.LYRIC_TICK_MS)
        } else {
            Log.i(TAG, "ticker not needed")
        }
    }

    /** 次のティックを1本だけ予約する。 */
    private fun scheduleNextTick(delayMs: Long) {
        if (destroyed) return
        ticker.schedule(delayMs)
    }

    private fun stopProgressTicker(reason: String = "") {
        val wasRunning = ticker.isScheduled
        ticker.cancel()
        if (wasRunning) {
            Log.i(TAG, "ticker stopped${if (reason.isBlank()) "" else ": $reason"}")
        }
    }

    private var receiverRegistered = false

    /** v3.3-beta3: MediaSession のリスナーを登録済みか（二重解除の防止）。 */
    private var sessionListenerRegistered = false

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "service created")
        destroyed = false
        // v2.1-beta5: グレースピリオドの末にジャケ写が本当に無くなったら、
        // グレーの ♪ に差し替えて塗り直す。
        NowPlaying.onArtExpired = { mainHandler.post { pushUpdate() } }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            // v3.2.1: 省電力モードの切替（Galaxy の省電力から戻ったとき）。
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }
        // 多重登録しない（サービスが作り直されたときも1回だけ）。
        if (!receiverRegistered) {
            try {
                registerReceiver(screenReceiver, filter)
                receiverRegistered = true
            } catch (t: Throwable) {
                Log.i(TAG, "receiver not registered: ${t.javaClass.simpleName}")
            }
        }
        syncProgressTicker()
    }

    override fun onDestroy() {
        Log.i(TAG, "service destroyed")
        destroyed = true
        // v3.3-beta3: onListenerDisconnected() と同じ片付けを、サービスの終了時にも
        // 必ず行う（MediaSession のリスナー・MediaController のコールバックが
        // 残ったままにならないように）。何度呼んでも例外にならない。
        releaseSessionListener()
        detach()
        NowPlaying.onArtExpired = null
        stopProgressTicker("destroyed")
        if (receiverRegistered) {
            try {
                unregisterReceiver(screenReceiver)
            } catch (e: Exception) {
                // 登録前に落ちた場合など。
            }
            receiverRegistered = false
        }
        super.onDestroy()
    }

    /**
     * v3.3-beta3: MediaSession のリスナーを外す（二重呼び出し安全）。
     * onListenerDisconnected() と onDestroy() の両方が呼ばれても問題ない。
     */
    private fun releaseSessionListener() {
        if (!sessionListenerRegistered) return
        sessionListenerRegistered = false
        val manager = getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
        try {
            manager?.removeOnActiveSessionsChangedListener(sessionsChanged)
        } catch (e: Exception) {
            // すでに外れている・接続が切れている場合は無視する。
        }
    }

    private val callback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            NowPlaying.hasSession = true
            NowPlaying.applyMetadata(metadata)
            // v3.2-bate6: 曲が変わったら、Music Now のセッションを切り替える。
            // v3.2-bate13: at Music が OFF のときは何もしない。
            if (WidgetPrefs.atMusicEnabled(this@MusicNotificationListener)) {
                try {
                    // v3.2-bate15: 直前の曲の最後の端数（0〜1秒）は、この中で
                    // 曲を切り替える前に足す（画面 OFF 中でも取りこぼさない）。
                    MusicNowRepository.onTrackChanged(
                        this@MusicNotificationListener,
                        NowPlaying.title,
                        NowPlaying.artist,
                        NowPlaying.albumArtFor(NowPlaying.title, NowPlaying.artist),
                        NowPlaying.durationMs
                    )
                } catch (t: Throwable) {
                    // 集計の失敗で再生監視を止めない。
                }
            }
            pushUpdate()
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            NowPlaying.hasSession = true
            NowPlaying.applyPlaybackState(state)
            // v3.2-bate6: 一時停止した時点で、Music Now の位置の基準を捨てる。
            observeAtMusic()
            pushUpdate()
            // v3.1-beta1: 再生が始まったら1秒更新を開始、止まったら即停止。
            syncProgressTicker()
        }

        override fun onSessionDestroyed() {
            detach()
            // v3.2: セッションが消えたら、最後に観測できた位置までで締める。
            // それ以上は足さない（読めない時間を推測して水増ししない）。
            if (WidgetPrefs.atMusicEnabled(this@MusicNotificationListener)) {
                try {
                    MusicNowRepository.onSessionLost(this@MusicNotificationListener)
                } catch (t: Throwable) {
                    // 集計の失敗で再生監視を止めない。
                }
            }
            NowPlaying.clear()
            pushUpdate()
        }
    }

    private val sessionsChanged = MediaSessionManager.OnActiveSessionsChangedListener {
        mainHandler.post { bindController() }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        val manager = getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
        if (!sessionListenerRegistered) {
            try {
                manager?.addOnActiveSessionsChangedListener(
                    sessionsChanged,
                    ComponentName(this, MusicNotificationListener::class.java),
                    mainHandler
                )
                sessionListenerRegistered = true
            } catch (e: Exception) {
                // Access revoked between connect and registration.
            }
        }
        bindController()
    }

    override fun onListenerDisconnected() {
        releaseSessionListener()
        detach()
        NowPlaying.clear()
        pushUpdate()
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (!NowPlaying.isEnabled(this, sbn?.packageName)) return
        if (controller == null) {
            bindController()
        } else {
            readNow()
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (!NowPlaying.isEnabled(this, sbn?.packageName)) return
        if (controller == null) {
            NowPlaying.clear()
            pushUpdate()
        }
    }

    private fun bindController() {
        val fresh = SessionAccess.activeController(this)
        if (fresh == null) {
            detach()
            NowPlaying.hasSession = false
            pushUpdate()
            return
        }
        NowPlaying.packageName = fresh.packageName
        val sameSession = controller?.sessionToken == fresh.sessionToken
        if (!sameSession) {
            Log.i(TAG, "session rebound: ${fresh.packageName}")
            detach()
            controller = fresh
            try {
                fresh.registerCallback(callback, mainHandler)
            } catch (e: Exception) {
                // Session died between lookup and registration.
            }
        }
        readNow()
    }

    private fun readNow() {
        val current = controller ?: return
        // v2.0-beta3: オフにされたアプリのセッションは読まない（選び直す）。
        if (!NowPlaying.isEnabled(this, current.packageName)) {
            detach()
            bindController()
            return
        }
        NowPlaying.hasSession = true
        NowPlaying.packageName = current.packageName
        // v2.0-beta3: 実際に鳴っているアプリだけを「最後に使ったアプリ」として覚える。
        // （止まっているセッションで上書きすると、Apple Music を落としたときに
        //   Amazon Music を選んでしまう。）
        if (NowPlaying.isPlayingState(current.playbackState?.state)) {
            WidgetPrefs.setLastMusicPackage(this, current.packageName)
        }
        NowPlaying.applyMetadata(current.metadata)
        NowPlaying.applyPlaybackState(current.playbackState)
        // v3.2-bate14: セッションに再接続した直後は、再生位置の基準を実値へ
        // 合わせ直す（前のセッションの基準のままだと、歌詞の行がずれたまま）。
        NowPlaying.syncPosition(current.playbackState)
        try {
            LyricsRepository.ensure(this)
        } catch (t: Throwable) {
            // 歌詞の取り直しに失敗しても、再生監視は続ける。
        }
        // v3.2-bate6: 画面を開いたとき・通知が来たときに、Music Now の状態も1回見る。
        observeAtMusic()
        pushUpdate()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // v2.0-beta3: ダークモードの切り替え（と文字サイズ・言語の変更）で、
        // ウィジェットの色をすぐ塗り直す。
        pushUpdate()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 設定画面で対応アプリを切り替えたとき、購読先を選び直す。
        when (intent?.action) {
            ACTION_REBIND -> bindController()
            // v3.1-beta8: ウィジェットが置かれた直後から 1秒更新を回す
            // （再生中にウィジェットを追加してもバーが止まったままにならない）。
            ACTION_SYNC_PROGRESS -> syncProgressTicker()
        }
        return super.onStartCommand(intent, flags, startId)
    }

    private fun detach() {
        try {
            controller?.unregisterCallback(callback)
        } catch (e: Exception) {
            // Ignore.
        }
        controller = null
    }

    private fun pushUpdate() {
        WidgetUpdater.updateAllAsync(this)
        syncProgressTicker()
    }

    companion object {
        private const val TAG = "MusicListener"

        /** 設定画面から「対応アプリを選び直して」と頼むためのアクション。 */
        const val ACTION_REBIND = "com.musicwidget.app.action.REBIND"

        /** v3.1-beta8: ウィジェット設置時に 1秒更新を開始してもらうアクション。 */
        const val ACTION_SYNC_PROGRESS = "com.musicwidget.app.action.SYNC_PROGRESS"

        /** ウィジェットが置かれたら、リスナーに再生バーの1秒更新を始めさせる。 */
        fun requestProgressSync(context: Context) {
            try {
                context.startService(
                    Intent(context, MusicNotificationListener::class.java)
                        .setAction(ACTION_SYNC_PROGRESS)
                )
            } catch (e: Exception) {
                // 起こせない端末では、次の再生状態の変化で自然に始まる。
            }
        }
    }
}
