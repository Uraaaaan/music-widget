package com.musicwidget.app

import android.app.PendingIntent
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
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicLong

/**
 * Watches the media session of the supported players (Apple Music, Spotify,
 * Amazon Music, LINE MUSIC) and pushes a widget refresh on every metadata /
 * playback-state change.
 *
 * The service is only active while the user has granted notification access;
 * that same grant is what allows MediaSessionManager.getActiveSessions().
 */
class MusicNotificationListener : NotificationListenerService() {

    @Volatile
    private var controller: MediaController? = null
    @Volatile
    private var callback: MediaController.Callback? = null
    @Volatile
    private var callbackEpoch: Long? = null

    /** v3.3.6: 診断ログの重複を抑えるための、最後に記録した MediaController 状態。 */
    private var lastControllerStateLog: String = ""
    /**
     * v3.3.2: 購読の世代番号。読み書きが重なっても壊れないよう原子的に扱う
     * （`++` は読みと書きの2段階なので、別スレッドから見ると同じ値が2回出うる）。
     */
    private val callbackRegistrationId = AtomicLong(0L)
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
                // v4.0-beta1.0: おやすみタイマーの期限確認（1秒ごと）。
                try {
                    SleepTimer.onTick(this@MusicNotificationListener)
                } catch (t: Throwable) {
                    // タイマーの失敗で再生監視を止めない。
                }
                if (!shouldTick()) {
                    stopProgressTicker("nothing to update")
                    return
                }
                // 毎ティック、本物の再生位置へ合わせる（ドリフト防止）。
                // fullReset と直列化し、初期化後に古い tick が at Music を再保存しない。
                val tickEpoch = NowPlaying.sessionEpoch()
                if (callbackEpoch == tickEpoch) {
                    NowPlaying.runIfSessionEpochCurrent(tickEpoch) {
                        // v3.3.1: セッションの状態が一時的に読めない（null）ときに
                        // syncPosition(null) を呼ぶと速度が 0 になり、再生中なのに
                        // 位置が進まなくなる（歌詞が固まる）。読めるときだけ合わせる。
                        val state = controller?.playbackState
                        if (state != null) {
                            NowPlaying.syncPosition(state, tickEpoch)
                        }
                        observeAtMusicUnchecked()
                    }
                }
                val app = this@MusicNotificationListener
                // v3.2-bate15: 画面 OFF 中（や、バー・歌詞が両方 OFF のとき）は
                // 描き直さないが、at Music の集計のため 1秒ティックは続ける。
                progressTicking = shouldTickProgress()
                lyrics = WidgetPrefs.showLyrics(app) && AppLanguage.lyricsVisible(app)
                if (progressTicking) {
                    val progress = WidgetPrefs.showProgress(app)
                    val now = android.os.SystemClock.elapsedRealtime()
                    val lineKey = if (lyrics) LyricsRepository.lineKey(app) else null
                    val lineChanged = lineKey != null && lineKey != lastLineKey
                    val barDue = progress &&
                        (lastBarAt == 0L || now - lastBarAt >= ProgressSync.TICK_MS)
                    if (lineChanged || barDue) {
                        if (progress) lastBarAt = now
                        // v4.0-beta1.0: for Tab ウィジェットの進捗バー・歌詞も同じタイミングで更新する。
                        try {
                            TabWidgetUpdater.tick(app)
                        } catch (t: Throwable) {
                            // タブウィジェットの失敗で再生監視を止めない。
                        }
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
        showProgress = WidgetPrefs.showProgress(this) || (WidgetPrefs.showLyrics(this) && AppLanguage.lyricsVisible(this)),
        interactive = isInteractive(),
        hasPlacedWidgets = WidgetUpdater.hasPlacedWidgets(this) || TabWidgetUpdater.hasPlaced(this)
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
    /** 呼び出し側が sessionStateLock を保持しているときに実行する。 */
    private fun observeAtMusicUnchecked() {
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

    private fun shouldTick(): Boolean =
        shouldTickProgress() || shouldTickMusicNow() || SleepTimer.isActive(this)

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
                    val epoch = NowPlaying.sessionEpoch()
                    // v3.3.2: ティッカーと同じく、状態が読めない（null）ときに
                    // syncPosition(null) を呼ばない（速度が 0 になって歌詞が止まる）。
                    // 取得と反映はセッションのロック・世代の中で行う（fullReset と直列化）。
                    val state = controller?.playbackState
                    if (callbackEpoch == epoch && state != null) {
                        NowPlaying.runIfSessionEpochCurrent(epoch) {
                            NowPlaying.syncPosition(state, epoch)
                        }
                    }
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
                    val epoch = NowPlaying.sessionEpoch()
                    // v3.3.2: 画面 ON と同じ（null の状態で速度を 0 にしない・
                    // 世代の中でのみ反映する）。
                    val state = controller?.playbackState
                    if (callbackEpoch == epoch && state != null) {
                        NowPlaying.runIfSessionEpochCurrent(epoch) {
                            NowPlaying.syncPosition(state, epoch)
                        }
                    }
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
        // v3.3.4 (1-6.6): すでに正しく回っているなら、cancel→再予約しない
        // （コールバックのたびにティックが後ろ倒しになり、バーも強制再送になっていた）。
        if (!shouldTick()) {
            stopProgressTicker("not needed")
            return
        }
        if (ticker.isScheduled) return
        // 再開した直後は、状態が変わっていなくても1回は描き直す。
        lastLineKey = null
        lastBarAt = 0L
        Log.i(TAG, "ticker started")
        scheduleNextTick(ProgressSync.LYRIC_TICK_MS)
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
        // v3.3.5: Apple Music の通知 Action を MediaActionReceiver から読めるよう、
        // バインド中のインスタンスを覚えておく。
        liveInstance = this
        // fullReset() clears NowPlaying's application Context. Reattach it when this
        // long-lived service is recreated so fresh, post-reset metadata can be saved.
        NowPlaying.attach(this)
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
                // v3.3.5: API 34+ の推奨に合わせ、システム保護ブロードキャストを
                // RECEIVER_NOT_EXPORTED で受け取る。
                ContextCompat.registerReceiver(
                    this, screenReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED
                )
                receiverRegistered = true
            } catch (t: Throwable) {
                Log.i(TAG, "receiver not registered: ${t.javaClass.simpleName}")
            }
        }
        syncProgressTicker()
    }

