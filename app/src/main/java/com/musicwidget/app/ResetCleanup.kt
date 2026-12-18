package com.musicwidget.app

import android.content.Context

/**
 * v3.3-beta6（指示書 1-3）: 完全初期化で「消せなかったもの」を覚えておく。
 *
 * `AppState.fullReset()` は最後に `activity.recreate()` で画面を作り直すので、
 * 画面の状態（[AppState]）は新しいものになる。失敗した項目を別の
 * SharedPreferences に残しておかないと、作り直したあとの画面で「失敗した」
 * ことを伝えられず、再試行の入口も消えてしまう。
 *
 * ここに置くのは **項目の ID だけ**（曲名・画像などの内容は置かない）。
 * 削除に成功したら、この記録も消す。
 *
 * v3.3（指示書 4-5）: 管理する項目を、最後に再生した曲（[LastTrack]）だけでなく、
 * 外部設定（[RemoteConfigManager]）・at Music の再生履歴（[MusicNowRepository]）・
 * 共有画像のキャッシュ（[ShareCard]）・クラッシュの診断情報（[CrashStore]）へ
 * 広げた。失敗した項目だけを記録し、再試行ではその項目だけをもう一度消す。
 */
object ResetCleanup {

    private const val PREFS = "reset_status"
    private const val KEY_PENDING = "pending_items"

    /** 外部設定の保存ファイル（`files/remote_config/`）。 */
    const val REMOTE_CONFIG = "remote_config"

    /** at Music の再生履歴（`music_now`）。 */
    const val MUSIC_NOW = "music_now"

    /** at Music の「集計から除外した曲」のリスト（`music_now_excluded`）。v3.3.3 */
    const val MUSIC_NOW_EXCLUDED = "music_now_excluded"

    /** 共有画像のキャッシュ（`cacheDir/…/share`）。 */
    const val SHARE_CARD = "share_card"

    /** クラッシュの診断情報（`last-crash.txt`）。 */
    const val CRASH = "crash"

    /**
     * 記録できる項目（この順で画面に出す）。
     *
     * 最初の3つは [LastTrack.ClearResult.ITEMS] と同じ ID（曲名などの設定・
     * ジャケット画像・一時ファイル）。
     */
    val ITEMS: List<String> = LastTrack.ClearResult.ITEMS +
        listOf(REMOTE_CONFIG, MUSIC_NOW, MUSIC_NOW_EXCLUDED, SHARE_CARD, CRASH)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 消せなかった項目（[ITEMS] の順。無ければ空）。 */
    fun pending(context: Context): List<String> = try {
        val stored = prefs(context).getStringSet(KEY_PENDING, null)
        if (stored == null) {
            emptyList()
        } else {
            ITEMS.filter { stored.contains(it) }
        }
    } catch (t: Throwable) {
        emptyList()
    }

    /**
     * 消せなかった項目を記録する（空なら記録を消す）。
     *
     * 未知の ID は捨てる（古い版が書いた値・壊れた値で画面が崩れないように）。
     */
    fun record(context: Context, items: List<String>) {
        val safe = ITEMS.filter { items.contains(it) }
        try {
            if (safe.isEmpty()) {
                prefs(context).edit().remove(KEY_PENDING).apply()
            } else {
                prefs(context).edit().putStringSet(KEY_PENDING, safe.toSet()).apply()
            }
        } catch (t: Throwable) {
            // 記録できなくても、削除そのものは終わっている。
        }
    }

    fun clear(context: Context) = record(context, emptyList())

    /**
     * 項目の ID を、画面に出す文言（string リソース）へ。
     *
     * 未知の ID は出さない（空の「・」だけの行を作らない）。
     */
    fun labelRes(item: String): Int? = when (item) {
        LastTrack.ClearResult.SETTINGS -> R.string.reset_item_settings
        LastTrack.ClearResult.ART -> R.string.reset_item_art
        LastTrack.ClearResult.TEMP -> R.string.reset_item_temp
        REMOTE_CONFIG -> R.string.reset_item_remote_config
        MUSIC_NOW -> R.string.reset_item_music_now
        MUSIC_NOW_EXCLUDED -> R.string.reset_item_music_now_excluded
        SHARE_CARD -> R.string.reset_item_share_card
        CRASH -> R.string.reset_item_crash
        else -> null
    }
}
