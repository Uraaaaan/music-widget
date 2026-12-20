package com.musicwidget.app

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * v3.2-bate6: 「Music Now」— 今月の再生を自動で集計する保存庫。
 *
 *  - 再生中の曲を1秒ごとに見て、曲ごとの再生時間・再生回数、アーティストごとの
 *    集計を [SharedPreferences] の JSON に残す。
 *  - 同じ曲で累計 30 秒以上（曲の長さが分かるときはその 50% 以上）聴いたら
 *    **1回** として数える。一時停止→再開・シーク・連打では二重に数えない。
 *  - 月（`YYYY-MM`）が変わったら、新しい月の集計を 0 から始める。
 *    **過去の月のデータは消さない**（年末の振り返り・年間まとめに使う）。
 *  - JSON が壊れていてもクラッシュしない（空の集計として読み直す）。
 *
 * すべての読み書きは [lock] で直列化する（再生コールバックと画面の読み取りが
 * 別スレッドから同時に来るため）。
 */
object MusicNowRepository {

    private const val PREFS = "music_now"
    private const val KEY_MONTHS = "months"
    private const val KEY_LAST_ACTIVE_MONTH = "last_active_month"
    private const val FORMAT_VERSION = 1

    private const val TAG = "MusicNow"

    /**
     * v3.2-bate8 / v3.3.6: 1再生として数えるまでの再生時間の既定値（秒）。
     *
     * v3.3.6 からは「曲の長さの [PLAY_THRESHOLD_PERCENT]%」で判定し、この定数は
     * **曲の長さが取得できない・0以下のときのフォールバック（1分）** になった。
     */
    const val PLAY_THRESHOLD_SECONDS = 60L

    /** v3.3.6: 1再生として数えるまでの再生時間（曲の長さの何%か）。 */
    internal const val PLAY_THRESHOLD_PERCENT = 60L

    /** v3.2-bate8: 日ごとの秒数をどれだけ残すか（直近7日を見るので余裕を持たせる）。 */
    internal const val DAY_HISTORY_LIMIT = 40

    /** まとめて保存する間隔（ミリ秒）。毎秒ディスクに書かない。 */
    internal const val SAVE_INTERVAL_MS = 5_000L

    /**
     * シーク（前へ飛ばした）とみなす余裕（ミリ秒）。
     *
     * 位置の丸めや再生速度の揺れで数ms〜数百msずれることはあるので、
     * 「観測間隔から進みうる最大量」にこの余裕を足した分までは、本当に
     * 再生が進んだものとして扱う。これを超えたら「シーク」として足さない。
     */
    internal const val SEEK_TOLERANCE_MS = 1_500L

    /** 巻き戻し（後ろへ戻した）とみなす余裕（ミリ秒）。 */
    internal const val REWIND_TOLERANCE_MS = 1_000L

    /**
     * v3.2: 曲が切り替わったとき、前の曲の「最後の観測から切り替えまで」を
     * 足してよい上限の観測間隔（ミリ秒）。
     *
     * 通常のティック（1秒／0.25秒）なら、この範囲で切り替わったと分かるので
     * 端数を前の曲に足せる。Doze で数十秒空いた場合は、いつ切り替わったかを
     * 知る手段が無いので足さない（水増ししない）。
     */
    internal const val TRACK_TAIL_MAX_GAP_MS = 2_500L

    private val lock = Any()

    // ------------------------------------------------------- v3.2.1 メモリ上の集計 --

    /**
     * v3.2.1（最終レビュー）: 集計はメモリ上で更新し、全履歴の JSON 書き出しは
     * [SAVE_INTERVAL_MS]（5秒）ごとにまとめる。
     *
     * 以前は 1秒ごとの [addSeconds] が、毎回すべての月の JSON を読み直して
     * 書き直していた（月が増えるほど1秒ごとの負荷が増える）。
     * メモリ上の値を正とし、曲の切り替え・一時停止・停止・セッション終了・
     * アプリ内リセットでは [flush] で必ず書き出す。
     */
    private var cachedMonths: LinkedHashMap<String, MonthData>? = null

    /** キャッシュを読んだときの、保存されていた JSON（外から書き換わったかの判定）。 */
    private var cachedRaw: String? = null

    /** メモリ上に、まだ書き出していない変更があるか。v3.3.5: 別スレッドから読むため @Volatile。 */
    @Volatile
    private var dirty = false

    /** 最後に書き出した時刻（[addSeconds] などが渡す nowMs 基準）。 */
    private var lastPersistAt = 0L

    /**
     * v3.2.1（追加レビュー）: 「最後に集計した月」（[KEY_LAST_ACTIVE_MONTH]）の
     * メモリ上の値。月が変わったときだけ保存するためのもの。
     */
    private var lastActiveMonth: String? = null

    /**
     * 月が変わったとき（未保存・現在月と違うとき）だけ [KEY_LAST_ACTIVE_MONTH] を書く。
     *
     * 以前は [addSeconds] が毎秒書いていた（1秒ごとの SharedPreferences 書き込み）。
     * 月の記録に必要なのは「最後に集計した月」が変わった瞬間だけなので、
     * メモリ上の値と比べて不要な書き込みをしない。
     */
    private fun rememberActiveMonth(
        context: Context,
        nowMs: Long,
        /** v3.3-beta2: 同期保存（flushOnStop）では commit() で書き終える。 */
        commit: Boolean = false
    ): Boolean {
        val key = monthKey(nowMs)
        if (lastActiveMonth == key) return true
        val stored = try {
            prefs(context).getString(KEY_LAST_ACTIVE_MONTH, null)
        } catch (t: Throwable) {
            null
        }
        if (stored == key) {
            lastActiveMonth = key
            return true
        }
        val saved = try {
            val editor = decorate(
                prefs(context).edit().putString(KEY_LAST_ACTIVE_MONTH, key)
            )
            if (commit) editor.commit() else {
                editor.apply()
                true
            }
        } catch (t: Throwable) {
            false
        }
        if (saved) {
            lastActiveMonth = key
        } else {
            Log.i(TAG, "could not save active month")
        }
        return saved
    }

    /**
     * いまの集計。外から JSON が書き換わっていたら（テスト・別プロセス）読み直す。
     * そうでなければ、未保存のメモリ上の値を返す。
     */
    private fun storedMonths(context: Context): LinkedHashMap<String, MonthData> {
        val raw = try {
            prefs(context).getString(KEY_MONTHS, null)
        } catch (t: Throwable) {
            null
        }
        val cached = cachedMonths
        if (cached != null && raw == cachedRaw) return cached
        val loaded = readMonths(context)
        cachedMonths = loaded
        cachedRaw = raw
        dirty = false
        return loaded
    }

    /** メモリ上の集計を保存する。上限の間隔を見て、必要なら書く。 */
    private fun persist(
        context: Context,
        nowMs: Long,
        force: Boolean,
        /** v3.3-beta1: ライフサイクル終了時は書き込みの完了まで待つ（commit）。 */
        commit: Boolean = false
    ): Boolean {
        if (!dirty) {
            return if (force) rememberActiveMonth(context, nowMs, commit) else true
        }
        if (!force && nowMs >= lastPersistAt && nowMs - lastPersistAt < SAVE_INTERVAL_MS) {
            // まだ5秒たっていない（保存は次のティック）。失敗ではない。
            return true
        }
        val months = cachedMonths ?: return true
        return writeMonths(context, months, nowMs, commit)
    }

