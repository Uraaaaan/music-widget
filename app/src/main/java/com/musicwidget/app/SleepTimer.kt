package com.musicwidget.app

import android.content.Context
import android.content.SharedPreferences

/**
 * v4.0-beta1.0: おやすみタイマー（スリープタイマー）。
 *
 * - 「あと◯分」: 期限（エポックミリ秒）を過ぎたら再生を一時停止する。
 * - 「あと◯曲」: 曲が切り替わるたびに残りを1つ減らし、0になったら一時停止する
 *   （いま流れている曲を1曲目として数える）。
 * - 状態は `sleep_timer` の SharedPreferences に最小限だけ保存する
 *   （曲名・アーティスト名は保存しない。曲の同一判定に使うハッシュだけ）。
 * - 再生の一時停止は既存の [MediaActionReceiver] の経路（Apple Music は通知の
 *   Action、ほかのアプリは MediaSession の transportControls）を使う。
 * - タイマーのカウントは [MusicNotificationListener] のティッカー
 *   （1秒）と `onMetadataChanged` から呼ばれる。
 */
object SleepTimer {

    private const val PREFS = "sleep_timer"
    private const val KEY_MODE = "mode"
    private const val KEY_DEADLINE = "deadline_ms"
    private const val KEY_REMAINING = "remaining_tracks"
    private const val KEY_TOTAL = "total_tracks"
    private const val KEY_LAST_TRACK = "last_track_hash"

    const val MODE_OFF = "off"
    const val MODE_MINUTES = "minutes"
    const val MODE_TRACKS = "tracks"

    val MINUTE_CHOICES = listOf(5, 15, 30, 45, 60, 90)
    val TRACK_CHOICES = listOf(1, 2, 3, 5, 10)

    const val MIN_MINUTES = 1
    const val MAX_MINUTES = 24 * 60
    const val MIN_TRACKS = 1
    const val MAX_TRACKS = 100

    /** タイマーの状態（不変の値として扱う）。 */
    data class State(
        val mode: String = MODE_OFF,
        val deadlineMs: Long = 0L,
        val remainingTracks: Int = 0,
        val totalTracks: Int = 0
    ) {
        val active: Boolean get() = mode == MODE_MINUTES || mode == MODE_TRACKS
    }

    /** 曲が切り替わったときの結果。 */
    data class TrackStep(val state: State, val pause: Boolean)

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---------------------------------------------------------- 純粋な計算 --//

    fun clampMinutes(minutes: Int): Int = minutes.coerceIn(MIN_MINUTES, MAX_MINUTES)

    fun clampTracks(tracks: Int): Int = tracks.coerceIn(MIN_TRACKS, MAX_TRACKS)

    /** いまから [minutes] 分後の期限。 */
    fun deadlineFor(nowMs: Long, minutes: Int): Long =
        nowMs + clampMinutes(minutes) * 60_000L

    /** 「あと◯分」モードの残り（ミリ秒）。それ以外は 0。 */
    fun remainingMs(state: State, nowMs: Long): Long =
        if (state.mode == MODE_MINUTES) (state.deadlineMs - nowMs).coerceAtLeast(0L) else 0L

    /** 期限に達したか（「あと◯分」モードのみ true）。 */
    fun expired(state: State, nowMs: Long): Boolean =
        state.mode == MODE_MINUTES && state.deadlineMs > 0L && nowMs >= state.deadlineMs

    /** 「12:34」形式の残り時間（切り上げ）。 */
    fun formatRemaining(ms: Long): String {
        val totalSec = ((ms.coerceAtLeast(0L) + 999L) / 1000L).coerceAtLeast(0L)
        val minutes = totalSec / 60L
        val seconds = totalSec % 60L
        return if (minutes >= 60L) {
            String.format(java.util.Locale.JAPAN, "%d:%02d:%02d", minutes / 60L, minutes % 60L, seconds)
        } else {
            String.format(java.util.Locale.JAPAN, "%d:%02d", minutes, seconds)
        }
    }

    /**
     * 曲の切り替わりを数える純粋関数。
     *
     * - [lastKey] が空（タイマー開始時にまだ曲が分からなかった）なら、最初に届いた
     *   曲を数えずに記憶するだけにする。
     * - 同じ曲の再通知（[newKey] == [lastKey]）では減らさない。
     * - 残りが 0 になったら [TrackStep.pause] が true（状態は OFF になる）。
     */
    fun onTrackKey(state: State, lastKey: String, newKey: String): TrackStep {
        if (state.mode != MODE_TRACKS) return TrackStep(state, pause = false)
        if (newKey.isBlank() || newKey == lastKey) return TrackStep(state, pause = false)
        if (lastKey.isBlank()) return TrackStep(state, pause = false)
        val remaining = state.remainingTracks - 1
        return if (remaining <= 0) {
            TrackStep(State(), pause = true)
        } else {
            TrackStep(state.copy(remainingTracks = remaining), pause = false)
        }
    }

