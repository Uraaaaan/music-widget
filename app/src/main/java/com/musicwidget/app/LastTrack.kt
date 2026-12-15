package com.musicwidget.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.util.concurrent.Executors

/**
 * v2.1-beta3.0.4: 最後に聴いていた曲（曲名・アーティスト・ジャケ写）を残しておく。
 *
 * ウィジェットは **アプリのプロセスとは別のタイミングで起こされる**。
 * 曲名とジャケ写は [NowPlaying] のメモリにしか無かったので、プロセスが
 * 一度終わると（タスクキル・メモリ回収・再起動）、ホームのウィジェットだけが
 * 何も知らない状態になり、`Music` と音符のプレースホルダだけが残っていた
 * （＝「M3 のウィジェットが壊れている」に見えていたもの）。
 *
 * ここでは曲が変わるたびに
 *   - 曲名・アーティストを SharedPreferences に
 *   - ジャケ写を filesDir/last_art.png に（最大 320px、PNG）
 * だけ残しておき、ウィジェットの更新時に [restore] で [NowPlaying] に戻す。
 * ネットワークも他アプリの権限も要らず、`last_art.png` はアプリ専用領域の中。
 */
object LastTrack {

    private const val PREFS = "widget_prefs"
    private const val KEY_TITLE = "last_track_title"
    private const val KEY_ARTIST = "last_track_artist"

    /**
     * v3.3-beta4: その曲を届けたアプリ。既存のキー（曲名・アーティスト・
     * last_art.png）はそのままで、**追加のキーを1つ増やすだけ**（形式は変えない）。
     */
    private const val KEY_PACKAGE = "last_track_package"
    private const val ART_FILE = "last_art.png"
    private const val ART_PX = 320

