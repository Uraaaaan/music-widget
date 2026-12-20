package com.musicwidget.app

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * Last known "now playing" state of the player the widget is following.
 *
 * v1.3: Apple Music, Spotify, Amazon Music and LINE MUSIC all publish their
 * playback through a MediaSession, so any of them can drive the widget. The
 * package that owns the session being followed is kept in [packageName] so that
 * tapping the widget opens the right app.
 *
 * Both the notification listener (long lived) and the widget provider (short
 * lived) write into this singleton so a widget update always has something to
 * show.
 */
object NowPlaying {

    const val APPLE_MUSIC_PACKAGE = "com.apple.android.music"
    const val SPOTIFY_PACKAGE = "com.spotify.music"
    const val AMAZON_MUSIC_PACKAGE = "com.amazon.mp3"
    const val LINE_MUSIC_PACKAGE = "jp.linecorp.linemusic.android"

    // v3.1.1: 対応アプリを 4 → 9 に拡大（本人の「YTMとAWA/SoundCloudは頼む」
    // 「Nintendo Music・ボカコレも」）。通常の YouTube（com.google.android.youtube）は
    // 動画アプリなので入れない。
    const val YOUTUBE_MUSIC_PACKAGE = "com.google.android.apps.youtube.music"
    const val AWA_PACKAGE = "fm.awa.liverpool"
    const val SOUNDCLOUD_PACKAGE = "com.soundcloud.android"
    const val NINTENDO_MUSIC_PACKAGE = "com.nintendo.znba"
    const val BOKACOLLE_PACKAGE = "jp.nicovideo.nicobox"

    /** v3.3.6: 楽天ミュージックを標準対応アプリに追加（末尾・既存の優先順位は維持）。 */
    const val RAKUTEN_MUSIC_PACKAGE = "jp.co.rakuten.music"

    /** Players the widget can read and control, in the order we prefer them. */
    val SUPPORTED_PACKAGES = listOf(
        APPLE_MUSIC_PACKAGE,
        SPOTIFY_PACKAGE,
        YOUTUBE_MUSIC_PACKAGE,
        AMAZON_MUSIC_PACKAGE,
        LINE_MUSIC_PACKAGE,
        AWA_PACKAGE,
        SOUNDCLOUD_PACKAGE,
        NINTENDO_MUSIC_PACKAGE,
        BOKACOLLE_PACKAGE,
        RAKUTEN_MUSIC_PACKAGE
    )

    /** v3.3-beta3: 端末の固定リストだけを見る判定（後方互換）。 */
    fun isSupported(packageName: String?): Boolean =
        packageName != null && SUPPORTED_PACKAGES.contains(packageName)

    /**
     * v3.3-beta3: いま対応している音楽アプリの一覧。
     *
     * 標準の 10 アプリ（この順番が優先順位。v3.3.6 で楽天ミュージックを追加）の
     * 後ろに、外部設定で追加された対応アプリを足す（同じパッケージは重複させない）。
     * 外部設定が無効・期限切れ・不正なら [SUPPORTED_PACKAGES] だけになる
     * （[RemoteConfigApplier.extraSupportedPackages] が面倒を見る）。
     *
     * MediaSession の選択（[SessionAccess]）、有効判定（[WidgetPrefs]）、
     * 最後に使ったアプリの検証（[WidgetPrefs.setLastMusicPackage]）は、
     * すべてこの 1 か所を通す（判定の一元化）。
     */
    fun supportedPackages(context: Context): List<String> {
        val extras = try {
            RemoteConfigApplier.extraSupportedPackages(context)
                .filterNot { SUPPORTED_PACKAGES.contains(it) }
        } catch (t: Throwable) {
            emptyList()
        }
        return if (extras.isEmpty()) SUPPORTED_PACKAGES else SUPPORTED_PACKAGES + extras
    }

    /** v3.3-beta3: 外部設定の追加アプリも含めた対応判定。 */
    fun isSupported(context: Context, packageName: String?): Boolean =
        packageName != null && supportedPackages(context).contains(packageName)

    /** v2.0-beta3: 対応アプリのうち、ユーザーがオンにしているものか。 */
    fun isEnabled(context: Context, packageName: String?): Boolean =
        WidgetPrefs.isPlayerEnabled(context, packageName)

    @Volatile
    var hasSession: Boolean = false

