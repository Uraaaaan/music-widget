package com.musicwidget.app

/**
 * v3.3-beta7: いまの版の変更点（リソース）を1か所で決める。
 *
 * 起動したときのお知らせ（`UpdateNoticeDialog`）と、「設定 > その他 > 更新履歴」
 * （`UpdatesDetail`）は、以前はそれぞれが文字列を直接指していた。更新履歴だけが
 * `update_322_changes`（v3.2.2）を指したままになっていて、いまの版を入れても
 * 古い内容が出ていた（本人の指摘）。
 *
 * 版ごとの文面は `update_33_changes` 以降の `update_33b*_changes` にある。
 * 新しい版を出すときは、この `when` に1行足すだけで、両方に反映される。
 */
object Changelog {

    /** 安定版 v3.3 系の文面（個別の beta が無いとき）。 */
    val FALLBACK_RES: Int = R.string.update_33_changes

    /**
     * `versionName` に対応する変更点。判別できない版では v3.3 系の文面を返す
     * （空の文面は出さない）。
     */
    fun latestRes(versionName: String = BuildConfig.VERSION_NAME): Int = when {
        // v4.0-beta1.0: デザインタブ統合・おやすみタイマー・多言語化・アルバムカラー・at Music 刷新・for Tab・すれ違い共有。
        versionName.contains("4.0-beta1") -> R.string.update_40b1_changes
        // v4.0-beta0.0: 機能追加なしのコード整理版。
        versionName.trim() == "4.0-beta0.0" || versionName.contains("4.0-beta0") ->
            R.string.update_40b0_changes
        // v3.3.6: APK 直リンク・楽天ミュージック標準対応・at Music 60% 等。
        versionName.trim() == "3.3.6" || versionName.contains("3.3.6") ->
            R.string.update_336_changes
        // v3.3.5: Apple Music の通知 Action 対応・確定バグ修正・整理。
        versionName.trim() == "3.3.5" || versionName.contains("3.3.5") ->
            R.string.update_335_changes
        // v3.3.4: ボタン復旧・セッション死角・更新の軽量化・描画の安定化。
        versionName.trim() == "3.3.4" || versionName.contains("3.3.4") ->
            R.string.update_334_changes
        // v3.3.3: M3 の歌詞更新停止と操作ボタン無反応の修正。
        versionName.trim() == "3.3.3" || versionName.contains("3.3.3") ->
            R.string.update_333_changes
        // v3.3.2: 監査指摘・バグ潰しと新機能（除外・Markdown・バーの密着）。
        versionName.trim() == "3.3.2" || versionName.contains("3.3.2") ->
            R.string.update_332_changes
        // v3.3.1: 安定版の更新履歴・更新後ポップアップ。
        versionName.trim() == "3.3.1" || versionName.contains("3.3.1") ->
            R.string.update_331_changes
        versionName.contains("beta7") -> R.string.update_33b7_changes
        versionName.contains("beta6") -> R.string.update_33b6_changes
        versionName.contains("beta5") -> R.string.update_33b5_changes
        versionName.contains("beta4") -> R.string.update_33b4_changes
        versionName.contains("beta3") -> R.string.update_33b3_changes
        versionName.contains("beta2") -> R.string.update_33b2_changes
        else -> FALLBACK_RES
    }
}
