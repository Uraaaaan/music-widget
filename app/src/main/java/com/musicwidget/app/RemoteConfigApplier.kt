package com.musicwidget.app

import android.content.Context

/**
 * v3.3-beta1: ラボ機能で外部設定から変えられるキー（APK 側で定義したものだけ）。
 *
 * JSON に任意のキーを書かせないための許可リスト。値の種類と範囲もここで決める。
 */
object RemoteLabSpec {

    enum class Kind { INT, BOOL }

    data class Spec(val kind: Kind, val min: Int = 0, val max: Int = 0)

    val KEYS: Map<String, Spec> = mapOf(
        // 間奏判定（ラボ「間奏を自動検知する」）のしきい値。すべてミリ秒。
        "interlude_intro_ms" to Spec(Kind.INT, 0, 30_000),
        "interlude_gap_ms" to Spec(Kind.INT, 0, 30_000),
        "interlude_hold_ms" to Spec(Kind.INT, 0, 30_000),
        "interlude_switch_before_next_ms" to Spec(Kind.INT, 0, 30_000)
    )
}

/**
 * v3.3-beta1: 外部設定の値を、アプリの各所から安全に読むための入口。
 *
 *  - 外部設定が未取得・期限切れ・不正（旧バージョンからの OFF 保存値を含む）なら、**すべて APK 側の既定値** を返す。
 *  - 値は必ず [RemoteLabSpec] / [RemoteConfigValidator] の範囲に収まっている。
 *  - 呼び出し側は例外を気にしなくてよい（ここで握りつぶして既定値へ）。
 */
object RemoteConfigApplier {

    fun config(context: Context): RemoteConfig? = try {
        RemoteConfigManager.active(context)
    } catch (t: Throwable) {
        null
    }

    /** ラボの整数値（範囲外・未定義キーは [fallback]）。 */
    fun labInt(context: Context, key: String, fallback: Int): Int {
        val spec = RemoteLabSpec.KEYS[key] ?: return fallback
        if (spec.kind != RemoteLabSpec.Kind.INT) return fallback
        val value = config(context)?.labInt(key) ?: return fallback
        return value.coerceIn(spec.min, spec.max)
    }

    /** ラボの ON / OFF（未定義キーは [fallback]）。 */
    fun labBool(context: Context, key: String, fallback: Boolean): Boolean {
        val spec = RemoteLabSpec.KEYS[key] ?: return fallback
        if (spec.kind != RemoteLabSpec.Kind.BOOL) return fallback
        return config(context)?.labBool(key) ?: fallback
    }

    /** 歌詞表示・間奏判定の調整値（省略項目は既定値）。 */
    fun lyricsTiming(context: Context): RemoteLyricsTiming {
        val timing = config(context)?.lyricsTiming ?: return RemoteLyricsTiming()
        // ラボの個別キー（interlude_*）があれば、そちらを優先する。
        val intro = labInt(context, "interlude_intro_ms", timing.introThresholdMs.toInt())
        val gap = labInt(context, "interlude_gap_ms", timing.gapThresholdMs.toInt())
        val hold = labInt(context, "interlude_hold_ms", timing.holdMs.toInt())
        val switch = labInt(
            context, "interlude_switch_before_next_ms", timing.switchBeforeNextMs.toInt()
        )
        // 念のため、読み出し時にも範囲へ収める（保存後に壊れても落ちない）。
        return timing.copy(
            introThresholdMs = intro.toLong().coerceIn(0, 30_000),
            gapThresholdMs = gap.toLong().coerceIn(0, 30_000),
            holdMs = hold.toLong().coerceIn(0, 30_000),
            switchBeforeNextMs = switch.toLong().coerceIn(0, 30_000),
            fadeMs = timing.fadeMs.coerceIn(0, 2_000),
            offsetMs = timing.offsetMs.coerceIn(-2_000, 2_000),
            refreshIntervalMs = timing.refreshIntervalMs.coerceIn(250, 5_000)
        )
    }

    fun colorPreset(context: Context, id: String): RemoteColorPreset? {
        if (id.isBlank()) return null
        return config(context)?.colorPresets?.firstOrNull { it.id == id }
    }

    fun colorPresets(context: Context): List<RemoteColorPreset> =
        config(context)?.colorPresets ?: emptyList()

