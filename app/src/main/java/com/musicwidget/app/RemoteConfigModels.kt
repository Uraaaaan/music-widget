package com.musicwidget.app

/**
 * v3.3-beta1: 外部設定（GitHub の署名済み JSON）のデータ形。
 *
 * ここに並ぶのは **APK 側が解釈できる設定データだけ**。JSON に書かれた
 * クラス名・メソッド名・URL・正規表現・Intent を実行する仕組みは持たない。
 * すべて [RemoteConfigValidator] を通ってから、この形になる。
 */
const val REMOTE_SCHEMA_VERSION = 1

/** 1回の取得・適用の状態（設定画面と保存値で共有する ID）。 */
object RemoteConfigStatus {

    const val NONE = "none"                 // まだ一度も取得していない
    const val OK = "ok"                     // 正常に適用した
    const val FETCH_FAILED = "fetch_failed" // 通信できなかった
    const val SIGNATURE_FAILED = "signature_failed"
    const val INVALID = "invalid"           // JSON の形・値域が不正
    const val EXPIRED = "expired"           // expiresAt が過去
    const val ROLLBACK = "rollback"         // configVersion の巻き戻し・同一版の内容変更
    const val OLD_APP = "old_app"           // minAppVersionCode がこのアプリより新しい
    const val TOO_LARGE = "too_large"       // サイズ上限超過
    const val DISABLED = "disabled"         // 外部設定が OFF

    /** 期限切れ・古い設定を使っているときの表示（[OK] 以外は「標準設定」）。 */
    fun isApplied(status: String): Boolean = status == OK
}

/** 色の指定（#RRGGBB / #AARRGGBB のみ許可）。 */
data class RemoteColor(val argb: Int)

/** グラデーション（linear だけ。角度は 0..360）。 */
data class RemoteGradient(
    val type: String,
    val colors: List<Int>,
    val angle: Int
)

/** カラー・グラデーションのプリセット。 */
data class RemoteColorPreset(
    val id: String,
    val name: String,
    val backgroundColor: Int?,
    val textColor: Int?,
    val accentColor: Int?,
    val gradient: RemoteGradient?
)

/** ラボ機能の値（APK 側で定義したキーだけ。int / boolean のみ）。 */
sealed class RemoteLabValue {
    data class Number(val value: Int) : RemoteLabValue()
    data class Flag(val value: Boolean) : RemoteLabValue()
}

/** 使い方 Tips（プレーンテキストだけ。HTML / Markdown / URL は不可）。 */
data class RemoteTip(
    val id: String,
    val title: String,
    val body: String,
    val order: Int,
    val target: String?,
    val condition: String?
)

/** 対応音楽アプリ（取得方式は APK 側で実装済みのものだけ）。 */
data class RemoteSupportedApp(
    val packageName: String,
    val displayName: String,
    val enabled: Boolean,
    val metadataStrategy: String,
    val normalizationProfile: String?
)

/** 曲名・アーティスト名・歌詞検索の補正ルール（ホワイトリスト命令のみ）。 */
data class RemoteNormalizationRule(
    val operation: String,
    val value: String?,
    val from: String?,
    val to: String?
)

data class RemoteNormalization(
    val id: String,
    val target: String,
    val rules: List<RemoteNormalizationRule>
)

/**
 * 歌詞表示・間奏判定の調整値（すべてミリ秒）。
 *
 * 省略された項目は APK 側の既定値（[Lrc] の定数）を使う。
 */
data class RemoteLyricsTiming(
    val introThresholdMs: Long = Lrc.INTERLUDE_INTRO_MS,
    val gapThresholdMs: Long = Lrc.INTERLUDE_GAP_MS,
    val holdMs: Long = Lrc.INTERLUDE_HOLD_MS,
    val switchBeforeNextMs: Long = Lrc.INTERLUDE_SWITCH_BEFORE_NEXT_MS,
    val fadeMs: Long = 0L,
    val offsetMs: Long = 0L,
    val refreshIntervalMs: Long = 1000L
)

/** 汎用デザインの描画要素（許可した種類だけ）。 */
data class RemoteDesignElement(
    val type: String,
    /** 正規化座標（0..1）。 */
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val radius: Float,
    val color: Int,
    val alpha: Int,
    val strokeWidth: Float,
    val gradient: RemoteGradient?
)

/** 汎用デザインで出す既存の表示要素。 */
data class RemoteDesignComponents(
    val title: Boolean = true,
    val artist: Boolean = true,
    val lyrics: Boolean = false,
    val albumArt: Boolean = true,
    val progress: Boolean = true,
    val playPause: Boolean = true
)

/** 汎用ウィジェットデザイン（JSON プリセット）。 */
data class RemoteWidgetPreset(
    val id: String,
    val name: String,
    val renderer: String,
    val background: RemoteGradient?,
    val backgroundColor: Int?,
    val elements: List<RemoteDesignElement>,
    val components: RemoteDesignComponents
)

/** 1つの署名済み設定。 */
data class RemoteConfig(
    val configVersion: Int,
    val generatedAt: Long,
    val expiresAt: Long,
    val minAppVersionCode: Int,
    val colorPresets: List<RemoteColorPreset>,
    val labSettings: Map<String, RemoteLabValue>,
    val tips: List<RemoteTip>,
    val lyricsTiming: RemoteLyricsTiming,
    val supportedApps: List<RemoteSupportedApp>,
    val titleNormalization: List<RemoteNormalization>,
    val lyricsNormalization: List<RemoteNormalization>,
    val widgetPresets: List<RemoteWidgetPreset>
) {
    fun labInt(key: String): Int? = (labSettings[key] as? RemoteLabValue.Number)?.value
    fun labBool(key: String): Boolean? = (labSettings[key] as? RemoteLabValue.Flag)?.value
}

/** 画面・保存値に出す「いまの外部設定」のスナップショット。 */
data class RemoteConfigState(
    val enabled: Boolean,
    val status: String,
    val version: Int,
    val fetchedAt: Long,
    val expiresAt: Long,
    val applied: Boolean,
    val fromCache: Boolean
)