    /** 書き込みは1本のスレッドに並べる（曲送りの連打で順序が入れ替わらないように）。 */
    private val writer = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "last-track").apply { isDaemon = true }
    }

    /**
     * v3.3-beta5: 保存と削除の順序を守るための世代番号（指示書 1-3）。
     *
     * [clear] のたびに1つ進む。書き込みは「予約したときの世代」を覚えておき、
     * 実行するときに世代が変わっていたら **何もしない**。これで、完全初期化の
     * 前に予約された古い書き込みが、あとから `last_art.png` を作り直さない。
     */
    private val generation = java.util.concurrent.atomic.AtomicLong(0L)

    /** ジャケット画像の書き込み・削除を直列にするための錠（書き込み中の削除を防ぐ）。 */
    private val artLock = Any()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun artFile(context: Context) = File(context.applicationContext.filesDir, ART_FILE)

    /** いま読める「最後の曲」の曲名（無ければ空）。 */
    fun title(context: Context): String = prefs(context).getString(KEY_TITLE, "").orEmpty()

    fun artist(context: Context): String = prefs(context).getString(KEY_ARTIST, "").orEmpty()

    /** v3.3-beta4: その曲を届けたアプリ（未保存なら null）。 */
    fun packageName(context: Context): String? =
        prefs(context).getString(KEY_PACKAGE, null)?.takeIf { it.isNotBlank() }

    /**
     * 曲が変わったとき（と再生中にメタデータが届いたとき）に呼ぶ。
     * 同じ曲なら何もしない。ジャケ写は裏のスレッドで書く。
     *
     * v3.3-beta4: [packageName] はその曲を届けたアプリ。省略すると保存しない
     * （古い呼び出し側との互換）。
     *
     * v3.3-beta6（指示書 1-2）: リセットとの関係をはっきりさせる。
     *  - **リセット前に予約された書き込み**（画像の生成待ちで、まだ実行されていない
     *    もの）は、世代番号が変わるので捨てられる。
     *  - **リセット後に届いた再生情報**（新しい観測）は、ふつうに保存される。
     *    音楽が鳴っていれば、その曲が次回の「最後の曲」になる（これは正しい）。
     *    ただし LastTrack 自体は callback の新旧を判定できないため、呼び出し側
     *    （NowPlaying / MusicNotificationListener）で世代を検証してから save する。
     */
    fun save(context: Context, title: String, artist: String, art: Bitmap?, packageName: String? = null) {
        if (title.isBlank()) return
        val app = context.applicationContext
        val store = prefs(app)
        val sameTitle = store.getString(KEY_TITLE, "") == title
        val sameArtist = store.getString(KEY_ARTIST, "") == artist
        if (!sameTitle || !sameArtist) {
            store.edit().putString(KEY_TITLE, title).putString(KEY_ARTIST, artist).apply()
        }
        // v3.3-beta4: 開く先のアプリも一緒に残す（プロセス再起動後の復元用）。
        if (!packageName.isNullOrBlank() && store.getString(KEY_PACKAGE, null) != packageName) {
            store.edit().putString(KEY_PACKAGE, packageName).apply()
        }
        // v3.3-beta5: この書き込みが有効な世代（[clear] より前の予約か）を控える。
        val gen = generation.get()
        if (art == null) {
            // v3.2.1（追加レビュー）: 曲が変わったのにジャケ写がまだ届いていない
            // （Apple Music の 1.5 秒のグレース）とき、前の曲の絵をこの曲のものとして
            // 残さない。残すと、プロセスが落ちたあとの復元で「新しい曲名＋前の曲の
            // ジャケ写」になる。絵が届いたときにもう一度保存される。
            if (!sameTitle || !sameArtist) {
                lastArtKey = ""
                try {
                    // 書き込みと同じ1本のスレッドに並べる（先に予約された
                    // 前の曲の書き込みが、この削除のあとに復活しないように）。
                    writer.execute {
                        if (generation.get() == gen) synchronized(artLock) { deleteArtFiles(app) }
                    }
                } catch (t: Throwable) {
                    // 書き込みスレッドが止まっていても、曲名だけは残っている。
                }
            }
            return
        }
        val key = "${title}|$artist"
        if (sameTitle && sameArtist && lastArtKey == key && artFile(app).exists()) return
        lastArtKey = key
        val bitmap = art
        try {
            writer.execute { writeArt(app, bitmap, gen) }
        } catch (e: Exception) {
            // 書き込みスレッドが止まっていても、曲名だけは残っている。
        }
    }

    private var lastArtKey: String = ""

    /**
     * v3.3-beta6（指示書 1-2）: ジャケット画像の書き込みをテストから止めるための
     * 関門。本番では null（[writeArt] はその場で実行する）。
     *
     * 並行処理を `Thread.sleep` の当て推量で確かめないために置いた。テストは
     * ここで書き込みを止め、その間に [clear] を実行し、待機を解いて
     * 「削除のあとに画像が復活しない」ことを **確実な順序** で確かめる。
     */
    @Volatile
    internal var artWriteGate: ((Runnable) -> Unit)? = null

    private fun writeArt(context: Context, art: Bitmap, gen: Long) {
        val task = Runnable {
            synchronized(artLock) {
                // v3.3-beta5: 予約したあとに [clear] されていたら書かない。
                if (generation.get() != gen) return@Runnable
                writeArtLocked(context, art)
            }
        }
        val gate = artWriteGate
        if (gate != null) gate.invoke(task) else task.run()
    }

    private fun writeArtLocked(context: Context, art: Bitmap) {
        try {
            val width = art.width
            val height = art.height
            val scale = if (width <= 0 || height <= 0) 1f else {
                minOf(1f, ART_PX.toFloat() / minOf(width, height))
            }
            val target = if (scale >= 1f) art else Bitmap.createScaledBitmap(
                art,
                (width * scale).toInt().coerceAtLeast(1),
                (height * scale).toInt().coerceAtLeast(1),
                true
            )
            val file = artFile(context)
            val temp = File(file.parentFile, "$ART_FILE.tmp")
            temp.outputStream().use { out ->
                target.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            if (file.exists()) file.delete()
            if (!temp.renameTo(file)) {
                // 端末によっては rename が失敗するので、そのまま上書きする。
                temp.copyTo(file, overwrite = true)
                temp.delete()
            }
        } catch (t: Throwable) {
            // ジャケ写が残らなくても、曲名だけでウィジェットは読める。
        }
    }

    /** 保存したジャケ写（無ければ null）。小さな PNG なのでその場で読める。 */
    fun art(context: Context): Bitmap? = try {
        val file = artFile(context)
        if (!file.exists() || file.length() == 0L) null else BitmapFactory.decodeFile(file.absolutePath)
    } catch (t: Throwable) {
        null
    }

    /**
     * [NowPlaying] が空のときだけ、最後に聴いていた曲を戻す。
     * 曲が鳴っていれば何もしない（本物のセッションが優先）。
     */
    fun restore(context: Context): Boolean {
        val savedTitle = title(context)
        if (savedTitle.isBlank()) return false
        val savedArtist = artist(context)
        NowPlaying.title = savedTitle
        NowPlaying.artist = savedArtist
        val art = art(context)
        NowPlaying.albumArt = art
        // v3.2.1（追加レビュー）: 復元した絵が「その曲の絵」であることを記録する
        // （[NowPlaying.albumArtFor] が null を返し続けるのを防ぐ）。
        if (art != null) NowPlaying.artTrackKey = NowPlaying.trackKey(savedTitle, savedArtist)
        return true
    }

    /**
     * リセット用（完全初期化・テスト）。
     *
     * v3.3-beta5（指示書 1-3）: 世代番号を進めてから消す。以前は削除だけをその場で
     * 行っていたため、**先に予約されていた書き込み** が削除のあとに走って
     * `last_art.png` が復活することがあった。いまは予約時の世代と今の世代が
     * 違えば書き込みを捨てるので、古いコールバック（[MusicNotificationListener] や
     * [AppState.fullReset] の前後）からも復活しない。
     *
     * v3.3-beta6（指示書 1-3）: 戻り値を [ClearResult] にした。以前は Boolean で
     * 「設定・画像・一時ファイルのどれが失敗したか」が分からず、画面でも
     * 成功扱いにしていた。いまは項目ごとに返し、失敗した項目を
     * [ResetCleanup] に記録して、設定画面から再試行できるようにする。
     *
     * @return 項目ごとの結果（全部消せたときだけ [ClearResult.ok] が true）
     */
    fun clear(context: Context): ClearResult {
        val app = context.applicationContext
        lastArtKey = ""
        // ここより前に予約された書き込みを、すべて無効にする。
        generation.incrementAndGet()
        val prefsCleared = try {
            prefs(app).edit().remove(KEY_TITLE).remove(KEY_ARTIST).remove(KEY_PACKAGE).commit()
        } catch (t: Throwable) {
            false
        }
        val files = synchronized(artLock) { deleteArtFiles(app) }
        return ClearResult(prefsCleared, files.first, files.second)
    }

    /**
     * v3.3-beta6: [clear] の結果。失敗した項目を識別できるようにする。
     *
     * 失敗は珍しいが（他のプロセスがファイルを開いている・読み取り専用など）、
     * 起きたときに「成功しました」と出すのは嘘になる。画面はこの値を見て、
     * 消せなかった項目だけを名指しして再試行を出す。
     */
    data class ClearResult(
        /** 曲名・アーティスト名・アプリ名の設定（widget_prefs）を消せたか。 */
        val settings: Boolean,
        /** ジャケット画像（last_art.png）を消せたか。 */
        val art: Boolean,
        /** 書きかけの一時ファイル（last_art.png.tmp）を消せたか。 */
        val temp: Boolean
    ) {
        val ok: Boolean get() = settings && art && temp

        /** 消せなかった項目の ID（[ITEMS] の順）。 */
        val failed: List<String>
            get() = buildList {
                if (!settings) add(SETTINGS)
                if (!art) add(ART)
                if (!temp) add(TEMP)
            }

        companion object {
            const val SETTINGS = "settings"
            const val ART = "art"
            const val TEMP = "temp"

            /** 記録できる項目（この順で画面に出す）。 */
            val ITEMS = listOf(SETTINGS, ART, TEMP)
        }
    }

    /**
     * v3.3-beta5: ジャケット画像と、書きかけの一時ファイルを消す。
     *
     * v3.3-beta6: 項目ごとに返す（どちらが消せなかったかを画面に伝えるため）。
     *
     * @return first = ジャケット画像を消せたか、second = 一時ファイルを消せたか
     *         （どちらも「もう無い」状態なら true）
     */
    private fun deleteArtFiles(context: Context): Pair<Boolean, Boolean> {
        fun delete(file: File): Boolean = try {
            !file.exists() || file.delete()
        } catch (t: Throwable) {
            false
        }
        val art = delete(artFile(context))
        val temp = delete(File(context.filesDir, "$ART_FILE.tmp"))
        return art to temp
    }
}
