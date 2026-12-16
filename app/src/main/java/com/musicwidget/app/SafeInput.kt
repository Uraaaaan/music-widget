package com.musicwidget.app

import java.io.Reader
import java.net.URI
import java.util.Locale

/**
 * v3.2: 外部から来たデータを、アプリを壊さない大きさ・形に整えるための小さな道具。
 *
 * 過剰な暗号化や独自の認証を足すためではなく、
 *  - 通信の応答が異常に大きいときにメモリを使い切らない（サイズ上限）
 *  - 外部URLを無条件に開かない（https と決めたホストだけ）
 *  - 画面に出す文字列を暴走させない（長さ上限）
 * の3点だけを受け持つ。
 */
internal object SafeInput {

    /** LRCLIB の応答の上限（文字数）。歌詞1曲ぶんには十分な余裕がある。 */
    const val MAX_LYRICS_CHARS = 512 * 1024

    /** GitHub Releases の応答の上限（文字数）。 */
    const val MAX_RELEASE_CHARS = 256 * 1024

    /** リリースノートとして画面・通知に載せる最大文字数。 */
    const val MAX_RELEASE_BODY_CHARS = 64 * 1024

    /** 診断情報として画面に出す最大文字数。 */
    const val MAX_CRASH_CHARS = 64 * 1024

    /**
     * v3.2.1（最終レビュー）: 読み込みの結果。
     *
     * 「上限で切れた」と「読み込みに失敗した」を区別する。以前はどちらも
     * 例外を握って短い文字列を返していたため、壊れた JSON や途中で切れた歌詞を
     * 「正常に取れた（中身が無いだけ）」と誤認することがあった。
     */
    sealed class ReadResult {
        /** 読めた本文。[truncated] は上限に達して残りを捨てたか。 */
        data class Ok(val text: String, val truncated: Boolean) : ReadResult()

        /** 読み込みに失敗した（通信の切断・文字コードの異常など）。 */
        data class Failed(val error: Throwable) : ReadResult()
    }

    /**
     * 上限 [maxChars] まで読む。結果は [ReadResult] で返す。
     *
     * - 読み込み中の例外（`IOException` など）は [ReadResult.Failed]。
     * - `OutOfMemoryError` などの **[Error] は握りつぶさない**（アプリの状態が
     *   壊れている可能性があるので、そのまま上へ返す）。
     * - 上限に達したらそこで読み込みをやめる（残りは読まない）。
     */
    fun read(reader: Reader, maxChars: Int): ReadResult {
        if (maxChars <= 0) return ReadResult.Ok("", true)
        val buffer = CharArray(8 * 1024)
        val out = StringBuilder(minOf(maxChars, 8 * 1024))
        var total = 0
        while (true) {
            val room = maxChars - total
            if (room <= 0) {
                // 上限に達した。まだ続きがあるかを1文字だけ確かめる
                // （ちょうど上限で終わっていたら truncated は false）。
                val extra = try {
                    reader.read()
                } catch (e: Exception) {
                    return ReadResult.Failed(e)
                }
                return ReadResult.Ok(out.toString(), extra >= 0)
            }
            val read = try {
                reader.read(buffer)
            } catch (e: Exception) {
                return ReadResult.Failed(e)
            }
            // VirtualMachineError / LinkageError などの [Error] はここに入らず、
            // 握りつぶさずに上へ返る。
            if (read <= 0) break
            val take = minOf(read, room)
            out.append(buffer, 0, take)
            total += take
            // v3.2.1（追加レビュー）: 1回の read が上限より多く返した場合、
            // 残りは捨てている。その時点で「上限で切れた」と分かる（次の
            // `read()` で確かめると、捨てた分を読み飛ばして EOF に見える）。
            if (take < read) return ReadResult.Ok(out.toString(), true)
        }
        return ReadResult.Ok(out.toString(), false)
    }

    /**
     * 上限 [maxChars] まで読んだ本文（後方互換）。
     *
     * 失敗を「空の本文」と区別したい呼び出し側は [read] を使う。
     */
    fun readLimited(reader: Reader, maxChars: Int): String =
        when (val result = read(reader, maxChars)) {
            is ReadResult.Ok -> result.text
            is ReadResult.Failed -> ""
        }

    /** IPv4 アドレスの直指定（数字とドットだけのホスト）。 */
    private val IPV4_OR_NUMERIC = Regex("^[0-9.]+$")

    /**
     * 外部ブラウザで開いてよいURLか。
     *
     * v3.3.1: 許可リストを増やすにあたって、検査をより厳密にした:
     *  - `https` だけ（平文の `http` は開かない）
     *  - 利用者情報（`user:pass@`）なし
     *  - ポートは省略か 443 だけ（`:8443` などを開かない）
     *  - IP アドレスの直指定（IPv4・IPv6）を拒否
     *  - ホスト名は小文字に正規化してから、許可リストと完全一致（サブドメイン不可）
     *  - 空白・制御文字・バックスラッシュを含むものは拒否
     *
     * 許可しなかったときは null を返す。呼び出し側は決め打ちのURLへ落とす。
     */
    fun safeHttpsUrl(raw: String?, allowedHosts: Set<String>): String? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        if (text.any { it.isWhitespace() || it.isISOControl() }) return null
        if (text.contains('\\')) return null
        return try {
            val uri = URI(text)
            if (!uri.isAbsolute || uri.isOpaque) return null
            if (!uri.scheme.equals("https", ignoreCase = true)) return null
            if (uri.rawUserInfo != null) return null
            val port = uri.port
            if (port != -1 && port != 443) return null
            val host = uri.host?.lowercase(Locale.ROOT) ?: return null
            if (isIpLiteral(host)) return null
            val allowed = allowedHosts.mapTo(HashSet()) { it.trim().lowercase(Locale.ROOT) }
            if (host !in allowed) return null
            val authority = uri.rawAuthority ?: return null
            if (authority.contains('@') || authority.contains('\\')) return null
            text
        } catch (t: Throwable) {
            null
        }
    }

    /** v3.3.1: ホストが IP アドレスの直指定か。 */
    internal fun isIpLiteral(host: String): Boolean {
        val h = host.lowercase(Locale.ROOT)
        if (h.contains(':')) return true           // IPv6（[::1] を含む）
        if (h.startsWith("[") || h.endsWith("]")) return true
        return IPV4_OR_NUMERIC.matches(h) && h.contains('.')
    }
}
