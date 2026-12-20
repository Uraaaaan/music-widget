package com.musicwidget.app

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/**
 * v3.3-beta1: 外部設定 JSON のスキーマ・値域検証。
 *
 * 外部 JSON は **すべて信頼できない入力** として扱う。ここでは
 *  - 構文（JSON として読めるか）
 *  - 必須項目・型・文字列長・配列件数・数値の範囲・重複 ID
 *  - 色コード・パッケージ名・日時・入れ子の深さ
 * を確かめ、1つでも必須の不整合があれば **設定全体を拒否** する
 * （一部だけ適用する曖昧な処理はしない）。
 *
 * 任意項目の欠落は APK 側の既定値へフォールバックする。
 * 未知の識別子（描画命令・補正命令・ラボのキー・取得方式）は拒否する。
 */
object RemoteConfigValidator {

    /** JSON の入れ子の上限（深すぎる配列・オブジェクトを拒否）。 */
    const val MAX_DEPTH = 8

    /** 文字列の上限。 */
    const val MAX_TEXT = 200
    const val MAX_LONG_TEXT = 4000

    /** 配列件数の上限。 */
    const val MAX_WIDGET_PRESETS = 20
    const val MAX_COLOR_PRESETS = 20
    const val MAX_TIPS = 30
    const val MAX_SUPPORTED_APPS = 40
    const val MAX_NORMALIZATIONS = 10
    const val MAX_RULES = 12
    const val MAX_ELEMENTS = 40

    /** 有効期限の上限（生成から3年より先は受け付けない）。 */
    private const val MAX_LIFETIME_MS = 3L * 366L * 24L * 60L * 60L * 1000L

    /** v3.3: お知らせの文字数上限（id / title / body / URL / URLラベル / 版）。 */
    const val MAX_ANNOUNCEMENT_ID = 64
    const val MAX_ANNOUNCEMENT_TITLE = 100
    const val MAX_ANNOUNCEMENT_BODY = 1000
    const val MAX_ANNOUNCEMENT_URL = 2048
    const val MAX_ANNOUNCEMENT_URL_LABEL = 30
    const val MAX_ANNOUNCEMENT_VERSION = 32

    /** お知らせの期限の上限（2100年ごろ。極端な未来を拒否）。 */
    private const val MAX_EPOCH_MS = 4_102_444_800_000L

    /**
     * v3.3: お知らせの「詳細を見る」・本文中のリンクで開けるホスト。
     *
     * 配布元の GitHub に加えて、v3.3.1 で Google フォーム（回答フォーム・
     * 短縮 URL）と X を許可した（本人の「お知らせでGoogleフォームを告知して」
     * 「x.comもよろしく」）。http・別ドメイン・userInfo 付き・443 以外の
     * ポート・IP 直指定は開かない（URL は受信時に [SafeInput.safeHttpsUrl] で
     * 確かめ、表示直前にもう一度見る）。
     */
    val ANNOUNCEMENT_HOSTS = setOf(
        "github.com",
        "www.github.com",
        "docs.google.com",
        "forms.gle",
        "x.com",
        "twitter.com"
    )

    sealed class Result {
        data class Ok(val config: RemoteConfig) : Result()
        data class Error(val status: String, val detail: String) : Result()
    }