    override fun onDestroy() {
        Log.i(TAG, "service destroyed")
        if (liveInstance === this) liveInstance = null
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

    /**
     * 登録時点の reset 世代・MediaSession token・登録 ID を捕捉する。
     * fullReset 後に古い callback が遅れて届いても、現在の購読ではないため破棄する。
     */
    private fun createSessionCallback(
        expectedEpoch: Long,
        expectedToken: android.media.session.MediaSession.Token,
        registrationId: Long
    ): MediaController.Callback = object : MediaController.Callback() {

        private fun isCurrent(): Boolean =
            !destroyed &&
                callbackRegistrationId.get() == registrationId &&
                callbackEpoch == expectedEpoch &&
                NowPlaying.sessionEpoch() == expectedEpoch &&
                controller?.sessionToken == expectedToken

        override fun onMetadataChanged(metadata: MediaMetadata?) {
            if (!isCurrent()) return
            val accepted = NowPlaying.runIfSessionEpochCurrent(expectedEpoch) {
                if (!isCurrent()) return@runIfSessionEpochCurrent
                NowPlaying.hasSession = true
                if (!NowPlaying.applyMetadata(metadata, expectedEpoch)) return@runIfSessionEpochCurrent
                // fullReset と直列化したまま at Music の曲切替処理まで完了させる。
                if (WidgetPrefs.atMusicEnabled(this@MusicNotificationListener)) {
                    try {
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
            }
            if (!accepted || !isCurrent()) return
            // v4.0-beta1.0: 「あと◯曲」のおやすみタイマー。曲が切り替わったら残りを減らす。
            try {
                SleepTimer.onTrackChanged(this@MusicNotificationListener)
            } catch (t: Throwable) {
                // タイマーの失敗で再生監視を止めない。
            }
            // v4.0-beta1.0: すれ違い共有が ON なら、広告の楽曲タグを新しい曲に合わせる。
            try {
                ProximityShare.onTrackChanged(this@MusicNotificationListener)
            } catch (t: Throwable) {
                // 共有の失敗で再生監視を止めない。
            }
            pushUpdate()
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            if (!isCurrent()) return
            val accepted = NowPlaying.runIfSessionEpochCurrent(expectedEpoch) {
                if (!isCurrent()) return@runIfSessionEpochCurrent
                NowPlaying.hasSession = true
                if (!NowPlaying.applyPlaybackState(state, expectedEpoch)) {
                    return@runIfSessionEpochCurrent
                }
                observeAtMusicUnchecked()
            }
            if (!accepted || !isCurrent()) return
            pushUpdate()
            syncProgressTicker()
        }

        override fun onSessionDestroyed() {
            if (!isCurrent()) return
            var processed = false
            val accepted = NowPlaying.runIfSessionEpochCurrent(expectedEpoch) {
                if (!isCurrent()) return@runIfSessionEpochCurrent
                processed = true
                detach()
                if (WidgetPrefs.atMusicEnabled(this@MusicNotificationListener)) {
                    try {
                        MusicNowRepository.onSessionLost(this@MusicNotificationListener)
                    } catch (t: Throwable) {
                        // 集計の失敗で再生監視を止めない。
                    }
                }
                NowPlaying.clear(expectedEpoch)
            }
            if (accepted && processed) {
                pushUpdate()
                // v3.3.4 (1-6.1): 破棄後も別の再生セッションがあれば束ね直す。
                mainHandler.post { if (!destroyed) bindController() }
            }
        }
    }

    private val sessionsChanged = MediaSessionManager.OnActiveSessionsChangedListener {
        mainHandler.post {
            DiagnosticLog.add("listener", "active sessions changed")
            bindController()
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        DiagnosticLog.add("listener", "connected")
        liveInstance = this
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
        DiagnosticLog.add("listener", "disconnected")
        releaseSessionListener()
        detach()
        NowPlaying.clear()
        pushUpdate()
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (!NowPlaying.isEnabled(this, sbn?.packageName)) return
        val epoch = NowPlaying.sessionEpoch()
        val current = controller
        // v3.3.4 (1-6.1): 通知元パッケージが購読中ではない、または再生中の
        // セッションが別アプリに変わっていたら、選び直す。
        val fromOtherPackage = current != null && sbn?.packageName != current.packageName
        val playingElsewhere = try {
            val playing = SessionAccess.playingPackage(this)
            current != null && playing != null && playing != current.packageName
        } catch (t: Throwable) {
            false
        }
        if (current == null || callbackEpoch != epoch || fromOtherPackage || playingElsewhere) {
            bindController()
        } else {
            readNow(epoch)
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
        // The service may already be alive when fullReset() clears appContext.
        // Reattach before reading a fresh session in the new epoch.
        NowPlaying.attach(this)
        val epoch = NowPlaying.sessionEpoch()
        val fresh = SessionAccess.activeController(this)
        if (fresh == null) {
            DiagnosticLog.add("listener", "no media session previous=${controller?.packageName ?: "none"}")
            lastControllerStateLog = ""
            detach()
            // v3.3.4 (1-1): セッションが消えたら再生中表示・速度も落とす
            // （曲名・ジャケ写は残る）。[clear] 側でも世代を確かめている。
            NowPlaying.runIfSessionEpochCurrent(epoch) {
                NowPlaying.clear(epoch)
            }
            pushUpdate()
            return
        }
        val sameSession = controller?.sessionToken == fresh.sessionToken
        val sameEpoch = callbackEpoch == epoch && callback != null
        if (!sameSession || !sameEpoch) {
            DiagnosticLog.add(
                "listener",
                "controller select pkg=${fresh.packageName} sameSession=$sameSession sameEpoch=$sameEpoch"
            )
            detach()
            controller = fresh
            val registrationId = callbackRegistrationId.incrementAndGet()
            val newCallback = createSessionCallback(epoch, fresh.sessionToken, registrationId)
            callback = newCallback
            callbackEpoch = epoch
            try {
                fresh.registerCallback(newCallback, mainHandler)
            } catch (e: Exception) {
                // v3.3.4 (1-6.8): 登録に失敗したまま controller / callbackEpoch を残すと、
                // 次の bindController が「同じセッションで登録済み」と見て再試行しなかった。
                // 失敗時は外して状態を戻し、次の bind で再試行できるようにする。
                Log.i(TAG, "registerCallback failed: ${e.javaClass.simpleName}")
                detach()
                return
            }
        }
        readNow(epoch)
    }

    private fun readNow(expectedEpoch: Long) {
        if (expectedEpoch != NowPlaying.sessionEpoch() || callbackEpoch != expectedEpoch) return
        val current = controller ?: return
        val registrationId = callbackRegistrationId.get()
        val expectedToken = current.sessionToken
        // v2.0-beta3: オフにされたアプリのセッションは読まない（選び直す）。
        if (!NowPlaying.isEnabled(this, current.packageName)) {
            detach()
            bindController()
            return
        }
        var applied = false
        val accepted = NowPlaying.runIfSessionEpochCurrent(expectedEpoch) {
            // bindController()/detach() が並行して購読先を変えていたら、取得済みの
            // 古いcontroller情報は新しい購読のデータとして保存しない。
            if (registrationId != callbackRegistrationId.get() ||
                callbackEpoch != expectedEpoch || controller?.sessionToken != expectedToken
            ) return@runIfSessionEpochCurrent
            NowPlaying.hasSession = true
            NowPlaying.packageName = current.packageName
            // 実際に鳴っているアプリだけを「最後に使ったアプリ」として覚える。
            if (NowPlaying.isPlayingState(current.playbackState?.state)) {
                WidgetPrefs.setLastMusicPackage(this, current.packageName)
            }
            applied = NowPlaying.applyMetadata(current.metadata, expectedEpoch) &&
                NowPlaying.applyPlaybackState(current.playbackState, expectedEpoch)
            if (applied) {
                NowPlaying.syncPosition(current.playbackState, expectedEpoch)
                observeAtMusicUnchecked()
            }
        }
        if (!accepted || !applied) return
        // v3.3.6: 診断ログ用に MediaController の状態を残す（曲名・アーティスト名は入れない）。
        // 同じ状態の繰り返しは記録しない（曲名等のない技術的な値だけ）。
        try {
            val state = current.playbackState
            val key = "${current.packageName}|${state?.state}|${state?.actions}|" +
                "${NowPlaying.durationMs}|${NowPlaying.isPlaying}"
            if (key != lastControllerStateLog) {
                lastControllerStateLog = key
                DiagnosticLog.add(
                    "listener",
                    "controller state pkg=${current.packageName} playState=${state?.state} " +
                        "actions=${state?.actions} durationMs=${NowPlaying.durationMs} " +
                        "playing=${NowPlaying.isPlaying}"
                )
            }
        } catch (t: Throwable) {
            // 診断ログの失敗で再生監視を止めない。
        }
        try {
            LyricsRepository.ensure(this)
        } catch (t: Throwable) {
            // 歌詞の取り直しに失敗しても、再生監視は続ける。
        }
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
            // v3.1-beta8: ウィジェットが置かれた直後から 1秒更新を回す
            // （再生中にウィジェットを追加してもバーが止まったままにならない）。
            ACTION_SYNC_PROGRESS -> syncProgressTicker()
        }
        // v3.3.4 (1-6.4): startService は合図にだけ使い、起動状態を残さない。
        // （通知リスナー本体はシステムのバインドで動き続ける）
        try {
            stopSelf(startId)
        } catch (t: Throwable) {
            Log.i(TAG, "stopSelf skipped: ${t.javaClass.simpleName}")
        }
        super.onStartCommand(intent, flags, startId)
        return START_NOT_STICKY
    }

    private fun detach() {
        val oldController = controller
        val oldCallback = callback
        // 登録解除前でも、キュー済みの古いイベントが実行されないよう先に無効化。
        callbackRegistrationId.incrementAndGet()
        callback = null
        callbackEpoch = null
        controller = null
        try {
            if (oldController != null && oldCallback != null) {
                oldController.unregisterCallback(oldCallback)
            }
        } catch (e: Exception) {
            // Ignore.
        }
    }

    private fun pushUpdate() {
        WidgetUpdater.updateAllAsync(this)
        syncProgressTicker()
    }

    /** v3.3.5: Apple Music の通知 Action 1つ分（送信に必要な情報だけ）。 */
    data class NotificationActionEntry(
        val index: Int,
        val title: String?,
        val pendingIntent: PendingIntent?
    )

    companion object {
        private const val TAG = "MusicListener"

        /**
         * v3.3.5: いまバインドされているリスナー（未接続なら null）。
         *
         * Apple Music の操作ボタンは、このリスナーが見ている現在の通知
         * （[NotificationListenerService.getActiveNotifications]）の Action から送る。
         */
        @Volatile
        private var liveInstance: MusicNotificationListener? = null

        /**
         * v3.3.5: バインド中のリスナーが現在見ている `com.apple.android.music` の
         * 通知 Action 一覧（通知順）。リスナー未バインド・通知なしなら null。
         *
         * 実機では、Apple Music の MediaSession は transportControls を無視するが、
         * この通知 Action の PendingIntent を送ると前へ・一時停止/再生・次へが
         * 確実に動く。Action が見つからないときは呼び出し側が従来の経路へ戻す。
         */
        fun activeAppleNotificationActions(): List<NotificationActionEntry>? {
            val instance = liveInstance ?: return null
            return try {
                val notifications = instance.activeNotifications ?: return null
                val candidates = notifications
                    .filter { it != null && it.packageName == NowPlaying.APPLE_MUSIC_PACKAGE }
                    .mapNotNull { it?.notification }
                    .filter { (it.actions?.isNotEmpty() == true) }
                // v3.3.5: 複数あるときは、メディア操作の通知（CATEGORY_TRANSPORT か
                // EXTRA_MEDIA_SESSION 付き）を優先し、同じ条件なら Action の多いものを選ぶ。
                val notification = candidates.maxWithOrNull(
                    compareBy<android.app.Notification>(
                        { if (it.category == android.app.Notification.CATEGORY_TRANSPORT) 1 else 0 },
                        { if (it.extras?.containsKey(android.app.Notification.EXTRA_MEDIA_SESSION) == true) 1 else 0 },
                        { it.actions?.size ?: 0 }
                    )
                ) ?: return null
                DiagnosticLog.add(
                    "notif",
                    "apple notification candidates=${candidates.size} actions=${notification.actions?.size ?: 0}"
                )
                notification.actions?.mapIndexed { index, action ->
                    NotificationActionEntry(
                        index = index,
                        title = action.title?.toString(),
                        pendingIntent = action.actionIntent
                    )
                }
            } catch (t: Throwable) {
                Log.i(TAG, "active apple notification unreadable: ${t.javaClass.simpleName}")
                null
            }
        }

        /** v3.1-beta8: ウィジェット設置時に 1秒更新を開始してもらうアクション。 */
        const val ACTION_SYNC_PROGRESS = "com.musicwidget.app.action.SYNC_PROGRESS"

        /**
         * 完全初期化後・アプリ切替後、現在の MediaSession を新しい世代で購読し直す。
         * v3.3.4 (1-6.4): startService ではなく NotificationListenerService.requestRebind
         * でシステムに再接続を頼む（バックグラウンド起動制限を受けない）。
         */
        fun requestRebind(context: Context) {
            try {
                NotificationListenerService.requestRebind(
                    ComponentName(context.applicationContext, MusicNotificationListener::class.java)
                )
            } catch (e: Exception) {
                Log.i("MusicListener", "requestRebind failed: ${e.javaClass.simpleName}")
            }
        }

        /** ウィジェットが置かれたら、リスナーに再生バーの更新を始めさせる
         * （ホームへ戻ったときも呼ばれる）。
         *
         * v3.3.5: バインド中のリスナーがいれば直接メインスレッドで再同期する。
         * 以前は startService に頼っていたが、アプリがバックグラウンドのときの
         * startService は Android 8+ で制限され、黙って失敗していた。
         * リスナーが未接続のときだけ、従来の startService を試す。
         */
        fun requestProgressSync(context: Context) {
            val instance = liveInstance
            if (instance != null) {
                try {
                    instance.mainHandler.post {
                        if (!instance.destroyed) instance.syncProgressTicker()
                    }
                    return
                } catch (t: Throwable) {
                    Log.i(TAG, "direct sync request failed: ${t.javaClass.simpleName}")
                }
            }
            try {
                context.startService(
                    Intent(context.applicationContext, MusicNotificationListener::class.java)
                        .setAction(ACTION_SYNC_PROGRESS)
                )
            } catch (e: Exception) {
                // 起こせない端末では、次の再生状態の変化で自然に始まる。
            }
        }
    }
}