    /** 再生中の曲のハッシュ（曲名などは保存しない）。 */
    internal fun currentTrackHash(): String {
        val title = NowPlaying.title
        val artist = NowPlaying.artist
        if (title.isBlank()) return ""
        return NowPlaying.trackKey(title, artist)
    }

    // ------------------------------------------------------------ 読み書き --//

    fun state(context: Context): State {
        val p = prefs(context)
        val mode = p.getString(KEY_MODE, MODE_OFF) ?: MODE_OFF
        return when (mode) {
            MODE_MINUTES -> State(
                mode = MODE_MINUTES,
                deadlineMs = p.getLong(KEY_DEADLINE, 0L)
            ).let { if (it.deadlineMs <= 0L) State() else it }

            MODE_TRACKS -> {
                val remaining = p.getInt(KEY_REMAINING, 0)
                val total = p.getInt(KEY_TOTAL, 0)
                if (remaining <= 0) State()
                else State(mode = MODE_TRACKS, remainingTracks = remaining, totalTracks = total)
            }

            else -> State()
        }
    }

    fun isActive(context: Context): Boolean = state(context).active

    fun startMinutes(context: Context, minutes: Int, nowMs: Long = System.currentTimeMillis()) {
        prefs(context).edit()
            .putString(KEY_MODE, MODE_MINUTES)
            .putLong(KEY_DEADLINE, deadlineFor(nowMs, minutes))
            .putInt(KEY_REMAINING, 0)
            .putInt(KEY_TOTAL, 0)
            .putString(KEY_LAST_TRACK, "")
            .apply()
    }

    fun startTracks(context: Context, tracks: Int) {
        val count = clampTracks(tracks)
        prefs(context).edit()
            .putString(KEY_MODE, MODE_TRACKS)
            .putLong(KEY_DEADLINE, 0L)
            .putInt(KEY_REMAINING, count)
            .putInt(KEY_TOTAL, count)
            .putString(KEY_LAST_TRACK, currentTrackHash())
            .apply()
    }

    fun cancel(context: Context) {
        prefs(context).edit().clear().apply()
    }

    // -------------------------------------------------------------- 実行 --//

    /** 一時停止の実行。テストでは差し替えられる。 */
    internal var pauseAction: (Context) -> Unit = { ctx ->
        try {
            MediaActionReceiver.pauseForSleepTimer(ctx)
        } catch (t: Throwable) {
            // 一時停止を頼めなくてもタイマー自体は終了させる。
        }
    }

    /**
     * 1秒ティックから呼ぶ。期限に達していたらタイマーを消して一時停止する。
     * 一時停止を実行したら true。
     */
    fun onTick(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        playing: Boolean = NowPlaying.isPlaying
    ): Boolean {
        val current = state(context)
        if (current.mode != MODE_MINUTES) return false
        if (!expired(current, nowMs)) return false
        cancel(context)
        if (playing) pauseAction(context)
        return playing
    }

    /**
     * 曲が切り替わったとき（MediaSession の metadata 更新）に呼ぶ。
     * 残りが 0 になったらタイマーを消して一時停止する。
     */
    fun onTrackChanged(context: Context, newKey: String = currentTrackHash()): Boolean {
        val p = prefs(context)
        val current = state(context)
        if (current.mode != MODE_TRACKS) return false
        if (newKey.isBlank()) return false
        val last = p.getString(KEY_LAST_TRACK, "") ?: ""
        if (last.isBlank()) {
            // まだ曲が分からなかった間に始めた場合: 最初の1曲は数えない。
            p.edit().putString(KEY_LAST_TRACK, newKey).apply()
            return false
        }
        val step = onTrackKey(current, last, newKey)
        if (newKey != last) {
            p.edit().putString(KEY_LAST_TRACK, newKey).apply()
        }
        if (step.pause) {
            cancel(context)
            pauseAction(context)
            return true
        }
        if (step.state.remainingTracks != current.remainingTracks) {
            p.edit().putInt(KEY_REMAINING, step.state.remainingTracks).apply()
        }
        return false
    }

    /** 表示用の残り時間テキスト（期限切れは 0:00）。 */
    fun remainingText(context: Context, nowMs: Long = System.currentTimeMillis()): String =
        formatRemaining(remainingMs(state(context), nowMs))
}
