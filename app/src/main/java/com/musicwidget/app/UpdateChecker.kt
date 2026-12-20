package com.musicwidget.app

import android.os.Build
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * v3.1.2: 見つかった新しい版。
 *
 * @param tagName リリースのタグ（例: `v3.1.3`）
 * @param versionName タグから `v` を外した版番号（例: `3.1.3`）
 * @param body リリースノート（Markdown のまま）
 * @param htmlUrl リリースページ（「GitHub を開く」で開く先）
 */
data class UpdateInfo(
    val tagName: String,
    val versionName: String,
    val body: String,
    val htmlUrl: String,
    /**
     * v3.3.6: リリースの `.apk` アセットの直リンク（`browser_download_url`）。
     * 取得できなかった・安全でない URL のときは null（[htmlUrl] へフォールバックする）。
     */
    val apkUrl: String? = null
)

/**
 * 1回の確認の結果。
 *
 * [info] が入るのは「いまより新しい版があった」ときだけ。
 * [failed] は「通信できなかった・リポジトリを読めなかった」ことを表す
 * （新しい版が無いこととは区別する。画面の文言を変えるため）。
 */
data class UpdateCheckResult(val info: UpdateInfo?, val failed: Boolean) {
    companion object {
        val UP_TO_DATE = UpdateCheckResult(null, false)
        val FAILED = UpdateCheckResult(null, true)
    }
}

/**
 * v3.1.2: 最新版チェック。
 *
 * GitHub Releases の `releases/latest` を裏のスレッドから1回だけ読み、
 * `tag_name`（例: `v3.1.3`）をいまの `versionName`（例: `3.1.2`）と
 * 数値で比べて、新しいときだけ [UpdateInfo] を返す。
 *
 *  - 端末から出るのは「最新版はどれか」を聞く GET だけ。曲名・設定などは
 *    一切送らない（送るものがない）。
 *  - connect / read のタイムアウトは 4 秒。圏外・機内モード・GitHub の
 *    障害・レート制限・非公開リポジトリ（404）は、すべて静かに
 *    「確認できなかった」として握りつぶす（アプリの起動や表示は止めない）。
 *  - 通信はアプリ起動時に一度と、右上のチップから手動で確認したときだけ。
 */
object UpdateChecker {

    /**
     * v3.1.3: GitHub のユーザー名が変わった（旧: `-629` 付きの名前）ので、
     * 問い合わせ先も新しいオーナー名 `Uraaaaan` に合わせる（旧URLは
     * リダイレクトされるが、リダイレクトに頼らず直接の宛先にしておく）。
     *
     * v3.2-bate14: 公開用のリポジトリ `Uraaaaan/music-widget` に統一した。
     * 更新確認・最新リリースの取得・ダイアログのリンク先は、すべてこの1か所から
     * 組み立てる（旧リポジトリ名は実行コードのどこにも残さない）。
     */
    const val REPO = "Uraaaaan/music-widget"
    const val API_URL = "https://api.github.com/repos/$REPO/releases/latest"
    /**
     * v3.3-beta1: ベータ版チャネルの取得先。
     *
     * 「設定 > その他 > ラボ > ベータ版にする」が ON のときだけ、最新1件ではなく
     * 一覧（新しい順・最大10件）を読み、`draft == false` のリリース
     * （`prerelease == true` を含む）から、いまより新しい最新版を選ぶ。
     * OFF のときは従来どおり [API_URL]（安定版のみ）だけを使う。
     */
    const val RELEASES_LIST_URL = "https://api.github.com/repos/$REPO/releases?per_page=10"
    /** リリース一覧（`html_url` が空のときの落とし先）。 */
    const val RELEASES_URL = "https://github.com/$REPO/releases"
    const val USER_AGENT = "MusicWidget-Android"

    private const val TIMEOUT_MS = 4_000
    private const val TAG = "UpdateChecker"

