package com.musicwidget.app

import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/**
 * v3.3-beta1: 外部設定の取得（通信だけを受け持つ）。
 *
 *  - **HTTPS のみ**（平文へのフォールバックなし）。
 *  - **GET のみ**（POST / PUT / DELETE は使わない）。
 *  - 取得先は APK 側で固定（[CONFIG_URL] / [SIGNATURE_URL]）。JSON から
 *    URL を指定する仕組みは無い。
 *  - リダイレクトは手動で最大 [MAX_REDIRECTS] 回。各ホップで「https」と
 *    [ALLOWED_HOSTS]・パスの前置きを検証する。
 *  - サイズは Content-Length があれば先に、無くても読みながら計測し、
 *    上限を超えたら中断する。
 *  - Cookie・認証ヘッダー・端末固有の値は付けない（User-Agent はアプリ名と
 *    バージョン程度）。
 *  - 取得するのは設定データ（config.json）とその署名（config.sig）だけ。
 *    実行コード（DEX / APK / JAR / JS / スクリプト / XML レイアウト）は取得しない。
 */
object RemoteConfigRepository {

    private const val TAG = "RemoteConfig"

    /** 設定データの取得先（固定）。 */
    const val CONFIG_URL =
        "https://raw.githubusercontent.com/Uraaaaan/music-widget/main/remote-config/config.json"

    /** 署名の取得先（固定）。 */
    const val SIGNATURE_URL =
        "https://raw.githubusercontent.com/Uraaaaan/music-widget/main/remote-config/config.sig"

    /** 合計 256KB を上限の目安にする（JSON 本体）。 */
    const val MAX_CONFIG_BYTES = 256 * 1024

    /** 署名ファイルの上限。 */
    const val MAX_SIGNATURE_BYTES = 2048

    const val CONNECT_TIMEOUT_MS = 8_000
    const val READ_TIMEOUT_MS = 8_000

    const val MAX_REDIRECTS = 3

    /** リダイレクト先として許可する GitHub 関連ホスト。 */
    val ALLOWED_HOSTS = setOf(
        "raw.githubusercontent.com",
        "github.com",
        "objects.githubusercontent.com"
    )

    /** 許可するパスの前置き（このリポジトリの配信ファイルだけ）。 */
    const val ALLOWED_PATH_PREFIX = "/Uraaaaan/music-widget/"

    /** 1回の取得結果。 */
    data class FetchResult(
        val ok: Boolean,
        val status: String,
        val bytes: ByteArray? = null,
        val finalUrl: String? = null
    )

    /** config と sig の組。 */
    data class PairResult(
        val config: ByteArray?,
        val signature: String?,
        val status: String
    ) {
        val ok: Boolean get() = config != null && signature != null
    }

    /** 取得を差し替えられるようにする（テストは偽の Fetcher を渡す）。 */
    interface Fetcher {
        fun get(url: String, maxBytes: Int): FetchResult
    }

    fun defaultFetcher(): Fetcher = HttpFetcher()

    /** 固定 URL から config.json と config.sig を取得する。 */
    fun fetchBoth(fetcher: Fetcher = defaultFetcher()): PairResult {
        val config = try {
            fetcher.get(CONFIG_URL, MAX_CONFIG_BYTES)
        } catch (t: Throwable) {
            Log.i(TAG, "config fetch failed: ${t.javaClass.simpleName}")
            FetchResult(false, RemoteConfigStatus.FETCH_FAILED)
        }
        if (!config.ok || config.bytes == null) {
            return PairResult(null, null, config.status)
        }
        val signature = try {
            fetcher.get(SIGNATURE_URL, MAX_SIGNATURE_BYTES)
        } catch (t: Throwable) {
            Log.i(TAG, "signature fetch failed: ${t.javaClass.simpleName}")
            FetchResult(false, RemoteConfigStatus.FETCH_FAILED)
        }
        if (!signature.ok || signature.bytes == null) {
            return PairResult(null, null, signature.status)
        }
        if (signature.bytes.size > MAX_SIGNATURE_BYTES) {
            return PairResult(null, null, RemoteConfigStatus.TOO_LARGE)
        }
        val text = try {
            String(signature.bytes, Charsets.UTF_8)
        } catch (t: Throwable) {
            return PairResult(null, null, RemoteConfigStatus.FETCH_FAILED)
        }
        return PairResult(config.bytes, text, RemoteConfigStatus.OK)
    }

