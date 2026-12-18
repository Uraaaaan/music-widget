package com.musicwidget.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import kotlin.math.roundToInt

/**
 * v3.2: 曲が変わったときの「背景色・ジャケ写」の切り替え。
 *
 * v3.2-bate6: 設定は「フェード切り替え」の ON/OFF と、ON のときの速さ
 * （0.4 / 0.7 / 1.0 秒、既定 0.7 秒）。
 *  - OFF : これまでどおり、次の絵をそのまま出す
 *  - ON  : 前のウィジェット全体の絵（A）と新しい絵（B）を、レイアウトに
 *          最初から入っている ViewFlipper（0.4 / 0.7 / 1.0 秒）に重ね、
 *          in / out のフェードで切り替える。
 *
 * v3.2-bate12: **合成フレームの連続送信** に置き換えた。
 *  - 前の絵と新しい絵を 1/3・2/3（ease-out quad）の割合で混ぜた
 *    2枚のビットマップを作り、90ms 間隔（全体 0.27 秒）で同じウィジェットに送る。
 *    （v3.2-bate15: 3枚・95ms・0.38秒 → 2枚・90ms・0.27秒に短縮）
 *  - 各フレームは「そのウィジェットの実サイズ1枚だけ」の全画面レイアウト
 *    （`widget_fade_frame.xml`）なので軽い。ホーム側の ViewFlipper の
 *    in/out アニメに頼らないため、どのランチャーでも必ず見える。
 *  - 動きは alpha の合成だけ（scale / translate は使わない）。本人の
 *    「アニメーション自体がくそきもい」を受けて、拡大縮小・スライドは廃止。
 *  - フレーム列が1枚も出ないランチャーでも、最後に必ず実物の全体更新が入る。
 *  - ViewFlipper 方式（bate6〜bate11）は併用しない（二重に走ると崩れる）。
 *
 * v3.2-bate4 までの修正はそのまま残している：
 *  - 前後の絵は **実際に置かれているセルの寸法** でキャプチャする
 *    （設計サイズで撮って fitXY で引き伸ばすと、文字・ジャケ写・ボタンが大きく見えた）。
 *  - 通常の更新でも今の絵を保存しておくので、1回目の曲送りから正しい大きさで
 *    フェードできる。
 *  - フェード後の後始末は「枠を隠す部分更新」だけ（全体を描き直さない）。
 */
object WidgetTransition {

    private val handler = Handler(Looper.getMainLooper())

    /** 前回の曲のキー（曲名・アーティスト・長さ・ジャケ写の identity）。 */
    private var lastKey: String = ""

    /** 標準フェード用: 前回のウィジェット全体の絵（縮小）。 */
    private val frames = HashMap<String, Bitmap>()
    private const val FRAME_LIMIT = 12

    /**
     * フェード用キャプチャの倍率。
     *
     * v3.2-bate3: 0.35 → 0.60。0.35 は「メモリと時間を抑える」ための値だったが、
     * 縮小後の絵をホームで拡大するため、ジャケ写のエッジや文字がぼやけていた。
     * 0.60 でも 2×4（340×165dp）で 612×297px 程度に収まる。
     */
    private const val FRAME_SCALE = 0.60f

    /**
     * フェードのアニメが終わったあとの後始末までの余裕。
     *
     * v3.2-bate6: 速さ（0.4 / 0.7 / 1.0 秒）に追従する。アニメより先に枠を
     * 消すと途中で切り替わって見えるため、必ずアニメの長さ + 100ms 待つ。
     */
    private const val FADE_SETTLE_MARGIN_MS = 100L

    /**
     * v3.2-bate11: フェードのステップ2を送るまでの待ち時間（旧 ViewFlipper 方式）。
     *
     * v3.2-bate12: ViewFlipper 方式をやめたので使っていない。合成フレームの
     * 間隔は [frameIntervalMs] が決める。
     */
    @Deprecated("v3.2-bate12: 合成フレーム方式では使わない")
    const val FADE_STEP_TWO_DELAY_MS = 80L