    /** Package of the app the widget is currently following. */
    @Volatile
    var packageName: String = APPLE_MUSIC_PACKAGE

    /** Track title only. Empty when nothing is playing. */
    @Volatile
    var title: String = ""

    /**
     * v2.1: アーティスト名（無ければアルバムのアーティスト、それも無ければ
     * 通知のサブタイトル）。設定で表示を切れる。空なら何も出しません。
     */
    @Volatile
    var artist: String = ""

    /** v3.2: アルバム名（歌詞の取得で使う。無ければ空）。 */
    @Volatile
    var album: String = ""

    @Volatile
    var isPlaying: Boolean = false

    @Volatile
    var albumArt: Bitmap? = null

    /**
     * v3.2-bate8: [albumArt] が **どの曲の絵か**。
     *
     * 曲送り直後、Apple Music は「新しい曲名・ジャケ写なし」を先に送り、
     * 1.5 秒後にジャケ写付きで送ってくる。グレースの間は前の曲の絵を表示し続ける
     * ので、このキーを持たないと「新しい曲の絵」として前の曲のジャケ写を
     * 保存してしまう（Music Now の1位ジャケ写ズレの原因）。
     */
    @Volatile
    internal var artTrackKey: String? = null

    /** 曲を見分けるキー（保存側の songKey と同じ作り）。 */
    internal fun trackKey(title: String, artist: String): String =
        title.trim().lowercase(java.util.Locale.ROOT) + "\u0001" +
            artist.trim().lowercase(java.util.Locale.ROOT)

    /**
     * v3.2-bate8: その曲のためのジャケ写だけを返す。
     *
     * グレース中（新しい曲名に対してまだ前の曲の絵しか無い）は null を返すので、
     * Music Now は間違った絵を保存しない。表示側は今までどおり [albumArt] を使う。
     */
    fun albumArtFor(title: String, artist: String): Bitmap? {
        val art = albumArt ?: return null
        val key = artTrackKey ?: return null
        return if (key == trackKey(title, artist)) art else null
    }

    /**
     * v2.1-beta5: グレースピリオド（曲送り直後のチカつき防止）。
     *
     * Apple Music は曲を変えた瞬間に「新しい曲名・null のジャケ写」を送り、
     * 0.5〜1.5 秒あとにもう一度ジャケ写付きで送ってくる。素直に null を
     * 反映すると、その間だけグレーの ♪ にチカッと落ちてしまう。
     *
     * そこで「ジャケ写が消えた」通知を受けたら [ART_GRACE_MS] は前のジャケ写を
     * そのまま残し、その間に新しいジャケ写が来たら差し替える。来なかったときだけ
     * ♪ に落とす。[artToken] で世代管理しているので、連続でスキップしても
     * 古いタイマーが新しいジャケ写を消すことはない。
     */
    private const val ART_GRACE_MS = 1500L

    private val artHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var artToken: Int = 0

    /** グレースの末に本当にジャケ写が無くなったときの通知（ウィジェットの塗り直し用）。 */
    @Volatile
    var onArtExpired: (() -> Unit)? = null

    // ------------------------------------------------- 曲の進み具合 --

    /** 曲の長さ（ミリ秒）。分からないときは 0。 */
    @Volatile
    var durationMs: Long = 0L
        private set

    @Volatile
    private var positionMs: Long = 0L

    @Volatile
    private var positionAtElapsed: Long = 0L

    @Volatile
    private var playbackSpeed: Float = 0f

    /**
     * v2.1-beta5: いまの進み具合（0..1）。長さが分からないときは -1 を返し、
     * プログレスバーを出さない。再生中は経過時間から伸ばすので、20〜30 秒ごとの
     * 塗り直しでもバーがちゃんと進んで見える。
     *
     * v3.1-beta8: 計算は [ProgressSync] に移した（1秒ごとの更新をテストできる）。
     */
    /** v3.2: いまの再生位置（ミリ秒）。歌詞の行を決めるのに使う。 */
    fun positionNow(): Long = ProgressSync.positionAt(
        positionMs = positionMs,
        playbackSpeed = playbackSpeed,
        elapsedMs = SystemClock.elapsedRealtime() - positionAtElapsed,
        durationMs = durationMs
    )

    fun progressFraction(): Float = ProgressSync.fraction(
        positionMs = positionMs,
        playbackSpeed = playbackSpeed,
        elapsedMs = SystemClock.elapsedRealtime() - positionAtElapsed,
        durationMs = durationMs
    )

