package com.musicwidget.app

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * v3.2.2: at Music の端末引き継ぎ（バックアップ JSON）。
 *
 * 送るのは **at Music の再生履歴だけ**（`music_now` の `months` と
 * `last_active_month`）。ウィジェットの設定・アプリテーマ・歌詞・最後に
 * 再生した曲・クラッシュ診断情報などは含めない。
 *
 * 暗号化の前に、ここで JSON 全体を作り、復号後はここで全体を検証する。
 * 検証が終わるまで現在の履歴には触らない（[MusicNowRepository.importForTransfer]）。
 *
 * JSON の形（v1）:
 * ```
 * {
 *   "appId": "com.musicwidget.app",
 *   "schemaVersion": 1,
 *   "exportedAt": 1797070000000,
 *   "sourceVersion": "3.2.2",
 *   "history": {
 *     "monthsJson": "{\"v\":1,\"months\":{}}",
 *     "lastActiveMonth": "2026-12"
 *   }
 * }
 * ```
 *
 * `monthsJson` は `music_now` に保存している JSON をそのまま入れる（構造を
 * 作り直さない）。これで曲別・アーティスト別・日別・持ち越し（pending /
 * carryMs）の値が、移行で変わらない。
 */
object AtMusicBackup {

    /** バックアップの持ち主。ほかのアプリの JSON を読み込まない。 */
    const val APP_ID = "com.musicwidget.app"

    /** 対応しているバックアップ形式。 */
    const val SCHEMA_VERSION = 1

    /** 専用 MIME タイプ（ワイルドカードの MIME は使わない）。 */
    const val MIME = "application/vnd.com.musicwidget.atmusic-backup"

    /** 受信側で受け付ける互換 MIME（共有元が専用 MIME を保てない場合）。 */
    const val FALLBACK_MIME = "application/octet-stream"

    /** 拡張子（ドットなし）。 */
    const val EXTENSION = "atmusicbackup"

    /** 暗号化ファイル全体の上限（20MiB）。 */
    const val MAX_BYTES = 20 * 1024 * 1024

    /** 平文 JSON の上限（暗号化前。20MiB に収まる範囲で余裕を持たせる）。 */
    internal const val MAX_JSON_CHARS = 16 * 1024 * 1024

    /** パスワードの長さ（文字）。前後の空白の削除・正規化はしない。 */
    const val MIN_PASSWORD_CHARS = 12
    const val MAX_PASSWORD_CHARS = 128

    // ------------------------------------------------------------- 検証の上限 --

    internal const val MAX_MONTHS = 240
    internal const val MAX_SONGS_PER_MONTH = 2_000
    internal const val MAX_ARTISTS_PER_MONTH = 1_000
    internal const val MAX_DAYS_PER_MONTH = 62
    internal const val MAX_TOTAL_SONGS = 20_000
    internal const val MAX_NAME_CHARS = 300
    internal const val MAX_SECONDS = 10_000_000_000L
    internal const val MAX_PLAYS = 100_000_000

    private val MONTH_RE = Regex("\\d{4}-(0[1-9]|1[0-2])")
    private val DAY_RE = Regex("\\d{4}-\\d{2}-\\d{2}")

    /** 検証済みのバックアップ（復号後の平文から取り出したもの）。 */
    data class Payload(
        val monthsJson: String,
        val lastActiveMonth: String?,
        val sourceVersion: String,
        val exportedAt: Long
    )

    /** 壊れたファイル・未対応の形式。利用者向けの詳細は出さない（ログにも出さない）。 */
    class InvalidBackupException(message: String) : Exception(message)

    /** 12〜128文字か。前後の空白も1文字として数える（トリムしない）。 */
    fun isValidPassword(password: String): Boolean =
        password.length in MIN_PASSWORD_CHARS..MAX_PASSWORD_CHARS

