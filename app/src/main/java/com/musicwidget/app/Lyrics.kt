package com.musicwidget.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * v3.2-bate13: 歌詞（同期歌詞・LRC）。
 *
 * ウィジェットには「前の行・現在の行（強調）・次の行」の3行を出す。
 *
 * v3.2-bate13（コンプライアンス対応）: 歌詞の取得先は **LRCLIB のみ**。
 * KuGou・NetEase の実装（検索・歌詞パーサー・専用の User-Agent / Referer・
 * フォールバック）はすべて削除した。
 *
 * LRCLIB 公式（https://lrclib.net/docs）の作法に合わせて、
 *  - `User-Agent` にアプリ名・バージョン・プロジェクトURL を入れる
 *  - リクエストは **直列**（同時に複数投げない）
 *  - リクエストの間を 300ms あける（スロットリング）
 *  - 429 / 503 は `Retry-After` を **クールダウンとして保存** し、その取得は
 *    中止する（自動の再試行はしない）。クールダウン中は別の曲でも送らない。
 *    待ち時間が上限を超えるときも切り詰めて叩き直さない。
 *  - 応答はサイズ上限つきで読み、**上限で切れた応答は取得失敗**として扱う。
 * ようにした。
 *
 * このファイルは「取ってきた文字列をどう扱うか」だけを持ち、ネットワークと
 * メモリ保持は [LyricsRepository] が受け持つ。パーサは Android に依存しないので
 * 単体テストで時刻の境目まで確かめられる。
 */
data class LyricLine(val timeMs: Long, val text: String)

/** 表示する3行（前・現在・次）。無い行は空文字。 */
class LyricWindow(val prev: String, val current: String, val next: String) {
    val isEmpty: Boolean get() = current.isBlank() && next.isBlank()
}

object Lrc {

    /** `[mm:ss]` / `[mm:ss.xx]` / `[mm:ss.xxx]`（複数タグ可）。 */
    private val STAMP = Regex("\\[(\\d{1,4}):(\\d{1,2})(?:[.:](\\d{1,3}))?]")

    // ------------------------------------------------ v3.2.1 間奏の自動検知 --

    /**
     * 間奏中に現在行へ出す文字。
     *
     * 「設定 > その他 > ラボ > 間奏を自動検知する」が ON のときだけ使う。
     */
    const val INTERLUDE_DOTS = "・・・"

    /**
     * 前奏とみなす長さ（ミリ秒）。
     *
     * 曲の頭から1行目の歌詞が始まるまでがこれ以上なら、そこまでをイントロ
     * （間奏）として扱い、現在行に「・・・」を出す。
     * v3.2.1: 10,000ms → **2,000ms**（ChargeClock 方式）。
     */
    const val INTERLUDE_INTRO_MS = 2_000L

    /**
     * 行と行の間を間奏とみなす長さ（ミリ秒）。
     *
     * 次の歌詞までの間がこれ以上あく行は、その間を間奏と考える。
     * v3.2.1: 12,000ms → **8,000ms**（ChargeClock 方式）。
     * 時刻タグだけの空行がある区間は、長さに関係なく間奏として扱う。
     */
    const val INTERLUDE_GAP_MS = 8_000L

    /**
     * 行が始まってから、間奏と判断するまで待つ時間（ミリ秒）。
     *
     * 行が出た直後に「・・・」へ切り替えないための猶予。歌の途中で
     * 歌詞が不自然に消えたように見えない（歌い終わりの余韻を消さない）。
     */
    const val INTERLUDE_HOLD_MS = 6_000L

    /**
     * 行間の間奏で「・・・」に切り替えるのは、遅くとも次の歌詞のこれだけ前。
     *
     * [INTERLUDE_HOLD_MS] の猶予より、次の歌詞が近い場合に使う。次の歌詞が
     * 出る直前に切り替わって「・・・」が一瞬だけ出る、ということが無いよう、
     * 余裕を持って切り替える（ChargeClock 方式）。
     */
    const val INTERLUDE_SWITCH_BEFORE_NEXT_MS = 2_500L

    /**
     * 最初の「空でない」歌詞行の番号（無ければ -1）。
     *
     * 間奏の判定は、時刻タグだけ付いた空行を数えない。LRC には
     * `[00:00.00]` のような本文の無い行が混ざることがあり、それを1行目として
     * 数えると前奏・行間の長さが狂う。
     */
    fun firstLyricIndex(lines: List<LyricLine>): Int =
        lines.indexOfFirst { it.text.isNotBlank() }

    /**
     * 再生位置までに始まっている、最後の「空でない」歌詞行（無ければ -1）。
     *
     * 現在行が時刻タグ付きの空行でも、その前の歌詞を基準にできるよう、
     * [indexAt] が返した行から空行をさかのぼる。
     */
    fun lyricIndexBefore(lines: List<LyricLine>, positionMs: Long): Int {
        var i = indexAt(lines, positionMs)
        while (i >= 0 && lines[i].text.isBlank()) i--
        return i
    }

    /** [index] より後にある、最初の「空でない」歌詞行（無ければ -1）。 */
    fun lyricIndexAfter(lines: List<LyricLine>, index: Int): Int {
        var i = index + 1
        while (i < lines.size) {
            if (lines[i].text.isNotBlank()) return i
            i++
        }
        return -1
    }

    /**
     * 曲頭の「イントロ」の最中か（最初の歌詞行が [INTERLUDE_INTRO_MS] 以上先）。
     *
     * 途中に時刻タグ付きの空行があっても、最初の「歌詞」行の時刻で判定する。
     */
    fun isIntroInterlude(
        lines: List<LyricLine>,
        positionMs: Long,
        introMs: Long = INTERLUDE_INTRO_MS
    ): Boolean {
        val first = firstLyricIndex(lines)
        if (first < 0) return false
        val position = positionMs.coerceAtLeast(0L)
        val firstTime = lines[first].timeMs
        return firstTime >= introMs && position < firstTime
    }

    /**
     * LRC の「時刻タグだけの空行」の区間に入っているか。
     *
     * `[01:23.45]` のように本文が空の行は、それ自体が間奏の印。その区間
     * （連続する空行は1つの区間としてまとまる）では「・・・」を出す。
     * ただし曲頭の空行（まだ歌詞が始まっていない）は、前奏の判定に任せる。
     */
    fun isBlankInterlude(lines: List<LyricLine>, positionMs: Long): Boolean {
        val index = indexAt(lines, positionMs)
        if (index < 0) return false
        if (lines[index].text.isNotBlank()) return false
        // 前に歌詞がある（＝曲の途中の空行）ときだけ、間奏として扱う。
        return lyricIndexBefore(lines, positionMs) >= 0
    }

    /**
     * 行間の間奏で「・・・」に切り替えるまでの猶予（ミリ秒）。
     *
     * [INTERLUDE_HOLD_MS] を基本に、次の歌詞の
     * [INTERLUDE_SWITCH_BEFORE_NEXT_MS] 前までには必ず切り替わるよう短くする。
     */
    fun gapHoldMs(
        previousTimeMs: Long,
        nextTimeMs: Long,
        holdMs: Long = INTERLUDE_HOLD_MS,
        switchBeforeMs: Long = INTERLUDE_SWITCH_BEFORE_NEXT_MS
    ): Long {
        val gap = nextTimeMs - previousTimeMs
        val latest = gap - switchBeforeMs
        return holdMs.coerceAtMost(latest).coerceAtLeast(0L)
    }

    /**
     * 長い行間の「前の歌詞・次の歌詞」の番号。行間とみなさないときは null。
     *
     * 現在行の番号ではなく **再生位置** から、前にある最後の歌詞行と、その後にある
     * 最初の歌詞行を探す。間に時刻タグ付きの空行が何行あっても、その2行の
     * 開始時刻の差だけで判定する。次の歌詞が無ければ判定しない。
     *
     * 歌い終わりの余韻を消さないよう、前の行が出てから [gapHoldMs] のあいだは
     * 歌詞のまま（最大 [INTERLUDE_HOLD_MS]、次の歌詞の
     * [INTERLUDE_SWITCH_BEFORE_NEXT_MS] 前まで）。
     */
    fun gapLyricPair(
        lines: List<LyricLine>,
        positionMs: Long,
        gapMs: Long = INTERLUDE_GAP_MS,
        holdMs: Long = INTERLUDE_HOLD_MS,
        switchBeforeMs: Long = INTERLUDE_SWITCH_BEFORE_NEXT_MS
    ): Pair<Int, Int>? {
        val position = positionMs.coerceAtLeast(0L)
        val prev = lyricIndexBefore(lines, position)
        if (prev < 0) return null
        val next = lyricIndexAfter(lines, prev)
        if (next < 0) return null
        if (lines[next].timeMs - lines[prev].timeMs < gapMs) return null
        if (position - lines[prev].timeMs <
            gapHoldMs(lines[prev].timeMs, lines[next].timeMs, holdMs, switchBeforeMs)
        ) {
            return null
        }
        return prev to next
    }

