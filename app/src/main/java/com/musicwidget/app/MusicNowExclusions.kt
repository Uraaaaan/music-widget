package com.musicwidget.app

import android.content.Context
import android.content.SharedPreferences
import java.util.Locale

/**
 * v3.3.2: at Music の「特定の曲を集計から除外」するための、除外リスト。
 *
 * 集計データ（`music_now`）そのものは消さず、**読み出すときに外す**方式にした。
 *
 *  - 誤操作しても [restore] で元に戻せる（履歴・秒数は保存されたまま）。
 *  - 除外しても保存データは変わらないので、別の端末へ引き継いだ履歴も壊れない。
 *  - 自動バックアップ（`music_now.xml` だけが対象）とも独立。除外リストは
 *    端末内の別の保存領域（`music_now_excluded`）に置き、バックアップ対象外。
 *  - 完全初期化では [clear] で消す（初期状態に戻る）。
 *
 * 曲の同一性は [MusicNowRepository.songKey]（曲名＋アーティスト名、小文字化）で
 * 見る。保存するのは ID と表示用の曲名・アーティスト名だけで、再生履歴の
 * 内容（日時など）は持たない。
 */
object MusicNowExclusions {

    private const val PREFS = "music_now_excluded"
    private const val KEY_ENTRIES = "entries"

    /** 曲名・アーティスト名と ID の区切り（曲名に現れない制御文字）。 */
    private const val SEP = "\u0002"

    /** 覚えておく上限（誤操作で増え続けないように）。 */
    internal const val MAX_ENTRIES = 200

    /** 除外した1曲（[key] は [MusicNowRepository.songKey]）。 */
    data class Entry(val key: String, val title: String, val artist: String)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * v3.3.5: 読み書きの排他。exclude / restore / restoreAll / clear は
     * 読み出し→変更→書き込みの間に別スレッドが入ると変更を失うため、まとめて同期する。
     */
    private val lock = Any()

    /**
     * v3.3.3: **テスト専用**。Editor を包んで `commit()` の失敗を再現する。
     *
     * [MusicNowRepository.editorDecorator] と同じく、実機では作れない
     * SharedPreferences の保存・削除失敗をテストから確かめるための差し替え口。
     * リリースの動作では null のまま（包まない）。
     */
    @Volatile
    internal var editorDecorator: ((SharedPreferences.Editor) -> SharedPreferences.Editor)? = null

    /** テスト用の包み（null なら何もしない）。編集を組み立てたあと commit の直前に通す。 */
    private fun decorate(editor: SharedPreferences.Editor): SharedPreferences.Editor =
        editorDecorator?.invoke(editor) ?: editor

    /** 除外した曲（曲名順）。壊れた記録は読み飛ばす。 */
    fun entries(context: Context): List<Entry> = try {
        prefs(context).getStringSet(KEY_ENTRIES, null)
            ?.mapNotNull { decode(it) }
            ?.sortedWith(compareBy({ it.title.lowercase(Locale.ROOT) }, { it.artist }))
            ?: emptyList()
    } catch (t: Throwable) {
        emptyList()
    }

    /** 集計から外す曲の ID（[MusicNowRepository.songKey] の集合）。 */
    fun keys(context: Context): Set<String> = entries(context).mapTo(HashSet()) { it.key }

    fun isExcluded(context: Context, title: String, artist: String): Boolean =
        keys(context).contains(MusicNowRepository.songKey(title, artist))

    /**
     * 集計から除外する。すでに入っていれば何もしない（false）。
     *
     * 同じ曲を二重に持たないよう、ID で確かめてから足す。
     */
    fun exclude(context: Context, title: String, artist: String): Boolean = synchronized(lock) {
        val key = MusicNowRepository.songKey(title, artist)
        if (key.isBlank() || title.isBlank()) return false
        val current = entries(context)
        if (current.any { it.key == key }) return false
        if (current.size >= MAX_ENTRIES) return false
        val next = current + Entry(key, clean(title), clean(artist))
        return write(context, next)
    }

    /** 除外を取り消す（元の履歴・秒数がそのまま戻る）。入っていなければ false。 */
    fun restore(context: Context, key: String): Boolean = synchronized(lock) {
        val current = entries(context)
        val next = current.filterNot { it.key == key }
        if (next.size == current.size) return false
        return write(context, next)
    }

    /** すべての除外を取り消す。 */
    fun restoreAll(context: Context): Boolean = synchronized(lock) {
        if (entries(context).isEmpty()) return false
        return write(context, emptyList())
    }

    /** 完全初期化用。保存領域ごと消す（消せたかを返す）。 */
    fun clear(context: Context): Boolean = synchronized(lock) {
        try {
            decorate(prefs(context).edit().clear()).commit()
        } catch (t: Throwable) {
            false
        }
    }

    /** テスト用: 初期状態に戻す。 */
    internal fun resetForTest(context: Context) {
        try {
            prefs(context).edit().clear().commit()
        } catch (t: Throwable) {
            // 何もしない。
        }
    }

    private fun write(context: Context, entries: List<Entry>): Boolean = try {
        val set = entries.map { encode(it) }.toSet()
        decorate(prefs(context).edit().putStringSet(KEY_ENTRIES, set)).commit()
    } catch (t: Throwable) {
        false
    }

    private fun encode(entry: Entry): String =
        entry.key.replace(SEP, "") + SEP + clean(entry.title) + SEP + clean(entry.artist)

    /**
     * 区切り文字・制御文字が混ざらないようにする。
     *
     * v3.3.3: 曲名・アーティスト名に `\u0002`（区切り）や `\u0001` などの
     * 制御文字が含まれていても、保存形式が壊れないようにまとめて空白へ置き換える。
     * 通常の文字だけのデータは以前と1文字も変わらない（既存データと互換）。
     * ただし ID（key）の `\u0001` は [MusicNowRepository.songKey] の区切りなので
     * ここでは触らない。
     */
    private fun clean(value: String): String {
        if (value.none { it.code < 0x20 || it.code == 0x7F }) return value.trim()
        return buildString(value.length) {
            for (ch in value) {
                if (ch.code < 0x20 || ch.code == 0x7F) append(' ') else append(ch)
            }
        }.trim()
    }

    private fun decode(raw: String): Entry? {
        val parts = raw.split(SEP)
        if (parts.size < 3) return null
        val key = parts[0]
        if (key.isBlank()) return null
        return Entry(key, parts[1].ifBlank { key.substringBefore("\u0001") }, parts[2])
    }
}