    /**
     * JSON を検証して [RemoteConfig] にする。
     *
     * @param nowMs 現在時刻（テストで差し替える）
     * @param appVersionCode このアプリの versionCode（minAppVersionCode の比較）
     */
    fun validate(
        json: String,
        nowMs: Long = System.currentTimeMillis(),
        appVersionCode: Int = BuildConfig.VERSION_CODE
    ): Result {
        if (json.isBlank()) return fail(RemoteConfigStatus.INVALID, "empty")
        if (!depthOk(json)) return fail(RemoteConfigStatus.INVALID, "too deep")
        val root = try {
            JSONObject(json)
        } catch (t: Throwable) {
            return fail(RemoteConfigStatus.INVALID, "json")
        }

        // ---- ルートの必須項目 ----
        // 型は数値そのものだけを受け付ける（org.json の optInt は "1" のような
        // 文字列も数値に直してしまうため、型を明示的に見る）。
        // v3.3-beta2: 整数項目は「小数がないこと・有限であること・範囲内」を
        // 厳格に見る（`1.9` を 1 に切り捨てて受理しない）。
        val schemaValue = root.opt("schemaVersion")
        if (schemaValue !is Number) return fail(RemoteConfigStatus.INVALID, "schemaVersion type")
        val schema = strictInt(schemaValue, 0, 1_000_000) ?: return fail(RemoteConfigStatus.INVALID, "schemaVersion")
        if (schema != REMOTE_SCHEMA_VERSION) {
            return fail(RemoteConfigStatus.INVALID, "schemaVersion")
        }
        val versionValue = root.opt("configVersion")
        if (versionValue !is Number) return fail(RemoteConfigStatus.INVALID, "configVersion type")
        val configVersion = strictInt(versionValue, 1, 1_000_000) ?: return fail(
            RemoteConfigStatus.INVALID, "configVersion"
        )
        val generatedAt = parseInstant(root.optString("generatedAt"))
            ?: return fail(RemoteConfigStatus.INVALID, "generatedAt")
        val expiresAt = parseInstant(root.optString("expiresAt"))
            ?: return fail(RemoteConfigStatus.INVALID, "expiresAt")
        // generatedAt が不自然な未来（時計ずれの許容 1日）でないこと。
        if (generatedAt > nowMs + 24L * 60L * 60L * 1000L) {
            return fail(RemoteConfigStatus.INVALID, "generatedAt future")
        }
        if (generatedAt < 946_684_800_000L) { // 2000-01-01
            return fail(RemoteConfigStatus.INVALID, "generatedAt past")
        }
        if (expiresAt <= generatedAt || expiresAt - generatedAt > MAX_LIFETIME_MS) {
            return fail(RemoteConfigStatus.INVALID, "expiresAt range")
        }
        if (expiresAt <= nowMs) return fail(RemoteConfigStatus.EXPIRED, "expiresAt")

        val minAppValue = root.opt("minAppVersionCode") ?: 0
        if (minAppValue !is Number) return fail(RemoteConfigStatus.INVALID, "minAppVersionCode type")
        val minApp = strictInt(minAppValue, 0, 1_000_000)
            ?: return fail(RemoteConfigStatus.INVALID, "minAppVersionCode")
        if (minApp > appVersionCode) return fail(RemoteConfigStatus.OLD_APP, "minAppVersionCode")

        // ---- 配列・オブジェクト ----
        val colorPresets = try {
            colorPresets(array(root, "colorPresets", MAX_COLOR_PRESETS))
        } catch (e: Invalid) {
            return fail(RemoteConfigStatus.INVALID, e.message ?: "colorPresets")
        }
        val lab = try {
            labSettings(root.optJSONObject("labSettings"))
        } catch (e: Invalid) {
            return fail(RemoteConfigStatus.INVALID, e.message ?: "labSettings")
        }
        val tips = try {
            tips(array(root, "tips", MAX_TIPS))
        } catch (e: Invalid) {
            return fail(RemoteConfigStatus.INVALID, e.message ?: "tips")
        }
        val timing = try {
            lyricsTiming(root.optJSONObject("lyricsTiming"))
        } catch (e: Invalid) {
            return fail(RemoteConfigStatus.INVALID, e.message ?: "lyricsTiming")
        }
        val apps = try {
            supportedApps(array(root, "supportedApps", MAX_SUPPORTED_APPS))
        } catch (e: Invalid) {
            return fail(RemoteConfigStatus.INVALID, e.message ?: "supportedApps")
        }
        val titleRules = try {
            normalizations(array(root, "titleNormalization", MAX_NORMALIZATIONS), "title")
        } catch (e: Invalid) {
            return fail(RemoteConfigStatus.INVALID, e.message ?: "titleNormalization")
        }
        val lyricsRules = try {
            normalizations(array(root, "lyricsNormalization", MAX_NORMALIZATIONS), "lyrics")
        } catch (e: Invalid) {
            return fail(RemoteConfigStatus.INVALID, e.message ?: "lyricsNormalization")
        }
        val presets = try {
            widgetPresets(array(root, "widgetPresets", MAX_WIDGET_PRESETS))
        } catch (e: Invalid) {
            return fail(RemoteConfigStatus.INVALID, e.message ?: "widgetPresets")
        }
        // v3.3: 任意のお知らせ（未指定・null なら出さない）。
        val announcement = try {
            announcement(root.opt("announcement"))
        } catch (e: Invalid) {
            return fail(RemoteConfigStatus.INVALID, e.message ?: "announcement")
        }

        return Result.Ok(
            RemoteConfig(
                configVersion = configVersion,
                generatedAt = generatedAt,
                expiresAt = expiresAt,
                minAppVersionCode = minApp,
                colorPresets = colorPresets,
                labSettings = lab,
                tips = tips,
                lyricsTiming = timing,
                supportedApps = apps,
                titleNormalization = titleRules,
                lyricsNormalization = lyricsRules,
                widgetPresets = presets,
                announcement = announcement
            )
        )
    }