    // ------------------------------------------------------------ 再生セッション --

    /** いま数えている曲のキー（[songKey] と同じ「曲名 + 区切り + アーティスト」）。 */
    private var sessionKey: String? = null
    private var sessionSeconds: Long = 0L
    private var sessionCounted: Boolean = false

    /** v3.2-bate15: いま数えている曲の表示情報（曲を切り替えるときの締めに使う）。 */
    private var sessionTitle: String = ""
    private var sessionArtist: String = ""
    private var sessionDurationMs: Long = 0L

    /** v3.2-bate15: 直前のティックで再生中だったか（最後の端数を足すかの判断）。 */
    private var sessionPlaying: Boolean = false

    /**
     * 前回観測したときの「再生位置の推定値」（ms）。
     *
     * v3.2: 生の `PlaybackState.position` ではなく、その位置を書いた時刻
     * （`lastPositionUpdateTime`）と再生速度から [now] まで進めた推定値どうしを
     * 比べる。Doze でティックが数十秒遅れても「その間に進んだ分」を正しく
     * 数えられる（以前の「5秒を超えた差分は捨てる」上限は廃止）。
     */
    private var lastPositionMs: Long = -1L

    /** 前回観測した時刻（elapsedRealtime）。 */
    private var lastTickAt: Long = 0L

    /** 前回観測したときの再生速度（速度変更をシークと誤認しないため）。 */
    private var lastSpeed: Float = 1f

    /**
     * v3.2: 曲ごとの1秒未満の端数（メモリ）。曲を切り替えて戻ってきても、
     * 0.7秒＋0.5秒＝1秒のように数え直せるようにする。
     */
    private val carryMsBySong = HashMap<String, Long>()

    /**
     * v3.2-bate7: 1秒に満たない端数のms。
     *
     * これまでは `diff / 1000L` の切り捨てで、250ms 間隔（歌詞ON時のティック）
     * だと毎回 0秒になり、何分再生しても1秒も加算されなかった。
     * 端数をここに持ち越し、たまった 1000ms ごとに1秒として足す。
     */
    private var pendingMs: Long = 0L

    /** 最後にディスクへ書いた時刻（elapsedRealtime）。 */
    private val lastSaveAt = AtomicLong(0L)

    // ------------------------------------------------------------------ モデル --

    data class SongStat(
        val title: String,
        val artist: String,
        val plays: Int,
        val seconds: Long
    ) {
        val key: String get() = songKey(title, artist)
    }

    data class ArtistStat(
        val artist: String,
        val plays: Int,
        val seconds: Long
    )

    /** 1か月ぶんの集計（ランキングは多い順）。 */
    data class MonthSnapshot(
        val month: String,
        val totalSeconds: Long,
        val totalPlays: Int,
        val songs: List<SongStat>,
        val artists: List<ArtistStat>
    ) {
        val isEmpty: Boolean get() = totalSeconds <= 0L && totalPlays <= 0
    }

    /** 表示する期間。月（YYYY-MM）または年（年間まとめ）。 */
    sealed class Period {
        data class Month(val key: String) : Period()
        data class Year(val year: Int) : Period()

        val id: String
            get() = when (this) {
                is Month -> "M:$key"
                is Year -> "Y:$year"
            }
    }

    /** 期間の見出し（例: 2026年12月 / 2026年 年間まとめ）。 */
    data class PeriodLabel(val period: Period, val title: String, val subtitle: String)

    // ------------------------------------------------------------- 今月の決定 --

    /** 端末の「いま」を `YYYY-MM` で返す（テストから時刻を渡せる）。 */
    internal fun monthKey(timeMs: Long = System.currentTimeMillis()): String {
        val format = SimpleDateFormat("yyyy-MM", Locale.US)
        return format.format(Date(timeMs))
    }

    internal fun yearOf(monthKey: String): Int =
        monthKey.substringBefore('-').toIntOrNull() ?: 0

    /**
     * 年間まとめを公開してよいか。
     *
     * 本人の指定: **毎年12月1日（月 >= 12）に公開**。1〜11月はその年の
     * 年間まとめを選べない。過去の年は12月を過ぎているので公開済み。
     */
    fun yearAvailable(
        year: Int,
        now: Calendar = Calendar.getInstance(),
        currentMonthKey: String = monthKey()
    ): Boolean {
        // v3.3.3: 年は currentMonthKey、月は now から別々に取っていたため、
        // 両者が食い違うと「翌年なのに今年の12月として扱う」などの矛盾が起きた。
        // どちらも同じ currentMonthKey から取り、読めないときだけ両方 now に落とす。
        val parts = currentMonthKey.split('-')
        val keyYear = parts.getOrNull(0)?.toIntOrNull()?.takeIf { it > 0 }
        val keyMonth = parts.getOrNull(1)?.toIntOrNull()?.takeIf { it in 1..12 }
        val currentYear = keyYear ?: now.get(Calendar.YEAR)
        val month = if (keyYear != null && keyMonth != null) keyMonth else now.get(Calendar.MONTH) + 1
        return when {
            year < currentYear -> true
            year > currentYear -> false
            else -> month >= 12
        }
    }

    /** v3.2-bate9: 期間の見出し（例: 2026年12月 / 2026年 年間まとめ）。画面と共有カードで共通。 */
    fun periodTitle(period: Period): String = when (period) {
        is Period.Month -> {
            val parts = period.key.split('-')
            val y = parts.getOrNull(0)?.toIntOrNull() ?: 0
            val m = parts.getOrNull(1)?.toIntOrNull() ?: 0
            "${y}年${m}月"
        }
        is Period.Year -> "${period.year}年 年間まとめ"
    }

    /** 表示できる期間の一覧（保存済みの月＋公開済みの年）。新しい順。 */
    fun periods(context: Context, now: Calendar = Calendar.getInstance()): List<PeriodLabel> {
        val months = synchronized(lock) { storedMonths(context) }.keys.sortedDescending()
        val currentKey = monthKey(now.timeInMillis)
        val allMonths = (months + currentKey).distinct().sortedDescending()
        val out = mutableListOf<PeriodLabel>()
        for (key in allMonths) {
            val (y, m) = key.split('-').let { it.getOrNull(0)?.toIntOrNull() to it.getOrNull(1)?.toIntOrNull() }
            if (y == null || m == null) continue
            out += PeriodLabel(
                Period.Month(key),
                "${y}年${m}月",
                if (key == currentKey) "今月" else "アーカイブ"
            )
        }
        val years = allMonths.mapNotNull { yearOf(it).takeIf { y -> y > 0 } }.distinct().sortedDescending()
        for (year in years) {
            val available = yearAvailable(year, now, currentKey)
            out += PeriodLabel(
                Period.Year(year),
                "${year}年 年間まとめ",
                if (available) "保存した全月の合算" else "12/1 に公開"
            )
        }
        return out
    }

    /** いま選べる最初の期間（今月）。 */
    fun currentPeriod(): Period = Period.Month(monthKey())