    /**
     * いまの版より新しいリリースがあるか調べる。通信はここだけで行う。
     *
     * @param betaChannel true なら [RELEASES_LIST_URL] の一覧からプレリリースも
     *   含めて新しい版を探す（「ラボ > ベータ版にする」が ON のとき）。
     *   false は従来どおり `releases/latest`（安定版）だけ。
     */
    fun check(
        currentVersion: String = BuildConfig.VERSION_NAME,
        betaChannel: Boolean = false
    ): UpdateCheckResult {
        val url = if (betaChannel) RELEASES_LIST_URL else API_URL
        DiagnosticLog.add("update", "check start current=$currentVersion beta=$betaChannel")
        val json = try {
            fetch(url)
        } catch (t: Throwable) {
            Log.i(TAG, "release unavailable: ${t.javaClass.simpleName}")
            DiagnosticLog.add("update", "check failed: ${t.javaClass.simpleName}")
            return UpdateCheckResult.FAILED
        }
        val result = if (betaChannel) {
            checkFromList(json, currentVersion)
        } else {
            checkFromJson(json, currentVersion)
        }
        // v3.3.6: 診断ログ（公開情報のタグ・版・強制アップデート判定だけ。利用者データなし）。
        when {
            result.failed -> DiagnosticLog.add("update", "check result=failed")
            result.info != null -> {
                val info = result.info
                val force = forceRequired(info.body, currentVersion)
                val apk = if (info.apkUrl != null) "yes" else "no"
                DiagnosticLog.add(
                    "update",
                    "check result=update tag=${info.tagName} version=${info.versionName} " +
                        "current=$currentVersion force=$force apkUrl=$apk"
                )
            }
            else -> DiagnosticLog.add("update", "check result=upToDate current=$currentVersion")
        }
        return result
    }

    /**
     * v3.2.1（追加レビュー）: 取得できた本文から結果を作る。
     *
     * [fetch] が null を返した（HTTP 404 を含む 200 以外・上限で切れた応答・
     * 読み込み失敗）ときは [UpdateCheckResult.FAILED]。保存済みの更新情報は
     * [`UpdateState.save`] が消さない。
     */
    internal fun checkFromJson(json: String?, currentVersion: String): UpdateCheckResult {
        if (json == null) return UpdateCheckResult.FAILED
        // v3.2.1（最終レビュー）: 「最新版だった」と「読めなかった」を区別する。
        // 壊れた JSON や `tag_name` の欠落を UP_TO_DATE にすると、保存済みの
        // 更新情報を消してしまう（赤ドット・強制アップデートが消える）。
        return try {
            parseResult(json, currentVersion)
        } catch (t: Throwable) {
            Log.i(TAG, "latest release unreadable: ${t.javaClass.simpleName}")
            UpdateCheckResult.FAILED
        }
    }