    // ------------------------------------------------------------ 部分検証 --//

    /**
     * v3.3: 外部設定の `announcement`（任意）を検証する。
     *
     * - 未指定・null → null（今はお知らせ無し）。
     * - `id` / `title` / `body` は必須の非空文字列で、長さの上限を超えたら
     *   **設定全体を拒否** する（他の必須項目と同じ。壊れたお知らせを
     *   一部だけ表示しない）。
     * - `url` は https かつ許可ホスト（[ANNOUNCEMENT_HOSTS]）だけ。
     *   不正な URL は **その項目だけ無視** して null にする（お知らせ本文は出す）。
     * - `minVersion` / `maxVersion` は [UpdateChecker] が読める形だけを受け付ける。
     *   両方あるときに `minVersion` が `maxVersion` より新しい（逆の範囲）なら、
     *   どの版にも当てはまらない指定なので **設定全体を拒否** する。
     * - `expiresAt` は数値（エポックms）だけ。過去日時は「表示しない」であり、
     *   設定全体の拒否ではない。
     */
    private fun announcement(raw: Any?): RemoteAnnouncement? {
        if (raw == null || raw == JSONObject.NULL) return null
        if (raw !is JSONObject) throw Invalid("announcement type")
        val id = announcementText(raw, "id", MAX_ANNOUNCEMENT_ID)
        val title = announcementText(raw, "title", MAX_ANNOUNCEMENT_TITLE)
        val body = announcementText(raw, "body", MAX_ANNOUNCEMENT_BODY)
        val urlLabel = optionalText(raw, "urlLabel", MAX_ANNOUNCEMENT_URL_LABEL)?.takeIf { it.isNotBlank() }
        val url = SafeInput.safeHttpsUrl(optionalText(raw, "url", MAX_ANNOUNCEMENT_URL), ANNOUNCEMENT_HOSTS)
        val minVersion = optionalVersion(raw, "minVersion")
        val maxVersion = optionalVersion(raw, "maxVersion")
        // v3.3（レビュー指摘2）: 下限が上限より新しい（min > max）範囲は、どの版にも
        // 当てはまらない壊れた指定。一部だけ直して出さず、設定全体を拒否する。
        if (minVersion != null && maxVersion != null &&
            UpdateChecker.isNewer(minVersion, maxVersion)
        ) {
            throw Invalid("announcement version range")
        }
        val expiresAt = optionalEpochMs(raw, "expiresAt")
        // v3.3.6: showEveryLaunch（任意の真偽値。欠落・null は false、型違いは設定全体を拒否）。
        val everyRaw = raw.opt("showEveryLaunch")
        val showEveryLaunch = when {
            everyRaw == null || everyRaw == JSONObject.NULL -> false
            everyRaw is Boolean -> everyRaw
            else -> throw Invalid("announcement showEveryLaunch type")
        }
        return RemoteAnnouncement(
            id = id,
            title = title,
            body = body,
            url = url,
            urlLabel = urlLabel,
            minVersion = minVersion,
            maxVersion = maxVersion,
            expiresAt = expiresAt,
            showEveryLaunch = showEveryLaunch
        )
    }