    /** バックアップのファイル名（`at-music-backup-YYYYMMDD.atmusicbackup`）。 */
    fun backupFileName(nowMs: Long = System.currentTimeMillis()): String {
        val day = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(nowMs))
        return "at-music-backup-$day.$EXTENSION"
    }

    /**
     * 暗号化する前の JSON を作る。
     *
     * @param monthsJson `music_now` の `months`（`MusicNowRepository.exportForTransfer`）
     * @param lastActiveMonth 最後に集計した月（null 可）
     */
    fun buildJson(
        monthsJson: String,
        lastActiveMonth: String?,
        exportedAt: Long = System.currentTimeMillis(),
        sourceVersion: String = BuildConfig.VERSION_NAME
    ): String {
        val history = JSONObject()
            .put("monthsJson", monthsJson)
        if (lastActiveMonth == null) {
            history.put("lastActiveMonth", JSONObject.NULL)
        } else {
            history.put("lastActiveMonth", lastActiveMonth)
        }
        return JSONObject()
            .put("appId", APP_ID)
            .put("schemaVersion", SCHEMA_VERSION)
            .put("exportedAt", exportedAt)
            .put("sourceVersion", sourceVersion)
            .put("history", history)
            .toString()
    }

    /**
     * 復号後の JSON を最後まで検証して、履歴を取り出す。
     *
     * どこか1つでも不正なら [InvalidBackupException] を投げる（部分的に
     * 読み込んで成功扱いにしない）。
     */
    fun parse(json: String): Payload {
        if (json.isEmpty() || json.length > MAX_JSON_CHARS) {
            throw InvalidBackupException("size")
        }
        val root = try {
            JSONObject(json)
        } catch (t: Throwable) {
            throw InvalidBackupException("json")
        }
        val appId = root.opt("appId")
        if (appId !is String || appId != APP_ID) throw InvalidBackupException("appId")
        val schema = integer(root.opt("schemaVersion"), 0L, Long.MAX_VALUE)
        if (schema != SCHEMA_VERSION.toLong()) throw InvalidBackupException("schema")
        val exportedAt = number(root.opt("exportedAt"), 0L, Long.MAX_VALUE)
        val source = root.opt("sourceVersion")
        if (source !is String || source.length > 64) throw InvalidBackupException("source")
        val history = root.opt("history") as? JSONObject
            ?: throw InvalidBackupException("history")
        val monthsJson = history.opt("monthsJson") as? String
            ?: throw InvalidBackupException("monthsJson")
        if (monthsJson.length > MAX_JSON_CHARS) throw InvalidBackupException("monthsSize")
        val lastRaw = history.opt("lastActiveMonth")
        val lastActiveMonth = when (lastRaw) {
            null, JSONObject.NULL -> null
            is String -> {
                if (!MONTH_RE.matches(lastRaw)) throw InvalidBackupException("lastActiveMonth")
                lastRaw
            }
            else -> throw InvalidBackupException("lastActiveMonth")
        }
        validateMonthsJson(monthsJson)
        return Payload(monthsJson, lastActiveMonth, source, exportedAt)
    }

    /**
     * `monthsJson`（`music_now` の保存形式）を検証する。
     *
     * 月キー（YYYY-MM / 01〜12）、数値の負数・非整数・異常値、曲名・
     * アーティスト名の長さ、件数、日別キー（YYYY-MM-DD）を見る。
     */
    fun validateMonthsJson(monthsJson: String) {
        if (monthsJson.length > MAX_JSON_CHARS) throw InvalidBackupException("monthsSize")
        val root = try {
            JSONObject(monthsJson)
        } catch (t: Throwable) {
            throw InvalidBackupException("monthsJson")
        }
        // 既存の保存形式は "v": 1。無い旧データも読めるが、あれば 1 のみ。
        root.opt("v")?.let {
            if (integer(it, 0L, Long.MAX_VALUE) != 1L) throw InvalidBackupException("monthsVersion")
        }
        val months = root.opt("months") as? JSONObject
            ?: throw InvalidBackupException("months")
        if (months.length() > MAX_MONTHS) throw InvalidBackupException("monthCount")
        var totalSongs = 0
        val keys = months.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (!MONTH_RE.matches(key)) throw InvalidBackupException("monthKey")
            val month = months.opt(key) as? JSONObject
                ?: throw InvalidBackupException("month")
            number(month.opt("seconds"), 0L, MAX_SECONDS)
            number(month.opt("plays"), 0L, MAX_PLAYS.toLong())
            number(month.opt("last"), 0L, Long.MAX_VALUE)

            val songs = month.opt("songs")
            if (songs != null && songs !is JSONArray) throw InvalidBackupException("songs")
            val songArray = songs as? JSONArray ?: JSONArray()
            if (songArray.length() > MAX_SONGS_PER_MONTH) throw InvalidBackupException("songCount")
            totalSongs += songArray.length()
            if (totalSongs > MAX_TOTAL_SONGS) throw InvalidBackupException("songCount")
            for (i in 0 until songArray.length()) {
                val song = songArray.opt(i) as? JSONObject
                    ?: throw InvalidBackupException("song")
                text(song.opt("title"), MAX_NAME_CHARS, allowBlank = false)
                text(song.opt("artist"), MAX_NAME_CHARS, allowBlank = false)
                number(song.opt("plays"), 0L, MAX_PLAYS.toLong())
                number(song.opt("seconds"), 0L, MAX_SECONDS)
                number(song.opt("pending"), 0L, MAX_SECONDS)
                number(song.opt("carryMs"), 0L, 999L)
            }

            val artists = month.opt("artists")
            if (artists != null && artists !is JSONArray) throw InvalidBackupException("artists")
            val artistArray = artists as? JSONArray ?: JSONArray()
            if (artistArray.length() > MAX_ARTISTS_PER_MONTH) {
                throw InvalidBackupException("artistCount")
            }
            for (i in 0 until artistArray.length()) {
                val artist = artistArray.opt(i) as? JSONObject
                    ?: throw InvalidBackupException("artist")
                text(artist.opt("name"), MAX_NAME_CHARS, allowBlank = false)
                number(artist.opt("plays"), 0L, MAX_PLAYS.toLong())
                number(artist.opt("seconds"), 0L, MAX_SECONDS)
            }

            val days = month.opt("days")
            if (days != null && days !is JSONObject) throw InvalidBackupException("days")
            val dayObject = days as? JSONObject ?: JSONObject()
            if (dayObject.length() > MAX_DAYS_PER_MONTH) throw InvalidBackupException("dayCount")
            val dayKeys = dayObject.keys()
            while (dayKeys.hasNext()) {
                val day = dayKeys.next()
                if (!DAY_RE.matches(day)) throw InvalidBackupException("dayKey")
                number(dayObject.opt(day), 0L, MAX_SECONDS)
            }
        }
    }

    // --------------------------------------------------------------- helpers --

    /** JSON の数値が、整数で [min]..[max] に入っているか。 */
    private fun number(value: Any?, min: Long, max: Long): Long {
        if (value !is Number) throw InvalidBackupException("number")
        val d = value.toDouble()
        if (!d.isFinite() || d < min.toDouble() || d > max.toDouble()) {
            throw InvalidBackupException("number")
        }
        val l = d.toLong()
        if (l.toDouble() != d) throw InvalidBackupException("number")
        return l
    }

    private fun integer(value: Any?, min: Long, max: Long): Long = number(value, min, max)

    /** 文字列の長さ。空文字・長すぎる文字列・文字列でない値は不正。 */
    private fun text(value: Any?, maxChars: Int, allowBlank: Boolean): String {
        if (value !is String) throw InvalidBackupException("text")
        if (!allowBlank && value.isBlank()) throw InvalidBackupException("text")
        if (value.length > maxChars) throw InvalidBackupException("text")
        return value
    }
}
