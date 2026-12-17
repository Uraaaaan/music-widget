package com.musicwidget.app

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import java.util.concurrent.Executors

/**
 * v2.2-beta: the live preview, as a plain View that Compose hosts through
 * `AndroidView`.
 *
 * The preview is still the **real widget layout** inflated at its design size
 * and drawn 1:1; Compose scales the whole thing down (0.82×, animated with the
 * expressive spring). ぼかし背景・抽出色・ガラスは重いので、これまでどおり
 * 裏のスレッドで作ってから貼る（世代番号で古い結果を捨てる）。
 *
 * v3.1-beta1: 新しいスタイル（ぼかし V1・2色背景・円形・レコード）は
 * ウィジェットと同じ [M3Canvas] の1枚を貼るだけなので、本番と見た目が一致する。
 */
class WidgetPreviewView(context: Context) : FrameLayout(context) {

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "widget-preview").apply { isDaemon = true }
    }
    private var lastSignature: String? = null

    /** v3.1-beta8: 曲名・再生状態のスナップショット（毎秒のティックで比較する）。 */
    private var lastNowPlayingKey: String? = null

    /** v3.2-bate2: 歌詞の「いまの行」のスナップショット（行が変わったら描き直す）。 */
    private var lastLyricKey: String? = null

    private var lastRender: (() -> Unit)? = null

    /**
     * v3.1-beta8: 安定化のための3点。
     *
     * 1. **描画依頼は「最新の1枚」にまとめる**（[pendingInputs]）。
     *    beta7 までは毎回 executor に積んでいたので、設定を続けて変えると
     *    古い入力の描画が顺番待ちになり、プレビューがしばらく古いまま固まって
     *    見えた。
     * 2. **結果を捨てない**。以前は世代番号が合わない結果をすべて捨てていたため、
     *    背景のぼかしが 1秒より遅い端末では、どの結果も採用されずに
     *    「切り替わらない」ことがあった。1本のワーカーが最新の依頼だけを
     *    順に描くので、必ず最後の状態が反映される。
     * 3. **進み具合だけを別に更新する**。毎秒のティックで全レイヤー（ぼかし）を
     *    作り直していたのをやめ、バーの ImageView だけを差し替える。
     */
    private val lock = Any()
    @Volatile
    private var workerBusy = false
    private var pendingInputs: Inputs? = null

    /** 描画に失敗したときの理由（デバッグ用。次に成功したら消す）。 */
    @Volatile
    internal var lastError: Throwable? = null

    /** 画面に貼った最後の入力（毎秒のバー更新に使う）。 */
    private var appliedInputs: Inputs? = null
    private var appliedInk: Int = 0
    private var appliedPalette: M3Style.Palette? = null
    private var appliedProgress: Float = -2f

    private val tickerHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var disposed = false

    /** 毎秒の軽い更新（バーだけ）。曲や再生状態が変わったときだけ全描画する。 */
    private val ticker = object : Runnable {
        override fun run() {
            if (disposed) return
            // v3.1-beta8: 毎秒の全レイヤー再描画はやめたが、曲送り・再生/停止
            // だけはアプリを開いたままでも追いつかせる（v3.1-beta1 からの挙動）。
            val key = nowPlayingKey()
            val lyricKey = lyricLineKey()
            if (key != lastNowPlayingKey) {
                lastNowPlayingKey = key
                lastLyricKey = lyricKey
                lastRender?.invoke()
            } else if (lyricKey != null && lyricKey != lastLyricKey) {
                // v3.2-bate2: 設定画面のプレビューでも歌詞の行が進むように、
                // 行が変わったときだけ描き直す（毎秒のバー更新はそのまま）。
                lastLyricKey = lyricKey
                lastRender?.invoke()
            } else {
                updateProgressOnly()
            }
            tickerHandler.postDelayed(this, PREVIEW_TICK_MS)
        }
    }

    /** v3.2-bate2: プレビューで「いま何行目か」を見るためのキー（歌詞 OFF は null）。 */
    private fun lyricLineKey(): String? = try {
        if (WidgetPrefs.showLyrics(context)) LyricsRepository.lineKey(context) else null
    } catch (t: Throwable) {
        null
    }

    private fun nowPlayingKey(): String = buildString {
        append(NowPlaying.title).append('|').append(NowPlaying.artist)
        append('|').append(NowPlaying.isPlaying)
        append('|').append(System.identityHashCode(NowPlaying.albumArt))
    }

    /**
     * 設定の変更は複数のキーに一気に書かれる（色＋背景など）。1キーごとに
     * 描き直すと、古い設定の絵が一瞬挟まってチラつくので、60ms だけまとめる。
     */
    private val refresh = Runnable {
        if (!disposed) lastRender?.invoke()
    }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        if (disposed) return@OnSharedPreferenceChangeListener
        tickerHandler.removeCallbacks(refresh)
        tickerHandler.postDelayed(refresh, PREFS_DEBOUNCE_MS)
    }

    private companion object {
        const val PREVIEW_TICK_MS = 1_000L
        const val PREFS_DEBOUNCE_MS = 60L
    }

    // ------------------------------------------------- v3.2-bate3: 停止/再開 --

    @Volatile
    private var tickerRunning = false

    /** 画面が ON_PAUSE / ON_STOP になったらティッカーを止める。 */
    private val lifecycleObserver = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_RESUME -> resumeTicker()
            Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> pauseTicker()
            else -> Unit
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        try {
            findViewTreeLifecycleOwner()?.lifecycle?.addObserver(lifecycleObserver)
        } catch (t: Throwable) {
            // ライフサイクルが取れない宿主でも、描画依頼には応える。
        }
        resumeTicker()
    }

    override fun onDetachedFromWindow() {
        try {
            findViewTreeLifecycleOwner()?.lifecycle?.removeObserver(lifecycleObserver)
        } catch (t: Throwable) {
            // 外れていてもよい。
        }
        pauseTicker()
        super.onDetachedFromWindow()
    }

    /** 1秒ティッカーを止める（画面が見えない間・閉じたあと）。 */
    fun pauseTicker() {
        tickerRunning = false
        tickerHandler.removeCallbacks(ticker)
        tickerHandler.removeCallbacks(refresh)
    }

    /** 1秒ティッカーを（まだ回っていなければ）開始する。 */
    fun resumeTicker() {
        if (disposed || tickerRunning) return
        tickerRunning = true
        tickerHandler.removeCallbacks(ticker)
        tickerHandler.postDelayed(ticker, PREVIEW_TICK_MS)
    }
    /**
     * Compose が縮めている倍率。子（設計サイズ）にそのまま掛ける。
     *
     * v3.2-bate7: この値を描画のたびに closure へ閉じ込めていたため、
     * `animateDpAsState` の途中で前の倍率が使われ、1×3 で右が見切れたり
     * 1×4 で幅が縮んだりしていた。いまは **レイアウト後の実サイズ**（[fitScale]）
     * から倍率を決め、この値は「まだ測れていないとき」の初期値にだけ使う。
     */
    private var requestedScale = 1f

    /** 貼ってある子の設計サイズ（px）。実サイズとの比で倍率を決める。 */
    private var childDesignW = 0
    private var childDesignH = 0

    /** いま子に掛けている倍率（[applyScale] が決める）。 */
    private var contentScale = 1f

    init {
        // 設計サイズの子を、ホスト（＝縮小後の大きさ）からはみ出して描く。
        clipChildren = false
        clipToPadding = false
        WidgetPrefs.store(context).registerOnSharedPreferenceChangeListener(prefsListener)
        // v3.2-bate3: ティッカーは画面が見えている間だけ回す。
        // 以前は init で回し始めて dispose まで止まらなかったため、設定画面を
        // 閉じたあとも1秒ごとにバーを作り続けていた（電池・描画の無駄）。
        // アタッチ後に宿主のライフサイクルを見て開始する（[onAttachedToWindow]）。
    }

    /** 画面が閉じたら裏のスレッドも止める。 */
    fun dispose() {
        disposed = true
        pauseTicker()
        try {
            findViewTreeLifecycleOwner()?.lifecycle?.removeObserver(lifecycleObserver)
        } catch (t: Throwable) {
            // 外れていてもよい。
        }
        try {
            WidgetPrefs.store(context).unregisterOnSharedPreferenceChangeListener(prefsListener)
        } catch (t: Throwable) {
            // すでに外れていてもよい。
        }
        executor.shutdownNow()
    }

    private fun dp(value: Float): Int = (value * resources.displayMetrics.density).toInt()

    private fun applyScale() {
        contentScale = fitScale()
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            child.pivotX = 0f
            child.pivotY = 0f
            child.scaleX = contentScale
            child.scaleY = contentScale
        }
    }

    /**
     * v3.2-bate7: 枠の実サイズ ÷ 設計サイズ。両方に収まるほうを採る。
     *
     * 枠のサイズは Compose のバネで毎フレーム変わるので、描画時にくれた
     * 倍率ではなく **いまの width / height** から作り直す。これでアニメの
     * 途中でも子は必ず枠の中に収まり、はみ出し・縮み固まりが起きない。
     */
    private fun fitScale(): Float {
        if (childDesignW <= 0 || childDesignH <= 0) return requestedScale
        if (width <= 0 || height <= 0) return requestedScale
        return minOf(
            width.toFloat() / childDesignW,
            height.toFloat() / childDesignH
        ).coerceIn(0.01f, 4f)
    }

    /** 枠のサイズが変わったら（バネの途中も含む）、必ず倍率を合わせ直す。 */
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applyScale()
    }

    /**
     * v3.1-beta8: 毎秒の更新。バーのビットマップだけを作り直して差し替える
     * （ジャケ写・ぼかし・レイアウトには触らないので、チラつかない・軽い）。
     */
    private fun updateProgressOnly() {
        val i = appliedInputs ?: return
        val view = getChildAt(0) ?: return
        if (!i.showProgress) return
        val fraction = NowPlaying.progressFraction()
        if (fraction < 0f) return
        if (kotlin.math.abs(fraction - appliedProgress) < 0.0005f) return
        appliedProgress = fraction
        bindProgressBitmap(view, i, fraction, appliedInk, appliedPalette)
    }

    /** 裏のスレッドに渡す、プレビュー1枚ぶんの入力（View は触らない）。 */
    private class Inputs(
        val m3: Boolean,
        val spec: WidgetUpdater.PreviewSpec,
        val designW: Int,
        val designH: Int,
        val twoRows: Boolean,
        val square: Boolean,
        val title: String,
        val artist: String,
        val art: Bitmap?,
        /** v3.2-bate11: One UI 2×2 の鼻正寄りデザインか。 */
        val stock: Boolean,
        val colorMode: String,
        val container: String,
        val artShape: String,
        val alpha: Int,
        /** v3.1-beta4: 濃さ（0..300）。100 超は色を沈める。 */
        val density: Int,
        val bgMode: String,
        val showArtist: Boolean,
        val lines: Int,
        val playing: Boolean,
        val surfaceW: Float,
        val surfaceH: Float,
        val saturation: Float,
        val showProgress: Boolean,
        val progress: Float,
        /** v3.1-beta1: 実際に描くスタイル（サイズ対応を解決した後）。 */
        val design: String,
        /** v3.1-beta1: 本番と同じ寸法（余白・ジャケ写・操作列・文字サイズ）。 */
        val metrics: WidgetUpdater.Metrics,
        /** v3.1-beta1: キャンバス描画の入力（標準レイアウトでは null）。 */
        val canvas: M3Canvas.Inputs?,
        /** v3.2: 設定の文字色（null = 自動）。 */
        val inkOverride: Int?,
        /** v3.2: 歌詞（前・現在・次）。 */
        val lyric: LyricWindow?,
        /** v3.2: ぼかし具合の解決値。 */
        val blurSourcePx: Int,
        val blurRadius: Int,
        /** v3.2: 歌詞を出す行数（2 or 3）。 */
        val lyricRows: Int,
        /** v3.2-bate14: 次の歌詞を出さない（M3）。 */
        val hideNext: Boolean
    )

    private class Layers(
        val palette: M3Style.Palette?,
        val ink: Int,
        val background: Bitmap?,
        val backgroundRes: Int,
        val backgroundFilter: Int?,
        val glass: Bitmap?,
        /** v3.1-beta1: キャンバス描画のスタイル用の1枚。 */
        val canvas: Bitmap? = null,
        /** v3.2-bate11: One UI 2×2 の全面ジャケ写（角丸＋下グラデーション）。 */
        val hero: Bitmap? = null,
        /** v3.3-beta1: 「全面ジャケット」（写真1枚）。 */
        val cover: Bitmap? = null
    )

    fun render(
        style: WidgetUpdater.Style,
        index: Int,
        alphaOverride: Int?,
        scale: Float,
        revision: Int = 0,
        saturationOverride: Int? = null,
        /** v3.1-beta4: 濃さスライダー（0..300）。100 超は色を沈めて濃くする。 */
        densityOverride: Int? = null,
        /** v3.2: ぼかし具合スライダー（0..100）。 */
        blurOverride: Int? = null
    ) {
        if (disposed) return
        lastRender = {
            render(
                style, index, alphaOverride, scale, revision, saturationOverride,
                densityOverride, blurOverride
            )
        }
        try {
            renderInner(
                style, index, alphaOverride, scale, revision, saturationOverride,
                densityOverride, blurOverride
            )
        } catch (t: Throwable) {
            showError(t)
        }
    }

    private fun renderInner(
        style: WidgetUpdater.Style,
        index: Int,
        alphaOverride: Int?,
        scale: Float,
        revision: Int,
        saturationOverride: Int?,
        densityOverride: Int?,
        blurOverride: Int?
    ) {
        requestedScale = scale
        val spec = WidgetUpdater.previewSpec(context, style, index)
        val designW = dp(spec.widthDp)
        val designH = dp(spec.heightDp)
        // v3.2-bate7: 描画時点の設計サイズを覚えておき、倍率は実サイズから決める。
        childDesignW = designW
        childDesignH = designH
        applyScale()

        val m3 = style == WidgetUpdater.Style.M3
        val twoRows = spec.heightDp >= 120f
        val square = twoRows && spec.widthDp < 200f
        val art = NowPlaying.albumArt ?: SampleArt.bitmap()
        val title = NowPlaying.title.ifBlank { context.getString(R.string.preview_sample_title) }
        val artist = NowPlaying.artist.ifBlank { context.getString(R.string.preview_sample_artist) }
        val surface = WidgetUpdater.surfaceSize(spec.widthDp, spec.heightDp, spec.capsule, m3)
        // v3.2-bate14: M3 も One UI 2×2 と同じく現在の行だけ（次の歌詞は出さない）。
        val lyricRows = if (m3) 2 else 1
        val lyric = if (twoRows && WidgetPrefs.showLyrics(context)) {
            LyricsRepository.currentWindow(context, lyricRows)
        } else {
            null
        }
        val alpha = if (m3) 255 else (alphaOverride ?: WidgetPrefs.bgImageAlpha(context))
        val densityPercent = if (m3) 100 else (densityOverride ?: WidgetPrefs.alphaPercent(context))
        val saturationPercent = saturationOverride ?: WidgetPrefs.bgSaturationPercent(context)
        val blurPercent = blurOverride ?: WidgetPrefs.blurPercent(context)

        val container = WidgetPrefs.m3Container(context)
        val lines = WidgetPrefs.titleLines(context)
        val showArtist = WidgetPrefs.showArtist(context) && artist.isNotBlank()
        val colorMode = WidgetPrefs.m3Color(context)
        val palette = if (m3) M3Style.palette(context, colorMode, art) else null
        val design = if (m3) {
            M3Design.resolve(WidgetPrefs.m3Design(context), spec.widthDp, twoRows)
        } else {
            M3Design.CLASSIC
        }
        // 本番と同じ寸法関数（余白・ジャケ写・操作列・曲名サイズ）。
        val variant = WidgetUpdater.Variant(
            spec.widthDp, spec.heightDp, spec.layout, spec.capsule, spec.titleSp
        )
        val metrics = WidgetUpdater.metrics(
            variant, m3, lines, container, showArtist, lyrics = lyric != null
        )
        val canvas = if (m3 && M3Design.isCanvas(design, !twoRows)) {
            WidgetUpdater.canvasInputs(
                context, variant, design, palette!!, title, artist, showArtist, lines
            )
        } else {
            null
        }

        val signature = buildString {
            append(revision).append('|')
            append(style).append('|').append(index).append('|').append(designW).append('x').append(designH)
            append('|').append(NowPlaying.title).append('|').append(NowPlaying.artist)
            append('|').append(NowPlaying.isPlaying)
            append('|').append(System.identityHashCode(NowPlaying.albumArt))
            append('|').append(alpha).append('|').append(densityPercent)
            append('|').append(WidgetPrefs.bgMode(context))
            append('|').append(WidgetPrefs.oneUiTexture(context)).append(WidgetPrefs.oneUiTone(context))
            append('|').append(WidgetPrefs.glassRim(context))
            append('|').append(saturationPercent)
            append('|').append(showArtist).append(lines)
            // v3.1-beta8: 進み具合はシグネチャに入れない（毎秒 全描画が走っていた）。
            // バーは [updateProgressOnly] が ImageView だけを差し替える。
            append('|').append(WidgetPrefs.showProgress(context))
            append('|').append(colorMode).append(container)
            append('|').append(WidgetPrefs.m3ArtShape(context)).append(WidgetPrefs.m3ButtonShape(context))
            append('|').append(design).append('|').append(WidgetPrefs.m3BgSource(context))
            append('|').append(WidgetPrefs.fullCoverTitle(context))
            // v3.3: 「枠で切り抜かない」も再描画の条件に含める。
            append('|').append(WidgetPrefs.fullCoverFitAll(context))
            // v3.3-beta6: 「少し小さくする（角を尖らせる）」も同じ。
            append('|').append(WidgetPrefs.fullCoverShrink(context))
            append('|').append(WidgetPrefs.fullCoverTitleAlign(context))
            append('|').append(WidgetPrefs.m3ManualColor(context))
            append('|').append(metrics.artDp).append(metrics.controlsDp).append(metrics.playDp)
            append('|').append(metrics.paddingDp).append(metrics.titleSp)
            // v3.2: 文字色・ぼかし具合・歌詞もプレビューの再描画条件に含める。
            append('|').append(WidgetPrefs.textInk(context))
            // v3.2.1: 下部グラデーションの色・強さ・カスタム色も再描画の条件に。
            append('|').append(WidgetPrefs.stockGradient(context))
            append('|').append(WidgetPrefs.stockGradientStrength(context))
            append('|').append(WidgetPrefs.stockGradientColor(context))
            append('|').append(blurPercent)
            append('|').append(lyric?.prev).append(lyric?.current).append(lyric?.next)
        }
        if (signature == lastSignature && childCount > 0) {
            applyScale()
            return
        }
        lastSignature = signature
        lastNowPlayingKey = nowPlayingKey()
        lastLyricKey = lyricLineKey()

        val inputs = Inputs(
            m3 = m3,
            spec = spec,
            designW = designW,
            designH = designH,
            twoRows = twoRows,
            square = square,
            title = title,
            artist = artist,
            art = art,
            stock = !m3 && twoRows && spec.widthDp < 200f,
            colorMode = colorMode,
            container = container,
            artShape = if (m3) WidgetPrefs.m3ArtShape(context) else M3Style.ART_CIRCLE,
            alpha = alpha,
            density = densityPercent,
            bgMode = WidgetPrefs.bgMode(context),
            showArtist = showArtist,
            lines = lines,
            playing = NowPlaying.isPlaying,
            surfaceW = surface.first,
            surfaceH = surface.second,
            saturation = WidgetPrefs.saturationFactor(saturationPercent),
            showProgress = WidgetPrefs.showProgress(context),
            progress = NowPlaying.progressFraction(),
            design = design,
            metrics = metrics,
            canvas = canvas,
            inkOverride = WidgetPrefs.forcedInk(context),
            lyric = lyric,
            blurSourcePx = WidgetPrefs.blurSourcePx(blurPercent),
            blurRadius = WidgetPrefs.blurRadius(blurPercent),
            lyricRows = lyricRows,
            hideNext = m3
        )

        val app = context.applicationContext
        submit(app, inputs)
    }

    /**
     * v3.1-beta8: 最新の1枚だけを描く。描いている途中に新しい依頼が来たら、
     * それが終わったあとにもう一度だけ描き直す（古い結果で止まらない）。
     */
    private fun submit(app: Context, inputs: Inputs) {
        synchronized(lock) {
            pendingInputs = inputs
            if (workerBusy) return
            workerBusy = true
        }
        try {
            executor.execute { drain(app) }
        } catch (t: Throwable) {
            // 画面を閉じたあと（executor 停止後）に来た描画依頼は捨てる。
            synchronized(lock) { workerBusy = false }
        }
    }

    private fun drain(app: Context) {
        while (!disposed) {
            val next = synchronized(lock) {
                val item = pendingInputs
                pendingInputs = null
                if (item == null) workerBusy = false
                item
            } ?: return
            val layers = try {
                computeLayers(app, next)
            } catch (e: Throwable) {
                lastError = e
                try {
                    fallbackLayers(app, next)
                } catch (inner: Throwable) {
                    lastError = inner
                    continue
                }
            }
            // v3.1-beta8: View.post は「まだ画面に付いていない」間は
            // アタッチ待ちのキューに入ってしまう。メインスレッドの Handler に
            // 直接渡して、描けた時点ですぐ反映する。
            tickerHandler.post {
                if (disposed) return@post
                try {
                    apply(next, layers)
                    lastError = null
                } catch (t: Throwable) {
                    showError(t)
                }
            }
        }
        synchronized(lock) { workerBusy = false }
    }

    fun showError(error: Throwable) {
        // v3.1-beta8: 一度でも描けていたら、その絵を残す（一瞬の失敗で
        // プレビューごとエラー表示に置き換わってチラつくのをやめる）。
        if (childCount > 0 && getChildAt(0) !is TextView) return
        lastSignature = null
        try {
            val message = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
            val view = TextView(context).apply {
                text = "プレビューを表示できません\n$message"
                textSize = 11f
                maxLines = 4
                setTextColor(0xFF8A8F98.toInt())
                gravity = Gravity.CENTER
                setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
            }
            removeAllViews()
            addView(
                view,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER)
            )
        } catch (t: Throwable) {
            // ここで落ちたらもう何もしない。
        }
    }

    private fun computeLayers(context: Context, i: Inputs): Layers {
        // v3.3-beta1: 「全面ジャケット」は写真1枚だけ（曲名は View で重ねる）。
        if (i.m3 && M3Design.isFullCover(i.design)) {
            return Layers(
                palette = M3Style.palette(context, i.colorMode, i.art),
                ink = 0xFFFFFFFF.toInt(),
                background = null,
                backgroundRes = 0,
                backgroundFilter = null,
                glass = null,
                cover = WidgetBackground.fullCover(
                    art = i.art,
                    widthDp = i.spec.widthDp,
                    heightDp = i.spec.heightDp,
                    shape = i.artShape,
                    scrim = WidgetPrefs.fullCoverTitle(context),
                    fitAll = WidgetPrefs.fullCoverFitAll(context),
                    // v3.3-beta6: 本番（WidgetUpdater）と同じ「少し小さくする」。
                    shrink = WidgetPrefs.fullCoverShrink(context)
                )
            )
        }
        // v3.1-beta1: キャンバス描画のスタイルは1枚に描いて終わり。
        i.canvas?.let { canvasInputs ->
            val bitmap = M3Canvas.renderCached(
                context,
                canvasInputs,
                WidgetUpdater.canvasScale(context, i.spec.widthDp, i.spec.heightDp)
            )
            return Layers(
                palette = M3Style.palette(context, i.colorMode, i.art),
                ink = M3Canvas.inkColor(canvasInputs),
                background = null,
                backgroundRes = 0,
                backgroundFilter = null,
                glass = null,
                canvas = bitmap
            )
        }

        val palette = if (i.m3) M3Style.palette(context, i.colorMode, i.art) else null
        val albumMode = !i.m3 && i.bgMode == WidgetPrefs.BG_ALBUM
        val glass = if (i.m3) null else GlassStyle.surface(context, i.art)
        val surfaceOn = if (albumMode) i.alpha > 0 else glass != null && i.alpha > 0
        var ink = i.inkOverride ?: when {
            albumMode -> 0xFFFFFFFF.toInt()
            palette != null -> palette.onSurface
            surfaceOn -> glass!!.onBase
            else -> 0xFFFFFFFF.toInt()
        }
        // v3.2-bate11: One UI 2×2 は、幕の色と文字色を本番と同じ基準で決める。
        // v3.2.1: 下部グラデーションの色（白 / 黒 / ジャケット / カスタム）は
        // 本番（[WidgetUpdater.stockVeil]）と同じ1か所から取る。
        val veil = if (i.stock) WidgetUpdater.stockVeil(context, i.art) else null
        if (i.stock && veil != null) {
            // 幕の文字色は [WidgetUpdater.stockVeil] が設定（白 / 黒 / 自動）を
            // 済ませた値。本番と同じ色になるよう、上書きはしない。
            ink = veil.ink
        }

        var background: Bitmap? = null
        var backgroundRes = 0
        var backgroundFilter: Int? = null
        var glassBitmap: Bitmap? = null
        var hero: Bitmap? = null

        when {
            // v3.2-bate11: 全面ジャケ写＋下グラデーションを1枚に。
            i.stock -> {
                backgroundRes = WidgetPrefs.bgDrawable(i.spec.capsule)
                backgroundFilter = glass?.base ?: context.getColor(R.color.widget_bg_base)
                if (i.art != null && veil != null) {
                    hero = WidgetBackground.stockHero(
                        widthDp = i.spec.widthDp,
                        heightDp = i.spec.heightDp,
                        radiusDp = WidgetUpdater.TWO_ROW_RADIUS_DP,
                        shape = WidgetPrefs.oneUiShape(context),
                        art = i.art,
                        saturation = i.saturation,
                        tint = veil.tint,
                        tintAlpha = veil.alpha,
                        // v3.2.1: 本番と同じ判定（[veil]）で、ぼかしを敷くかを決める。
                        veilArt = veil.veilArt,
                        rim = WidgetUpdater.oneUiRimEnabled(context)
                    )
                }
            }

            albumMode -> {
                if (i.art != null) {
                    background = WidgetBackground.albumBlur(
                        i.surfaceW, i.surfaceH,
                        if (i.twoRows) WidgetUpdater.TWO_ROW_RADIUS_DP else null,
                        i.art,
                        scrim = 0x0C000000 or (WidgetPrefs.densityScrim(i.density) shl 24),
                        saturation = i.saturation,
                        sourcePx = i.blurSourcePx,
                        radius = i.blurRadius
                    )
                } else {
                    backgroundRes = WidgetPrefs.bgDrawable(i.spec.capsule)
                    backgroundFilter = GlassStyle.FALLBACK_BASE
                }
            }

            i.m3 -> {
                // v3.1-beta5: 背景色ソース（ぼかし / 2色 / 手動）は面をビットマップにする。
                // ぼかし V1・2色背景・円形（1×X）はスタイル側が背景を決める。
                val variant = WidgetUpdater.Variant(
                    i.spec.widthDp, i.spec.heightDp, i.spec.layout, i.spec.capsule, i.spec.titleSp
                )
                val forced = M3Design.forcedBackground(i.design, !i.twoRows)
                val source = forced ?: WidgetPrefs.m3BgSource(context)
                if (source != M3Background.DYNAMIC) {
                    val canvasInputs = WidgetUpdater.canvasInputs(
                        context, variant, i.design, palette!!,
                        i.title, i.artist, i.showArtist, i.lines, source
                    )
                    background = M3Canvas.surfaceBitmapCached(
                        context, canvasInputs,
                        M3Canvas.surfaceScale(i.spec.widthDp, i.spec.heightDp)
                    )
                    // 写真やグラデの上では、文字色も面に合わせて決める（白など）。
                    ink = M3Canvas.inkColor(canvasInputs)
                } else if (M3Style.isLegacyContainer(i.container)) {
                    // カード・ピル・正方形は、本番と同じく白い drawable に面の色を乗せる。
                    backgroundRes = M3Style.containerDrawable(i.container, i.twoRows)
                    backgroundFilter = palette!!.surface
                } else {
                    // v3.3.2 (F-04): 35種類の「形」の枠。本番（`WidgetUpdater`）は
                    // `WidgetBackground.containerSurface` で形をそのまま描くのに、
                    // プレビューだけ `containerDrawable`（card / pill / square 以外は
                    // すべてカードに落とす）で描いていたため、星・アーチ・花などを
                    // 選ぶとプレビューは角丸カード、ホームは星、と食い違っていた。
                    background = WidgetBackground.containerSurface(
                        i.surfaceW, i.surfaceH, M3Style.containerShape(i.container)
                    )
                    backgroundFilter = palette!!.surface
                }
            }

            else -> {
                backgroundRes = WidgetPrefs.bgDrawable(i.spec.capsule)
                backgroundFilter = glass?.base ?: context.getColor(R.color.widget_bg_base)
            }
        }

        if (!i.m3 && !i.stock && (albumMode || (glass?.glass == true && i.alpha > 0))) {
            glassBitmap = WidgetBackground.glass(
                i.surfaceW,
                i.surfaceH,
                if (i.twoRows) WidgetUpdater.TWO_ROW_RADIUS_DP else null,
                if (albumMode) true else glass!!.darkSurface,
                WidgetPrefs.glassRim(context),
                milk = if (albumMode) 0x0FFFFFFF else null
            )
        }

        return Layers(
            palette = palette,
            ink = ink,
            background = background,
            backgroundRes = backgroundRes,
            backgroundFilter = backgroundFilter,
            glass = glassBitmap,
            hero = hero
        )
    }

    private fun fallbackLayers(context: Context, i: Inputs): Layers {
        val palette = if (i.m3) M3Style.palette(context, i.colorMode, null) else null
        return Layers(
            palette = palette,
            ink = palette?.onSurface ?: 0xFFFFFFFF.toInt(),
            background = null,
            backgroundRes = WidgetPrefs.bgDrawable(i.spec.capsule),
            backgroundFilter = palette?.surface,
            glass = null
        )
    }

    /** 裏で作ったレイヤーを、本物のレイアウトに貼る（UI スレッド）。 */
    private fun apply(i: Inputs, layers: Layers) {
        if (disposed) return
        val existing = getChildAt(0)
        val reuse = existing != null && existing.tag == i.spec.layout
        if (!reuse) {
            val fresh = LayoutInflater.from(context).inflate(i.spec.layout, this, false)
            fresh.tag = i.spec.layout
            removeAllViews()
            addView(fresh, LayoutParams(i.designW, i.designH, Gravity.TOP or Gravity.START))
        }
        val view = getChildAt(0)
        applyScale()
        appliedInputs = i
        appliedInk = layers.ink
        appliedPalette = layers.palette
        appliedProgress = -2f

        // v3.3-beta1: 「全面ジャケット」は写真1枚＋（ON のときだけ）曲名。
        if (layers.cover != null) {
            val artView = view.findViewById<ImageView>(R.id.widget_art)
            artView?.setImageBitmap(layers.cover)
            val titleView = view.findViewById<TextView>(R.id.widget_title)
            // v3.3（指示書 2章）: アーティスト名の View はここで一度だけ取る。
            // 以前は曲名 OFF のときと ON のときで別々に findViewById していた
            // （Lint の CutPasteId）。取得は1回にして、下の両方で使い回す。
            val artistView = view.findViewById<TextView>(R.id.widget_artist)
            if (titleView != null) {
                val showTitle = WidgetPrefs.fullCoverTitle(context)
                titleView.visibility = if (showTitle) View.VISIBLE else View.GONE
                // 曲名 OFF のときはアーティスト名も出さない。曲名 ON のときだけ
                // 「アーティスト名を表示」の設定と、名前が空でないことを見る。
                val showArtist = showFullCoverArtist(showTitle, WidgetPrefs.showArtist(context), i.artist)
                artistView?.visibility = if (showArtist) View.VISIBLE else View.GONE
                if (showTitle) {
                    titleView.text = i.title
                    titleView.setTextColor(0xFFFFFFFF.toInt())
                    titleView.setTextSize(
                        android.util.TypedValue.COMPLEX_UNIT_SP,
                        WidgetUpdater.fullCoverTitleSp(i.spec.heightDp)
                    )
                    titleView.maxLines = if (i.spec.heightDp >= 120f) 2 else 1
                    // v3.3-beta6: 曲名の下のアーティスト名（本番と同じ条件）。
                    if (showArtist) {
                        artistView?.let { artistText ->
                            artistText.text = i.artist
                            artistText.setTextColor(0xE6FFFFFF.toInt())
                            artistText.setTextSize(
                                android.util.TypedValue.COMPLEX_UNIT_SP,
                                WidgetUpdater.fullCoverArtistSp(i.spec.heightDp)
                            )
                        }
                    }
                    // v3.3-beta3: 本番と同じ「形の内側に収まる余白」と、
                    // 設定した位置（左下 / 中央 / 右下）を入れる。
                    // v3.3: 枠で切り抜かないときは、実際に描いたジャケットの内側。
                    val fitAll = WidgetPrefs.fullCoverFitAll(context)
                    val shrink = WidgetPrefs.fullCoverShrink(context)
                    val inset = WidgetBackground.fullCoverTitleInsetDp(
                        i.spec.widthDp, i.spec.heightDp, i.artShape,
                        fitAll = fitAll,
                        artAspect = WidgetBackground.artAspect(i.art),
                        shrink = shrink
                    )
                    val density = resources.displayMetrics.density
                    // v3.3-beta6: 余白は曲名とアーティスト名の入れ物（縦並び）へ。
                    val textBlock = view.findViewById<View>(R.id.widget_full_cover_text)
                    textBlock?.setPadding(
                        (inset.left * density).toInt(),
                        0,
                        (inset.right * density).toInt(),
                        (inset.bottom * density).toInt()
                    )
                    val gravity = WidgetUpdater.fullCoverTitleGravity(
                        WidgetPrefs.fullCoverTitleAlign(context)
                    )
                    titleView.gravity = gravity
                    artistView?.gravity = gravity
                }
            }
            view.findViewById<View>(R.id.widget_root)?.isClickable = false
            return
        }

        // v3.1-beta1: キャンバス描画のスタイルは、1枚のビットマップとバーだけ。
        if (layers.canvas != null) {
            val canvasView = view.findViewById<ImageView>(R.id.widget_canvas)
            canvasView?.setImageBitmap(layers.canvas)
            applyCanvasHits(view, i)
            bindProgressBitmap(view, i, i.progress, layers.ink, layers.palette)
            view.findViewById<View>(R.id.widget_root)?.isClickable = false
            return
        }

        val background = view.findViewById<ImageView>(R.id.widget_bg_image)
        val gradientView = view.findViewById<ImageView>(R.id.widget_bg_gradient)

        gradientView?.visibility = View.GONE
        background?.setImageBitmap(layers.background)
        if (layers.background == null && layers.backgroundRes != 0) {
            background?.setImageResource(layers.backgroundRes)
        }
        background?.colorFilter = layers.backgroundFilter?.let {
            PorterDuffColorFilter(it, PorterDuff.Mode.SRC_IN)
        }
        background?.imageAlpha = i.alpha

        if (!i.m3) {
            val glassView = view.findViewById<ImageView>(R.id.widget_bg_glass)
            if (layers.glass != null) {
                glassView?.visibility = View.VISIBLE
                glassView?.setImageBitmap(layers.glass)
                glassView?.imageAlpha = 255
            } else {
                glassView?.visibility = View.GONE
            }
        }

        // 本番と同じ寸法（余白・ジャケ写・操作列・再生ボタン）。
        val metrics = i.metrics
        if (i.m3) {
            // v3.1-beta8: 1行も2×2も、本番（applyRuntimeLayout）と同じ余白を入れる。
            // 2×2 のカプセル / ラウンデッドで角丸からのはみ出しもプレビューで再現できる。
            val root = view.findViewById<View>(R.id.widget_root)
            val left = dp(metrics.paddingDp + metrics.startExtraDp)
            val right = dp(if (metrics.endPaddingDp > 0f) metrics.endPaddingDp else metrics.paddingDp)
            val vpad = dp(metrics.paddingDp)
            root?.setPadding(left, vpad, right, vpad)
        }
        // v3.1-beta2: 0 は「レイアウトの値のまま」の意味（One UI は実行時の上書きを
        // しない）。ここで 0dp を入れてしまうと、プレビューからジャケ写と操作ボタンが
        // 消える（実機スクショ 1000019274 の One UI 1×4 がまさにこれだった）。
        if (metrics.controlsDp > 0f) {
            view.findViewById<View>(R.id.widget_controls)?.let { controls ->
                controls.layoutParams = controls.layoutParams.apply {
                    height = dp(metrics.controlsDp)
                }
            }
        }
        if (metrics.artDp > 0f) {
            view.findViewById<View>(R.id.widget_art)?.let { artView ->
                artView.layoutParams = artView.layoutParams.apply {
                    width = dp(metrics.artDp)
                    height = dp(metrics.artDp)
                }
            }
        }
        if (i.m3 && metrics.playDp > 0f) {
            view.findViewById<View>(R.id.widget_play)?.let { playView ->
                playView.layoutParams = playView.layoutParams.apply {
                    width = dp(metrics.playDp)
                    height = dp(metrics.playDp)
                }
            }
        }
        // v3.1-beta9: ⏮ ⏭ も本番（setViewLayoutWidth/Height）と同じ寸法にする。
        if (metrics.skipDp > 0f) {
            for (id in intArrayOf(R.id.widget_prev, R.id.widget_next)) {
                view.findViewById<View>(id)?.let { skipView ->
                    skipView.layoutParams = skipView.layoutParams.apply {
                        width = dp(metrics.skipDp)
                        height = dp(metrics.skipDp)
                    }
                }
            }
        }

        val title = view.findViewById<TextView>(R.id.widget_title)
        title?.text = i.title
        title?.setTextColor(layers.ink)
        title?.maxLines = metrics.titleLines
        title?.textSize = metrics.titleSp
        val haloView = view.findViewById<TextView>(R.id.widget_title_halo)
        if (haloView != null) {
            val halo = layers.ink == 0xFFFFFFFF.toInt()
            haloView.text = i.title
            haloView.setTextColor(layers.ink)
            haloView.maxLines = metrics.titleLines
            haloView.textSize = metrics.titleSp
            haloView.visibility = if (halo) View.VISIBLE else View.GONE
            title?.visibility = if (halo) View.GONE else View.VISIBLE
        }

        val artist = view.findViewById<TextView>(R.id.widget_artist)
        val artistHalo = view.findViewById<TextView>(R.id.widget_artist_halo)
        // v3.1-beta9: 曲名の横に並べるレイアウトでは、本番と同じ 45% の上限を入れる。
        if (metrics.artistInline) {
            // v3.2-bate3: 本番（bind）と同じ引数で幅を出す。以前は startExtra / endPadding
            // を渡していなかったため、カプセルの丸みや右の余白を引かず、プレビュー
            // だけ曲名が長く出て本番と折り返し位置がずれていた。
            val maxPx = dp(
                WidgetUpdater.inlineArtistMaxDp(
                    i.spec.widthDp, i.spec.heightDp >= 120f, i.m3,
                    metrics.artDp, metrics.paddingDp,
                    metrics.startExtraDp, metrics.endPaddingDp
                )
            )
            artist?.maxWidth = maxPx
            artistHalo?.maxWidth = maxPx
            // 曲名の幅も本番と同じ計算にする（アーティスト名の実測幅は近似）。
            val titleMaxPx = dp(
                WidgetUpdater.inlineTitleMaxDp(
                    i.spec.widthDp, i.spec.heightDp >= 120f, i.m3,
                    metrics.artDp, metrics.paddingDp,
                    metrics.startExtraDp, metrics.endPaddingDp,
                    maxPx.toFloat() / resources.displayMetrics.density, metrics.showArtist
                )
            )
            title?.maxWidth = titleMaxPx
            haloView?.maxWidth = titleMaxPx
        }
        // v3.2-bate3: 2×2 の曲名行の左右余白も本番と同じにする（枠の角丸対策）。
        if (i.m3 && i.twoRows && i.spec.widthDp < 200f) {
            val extra = dp(WidgetUpdater.m3SquareTextInsetDp(i.container))
            if (extra > 0) {
                view.findViewById<View>(R.id.widget_title_row)?.setPadding(extra, 0, extra, 0)
            }
        }
        if (artist != null) {
            val halo = layers.ink == 0xFFFFFFFF.toInt()
            val artistColor = WidgetUpdater.artistInk(layers.ink)
            artist.text = i.artist
            artist.setTextColor(artistColor)
            artist.textSize = metrics.artistSp
            artist.visibility = if (metrics.showArtist && (!halo || artistHalo == null)) {
                View.VISIBLE
            } else {
                View.GONE
            }
            if (artistHalo != null) {
                artistHalo.text = i.artist
                artistHalo.setTextColor(artistColor)
                artistHalo.textSize = metrics.artistSp
                artistHalo.visibility = if (metrics.showArtist && halo) View.VISIBLE else View.GONE
            }
        }

        val artView = view.findViewById<ImageView>(R.id.widget_art)
        if (i.stock) {
            if (layers.hero != null) {
                artView?.visibility = View.VISIBLE
                artView?.setImageBitmap(layers.hero)
            } else {
                artView?.visibility = View.GONE
            }
        } else if (i.art != null) {
            artView?.setImageBitmap(
                WidgetUpdater.shaped(i.art, i.artShape, WidgetUpdater.artPixelSize(metrics.artDp))
            )
        } else {
            artView?.setImageResource(M3Style.placeholder(i.artShape))
        }

        val playView = view.findViewById<ImageView>(R.id.widget_play)
        if (i.stock) {
            // v3.2-bate11: 白丸の中の ▶ / ⏸（本番と同じ）。
            val circle = if (layers.ink == 0xFFFFFFFF.toInt()) 0xFFFFFFFF.toInt()
            else WidgetUpdater.STOCK_INK_DARK
            val glyph = if (layers.ink == 0xFFFFFFFF.toInt()) WidgetUpdater.STOCK_INK_DARK
            else 0xFFFFFFFF.toInt()
            val icon = if (i.playing) R.drawable.ic_m3_pause else R.drawable.ic_m3_play
            playView?.setImageBitmap(
                M3Fab.bitmap(context, M3Style.BUTTON_CIRCLE, circle, icon, glyph)
            )
            playView?.colorFilter = null
            val prev = view.findViewById<ImageView>(R.id.widget_prev)
            val next = view.findViewById<ImageView>(R.id.widget_next)
            prev?.setImageResource(R.drawable.ic_previous)
            next?.setImageResource(R.drawable.ic_next)
            prev?.setColorFilter(layers.ink)
            next?.setColorFilter(layers.ink)
        } else if (i.m3 && layers.palette != null) {
            val icon = if (i.playing) R.drawable.ic_m3_pause else R.drawable.ic_m3_play
            playView?.setImageBitmap(
                M3Fab.bitmap(
                    context,
                    WidgetPrefs.m3ButtonShape(context),
                    layers.palette.accent,
                    icon,
                    layers.palette.onAccent
                )
            )
            val prev = view.findViewById<ImageView>(R.id.widget_prev)
            val next = view.findViewById<ImageView>(R.id.widget_next)
            prev?.setImageResource(R.drawable.ic_m3_previous)
            next?.setImageResource(R.drawable.ic_m3_next)
            prev?.setColorFilter(layers.ink)
            next?.setColorFilter(layers.ink)
        } else {
            playView?.setImageResource(if (i.playing) R.drawable.ic_pause else R.drawable.ic_play)
            val prev = view.findViewById<ImageView>(R.id.widget_prev)
            val next = view.findViewById<ImageView>(R.id.widget_next)
            prev?.setImageResource(R.drawable.ic_previous)
            next?.setImageResource(R.drawable.ic_next)
            playView?.setColorFilter(layers.ink)
            prev?.setColorFilter(layers.ink)
            next?.setColorFilter(layers.ink)
        }

        bindProgressBitmap(view, i, i.progress, layers.ink, layers.palette)
        bindLyricBlock(view, i, layers.ink)
        view.findViewById<View>(R.id.widget_root)?.isClickable = false
    }

    /** v3.2: プレビューにも本番と同じ歌詞3行を出す（2行以上のサイズのみ）。 */
    private fun bindLyricBlock(view: View, i: Inputs, ink: Int) {
        val block = view.findViewById<View>(R.id.widget_lyric_block) ?: return
        val window = i.lyric
        val shown = i.twoRows && window != null && !window.isEmpty
        block.visibility = if (shown) View.VISIBLE else View.GONE
        if (!shown || window == null) return
        val other = WidgetUpdater.secondaryLyricInk(ink)
        // v3.2-bate9: 本番（WidgetUpdater.bindLyrics）と同じ文字サイズ。
        // v3.2-bate15: 2×2（stock / M3 の hideNext）は現在行を 12.5sp にする。
        // 計算は WidgetUpdater.lyricSizesFor 1か所に集約し、プレビューと本番を一致させる。
        val (nowSp, otherSp) = WidgetUpdater.lyricSizesFor(i.spec.widthDp, i.stock, i.hideNext)
        view.findViewById<TextView>(R.id.widget_lyric_prev)?.apply {
            text = window.prev
            setTextColor(other)
            textSize = otherSp
            visibility = if (window.prev.isBlank()) View.GONE else View.VISIBLE
        }
        view.findViewById<TextView>(R.id.widget_lyric_now)?.apply {
            text = window.current
            setTextColor(ink)
            textSize = nowSp
        }
        view.findViewById<TextView>(R.id.widget_lyric_next)?.apply {
            text = window.next
            setTextColor(other)
            textSize = otherSp
            // v3.2-bate14: M3 は本番（bindLyrics の hideNext）と同じく出さない。
            visibility = if (i.hideNext || window.next.isBlank()) View.GONE else View.VISIBLE
        }
    }

    /** キャンバス描画のスタイルでも、当たり判定の位置を本番と同じにする。 */
    private fun applyCanvasHits(view: View, i: Inputs) {
        val canvasInputs = i.canvas ?: return
        val hits = M3Canvas.hits(canvasInputs)
        val wrappers = intArrayOf(
            R.id.widget_hit_wrap_prev, R.id.widget_hit_wrap_play, R.id.widget_hit_wrap_next
        )
        hits.forEachIndexed { index, hit ->
            val wrapper = view.findViewById<View>(wrappers[index]) ?: return@forEachIndexed
            wrapper.setPadding(
                dp(hit.left), dp(hit.top),
                (i.designW - dp(hit.right)).coerceAtLeast(0),
                (i.designH - dp(hit.bottom)).coerceAtLeast(0)
            )
        }
    }

    /** 進み具合のバー（本番と同じ底辺ぴったりの1枚）。 */
    private fun bindProgressBitmap(
        view: View,
        i: Inputs,
        fraction: Float,
        ink: Int,
        palette: M3Style.Palette?
    ) {
        val progressView = view.findViewById<ImageView>(R.id.widget_progress) ?: return
        // v3.1: 円形 2 は底辺のバーではなく、丸ジャケの外周リング。
        val canvasInputs = i.canvas
        if (canvasInputs != null && i.twoRows &&
            M3Design.normalize(i.design) == M3Design.CIRCLE_ART
        ) {
            if (i.showProgress && fraction >= 0f) {
                progressView.visibility = View.VISIBLE
                progressView.setImageBitmap(M3Canvas.progressRing(canvasInputs, fraction, 1.5f))
            } else {
                progressView.visibility = View.GONE
            }
            return
        }
        // v3.2-bate3: 本番と同じく、2行の円形 1 / レコードは底辺の直線バーを出さない。
        // 以前はプレビューだけバーが残り、実機と見え方が違っていた。
        val design = M3Design.normalize(i.design)
        if (i.twoRows && (design == M3Design.CIRCLE || design == M3Design.VINYL)) {
            progressView.visibility = View.GONE
            return
        }
        if (i.showProgress && fraction >= 0f) {
            val m3 = i.m3
            val track = if (m3) (ink and 0x00FFFFFF) or (0x38 shl 24)
            else (ink and 0x00FFFFFF) or (0x3D shl 24)
            val fill = if (m3 && palette != null) palette.accent
            else (ink and 0x00FFFFFF) or (0xF2 shl 24)
            progressView.visibility = View.VISIBLE
            progressView.setImageBitmap(
                WidgetUpdater.progressStrip(
                    widthDp = i.spec.widthDp,
                    fraction = fraction,
                    track = track,
                    fill = fill,
                    scale = 2f,
                    insetDp = WidgetUpdater.progressInsetDp(
                        if (i.m3) {
                            when (i.container) {
                                M3Style.CONTAINER_PILL -> if (i.twoRows) 44f else i.spec.heightDp / 2f
                                M3Style.CONTAINER_SQUARE -> 12f
                                else -> 28f
                            }
                        } else {
                            if (i.spec.capsule) i.spec.heightDp / 2f else WidgetUpdater.TWO_ROW_RADIUS_DP
                        }
                    )
                )
            )
        } else {
            progressView.visibility = View.GONE
        }
    }
}