    /** お知らせの必須文字列（空・空白だけ・上限超えは拒否）。 */
    private fun announcementText(obj: JSONObject, key: String, max: Int): String {
        val raw = obj.opt(key) ?: throw Invalid("announcement $key missing")
        if (raw !is String) throw Invalid("announcement $key type")
        val text = raw.trim()
        if (text.isEmpty()) throw Invalid("announcement $key empty")
        // v3.3.5: 上限は返す文字列（trim 後）で判定する。
        if (text.length > max) throw Invalid("announcement $key length")
        return text
    }

    /** お知らせの任意文字列（欠落・null は null。長すぎたら拒否）。 */
    private fun optionalText(obj: JSONObject, key: String, max: Int): String? {
        val raw = obj.opt(key) ?: return null
        if (raw == JSONObject.NULL) return null
        if (raw !is String) throw Invalid("announcement $key type")
        if (raw.length > max) throw Invalid("announcement $key length")
        return raw.trim()
    }

    /** お知らせの版の範囲（`3.3` など [UpdateChecker] が読める形だけ）。 */
    private fun optionalVersion(obj: JSONObject, key: String): String? {
        val text = optionalText(obj, key, MAX_ANNOUNCEMENT_VERSION) ?: return null
        if (text.isEmpty()) return null
        if (UpdateChecker.parseVersion(text) == null) throw Invalid("announcement $key format")
        return text
    }

    /** お知らせの期限（エポックms。小数・負数・極端な値は拒否）。 */
    private fun optionalEpochMs(obj: JSONObject, key: String): Long? {
        val raw = obj.opt(key) ?: return null
        if (raw == JSONObject.NULL) return null
        if (raw !is Number) throw Invalid("announcement $key type")
        val value = raw.toDouble()
        if (!value.isFinite()) throw Invalid("announcement $key finite")
        if (value != Math.floor(value)) throw Invalid("announcement $key fraction")
        if (value < 0.0 || value > MAX_EPOCH_MS) throw Invalid("announcement $key range")
        return value.toLong()
    }

    private fun colorPresets(items: List<JSONObject>): List<RemoteColorPreset> {
        val seen = HashSet<String>()
        return items.map { obj ->
            val id = id(obj, "colorPresets", seen)
            RemoteColorPreset(
                id = id,
                name = text(obj, "name", 60, required = false) ?: id,
                backgroundColor = color(obj.opt("backgroundColor"), "backgroundColor"),
                textColor = color(obj.opt("textColor"), "textColor"),
                accentColor = color(obj.opt("accentColor"), "accentColor"),
                gradient = gradient(obj.optJSONObject("gradient"))
            )
        }
    }

    private fun labSettings(obj: JSONObject?): Map<String, RemoteLabValue> {
        if (obj == null) return emptyMap()
        if (obj.length() > RemoteLabSpec.KEYS.size) throw Invalid("labSettings too many")
        val out = HashMap<String, RemoteLabValue>()
        for (key in obj.keys()) {
            val spec = RemoteLabSpec.KEYS[key] ?: throw Invalid("unknown lab key $key")
            when (spec.kind) {
                RemoteLabSpec.Kind.INT -> {
                    val value = obj.opt(key)
                    if (value !is Number) throw Invalid("lab $key not a number")
                    val number = strictInt(value, spec.min, spec.max)
                        ?: throw Invalid("lab $key range")
                    out[key] = RemoteLabValue.Number(number)
                }
                RemoteLabSpec.Kind.BOOL -> {
                    val value = obj.opt(key)
                    if (value !is Boolean) throw Invalid("lab $key not a boolean")
                    out[key] = RemoteLabValue.Flag(value)
                }
            }
        }
        return out
    }

    private fun tips(items: List<JSONObject>): List<RemoteTip> {
        val seen = HashSet<String>()
        return items.map { obj ->
            val id = id(obj, "tips", seen)
            RemoteTip(
                id = id,
                title = text(obj, "title", 80) ?: throw Invalid("tip title"),
                body = text(obj, "body", MAX_LONG_TEXT, required = false) ?: "",
                order = optionalInt(obj.opt("order"), "order", -1000, 1000, 0),
                target = text(obj, "target", 40, required = false),
                condition = text(obj, "condition", 40, required = false)
            )
        }.sortedBy { it.order }
    }