    // ------------------------------------------------------------ 集計の更新 --

    /**
     * 再生状態を1回ぶん観測する。再生中は1秒ごとに呼ぶ。
     *
     * @param positionMs セッションの再生位置（不明なら -1）
     * @param art v3.2-bate14 以降は使わない（at Music はジャケ写を保存しない）。
     *   呼び出し側との互換のために引数だけ残している。
     */
    @Suppress("UNUSED_PARAMETER")
    fun observe(
        context: Context,
        title: String,
        artist: String,
        durationMs: Long,
        isPlaying: Boolean,
        positionMs: Long,
        art: Bitmap? = null,
        nowMs: Long = System.currentTimeMillis(),
        elapsedMs: Long = SystemClock.elapsedRealtime(),
        /** `PlaybackState.lastPositionUpdateTime`（elapsedRealtime 基準）。不明は -1。 */
        positionUpdatedAtMs: Long = -1L,
        /** `PlaybackState.playbackSpeed`（不明は 1.0）。 */
        playbackSpeed: Float = 1f
    ) {
        if (title.isBlank() || artist.isBlank()) return
        val key = songKey(title, artist)
        synchronized(lock) {
            if (sessionKey != key) {
                // メタデータの取りこぼしなどで、曲が変わったことに気づいた場合。
                // 前の曲を締めてから、新しい曲のセッションを始める。
                closeSession(context, nowMs, elapsedMs)
                startSession(context, key, title, artist, durationMs, elapsedMs)
            }
            sessionTitle = title
            sessionArtist = artist
            sessionDurationMs = durationMs

            // v3.2: 再生位置が取得できないときは、時計の差で水増ししない。
            // （以前は最大5秒ぶん時計で補っていたため、画面 OFF 中に実際より
            //   多く数えることがあった。）停止・一時停止なら基準を捨てる。
            if (positionMs < 0L) {
                if (!isPlaying) {
                    sessionPlaying = false
                    lastPositionMs = -1L
                    lastTickAt = elapsedMs
                }
                maybeSave(context, nowMs, force = !isPlaying)
                return
            }

            val positionNow = estimatedPositionMs(
                positionMs, positionUpdatedAtMs, playbackSpeed, isPlaying, elapsedMs, durationMs
            )
            val deltaMs = progressDeltaMs(positionNow, elapsedMs, playbackSpeed)
            // v3.2: 一時停止・停止に変わったときの観測も「止まるまでに再生されていた
            // 分」を含むので、isPlaying に関係なく足す（delta は位置の差で、
            // シーク・巻き戻しは [progressDeltaMs] が既に除いている）。
            if (deltaMs > 0L) {
                pendingMs += deltaMs
                val deltaSeconds = pendingMs / 1000L
                if (deltaSeconds > 0L) {
                    pendingMs %= 1000L
                    addSeconds(context, title, artist, durationMs, deltaSeconds, nowMs)
                }
            }
            lastPositionMs = positionNow
            lastTickAt = elapsedMs
            lastSpeed = playbackSpeed
            sessionPlaying = isPlaying
            if (!isPlaying) {
                // 一時停止・停止・バッファリング: 位置の基準を捨てる。
                // 再開したら、また位置の差で数える（停止中のシークを数えない）。
                lastPositionMs = -1L
            }
            maybeSave(context, nowMs, force = !isPlaying)
        }
    }

    /**
     * v3.2: 観測した `PlaybackState` から「いまの再生位置」を推定する。
     *
     * 再生中は、セッションが位置を書いた時刻からの経過 × 再生速度だけ進める
     * （セッションが数秒位置を更新しなくても、その間の再生時間を取りこぼさない）。
     * 一時停止・停止・バッファリング中は、報告された位置をそのまま使う
     * （バッファリング中に勝手に進めない）。
     */
    internal fun estimatedPositionMs(
        positionMs: Long,
        positionUpdatedAtMs: Long,
        playbackSpeed: Float,
        playing: Boolean,
        atElapsedMs: Long,
        durationMs: Long = 0L
    ): Long {
        if (!playing) return positionMs
        if (positionMs < 0L) return -1L
        val base = positionMs.coerceAtLeast(0L)
        val speed = playbackSpeed.coerceAtLeast(0f)
        val progressed = if (positionUpdatedAtMs > 0L && positionUpdatedAtMs <= atElapsedMs) {
            base + ((atElapsedMs - positionUpdatedAtMs) * speed).toLong()
        } else {
            base
        }
        return if (durationMs > 0L) progressed.coerceAtMost(durationMs) else progressed
    }

    /**
     * v3.2: 前回の観測から今回までに「実際に再生で進んだ」ミリ秒。
     *
     * 観測間隔から進みうる最大量（間隔 × 速度 ＋ [SEEK_TOLERANCE_MS]）を超える
     * 前進はシークとして足さない。巻き戻しも足さない（基準だけ合わせ直す）。
     * これで Doze の数十秒の遅れは数えつつ、シーク・巻き戻し・速度変更の
     * 誤加算を防ぐ。
     */
    private fun progressDeltaMs(positionMs: Long, atElapsedMs: Long, speed: Float): Long {
        val previous = lastPositionMs
        val previousAt = lastTickAt
        // v3.2: 最初の観測は elapsedMs = 0 のこともあるので、時刻の 0 を
        // 「まだ観測していない」と取り違えない（位置の -1 だけを見る）。
        if (previous < 0L) return 0L
        val gap = (atElapsedMs - previousAt).coerceAtLeast(0L)
        val delta = positionMs - previous
        // 巻き戻し・曲の先頭へ戻った: 足さない。端数も捨てない（直前に聴いた分）。
        if (delta < -REWIND_TOLERANCE_MS) return 0L
        if (delta <= 0L) return 0L
        val fastest = maxOf(speed, lastSpeed, 1f)
        val maxAllowed = (gap * fastest).toLong() + SEEK_TOLERANCE_MS
        // 観測間隔から説明できない前進はシーク。足さない。
        if (delta > maxAllowed) return 0L
        return delta
    }

    /**
     * 曲が変わった（メタデータが変わった）ときに呼ぶ。前の曲を締めてから、
     * 新しい曲のセッションを始める。
     */
    @Suppress("UNUSED_PARAMETER")
    fun onTrackChanged(
        context: Context,
        title: String,
        artist: String,
        art: Bitmap?,
        /** v3.2-bate15: 次の曲の長さ（1回のしきい値に使う）。 */
        durationMs: Long = 0L,
        /** テストから時刻を渡せる（省くと本物の時計）。 */
        nowMs: Long = System.currentTimeMillis(),
        elapsedMs: Long = SystemClock.elapsedRealtime()
    ) {
        if (title.isBlank() || artist.isBlank()) return
        val key = songKey(title, artist)
        synchronized(lock) {
            // v3.2-bate7: セッションを0に戻すのは **本当に別の曲になったとき** だけ。
            // 同じ曲でジャケ写が遅れて届くなどして onMetadataChanged が再送されても、
            // それまでの再生時間と「1回」の判定を消さない。
            if (sessionKey != key) {
                closeSession(context, nowMs, elapsedMs)
                startSession(context, key, title, artist, durationMs, elapsedMs)
            }
            flush(context)
        }
    }