    /**
     * いまの行と次の行の間が「長い間」で、もう間奏に入っているか。
     *
     * @param index 使わない（再生位置から前後の歌詞行を求める。呼び出し側の
     *              互換のために残している）
     */
    fun isGapInterlude(
        lines: List<LyricLine>,
        @Suppress("UNUSED_PARAMETER") index: Int,
        positionMs: Long,
        timing: RemoteLyricsTiming = RemoteLyricsTiming()
    ): Boolean = gapLyricPair(
        lines, positionMs, timing.gapThresholdMs, timing.holdMs, timing.switchBeforeNextMs
    ) != null

    /**
     * いまが間奏中か。
     *
     * 3つのパターンのどれか:
     *  1. イントロ（曲頭〜1行目の歌詞までが [INTERLUDE_INTRO_MS] 以上）
     *  2. LRC の時刻タグだけの空行の区間
     *  3. 空白行が無いときの、[INTERLUDE_GAP_MS] 以上の行間
     */
    fun isInterlude(
        lines: List<LyricLine>,
        index: Int,
        positionMs: Long,
        timing: RemoteLyricsTiming = RemoteLyricsTiming()
    ): Boolean =
        isIntroInterlude(lines, positionMs, timing.introThresholdMs) ||
            isBlankInterlude(lines, positionMs) ||
            isGapInterlude(lines, index, positionMs, timing)

    /** `[offset:+500]`（ミリ秒）。 */
    private val OFFSET = Regex("\\[offset:([+-]?\\d+)]", RegexOption.IGNORE_CASE)

    /**
     * LRC を時刻順の行へ。時刻の無い行・空行は捨てる。
     *
     * v3.2-bate13: クレジット行（作詞・作曲・編曲など）は **意図的に落とさない**。
     * LRCLIB が返す歌詞をそのまま尊重し、時刻タグの付いた行は表示する。
     *
     * @param raw LRC 本文（`[00:12.34]歌詞` の行の集まり）
     */
    fun parse(raw: String?): List<LyricLine> {
        if (raw.isNullOrBlank()) return emptyList()
        val offset = OFFSET.find(raw)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
        val lines = ArrayList<LyricLine>()
        for (line in raw.lineSequence()) {
            val stamps = STAMP.findAll(line).toList()
            if (stamps.isEmpty()) continue
            val text = STAMP.replace(line, "").trim()
            for (stamp in stamps) {
                val minute = stamp.groupValues[1].toLongOrNull() ?: continue
                val second = stamp.groupValues[2].toLongOrNull() ?: continue
                val fraction = stamp.groupValues.getOrNull(3).orEmpty()
                val millis = when (fraction.length) {
                    0 -> 0L
                    1 -> fraction.toLong() * 100L
                    2 -> fraction.toLong() * 10L
                    else -> fraction.take(3).toLong()
                }
                val time = minute * 60_000L + second * 1_000L + millis - offset
                lines += LyricLine(time.coerceAtLeast(0L), text)
            }
        }
        lines.sortBy { it.timeMs }
        return lines
    }

    /**
     * いまの再生位置に出る行の番号。最初の行より前なら -1。
     */
    fun indexAt(lines: List<LyricLine>, positionMs: Long): Int {
        if (lines.isEmpty()) return -1
        var low = 0
        var high = lines.lastIndex
        var found = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (lines[mid].timeMs <= positionMs) {
                found = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return found
    }

    /**
     * 表示する3行。再生位置が最初の行より前なら、最初の行を「これから」として
     * 現在の行に置く（歌い出しの直前に歌詞が消えないように）。
     *
     * @param shown 使う行数（2 = 現在と次のみ、3 = 前・現在・次）
     * @param interlude v3.2.1: 間奏を自動検知する（ラボの設定が ON）。
     *                  前奏が長いとき・行と行の間が長いときに、現在行へ
     *                  [INTERLUDE_DOTS] を出す（OFF なら従来どおり）。
     */
    fun window(
        lines: List<LyricLine>,
        positionMs: Long,
        shown: Int = 3,
        interlude: Boolean = false,
        /** v3.3-beta1: 外部設定で変えられる間奏判定のしきい値（ミリ秒）。 */
        timing: RemoteLyricsTiming = RemoteLyricsTiming()
    ): LyricWindow? {
        if (lines.isEmpty()) return null
        val position = positionMs.coerceAtLeast(0L)
        val index = indexAt(lines, position)
        if (interlude) {
            // v3.2.1: 3つのパターンをこの順で見る。
            //  1. イントロ（1行目の歌詞が 2秒以上先）
            //  2. LRC の時刻タグだけの空行の区間
            //  3. 空行が無いときの、8秒以上の行間
            // 1・3 は「空でない歌詞行」だけを基準にする（間に空行があっても崩れない）。
            if (isIntroInterlude(lines, position, timing.introThresholdMs)) {
                val first = firstLyricIndex(lines)
                val upcoming = if (first >= 0) lines[first].text else ""
                return LyricWindow("", INTERLUDE_DOTS, if (shown >= 2) upcoming else "")
            }
            if (isBlankInterlude(lines, position)) {
                // 空行の区間は、それ自体が間奏の印。前後の歌詞を添える。
                val prev = lyricIndexBefore(lines, position)
                val next = lyricIndexAfter(lines, prev)
                return LyricWindow(
                    prev = if (shown >= 3 && prev >= 0) lines[prev].text else "",
                    current = INTERLUDE_DOTS,
                    next = if (shown >= 2) textAt(lines, next) else ""
                )
            }
            val gap = gapLyricPair(
                lines, position,
                timing.gapThresholdMs, timing.holdMs, timing.switchBeforeNextMs
            )
            if (gap != null) {
                // 前には直前の歌詞、現在行に「・・・」、次に次の歌詞。
                return LyricWindow(
                    prev = if (shown >= 3) lines[gap.first].text else "",
                    current = INTERLUDE_DOTS,
                    next = if (shown >= 2) lines[gap.second].text else ""
                )
            }
        }
        if (index < 0) {
            // v3.2.1: 曲の先頭が「時刻タグ付きの空行」でも、最初に出すのは歌詞。
            // 空行をそのまま現在行にすると、1行目が始まるまで何も出ない。
            val first = firstLyricIndex(lines)
            if (first < 0) return LyricWindow("", "", "")
            val after = if (shown >= 2) lyricIndexAfter(lines, first) else -1
            return LyricWindow(
                "",
                lines[first].text,
                textAt(lines, after)
            )
        }
        // v3.2: shown=1 は「現在の行だけ」。前も次も返さない（One UI の
        // 2×3 / 2×4 を Material 3 と同じ1行表示にするため）。
        val current = lines[index].text
        if (current.isBlank()) {
            // 間奏などで空の行が来たら、直前の歌詞を残す（一瞬消えない）。
            // v3.2.1: 次は `index + 1` ではなく、空行を飛ばした最初の歌詞。
            val previous = (index downTo 0).firstOrNull { lines[it].text.isNotBlank() }
            if (previous != null) {
                val next = if (shown >= 2) lyricIndexAfter(lines, index) else -1
                return LyricWindow(
                    "",
                    lines[previous].text,
                    textAt(lines, next)
                )
            }
            // まだ一度も歌詞が出ていない（曲頭の空行だけ）。最初の歌詞を
            // 「これから」として現在行に出す（index < 0 と同じ見え方）。
            val upcoming = lyricIndexAfter(lines, index)
            if (upcoming < 0) return LyricWindow("", "", "")
            val after = if (shown >= 2) lyricIndexAfter(lines, upcoming) else -1
            return LyricWindow(
                "",
                lines[upcoming].text,
                textAt(lines, after)
            )
        }
        val prev = if (shown >= 3) {
            (index - 1 downTo 0).firstOrNull { lines[it].text.isNotBlank() }
                ?.let { lines[it].text }.orEmpty()
        } else {
            ""
        }
        // v3.2.1: 次の行が時刻タグ付きの空行でも、空でない歌詞を次に出す。
        val next = if (shown >= 2) {
            textAt(lines, lyricIndexAfter(lines, index))
        } else {
            ""
        }
        return LyricWindow(prev, current, next)
    }

    /**
     * v3.2.1（追加レビュー）: 行番号 [index] の本文（範囲外・-1 は空）。
     *
     * `shown = 1` のときは「次の行」の番号が -1 になる。以前はこれを
     * `Int?.let` で受けていたため、-1 のまま `lines[-1]` を読んで
     * `IndexOutOfBoundsException` になっていた（1行表示のたびに落ちる）。
     */
    private fun textAt(lines: List<LyricLine>, index: Int): String =
        if (index in lines.indices) lines[index].text else ""
}

/**
 * v3.2-bate13: 歌詞の取得先は **LRCLIB だけ**。
 *
 * URL の組み立てと、返ってきた本文の解釈だけを行う。LRCLIB は
 * `syncedLyrics` を持つ JSON か、LRC のベタ書きを返す。
 */
object LyricsSource {

    /** LRCLIB の API。 */
    const val LRCLIB_BASE = WidgetPrefs.LRCLIB_BASE

    /** LRCLIB のドキュメントで案内されている、このアプリの在りか。 */
    const val PROJECT_URL = "https://github.com/Uraaaaan/music-widget"