    private fun lyricsTiming(obj: JSONObject?): RemoteLyricsTiming {
        val defaults = RemoteLyricsTiming()
        if (obj == null) return defaults
        fun ms(key: String, min: Long, max: Long, fallback: Long): Long {
            val raw = obj.opt(key) ?: return fallback
            if (raw !is Number) throw Invalid("lyricsTiming $key")
            // v3.3-beta2: 小数・NaN・Infinity・範囲外は拒否（切り捨てで受理しない）。
            if (!raw.toDouble().isFinite()) throw Invalid("lyricsTiming $key not finite")
            if (raw.toDouble() != Math.floor(raw.toDouble())) throw Invalid("lyricsTiming $key fraction")
            val value = raw.toDouble().toLong()
            if (value < min || value > max) throw Invalid("lyricsTiming $key range")
            return value
        }
        return RemoteLyricsTiming(
            introThresholdMs = ms("introThresholdMs", 0, 30_000, defaults.introThresholdMs),
            gapThresholdMs = ms("gapThresholdMs", 0, 30_000, defaults.gapThresholdMs),
            holdMs = ms("holdMs", 0, 30_000, defaults.holdMs),
            switchBeforeNextMs = ms("switchBeforeNextMs", 0, 30_000, defaults.switchBeforeNextMs),
            fadeMs = ms("fadeMs", 0, 2_000, defaults.fadeMs),
            offsetMs = ms("offsetMs", -2_000, 2_000, defaults.offsetMs),
            refreshIntervalMs = ms("refreshIntervalMs", 250, 5_000, defaults.refreshIntervalMs)
        )
    }

    private fun supportedApps(items: List<JSONObject>): List<RemoteSupportedApp> {
        val seen = HashSet<String>()
        return items.map { obj ->
            val packageName = text(obj, "packageName", MAX_TEXT) ?: throw Invalid("packageName")
            if (!validPackage(packageName)) throw Invalid("packageName format")
            if (!seen.add(packageName)) throw Invalid("duplicate package $packageName")
            val strategy = text(obj, "metadataStrategy", 40) ?: METADATA_MEDIA_SESSION
            // v3.3-beta4: `notification_metadata` は **実装していない** ので
            // 許可リストから外した（知らせだけ受け取って何もしないより、
            // 設定全体を拒否して理由を出す）。
            if (strategy == METADATA_NOTIFICATION) {
                throw Invalid("metadataStrategy notification_metadata は未対応")
            }
            if (!METADATA_STRATEGIES.contains(strategy)) throw Invalid("metadataStrategy")
            RemoteSupportedApp(
                packageName = packageName,
                displayName = text(obj, "displayName", 80, required = false) ?: packageName,
                enabled = obj.optBoolean("enabled", true),
                metadataStrategy = strategy
            )
        }
    }

    private fun normalizations(items: List<JSONObject>, expectedTarget: String): List<RemoteNormalization> {
        val seen = HashSet<String>()
        return items.map { obj ->
            val id = id(obj, expectedTarget, seen)
            val target = text(obj, "target", 20) ?: expectedTarget
            // v3.3.5: titleNormalization は曲名・アーティスト名の両方のルールを
            // 持てる（target は title / artist）。lyricsNormalization は
            // 歌詞用だけ（target は lyrics）に限る。
            val allowedTargets = if (expectedTarget == "title") {
                setOf("title", "artist")
            } else {
                setOf(expectedTarget)
            }
            if (target !in allowedTargets) {
                throw Invalid("normalization target")
            }
            val rulesJson = obj.optJSONArray("rules") ?: JSONArray()
            if (rulesJson.length() > MAX_RULES) throw Invalid("too many rules")
            val rules = ArrayList<RemoteNormalizationRule>(rulesJson.length())
            for (index in 0 until rulesJson.length()) {
                val rule = rulesJson.optJSONObject(index) ?: throw Invalid("rule")
                val operation = text(rule, "operation", 40) ?: throw Invalid("operation")
                if (!OPERATIONS.contains(operation)) throw Invalid("unknown operation $operation")
                val value = text(rule, "value", 80, required = false)
                val from = text(rule, "from", 80, required = false)
                val to = text(rule, "to", 80, required = false)
                when (operation) {
                    "remove_prefix", "remove_suffix", "remove_parenthetical_containing" ->
                        if (value.isNullOrEmpty()) throw Invalid("$operation value")
                    "replace_literal" ->
                        if (from.isNullOrEmpty()) throw Invalid("replace_literal from")
                }
                rules += RemoteNormalizationRule(operation, value, from, to)
            }
            RemoteNormalization(id = id, target = target, rules = rules)
        }
    }

