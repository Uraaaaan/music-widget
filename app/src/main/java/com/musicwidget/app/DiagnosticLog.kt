package com.musicwidget.app

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * v3.3.6: 開発者オプションの「診断ログ」。
 *
 * 実機デバッグ用に、通知リスナー・メディアセッション・再生操作・ウィジェット更新・
 * 外部設定・at Music 集計・更新確認の出来事を **メモリ上のリングバッファ** にだけ残す。
 *
 *  - 端末に保存しない（アプリのプロセスが終わると消える）。
 *  - 外部へ送信しない（ネットワーク・共有の経路を持たない）。
 *  - 曲名・アーティスト名・アルバム名・歌詞・通知本文などの利用者データは入れない
 *    （呼び出し側が技術的な状態だけを渡す）。
 *  - Apple Music の通知操作ボタン（Action）のタイトルは、既知の固定ラベル
 *    （再生・一時停止・前へ・次へ 等）だけを記録し、想定外の文字列は
 *    `other(len=N)` に置き換える（[sanitizeActionTitle]）。
 *  - 上限 [MAX_ENTRIES] を超えたら古いものから捨てる。
 */
object DiagnosticLog {

    /** 残す行数の上限（リングバッファ）。 */
    internal const val MAX_ENTRIES = 500

    /** 1行の最大文字数（異常に長い行で画面が埋まらないように）。 */
    internal const val MAX_LINE_CHARS = 300

    private val lock = Any()
    private val entries = ArrayDeque<String>()
    private val timeFormat = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    /** 記録する。フォーマット: `MM-dd HH:mm:ss.SSS [tag] message`。 */
    fun add(tag: String, message: String) {
        try {
            synchronized(lock) {
                val stamp = timeFormat.format(Date())
                val line = "$stamp [$tag] ${message.replace('\n', ' ').replace('\r', ' ')}"
                    .take(MAX_LINE_CHARS)
                if (entries.size >= MAX_ENTRIES) entries.removeFirst()
                entries.addLast(line)
            }
        } catch (t: Throwable) {
            // 診断ログの失敗でアプリの動作を止めない。
        }
    }

    /** いま保持している行（古い順）。 */
    fun lines(): List<String> = synchronized(lock) { entries.toList() }

    /** コピー用の全文。 */
    fun text(): String = lines().joinToString("\n")

    /** すべて消す（開発者オプションの「ログをクリア」）。 */
    fun clear() {
        synchronized(lock) { entries.clear() }
    }

    /** テスト用: 空に戻す。 */
    internal fun resetForTest() = clear()

    /**
     * 通知 Action のタイトルをログ用に安全な形へ整える。
     *
     * 既知のメディア操作ボタンの固定ラベルだけをそのまま残し、それ以外は
     * 文字列の中身を記録せず長さだけにする（通知由来の想定外の文字列＝
     * 曲名や通知本文が紛れ込む可能性をログへ持ち込まない）。
     */
    internal fun sanitizeActionTitle(title: String?): String {
        val trimmed = title?.trim().orEmpty()
        if (trimmed.isEmpty()) return "none"
        val key = trimmed.lowercase(Locale.ROOT)
        return if (key in KNOWN_ACTION_TITLES) trimmed else "other(len=${trimmed.length})"
    }

    /** 既知のメディア操作ボタンのラベル（小文字比較）。 */
    private val KNOWN_ACTION_TITLES = setOf(
        // 日本語（Apple Music の通知 Action で確認した表記を含む）
        "前のアイテム", "前へ", "前の曲", "前のトラック", "前の項目",
        "一時停止", "再生", "再開", "再生する", "再生/一時停止", "再生／一時停止",
        "次のアイテム", "次へ", "次の曲", "次のトラック", "次の項目",
        "停止", "早送り", "巻き戻し",
        // 英語
        "previous", "previous track", "previous item", "prev", "back",
        "play", "pause", "resume", "play/pause", "play / pause",
        "next", "next track", "next item", "skip to next", "skip to previous",
        "stop", "rewind", "fast forward"
    )
}
