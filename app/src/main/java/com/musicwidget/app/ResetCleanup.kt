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
 */
object ResetCleanup {

    private const val PREFS = "reset_status"
    private const val KEY_PENDING = "pending_items"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 消せなかった項目（[LastTrack.ClearResult.ITEMS] の順。無ければ空）。 */
    fun pending(context: Context): List<String> = try {
        val stored = prefs(context).getStringSet(KEY_PENDING, null)
        if (stored == null) {
            emptyList()
        } else {
            LastTrack.ClearResult.ITEMS.filter { stored.contains(it) }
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
        val safe = LastTrack.ClearResult.ITEMS.filter { items.contains(it) }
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
        else -> null
    }
}