    private fun widgetPresets(items: List<JSONObject>): List<RemoteWidgetPreset> {
        val seen = HashSet<String>()
        return items.map { obj ->
            val id = id(obj, "widgetPresets", seen)
            val renderer = text(obj, "renderer", 30) ?: "canvas_v1"
            if (renderer != "canvas_v1") throw Invalid("renderer $renderer")
            val elementsJson = obj.optJSONArray("elements") ?: JSONArray()
            if (elementsJson.length() > MAX_ELEMENTS) throw Invalid("too many elements")
            val elements = ArrayList<RemoteDesignElement>(elementsJson.length())
            for (index in 0 until elementsJson.length()) {
                val element = elementsJson.optJSONObject(index) ?: throw Invalid("element")
                elements += element(element)
            }
            val componentsJson = obj.optJSONObject("components")
            val components = RemoteDesignComponents(
                title = componentsJson?.optBoolean("title", true) ?: true,
                artist = componentsJson?.optBoolean("artist", true) ?: true,
                lyrics = componentsJson?.optBoolean("lyrics", false) ?: false,
                albumArt = componentsJson?.optBoolean("albumArt", true) ?: true,
                progress = componentsJson?.optBoolean("progress", true) ?: true,
                playPause = componentsJson?.optBoolean("playPause", true) ?: true
            )
            RemoteWidgetPreset(
                id = id,
                name = text(obj, "name", 60, required = false) ?: id,
                renderer = renderer,
                background = gradient(obj.optJSONObject("background")),
                backgroundColor = color(obj.opt("backgroundColor"), "backgroundColor"),
                elements = elements,
                components = components
            )
        }
    }

    private fun element(obj: JSONObject): RemoteDesignElement {
        val type = text(obj, "type", 30) ?: throw Invalid("element type")
        if (!ELEMENT_TYPES.contains(type)) throw Invalid("unknown element $type")
        fun unit(key: String): Float {
            val raw = obj.opt(key) ?: return 0f
            // v3.3-beta2: 不正な型・NaN・Infinity・範囲外を 0 に置き換えて
            // 「正常な値」として扱わない（全体を拒否する）。
            if (raw !is Number) throw Invalid("element $key type")
            val value = raw.toFloat()
            if (!value.isFinite()) throw Invalid("element $key not finite")
            if (value < 0f || value > 1f) throw Invalid("element $key range")
            return value
        }
        val stroke = when (val rawStroke = obj.opt("strokeWidth")) {
            null -> 0f
            !is Number -> throw Invalid("strokeWidth type")
            else -> {
                val value = rawStroke.toFloat()
                if (!value.isFinite()) throw Invalid("strokeWidth not finite")
                if (value < 0f || value > 0.1f) throw Invalid("strokeWidth")
                value
            }
        }
        return RemoteDesignElement(
            type = type,
            x = unit("x"),
            y = unit("y"),
            width = unit("width"),
            height = unit("height"),
            radius = unit("radius"),
            color = color(obj.opt("color"), "color") ?: 0x00000000,
            alpha = optionalInt(obj.opt("alpha"), "alpha", 0, 255, 255),
            strokeWidth = stroke,
            gradient = gradient(obj.optJSONObject("gradient"))
        )
    }