    /**
     * 標準フェードの後始末の世代（新しいフェードで古いタイマーを無効にする）。
     *
     * v3.3.3: 書き換え・読み取りはすべて [lock] の中で行う。`@Volatile` は
     * ロックを取れない場所から誤って読んでも最新値が見えるようにするための保険。
     */
    @Volatile
    private var settleGeneration = 0

    /**
     * v3.2-bate12: フェードの合成フレーム列の世代（ウィジェットごと）。
     *
     * ウィジェットを2つ置いていても、片方の列がもう片方を止めないよう
     * 「スタイル|ID」ごとに持つ。曲が変わったら全部まとめて捨てる（[abort]）。
     */
    private val sequences = HashMap<String, Int>()
    private val activeSequences = HashSet<String>()
    private var sequenceCounter = 0

    /** フレーム列のキー（スタイルとウィジェットID）。 */
    fun sequenceKey(style: String, appWidgetId: Int): String = "$style|$appWidgetId"

    /**
     * v3.2-bate13: 合成フレーム方式の間隔。
     *
     * 本人の「アニメーションが長い」「fps が出ていない」を受けて、全体を
     * 0.38 秒へ短縮した。
     *
     * v3.2-bate15: さらに短くした。中間フレームは **2枚**（1/3・2/3）を
     * **90ms 間隔** で送り、3つ目に実物の全体更新を送る。合計 0.27 秒で、
     * 0.38 秒より明確に短く、かつ One UI Home が間引かない範囲に収める。
     */
    const val MIN_FRAME_INTERVAL_MS = 90L

    /** 短い設定のときの丸め先（90ms）。 */
    const val SHORT_FRAME_INTERVAL_MS = 90L

    /** 中間フレームの枚数（1/3・2/3）。v3.2-bate15: 3 → 2 に短縮。 */
    const val FRAME_COUNT = 2

    /**
     * フレーム間隔（ミリ秒）。全体を（枚数＋1）で割った値。
     *
     * 0.27 秒・2枚なら 270 / 3 = 90ms（フレーム 0ms・90ms、実物 180ms、
     * 後始末 270ms）。[MIN_FRAME_INTERVAL_MS] を下回らせない。
     */
    fun frameIntervalMs(durationMs: Int): Long {
        val slot = durationMs / (FRAME_COUNT + 1).toLong()
        return if (slot < MIN_FRAME_INTERVAL_MS) SHORT_FRAME_INTERVAL_MS
        else slot
    }

    /**
     * 中間フレームの混ぜ具合（0..1）。等間隔ではなく、decelerate（ease-out quad）。
     *
     * 最初の1枚で半分近くまで進み、最後はゆっくり溶けきる。線形だと「等速で
     * パタパタ切り替わる」ように見えて、本人の「すっと溶ける」にならない。
     */
    fun frameAlphas(): List<Float> = (1..FRAME_COUNT).map { i ->
        val x = i.toFloat() / (FRAME_COUNT + 1)
        1f - (1f - x) * (1f - x)
    }

    /** フェード用に作ったフレーム（GC までの保持。RemoteViews が抱えないようにする）。 */
    class CrossFade(
        val bitmaps: List<Bitmap>,
        val intervalMs: Long,
        val alphas: List<Float>
    )