    /** リクエストの間隔（LRCLIB への負荷を抑える。200〜500ms の範囲）。 */
    const val THROTTLE_MS = 300L

    /**
     * v3.2: 同じ曲の連続した再生セッションで送ってよい HTTP リクエストの上限。
     *
     * `/api/get` を1回、取れなかったときだけ `/api/search` を1回。
     * 429 / 503 を受けたらその場で終了し、クールダウンが明けても同じ曲では
     * 自動再試行しない（[LyricsRepository] がセッション単位で数える）。
     */
    const val MAX_REQUESTS_PER_SESSION = 2

    /** `Retry-After` が読めないときの待ち時間。 */
    const val DEFAULT_RETRY_WAIT_MS = 1_000L

    /**
     * アプリ側が待ってよい上限（ミリ秒）。
     *
     * v3.2-bate14: 以前は「Retry-After がこれより長くても、30秒に丸めて早すぎる
     * 再試行をする」動きだった。いまは **上限を超える指示が来たら、短縮せずに
     * 再試行を中止する**（サーバーが「30秒後に来て」と言っているのに 30秒で
     * 叩き直すのは、むしろ負荷をかけるため）。[MAX_RETRY_WAIT_MS] 以下なら、
     * 指定時間 **以上** 待ってから再試行する。
     */
    const val MAX_RETRY_WAIT_MS = 30_000L

    /**
     * v3.2-bate14: 再試行の待ち時間に足すばらつき（最大 30%）。
     *
     * 429 / 503 が続いたとき、アプリの利用者が同じタイミングで一斉に叩き直さない
     * よう、待ち時間を [wait, wait * 1.30] の範囲に散らす。
     */
    const val RETRY_JITTER_RATIO = 0.30

    /**
     * LRCLIB 公式の作法に合わせた `User-Agent`。
     * `MusicWidget/3.2-bate15 (https://github.com/Uraaaaan/music-widget)`
     */
    fun userAgent(versionName: String = BuildConfig.VERSION_NAME): String =
        "MusicWidget/$versionName ($PROJECT_URL)"

    /**
     * v3.2-bate15: LRCLIB の正式なアプリ登録で発行される `Lrclib-App-Id`。
     *
     * `BuildConfig.LRCLIB_APP_ID` 1か所で管理し、**空なら送らない**（null）。
     * 値を勝手に作ったり推測したりしない。`Lrclib-Api-Key` は使わない
     * （APK・ソースに埋め込まない）。
     */
    fun appIdHeader(appId: String = BuildConfig.LRCLIB_APP_ID): String? =
        appId.trim().takeIf { it.isNotEmpty() }

    /**
     * 取得先の URL。組み立てられない（曲名が空）ときは null。
     *
     * @param durationMs 分かっているときだけ `duration`（秒）を付ける。
     */
    fun lrclibGetUrl(
        baseUrl: String = LRCLIB_BASE,
        title: String,
        artist: String,
        album: String,
        durationMs: Long
    ): String? {
        if (title.isBlank()) return null
        val seconds = if (durationMs > 0L) (durationMs / 1000L).toString() else ""
        val query = buildString {
            append("track_name=").append(encode(title))
            append("&artist_name=").append(encode(artist))
            if (album.isNotBlank()) append("&album_name=").append(encode(album))
            if (seconds.isNotEmpty()) append("&duration=").append(seconds)
        }
        return sanitize(baseUrl.ifBlank { LRCLIB_BASE }.trimEnd('/') + "/api/get?" + query)
    }

    /** LRCLIB の検索 URL（`/api/get` が見つからないときの2段目）。 */
    fun lrclibSearchUrl(baseUrl: String = LRCLIB_BASE, title: String, artist: String): String? {
        if (title.isBlank()) return null
        val base = baseUrl.ifBlank { LRCLIB_BASE }.trimEnd('/')
        val url = buildString {
            append(base).append("/api/search?track_name=").append(encode(title))
            if (artist.isNotBlank()) append("&artist_name=").append(encode(artist))
        }
        return sanitize(url)
    }

    /**
     * v3.2-bate11: 歌詞本文の日本語判定は **かな（ひらがな・カタカナ・半角カナ）** だけ。
     *
     * bate9〜bate10 は漢字も日本語に含めていたため、漢字だけの中国語の歌詞
     * （実機の「オトモノガタリ」で `请各位后退然后闭好嘴` がヒット）まで
     * 「日本語」とみなして採用してしまっていた。
     */
    private val KANA = Regex("[\\u3040-\\u309F\\u30A0-\\u30FF\\uFF66-\\uFF9D]")

    /** 漢字（CJK統合漢字）。中国語の本文と、漢字だけの日本語の曲名の両方に含まれる。 */
    private val HAN = Regex("[\\u3400-\\u4DBF\\u4E00-\\u9FFF]")

    /**
     * v3.2-bate11: 歌詞本文にかな（ひらがな・カタカナ）が入っているか。
     * 「日本語の本文か」は必ずこれで見る（漢字だけの中国語を弾く）。
     */
    fun hasKana(text: String?): Boolean =
        !text.isNullOrBlank() && KANA.containsMatchIn(text)

    /** 漢字を含むか（中国語の判定用）。 */
    fun hasHan(text: String?): Boolean =
        !text.isNullOrBlank() && HAN.containsMatchIn(text)

    /**
     * v3.2-bate11: 漢字だけで、かなを含まない本文か（＝中国語の歌詞）。
     * 日本語の曲に対しては採用しない。
     */
    fun isChineseOnly(text: String?): Boolean = hasHan(text) && !hasKana(text)

    /**
     * v3.2-bate9: 曲名・アーティスト名が日本語か（ひらがな・カタカナ・漢字）。
     *
     * こちらは曲名の表記だけを見るので漢字も含める（「花」のような漢字だけの
     * 曲名も日本語の曲）。
     */
    private val JAPANESE = Regex(
        "[\\u3040-\\u309F\\u30A0-\\u30FF\\u3400-\\u4DBF\\u4E00-\\u9FFF\\uFF66-\\uFF9D]"
    )

    fun hasJapanese(text: String?): Boolean =
        !text.isNullOrBlank() && JAPANESE.containsMatchIn(text)

    /** この曲は日本語の曲か（曲名かアーティスト名に日本語が入っている）。 */
    fun isJapaneseSong(title: String, artist: String): Boolean =
        hasJapanese(title) || hasJapanese(artist)

    /**
     * v3.3-beta2: 受け取った歌詞を「この曲の歌詞」として使ってよいか。
     *
     * 日本語の曲は、英訳・ローマ字だけの歌詞（かなを含まない本文）を捨てる。
     * ただし判定に使うのは **曲名** だけにする。アーティスト名だけで日本語を
     * 判定すると、日本人アーティストの英語曲（例: `title="AKUMA！"`,
     * `artist="いよわ"`）まで英訳しか無いと誤認して、英語歌詞を表示できなく
     * なるため（本人の指摘 2026-12-13）。
     *
     * 曲名が英語なら、英語歌詞しか無くてもそのまま使う（日本語版があれば、
     * 取得時の [isJapaneseSong] の優先でかな入りのものが選ばれる）。
     */
    fun acceptsLyrics(title: String, artist: String, text: String?): Boolean {
        if (text.isNullOrBlank()) return false
        val japaneseTitle = hasJapanese(title)
        return !(japaneseTitle && !hasKana(text))
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    /** http / https だけを通す（`file:` などを叩かない）。 */
    private fun sanitize(url: String): String? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null
        return trimmed
    }

    // ------------------------------------------------------- レート制限 --//

    /** 429 / 503 は「待ってからもう一度」の対象。 */
    fun isRetryable(code: Int): Boolean = code == 429 || code == 503

    /**
     * `Retry-After` ヘッダーを待ち時間（ミリ秒）へ。
     *
     * 秒数（`120`）と HTTP 日時（`Wed, 21 Oct 2015 07:28:00 GMT`）の
     * どちらも受ける。読めないときは null（呼び出し側が [DEFAULT_RETRY_WAIT_MS]）。
     *
     * v3.2-bate14: **ここでは上限に丸めない。** サーバーが「10分後に来て」と
     * 言っているのか「5秒後に来て」と言っているのかを、呼び出し側が区別できる
     * ようにするため（[exceedsMaxWait] で判定し、超えていたら諦める）。
     *
     * @param nowMs 現在時刻（HTTP 日時との差を出すため。エポックミリ秒）
     */
    fun retryAfterMs(header: String?, nowMs: Long): Long? {
        val value = header?.trim().orEmpty()
        if (value.isEmpty()) return null
        value.toLongOrNull()?.let { seconds ->
            // v3.3.3: 極端に大きな秒数で 1_000L 倍が Long の範囲を超えて負に
            // 戻らないよう、掛ける前に上限で抑える。
            return seconds.coerceAtLeast(0L)
                .coerceAtMost(Long.MAX_VALUE / 1_000L) * 1_000L
        }
        return try {
            val format = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("GMT")
            }
            val at = format.parse(value)?.time ?: return null
            (at - nowMs).coerceAtLeast(0L)
        } catch (e: Exception) {
            null
        }
    }