    private fun gradient(obj: JSONObject?): RemoteGradient? {
        if (obj == null) return null
        val type = text(obj, "type", 20) ?: "linear"
        if (type != "linear") throw Invalid("gradient type $type")
        val colorsJson = obj.optJSONArray("colors") ?: throw Invalid("gradient colors")
        if (colorsJson.length() < 2 || colorsJson.length() > 4) throw Invalid("gradient colors count")
        val colors = ArrayList<Int>(colorsJson.length())
        for (index in 0 until colorsJson.length()) {
            colors += color(colorsJson.opt(index), "gradient color") ?: throw Invalid("gradient color")
        }
        val angle = optionalInt(obj.opt("angle"), "gradient angle", 0, 360, 90)
        return RemoteGradient(type = type, colors = colors, angle = angle)
    }

    // --------------------------------------------------------------- 道具 --//

    private class Invalid(message: String) : Exception(message)

    private fun fail(status: String, detail: String) = Result.Error(status, detail)

    /**
     * v3.3-beta2: 整数項目の厳格な検証。
     *
     *  - 数値型（Int / Long / Double）だけを受け付ける（文字列の "1" は拒否）。
     *  - NaN / Infinity / 極端に大きい値を拒否。
     *  - 小数部分がある値（1.9 など）を拒否。`1.0` は整数として扱う。
     *  - 範囲外を拒否。
     *
     * @return 受理できれば Int。拒否なら null（呼び出し側が全体を拒否する）。
     */
    private fun strictInt(raw: Any?, min: Int, max: Int): Int? {
        if (raw == null) return null
        if (raw !is Number) return null
        val value = raw.toDouble()
        if (!value.isFinite()) return null
        if (value != Math.floor(value)) return null
        if (value < Int.MIN_VALUE.toDouble() || value > Int.MAX_VALUE.toDouble()) return null
        if (value < min.toDouble() || value > max.toDouble()) return null
        return value.toInt()
    }

    /** 任意の整数項目（欠落は [fallback]、不正は拒否）。 */
    private fun optionalInt(raw: Any?, field: String, min: Int, max: Int, fallback: Int): Int {
        if (raw == null) return fallback
        // v3.3.5: JSON の明示的な null も欠落と同じ扱い（既定値へ）。
        if (raw == JSONObject.NULL) return fallback
        return strictInt(raw, min, max) ?: throw Invalid("$field")
    }

    private fun array(root: JSONObject, key: String, max: Int): List<JSONObject> {
        val array = root.optJSONArray(key) ?: return emptyList()
        if (array.length() > max) throw Invalid("$key too many")
        val out = ArrayList<JSONObject>(array.length())
        for (index in 0 until array.length()) {
            out += array.optJSONObject(index) ?: throw Invalid("$key item")
        }
        return out
    }

    private fun id(obj: JSONObject, group: String, seen: MutableSet<String>): String {
        val id = text(obj, "id", 60) ?: throw Invalid("$group id")
        if (!ID_PATTERN.matches(id)) throw Invalid("$group id format")
        if (!seen.add(id)) throw Invalid("$group duplicate id $id")
        return id
    }

    private fun text(
        obj: JSONObject,
        key: String,
        max: Int,
        required: Boolean = true
    ): String? {
        val raw = obj.opt(key) ?: if (required) throw Invalid("$key missing") else return null
        if (raw !is String) throw Invalid("$key type")
        if (raw.length > max) throw Invalid("$key length")
        return raw
    }

    /** #RRGGBB / #AARRGGBB だけ。null / 欠落は null（既定値へ）。 */
    fun color(raw: Any?, field: String): Int? {
        if (raw == null || raw == JSONObject.NULL) return null
        if (raw !is String) throw Invalid("$field type")
        if (!COLOR_PATTERN.matches(raw)) throw Invalid("$field color")
        val hex = raw.removePrefix("#")
        val value = hex.toLong(16)
        return if (hex.length == 6) (0xFF000000L or value).toInt() else value.toInt()
    }

    /** ISO-8601（`2026-12-13T00:00:00Z`）。 */
    private fun parseInstant(text: String?): Long? {
        if (text.isNullOrBlank() || text.length > 40) return null
        return try {
            Instant.parse(text).toEpochMilli()
        } catch (t: Throwable) {
            null
        }
    }

    /** パッケージ名（`a.b.c`。英字始まりのセグメントを 2 つ以上）。 */
    fun validPackage(name: String): Boolean =
        name.length in 3..MAX_TEXT && PACKAGE_PATTERN.matches(name)