    /**
     * v3.2: 曲のセッションを始める。
     *
     * 前の曲の1秒未満の端数は、その曲の持ち越し（[SongData.carryMs]）として
     * 保存してあるので、同じ曲に戻ってきたときはそこから数え直す。
     */
    private fun startSession(
        context: Context,
        key: String,
        title: String,
        artist: String,
        durationMs: Long,
        elapsedMs: Long
    ) {
        sessionKey = key
        sessionTitle = title
        sessionArtist = artist
        sessionDurationMs = durationMs
        sessionSeconds = 0L
        sessionCounted = false
        sessionPlaying = false
        lastPositionMs = -1L
        lastSpeed = 1f
        lastTickAt = elapsedMs
        pendingMs = maxOf(carryMsBySong[key] ?: 0L, carryMsOf(context, key)).coerceIn(0L, 999L)
        // v3.3.6: 診断ログ用（曲名・アーティスト名は入れない）。
        DiagnosticLog.add(
            "atMusic",
            "session start durationMs=$durationMs threshold=${playThresholdSeconds(durationMs)}s carryMs=$pendingMs"
        )
    }

    /**
     * v3.2: 曲のセッションを締める。
     *
     * 最後の観測から曲が変わる（止まる）までが [TRACK_TAIL_MAX_GAP_MS] 以内なら、
     * その分を前の曲にだけ足す（画面 OFF の1秒ティックでも最後の1秒を落とさない）。
     * それ以上空いているとき（Doze）は、いつ切り替わったか分からないので足さない。
     * 足したあとの1秒未満の端数は、その曲の持ち越しとして保存する。
     */
    private fun closeSession(context: Context, nowMs: Long, elapsedMs: Long) {
        val closingKey = sessionKey
        val closingSeconds = sessionSeconds
        val closingCounted = sessionCounted
        val closingDurationMs = sessionDurationMs
        if (sessionPlaying && closingKey != null && sessionTitle.isNotBlank()) {
            var tailMs = 0L
            if (lastPositionMs >= 0L) {
                val gap = elapsedMs - lastTickAt
                if (gap in 0L..TRACK_TAIL_MAX_GAP_MS) {
                    val speed = lastSpeed.coerceAtLeast(1f)
                    var position = lastPositionMs + (gap * speed).toLong()
                    if (sessionDurationMs > 0L) position = position.coerceAtMost(sessionDurationMs)
                    tailMs = (position - lastPositionMs).coerceAtLeast(0L)
                }
            }
            pendingMs += tailMs
            val deltaSeconds = pendingMs / 1000L
            pendingMs %= 1000L
            if (deltaSeconds > 0L) {
                addSeconds(
                    context, sessionTitle, sessionArtist, sessionDurationMs, deltaSeconds, nowMs
                )
            }
            // addSeconds が書いたあとの「いまの端数」を、この曲の持ち越しにする。
            storeCarry(context, closingKey, pendingMs, nowMs)
        }
        sessionKey = null
        sessionTitle = ""
        sessionArtist = ""
        sessionDurationMs = 0L
        sessionSeconds = 0L
        sessionCounted = false
        sessionPlaying = false
        lastPositionMs = -1L
        lastSpeed = 1f
        lastTickAt = elapsedMs
        pendingMs = 0L
        if (closingKey != null) {
            // v3.3.6: セッション終了時の経過秒・しきい値・カウント結果（曲名等は入れない）。
            DiagnosticLog.add(
                "atMusic",
                "session end elapsed=${closingSeconds}s threshold=${playThresholdSeconds(closingDurationMs)}s " +
                    "durationMs=$closingDurationMs counted=$closingCounted"
            )
        }
    }

    /**
     * v3.2: MediaSession が破棄された・読めなくなったとき。
     *
     * 最後に観測できた位置までを締め、それ以上は足さない（水増ししない）。
     */
    fun onSessionLost(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        elapsedMs: Long = SystemClock.elapsedRealtime()
    ) {
        synchronized(lock) {
            closeSession(context, nowMs, elapsedMs)
            flush(context)
        }
    }

    /** 秒数を今月の集計へ足し、しきい値を超えたら1回として数える。 */
    private fun addSeconds(
        context: Context,
        title: String,
        artist: String,
        durationMs: Long,
        deltaSeconds: Long,
        nowMs: Long
    ) {
        val key = monthKey(nowMs)
        val months = storedMonths(context)
        val month = months.getOrPut(key) { MonthData() }
        val song = month.songs.getOrPut(songKey(title, artist)) {
            SongData(title = title, artist = artist)
        }
        song.title = title
        song.artist = artist
        song.seconds += deltaSeconds
        // v3.3.5: アーティストは表記揺れ（大文字小文字・前後空白）を正規化した
        // キーでまとめる。song.artist は最新の表記に上書きされるため、生の文字列を
        // キーにすると同じ人の集計が分裂し、除外の減算も噛み合わなくなる。
        val artistKey = keyPart(artist)
        val artistData = month.artists.getOrPut(artistKey) { ArtistData(name = artist) }
        if (artistData.name.isBlank()) artistData.name = artist
        artistData.seconds += deltaSeconds
        month.seconds += deltaSeconds
        sessionSeconds += deltaSeconds

        val threshold = playThresholdSeconds(durationMs)
        // v3.2-bate8: 「同じ曲を続けて聴いている間は1回だけ」はそのままに、
        // 曲の途中でプロセスが落ちたり、別の曲をはさんで戻ってきたりしても
        // 聴いた秒数が消えないよう、曲ごとに「あと何秒で1回か」を持ち越す。
        song.pending += deltaSeconds
        if (!sessionCounted && (sessionSeconds >= threshold || song.pending >= threshold)) {
            sessionCounted = true
            song.pending = 0L
            song.plays += 1
            artistData.plays += 1
            month.plays += 1
            // v3.3.6: 開発者オプションの診断ログにも記録する（曲名等は入れない）。
            DiagnosticLog.add(
                "atMusic",
                "counted result=counted threshold=${threshold}s durationMs=$durationMs elapsed=${sessionSeconds}s"
            )
        }
        month.lastActiveAt = nowMs
        // v3.2: 1秒未満の端数は、その曲の持ち越しとして保存する（曲を切り替えて
        // 戻ってきても、端数から数え直せる）。
        song.carryMs = pendingMs % 1000L
        carryMsBySong[songKey(title, artist)] = song.carryMs
        // v3.2-bate8: 右上のグラフ用に、日ごとの秒数も残す（直近7日分だけ）。
        val day = dayKey(nowMs)
        month.days[day] = (month.days[day] ?: 0L) + deltaSeconds
        while (month.days.size > DAY_HISTORY_LIMIT) {
            val oldest = month.days.keys.minOrNull() ?: break
            month.days.remove(oldest)
        }
        // v3.2.1: 毎秒は書かない。5秒ごと、または flush（曲送り・停止など）で書く。
        dirty = true
        persist(context, nowMs, force = false)
        // v3.2.1（追加レビュー）: 「最後に集計した月」は月が変わったときだけ保存する。
        rememberActiveMonth(context, nowMs)
    }