    /**
     * v3.2-bate14: 待機の指示が、アプリの許容上限（[MAX_RETRY_WAIT_MS]）を
     * 超えているか。
     *
     * 超えているときは **短縮して再試行しない**（[request] が null を返して
     * 諦める）。「30秒に丸めて早すぎる再試行」は v3.2-bate13 までで廃止。
     */
    fun exceedsMaxWait(waitMs: Long): Boolean = waitMs > MAX_RETRY_WAIT_MS

    /**
     * v3.2-bate14: 実際に待つ時間（指定時間＋最大 [RETRY_JITTER_RATIO] の
     * ばらつき）。
     *
     * 「指定時間 **以上** 待つ」を守りつつ、同時に再試行が集中しないよう
     * 少しだけ散らす。[random] はテストから固定できる（0.0〜1.0）。
     */
    fun jitteredWaitMs(waitMs: Long, random: Double = Math.random()): Long {
        if (waitMs <= 0L) return 0L
        val spread = (waitMs * RETRY_JITTER_RATIO * random.coerceIn(0.0, 1.0)).toLong()
        return waitMs + spread
    }

    // ------------------------------------------------------------- LRCLIB --//

    /** v3.3.5: 長さが未設定の検索候補に足すペナルティ（日本語の劣後 5M/10M より小さい）。 */
    private const val DURATION_UNKNOWN_PENALTY = 2_000_000L

    /**
     * 検索結果（JSON 配列）から `syncedLyrics` 付きの歌詞を取る。
     *
     * v3.2-bate3: [durationMs] が分かるときは、**曲の長さがいちばん近い候補** を選ぶ。
     * 以前は配列の先頭を使っていたため、同じ曲名の別バージョン（live / remix /
     * 別アルバム）の歌詞を拾って、行のタイミングがずれることがあった。
     */
    fun parseSearchResponse(
        body: String?,
        durationMs: Long = 0L,
        title: String = "",
        artist: String = ""
    ): String? {
        if (body.isNullOrBlank()) return null
        val text = body.trim()
        if (!text.startsWith("[")) return parseResponse(text)
        // v3.2-bate9: 曲名・アーティスト名が日本語なら、歌詞本文に日本語を含む
        // 候補を **圧倒的に優先** する（ローマ字・英訳版は最後の手段）。
        val wantJapanese = isJapaneseSong(title, artist)
        return try {
            val array = JSONArray(text)
            var best: String? = null
            var bestScore = Long.MAX_VALUE
            var fallback: String? = null
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val synced = item.optString("syncedLyrics", "")
                if (synced.isBlank() || synced == "null") continue
                if (fallback == null) fallback = synced
                var score = 0L
                // v3.2-bate11: 本文は「かな」で判定する（漢字だけの中国語を
                // 日本語として選ばない）。中国語は日本語の曲ではさらに劣後。
                if (wantJapanese && !hasKana(synced)) score += 10_000_000L
                if (wantJapanese && isChineseOnly(synced)) score += 5_000_000L
                if (durationMs > 0L) {
                    val rawDuration = item.optDouble("duration", -1.0)
                    val candidate = if (rawDuration.isFinite() && rawDuration > 0.0) {
                        (rawDuration * 1000.0).toLong()
                    } else {
                        0L
                    }
                    if (candidate <= 0L) {
                        // v3.3.5: 長さが未設定の候補を continue で捨てると、全候補が
                        // 長さなしのとき先頭の歌詞（中国語のみ等）が選ばれてしまう。
                        // 残しつつ、長さの合う候補より後ろに置くペナルティだけ足す。
                        score += DURATION_UNKNOWN_PENALTY
                    } else {
                        score += kotlin.math.abs(candidate - durationMs)
                    }
                }
                if (score < bestScore) {
                    bestScore = score
                    best = synced
                }
            }
            // 長さを持つ候補が1つも無くても、日本語優先で選んだものは返す。
            best ?: fallback
        } catch (e: Exception) {
            null
        }
    }

    /**
     * レスポンス本文 → LRC テキスト。
     *
     * - `{ "syncedLyrics": "[00:12.00]…" }` → その中身
     * - `[00:12.00]…` のベタ書き → そのまま
     * - それ以外（同期歌詞なし・プレーン歌詞のみ）→ null
     */
    fun parseResponse(body: String?): String? {
        if (body.isNullOrBlank()) return null
        val text = body.trim()
        if (text.startsWith("{")) {
            val json = try {
                JSONObject(text)
            } catch (e: Exception) {
                return null
            }
            val synced = json.optString("syncedLyrics", "")
            if (synced.isNotBlank() && synced != "null") return synced
            // `lyrics` という名前で LRC を返す互換サーバーも受ける。
            val alt = json.optString("lyrics", "")
            if (alt.isNotBlank() && alt.contains("[")) return alt
            return null
        }
        return if (text.contains("[")) text else null
    }

    // ------------------------------------------------------- 表記ゆれの検索 --//

    /** `(...)` `（...）` `[...]` `【...】` の括弧書き。 */
    private val BRACKETED = Regex("[\\(\\[（【][^\\)\\]）】]*[\\)\\]）】]")

    /** `feat.` / `ft.` / `featuring` 以降。 */
    private val FEATURING = Regex("(?i)\\s+(feat\\.?|ft\\.?|featuring)\\s+.*$")

    /** ` - 副題`（スペースで区切ったハイフン以降）。 */
    private val HYPHEN_SUBTITLE = Regex("\\s+[-–—]\\s+.*$")

    /** `-Reloaded-` のような、詰めたハイフンで始まる既知の副題。 */
    private val TIGHT_SUBTITLE = Regex(
        "(?i)\\s*[-–—]\\s*(reloaded|remaster(ed)?|remaster|live|acoustic|ver\\.?|version|edit|mix|instrumental|off\\s*vocal|demo|short|extended|sped\\s*up|slowed).*$"
    )

    /**
     * v3.2-bate3: 括弧書き・feat.・副題を落とした「探しやすい名前」。
     * 空になったら元の文字列を返す（全部括弧の曲名など）。
     */
    fun cleanName(raw: String): String {
        var text = raw
        text = BRACKETED.replace(text, " ")
        text = FEATURING.replace(text, " ")
        text = HYPHEN_SUBTITLE.replace(text, " ")
        text = TIGHT_SUBTITLE.replace(text, " ")
        text = text.replace(Regex("\\s+"), " ").trim()
        text = text.trim('-', '–', '—', '・', ',', '.', '　')
        return text.ifBlank { raw.trim() }
    }

    /** 曲名とアーティスト名の両方を整える（変わっていなければ null）。 */
    fun cleanedQuery(title: String, artist: String): Pair<String, String>? {
        val t = cleanName(title)
        val a = cleanName(artist)
        return if (t != title.trim() || a != artist.trim()) t to a else null
    }

    /**
     * v3.2-bate5: 歌詞として使えるか（タイムスタンプ付きの行が1つ以上ある）。
     * クレジットだけ・メタ情報だけの応答を「取得済み」にしないための判定。
     */
    fun hasSyncedLyrics(raw: String?): Boolean =
        Lrc.parse(raw).any { it.text.isNotBlank() }
}

/**
 * v3.2-bate13: 歌詞取得のリクエストを **1本ずつ** にし、間隔をあけるための門。
 *
 * LRCLIB のドキュメントは「同時にたくさん投げない」ことを求めているので、
 *  - synchronized で直列化（並列実行しない）
 *  - 前のリクエストから [minGapMs] 以上あける
 * の2つをここだけで受け持つ。テストでは時計と sleep を差し替えられる。
 */
internal class RequestGate(
    private val minGapMs: Long,
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
    private val sleep: (Long) -> Unit = { ms -> if (ms > 0L) Thread.sleep(ms) }
) {
    private val lock = Any()

    /** 前のリクエストを **始めた** 時刻（間隔は開始どうしで測る）。 */
    private var startedAt: Long? = null

    fun <T> run(block: () -> T): T = synchronized(lock) {
        val now = clock()
        val last = startedAt
        if (last != null) {
            val wait = minGapMs - (now - last)
            if (wait > 0L) sleep(wait)
        }
        // 待ったあとの「本当の開始」を覚える（リクエスト自体の所要時間は間隔に含めない）。
        startedAt = clock()
        block()
    }
}

/**
 * v3.2: 歌詞の取得とメモリ保持。
 *
 * - キーは「曲名 + アーティスト」。同じ曲は二度取りに行かない。
 * - 取得は裏スレッド（**1本**）。終わったらウィジェットを塗り直す。
 * - 「歌詞が無かった」も覚えておく（毎回 404 を叩かない）。失敗は10分だけ記憶し、通信が戻れば次の曲でまた試す。
 *
 * v3.2-bate13: 取得先は LRCLIB のみ。ディスクには保存せず、再生中の1曲ぶん
 * だけをメモリに持つ。
 */
object LyricsRepository {

    /**
     * v3.2-bate13: 歌詞はディスクへ保存しない（本人の「一応歌詞は保存しない設定に
     * して」）。
     *
     * 以前の版が作ったディスクキャッシュ（v1 / v2 / v3）は、起動後の最初の
     * アクセスでまとめて消す。残っていても読みには使わない。
     */
    private val LEGACY_PREFS = listOf("lyric_cache", "lyric_cache_v2", "lyric_cache_v3")