    /**
     * v3.1-beta8: 1秒ティックのたびに、再生位置をセッションの値で補正する。
     * （位置はセッション側でも秒単位でしか更新されないことがあるので、
     *   毎秒読み直してずれを溜めない。）再生/停止の判定には触らない。
     *
     * v3.2-bate2: 基準時刻は **セッションが位置を書いた時刻**
     * （`PlaybackState.lastPositionUpdateTime`）を使う。ここを「いまの時刻」に
     * していたのが、再生中に歌詞が同じ行で固まる原因だった
     * （毎秒、時間がその瞬間に巻き戻っていた）。
     */
    fun syncPosition(state: PlaybackState?, expectedEpoch: Long? = null): Boolean =
        synchronized(sessionStateLock) {
            if (expectedEpoch != null && sessionEpochCounter.get() != expectedEpoch) {
                return@synchronized false
            }
            if (state == null) {
                playbackSpeed = 0f
                return@synchronized true
            }
            val now = SystemClock.elapsedRealtime()
            positionMs = state.position.coerceAtLeast(0L)
            positionAtElapsed = ProgressSync.positionBase(now, state.lastPositionUpdateTime)
            playbackSpeed = ProgressSync.speedFor(
                ProgressSync.isPlayingState(state.state),
                state.playbackSpeed
            )
            true
        }

    /**
     * v2.1-beta3.0.4: 最後に聴いた曲を残すための Context。
     * ウィジェットはプロセスが切れたあとに起こされるので、メモリの値だけでは
     * 曲名・ジャケ写が消えてしまう（[LastTrack] が受け皿）。
     */
    @Volatile
    private var appContext: Context? = null

    /**
     * 初期化と MediaSession 由来のメタデータ反映を直列化するロック。
     * fullReset が LastTrack.clear() を完了するまで、古い callback の保存を通さない。
     */
    private val sessionStateLock = Any()
    private val sessionEpochCounter = java.util.concurrent.atomic.AtomicLong(0L)

    /** MediaSession callback の登録時に取得し、初期化後の古いイベントを拒否する世代。 */
    fun sessionEpoch(): Long = sessionEpochCounter.get()

    /** expectedEpoch が現在の世代なら、処理全体を初期化と直列化して実行する。 */
    fun runIfSessionEpochCurrent(expectedEpoch: Long, block: () -> Unit): Boolean =
        synchronized(sessionStateLock) {
            if (sessionEpochCounter.get() != expectedEpoch) return@synchronized false
            block()
            true
        }

    fun attach(context: Context) {
        synchronized(sessionStateLock) {
            if (appContext == null) appContext = context.applicationContext
        }
    }

    /** メモリが空（プロセスが切り替わった）のときだけ、最後の曲を戻す。 */
    fun restoreLast(context: Context) {
        synchronized(sessionStateLock) {
            attach(context)
            if (title.isBlank() && albumArt == null) {
                LastTrack.restore(context)
                // v3.3-beta4: 曲だけでなく **開く先のアプリ** も戻す（指示書 5 章）。
                // 以前はここで既定の Apple Music のままになっていて、Spotify だけを
                // 使っている人が、セッションの切れたあとにウィジェットをタップすると
                // Apple Music（未インストールならストア）が開いていた。
                packageName = startPackage(context)
            }
        }
    }

    /**
     * v3.3-beta4: プロセス再起動後に「どの音楽アプリを開くか」を決める。
     *
     * 優先順位（ChatGPT 指示書 5 章）:
     *  ① 現在有効な **再生中** の MediaSession のパッケージ
     *  ② [WidgetPrefs.lastMusicPackage]（ユーザーが最後に操作したアプリ）
     *  ③ [LastTrack] が覚えているアプリ（対応・有効なものだけ）
     *  ④ Apple Music（有効なら）／有効なアプリの先頭（最後の逃げ道）
     *
     * どの段でも、対応していない・ユーザーが OFF にした・削除済みのアプリは
     * 飛ばす。通知へのアクセスが無い端末でも落ちない（セッションの問い合わせは
     * 例外を握りつぶす）。
     */
    fun startPackage(context: Context): String {
        attach(context)
        val supported = try {
            supportedPackages(context)
        } catch (t: Throwable) {
            SUPPORTED_PACKAGES
        }
        val enabled = try {
            WidgetPrefs.enabledPlayers(context)
        } catch (t: Throwable) {
            SUPPORTED_PACKAGES
        }
        val playing = try {
            SessionAccess.playingPackage(context)
        } catch (t: Throwable) {
            null
        }
        val last = try {
            WidgetPrefs.lastMusicPackage(context)
        } catch (t: Throwable) {
            null
        }
        val saved = try {
            LastTrack.packageName(context)
        } catch (t: Throwable) {
            null
        }
        return chooseStartPackage(
            playing = playing,
            followed = if (hasSession) packageName else null,
            last = last,
            saved = saved,
            supported = supported,
            enabled = enabled
        )
    }