    /**
     * v3.3.6: 1再生と数えるまでの秒数（曲の長さの60%。曲長が取得できない・0以下なら1分＝60秒）。
     *
     * 例: 30秒の曲 → 18秒、100秒の曲 → 60秒、4分の曲 → 144秒。
     * 端数は切り捨て（[durationMs] が 1000ms 未満でも最低 1 秒）。
     */
    internal fun playThresholdSeconds(durationMs: Long): Long {
        if (durationMs <= 0L) return PLAY_THRESHOLD_SECONDS
        val part = durationMs * PLAY_THRESHOLD_PERCENT / 100L / 1000L
        return maxOf(1L, part)
    }

    // ------------------------------------------------------------------ 読み出し --

    /** 指定した期間の集計。保存が無ければ空。 */
    fun snapshot(context: Context, period: Period): MonthSnapshot = synchronized(lock) {
        val months = storedMonths(context)
        // v3.3.2: 利用者が「集計から除外」した曲は、保存データを変えずに
        // 読み出すときだけ外す（除外リストは [MusicNowExclusions]）。
        val excluded = MusicNowExclusions.keys(context)
        when (period) {
            is Period.Month -> snapshotOf(period.key, listOfNotNull(months[period.key]), excluded)
            is Period.Year -> {
                val keys = months.keys.filter { yearOf(it) == period.year }.sorted()
                snapshotOf("${period.year}", keys.mapNotNull { months[it] }, excluded)
            }
        }
    }

    private fun snapshotOf(
        label: String,
        months: List<MonthData>,
        excluded: Set<String> = emptySet()
    ): MonthSnapshot {
        var seconds = 0L
        var plays = 0
        val songs = LinkedHashMap<String, SongStat>()
        val artists = LinkedHashMap<String, ArtistStat>()
        for (month in months) {
            seconds += month.seconds
            plays += month.plays
            // v3.3.3: 除外した曲の回数・秒数を、その曲のアーティストの集計からも
            // 差し引く（本人の仕様決定「アーティスト集計からも外す」）。
            val excludedByArtist = HashMap<String, LongArray>()
            for ((key, song) in month.songs) {
                // v3.3.2: 除外した曲は、ランキングから外し、合計の回数・秒数からも引く
                // （保存データ自体は消さない。除外を解除すれば元の数字に戻る）。
                if (excluded.contains(key)) {
                    seconds -= song.seconds
                    plays -= song.plays
                    // v3.3.5: 減算も正規化したアーティストキーで突き合わせる。
                    val acc = excludedByArtist.getOrPut(keyPart(song.artist)) { LongArray(2) }
                    acc[0] += song.plays.toLong()
                    acc[1] += song.seconds
                    continue
                }
                // v3.2-bate9: 1回も数えていない曲はランキングに載せない。
                //
                // bate8 までは「0回 かつ 0秒」だけを除外していたため、15秒に
                // 満たない（1回にならない）再生でも秒数が付き、順位表に
                // 「0回」の曲が並んでいた（実機の「一瞬でも再生すると0回」）。
                // 秒数は総再生時間（month.seconds）にはそのまま加算し、
                // ランキングは1回以上数えたものだけにする。
                if (song.plays <= 0) continue
                val current = songs[key]
                songs[key] = SongStat(
                    song.title,
                    song.artist,
                    (current?.plays ?: 0) + song.plays,
                    (current?.seconds ?: 0L) + song.seconds
                )
            }
            for ((artistKey, artist) in month.artists) {
                val removed = excludedByArtist[artistKey]
                val leftPlays = artist.plays - (removed?.get(0)?.toInt() ?: 0)
                val leftSeconds = (artist.seconds - (removed?.get(1) ?: 0L)).coerceAtLeast(0L)
                // v3.2-bate9: 曲と同じく、1回も数えていないアーティストは出さない。
                // v3.3.3: 除外で回数が0以下になったアーティストも一覧から外す。
                if (leftPlays <= 0) continue
                // v3.3.5: 月をまたいでも正規化キーで1人にまとめる。
                val displayName = artist.name.ifBlank { artistKey }
                val current = artists[artistKey]
                artists[artistKey] = ArtistStat(
                    current?.artist ?: displayName,
                    (current?.plays ?: 0) + leftPlays,
                    (current?.seconds ?: 0L) + leftSeconds
                )
            }
        }
        val ranked = songs.values.sortedWith(
            compareByDescending<SongStat> { it.plays }.thenByDescending { it.seconds }
                .thenBy { it.title }
        )
        val rankedArtists = artists.values.sortedWith(
            compareByDescending<ArtistStat> { it.plays }.thenByDescending { it.seconds }
                .thenBy { it.artist }
        )
        return MonthSnapshot(
            month = label,
            totalSeconds = seconds.coerceAtLeast(0L),
            totalPlays = plays.coerceAtLeast(0),
            songs = ranked,
            artists = rankedArtists
        )
    }

    /**
     * 月別の保存を消さずに残す（年間まとめ用）。テストと診断用に、
     * 保存されている月のキーを返す。
     */
    fun archivedMonths(context: Context): List<String> = synchronized(lock) {
        storedMonths(context).keys.sorted()
    }

    /**
     * v3.3.5: 設定 > at Music の「曲を除外する」に出す、記録されている曲の一覧。
     *
     * 保存されているすべての月をまとめ、集計から除外済みの曲を除いたもの。
     * よく聴いた曲と同じく再生回数の多い順（同数なら再生時間の長い順）で返す。
     * 保存データは変更しない。
     */
    fun recordedSongs(context: Context): List<SongStat> = synchronized(lock) {
        val months = storedMonths(context)
        val excluded = MusicNowExclusions.keys(context)
        val songs = LinkedHashMap<String, SongStat>()
        for (month in months.values) {
            for ((key, song) in month.songs) {
                if (excluded.contains(key)) continue
                if (song.title.isBlank()) continue
                if (song.plays <= 0 && song.seconds <= 0L) continue
                val current = songs[key]
                songs[key] = SongStat(
                    song.title,
                    song.artist,
                    (current?.plays ?: 0) + song.plays,
                    (current?.seconds ?: 0L) + song.seconds
                )
            }
        }
        return songs.values.sortedWith(
            compareByDescending<SongStat> { it.plays }
                .thenByDescending { it.seconds }
                .thenBy { it.title.lowercase(Locale.ROOT) }
                .thenBy { it.artist.lowercase(Locale.ROOT) }
        )
    }

    /**
     * v3.3.5: 記録されている曲の一覧を、曲名・アーティスト名の部分一致で絞り込む。
     * 大文字・小文字は区別しない。検索語が空ならそのまま返す。
     */
    internal fun filterRecordedSongs(songs: List<SongStat>, query: String): List<SongStat> {
        val q = query.trim()
        if (q.isEmpty()) return songs
        return songs.filter {
            it.title.contains(q, ignoreCase = true) || it.artist.contains(q, ignoreCase = true)
        }
    }

    /** いまのセッションの状態（テスト用）。 */
    internal fun sessionSnapshot(): Triple<String?, Long, Boolean> =
        synchronized(lock) { Triple(sessionKey, sessionSeconds, sessionCounted) }