    /**
     * v3.2-bate12: 前の絵と新しい絵を混ぜた中間フレームを作る（alpha の合成だけ）。
     *
     * - 拡大縮小・移動は一切しない（前の絵と新しい絵を同じ矩形に描き、新しい絵を
     *   alpha で重ねるだけ）。
     * - 2枚の大きさが違っても、新しい絵の大きさに合わせて前の絵を引き伸ばす。
     *   （同じウィジェットの実寸で撮っているので通常は一致する。）
     */
    fun crossFadeFrames(previous: Bitmap, fresh: Bitmap, durationMs: Int): CrossFade {
        val alphas = frameAlphas()
        val w = fresh.width.coerceAtLeast(8)
        val h = fresh.height.coerceAtLeast(8)
        val out = ArrayList<Bitmap>(alphas.size)
        val fill = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        val rect = Rect(0, 0, w, h)
        for (alpha in alphas) {
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawBitmap(previous, null, rect, fill)
            val over = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply {
                this.alpha = (alpha.coerceIn(0f, 1f) * 255f).roundToInt()
            }
            canvas.drawBitmap(fresh, null, rect, over)
            out.add(bitmap)
        }
        return CrossFade(out, frameIntervalMs(durationMs), alphas)
    }

    /**
     * v3.2-bate12: フレーム列を始める。返した世代番号が [frameAlive] で生きている間だけ
     * 送ってよい。
     */
    fun beginFrameSequence(key: String, durationMs: Int): Int = synchronized(lock) {
        sequenceCounter++
        sequences[key] = sequenceCounter
        activeSequences.add(key)
        val until = SystemClock.elapsedRealtime() + durationMs + FADE_SETTLE_MARGIN_MS
        if (until > fadeUntilMs) fadeUntilMs = until
        sequenceCounter
    }

    /** そのフレーム列がまだ有効か（曲が変わった・止めた なら false）。 */
    fun frameAlive(key: String, token: Int): Boolean = synchronized(lock) {
        sequences[key] == token
    }

    /** フレーム列が終わった（最後の実物更新を送った）。 */
    fun finishFrameSequence(key: String, token: Int) {
        synchronized(lock) {
            if (sequences[key] != token) return
            sequences.remove(key)
            activeSequences.remove(key)
            if (activeSequences.isEmpty()) fadeUntilMs = 0L
        }
    }

    /** いま動いているフレーム列があるか。 */
    fun hasActiveSequence(): Boolean = synchronized(lock) { activeSequences.isNotEmpty() }

    /** 今回の更新で ViewFlipper のフェードを仕掛けるか。 */
    @Volatile
    var fadeArmed: Boolean = false
        private set

    /** フェードを出している間の期限（この間だけ枠を消さない）。 */
    @Volatile
    private var fadeUntilMs: Long = 0L

    /** 各ウィジェット（スタイル|サイズ）で、いま ViewFlipper が見せている子（0 or 1）。 */
    private val fadeChild = HashMap<String, Int>()

    private val lock = Any()

    data class Observation(
        /** 前回から曲（ジャケ写を含む）が変わったか。 */
        val changed: Boolean,
        /** いまのジャケ写。 */
        val art: Bitmap?,
        /** 曲を見分けるキー（同じ曲の更新かどうかの判定に使う）。 */
        val key: String = ""
    )

    /**
     * いまの曲を見て、前回から変わったかを返す。呼ぶたびに「前回」を更新する。
     *
     * v3.2-bate3: `@Synchronized` にし、曲情報は先にローカルへコピーしてから
     * キーを作る。更新スレッドとアニメ用スレッドが同時に呼んでも、途中で
     * 曲が入れ替わってキーとジャケ写が食い違わないようにする。
     *
     * v3.2-bate8: キーから **ジャケ写の identity を外した**。入れていたため、
     * 曲送りの 1.5 秒後にジャケ写が届くだけで「曲が変わった」と判定され、
     * 同じ曲でもう一度フェードが走っていた（前後の曲・停止と重なって、
     * ボタンが消える・文字が二重になるバグの原因）。
     * フェードは曲（曲名・アーティスト・長さ）が変わったときだけ。
     */
    fun observe(): Observation = synchronized(lock) {
        // v3.3.3: 他のメソッドと同じ lock を使う（@Synchronized は this を
        // ロックするため、同じオブジェクトへのロックが2種類に分かれていた）。
        val art = NowPlaying.albumArt
        val title = NowPlaying.title
        val artist = NowPlaying.artist
        val duration = NowPlaying.durationMs
        val key = trackKey(title, artist, duration)
        val changed = lastKey.isNotEmpty() && key != lastKey
        lastKey = key
        Observation(changed, art, key)
    }

