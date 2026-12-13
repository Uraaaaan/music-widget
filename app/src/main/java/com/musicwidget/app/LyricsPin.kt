package com.musicwidget.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * v3.3-beta2: 「歌詞の指定」— 曲ごとに LRCLIB のトラックを固定する。
 *
 * ラボの画面から「曲名」と LRCLIB の URL を登録しておくと、その曲はふつうの
 * 検索をせず、指定したトラックの歌詞を取る。自動検索で別バージョンの歌詞を
 * 拾ってしまう曲（例: アーティスト名だけ日本語の英語曲）のための逃げ道。
 *
 * 安全のための決まり:
 *  - 受け付ける URL は **`https://lrclib.net/tracks/{数字}`** または
 *    **`https://lrclib.net/api/get/{数字}`** だけ。ドメイン・スキーム・
 *    パスをここで厳密に検査し、それ以外は登録できない。
 *  - 通信先は数字の ID から組み立てた `https://lrclib.net/api/get/{id}` だけ
 *    （JSON に書かれた URL をそのまま叩かない）。
 *  - 保存先は `widget_prefs`（`music_now.xml` とは別）。Android の自動
 *    バックアップの対象外（バックアップ XML は `music_now.xml` だけ）。
 */
object LyricsPin {

    private const val KEY = "lyrics_pins"

    /** 1件の指定。 */
    data class Pin(val title: String, val trackId: Long) {
        val url: String get() = apiUrl(trackId)
    }

    /** 登録の結果（成功なら [error] は null）。 */
    data class Result(val ok: Boolean, val error: String? = null)

    /** LRCLIB のトラック URL（指定 ID から組み立てる。外の URL は使わない）。 */
    fun apiUrl(id: Long): String = "https://lrclib.net/api/get/$id"

    /** 曲名の比較用の正規化（前後の空白を落として小文字化）。 */
    fun normalizeTitle(title: String): String = title.trim().lowercase()

    /**
     * 入力された URL から、LRCLIB のトラック ID を取り出す。
     *
     * 受け付けるのは HTTPS の `lrclib.net` の
     * `/tracks/{数字}` と `/api/get/{数字}` だけ。クエリ・フラグメント・
     * 認証情報・別ポートは付けられない。
     */
    fun trackIdFromUrl(input: String): Long? {
        val text = input.trim()
        if (text.isEmpty() || text.length > 200) return null
        if (!text.startsWith("https://", ignoreCase = true)) return null
        val uri = try {
            java.net.URI(text)
        } catch (t: Throwable) {
            return null
        }
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        val host = uri.host?.lowercase() ?: return null
        if (host != "lrclib.net" && host != "www.lrclib.net") return null
        if (uri.userInfo != null || uri.port != -1) return null
        if (uri.query != null || uri.fragment != null) return null
        val path = uri.path ?: return null
        val idText = when {
            path.startsWith("/tracks/") -> path.removePrefix("/tracks/")
            path.startsWith("/api/get/") -> path.removePrefix("/api/get/")
            else -> return null
        }
        if (!ID_PATTERN.matches(idText)) return null
        val id = idText.toLongOrNull() ?: return null
        return id.takeIf { it in 1..MAX_ID }
    }

    /** 登録（同じ曲名は上書き）。 */
    fun add(context: Context, title: String, url: String): Result {
        val name = title.trim()
        if (name.isEmpty()) return Result(false, "曲名を入れてください")
        if (name.length > 200) return Result(false, "曲名が長すぎます")
        val id = trackIdFromUrl(url)
            ?: return Result(false, "https://lrclib.net/tracks/数字 の形式で入れてください")
        val pins = read(context)
        pins[normalizeTitle(name)] = Pin(name, id)
        write(context, pins)
        return Result(true)
    }

    /** 登録を消す。 */
    fun remove(context: Context, title: String) {
        val pins = read(context)
        if (pins.remove(normalizeTitle(title)) != null) write(context, pins)
    }

    /** 登録済みの一覧（登録した順）。 */
    fun all(context: Context): List<Pin> = read(context).values.toList()

    /** この曲名の指定（無ければ null）。 */
    fun find(context: Context, title: String): Pin? =
        read(context)[normalizeTitle(title)]

    /** 完全初期化で呼ぶ。 */
    fun clear(context: Context) {
        try {
            WidgetPrefs.store(context).edit().remove(KEY).apply()
        } catch (t: Throwable) {
            // 消せなくても起動は続ける。
        }
    }

    // ------------------------------------------------------------ 保存形式 --//

    private fun read(context: Context): LinkedHashMap<String, Pin> {
        val out = LinkedHashMap<String, Pin>()
        val raw = try {
            WidgetPrefs.store(context).getString(KEY, null)
        } catch (t: Throwable) {
            null
        } ?: return out
        try {
            val array = JSONArray(raw)
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val title = item.optString("title").trim()
                val id = item.optLong("trackId", 0L)
                if (title.isEmpty() || id !in 1..MAX_ID) continue
                out[normalizeTitle(title)] = Pin(title, id)
            }
        } catch (t: Throwable) {
            // 壊れていたら空として扱う（クラッシュしない）。
            return LinkedHashMap()
        }
        return out
    }

    private fun write(context: Context, pins: LinkedHashMap<String, Pin>) {
        val array = JSONArray()
        for (pin in pins.values) {
            array.put(JSONObject().put("title", pin.title).put("trackId", pin.trackId))
        }
        try {
            WidgetPrefs.store(context).edit().putString(KEY, array.toString()).apply()
        } catch (t: Throwable) {
            // 保存できなくてもクラッシュさせない（次の操作でやり直せる）。
        }
    }

    private val ID_PATTERN = Regex("[0-9]{1,18}")

    /** LRCLIB のトラック ID の上限（Long に収まる範囲。実在する ID より十分大きい）。 */
    private const val MAX_ID = 9_999_999_999_999_999L
}