    fun widgetPreset(context: Context, id: String): RemoteWidgetPreset? {
        if (id.isBlank()) return null
        return config(context)?.widgetPresets?.firstOrNull { it.id == id }
    }

    /**
     * v3.3-beta3: 外部のデザインプリセットが効くデザインか。
     *
     * 標準・ジャケットぼかし・2色背景は同じ XML レイアウトで背景だけを
     * 差し替えるので適用できる。円形・円形（丸ジャケ）・レコード・全面ジャケットは
     * 描画（キャンバス／専用レイアウト）が別で、背景 1 枚に置き換えられないため
     * 対象外にする（UI にも「適用されません」と出す）。
     */
    fun widgetPresetSupported(design: String): Boolean =
        when (M3Design.normalize(design)) {
            M3Design.CLASSIC, M3Design.BLUR1, M3Design.TWOTONE -> true
            else -> false
        }

    fun widgetPresets(context: Context): List<RemoteWidgetPreset> =
        config(context)?.widgetPresets ?: emptyList()

    /** 表示してよい Tips だけ（`target` / `condition` は APK 側の許可リストで評価）。 */
    fun tips(context: Context): List<RemoteTip> {
        val all = config(context)?.tips ?: return emptyList()
        return RemoteTipGate.visibleTips(context, all)
    }

    /**
     * 外部設定で追加された対応アプリ。
     *
     * JSON にパッケージ名があっても、APK 側の取得方式（media_session だけ）で
     * 読めるものだけ。有効で、方式が実装済みのものに限る。
     */
    fun extraSupportedPackages(context: Context): Set<String> {
        val apps = config(context)?.supportedApps ?: return emptySet()
        return apps.filter { it.enabled && RemoteConfigValidator.METADATA_STRATEGIES.contains(it.metadataStrategy) }
            .map { it.packageName }
            .toSet()
    }

    /**
     * v3.3-beta4: 設定画面に出す「外部で追加された対応アプリ」。
     *
     * [extraSupportedPackages] と同じ判定（有効・実装済みの取得方式）を、
     * 並び順と表示名のためにそのまま返す。標準 10 アプリは [PLAYER_ROWS] が
     * 出すので、ここには含めない（重複表示を防ぐ）。
     */
    fun remoteApps(context: Context): List<RemoteSupportedApp> {
        val apps = config(context)?.supportedApps ?: return emptyList()
        return apps.filter {
            it.enabled &&
                RemoteConfigValidator.METADATA_STRATEGIES.contains(it.metadataStrategy) &&
                !NowPlaying.SUPPORTED_PACKAGES.contains(it.packageName)
        }
    }

    /**
     * 曲名・アーティスト名・歌詞検索の補正（[RemoteConfigValidator.OPERATIONS] だけ）。
     *
     * v3.3-beta2: `target` ごとに **許可された補正ルールだけ** を適用する。
     *  - `title`  : 曲名用ルール（`titleNormalization` の `target == "title"`）
     *  - `artist` : アーティスト名用ルール（`titleNormalization` の `target == "artist"`）
     *  - `lyrics` : 歌詞検索用ルール（`lyricsNormalization`）
     *  - 未知の target: 補正せず、元の文字列を返す
     * 「曲名用ルールをアーティスト名にも」といったフォールバックはしない
     * （`- Remastered` の削除がアーティスト名に効いてしまうため）。
     *
     * @param target `title` / `artist` / `lyrics`
     */
    fun normalize(context: Context, target: String, text: String): String {
        if (text.isBlank()) return text
        if (target != "title" && target != "artist" && target != "lyrics") return text
        val config = config(context) ?: return text
        val sets = when (target) {
            "lyrics" -> config.lyricsNormalization
            else -> config.titleNormalization.filter { it.target == target }
        }
        if (sets.isEmpty()) return text
        var out = text
        for (set in sets) {
            out = RemoteConfigValidator.applyRules(out, set.rules)
        }
        return out.ifBlank { text }
    }

    /** 歌詞検索の前に整える（曲名・アーティスト名）。 */
    fun normalizeQuery(context: Context, title: String, artist: String): Pair<String, String> =
        normalize(context, "title", title) to normalize(context, "artist", artist)
}