    /** v3.2-bate8: フェードを判断する曲のキー（ジャケ写は含めない）。 */
    internal fun trackKey(title: String, artist: String, durationMs: Long): String =
        "$title\u0000$artist\u0000$durationMs"

    /**
     * v3.2-bate8: 進行中のフェードをやめて、解除する。
     *
     * 曲が変わっていない更新（再生/一時停止・歌詞・シークバー）がフェードの
     * 途中に来たら、重ねた絵を残さず、今の状態の1枚に戻す。
     */
    fun abort() {
        // v3.3.3: fadeUntilMs・settleGeneration も同じ lock の中で更新する。
        synchronized(lock) {
            fadeArmed = false
            fadeUntilMs = 0L
            settleGeneration++
            // v3.2-bate12: 走っているフレーム列も全部捨てる（
            // 新しい曲のフレーム列が古い列に上書きされない）。
            sequences.clear()
            activeSequences.clear()
        }
    }

    fun armFade() {
        fadeArmed = true
        synchronized(lock) { settleGeneration++ }
    }

    /** テスト用: フェードの判定を最初の状態に戻す。 */
    internal fun resetForTest() {
        // v3.3.3: 曲のキーも observe() と同じ lock の中で戻す。
        synchronized(lock) {
            lastKey = ""
            abort()
        }
        synchronized(frames) { frames.clear() }
        synchronized(frames) { fadeChild.clear() }
    }

    fun consumeFade(): Boolean {
        val value = fadeArmed
        fadeArmed = false
        return value
    }

    /**
     * v3.2-bate6: フェードの速さ（実際の anim の長さ + 後始末の余裕）。
     * 設定の 0.4 / 0.7 / 1.0 秒をそのまま使い、100ms 足す。
     */
    fun fadeSettleDelayMs(context: Context): Long =
        WidgetPrefs.fadeDurationMs(context) + FADE_SETTLE_MARGIN_MS