    /** 歌詞が見つからなかった曲を、同じ曲のあいだだけ再試行しない時間。 */
    private const val FAIL_RETRY_MS = 10 * 60 * 1000L

    /** 1曲ぶんの取得にかける上限（これ以上は粘らない）。 */
    private const val FETCH_BUDGET_MS = 20_000L

    /**
     * v3.2-bate13: LRCLIB へは同時に1本しか投げない。
     * テスト用にも公開している。
     */
    internal fun maxConcurrentFetches(): Int = 1

    private val executor by lazy {
        java.util.concurrent.Executors.newFixedThreadPool(maxConcurrentFetches()) { runnable ->
            Thread(runnable, "lyrics-fetch").apply { isDaemon = true }
        }
    }
    private val inflight = java.util.Collections.synchronizedSet(HashSet<String>())

    /**
     * v3.2-bate13: リクエストの直列化と 300ms の間隔。
     * どのスレッドから呼ばれても同じ門を通る。
     */
    private val gate = RequestGate(LyricsSource.THROTTLE_MS)

    /**
     * いま画面に出ている曲のキー。古い曲の通信結果でウィジェットを塗り替えない
     * ためのもの。
     */
    @Volatile
    private var currentKey: String? = null

    /** v3.2-bate3: テスト用。いま取得対象になっている曲のキー。 */
    internal fun currentKeyForTest(): String? = currentKey
    private val main = Handler(Looper.getMainLooper())

    /**
     * v3.2-bate13: いま再生中の1曲ぶんだけをメモリに保持する。
     *
     * - [inMemoryKey] が「いまの曲」のキー、[inMemoryLines] がその歌詞
     *   （null = まだ取得していない、空リスト = 歌詞なし）。
     * - 曲が変わったら、次の取得で上書きし、古い曲の結果は捨てる。
     * - アプリを終了すると消える（ディスクには書かない）。
     */
    @Volatile
    private var inMemoryKey: String? = null

    @Volatile
    private var inMemoryLines: List<LyricLine>? = null

    /** 歌詞なしだった曲と時刻（同じ曲のあいだだけ、10分は再試行しない）。 */
    @Volatile
    private var failedKey: String? = null

    @Volatile
    private var failedAt: Long = 0L

    /** 旧ディスクキャッシュを消したか（プロセスごとに1回）。 */
    @Volatile
    private var legacyCleaned = false

    /**
     * v3.2-bate14: LRCLIB から 429 / 503 を受けたあと、次にリクエストしてよい
     * 時刻（0 は制限なし）。
     *
     * v3.2-bate15: **端末内の専用 SharedPreferences に Unix エポックミリ秒で保存**
     * するようにした（プロセス・端末の再起動をまたいでも効く）。
     * 保存するのはこの1つの数値だけで、歌詞本文・曲名・アーティスト名は保存しない。
     * 完全初期化（[AppState.fullReset]）でもこのファイルは消さない。
     */
    private const val COOLDOWN_PREFS = "lyrics_cooldown"
    internal const val KEY_COOLDOWN_UNTIL = "until_epoch_ms"

    // ------------------------------------------------- 再生セッションの状態 --

    /**
     * v3.2.1（最終レビュー）: 歌詞の取得セッション。**曲ごとに1つ**持つ。
     *
     * 以前はカウンターが1組だけで、曲Aの取得中に曲Bへ切り替えると、
     * 遅れて返ってきた曲Aの処理が「曲Bのカウンター」を増やし、`/api/search` を
     * 送ってしまうことがあった（曲Bの上限2回を先に使ってしまう）。
     *
     * 曲が切り替わったら前のセッションを [cancelled] にして、遅れて返ってきた
     * 応答から追加のリクエストを送らない・新しい曲の状態を書き換えない。
     * 曲名・アーティスト名は保存しない（メモリ上のセッションだけ）。
     */
    internal class FetchSession internal constructor(val key: String) {
        /** このセッションの取得・中止を一貫させるためのロック。 */
        private val slotLock = Any()

        /** この曲で実際に送った HTTP リクエストの数（最大 2）。 */
        val requests = java.util.concurrent.atomic.AtomicInteger(0)

        /** この曲で、もう取得処理を始めたか（自動の繰り返しを止める）。 */
        @Volatile
        var attempted = false

        /** この曲で 429 / 503 を受けたか（受けたら再取得しない）。 */
        @Volatile
        var rateLimited = false

        /** 直前のリクエストで 429 / 503 を受けたか。 */
        @Volatile
        var lastReplyRateLimited = false

        /** 曲が切り替わって、このセッションの追加リクエストを止めたか。 */
        @Volatile
        var cancelled = false
            private set

        /**
         * v3.2.1（追加レビュー）: このセッションの中止。
         *
         * [takeRequestSlot] と同じロックで行うので、「中止されたあとに
         * リクエストの枠を取る」ことが起きない（どちらが先かはロックの獲得順で
         * 決まり、先に枠を取った1本だけが送られる）。
         */
        fun cancel() {
            synchronized(slotLock) { cancelled = true }
        }

        /**
         * 追加のリクエストを1本送ってよいか（上限 [max] と中止を見る）。
         *
         * 枠を取ったあと [cancelled] になることはある（先に枠を取った1本は
         * 中止と同時に走っている）が、中止が先なら枠は取れない。
         */
        fun takeRequestSlot(max: Int = LyricsSource.MAX_REQUESTS_PER_SESSION): Boolean =
            synchronized(slotLock) {
                if (cancelled) return false
                val current = requests.get()
                if (current >= max) return false
                requests.set(current + 1)
                true
            }
    }

    /** 取得セッションの取得・切替を一貫させるロック（[currentKey] も同じ下で）。 */
    private val sessionLock = Any()

    /** いまの曲のセッション（曲が変わると新しいものに差し替わる）。 */
    @Volatile
    private var session: FetchSession? = null

    /**
     * 曲 [k] のセッションを取り出す。曲が変わっていれば、前のセッションを
     * 中止扱いにしてから新しいセッションを作る（戻ってきた曲も新しいセッション）。
     *
     * v3.2.1（追加レビュー）: 複数のスレッドから同時に呼ばれても、
     * セッションの差し替えと [currentKey] の更新が食い違わないようロックする。
     */
    private fun sessionFor(k: String): FetchSession {
        synchronized(sessionLock) {
            val current = session
            if (current != null && current.key == k) {
                currentKey = k
                return current
            }
            current?.cancel()
            val fresh = FetchSession(k)
            session = fresh
            currentKey = k
            return fresh
        }
    }

    private fun cooldownPrefs(context: Context) =
        context.applicationContext.getSharedPreferences(COOLDOWN_PREFS, Context.MODE_PRIVATE)

    /**
     * v3.2-bate15: クールダウンの期限（Unix エポックミリ秒）。0 なら送ってよい。
     *
     * 期限を過ぎていたら保存も消す（次からは読むだけで 0）。
     * [nowMs] はテストから渡せる（実時間に依存しない）。
     */
    internal fun cooldownUntilMs(
        context: Context,
        nowMs: Long = System.currentTimeMillis()
    ): Long {
        val store = cooldownPrefs(context)
        val until = try {
            store.getLong(KEY_COOLDOWN_UNTIL, 0L)
        } catch (t: Throwable) {
            0L
        }
        if (until <= nowMs) {
            if (until != 0L) store.edit().remove(KEY_COOLDOWN_UNTIL).apply()
            return 0L
        }
        return until
    }

    /** v3.2-bate15: クールダウンの残り（ミリ秒）。0 なら送ってよい。 */
    internal fun cooldownRemainingMs(
        context: Context,
        nowMs: Long = System.currentTimeMillis()
    ): Long = (cooldownUntilMs(context, nowMs) - nowMs).coerceAtLeast(0L)