    /**
     * v3.3-beta4: [startPackage] の判定部分（テストできるよう純粋関数にしてある）。
     *
     * 順番は ChatGPT 指示書 5 章のとおり:
     *  ① [playing]（再生中のセッション）
     *  ② [followed]（このプロセスがフォローしているアプリ）
     *  ③ [last]（最後に操作したアプリ）
     *  ④ [saved]（最後に曲を届けたアプリ）
     *  ⑤ [APPLE_MUSIC_PACKAGE]（有効なら）／[enabled] の先頭
     *
     * ①〜④は、[supported] にあり、かつ [enabled] に含まれるものだけ使う
     * （未対応・OFF・削除済みのアプリへは戻らない）。
     */
    internal fun chooseStartPackage(
        playing: String?,
        followed: String?,
        last: String?,
        saved: String?,
        supported: List<String>,
        enabled: List<String>
    ): String {
        fun usable(pkg: String?): Boolean =
            pkg != null && supported.contains(pkg) && enabled.contains(pkg)
        if (usable(playing)) return playing!!
        if (usable(followed)) return followed!!
        if (usable(last)) return last!!
        if (usable(saved)) return saved!!
        if (usable(APPLE_MUSIC_PACKAGE)) return APPLE_MUSIC_PACKAGE
        // v3.3.2: 有効なアプリの先頭のうち、**対応アプリであるもの** を選ぶ。
        // 以前は先頭が対応外だと `takeIf` で null になり、対応アプリがほかにあるのに
        // Apple Music へ戻っていた。
        return enabled.firstOrNull { supported.contains(it) } ?: APPLE_MUSIC_PACKAGE
    }

    /**
     * v2.0-beta2: 直前にタップしたときの向きと、その楽観的な状態を守る期限。
     *
     * Apple Music は再生/停止の直後に BUFFERING や 古い PAUSED を 100〜400ms
     * だけ返すことがあり、そのままだとアイコンが ▶→⏸→▶→⏸ と暴れる。
     * タップから 0.8 秒間はセッションの揺れを無視して、タップした向きを保つ。
     */
    @Volatile
    private var optimisticPlaying: Boolean = false

    @Volatile
    private var optimisticUntilMs: Long = 0L

    private const val OPTIMISTIC_HOLD_MS = 800L

    /**
     * v2.1-beta2: セッションが消えたときに、曲名・アーティスト・ジャケットは
     * **最後に読めたもの（＝ホームのウィジェットに出ていた曲）を残す**。
     *
     * ここで全部空にすると、同じ瞬間の One UI ウィジェットは「example」
     * なのに、Material 3 側やプレビューだけがサンプル（example / example）に
     * 戻る、という食い違いが起きていた。再生状態だけ false にして、
     * 「同期している」見た目を保つ。
     */
    fun clear(expectedEpoch: Long? = null): Boolean = synchronized(sessionStateLock) {
        if (expectedEpoch != null && sessionEpochCounter.get() != expectedEpoch) {
            return@synchronized false
        }
        hasSession = false
        isPlaying = false
        optimisticUntilMs = 0L
        playbackSpeed = 0f
        true
    }

    /** 完全に空にする（リセット用。通常のセッション終了では使わない）。 */
    fun reset() {
        synchronized(sessionStateLock) {
            resetLocked()
        }
    }

    /**
     * 完全初期化専用。世代更新・メモリ状態の初期化・LastTrack.clear() を同じロックで
     * 実行する。古い callback が先に保存中なら、その完了後に削除し、削除後なら
     * callback 側の expectedEpoch 判定で保存を拒否する。
     */
    fun resetAndClearLastTrack(context: Context): LastTrack.ClearResult =
        synchronized(sessionStateLock) {
            resetLocked()
            LastTrack.clear(context)
        }