    /**
     * ウィジェット1サイズぶんの見た目を、本番と同じ RemoteViews から1枚の絵にする。
     * 失敗したら null（その場合はフェードせず、普通に切り替える）。
     *
     * v3.2-bate3: **measure / layout は必ず実寸**（widthDp × density）で行い、
     * Bitmap と Canvas の縮小だけを [FRAME_SCALE] で行う。
     */
    fun capture(context: Context, views: RemoteViews, widthDp: Float, heightDp: Float): Bitmap? {
        return try {
            val density = context.resources.displayMetrics.density
            val fullW = (widthDp * density).roundToInt().coerceAtLeast(8)
            val fullH = (heightDp * density).roundToInt().coerceAtLeast(8)
            val parent = FrameLayout(context)
            val view: View = views.apply(context, parent)
            parent.addView(view, FrameLayout.LayoutParams(fullW, fullH))
            // レイアウトは実寸で計算する（ここを縮めると中身が収まらない）。
            parent.measure(
                View.MeasureSpec.makeMeasureSpec(fullW, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(fullH, View.MeasureSpec.EXACTLY)
            )
            parent.layout(0, 0, fullW, fullH)
            val w = (fullW * FRAME_SCALE).roundToInt().coerceAtLeast(8)
            val h = (fullH * FRAME_SCALE).roundToInt().coerceAtLeast(8)
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.scale(FRAME_SCALE, FRAME_SCALE)
            parent.draw(canvas)
            bitmap
        } catch (t: Throwable) {
            null
        }
    }

    /** v3.2-bate3: キャプチャの実寸（px）。テストと診断用。 */
    internal fun captureLayoutWidthPx(context: Context, widthDp: Float): Int =
        (widthDp * context.resources.displayMetrics.density).roundToInt().coerceAtLeast(8)

    internal fun captureLayoutHeightPx(context: Context, heightDp: Float): Int =
        (heightDp * context.resources.displayMetrics.density).roundToInt().coerceAtLeast(8)

    /** キャプチャの縮小率（Bitmap の長辺 = 実寸 × これ）。 */
    internal fun captureScale(): Float = FRAME_SCALE

    fun frame(key: String): Bitmap? = synchronized(frames) { frames[key] }

    fun storeFrame(key: String, bitmap: Bitmap) {
        synchronized(frames) {
            if (frames.size >= FRAME_LIMIT) {
                frames.keys.firstOrNull()?.let { frames.remove(it) }
            }
            frames[key] = bitmap
        }
    }

    /**
     * 次のフェードで「新しい絵」を置く子の番号（0 = frame_a / 1 = frame_b）。
     *
     * 毎回同じ子へ入れて同じ子を表示すると、2回目以降 ViewFlipper が動かない
     * （＝アニメが走らない）。前回見せていた子の **反対側** を返して交互に使う。
     */
    fun nextFadeTarget(key: String): Int = synchronized(frames) {
        val last = fadeChild[key] ?: 0
        val target = if (last == 0) 1 else 0
        fadeChild[key] = target
        target
    }

    /** フェードを実際に出したとき（この間は後片付けで枠を消さない）。 */
    fun markFadeShown(context: Context) {
        val until = SystemClock.elapsedRealtime() + fadeSettleDelayMs(context)
        synchronized(lock) { fadeUntilMs = until }
    }

    fun isFadeActive(): Boolean = synchronized(lock) {
        SystemClock.elapsedRealtime() < fadeUntilMs
    }

    private val refreshScheduled = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * v3.2-bate12: フェード中に来た「曲は変わっていない更新」（停止・シーク・設定）を、
     * フレーム列が終わってから1回だけ送り直す。
     *
     * 列の途中で全体更新を送るとフレームが途切れ、最後の実物更新と競合して
     * 古い状態が残る（bate11 までの「歌詞が戻る」と同じ）。
     */
    fun refreshAfterFade(context: Context) {
        val app = context.applicationContext
        if (!refreshScheduled.compareAndSet(false, true)) return
        val remaining = synchronized(lock) {
            (fadeUntilMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        }
        handler.postDelayed({
            if (isFadeActive()) {
                // まだ列が走っている（長いフェード・連続曲送り）。もう一度待つ。
                refreshScheduled.set(false)
                refreshAfterFade(app)
                return@postDelayed
            }
            refreshScheduled.set(false)
            try {
                WidgetUpdater.updateAllAsync(app)
            } catch (ignored: Throwable) {
                // 次のティックで追いつく。
            }
        }, remaining + 60L)
    }

    /**
     * v3.2-bate2: フェード後の後始末。
     *
     * 以前は 0.38 秒後にウィジェット全体を作り直して枠を GONE にしていたため、
     * ホーム側で「一瞬別の絵が出る・チラつく」バグになっていた。いまは
     * **枠（widget_flipper）を隠す部分更新だけ** を送る（下の新しい絵はもう
     * 同じ内容で描かれているので、見た目は変わらない）。
     *
     * v3.2-bate6: 待ち時間は選んだフェードの速さに合わせる。
     */
    fun settleAfterFade(context: Context) {
        val app = context.applicationContext
        val delay = fadeSettleDelayMs(app)
        val token = synchronized(lock) { settleGeneration }
        handler.postDelayed({
            // v3.3.3: 実行時も同じ lock で世代と期限をまとめて確かめる。
            val proceed = synchronized(lock) {
                if (token != settleGeneration) return@synchronized false
                fadeUntilMs = 0L
                true
            }
            if (!proceed) return@postDelayed
            try {
                WidgetUpdater.hideFadeOverlay(app)
            } catch (ignored: Throwable) {
                // 次の全体更新で自然に消える。
            }
        }, delay)
    }
}
