package com.musicwidget.app

import android.content.ComponentName
import android.content.Context
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.provider.Settings

/** Small helpers around the media-session manager and notification access. */
object SessionAccess {

    /**
     * The session the widget should read and control.
     *
     * Apple Music, Spotify, Amazon Music and LINE MUSIC all expose a
     * MediaSession. When several are around (e.g. Amazon Music still holding a
     * paused session while Apple Music plays) the choice is:
     *
     *  1. anything actually playing (or buffering),
     *  2. the app the user last drove from the widget ([WidgetPrefs.lastMusicPackage],
     *     Apple Music by default) — v2.0-beta3. Before this, a stopped Apple Music
     *     could lose to a dormant Amazon Music session and the widget would open
     *     and control the wrong app,
     *  3. the app the user last drove from the widget,
     *  4. the first supported session.
     *
     * Only apps the user switched on in 設定・更新 → 対応アプリ take part.
     */
    fun activeController(context: Context): MediaController? {
        val sessions = activeSessions(context) ?: return null
        val enabled = WidgetPrefs.enabledPlayers(context)
        // v3.3-beta3: 外部設定で追加したアプリも選択対象にする。並びは
        // [NowPlaying.supportedPackages] の順（標準の 10 アプリが先）なので、
        // 既存アプリの優先順位は変わらない。
        val supported = NowPlaying.supportedPackages(context)
            .filter { enabled.contains(it) }
            .flatMap { pkg -> sessions.filter { it.packageName == pkg } }
        if (supported.isEmpty()) return null

        val last = WidgetPrefs.lastMusicPackage(context)
        // v2.0-beta3: 「とりあえず先頭」は無し。最後に使ったアプリのセッションも
        // 無ければ null を返し、呼び出し側は「最後に使ったアプリを起こす」だけにする。
        //
        // v3.3.4 (1-6.2): 優先順位を3段にした。
        //  1. STATE_PLAYING（実際に鳴っている）
        //  2. STATE_BUFFERING / STATE_CONNECTING（鳴る方向）
        //  3. 最後に使ったアプリ（[WidgetPrefs.lastMusicPackage]）
        return pickSession(supported, last)
    }

    /**
     * v3.3.4 (1-6.2): セッション選択の優先順位（MediaController 用）。
     */
    internal fun pickSession(
        candidates: List<MediaController>,
        last: String?
    ): MediaController? = pickByPriority(
        items = candidates,
        packageOf = { it.packageName },
        stateOf = { it.playbackState?.state },
        last = last
    )

    /**
     * v3.3.4 (1-6.2): セッション選択の優先順位（テストできる純粋関数）。
     *
     * 1. STATE_PLAYING
     * 2. STATE_BUFFERING / STATE_CONNECTING
     * 3. 最後に使ったアプリ（固定順ではなく [last]）
     * 4. それでも決まらないときは先頭の対応セッション（v3.3.5: 最後の砦。
     *    再生中でも最後に使ったアプリでもない一時停止セッションだけが残っている
     *    ときに null を返して別アプリを起動してしまうのを防ぐ）。
     *
     * 候補が空なら null。
     */
    internal fun <T> pickByPriority(
        items: List<T>,
        packageOf: (T) -> String,
        stateOf: (T) -> Int?,
        last: String?
    ): T? {
        if (items.isEmpty()) return null
        items.firstOrNull { stateOf(it) == PlaybackState.STATE_PLAYING }?.let { return it }
        items.firstOrNull {
            val s = stateOf(it)
            s == PlaybackState.STATE_BUFFERING || s == PlaybackState.STATE_CONNECTING
        }?.let { return it }
        if (last != null) {
            items.firstOrNull { packageOf(it) == last }?.let { return it }
        }
        return items.firstOrNull()
    }

    /**
     * v3.3-beta4: 指定したパッケージのセッション（再生中でなくてもよい）。
     *
     * ウィジェットのタップ（[PlayerLaunch]）で「その曲のアプリ」の画面を開くとき
     * と、プロセス再起動後の復元で使う。セッションが無ければ null。
     */
    fun controllerFor(context: Context, packageName: String?): MediaController? {
        if (packageName == null) return null
        return activeSessions(context)?.firstOrNull { it.packageName == packageName }
    }

    /**
     * v3.3-beta4: いま実際に鳴っているセッションのパッケージ。
     *
     * 復元の優先順位①（現在有効な再生中 MediaSession）に使う。通知へのアクセスが
     * 無い・鳴っているものが無いときは null。
     *
     * v3.3.2: **対応アプリ（[NowPlaying.supportedPackages]）かつ有効なアプリ** の
     * セッションだけを見る。以前は未対応・OFF にしたアプリが鳴っていると、その
     * パッケージを返してしまい、復元先の候補としてはじかれて次の候補（＝別の
     * アプリ）に落ちていた（`playingPackage` が返した値をそのまま使えなかった）。
     */
    fun playingPackage(context: Context): String? {
        val sessions = activeSessions(context) ?: return null
        val enabled = WidgetPrefs.enabledPlayers(context)
        val usable = NowPlaying.supportedPackages(context).filter { enabled.contains(it) }
        if (usable.isEmpty()) return null
        // v3.3.4 (1-6.2): activeController と同じ選択関数を使う。
        val candidates = sessions.filter { usable.contains(it.packageName) }
        val picked = pickSession(candidates, WidgetPrefs.lastMusicPackage(context))
        // 「再生中」の意味は従来どおり（PLAYING / BUFFERING / CONNECTING）。
        return picked?.takeIf { NowPlaying.isPlayingState(it.playbackState?.state) }?.packageName
    }

    private fun activeSessions(context: Context): List<MediaController>? {
        val manager = try {
            context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
        } catch (e: Exception) {
            null
        } ?: return null

        return try {
            val listener = ComponentName(context, MusicNotificationListener::class.java)
            manager.getActiveSessions(listener)
        } catch (e: SecurityException) {
            // Notification access not granted.
            null
        } catch (e: Exception) {
            null
        }
    }

    fun hasNotificationAccess(context: Context): Boolean {
        val flat = try {
            Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
        } catch (e: Exception) {
            null
        } ?: return false

        val target = ComponentName(context, MusicNotificationListener::class.java)
        return flat.split(":")
            .mapNotNull { ComponentName.unflattenFromString(it) }
            .any { it.packageName == target.packageName && it.className == target.className }
    }
}