    private fun resetLocked() {
        sessionEpochCounter.incrementAndGet()
        hasSession = false
        isPlaying = false
        optimisticUntilMs = 0L
        playbackSpeed = 0f
        artToken++
        // 古い Application への参照も捨てる。
        appContext = null
        packageName = APPLE_MUSIC_PACKAGE
        title = ""
        artist = ""
        album = ""
        durationMs = 0L
        positionMs = 0L
        albumArt = null
        artTrackKey = null
        AlbumThemeSignal.bump()
    }

    /**
     * ユーザーが再生/停止をタップした瞬間に呼ぶ。アイコンはすぐ切り替わり、
     * 本物の STATE_PLAYING が届くまではこの向きを保つ。
     */
    fun markToggled(playing: Boolean) {
        optimisticPlaying = playing
        optimisticUntilMs = SystemClock.elapsedRealtime() + OPTIMISTIC_HOLD_MS
        isPlaying = playing
    }

    /**
     * v3.3.4 (1-6.3): タップ直後の楽観表示（[markToggled]）が有効な間か。
     * 連打時は controller の古い状態ではなく [isPlaying] を基準に反転するために使う。
     */
    fun isOptimisticHold(): Boolean =
        SystemClock.elapsedRealtime() < optimisticUntilMs

    @Suppress("DEPRECATION")
    fun applyMetadata(metadata: MediaMetadata?, expectedEpoch: Long? = null): Boolean =
        synchronized(sessionStateLock) {
        if (expectedEpoch != null && sessionEpochCounter.get() != expectedEpoch) {
            return@synchronized false
        }
        if (metadata == null) {
            // セッションそのものが消えたときは、曲送りではないので即座に空にする。
            artToken++
            title = ""
            artist = ""
            album = ""
            durationMs = 0L
            albumArt = null
            artTrackKey = null
            AlbumThemeSignal.bump()
            return@synchronized true
        }
        title = metadata.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?: ""
        artist = metadata.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: metadata.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
            ?: ""
        album = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM) ?: ""
        durationMs = metadata.getLong(MediaMetadata.METADATA_KEY_DURATION)
        val art = metadata.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: metadata.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: metadata.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        if (art != null) {
            artToken++
            albumArt = art
            // v3.2-bate8: この絵は「いまの曲名・アーティスト名」のもの。
            artTrackKey = trackKey(title, artist)
            // v4.0-beta1.0: アルバムカラー連動のテーマに、ジャケットが変わったことを知らせる。
            AlbumThemeSignal.bump()
        } else if (albumArt != null) {
            // v2.1-beta5: 曲送り直後の「ジャケ写なし」は 1.5 秒だけ前の絵を保つ。
            // v3.2-bate8: 保つのは表示だけで、[artTrackKey] は前の曲のまま
            // （新しい曲の絵として保存しない）。
            // v3.3.4 監査 (P2): グレースタイマーも [sessionStateLock] の中で判定し、
            // 絵とキーの両方を同じロック内でクリアする（曲送りと同時に走ったときの
            // 読み書きの競合と、キーだけ残る食い違いを防ぐ）。
            val token = ++artToken
            artHandler.postDelayed({
                var expired = false
                synchronized(sessionStateLock) {
                    if (token == artToken && albumArt != null) {
                        albumArt = null
                        artTrackKey = null
                        expired = true
                    }
                }
                if (expired) {
                    AlbumThemeSignal.bump()
                    onArtExpired?.invoke()
                }
            }, ART_GRACE_MS)
        }
        // v2.1-beta3.0.4: プロセスが終わってもウィジェットに曲名・ジャケ写が
        // 残るように、最後の曲をディスクにも書いておく。
        // v3.2.1（追加レビュー）: グレース中に残している「前の曲の絵」を、
        // 新しい曲のジャケ写として保存しない（[albumArtFor] はその曲の絵だけを返す）。
        appContext?.let { LastTrack.save(it, title, artist, albumArtFor(title, artist), packageName) }
        // v2.0-beta3: ジャケ写が届いた瞬間に、One UI の各サイズぶんの
        // 「ジャケ写ぼかし」を裏のスレッドで先に作っておく。ウィジェットが
        // 描くころにはキャッシュに当たるので、曲送りの背景が遅れない。
        if (art != null) {
            val sat = appContext?.let { WidgetPrefs.saturationFactor(WidgetPrefs.bgSaturationPercent(it)) }
            WidgetBackground.prewarmAlbumBlur(art, sat ?: 1.56f)
        }
        true
    }

    /**
     * セッションの再生状態を反映する。ただしタップ直後のホールド中は、
     * 「鳴っている側」の状態だけを受け取り、PAUSED / NONE のような揺れは捨てる。
     */
    fun applyPlaybackState(state: PlaybackState?, expectedEpoch: Long? = null): Boolean =
        synchronized(sessionStateLock) {
        if (expectedEpoch != null && sessionEpochCounter.get() != expectedEpoch) {
            return@synchronized false
        }
        val s = state?.state
        // v2.1-beta5: プログレスバー用に、位置・速度・その時刻を覚える。
        if (state != null) {
            val now = SystemClock.elapsedRealtime()
            positionMs = state.position.coerceAtLeast(0L)
            // v3.2-bate2: 基準は「位置を書いた時刻」。不明なときだけ「いま」。
            positionAtElapsed = ProgressSync.positionBase(now, state.lastPositionUpdateTime)
            // v3.1-beta8: 再生中に速度 0 が返ってもバーを止めない（ProgressSync）。
            playbackSpeed = ProgressSync.speedFor(
                ProgressSync.isPlayingState(s),
                state.playbackSpeed
            )
        } else {
            playbackSpeed = 0f
        }
        if (SystemClock.elapsedRealtime() < optimisticUntilMs) {
            if (optimisticPlaying) {
                // ホールド中は「再生側」だけ受け付ける。
                if (s == PlaybackState.STATE_PLAYING) {
                    isPlaying = true
                    optimisticUntilMs = 0L
                } else if (isPlayingState(s)) {
                    isPlaying = true
                }
            }
            // 一時停止を押した直後の古い PLAYING / PAUSED は無視する。
            return@synchronized true
        }
        isPlaying = isPlayingState(s)
        true
    }

    /**
     * 再生中と見なす状態。BUFFERING / CONNECTING も「鳴る方向」なので
     * 再生中として扱う（シークや回線待ちの間にアイコンが戻らないように）。
     */
    fun isPlayingState(state: Int?): Boolean {
        return state == PlaybackState.STATE_PLAYING ||
            state == PlaybackState.STATE_BUFFERING ||
            state == PlaybackState.STATE_CONNECTING
    }

    /**
     * One-shot read straight from the active media session of a supported
     * player. Safe to call from anywhere: returns false when notification access
     * is missing or none of the players has a session (e.g. never opened since
     * boot).
     */
    fun refresh(context: Context): Boolean {
        attach(context)
        // セッション取得中に fullReset が走った場合、取得前の世代の結果を保存しない。
        val expectedEpoch = sessionEpoch()
        val controller = SessionAccess.activeController(context)
        if (controller == null) {
            // v3.3.4 (1-1): セッションが無い（タスクキル・対応アプリOFF・通知アクセス
            // 未許可）ときは、再生中表示・速度を残さない。曲名・ジャケ写は残る。
            // 未許可でも表示は止める方針で統一する（[clear] は世代も確かめる）。
            clear(expectedEpoch)
            return false
        }
        val accepted = runIfSessionEpochCurrent(expectedEpoch) {
            hasSession = true
            packageName = controller.packageName
        }
        if (!accepted) return false
        if (!applyMetadata(controller.metadata, expectedEpoch)) return false
        if (!applyPlaybackState(controller.playbackState, expectedEpoch)) return false
        return true
    }

    /**
     * v2.1-beta2: プレビューの直前に必ず本物のセッションを読み直す。
     * 読めなかったときは、通知リスナーに購読先を選び直させる（通知が来るまで
     * 待たずに、アプリを開いた時点で曲名・ジャケットを取り戻す）。
     */
    fun refreshOrRebind(context: Context): Boolean {
        if (refresh(context)) return true
        // v3.3.4 (1-6.4): startService ではなく requestRebind（NotificationListenerService）
        // でシステムに再接続を頼む（バックグラウンド起動制限を受けない）。
        try {
            MusicNotificationListener.requestRebind(context)
        } catch (e: Exception) {
            // 起こせない端末では、次の通知で自然に追いつく。
        }
        return refresh(context)
    }
}
