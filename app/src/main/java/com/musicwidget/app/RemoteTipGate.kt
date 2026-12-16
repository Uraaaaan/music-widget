package com.musicwidget.app

import android.content.Context

/**
 * v3.3-beta2: 外部設定（署名済み JSON）の Tips を、APK 側の許可リストで絞る。
 *
 * JSON には `target`（どの機能についての Tips か）と `condition`（出す条件）が
 * 書けるが、**JSON に任意の条件式を実行させない**。ここで知っている値だけを
 * 評価し、知らない `target` / `condition` は表示しない（安全側）。
 * `target` も `condition` も省略された Tips は、これまでどおり表示する。
 *
 * target の意味（[TARGETS]）:
 *  - `design`    : デザイン（見た目）の設定
 *  - `shape`     : 形（枠・ジャケット・ボタン）の設定
 *  - `full_cover`: 全面ジャケット
 *  - `lyrics`    : 歌詞・間奏
 *  - `remote`    : 外部設定そのもの
 *  - `at_music`  : at Music（再生の集計）
 *  - `lab`       : ラボ（試験的な機能）
 *
 * condition の意味（[CONDITIONS]）:
 *  - `always`          : いつでも
 *  - `remote_enabled`  : 外部設定が ON
 *  - `remote_disabled` : 外部設定が未取得・旧バージョンの OFF 保存値
 *  - `beta_on`         : ベータ版の更新を受け取る設定が ON
 *  - `beta_off`        : ベータ版の更新を受け取る設定が OFF
 *  - `lyrics_on`       : 歌詞の表示が ON
 *  - `full_cover`      : 全面ジャケットを選んでいる
 */
object RemoteTipGate {

    /** `target` として意味を知っている値（これ以外は表示しない）。 */
    val TARGETS = setOf("design", "shape", "full_cover", "lyrics", "remote", "at_music", "lab")

    /** `condition` として評価できる値（これ以外は表示しない）。 */
    val CONDITIONS = setOf(
        "always", "remote_enabled", "remote_disabled",
        "beta_on", "beta_off", "lyrics_on", "full_cover"
    )

    /**
     * この Tips をいま表示してよいか。
     *
     * @param remoteEnabled 外部設定が ON か
     * @param betaChannel ベータ版の更新を受け取る設定か
     * @param lyricsOn 歌詞の表示設定
     * @param design いま選んでいる Material 3 のデザイン
     */
    fun visible(
        tip: RemoteTip,
        remoteEnabled: Boolean,
        betaChannel: Boolean,
        lyricsOn: Boolean,
        design: String
    ): Boolean {
        val target = tip.target?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
        if (target != null && !TARGETS.contains(target)) return false
        val condition = tip.condition?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
        if (condition == null) return true
        if (!CONDITIONS.contains(condition)) return false
        return when (condition) {
            "always" -> true
            "remote_enabled" -> remoteEnabled
            "remote_disabled" -> !remoteEnabled
            "beta_on" -> betaChannel
            "beta_off" -> !betaChannel
            "lyrics_on" -> lyricsOn
            "full_cover" -> M3Design.normalize(design) == M3Design.FULL_COVER
            else -> false
        }
    }

    /** いまの設定から、表示する Tips だけを返す。 */
    fun visibleTips(context: Context, tips: List<RemoteTip>): List<RemoteTip> {
        val remoteEnabled = RemoteConfigManager.isEnabled(context)
        val betaChannel = WidgetPrefs.betaChannel(context)
        val lyricsOn = WidgetPrefs.showLyrics(context)
        val design = WidgetPrefs.m3Design(context)
        return tips.filter { visible(it, remoteEnabled, betaChannel, lyricsOn, design) }
    }
}