/**
 * v2.1-beta3.0.1: [WidgetPreviewView] 自体を作れなかったとき（レイアウトの
 * inflate ですぐ落ちるなど）に、AndroidView の代わりに置くだけの View。
 */
/**
 * v3.3（指示書 2章）: 全面ジャケットでアーティスト名を出す条件。
 *
 * 曲名 OFF なら出さない。曲名 ON でも「アーティスト名を表示」が OFF、
 * または名前が空なら出さない（本番の [WidgetUpdater] と同じ条件）。
 * プレビューの中身は、空のときにサンプルで埋まるため、空の名前の場合は
 * この関数で確かめる。
 */
internal fun showFullCoverArtist(
    showTitle: Boolean,
    showArtist: Boolean,
    artist: String
): Boolean = showTitle && showArtist && artist.isNotBlank()

class WidgetPreviewFallback(context: Context, private val error: Throwable) : FrameLayout(context) {

    init {
        try {
            val message = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
            addView(
                TextView(context).apply {
                    text = "プレビューを表示できません\n$message"
                    textSize = 11f
                    maxLines = 4
                    setTextColor(0xFF8A8F98.toInt())
                    gravity = Gravity.CENTER
                },
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER)
            )
        } catch (t: Throwable) {
            // 何も描けなくてもよい。
        }
    }
}