    internal fun isCoolingDown(
        context: Context,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean = cooldownUntilMs(context, nowMs) > 0L

    /**
     * v3.2-bate14: 429 / 503 を受けたときのクールダウン開始。
     *
     * 指定された待ち時間（読めない・不正なら [LyricsSource.DEFAULT_RETRY_WAIT_MS]）
     * に、0〜30% のランダムなばらつきを足した時刻まで、新しいリクエストを送らない。
     * **上限で切り詰めない**（「30秒に丸めて早く叩き直す」はしない）。
     *
     * v3.2-bate15: 期限は **Unix エポックミリ秒の絶対時刻** で保存する（再起動でも効く）。
     */
    internal fun beginCooldown(
        context: Context,
        waitMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): Long {
        val due = nowMs + LyricsSource.jitteredWaitMs(waitMs)
        val store = cooldownPrefs(context)
        val current = try {
            store.getLong(KEY_COOLDOWN_UNTIL, 0L)
        } catch (t: Throwable) {
            0L
        }
        if (due > current) store.edit().putLong(KEY_COOLDOWN_UNTIL, due).apply()
        return maxOf(due, current)
    }

    /** v3.2: テスト用。クールダウンとセッションの状態を初期状態へ。 */
    internal fun resetCooldownForTest(context: Context) {
        cooldownPrefs(context).edit().clear().apply()
        resetSessionForTest()
    }

    /** v3.2: テスト用。曲のセッションの数え直し。 */
    internal fun resetSessionForTest() {
        synchronized(sessionLock) {
            session?.cancel()
            session = null
            currentKey = null
        }
    }

    /** v3.2: テスト用。いまの曲のセッションで送ったリクエスト数。 */
    internal fun sessionRequestCountForTest(): Int = session?.requests?.get() ?: 0

    /** v3.2.1: テスト用。曲 [k] のセッションを取り出す（曲が変われば前を中止する）。 */
    internal fun sessionForTest(k: String): FetchSession = sessionFor(k)

    /** v3.2.1: テスト用。実際の HTTP の代わりに使う関数（null なら通常の request）。 */
    @Volatile
    internal var transportForTest: ((Context, String) -> String?)? = null

    fun key(title: String, artist: String): String {
        // v3.3.5: ロケールで結果が変わらない lowercase(Locale.ROOT) に統一する。
        val raw = (title.trim().lowercase(Locale.ROOT) + "\u0000" +
            artist.trim().lowercase(Locale.ROOT)).toByteArray()
        return MessageDigest.getInstance("SHA-1").digest(raw)
            .joinToString("") { "%02x".format(it) }
    }

    /** 旧バージョンが残したディスクキャッシュを消す。 */
    private fun purgeLegacy(context: Context) {
        val app = context.applicationContext
        for (name in LEGACY_PREFS) {
            try {
                app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().apply()
            } catch (ignored: Throwable) {
                // 消せなくても、読みには使わない。
            }
        }
    }

    /**
     * 旧バージョンが残したディスクキャッシュを、プロセスごとに一度だけ消す。
     *
     * v3.2-bate14: 歌詞表示の ON / OFF に関係なく、アプリ起動時（[WidgetApp]）から
     * 必ず呼ぶ。以前は「歌詞を読むとき」だけだったため、歌詞を出さない設定の
     * 端末に古い歌詞ファイルが残り続けていた。
     */
    fun cleanLegacy(context: Context) {
        if (legacyCleaned) return
        legacyCleaned = true
        purgeLegacy(context)
    }

    /**
     * メモリに保持している歌詞。（null = まだ取りに行っていない / 失敗した）
     * 取得済みで歌詞が無い曲は、空のリストを返す（[isEmpty] で判定）。
     */
    fun cached(context: Context, title: String, artist: String): List<LyricLine>? {
        if (title.isBlank()) return null
        cleanLegacy(context)
        val k = key(title, artist)
        return if (k == inMemoryKey) inMemoryLines else null
    }

    /** いまの曲の歌詞をメモリに持っているか（空でも「取得済み」）。 */
    fun hasEntry(context: Context, title: String, artist: String): Boolean {
        if (title.isBlank()) return false
        cleanLegacy(context)
        return key(title, artist) == inMemoryKey && inMemoryLines != null
    }

    /**
     * v3.2-bate14: 歌詞 ON で、いまの曲の歌詞をまだ持っていなければ取りに行く。
     *
     * プロセスが休止・再起動すると、メモリに持っていた歌詞は消える。以前は
     * 曲が変わるまで取り直さなかったため、ウィジェットを置き直したときや
     * 端末がメモリを回収したあとに「歌詞が出ない」ままになっていた。
     * ウィジェットの onUpdate / onEnabled から呼ぶ。
     */
    fun ensure(context: Context) {
        if (!WidgetPrefs.showLyrics(context)) return
        if (lines(context) == null) maybeFetch(context)
    }

    /** 取得を始める（いまの曲の歌詞を既にメモリに持っていれば何もしない）。 */
    fun maybeFetch(context: Context, force: Boolean = false) {
        if (!WidgetPrefs.showLyrics(context)) return
        cleanLegacy(context)
        val title = NowPlaying.title
        val artist = NowPlaying.artist
        val album = NowPlaying.album
        if (title.isBlank()) return
        val k = key(title, artist)
        // v3.2.1: 曲ごとのセッション。曲が変わったら前のセッションを中止扱いにし、
        // 「試行済み」「送った回数」「429 / 503 を受けたか」はこの曲だけのものになる
        // （同じ曲に戻ってきたときも新しいセッションとして扱う）。
        val fetchSession = sessionFor(k)
        // v3.2.1（追加レビュー）: [currentKey] は [sessionFor] がロックの中で
        // セッションと一緒に更新する。ここで代入すると、別のスレッドが曲Bへ
        // 切り替えた直後に曲Aの値で上書きしてしまう。
        // 曲が変わったら、前の曲のメモリは捨てる。
        // v3.3.5: 曲切り替えと並列リクエストが重なっても壊れないよう、
        // sessionLock の中でまとめて行う。
        synchronized(sessionLock) {
            if (inMemoryKey != null && inMemoryKey != k) {
                inMemoryKey = null
                inMemoryLines = null
                failedKey = null
                failedAt = 0L
            }
        }
        // v3.2: 同じ曲の再生セッション中は、自動では同じ取得処理を繰り返さない。
        // 手動の「この曲の歌詞を取り直す」（force）だけは、まだ1回も試していないか
        // 1リクエストで終わっていて 429 / 503 も受けていないときに限り1回だけ許す
        // （合計は必ず1曲2リクエスト以内）。
        if (!force && fetchSession.attempted) return
        if (force) {
            if (hasEntry(context, title, artist)) return
            if (fetchSession.rateLimited) return
            if (fetchSession.attempted &&
                fetchSession.requests.get() >= LyricsSource.MAX_REQUESTS_PER_SESSION
            ) {
                return
            }
        }
        // クールダウン中は、別の曲でも新しい HTTP リクエストを送らない。
        if (isCoolingDown(context)) return
        if (!force && failedKey == k && SystemClock.elapsedRealtime() - failedAt < FAIL_RETRY_MS) return
        if (!inflight.add(k)) return

        fetchSession.attempted = true
        fetchSession.lastReplyRateLimited = false
        val app = context.applicationContext
        // 曲の長さは「この曲」の値を先に控える（待っている間に曲が変わっても、
        // 検索候補はこの曲の長さに近いものを選ぶ）。
        val duration = NowPlaying.durationMs
        // v3.3-beta1: 外部設定の補正ルール（ホワイトリスト命令だけ）を、検索の
        // 曲名・アーティスト名にだけ適用する。キャッシュのキーや表示は元の名前のまま。
        val (searchTitle, searchArtist) = RemoteConfigApplier.normalizeQuery(context, title, artist)
        // v3.3-beta2: 「歌詞の指定」（ラボ）にこの曲名の登録があれば、通常の検索を
        // せず、その LRCLIB トラックだけを使う（数字の ID から URL を組み立てる）。
        val pinnedId = LyricsPin.find(context, title)?.trackId
        executor.execute {
            // 曲送りが重なったとき用: メモリに残すのは「まだいまの曲」のときだけ。
            // v3.2.1: 曲が切り替わって中止されたセッションも、結果を反映しない。
            fun stale(): Boolean = currentKey != k || fetchSession.cancelled
            // セッションごとの上限。fetchLyrics は /api/get → 必要時のみ
            // /api/search の順に呼ぶので、ここで数えれば必ず2回以内に収まる。
            // 曲が切り替わったあとは、【この曲の】スロットを取れないので送らない
            // （新しい曲のカウンターに影響しない）。
            val countedFetch: (String) -> String? = { url ->
                if (!fetchSession.takeRequestSlot()) {
                    null
                } else if (fetchSession.cancelled) {
                    // 枠を取った直後に曲が切り替わった（中止された）。送らない。
                    null
                } else {
                    val body = transport(app, url)
                    // 429 / 503 でクールダウンが始まったことを、この曲のセッションにも残す。
                    if (body == null && isCoolingDown(app)) {
                        fetchSession.lastReplyRateLimited = true
                    }
                    body
                }
            }
            val text = try {
                fetchLyrics(
                    title = searchTitle,
                    artist = searchArtist,
                    album = album,
                    durationMs = duration,
                    pinnedTrackId = pinnedId,
                    // 429 / 503 を受けたら、検索フォールバックをせずに諦める。
                    abort = {
                        fetchSession.rateLimited || fetchSession.lastReplyRateLimited ||
                            fetchSession.cancelled || isCoolingDown(app)
                    }
                ) { url -> countedFetch(url) }
            } catch (e: Exception) {
                null
            }
            // 429 / 503 を受けた曲は、クールダウンが明けてもこのセッションでは
            // 自動再試行しない。
            if (fetchSession.lastReplyRateLimited || isCoolingDown(app)) {
                fetchSession.rateLimited = true
            }
            try {
                // v3.2-bate13: 日本語の曲は **かなを含む歌詞だけ** を使う。
                // 英訳・ローマ字しか無い曲は「歌詞なし」として扱う。
                // v3.3-beta2: 判定は曲名だけで行う（アーティスト名だけ日本語の
                // 英語曲＝例 `AKUMA！` / いよわ の英語歌詞まで捨てないため）。
                // 指定した曲は、日本語/英語のフィルタで弾かない（そのまま表示）。
                val lyricsText = text
                val usable = if (pinnedId != null) {
                    shouldStoreLyrics(lyricsText)
                } else {
                    LyricsSource.acceptsLyrics(title, artist, lyricsText)
                }
                if (!stale()) {
                    if (usable && lyricsText != null) {
                        inMemoryKey = k
                        inMemoryLines = Lrc.parse(lyricsText)
                        failedKey = null
                        failedAt = 0L
                    } else if (fetchSession.rateLimited || isCoolingDown(app)) {
                        // 429 / 503 で「待ってから」と言われただけ。歌詞なしで
                        // 確定させず、メモリも上書きしない。ただし同じ曲の再生
                        // セッション中は自動で取り直さない（[FetchSession.attempted]）。
                        inMemoryKey = k
                        inMemoryLines = null
                    } else {
                        // 歌詞なし。同じ曲のあいだは10分だけ再試行を止める。
                        inMemoryKey = k
                        inMemoryLines = null
                        failedKey = k
                        failedAt = SystemClock.elapsedRealtime()
                    }
                }
            } finally {
                inflight.remove(k)
            }
            // v3.2: 429 / 503 のあとの自動再試行は廃止した（同じ曲の
            // 再生セッションでは最大2リクエスト）。
            // v3.3.2: 実際の動きに合わせて書き直す。クールダウン期限（開始からの
            // 待ち時間）は保存し、**その期限が切れるまでは別の曲も含めて一切
            // 送らない**（[request] の入口で止める）。期限切れ後の次の再生
            // セッションから再開する。
            // 古い曲の通信結果で、いま鳴っている曲の歌詞を上書きしない。
            if (!stale()) main.post { WidgetUpdater.updateAllAsync(app) }
        }
    }

    /**
     * v3.2-bate13: LRCLIB だけを順に試し、最初に見つかった同期歌詞を返す。
     *
     * v3.2-bate15: リクエストは **1曲あたり最大2回** に減らした。
     *   1) /api/get（曲名・アーティスト・アルバム・長さ）
     *   2) /api/get で取れなかったときだけ /api/search を **1回**
     *      （括弧書き・feat.・副題を整理した名前が作れればそれ、
     *        変わらなければ元の曲名）
     * 429 / 503 を受けたら（[abort] が true）、検索フォールバックをせずに諦める。
     *
     * [fetch] は URL を渡すと本文（失敗は null）を返す関数。テストでは
     * URL → 本文の地図を渡して、ネットワーク無しで順番を確かめられる。
     */
    internal fun fetchLyrics(
        title: String,
        artist: String,
        album: String,
        durationMs: Long,
        fetch: (String) -> String?
    ): String? = fetchLyrics(title, artist, album, durationMs, null, { false }, fetch)

    /** v3.2-bate15: 429 / 503 で中止するかを渡せる版（テスト・実機の両方から）。 */
    internal fun fetchLyrics(
        title: String,
        artist: String,
        album: String,
        durationMs: Long,
        /** 429 / 503 を受けたか。true なら次の検索を送らない。 */
        abort: () -> Boolean,
        fetch: (String) -> String?
    ): String? = fetchLyrics(title, artist, album, durationMs, null, abort, fetch)

    /**
     * v3.3-beta2: 「歌詞の指定」があるときの取得。
     *
     * [pinnedTrackId] があれば、通常の /api/get・/api/search は送らず、
     * `https://lrclib.net/api/get/{id}` だけを1回叩く（外部 URL は受け付けない）。
     * 取得した歌詞は日本語/英語のフィルタを通さず、そのまま返す。
     */
    internal fun fetchLyrics(
        title: String,
        artist: String,
        album: String,
        durationMs: Long,
        pinnedTrackId: Long?,
        /** 429 / 503 を受けたか。true なら次の検索を送らない。 */
        abort: () -> Boolean,
        fetch: (String) -> String?
    ): String? {
        if (title.isBlank()) return null
        if (pinnedTrackId != null) {
            if (abort()) return null
            val url = LyricsPin.apiUrl(pinnedTrackId)
            return fetch(url)?.let { LyricsSource.parseResponse(it) }
        }
        val deadline = SystemClock.elapsedRealtime() + FETCH_BUDGET_MS
        fun outOfTime() = SystemClock.elapsedRealtime() > deadline
        fun valid(text: String?): String? =
            if (LyricsSource.hasSyncedLyrics(text)) text else null

        // v3.2-bate9: 曲名かアーティスト名が日本語なら、**本文にかなを含む
        // 候補が見つかるまで** 探し続ける。ローマ字・英訳版は
        // 「日本語のものが1つも無かったとき」だけ使う（実機の「ラブソングが
        // 歌えない」で Suwaipu sa reru … がヒットしていた問題）。
        //
        // v3.3-beta2: 「かな入りの歌詞を必須にするか」は **曲名** だけで決める
        // （[LyricsSource.acceptsLyrics] と同じ基準）。アーティスト名だけで
        // 判定すると、日本人アーティストの英語曲（例 `AKUMA！` / いよわ）の
        // 英語歌詞まで捨ててしまう。
        val wantsKana = LyricsSource.hasJapanese(title)
        var fallback: String? = null
        /**
         * 使える歌詞なら返す。かな入りの歌詞を探している最中に、かなを含まない
         * 候補が来たら、とっておいて次へ進む（最後まで見つからなければ使わない）。
         */
        fun accept(text: String?): String? {
            val hit = valid(text) ?: return null
            if (!wantsKana) return hit
            // v3.2-bate11: 本文のかなで判定する。漢字だけの中国語の歌詞は、
            // 日本語の曲には使わない（次の候補を探す）。
            if (LyricsSource.hasKana(hit)) return hit
            if (LyricsSource.isChineseOnly(hit)) return null
            if (fallback == null) fallback = hit
            return null
        }

        // 1回目: /api/get（曲名・アーティスト・アルバム・長さ）。
        val getUrl = LyricsSource.lrclibGetUrl(
            title = title, artist = artist, album = album, durationMs = durationMs
        )
        if (getUrl != null && !outOfTime()) {
            accept(fetch(getUrl)?.let { LyricsSource.parseResponse(it) })?.let { return it }
            // v3.2-bate15: 429 / 503 は「待ってから」と言われている。
            // すぐ別のエンドポイントを叩かず、この曲はここで諦める。
            if (abort()) return null
        }

        // 2回目（最後）: /api/search を1回だけ。整理した名前があればそれを使う。
        if (!outOfTime() && !abort()) {
            val cleaned = LyricsSource.cleanedQuery(title, artist)
            val searchTitle = cleaned?.first ?: title
            val searchArtist = cleaned?.second ?: artist
            val searchUrl = LyricsSource.lrclibSearchUrl(title = searchTitle, artist = searchArtist)
            if (searchUrl != null) {
                accept(
                    fetch(searchUrl)?.let {
                        LyricsSource.parseSearchResponse(it, durationMs, title, artist)
                    }
                )?.let { return it }
            }
        }

        // v3.2-bate13: 日本語の曲名の曲では、かなを含む歌詞が見つからなければ
        // 英訳・ローマ字の fallback を返さない（歌詞なし扱い）。
        // v3.3-beta2: 曲名が英語の曲は、ここでも英語歌詞を返す（null にしない）。
        return if (wantsKana) null else fallback
    }

    /** テスト用: メモリと「旧キャッシュを消したか」の印を初期状態へ戻す。 */
    internal fun resetForTest() {
        inMemoryKey = null
        inMemoryLines = null
        failedKey = null
        failedAt = 0L
        currentKey = null
        legacyCleaned = false
        transportForTest = null
        resetSessionForTest()
    }

    /**
     * v3.2-bate13: 完全初期化用。メモリの歌詞と、旧バージョンが残した
     * ディスクキャッシュをすべて消す。次に歌詞を ON にしたとき、もう一度
     * 取りに行く。
     */
    fun clearCache(context: Context) {
        purgeLegacy(context)
        inMemoryKey = null
        inMemoryLines = null
        failedKey = null
        failedAt = 0L
        currentKey = null
        resetSessionForTest()
    }

    /**
     * v3.2-bate3: 取得結果を「取得済み」として保存してよいか。
     * 空・空白だけの応答は保存しない（永久キャッシュ防止）。テスト用にも公開。
     */
    internal fun shouldStoreLyrics(text: String?): Boolean = !text.isNullOrBlank()

    /**
     * 歌詞をメモリに置く（ディスクには書かない）。
     *
     * 取得処理と、プレビュー・テストの下ごしらえが使う。次に曲が変わると
     * 上書き・破棄される。歌詞が無ければ空文字で「取得済み」を表す。
     */
    fun save(context: Context, title: String, artist: String, lrc: String?) {
        cleanLegacy(context)
        val k = key(title, artist)
        inMemoryKey = k
        inMemoryLines = Lrc.parse(lrc.orEmpty())
        if (!lrc.isNullOrBlank()) {
            failedKey = null
            failedAt = 0L
        }
    }

    /**
     * v3.2-bate2: いまの曲の歌詞（パース済み）。無い／取得前は null。
     *
     * v3.2-bate13: ディスクには書かず、再生中の1曲ぶんだけをメモリに持つ。
     * 曲が変われば前の曲の歌詞は使わない。
     */
    fun lines(context: Context): List<LyricLine>? {
        val title = NowPlaying.title
        if (title.isBlank()) return null
        cleanLegacy(context)
        val k = key(title, artist = NowPlaying.artist)
        return if (k == inMemoryKey) inMemoryLines else null
    }

    /**
     * v3.2-bate2: いまの曲の歌詞で「位置 → 行」に効くオフセット（ミリ秒）。
     *
     * 「タイミング微調整」は ＋ で歌詞が遅く（後から）、− で早く出る。
     * 行を選ぶ位置を `再生位置 − オフセット` で見ることで、＋ のときに
     * 同じ行が遅れて切り替わる。
     */
    fun offsetMs(context: Context): Long = WidgetPrefs.lyricOffsetMs(context)

    private fun lyricPosition(context: Context): Long =
        (NowPlaying.positionNow() - offsetMs(context)).coerceAtLeast(0L)

    /**
     * v3.2-bate2: いま出ている行を見分けるための短いキー。
     * 曲・オフセット・行番号を含むので、行が変わった瞬間だけ反応できる。
     * 歌詞が無いときは null（何も起きない）。
     */
    fun lineKey(context: Context): String? {
        val lines = lines(context) ?: return null
        if (lines.isEmpty()) return null
        val position = lyricPosition(context)
        val index = Lrc.indexAt(lines, position)
        // v3.2.1: 間奏（・・・）に入った瞬間も「行が変わった」とみなす。
        // ここが変わらないと、間奏の表示に切り替わってもウィジェットが塗り直されない。
        val interlude = WidgetPrefs.interludeDetection(context) &&
            Lrc.isInterlude(
                lines,
                index,
                position,
                // v3.3.5: 外部設定のしきい値を currentWindow() と同じく渡す。
                RemoteConfigApplier.lyricsTiming(context)
            )
        return NowPlaying.title + "\u0000" + NowPlaying.artist + "\u0000" + index +
            (if (interlude) "\u0000i" else "")
    }

    /** いまの曲の表示用3行。歌詞が無ければ null。 */
    fun currentWindow(context: Context, shown: Int = 3): LyricWindow? {
        if (!WidgetPrefs.showLyrics(context)) return null
        val lines = lines(context) ?: return null
        if (lines.isEmpty()) return null
        return Lrc.window(
            lines,
            lyricPosition(context),
            shown,
            // v3.2.1: 設定 > その他 > ラボ「間奏を自動検知する」。
            WidgetPrefs.interludeDetection(context),
            // v3.3-beta1: 外部設定のしきい値（OFF・未取得なら既定値）。
            RemoteConfigApplier.lyricsTiming(context)
        )
    }

    /** 1回ぶんの応答（v3.2-bate15: テストからも作れるよう internal）。 */
    internal data class Reply(val code: Int, val body: String?, val retryAfter: String?)

    /**
     * v3.2.1（追加レビュー）: 読み込み結果を「使える本文か」に直す。
     *
     * 上限で切れた（[SafeInput.ReadResult.Ok.truncated]）本文は、途中で
     * 終わった JSON・不完全な歌詞なので **使わない**（null）。読み込みエラーも null。
     */
    internal fun lyricsBodyOrNull(read: SafeInput.ReadResult): String? = when (read) {
        is SafeInput.ReadResult.Ok -> if (read.truncated) null else read.text
        is SafeInput.ReadResult.Failed -> null
    }

    /**
     * v3.2-bate13: LRCLIB への1リクエスト。
     *
     * - `User-Agent` はアプリ名・バージョン・プロジェクトURL（公式の作法）
     * - v3.2-bate15: `Lrclib-App-Id` は [LyricsSource.appIdHeader] が非 null の
     *   ときだけ送る（未登録なら送らない）。`Lrclib-Api-Key` は送らない。
     * - 429 / 503 は `Retry-After` の秒数（または日時）を読み、
     *   **待ち時間をクールダウンとして記録して、この場では諦める**。
     *   スレッドを寝かせない（ウィジェットの更新を止めない）。v3.2 では同じ曲の
     *   再生セッション中の自動再試行を行わない（[LyricsRepository] の
     *   `FetchSession.attempted` / `FetchSession.rateLimited`）。クールダウン中は別の曲でも
     *   送らない。上限（30秒）を超える指示も切り詰めない。
     * - 例外はすべて握って null（ウィジェットを絶対に落とさない）
     *
     * @param nowMs テスト用の現在時刻（クールダウンの保存はエポックミリ秒）
     * @param sender 実際の HTTP（テストでは差し替える）
     */
    internal fun request(
        context: Context,
        url: String,
        nowMs: Long = System.currentTimeMillis(),
        sender: (String) -> Reply? = ::send
    ): String? {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return null
        // クールダウン中は、そもそも送らない（曲が変わっても遮断する）。
        if (isCoolingDown(context, nowMs)) return null
        val reply = try {
            gate.run { sender(url) }
        } catch (e: Exception) {
            null
        } ?: return null
        if (reply.code in 200..299) return reply.body
        if (!LyricsSource.isRetryable(reply.code)) return null
        // 429 / 503 を受けたら、クールダウンを記録してこの取得は諦める。
        // どの曲のセッションかはこの関数からは分からないので、呼び出し側
        // （[LyricsRepository.maybeFetch] の abort）がクールダウンを見て止める。
        // 429 / 503: 指定された待ち時間（読めないときは保守的に1秒）で
        // クールダウンを開始し、この取得はいったん諦める。
        val wait = LyricsSource.retryAfterMs(reply.retryAfter, nowMs)
            ?: LyricsSource.DEFAULT_RETRY_WAIT_MS
        beginCooldown(context, wait, nowMs)
        return null
    }

    /**
     * 実際の送信。テストでは [transportForTest] に差し替えられる。
     * スロットリング・クールダウン・429/503 の扱いは [request] のまま。
     */
    private fun transport(context: Context, url: String): String? =
        transportForTest?.invoke(context, url) ?: request(context, url)

    /** 1回だけ投げる（リトライ・スロットリングは [request] が受け持つ）。 */
    private fun send(url: String): Reply? {
        var currentUrl = url
        // v3.3.5: リダイレクトは同じホストの HTTPS だけ最大3回まで追う
        // （別ホストへヘッダーを運ばない）。
        for (hop in 0..3) {
            val connection = try {
                URL(currentUrl).openConnection() as? HttpURLConnection
            } catch (e: Exception) {
                null
            } ?: return null
            try {
                connection.connectTimeout = 4_000
                connection.readTimeout = 5_000
                connection.requestMethod = "GET"
                connection.instanceFollowRedirects = false
                // v3.2-bate13: LRCLIB 公式の作法（アプリ名・バージョン・URL）。
                connection.setRequestProperty("User-Agent", LyricsSource.userAgent())
                // v3.2-bate15: 正式登録のアプリ ID（未設定なら送らない）。
                // `Lrclib-Api-Key` は送らない（APK・ソースに埋め込まない）。
                LyricsSource.appIdHeader()?.let { connection.setRequestProperty("Lrclib-App-Id", it) }
                connection.setRequestProperty("Accept", "application/json, text/plain, */*")
                val code = connection.responseCode
                if (code in 300..399) {
                    val next = allowedRedirect(currentUrl, connection.getHeaderField("Location"))
                    if (next == null) {
                        return Reply(code, null, connection.getHeaderField("Retry-After"))
                    }
                    currentUrl = next
                    continue
                }
                val body = if (code in 200..299) {
                    // v3.2: 応答が異常に大きくてもメモリを使い切らない（上限つき）。
                    // v3.2.1: 読み込みに失敗した応答は「歌詞無し」にせず、失敗として
                    // 扱う（不完全な本文を正常取得と誤認しない）。
                    when (
                        val read = connection.inputStream.bufferedReader().use {
                            SafeInput.read(it, SafeInput.MAX_LYRICS_CHARS)
                        }
                    ) {
                        // v3.2.1（追加レビュー）: 上限で切れた応答は「不完全な歌詞」で
                        // あり、正常に取れた本文ではない。取得失敗（null）にする。
                        is SafeInput.ReadResult.Ok -> lyricsBodyOrNull(read)
                        is SafeInput.ReadResult.Failed -> return null
                    }
                } else {
                    null
                }
                return Reply(code, body, connection.getHeaderField("Retry-After"))
            } catch (e: Exception) {
                return null
            } finally {
                try {
                    connection.disconnect()
                } catch (ignored: Throwable) {
                    // 切断できなくても結果は変わらない。
                }
            }
        }
        return null
    }

    /** v3.3.5: リダイレクト先が同じホストの HTTPS のときだけ返す。 */
    private fun allowedRedirect(fromUrl: String, location: String?): String? {
        if (location.isNullOrBlank()) return null
        return try {
            val from = URL(fromUrl)
            val next = URL(from, location)
            if (next.protocol != "https") return null
            if (!next.host.equals(from.host, ignoreCase = true)) return null
            next.toString()
        } catch (e: Exception) {
            null
        }
    }
}