    /**
     * v3.2-bate14: at Music の保存（月ごとの集計）が1件でもあるか。
     *
     * 旧バージョンから更新したときに「集計を続けるか」を決めるために見る。
     * 中身は解析せず、保存されている JSON に月の入れものが入っているかだけを
     * 確かめる（1秒ごとに呼ばれても軽い）。
     */
    fun hasStoredData(context: Context): Boolean = try {
        if (dirty) {
            true
        } else {
            val raw = prefs(context).getString(KEY_MONTHS, null)
            raw != null && raw.length > 24 && raw.contains("\"months\"") &&
                raw.contains("\"seconds\"")
        }
    } catch (t: Throwable) {
        false
    }

    /** テスト用: セッションを初期化する。 */
    internal fun resetSessionForTest() {
        synchronized(lock) {
            sessionKey = null
            sessionSeconds = 0L
            sessionCounted = false
            sessionTitle = ""
            sessionArtist = ""
            sessionDurationMs = 0L
            sessionPlaying = false
            lastPositionMs = -1L
            lastSpeed = 1f
            lastTickAt = 0L
            pendingMs = 0L
            carryMsBySong.clear()
        }
    }

    /** v3.2: その曲の1秒未満の端数（ms）。保存が無ければ 0。 */
    private fun carryMsOf(context: Context, key: String): Long =
        storedMonths(context).values.firstNotNullOfOrNull { it.songs[key]?.carryMs } ?: 0L

    /**
     * v3.2: 1秒未満の端数を、その曲の持ち越しとして書き戻す。
     *
     * 曲の切り替え時に「0.7秒ぶん聴いた」を捨てないためのもの。
     */
    private fun storeCarry(
        context: Context,
        key: String,
        carryMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val clamped = carryMs.coerceIn(0L, 999L)
        carryMsBySong[key] = clamped
        // v3.3.5: 書き戻すのはこの観測の月（当月）の集計だけにする（過去月の記録は変えない）。
        val month = storedMonths(context)[monthKey(nowMs)] ?: return
        val song = month.songs[key] ?: return
        if (song.carryMs == clamped) return
        song.carryMs = clamped
        dirty = true
        persist(context, nowMs, force = true)
    }

    /**
     * すべての保存を消す（アプリの「リセット」用）。
     *
     * v3.3（指示書 4-4）: 戻り値を Boolean にし、同期の `commit()` で結果を確かめる。
     * 以前は `apply()` だったため、書き込みが失敗しても気づけず、画面では成功と
     * して扱っていた（履歴が残っていても「消えた」ように見える）。
     *
     * - 消せたときだけ、メモリ上の集計（キャッシュ・セッション）を空にする。
     * - 消せなかったときは、ディスクに履歴が残っているのでメモリの値も残す
     *   （画面の数字とファイルが食い違わない）。次の保存で書き直せるよう dirty も残す。
     * - `commit()` は小さな XML 1つ分の書き込みで終わる。完全初期化は画面から
     *   1回だけ行う操作なので、ここでは結果を待って同期で消す（終わった直後に
     *   「消えたか」を画面へ出すため）。
     *
     * @return 保存をすべて消せたら true
     */
    fun clear(context: Context): Boolean = synchronized(lock) {
        val ok = try {
            // decorate() はテスト用の差し替え口（実機では素通し）。commit() の
            // 失敗を再現できるよう、他の保存と同じ経路を通す。
            decorate(prefs(context).edit().clear()).commit()
        } catch (t: Throwable) {
            Log.i(TAG, "clear failed: ${t.javaClass.simpleName}")
            false
        }
        if (ok) {
            cachedMonths = null
            cachedRaw = null
            dirty = false
            lastPersistAt = 0L
            lastSaveAt.set(0L)
            lastActiveMonth = null
            resetSessionForTest()
        }
        ok
    }

    // ------------------------------------------------------------------ 保存 --

    private fun maybeSave(context: Context, nowMs: Long, force: Boolean) {
        val last = lastSaveAt.get()
        if (!force && nowMs - last < SAVE_INTERVAL_MS) return
        lastSaveAt.set(nowMs)
        // v3.2.1: 一時停止・停止（force）では、未保存の集計も必ず書き出す。
        persist(context, nowMs, force)
        rememberActiveMonth(context, nowMs)
    }

    /**
     * いまのメモリ上の集計を書き出す。
     *
     * 曲の切り替わり・一時停止・停止・セッション終了・アプリ内リセットで呼ぶ。
     * 強制終了されたときに失うのは、最後の書き出しからの最大 [SAVE_INTERVAL_MS]。
     */
    fun flush(context: Context, commit: Boolean = false): Boolean = synchronized(lock) {
        val now = System.currentTimeMillis()
        val savedMonths = persist(context, now, force = true, commit = commit)
        val savedMonth = rememberActiveMonth(context, now, commit)
        savedMonths && savedMonth
    }

    /**
     * v3.3-beta1: 画面を離れる・アプリを終える直前の書き出し。
     *
     * 未保存の集計があれば `commit()` で書き終えてから戻る（Android の自動
     * バックアップが古いファイルを取得しないように）。何も無ければ何もしない。
     */
    fun flushOnStop(context: Context): Boolean {
        return try {
            val saved = flush(context, commit = true)
            if (!saved) {
                // プロセスが終了すると、次回は最後に保存できた内容から再開する。
                Log.i(TAG, "flush on stop could not persist")
            }
            saved
        } catch (t: Throwable) {
            Log.i(TAG, "flush on stop failed: ${t.javaClass.simpleName}")
            false
        }
    }

    private class SongData(
        var title: String = "",
        var artist: String = "",
        var plays: Int = 0,
        var seconds: Long = 0L,
        /** v3.2-bate8: 次の1回までの持ち越し秒数（再起動をまたぐ）。 */
        var pending: Long = 0L,
        /** v3.2: 1秒未満の端数（ms）。曲を切り替えても失わない。 */
        var carryMs: Long = 0L
    )

    private class ArtistData(
        var name: String = "",
        var plays: Int = 0,
        var seconds: Long = 0L
    )