    /**
     * JSON の入れ子の深さ（文字列の中の括弧は数えない）。
     * 深すぎる入力で再帰パースに時間を使わせないための入口チェック。
     */
    fun depthOk(json: String): Boolean {
        var depth = 0
        var inString = false
        var escaped = false
        for (ch in json) {
            if (inString) {
                when {
                    escaped -> escaped = false
                    ch == '\\' -> escaped = true
                    ch == '"' -> inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{', '[' -> {
                    depth++
                    if (depth > MAX_DEPTH) return false
                }
                '}', ']' -> {
                    depth--
                    // v3.3.5: 対応する開き括弧が無い閉じ括弧（例: `}{`）を弾く。
                    if (depth < 0) return false
                }
            }
        }
        return depth == 0
    }

    // ------------------------------------------------------- 定数・許可値 --//

    private val COLOR_PATTERN = Regex("#([0-9A-Fa-f]{6}|[0-9A-Fa-f]{8})")
    private val ID_PATTERN = Regex("[a-z0-9_]{1,60}")
    private val PACKAGE_PATTERN = Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+")

    /**
     * 取得方式。APK が実装しているのは **media_session だけ**。
     *
     * v3.3-beta4: `notification_metadata`（通知の文字列を読む方式）は実装が
     * 無いまま許可リストに残っていた（JSON に書かれても media_session と同じに
     * 扱われ、読めないアプリが「対応済み」に見えていた）。実装していない方式は
     * 許可しない。JSON に含まれていたら設定全体を拒否し、理由
     * （`metadataStrategy notification_metadata は未対応`）を残す。
     */
    val METADATA_STRATEGIES = setOf(METADATA_MEDIA_SESSION)

    const val METADATA_MEDIA_SESSION = "media_session"
    const val METADATA_NOTIFICATION = "notification_metadata"

    val OPERATIONS = setOf(
        "trim",
        "collapse_whitespace",
        "remove_prefix",
        "remove_suffix",
        "replace_literal",
        "remove_parenthetical_containing"
    )

    val ELEMENT_TYPES = setOf(
        "rect", "rounded_rect", "circle", "line", "ring", "progress_bar"
    )

    /**
     * 曲名・アーティスト名・歌詞検索の補正を、ホワイトリスト命令で1回だけ適用する。
     *
     *  - 正規表現は使わない（[OPERATIONS] の単純な文字列操作だけ）。
     *  - 同じルールを繰り返し適用しない（再帰・無限ループなし）。
     *  - 空になったら元の文字列を返す（全部消える補正で検索不能にしない）。
     */
    fun applyRules(
        text: String,
        rules: List<RemoteNormalizationRule>
    ): String {
        var current = text.take(MAX_TEXT)
        for (rule in rules.take(MAX_RULES)) {
            current = when (rule.operation) {
                "trim" -> current.trim()
                "collapse_whitespace" -> current.replace(Regex("\\s+"), " ").trim()
                "remove_prefix" -> rule.value?.let { prefix ->
                    if (current.startsWith(prefix)) current.removePrefix(prefix) else current
                } ?: current
                "remove_suffix" -> rule.value?.let { suffix ->
                    if (current.endsWith(suffix)) current.removeSuffix(suffix) else current
                } ?: current
                "replace_literal" -> {
                    val from = rule.from
                    if (from.isNullOrEmpty()) current else current.replace(from, rule.to ?: "")
                }
                "remove_parenthetical_containing" -> {
                    val keyword = rule.value
                    if (keyword.isNullOrEmpty()) {
                        current
                    } else {
                        PAREN_BLOCKS.replace(current) { match ->
                            if (match.value.contains(keyword, ignoreCase = true)) "" else match.value
                        }.replace(Regex("\\s+"), " ").trim()
                    }
                }
                else -> current // 未知の命令は実行しない（検証で拒否済み）
            }
        }
        return current.ifBlank { text.trim() }
    }

    /** 括弧の塊（全角・半角の丸括弧と角括弧）。 */
    private val PAREN_BLOCKS = Regex("[（(\\[][^）)\\]]*[）)\\]]")
}