    /**
     * v3.3-beta1: ベータ版チャネルの応答（リリース一覧の JSON 配列）から、
     * いまより新しい最新のリリースを1つ選ぶ。
     *
     *  - `draft == true` は **常に除外**（下書きは誰にも見せない）。
     *  - `prerelease == true` は **含める**（ベータ版チャネルなので）。
     *  - `tag_name` が読めない・バージョンでない項目は飛ばす（1件の壊れで全体を
     *    失敗にしない。ただし JSON 自体が壊れていれば [UpdateCheckResult.FAILED]）。
     *  - `min_sdk` で端末が対象外の版も飛ばす。
     *  - 候補が無ければ「最新」。1件も読めない応答（配列でない等）は失敗。
     */
    internal fun checkFromList(
        json: String?,
        currentVersion: String,
        deviceSdk: Int = Build.VERSION.SDK_INT
    ): UpdateCheckResult {
        if (json == null) return UpdateCheckResult.FAILED
        val array = try {
            JSONArray(json)
        } catch (t: Throwable) {
            Log.i(TAG, "release list invalid: ${t.javaClass.simpleName}")
            DiagnosticLog.add("update", "list failed: invalid json (${t.javaClass.simpleName})")
            return UpdateCheckResult.FAILED
        }
        var best: UpdateInfo? = null
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            if (item.optBoolean("draft", false)) continue
            val tag = item.optString("tag_name").trim()
            if (tag.isEmpty()) continue
            val version = tag.removePrefix("v").removePrefix("V").trim()
            if (parseVersion(version) == null) continue
            if (!isNewer(version, currentVersion)) continue
            if (best != null && !isNewer(version, best!!.versionName)) continue
            // 一覧の項目も stable の JSON と同じ形なので、同じ変換を使う。
            val info = releaseInfo(item, version, deviceSdk) ?: continue
            best = info
        }
        DiagnosticLog.add(
            "update",
            "list best=${best?.versionName ?: "none"} items=${array.length()} current=$currentVersion"
        )
        return if (best == null) UpdateCheckResult.UP_TO_DATE else UpdateCheckResult(best!!, false)
    }

    /**
     * v3.2.1: 応答を「更新あり / 最新 / 失敗」に分ける。
     *
     *  - 必須フィールド（`tag_name`）が無い・空、バージョンとして読めない
     *  - JSON として壊れている
     *  は [UpdateCheckResult.FAILED]。draft / prerelease / いまより新しくない /
     *  端末が対象外、は「更新なし」で [UpdateCheckResult.UP_TO_DATE]。
     */
    internal fun parseResult(
        json: String,
        currentVersion: String,
        deviceSdk: Int = Build.VERSION.SDK_INT
    ): UpdateCheckResult {
        val root = try {
            JSONObject(json)
        } catch (t: Throwable) {
            Log.i(TAG, "release json invalid: ${t.javaClass.simpleName}")
            DiagnosticLog.add("update", "parse failed: json invalid (${t.javaClass.simpleName})")
            return UpdateCheckResult.FAILED
        }
        val tag = root.optString("tag_name").trim()
        if (tag.isEmpty()) {
            Log.i(TAG, "release tag_name missing")
            DiagnosticLog.add("update", "parse failed: tag_name missing")
            return UpdateCheckResult.FAILED
        }
        val version = tag.removePrefix("v").removePrefix("V").trim()
        if (version.isEmpty() || parseVersion(version) == null) {
            Log.i(TAG, "release version unreadable: $tag")
            DiagnosticLog.add("update", "parse failed: version unreadable tag=$tag")
            return UpdateCheckResult.FAILED
        }
        val info = try {
            parse(json, currentVersion, deviceSdk)
        } catch (t: Throwable) {
            Log.i(TAG, "release unreadable: ${t.javaClass.simpleName}")
            DiagnosticLog.add("update", "parse failed: ${t.javaClass.simpleName}")
            return UpdateCheckResult.FAILED
        }
        return if (info == null) UpdateCheckResult.UP_TO_DATE else UpdateCheckResult(info, false)
    }

    /** 200 のときだけ本文を返す。404（非公開・リリースなし）などは null。 */
    private fun fetch(url: String): String? {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            // v3.3.5: 取得先は固定の HTTPS（api.github.com）だけ。リダイレクトは
            // 追わない（別ホストへヘッダーを運ばない。RemoteConfigRepository と同じ方針）。
            instanceFollowRedirects = false
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        }
        return try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                Log.i(TAG, "latest release HTTP ${connection.responseCode}")
                DiagnosticLog.add("update", "fetch HTTP ${connection.responseCode}")
                null
            } else {
                // v3.2: 応答の大きさに上限を設ける（巨大なJSONでメモリを
                // 使い切らない）。
                val read = connection.inputStream.bufferedReader().use {
                    SafeInput.read(it, SafeInput.MAX_RELEASE_CHARS)
                }
                when (read) {
                    // v3.2.1（追加レビュー）: 上限で切れた JSON は壊れている（途中で
                    // 終わっている）ので、「最新版だった」ではなく確認失敗にする。
                    is SafeInput.ReadResult.Ok -> releaseBodyOrNull(read)
                    // 読み込みに失敗した応答は「最新版だった」ではなく失敗扱い。
                    is SafeInput.ReadResult.Failed -> throw read.error
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    /**
     * v3.2.1（追加レビュー）: 読み込み結果を「使える本文か」に直す。
     *
     * 上限で切れた（[SafeInput.ReadResult.Ok.truncated]）JSON は途中で終わった
     * 壊れた本文なので **使わない**（null → 確認失敗）。
     */
    internal fun releaseBodyOrNull(read: SafeInput.ReadResult.Ok): String? {
        if (read.truncated) {
            Log.i(TAG, "latest release truncated")
            return null
        }
        return read.text
    }

    /**
     * `releases/latest` の JSON を読む。新しい版のときだけ [UpdateInfo]。
     *
     * `draft` / `prerelease` は対象外（`latest` には普通に出ないが、
     * JSON をそのまま渡されたときの保険）。`html_url` が空でも
     * リリース一覧の URL に落として、ボタンが無反応にならないようにする。
     */
    internal fun parse(
        json: String,
        currentVersion: String,
        deviceSdk: Int = Build.VERSION.SDK_INT
    ): UpdateInfo? {
        val root = JSONObject(json)
        if (root.optBoolean("draft", false) || root.optBoolean("prerelease", false)) return null

        val tag = root.optString("tag_name").trim()
        if (tag.isEmpty()) return null
        val version = tag.removePrefix("v").removePrefix("V").trim()
        if (version.isEmpty() || !isNewer(version, currentVersion)) return null
        return releaseInfo(root, version, deviceSdk)
    }

    /**
     * v3.3-beta1: 1件のリリース JSON を [UpdateInfo] にする（安定版・一覧の共通処理）。
     *
     *  - リリースノートは画面・通知に載せる長さに切る（外部入力の長さ上限）。
     *    制御タグ（[必須] など）は先頭付近に書かれるので、切る前に読む。
     *  - `[min_sdk: N]` で端末が対象外の版は null（存在自体を知らせない）。
     *  - `html_url` は https の github.com だけを許し、それ以外は一覧 URL へ落とす。
     */
    private fun releaseInfo(root: JSONObject, version: String, deviceSdk: Int): UpdateInfo? {
        val tag = root.optString("tag_name").trim().ifEmpty { version }
        val rawBody = root.optString("body").trim()
        // v3.1.4: [min_sdk: N] は「この版が動く最低の Android」。端末がそれより
        // 古ければ、この版は非対応として **何もしない**（通知・赤ドット・強制ロックの
        // どれも出さない）。新しい版があること自体を知らせない。
        // v3.3.3: 制御タグは本文を切る前の rawBody から読む（切った後ろに
        // 書かれた [min_sdk: N] を見逃していた）。
        if (!supportedOn(minSdk(rawBody), deviceSdk)) return null
        val body = keepControlTags(rawBody.take(SafeInput.MAX_RELEASE_BODY_CHARS), rawBody)

        // v3.2: 外部URLは無条件に開かない。https の github.com だけを許し、
        // それ以外（別ホスト・平文・userinfo 付き）はリリース一覧へ落とす。
        val html = SafeInput.safeHttpsUrl(
            root.optString("html_url"),
            setOf("github.com", "www.github.com")
        ) ?: RELEASES_URL
        // v3.3.6: 更新ボタンから APK の直リンクを開くため、assets から `.apk` を探す。
        val apk = apkDownloadUrl(root)
        return UpdateInfo(
            tagName = tag,
            versionName = version,
            body = body,
            htmlUrl = html,
            apkUrl = apk
        )
    }

    /**
     * v3.3.6: リリースの `assets` から `.apk` の `browser_download_url` を返す。
     *
     *  - ファイル名が `.apk` で終わる（大文字小文字は区別しない）ものだけ。
     *  - URL は `SafeInput.safeHttpsUrl` で https の github.com に限定する。
     *  - 複数あるときは名前が `release` を含むものを優先（debug 版等を避ける）。
     *  - 見つからない・URL が不正なら null（呼び出し側は [UpdateInfo.htmlUrl] へ戻る）。
     */
    internal fun apkDownloadUrl(root: JSONObject): String? {
        val assets = root.optJSONArray("assets") ?: return null
        var fallback: String? = null
        for (index in 0 until assets.length()) {
            val asset = assets.optJSONObject(index) ?: continue
            val name = asset.optString("name").trim()
            if (!name.endsWith(".apk", ignoreCase = true)) continue
            val url = SafeInput.safeHttpsUrl(
                asset.optString("browser_download_url"),
                setOf("github.com", "www.github.com")
            ) ?: continue
            if (name.contains("release", ignoreCase = true)) return url
            if (fallback == null) fallback = url
        }
        return fallback
    }

    // ------------------------------------------- v3.1.4 リリース本文の指定 --

    /**
     * リリースノートに書ける強制アップデートの指定（v3.1.4）。
     *
     *  - `[min: 3.1.5]` … この版より古いアプリは強制アップデート。
     *    「この版からは 3.1.5 以上が必要」という下限として読む。
     *  - `[必須]` … 新しい版がある限り強制アップデート。
     *  - `[min_sdk: 33]` … Android 13（API 33）未満の端末はこの版の対象外。
     *
     * どれも本文のどこに書いてもよい（行の途中でも拾う）。
     */
    internal val MIN_VERSION_TAG = Regex("""\[\s*min\s*:\s*v?([0-9][0-9A-Za-z.\-]*)\s*]""")
    internal val MIN_SDK_TAG = Regex("""\[\s*min_sdk\s*:\s*(\d+)\s*]""")
    internal val MANDATORY_TAG = Regex("""\[\s*必須\s*]""")

    /**
     * v3.3.6: `[from: X]` … X 以上（かつこのリリースより前）のアプリを強制アップデート。
     *
     * `[min: X]` が「X 未満を強制」なのと対になる指定。例: リリースが v3.3.5 のとき
     * `[from: 3.3.3]` と書くと、v3.3.3〜v3.3.4 だけが強制対象になる。
     */
    internal val FROM_VERSION_TAG = Regex("""\[\s*from\s*:\s*v?([0-9][0-9A-Za-z.\-]*)\s*]""")

    /**
     * v3.3.3: 上限で切った本文（[truncated]）に、切り落とされた制御タグ
     * （`[min_sdk: N]` `[min: X]` `[必須]`）が元の [rawBody] にあれば補う。
     *
     * 表示・通知では [withoutControlTags] が取り除くので、利用者には見えない。
     * これにより、リリースノートが長くても後ろに書かれた強制アップデート等の
     * 指定が失われない。
     */
    internal fun keepControlTags(truncated: String, rawBody: String): String {
        val extra = ArrayList<String>()
        for (regex in listOf(MIN_SDK_TAG, MIN_VERSION_TAG, FROM_VERSION_TAG, MANDATORY_TAG)) {
            for (match in regex.findAll(rawBody)) {
                val tag = match.value
                if (!truncated.contains(tag) && extra.none { it == tag }) extra += tag
            }
        }
        if (extra.isEmpty()) return truncated
        return if (truncated.isEmpty()) extra.joinToString(" ") else truncated + "\n" + extra.joinToString(" ")
    }

    /** `[min: 3.1.5]` の `3.1.5`。指定が無ければ null。 */
    internal fun minVersion(body: String): String? =
        MIN_VERSION_TAG.find(body)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }

    /** `[from: 3.3.3]` の `3.3.3`。指定が無ければ null。 */
    internal fun fromVersion(body: String): String? =
        FROM_VERSION_TAG.find(body)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }

    /** `[min_sdk: 33]` の `33`。指定が無ければ null。 */
    internal fun minSdk(body: String): Int? =
        MIN_SDK_TAG.find(body)?.groupValues?.getOrNull(1)?.toIntOrNull()

    /** `[必須]` が書かれているか。 */
    internal fun isMandatory(body: String): Boolean = MANDATORY_TAG.containsMatchIn(body)

    /**
     * この版が動く最低の Android（API レベル）。
     *
     * 指定が無い・読めないときは「すべての端末で動く」とみなす（null）。
     * 端末が対応していない版は、更新の知らせそのものを出さない。
     */
    internal fun supportedOn(minSdk: Int?, deviceSdk: Int = Build.VERSION.SDK_INT): Boolean =
        minSdk == null || deviceSdk >= minSdk

    /**
     * いまの版から、このリリースへ強制的に上げる必要があるか。
     *
     *  - `[必須]` があれば true。
     *  - `[min: X.Y.Z]` は「X.Y.Z 未満なら強制」。いまの版が X.Y.Z より
     *    古いときだけ true（`3.1.10` > `3.1.9` のような数値比較）。
     *  - v3.3.6: `[from: X.Y.Z]` は「X.Y.Z 以上なら強制」。いまの版が X.Y.Z と同じか
     *    新しいとき true（最新版自身は [UpdateState.forced] が [UpdateState.pending] を
     *    通すので対象にならない）。
     *  - `[from: ...]` の値がバージョンとして読めないときは **強制しない**
     *    （`!isNewer` だけだと不正値で全員が対象になってしまうため、形を確かめる）。
     */
    internal fun forceRequired(body: String, currentVersion: String): Boolean {
        if (isMandatory(body)) return true
        val min = minVersion(body)
        if (min != null && isNewer(min, currentVersion)) return true
        val from = fromVersion(body) ?: return false
        if (parseVersion(from) == null || parseVersion(currentVersion) == null) return false
        return !isNewer(from, currentVersion)
    }

    /**
     * v3.1.4: 本文から `[min: ...]` `[必須]` `[min_sdk: ...]` を取り除いた文面。
     *
     * 通知やダイアログに出す要約に、制御用の記号がそのまま見えてしまわない
     * ようにする。取り除いたあと空になった行は [summary] が落とす。
     */
    internal fun withoutControlTags(body: String): String = body
        .replace(MIN_SDK_TAG, "")
        .replace(MIN_VERSION_TAG, "")
        .replace(FROM_VERSION_TAG, "")
        .replace(MANDATORY_TAG, "")
        // 記号を抜いた跡の「二重の空白」と行末の空白を整える（行数は変えない）。
        .lineSequence()
        .joinToString("\n") { line -> line.replace(Regex("[ \\t]{2,}"), " ").trim() }

    /**
     * v3.2-bate14: セマンティックバージョニング（プレリリース付き）の比較。
     *
     * `v` は外す。`-` の後ろはプレリリース（`3.2-bate13` の `bate13`、
     * `3.2.0-beta.2` の `beta.2`）、`+` の後ろはビルド情報として無視する。
     *
     *  - コア（major.minor.patch）は数値で比べる。足りない桁は 0。
     *    例: `3.2` と `3.2.0` は同じ、`3.10.0` > `3.9.9`。
     *  - コアが同じなら、**プレリリースが付いていないほうが新しい**。
     *    例: `3.2.0` > `3.2-bate13`（セマンティックバージョニングの規則）。
     *  - どちらにもプレリリースがあるときは、識別子を左から比べる。
     *    数字だけの識別子は数値で（`bate9` < `bate10`）、数字と文字が混ざる
     *    識別子は数字の並びを数値として比べる（`bate14` > `bate13`）。
     *
     * `bate` はこのアプリのベータ版の表記（`3.2-bate13` など）。`beta` と
     * 同じように扱う。
     */
    internal fun isNewer(remote: String, current: String): Boolean {
        val a = parseVersion(remote) ?: return false
        val b = parseVersion(current) ?: return false
        // 1) コア（major.minor.patch）を数値で比べる。
        for (index in 0 until maxOf(a.core.size, b.core.size)) {
            val x = a.core.getOrElse(index) { 0 }
            val y = b.core.getOrElse(index) { 0 }
            if (x != y) return x > y
        }
        // 2) コアが同じ: プレリリース無しのほうが新しい。
        if (a.pre.isEmpty() && b.pre.isEmpty()) return false
        if (a.pre.isEmpty()) return true
        if (b.pre.isEmpty()) return false
        // 3) どちらもプレリリース: 識別子を左から比べる。
        for (index in 0 until maxOf(a.pre.size, b.pre.size)) {
            val x = a.pre.getOrNull(index) ?: return false // 短いほうが古い
            val y = b.pre.getOrNull(index) ?: return true
            val diff = compareIdentifier(x, y)
            if (diff != 0) return diff > 0
        }
        return false
    }

    /** バージョン文字列の分解結果。 */
    internal data class ParsedVersion(
        /** major.minor.patch（足りない桁は 0 で埋める）。 */
        val core: List<Int>,
        /** プレリリースの識別子（`3.2-bate13` → `["bate13"]`）。無ければ空。 */
        val pre: List<String>
    )

    /**
     * v3.2-bate14: バージョン文字列を [ParsedVersion] に分解する。
     *
     * v3.2.1（追加レビュー）: **形を厳密に見る**。既存のタグ
     * （`3.2` / `3.2.1` / `3.2-bate13` / `v3.2` / `3.2.0-beta.2`）だけを受け付け、
     * `3.x.2`（数字でない桁）、`3.2.1garbage`（数字の後ろに余計な文字）、
     * `3..2`（空の桁）、`3.2.1.2`（3桁より多いコア）は null にする。
     *
     * `-` の後ろはプレリリースの識別子（`.` `_` 区切り。英数字と `-` だけ）、
     * `+` の後ろはビルド情報として無視する。
     */
    internal fun parseVersion(version: String): ParsedVersion? {
        var text = version.trim().removePrefix("v").removePrefix("V").trim()
        if (text.isEmpty()) return null
        // ビルド情報（+ 以降）は比べない。
        text = text.substringBefore('+').trim()
        if (text.isEmpty()) return null
        // 最初の `-` から後ろがプレリリース。`3.2-bate13` の `bate13`。
        val coreText = text.substringBefore('-').trim()
        val preText = if (text.contains('-')) text.substringAfter('-').trim() else ""
        // コアは「数字1〜3個を . でつないだ形」だけ。
        if (!CORE_VERSION.matches(coreText)) return null
        val parts = coreText.split('.')
        val core = ArrayList<Int>(3)
        for (part in parts) {
            // 4桁以上・Int に収まらない桁はバージョンとして扱わない。
            val value = part.toIntOrNull() ?: return null
            core.add(value)
        }
        while (core.size < 3) core.add(0)
        val pre = if (preText.isEmpty()) {
            emptyList()
        } else {
            if (!PRE_RELEASE.matches(preText)) return null
            preText.split('.', '_').filter { it.isNotBlank() }
        }
        if (core.all { it == 0 } && pre.isEmpty()) return null
        return ParsedVersion(core, pre)
    }

    /** コア（major.minor.patch）の形。 */
    private val CORE_VERSION = Regex("\\d{1,4}(\\.\\d{1,4}){0,2}")

    /** プレリリースの形（英数字・`.`・`_`・`-`）。 */
    private val PRE_RELEASE = Regex("[0-9A-Za-z][0-9A-Za-z._-]*")

    /**
     * プレリリースの識別子どうしを比べる（負: x が古い、0: 同じ、正: x が新しい）。
     *
     * セマンティックバージョニングでは「数字だけの識別子 < 文字を含む識別子」。
     * 文字を含むものは、数字の並びを数値として比べる（`bate14` > `bate13`）。
     */
    private fun compareIdentifier(x: String, y: String): Int {
        val xNum = x.toIntOrNull()
        val yNum = y.toIntOrNull()
        if (xNum != null && yNum != null) return xNum.compareTo(yNum)
        if (xNum != null) return -1
        if (yNum != null) return 1
        // 数字と文字の並びに分けて、左から比べる。
        val ax = Regex("\\d+|\\D+").findAll(x).map { it.value }.toList()
        val ay = Regex("\\d+|\\D+").findAll(y).map { it.value }.toList()
        for (index in 0 until minOf(ax.size, ay.size)) {
            val p = ax[index]
            val q = ay[index]
            val pn = p.toIntOrNull()
            val qn = q.toIntOrNull()
            val diff = if (pn != null && qn != null) pn.compareTo(qn)
            else p.compareTo(q, ignoreCase = true)
            if (diff != 0) return diff
        }
        return ax.size.compareTo(ay.size)
    }

    /**
     * ダイアログに出すリリースノートの概要。
     *
     * Markdown の見出し記号・強調・コード記号を落とし、表の行は省いて
     * 1行1項目の読みやすいテキストにする。長すぎるときは [maxChars] で切る
     * （全文は「GitHub を開く」で読める）。
     */
    internal fun summary(body: String, maxChars: Int = 900): String {
        val lines = withoutControlTags(body).lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .filterNot { it.startsWith("|") }
            .map { line ->
                line.replace(Regex("^#+\\s*"), "")
                    .replace(Regex("^[-*+]\\s+"), "・")
                    // v3.2: `**太字**` はダイアログ側で太字にするため、
                    // ここでは落とさない（HTMLとしては解釈しない）。
                    .replace("__", "")
                    .replace("`", "")
            }
            .toList()
        val text = lines.joinToString("\n")
        return if (text.length <= maxChars) text else text.take(maxChars).trimEnd() + "…"
    }
}