    /**
     * 取得先として許可できる URL か。
     *
     *  - https であること（http・file・content などは不可）
     *  - ホストが [ALLOWED_HOSTS] のどれか
     *  - ポートが省略または 443（HTTPS の標準ポート）であること
     *  - パスを正規化（`..` の除去）したうえで [ALLOWED_PATH_PREFIX] で始まる
     *  - userinfo（`user@host`）を含まない
     *
     * v3.3.3: `URI.normalize()` で `..` を解決してから判定する（以前は
     * `/Uraaaaan/music-widget/a/../../evil` のようなパスを通していた）。
     * ポートも -1（指定なし）か 443 だけを許可する。
     */
    fun allowedUrl(url: String): Boolean {
        val parsed = try {
            URI(url).normalize()
        } catch (t: Throwable) {
            return false
        }
        if (!parsed.isAbsolute) return false
        if (!"https".equals(parsed.scheme, ignoreCase = true)) return false
        if (parsed.rawUserInfo != null) return false
        val host = parsed.host?.lowercase() ?: return false
        if (!ALLOWED_HOSTS.contains(host)) return false
        val port = parsed.port
        if (port != -1 && port != 443) return false
        val path = parsed.rawPath ?: return false
        // v3.3.2: `startsWith("/Uraaaaan/music-widget")` のような緩い前置きは使わない。
        // `/Uraaaaan/music-widget-anything/...` も通ってしまうため、配信ファイルの
        // 置かれているパス（[ALLOWED_PATH_PREFIX]）だけを許可する。
        return path.startsWith(ALLOWED_PATH_PREFIX)
    }

    /** 実際の HTTPS GET。リダイレクト・サイズ上限つき。 */
    class HttpFetcher(
        private val userAgent: String = "MusicWidget-Android/${BuildConfig.VERSION_NAME} " +
            "(https://github.com/Uraaaaan/music-widget)"
    ) : Fetcher {

        override fun get(url: String, maxBytes: Int): FetchResult {
            if (!allowedUrl(url)) return FetchResult(false, RemoteConfigStatus.FETCH_FAILED)
            var current = url
            var hops = 0
            while (hops <= MAX_REDIRECTS) {
                val connection = try {
                    (URL(current).openConnection() as HttpURLConnection)
                } catch (t: Throwable) {
                    return FetchResult(false, RemoteConfigStatus.FETCH_FAILED)
                }
                try {
                    connection.requestMethod = "GET"
                    connection.instanceFollowRedirects = false
                    connection.useCaches = false
                    connection.connectTimeout = CONNECT_TIMEOUT_MS
                    connection.readTimeout = READ_TIMEOUT_MS
                    connection.setRequestProperty("User-Agent", userAgent)
                    connection.setRequestProperty("Accept", "application/json, text/plain")
                    val code = connection.responseCode
                    if (code == HttpURLConnection.HTTP_OK) {
                        val length = connection.contentLengthLong
                        if (length > maxBytes) {
                            return FetchResult(false, RemoteConfigStatus.TOO_LARGE)
                        }
                        val stream = connection.inputStream
                        val bytes = readLimited(stream, maxBytes)
                            ?: return FetchResult(false, RemoteConfigStatus.TOO_LARGE)
                        return FetchResult(true, RemoteConfigStatus.OK, bytes, current)
                    }
                    if (code in REDIRECT_CODES) {
                        val location = connection.getHeaderField("Location")
                            ?: return FetchResult(false, RemoteConfigStatus.FETCH_FAILED)
                        val next = URL(URL(current), location).toString()
                        if (!allowedUrl(next)) {
                            return FetchResult(false, RemoteConfigStatus.FETCH_FAILED)
                        }
                        current = next
                        hops++
                        continue
                    }
                    Log.i(TAG, "remote config HTTP $code")
                    return FetchResult(false, RemoteConfigStatus.FETCH_FAILED)
                } catch (t: Throwable) {
                    Log.i(TAG, "remote config io: ${t.javaClass.simpleName}")
                    return FetchResult(false, RemoteConfigStatus.FETCH_FAILED)
                } finally {
                    connection.disconnect()
                }
            }
            return FetchResult(false, RemoteConfigStatus.FETCH_FAILED)
        }

        /**
         * 読みながらサイズを数える（Content-Length が無い応答でも上限で中断する）。
         * 上限を超えたら null。
         */
        private fun readLimited(stream: InputStream, maxBytes: Int): ByteArray? {
            stream.use {
                val out = ByteArrayOutputStream(8 * 1024)
                val buffer = ByteArray(8 * 1024)
                var total = 0
                while (true) {
                    val read = it.read(buffer)
                    if (read <= 0) break
                    total += read
                    if (total > maxBytes) return null
                    out.write(buffer, 0, read)
                }
                return out.toByteArray()
            }
        }

        private val REDIRECT_CODES = setOf(
            HttpURLConnection.HTTP_MOVED_PERM,
            HttpURLConnection.HTTP_MOVED_TEMP,
            HttpURLConnection.HTTP_SEE_OTHER,
            307, 308
        )
    }
}