    private class MonthData(
        var seconds: Long = 0L,
        var plays: Int = 0,
        var songs: LinkedHashMap<String, SongData> = LinkedHashMap(),
        var artists: LinkedHashMap<String, ArtistData> = LinkedHashMap(),
        /** v3.2-bate8: 日ごとの再生秒数（yyyy-MM-dd → 秒）。右上のグラフ用。 */
        var days: LinkedHashMap<String, Long> = LinkedHashMap(),
        var lastActiveAt: Long = 0L
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * v3.3-beta2: **テスト専用**。Editor を包んで `commit()` の失敗を再現する。
     *
     * 実機では SharedPreferences の commit() が false を返す場面（ディスク満杯など）を
     * 作れないため、テストから「保存に失敗したとき」の振る舞いを確かめられるように
     * 差し替え口を置く。リリースの動作では null のまま（包まない）。
     */
    @Volatile
    internal var editorDecorator: ((SharedPreferences.Editor) -> SharedPreferences.Editor)? = null

    /** v3.3-beta2: テスト用の包み（null なら何もしない）。 */
    private fun decorate(editor: SharedPreferences.Editor): SharedPreferences.Editor =
        editorDecorator?.invoke(editor) ?: editor

    /** 壊れた JSON は空として扱う（クラッシュさせない）。 */
    private fun readMonths(context: Context): LinkedHashMap<String, MonthData> {
        val raw = try {
            prefs(context).getString(KEY_MONTHS, null)
        } catch (t: Throwable) {
            null
        } ?: return LinkedHashMap()
        return parseMonths(raw)
    }

    /**
     * v3.2.2: `music_now` の `months` の JSON を読む（[readMonths] の中身）。
     * 引き継ぎのインポートでも、保存する前と後に同じ読み方をする。
     */
    private fun parseMonths(raw: String): LinkedHashMap<String, MonthData> {
        val out = LinkedHashMap<String, MonthData>()
        try {
            val root = JSONObject(raw)
            val months = root.optJSONObject("months") ?: return out
            val keys = months.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (!Regex("\\d{4}-\\d{2}").matches(key)) continue
                val obj = months.optJSONObject(key) ?: continue
                val data = MonthData(
                    seconds = obj.optLong("seconds", 0L).coerceAtLeast(0L),
                    plays = obj.optInt("plays", 0).coerceAtLeast(0),
                    lastActiveAt = obj.optLong("last", 0L)
                )
                obj.optJSONArray("songs")?.let { array ->
                    for (i in 0 until array.length()) {
                        val song = array.optJSONObject(i) ?: continue
                        val title = song.optString("title").takeIf { it.isNotBlank() } ?: continue
                        val artist = song.optString("artist").takeIf { it.isNotBlank() } ?: continue
                        data.songs[songKey(title, artist)] = SongData(
                            title, artist,
                            song.optInt("plays", 0).coerceAtLeast(0),
                            song.optLong("seconds", 0L).coerceAtLeast(0L),
                            song.optLong("pending", 0L).coerceAtLeast(0L),
                            song.optLong("carryMs", 0L).coerceIn(0L, 999L)
                        )
                    }
                }
                obj.optJSONArray("artists")?.let { array ->
                    for (i in 0 until array.length()) {
                        val artist = array.optJSONObject(i) ?: continue
                        val name = artist.optString("name").takeIf { it.isNotBlank() } ?: continue
                        // v3.3.5: 保存キーは正規化した名前。表示名は name に持つ。
                        val artistKey = keyPart(name)
                        val existing = data.artists[artistKey]
                        if (existing != null) {
                            existing.plays += artist.optInt("plays", 0).coerceAtLeast(0)
                            existing.seconds += artist.optLong("seconds", 0L).coerceAtLeast(0L)
                        } else {
                            data.artists[artistKey] = ArtistData(
                                name = name,
                                plays = artist.optInt("plays", 0).coerceAtLeast(0),
                                seconds = artist.optLong("seconds", 0L).coerceAtLeast(0L)
                            )
                        }
                    }
                }
                // v3.2-bate14: 旧バージョンが保存したジャケ写のサムネ（"arts"）は
                // 読み込まない。次に保存したときに、まとめて消える。
                // v3.2-bate8: 日ごとの秒数（グラフ用）。無い旧データは空のまま。
                obj.optJSONObject("days")?.let { days ->
                    val dayKeys = days.keys()
                    while (dayKeys.hasNext()) {
                        val day = dayKeys.next()
                        if (!Regex("\\d{4}-\\d{2}-\\d{2}").matches(day)) continue
                        val value = days.optLong(day, 0L)
                        if (value > 0L) data.days[day] = value
                    }
                }
                out[key] = data
            }
        } catch (t: Throwable) {
            Log.i(TAG, "stored json unreadable: ${t.javaClass.simpleName}")
            return LinkedHashMap()
        }
        return out
    }

    private fun writeMonths(
        context: Context,
        months: LinkedHashMap<String, MonthData>,
        nowMs: Long = System.currentTimeMillis(),
        /**
         * v3.3-beta1: true なら `commit()` で書き込みの完了まで待つ。
         * Android の自動バックアップは「保存された時点のファイル」を取得するので、
         * 画面を離れる・アプリを終える直前だけは確実に書き終える。
         * ふだんの5秒ごとの保存は `apply()` のまま（毎回待たない）。
         */
        commit: Boolean = false
    ): Boolean {
        try {
            val json = serializeMonths(months)
            val month = monthKey(nowMs)
            // v3.3-beta2: months と last_active_month は **同じ Editor** で書く。
            // 同期保存（commit=true）では、両方が同じ commit() で書き終わった
            // ときだけ「保存済み」として扱う。commit() が false を返したら
            // dirty を立てたままにして、次の保存で書き直す。
            val editor = decorate(
                prefs(context).edit()
                    .putString(KEY_MONTHS, json)
                    .putString(KEY_LAST_ACTIVE_MONTH, month)
            )
            val saved = if (commit) {
                try {
                    editor.commit()
                } catch (t: Throwable) {
                    false
                }
            } else {
                // apply() はメモリ上の SharedPreferences をすぐ更新し、ディスクへは
                // 非同期に書く。非同期保存の失敗をここで観測することはできないので、
                // 従来どおり「依頼した時点」で保存済みとして扱う。
                editor.apply()
                true
            }
            if (!saved) {
                // 保存できていない: キャッシュ・dirty を保存済みにしない。
                dirty = true
                Log.i(TAG, "could not save months (commit failed)")
                return false
            }
            // v3.2.1: 書いた内容を、キャッシュの「保存済み」として覚える。
            cachedMonths = months
            cachedRaw = json
            dirty = false
            lastPersistAt = nowMs
            lastActiveMonth = month
            return true
        } catch (t: Throwable) {
            // 履歴の内容はログに出さない（例外の種類だけ）。
            dirty = true
            Log.i(TAG, "could not save: ${t.javaClass.simpleName}")
            return false
        }
    }

    /**
     * v3.2.2: メモリ上の集計を、`music_now` に保存するのと同じ JSON にする。
     * 引き継ぎ（エクスポート）でも同じ1か所を使い、保存形式を分けない。
     */
    private fun serializeMonths(months: LinkedHashMap<String, MonthData>): String {
        val root = JSONObject()
        root.put("v", FORMAT_VERSION)
        val obj = JSONObject()
        for ((key, data) in months) {
            val month = JSONObject()
            month.put("seconds", data.seconds)
            month.put("plays", data.plays)
            month.put("last", data.lastActiveAt)
            val songs = JSONArray()
            for (song in data.songs.values) {
                songs.put(
                    JSONObject()
                        .put("title", song.title)
                        .put("artist", song.artist)
                        .put("plays", song.plays)
                        .put("seconds", song.seconds)
                        .put("pending", song.pending)
                        .put("carryMs", song.carryMs)
                )
            }
            month.put("songs", songs)
            val artists = JSONArray()
            for ((artistKey, artist) in data.artists) {
                artists.put(
                    JSONObject()
                        .put("name", artist.name.ifBlank { artistKey })
                        .put("plays", artist.plays)
                        .put("seconds", artist.seconds)
                )
            }
            month.put("artists", artists)
            // v3.2-bate8: 日ごとの秒数（グラフ用）。
            val days = JSONObject()
            for ((day, value) in data.days) days.put(day, value)
            month.put("days", days)
            obj.put(key, month)
        }
        root.put("months", obj)
        return root.toString()
    }

    // ------------------------------------------------ v3.2.2 端末引き継ぎ --//

    /** 引き継ぎで渡す履歴（`months` の JSON と、最後に集計した月）。 */
    data class TransferSnapshot(val monthsJson: String, val lastActiveMonth: String?)

    /**
     * 引き継ぎ用に、いまの履歴をまるごと取り出す。
     *
     * 既存の [lock] の中で、5秒ごとの保存を待たずに未保存の集計を必ず
     * [persist]（flush）してから、`months` と `last_active_month` を返す。
     * 履歴が無くても、空の正しい JSON（`{"v":1,"months":{}}`）を返す。
     * 途中で集計が走っても、[lock] の中で読むので不整合は起きない。
     */
    fun exportForTransfer(context: Context): TransferSnapshot = synchronized(lock) {
        val now = System.currentTimeMillis()
        // 未保存の集計を書き出す（失敗しても、読める範囲で渡す）。
        persist(context, now, force = true)
        rememberActiveMonth(context, now)
        val months = storedMonths(context)
        val last = try {
            prefs(context).getString(KEY_LAST_ACTIVE_MONTH, null)
        } catch (t: Throwable) {
            null
        } ?: lastActiveMonth
        TransferSnapshot(serializeMonths(months), last)
    }

    /**
     * 引き継いだ履歴で、現在の履歴を **置き換える**（マージしない）。
     *
     * 呼び出し側は先に [AtMusicBackup.parse] で JSON 全体を検証しておくこと。
     * ここでも読み直しに失敗したら false を返し、**既存の履歴は消さない**。
     * `clear()` してから入れるのではなく、`music_now` の1ファイルに対する
     * 置換として `commit()` し、結果を確認する。`widget_prefs`・`app_theme`・
     * `lyrics_cooldown` などには触らない。
     */
    fun importForTransfer(
        context: Context,
        monthsJson: String,
        lastActiveMonth: String?
    ): Boolean = synchronized(lock) {
        val parsed = try {
            // v3.2.2: 呼び出し側の検証を前提にしつつ、ここでも全体を検証する。
            // 不正な JSON をそのまま保存して「空の履歴で置き換える」事故を防ぐ。
            AtMusicBackup.validateMonthsJson(monthsJson)
            parseMonths(monthsJson)
        } catch (t: Throwable) {
            return false
        }
        // 空の履歴（months={}）も、正しい JSON として受け入れる。
        val editor = prefs(context).edit().putString(KEY_MONTHS, monthsJson)
        if (lastActiveMonth == null) {
            editor.remove(KEY_LAST_ACTIVE_MONTH)
        } else {
            editor.putString(KEY_LAST_ACTIVE_MONTH, lastActiveMonth)
        }
        val saved = try {
            editor.commit()
        } catch (t: Throwable) {
            false
        }
        if (!saved) {
            // 保存に失敗したら、メモリ上の状態も変えない（既存の履歴を守る）。
            return false
        }
        cachedMonths = parsed
        cachedRaw = monthsJson
        dirty = false
        lastPersistAt = System.currentTimeMillis()
        // v3.3.5: maybeSave は currentTimeMillis 基準。経過時間の基準を混ぜない。
        lastSaveAt.set(System.currentTimeMillis())
        this.lastActiveMonth = lastActiveMonth
        // いま数えているセッションも初期化する（古い曲の秒数を持ち越さない）。
        sessionKey = null
        sessionTitle = ""
        sessionArtist = ""
        sessionDurationMs = 0L
        sessionSeconds = 0L
        sessionCounted = false
        sessionPlaying = false
        lastPositionMs = -1L
        lastSpeed = 1f
        lastTickAt = 0L
        pendingMs = 0L
        carryMsBySong.clear()
        true
    }

    // v3.2-bate14: at Music はジャケ写（サムネイル）を保存しない。
    // 画面の右側のジャケ写を削除したので、保存も参照も不要になった
    // （プライバシーポリシー 1-4 も「サムネイルは保存しません」に合わせた）。

    /**
     * 曲を区別するキー（曲名とアーティスト名）。
     *
     * v3.3.3: 曲名・アーティスト名に制御文字（`\u0001` の区切りや除外リストの
     * `\u0002` など）が含まれてもキーが壊れないよう、キーを作る前に制御文字を
     * 空白へ置き換える。通常の文字だけのデータは以前と同じキーになる（互換）。
     */
    internal fun songKey(title: String, artist: String): String =
        keyPart(title) + "\u0001" + keyPart(artist)

    private fun keyPart(value: String): String {
        val trimmed = value.trim()
        if (trimmed.none { it.code < 0x20 || it.code == 0x7F }) {
            return trimmed.lowercase(Locale.ROOT)
        }
        return buildString(trimmed.length) {
            for (ch in trimmed) {
                if (ch.code < 0x20 || ch.code == 0x7F) append(' ') else append(ch)
            }
        }.lowercase(Locale.ROOT)
    }

    // ------------------------------------------------------------ 日ごとの集計 --

    /** v3.2-bate8: `yyyy-MM-dd`（端末の現在時刻）。 */
    internal fun dayKey(timeMs: Long = System.currentTimeMillis()): String {
        val format = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        return format.format(Date(timeMs))
    }

    /** v3.2-bate8: 1日ぶんの再生秒数。 */
    data class DayStat(val day: String, val seconds: Long)

    /**
     * v3.2-bate8: 直近 [days] 日（今日を含む）の再生秒数。古い日から順に並べる。
     *
     * 保存が無い日は 0 秒。旧バージョンのデータ（日別を持っていない）でも
     * 落ちないように、その場合は全部 0 になる（画面側はそれを見て傾斜を付ける）。
     */
    fun recentDays(
        context: Context,
        days: Int = 7,
        nowMs: Long = System.currentTimeMillis()
    ): List<DayStat> = synchronized(lock) {
        val count = days.coerceIn(1, 31)
        val byDay = HashMap<String, Long>()
        for (month in storedMonths(context).values) {
            for ((day, seconds) in month.days) {
                byDay[day] = (byDay[day] ?: 0L) + seconds
            }
        }
        val calendar = Calendar.getInstance()
        calendar.timeInMillis = nowMs
        val keys = ArrayList<String>(count)
        for (offset in (count - 1) downTo 0) {
            val c = Calendar.getInstance()
            c.timeInMillis = calendar.timeInMillis
            c.add(Calendar.DAY_OF_YEAR, -offset)
            keys += dayKey(c.timeInMillis)
        }
        keys.map { DayStat(it, byDay[it] ?: 0L) }
    }

    // ---------------------------------------------------------------- リセット --

    /**
     * v3.2-bate8: 指定した月の集計だけを消す（ほかの月・年間まとめは残す）。
     * その月を今聞いている途中なら、数えしているセッションも 0 に戻す。
     */
    fun resetMonth(context: Context, month: String) {
        synchronized(lock) {
            val months = storedMonths(context)
            if (months.remove(month) != null) writeMonths(context, months)
            if (month == monthKey()) {
                sessionSeconds = 0L
                sessionCounted = false
                pendingMs = 0L
                // v3.3.5: 当月を消したら「最後に集計した月」の記録も戻す。
                lastActiveMonth = null
            }
        }
    }

}
