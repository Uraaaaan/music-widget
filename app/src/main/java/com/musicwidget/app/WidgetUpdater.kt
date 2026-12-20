package com.musicwidget.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * v3.2-bate12: 曲送り直後に「ジャケ写が届くまで描かない」ための純粋な判断。
 *
 * Apple Music は新しい曲名を先に送り、ジャケ写を 0.3〜1.5 秒後に送ってくる。
 * 曲名が変わった瞬間に描くと、ジャケ写も文字も無い「白い絵」をフェードの
 * 新しい絵にしてしまう（実機動画 1000020896 の白飛び）。
 *
 * ここでは「待つか、描くか」だけを決める（タイマーは WidgetUpdater 側）。
 */
internal object ArtGate {

    /** 再試行の間隔（ミリ秒）。Apple Music のジャケ写が届くまでに十分。 */
    const val RETRY_MS = 180L

    /** 再試行の上限（180ms × 6 ≒ 1.1 秒）。これを過ぎたらジャケ写なしで描く。 */
    const val MAX_RETRIES = 6

    internal enum class Action { DRAW, WAIT }

    /**
     * @param fade フェード切り替えが ON か（OFF なら待たない）
     * @param hasArt その曲のジャケ写がもうあるか
     * @param attempt これまでに待った回数（0 が最初）
     */
    fun decide(fade: Boolean, hasArt: Boolean, attempt: Int): Action = when {
        !fade -> Action.DRAW
        hasArt -> Action.DRAW
        attempt < MAX_RETRIES -> Action.WAIT
        else -> Action.DRAW
    }
}

/**
 * Builds and pushes the RemoteViews for every placed widget, for both designs:
 *
 *  - [Style.ONE_UI] : the original One UI pill / squircle card with a circular
 *    album art (provider [MusicWidgetProvider]).
 *  - [Style.M3]     : the Material Design 3 card with rounded-square art and a
 *    play/pause FAB (provider [MaterialMusicWidgetProvider]).
 *
 * Android 12+ (One UI 5/6/7 on Galaxy) reflows widgets live during a resize
 * drag only when the provider hands the launcher a ResponsiveRemoteViews map
 * (`RemoteViews(Map<SizeF, RemoteViews>)`). So on API 31+ every size
 * (1x2 / 1x3 / 1x4 / 2x2 / 2x3 / 2x4) is pre-bound here with its own layout and
 * proportions; older versions fall back to picking a layout from the real
 * options in onAppWidgetOptionsChanged.
 *
 * v1.4: a dedicated pill-safe layout is used when カプセル is selected, and the
 * 2-row capsule uses a 44dp pill radius.
 *
 * v2.1-beta3.0.4:
 *  - グラデーションを廃止（背景は「標準のベタ塗り」と「ジャケ写ぼかし」の2択）。
 *  - M3 は「枠の形（カプセル / 角丸カード / スクエア）」と「大きさ」から
 *    ジャケ写の一辺を出し（[m3ArtDp]）、曲名もそのサイズぶん大きくする。
 *    プレビューと本番（RemoteViews）が同じ関数を通るので、寸法が必ず揃う。
 */
object WidgetUpdater {

    const val ACTION_TOGGLE = "com.musicwidget.app.action.TOGGLE"
    const val ACTION_PREVIOUS = "com.musicwidget.app.action.PREVIOUS"
    const val ACTION_NEXT = "com.musicwidget.app.action.NEXT"

    /** The two widget designs. */
    enum class Style { ONE_UI, M3 }

    private const val ART_SIZE_PX = 320

    /**
     * v3.2-bate7: One UI の2行系ウィジェット（2×2 / 2×3 / 2×4）の標準の角丸（dp）。
     *
     * これまでは 36dp で、Galaxy One UI 8 の純正ウィジェット（22〜24dp）より
     * 1.5倍丸く浮いて見えていた。純正に揃えて 24dp にする。1行系はカプセル
     * （高さの半分）のまま。[OneUiShape] のリーフ・しずくの「大きい角」も
     * この値を使う。M3 の角丸（[M3Style] / [M3Canvas]）には影響しない。
     */
    internal const val TWO_ROW_RADIUS_DP = 24f

    /**
     * v3.2-bate11: 純正寄り 2×2 の、明るい幕の上に置く濃い文字色。
     * 純正ウィジェットと同じ、わずかに青みのある黒。
     */
    internal val STOCK_INK_DARK = 0xFF1B1B1F.toInt()

    /**
     * v3.2.1: One UI 2×2 の下部グラデーション（幕）の見た目。
     *
     * @param tint 幕の色（0xRRGGBB。不透明度は [alpha]）
     * @param alpha 一番下での不透明度（0..255）。0 は「幕なし」
     * @param ink 文字・アイコンの色（設定の白 / 黒を優先し、自動なら実際の背景で判定）
     * @param dark 幕が暗い（白文字）かどうか。▶ の丸と記号の色に使う
     * @param mode 選ばれている色（白 / 黒 / ジャケット / カスタム）
     * @param contrast 選んだ文字色の、文字帯で測った最低コントラスト比
     * @param on 幕を描くか。false は強さ 0%（ジャケ写そのまま）
     * @param veilArt 下側にぼかしたジャケ写を重ねるか
     */
    internal data class StockVeil(
        val tint: Int,
        val alpha: Int,
        val ink: Int,
        val dark: Boolean,
        val mode: String,
        val contrast: Float = 0f,
        val on: Boolean = true,
        val veilArt: Boolean = true
    )

    /**
     * v3.2.1: One UI 2×2 の幕（下部グラデーション）の色・濃さ・文字色。
     *
     * 設定（設定 > デザイン > 下部グラデーション）が未設定のときは、従来の
     * 見た目に合わせて「文字色の設定（白 / 黒）とガラスの明るさ」から白・黒を選ぶ。
     *
     * v3.2.1 の修正:
     *  - **文字色は、設定の「白」「黒」を最優先**（自動のときだけ判定する）。
     *  - 幕は下半分（5割）から。濃さは「強さ」スライダー（0..100%）で決まり、
     *    **0% は幕もぼかしもなし**（ジャケ写そのまま。文字色はジャケ写の明るさから）。
     *  - 「ジャケット」は単色を塗らず、下半分にぼかしたジャケ写を溶かし、
     *    読みやすいほうの白 / 黒の薄い陰影を強さに応じて添える。
     * 本番（ウィジェット）とプレビューは、必ずこの1か所を使う。
     */
    internal fun stockVeil(context: Context, art: Bitmap?): StockVeil {
        // 設定の文字色。「白」「黒」は絶対優先、自動のときだけ背景から決める。
        val forcedInk = when (WidgetPrefs.textInk(context)) {
            WidgetPrefs.INK_WHITE -> TintInk.WHITE
            WidgetPrefs.INK_BLACK -> STOCK_INK_DARK
            else -> null
        }
        val legacyDark = when (forcedInk) {
            TintInk.WHITE -> true
            STOCK_INK_DARK -> false
            else -> GlassStyle.surface(context, art)?.darkSurface ?: true
        }
        val mode = WidgetPrefs.effectiveStockGradient(context, legacyDark)
        val strength = WidgetPrefs.stockGradientStrength(context)
        val backdrop = TintInk.veilBackdrop(art)
        // v3.3.6: 「自動」の幕を反転した。明るい（白い）ジャケ写には黒い幕（白文字）、
        // 暗い（黒い）ジャケ写には白い幕（濃い文字）を敷く（本人の指定。白いジャケ写に
        // 白い幕が乗って文字が溶けるのを防ぐ）。文字色設定（forcedInk）は幕の選択には
        // 使わない（従来どおり、最後に forcedInk があれば ink を上書きするだけ）。
        // UI には選んだ項目（auto）をそのまま返し、描画だけ解決後の色を使う。
        val resolved = when (mode) {
            WidgetPrefs.STOCK_GRADIENT_AUTO ->
                if (TintInk.isLight(backdrop)) WidgetPrefs.STOCK_GRADIENT_BLACK
                else WidgetPrefs.STOCK_GRADIENT_WHITE
            else -> mode
        }

        // 強さ 0%（または未設定で 0）: 幕も下半分のぼかしも乗せず、ジャケ写そのまま。
        if (strength <= 0) {
            val auto = TintInk.chooseInk(
                tint = 0x000000,
                baseAlpha = 0,
                backdrop = backdrop,
                art = art
            )
            val ink = forcedInk ?: auto.ink
            return StockVeil(
                tint = 0x000000,
                alpha = 0,
                ink = ink,
                dark = ink == TintInk.WHITE,
                mode = mode,
                contrast = TintInk.contrastFor(ink, 0x000000, 0, backdrop, art, veilArt = false),
                on = false,
                veilArt = false
            )
        }

        fun scaled(alpha: Int): Int =
            (alpha * strength / 100f).roundToInt().coerceIn(0, 255)

        val album = resolved == WidgetPrefs.STOCK_GRADIENT_ALBUM
        val tint: Int
        val peak: Int
        val choice: TintInk.InkChoice
        if (album) {
            // 単色の抽出色は塗らない。下半分にぼかしたジャケ写を溶かし、
            // 「黒い陰影＋白文字」と「白い陰影＋濃い文字」の読みやすいほうを使う。
            val darkAlpha = scaled((TintInk.DARK_VEIL_ALPHA * ALBUM_SHADE).roundToInt())
            val lightAlpha = scaled((TintInk.LIGHT_VEIL_ALPHA * ALBUM_SHADE).roundToInt())
            val darkChoice = TintInk.chooseInk(0x000000, darkAlpha, backdrop, art)
            val lightChoice = TintInk.chooseInk(0xFFFFFF, lightAlpha, backdrop, art)
            // 白文字なら黒い陰影、濃い文字なら白い陰影。自動なら読みやすいほう。
            val useDarkShade = when (forcedInk) {
                TintInk.WHITE -> true
                STOCK_INK_DARK -> false
                else -> darkChoice.ratio >= lightChoice.ratio
            }
            if (useDarkShade) {
                tint = 0x000000
                peak = darkAlpha
                choice = darkChoice
            } else {
                tint = 0xFFFFFF
                peak = lightAlpha
                choice = lightChoice
            }
        } else {
            val rawTint = when (resolved) {
                WidgetPrefs.STOCK_GRADIENT_WHITE -> 0xFFFFFF
                WidgetPrefs.STOCK_GRADIENT_CUSTOM ->
                    WidgetPrefs.stockGradientColor(context) and 0xFFFFFF
                else -> 0x000000
            }
            tint = rawTint
            peak = scaled(
                if (TintInk.isLight(rawTint)) TintInk.LIGHT_VEIL_ALPHA
                else TintInk.DARK_VEIL_ALPHA
            )
            choice = TintInk.chooseInk(rawTint, peak, backdrop, art)
        }

        val ink = forcedInk ?: choice.ink
        // 明るい幕では、黒文字の輪郭がジャケ写の柄に混ざらないようぼかしを敷かない。
        // 「ジャケット」はぼかしそのものが幕なので、いつも敷く。
        val veilArt = album || !TintInk.isLight(tint)
        return StockVeil(
            tint = tint,
            alpha = peak,
            ink = ink,
            dark = ink == TintInk.WHITE,
            mode = mode,
            contrast = if (ink == choice.ink) {
                choice.ratio
            } else {
                TintInk.contrastFor(ink, tint, peak, backdrop, art, veilArt)
            },
            on = true,
            veilArt = veilArt
        )
    }

    /**
     * v3.2.1: 「ジャケット」モードの陰影の強さ（[TintInk.DARK_VEIL_ALPHA] に対する割合）。
     *
     * 単色で塗らず、ぼかしたジャケ写を主役にするため、陰影は薄めにする。
     * 実際の濃さは、この値に「強さ」スライダー（0..100%）を掛けて決める。
     */
    internal const val ALBUM_SHADE = 0.72f

    /** M3 2×2 の外側余白（widget_m3_2x2.xml の padding と揃える）。
     *  v3.1-beta9: 案3（左に大きなジャケ写・右に縦一列のボタン）でも 6dp のまま。
     *  曲名2行＋アーティスト名を確保しつつ、ジャケ写を 94dp 前後まで大きくする値。
     *  v3.1-beta11: ▶ を 52dp に広げてもジャケ写を小さくしないよう 6 → 3dp。
     *  角丸は [m3SquareCornerInsetDp] と [m3SquareTextInsetDp] で別に逃がす
     *  （中身は縦中央寄せなので、ジャケ写の上は枠の角から十分離れる）。 */
    internal const val M3_SQUARE_PADDING_DP = 3f

    /**
     * v3.1-beta7: 2×2 で枠の角丸に中身が食い込まないための、左右の追加余白（dp）。
     *
     * カプセル（角丸 44dp）・ラウンデッド（28dp）の 2×2 では、上端から 8dp の
     * 位置で枠の内側は 18.7dp / 8.4dp しかないのに、中身を 8dp から始めていた
     * ため、左上のジャケ写の角と左下の曲名が枠からはみ出していた（2026-12-01 の
     * 実機スクショ）。角丸から逆算した値を足して、中身を内側へ寄せる。
     */
    internal fun m3SquareCornerInsetDp(container: String): Float =
        when (M3Style.containerShape(container)) {
            WidgetShapes.PILL -> 6f
            // v3.1-beta11: ラウンデッドは、余白 3dp でも中身が縦中央寄せで角から
            // 離れるため、追加の余白は要らない（ジャケ写を 100dp まで広げる）。
            // v3.3-beta1: 新しい形も、丸みの強いものだけ同じ余白を使う。
            else -> 0f
        }

    /**
     * v3.1-beta10: 2×2 の右に置く「縦一列のボタン」の幅（dp）。
     *
     * 再生ボタンが 52dp になったので、列の幅も 52dp に広げる（beta10 までは
     * 44dp のボタンに合わせて 44dp だった）。
     */
    internal const val M3_SQUARE_CONTROLS_W_DP = 52f

    /** 2×2 でジャケ写とボタン列の間に空けるすき間（dp）。v3.1-beta11: 4 → 2。 */
    internal const val M3_SQUARE_ART_GAP_DP = 2f

    /**
     * v3.1: 2×2 のジャケ写を少し右へ寄せる量（dp）。
     *
     * 左余白 3dp だとジャケ写が左端に寄りすぎて見えたため、左にだけ 3dp 足す。
     * 幅 160dp のセルでは「左 3+3 + ジャケ写 97 + すき間 2 + ボタン列 52 + 右 3」で
     * ちょうど 160dp。右端の位置は変えず、中身が右へ 3dp 寄る。
     */
    internal const val M3_SQUARE_START_SHIFT_DP = 3f

    /** v3.1: 曲名とアーティスト名の間に空ける幅（dp）。XML の marginStart と揃える。 */
    internal const val INLINE_TEXT_GAP_DP = 6f

    /**
     * v3.1-beta7: 2×2 の曲名・アーティスト名にだけ足す左余白（dp）。
     *
     * 角丸 44dp のカプセルでは、下端から 8dp の位置で枠の内側が 18.7dp 必要なのに対し、
     * ジャケ写は自分の角が丸いぶん 14dp でも収まる。曲名は文字の左端がそのまま
     * 出るので、テキストだけ追加で内側へ寄せる（ジャケ写を小さくしないため）。
     */
    internal fun m3SquareTextInsetDp(container: String): Float =
        when (M3Style.containerShape(container)) {
            // v3.1-beta8: 余白を 6dp に詰めたので、カプセル(角丸44dp)では曲名の
            // 左端が角の弧に 3dp はみ出していた。5 → 9dp に広げる。
            WidgetShapes.PILL -> 9f
            // v3.1-beta11: 余白が 3dp になったので、ラウンデッドでも曲名の左端が
            // 下端の角丸（28dp）に 1.5dp ほど掛かる。文字だけ 3dp 内側へ。
            WidgetShapes.ROUND, WidgetShapes.SQUIRCLE -> 3f
            else -> 0f
        }

    /** M3 2×2 の再生ボタンの一辺（右の縦一列の真ん中）。
     *  v3.1-beta9: 50 → 36dp（案3）。
     *  v3.1-beta10: 36 → 44dp（約 1.2 倍）。 ⏮ ⏭ はその分小さくして、縦の
     *  3つがジャケ写の高さいっぱいにちょうど収まるようにする（下の [metrics]）。
     *  v3.1-beta11: 44 → 52dp（約 1.5 倍。本人の「52〜54dp」）。ジャケ写の
     *  底辺からはみ出さないよう、⏮ ⏭ は 21dp に詰めて3つでちょうど収める。 */
    internal const val M3_SQUARE_PLAY_DP = 52f

    /** M3 2×2 の ⏮ ⏭ の一辺（dp）。v3.1-beta11: 24 → 20（▶ を広げた分）。 */
    internal const val M3_SQUARE_SKIP_DP = 20f

    /** v3.1-beta10: 2×2 の縦一列で、▶ の上下に空ける余白（dp）。 */
    internal const val M3_SQUARE_PLAY_MARGIN_DP = 2f

    /**
     * v3.2-bate3: 6サイズ×2デザインの組み立てをメインスレッドから逃がすための
     * 単一ワーカー。ボタン操作や曲送りの直後にホームが固まらないようにする。
     * 最後の状態だけ送ればよいので、実行待ちは1件にまとめる（[updateQueued]）。
     */
    private val updateExecutor by lazy {
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "widget-update").apply { isDaemon = true }
        }
    }
    private val updateQueued = AtomicBoolean(false)

    /**
     * v3.3.4 (1-6.6): 全体更新の実行中に来た依頼を「もう1回だけ」に畳むフラグ。
     *
     * 以前は実行開始時に [updateQueued] を下ろしていたため、実行中に来た依頼が
     * そのまま別のタスクとして積み上がっていた。実行が終わってから下ろし、
     * 実行中に増えた分は完了後の1回にまとめる。
     */
    private val updateAgain = AtomicBoolean(false)

    /**
     * v3.3.4 (監査 P1): 送信世代のキー。プロバイダとウィジェット ID の組ごとに数える。
     *
     * 以前はプロバイダごとに1本だったため、同じプロバイダの別ウィジェットを
     * 更新・リサイズするだけで、待機中の遅延送信まで「古い」と判定されて捨てられていた。
     */
    private data class ProviderSendKey(val provider: Class<*>, val appWidgetId: Int)

    /**
     * v3.2-bate14 / v3.3.4 (監査 P1): (プロバイダ, appWidgetId) ごとの送信世代
     * （18ms 遅延送信の世代管理）。
     */
    private val providerSendGenerations = ConcurrentHashMap<ProviderSendKey, AtomicLong>()

    /**
     * v3.3.4 (監査 P1): 次の送信世代へ進めて返す。
     * [updateProvider] の各 id と単発の [update] の両方で、送信の前に呼ぶ。
     */
    private fun nextSendGeneration(provider: Class<*>, appWidgetId: Int): Long =
        providerSendGenerations
            .getOrPut(ProviderSendKey(provider, appWidgetId)) { AtomicLong(0L) }
            .incrementAndGet()

    /** Style に対応する本番のプロバイダ。送信世代のキーに使う。 */
    internal fun providerClassFor(style: Style): Class<*> =
        if (style == Style.M3) MaterialMusicWidgetProvider::class.java
        else MusicWidgetProvider::class.java

    /**
     * v3.3.4 (1-3): 直前のバー・歌詞送信で、どのウィジェットに何を送ったか。
     *
     * バーだけの更新で、バーの描画ピクセル位置と歌詞行キーが前回と同じなら送らない。
     * また、曲長から「1px 動くのにかかる時間」を下限にして送信を間引く。
     */
    private class SentProgressState(
        val stateKey: String,
        val sentAtMs: Long,
        val lastBarAtMs: Long
    )
    private val progressSentLock = Any()
    private val progressSentStates = HashMap<Int, SentProgressState>()

    /** テスト用: バー送信の記録を空にする。 */
    internal fun clearProgressSentStateForTest() {
        synchronized(progressSentLock) { progressSentStates.clear() }
    }

    /**
     * v3.2-bate11: ウィジェットへの送信を1本に直列化するロック。
     *
     * 曲送りの全体更新（[updateAll]）、1秒ティッカー（[updateProgressOnly]）、
     * フェードの後始末（[hideFadeOverlay]）がそれぞれ別のスレッドから
     * `updateAppWidget` を呼ぶため、組み立てと送信の途中で別の更新が割り込むと、
     * 古い状態を組んだ RemoteViews が後から届いて新しい表示を上書きすることが
     * あった（歌詞がたまに戻る・フリーズする原因）。
     */
    private val pushLock = Any()

    /** v3.3.6: 診断ログの同じ内容の連続記録を抑えるためのロックと最後のキー。 */
    private val diagLock = Any()
    private var lastDiagKey = ""

    private fun logDiagOnce(key: String, message: String) {
        synchronized(diagLock) {
            if (key == lastDiagKey) return
            lastDiagKey = key
            DiagnosticLog.add("widget", message)
        }
    }

    /** テスト用: 診断ログの重複抑止状態を戻す。 */
    internal fun resetDiagForTest() {
        synchronized(diagLock) { lastDiagKey = "" }
    }

    /** v3.2-bate11: バー・歌詞の更新が実行待ちか（キューを溜めない）。 */
    private val progressQueued = AtomicBoolean(false)

    /** v3.2-bate11: 待っている間に歌詞の行が変わったか（スキップしても絵を抜かない）。 */
    private val pendingLyric = AtomicBoolean(false)

    // ------------------------------------- v3.2.1: 更新失敗の再試行 --//

    private const val TAG = "WidgetUpdater"

    /** 1回の要求で、連続して再試行する回数（短時間連打を防ぐ上限）。 */
    internal const val PROGRESS_MAX_RETRIES = PlaybackUpdatePolicy.MAX_PROGRESS_RETRIES

    /** 再試行の間隔（1回目 300ms、以降 1秒ずつ増やす）。 */
    internal const val PROGRESS_RETRY_BASE_MS = PlaybackUpdatePolicy.BASE_RETRY_MS

    /**
     * v3.3.1: 送信結果を受け取る要求（コールバック）の待ち行列。
     *
     * 以前はコールバックだけを1つのリストに積み、実行中のジョブの結果を
     * 後から積まれたコールバックにも配っていた。そのため「まだ描いていない行の
     * コールバック」が前のジョブの成功を受け取り、その行が届いたことにされて
     * 固まることがあった。いまは要求ごとに積み、1回の実行で処理した要求だけに
     * 結果を返す（実行中に来た要求は次の実行で必ず処理する）。
     */
    private val progressResultLock = Any()
    private val progressRequests = ArrayList<ProgressRequest>()

    private class ProgressRequest(
        val lyricChanged: Boolean,
        val onResult: ((Boolean) -> Unit)?
    )

    /** v3.3.1: 置かれているプロバイダごとの更新結果。 */
    internal enum class ProgressOutcome {
        /** そのプロバイダのウィジェットは置かれていない。 */
        NO_WIDGETS,
        /** 置かれているが、この要求で描き直すものが無い（バー OFF かつ歌詞の変化なし等）。 */
        NO_WORK,
        /** フェード中などのため送らずに保留した（成否は未確定）。 */
        SKIPPED,
        /** 置かれているすべてのウィジェットへ送れた。 */
        DELIVERED,
        /** 送ろうとして失敗した（1つでも失敗を含む）。 */
        FAILED
    }

    /** 連続失敗の回数（成功で 0 に戻す）。 */
    private val progressRetryCount = java.util.concurrent.atomic.AtomicInteger(0)

    /** 再試行の予約（1本だけ）。 */
    private val progressRetryHandler by lazy { Handler(Looper.getMainLooper()) }
    private val progressRetryPosted = AtomicBoolean(false)

    /** フェードが終わらずにタイムアウトした回数（通常の更新が通ったら 0 に戻す）。 */
    private val fadeTimeoutRounds = java.util.concurrent.atomic.AtomicInteger(0)

    /** v3.1-beta8: 2×2 でジャケ写と曲名の間に空ける隙間（dp）。 */
    internal const val M3_SQUARE_TITLE_GAP_DP = 7f

    /** M3 1行の外側余白（v3.1-beta6: 上下左右とも同じ 6dp）。 */
    internal const val M3_ROW_PADDING_DP = 6f

    /**
     * v3.1-beta8: 1×X でジャケ写と曲名を少し右へ動かす量（dp）。
     *
     * 本人の「ジャケ写と曲名を右に移動して」を受けて、左の余白だけを増やす。
     * 上下の余白は 6dp のままなので、ジャケ写の大きさは変わらない。
     */
    internal const val M3_ROW_SHIFT_DP = 3f

    /**
     * v3.1-beta2: キャンバス（1枚絵）のビットマップの長辺の上限 px。
     * RemoteViews で6サイズぶんを同時に渡すので、大きすぎると受け渡しが重い。
     */
    private const val MAX_CANVAS_PX = 520f

    private const val RC_PREVIOUS = 11
    private const val RC_TOGGLE = 12
    private const val RC_NEXT = 13

    /** v3.3-beta4: [PlayerLaunch] も同じ要求コードでタップの PendingIntent を作る。 */
    internal const val RC_OPEN = 14
    private const val RC_LOCK = 15
    private const val RC_UPDATE = 16
    /** v3.3.4: [PlayerLaunch.open] の中継用。RC_LOCK(15) と重複しないよう分離。 */
    internal const val RC_OPEN_RELAY = 17

    /** v3.3.4 (監査 P0): 通知アクセス未許可の案内画面用。他の RC_* と重複しない値。 */
    internal const val RC_NOTIFICATION_GUIDE = 18

    /** The white ink the widget uses on dark surfaces. */
    private const val INK_WHITE = 0xFFFFFFFF.toInt()

    /**
     * レイアウトの外側余白 (dp)。1行のピルは上下 5dp / 左右 4dp、2行のカードは
     * 左右 4dp。widget_1x2.xml 〜 widget_2x4.xml の `layout_margin*` と必ず
     * 同じ値にしておくこと（塗りとフチ線が 1dp もずれないようにするため）。
     * v2.0-beta3: 7dp → 5dp にして、ピルの高さを 64dp → 68dp にした。
     */
    internal const val PILL_INSET_H_DP = 4f
    internal const val PILL_INSET_V_DP = 5f
    internal const val CARD_INSET_H_DP = 4f

    /**
     * Size of the surface itself (what the gradient / glass bitmaps draw), i.e.
     * the layout cell minus the outer margins. Keeping the bitmaps at this size
     * means the rounded caps keep their true radius after the launcher scales
     * them instead of looking stretched.
     */
    internal fun surfaceSize(
        widthDp: Float,
        heightDp: Float,
        capsule: Boolean,
        m3: Boolean
    ): Pair<Float, Float> {
        if (m3) return widthDp to heightDp
        val insetH = if (capsule) PILL_INSET_H_DP else CARD_INSET_H_DP
        val insetV = if (capsule) PILL_INSET_V_DP else 0f
        return (widthDp - insetH * 2f) to (heightDp - insetV * 2f)
    }

    /** One variant of the widget: the size it is designed for, its layout and shape. */
    internal class Variant(
        val widthDp: Float,
        val heightDp: Float,
        val layout: Int,
        /** 1-row layouts are a full capsule (radius 999dp); 2-row ones a squircle. */
        val capsule: Boolean,
        /** 曲名の基準サイズ（sp）。アーティスト名・2行表示のぶん、ここから縮める。 */
        val titleSp: Float,
    )

    // Keys are the sizes the layouts are designed for: one row is a capsule
    // around 74dp tall, two rows a card around 165dp tall. v1.5.1: the 1-row
    // layouts keep the same cell but inset the pill by 7dp top/bottom, so the
    // capsule the user sees is a slim 64dp.
    // v2.1-beta5: 曲名をもう一段大きく（実機スクショで「若干小さくなってる」との声）。
    /**
     * v3.1-beta4: 1行は3サイズとも同じレイアウト（右を「上: 曲名 / 下: 操作列」の
     * 2段にする）。余白とジャケ写の一辺は実行時に決めるので、カプセル専用の
     * レイアウトは無くなった。
     *
     * v3.1-beta5: その1行統合は M3 だけの話。One UI まで widget_1row にした
     * ことで、ボタン位置とプレビュー幅が崩れたので、One UI の1行は v3.0 の
     * サイズ別レイアウト（widget_1x2 / 1x3 / 1x4）へ戻した。
     */
    private val ONE_UI_VARIANTS = listOf(
        Variant(170f, 78f, R.layout.widget_1x2, true, 17f),
        Variant(255f, 78f, R.layout.widget_1x3, true, 19.5f),
        Variant(340f, 78f, R.layout.widget_1x4, true, 20f),
        Variant(170f, 165f, R.layout.widget_2x2, false, 19.5f),
        Variant(255f, 165f, R.layout.widget_2x3, false, 22f),
        Variant(340f, 165f, R.layout.widget_2x4, false, 24f)
    )

    private val M3_VARIANTS = listOf(
        Variant(170f, 78f, R.layout.widget_m3_1row, true, 14.5f),
        Variant(255f, 78f, R.layout.widget_m3_1row, true, 18f),
        Variant(340f, 78f, R.layout.widget_m3_1row, true, 19f),
        // v3.1-beta7: 2×2 の実セルは 170×165 ではなく **160×184**（縦長）だった
        // （2026-12-01 の実機スクショを測って判明）。設計を実寸に合わせる。
        Variant(160f, 184f, R.layout.widget_m3_2x2, false, 17f),
        Variant(255f, 165f, R.layout.widget_m3_2x3, false, 20.5f),
        Variant(340f, 165f, R.layout.widget_m3_2x4, false, 22f)
    )

    internal fun variants(style: Style): List<Variant> =
        if (style == Style.M3) M3_VARIANTS else ONE_UI_VARIANTS

    /**
     * v3.2-bate4: 1サイズ分の RemoteViews を組み立てる（本番・プレビュー・テストで同じ道筋）。
     * [artOverride] はジャケ写の差し替え（プレビュー・テスト用。null なら今の曲）。
     */
    internal fun boundViews(
        context: Context,
        style: Style,
        variant: Variant,
        artOverride: Bitmap? = null,
        cell: Pair<Float, Float>? = null
    ): RemoteViews {
        val views = RemoteViews(context.packageName, layoutFor(context, variant, style))
        bind(context, views, variant, style, artOverride, cell)
        // v3.2-bate6: フェード用の常駐 ViewFlipper は、ふだん全部 GONE。
        // 新しいレイアウトを inflate するたびに確実に隠す（残り防止）。
        // v3.3-beta1: 全面ジャケットのレイアウトには Flipper が無いので触らない
        //（存在しない ID への操作は RemoteViews の適用時に失敗する）。
        if (!(style == Style.M3 && usesFullCoverLayout(context, variant))) hideAllFlippers(views)
        return views
    }

    /** v3.2-bate6: 常駐 ViewFlipper を全部隠す。 */
    internal fun hideAllFlippers(views: RemoteViews) {
        for (id in FADE_FLIPPER_IDS) {
            views.setViewVisibility(id, View.GONE)
        }
    }

    /**
     * v3.2-bate6: 速さごとの常駐 ViewFlipper と、その2枚の子の ID。
     *
     * レイアウト XML に最初から入っているので、inflate した時点で1枚目
     * （前の絵）が描かれる。2枚目（新しい絵）へ setDisplayedChild するだけで、
     * in/out アニメが確実に走る（addView 方式の「フェードが飛ぶ」不具合の修正）。
     */
    internal class FadeSlots(
        val flipperId: Int,
        val oldId: Int,
        val newId: Int
    )

    internal val FADE_FLIPPER_IDS = intArrayOf(
        R.id.widget_flipper_040,
        R.id.widget_flipper_070,
        R.id.widget_flipper_100
    )

    /**
     * v3.2-bate10: フェードの速さの選択を廃止したので、常に 0.7 秒の
     * ViewFlipper（`widget_flipper_070`）を使う。
     *
     * レイアウトには bate6 で入れた 0.4 / 0.7 / 1.0 秒の3つが残っているが、
     * 使うのはこの1つだけ（ほかは GONE のまま。古い版との互換のため消していない）。
     * [durationMs] は旧設定の移行用に受け取るだけで、どの値でも 0.7 秒を使う。
     */
    internal fun fadeSlots(durationMs: Int = WidgetPrefs.FADE_DEFAULT_MS): FadeSlots =
        FadeSlots(R.id.widget_flipper_070, R.id.widget_flipper_070_a, R.id.widget_flipper_070_b)

    /**
     * v3.1-beta1: M3 で新しいスタイル（ぼかし・2色・円形・レコード）を
     * 選んでいるときは、ビットマップを貼る共通レイアウトを使う。
     *
     * v3.1-beta6: キャンバスが要るのは「レコード」「円形」だけ（斜めピルは削除）。
     * 円形は、ウィジェット枠の縦横が違っても円が楕円に伸びないよう、ビットマップを
     * 均等スケールで置く（fitCenter）レイアウトを使う。
     */
    private fun layoutFor(context: Context, variant: Variant, style: Style): Int {
        if (style != Style.M3) {
            // v3.2-bate11: One UI の 2×2 だけ、鼻正寄りの「全面ジャケ写」レイアウト。
            // （本人確定案 downloads/ideas/mw_oneui_2x2_stock.png。他のサイズと
            //   Material 3 は従来のまま）
            if (variant.heightDp >= 120f && variant.widthDp < 200f) {
                return R.layout.widget_2x2_stock
            }
            return variant.layout
        }
        val twoRows = variant.heightDp >= 120f
        val design = M3Design.resolve(WidgetPrefs.m3Design(context), variant.widthDp, twoRows)
        // v3.3-beta1: 「全面ジャケット」は専用レイアウト（写真1枚＋曲名だけ）。
        // 1×2 の狭いレイアウトより先に見る（どのサイズでも全面にする）。
        if (M3Design.isFullCover(design)) return R.layout.widget_m3_full_cover
        // v3.1-beta7: 狭い 1×2 は、操作列が右エリアに収まるよう詰めたレイアウト。
        if (!twoRows && variant.widthDp < 215f) return R.layout.widget_m3_1row_narrow
        if (!M3Design.isCanvas(design, !twoRows)) return variant.layout
        // 円形とレコードは「円」が主役なので、スロットの縦横差で楕円に伸びない
        // よう、均等スケール（fitCenter）のレイアウトを使う。
        // v3.1: 円形 2 は外周のプログレスリングを毎秒差し替えるため、セル全体に
        // 透明なリングを重ねられるレイアウトを使う。
        if (design == M3Design.CIRCLE_ART) return R.layout.widget_m3_canvas_ring
        return if (design == M3Design.CIRCLE ||
            design == M3Design.VINYL
        ) {
            R.layout.widget_m3_canvas_round
        } else {
            R.layout.widget_m3_canvas
        }
    }

    /** プレビューで使うレイアウトと設計サイズ（本番と同じ組み合わせ）。 */
    internal class PreviewSpec(
        val layout: Int,
        val widthDp: Float,
        val heightDp: Float,
        val capsule: Boolean,
        /** 曲名の基準サイズ（sp）。プレビューでも本番と同じ規則で縮める。 */
        val titleSp: Float
    )

    /** v2.1: プレビューのサイズ切替（1×2 〜 2×4 の6種類）。 */
    internal fun previewSpec(context: Context, style: Style, index: Int): PreviewSpec {
        val list = variants(style)
        val variant = list[index.coerceIn(0, list.lastIndex)]
        return PreviewSpec(
            layoutFor(context, variant, style),
            variant.widthDp,
            variant.heightDp,
            variant.capsule,
            variant.titleSp
        )
    }

    /**
     * v3.1-beta4: 実コードレンダリング（WidgetRenderTest）用の入口。
     * 本番とまったく同じ [bind] を通した RemoteViews を返すので、テストは
     * これを実際の View に適用して描くだけでいい。
     */
    internal fun previewRemoteViews(context: Context, style: Style, index: Int): RemoteViews {
        val list = variants(style)
        val variant = list[index.coerceIn(0, list.lastIndex)]
        val views = RemoteViews(context.packageName, layoutFor(context, variant, style))
        bind(context, views, variant, style)
        return views
    }

    /**
     * v3.1-beta1: 曲名の文字サイズ（sp）。
     *
     * 1行は「右エリアを上: 曲名 / 下: 操作列の2段」にしたので、使える高さは
     * ジャケ写の一辺（＝内側の高さ）から操作列とアーティスト名を引いた分。
     * 曲名が2行のときは1行あたりの高さで割る。
     *
     * @param contentDp 右エリアの高さ（ふつうはジャケ写の一辺）。省くと 62。
     */
    internal fun titleSize(
        baseSp: Float,
        twoRows: Boolean,
        lines: Int,
        withArtist: Boolean,
        contentDp: Float = if (twoRows) 141f else 62f,
        artDp: Float = 62f
    ): Float {
        val controlsDp = controlsHeightDp(twoRows, false, lines, true, withArtist, artDp) ?: 32f
        val artistDp = if (withArtist) 11f else 0f
        val fit = (contentDp - controlsDp - artistDp) / (lines * 1.18f)
        return minOf(baseSp, fit).coerceAtLeast(if (twoRows) 11f else 9.5f)
    }

    /**
     * アーティスト名のサイズ（曲名より小さく、8.5〜12.5sp に収める）。
     *
     * v3.1-beta7: Material 3 は [large] = true でひと回り大きくする（本人の
     * 「1×x も 2×x もアーティスト名はもっとでかく」）。beta6 までは 10sp で
     * 頭打ちになっていて、実機の 2×2 で「亜咲花」が小さすぎた。
     * One UI は v3.0 の見た目を保つため、従来の値のまま。
     */
    internal fun artistSize(
        titleSp: Float,
        oneRow: Boolean = false,
        large: Boolean = false
    ): Float = if (large) {
        (titleSp * 0.85f).coerceIn(if (oneRow) 11f else 13f, if (oneRow) 13f else 15f)
    } else {
        (titleSp * 0.66f).coerceIn(8.5f, if (oneRow) 10f else 12.5f)
    }

    /** アーティスト名は曲名より一段薄く（同じ色の 70%）。 */
    internal fun artistInk(ink: Int): Int =
        (ink and 0x00FFFFFF) or ((if (ink == INK_WHITE) 0xCC else 0xF0) shl 24)

    /**
     * v3.2.1: 前後の歌詞の濃さ。
     *
     * 現在行より薄く見せるが、明るい幕の上の黒文字は半透明だと細く滲んで
     * 見えるので、黒は 77%、白は 65% にとどめる（以前は 56%）。
     */
    internal fun secondaryLyricInk(ink: Int): Int =
        (ink and 0x00FFFFFF) or ((if (ink == INK_WHITE) 0xA6 else 0xC4) shl 24)

    /**
     * v3.1-beta1: 1行の操作列の高さ（dp）。ジャケ写の一辺の 52%（26〜34dp）。
     * 大きいジャケ写ほど再生ボタンも大きくなる。
     */
    internal fun oneRowControlsDp(artDp: Float): Float =
        (artDp * 0.60f).coerceIn(27f, 34f)

    /**
     * 1行で曲名の下にアーティスト名を出せるか。曲名を読める大きさ（9.5sp）
     * で2行使うと入らない場合は、アーティスト名を諦める（潰れた文字を出さない）。
     */
    internal fun artistFitsOneRow(artDp: Float, controlsDp: Float, lines: Int): Boolean =
        artDp - controlsDp - 11f >= lines * 9.5f * 1.18f

    /**
     * 操作列の高さ（dp）。1行はジャケ写の一辺から、2行はカードの形から決める。
     */
    internal fun controlsHeightDp(
        twoRows: Boolean,
        square: Boolean,
        lines: Int,
        m3: Boolean,
        withArtist: Boolean = false,
        artDp: Float = 62f
    ): Float? = when {
        !twoRows -> if (lines == 2) 26f else oneRowControlsDp(artDp)
        square -> if (m3) 46f else 38f
        else -> null
    }

    /**
     * 再生ボタンの一辺（dp）。1行は操作列いっぱい（＝大きめ）、2行は据え置き。
     */
    internal fun playSizeDp(
        twoRows: Boolean,
        square: Boolean,
        lines: Int,
        m3: Boolean,
        withArtist: Boolean = false,
        artDp: Float = 62f
    ): Float {
        if (!twoRows) {
            val controls = controlsHeightDp(false, false, lines, m3, withArtist, artDp) ?: 32f
            return controls
        }
        return if (square) 46f else 48f
    }

    /**
     * v3.1-beta1: M3 のジャケ写の一辺（dp）。
     *
     * 1行は「上下左右の余白を同じにする」ため、高さ（78dp）から余白を引いた
     * 正方形にする。1×2 は横幅が狭いので一回り小さく（56dp）して、右の
     * 「曲名 + ⏮▶⏭」の幅を確保する。カプセルは左右の端が半円なので 6dp 小さく。
     */
    internal fun m3ArtDp(widthDp: Float, twoRows: Boolean, container: String): Float {
        if (!twoRows) {
            // v3.1-beta6: 高さ 78dp から上下の余白 6dp ずつを引いた 66dp まで。
            // カプセルは端が半円なので、丸の内側（高さの 0.70）までにする
            // （v3.1-beta7: 0.64 → 0.70。「ジャケ写が少し左寄りで小さく見える」
            //  との声を受けて、角丸ジャケ写の角が丸の内側に収まる最大まで広げた）。
            val capLimit = if (M3Style.containerShape(container) == WidgetShapes.PILL) 78f * 0.70f else 78f
            val base = minOf(78f - M3_ROW_PADDING_DP * 2f, capLimit)
            return if (widthDp < 215f) minOf(base, 58f) else base
        }
        // 2×3 / 2×4 は横並びで、右の曲名・操作列の幅を残す必要があるので据え置き
        // （v3.1-beta6 は余白だけ 12 → 10dp に詰めた）。
        val base = when {
            widthDp < 215f -> 62f
            widthDp < 300f -> 104f
            else -> 112f
        }
        return when (container) {
            M3Style.CONTAINER_PILL -> base - 4f
            M3Style.CONTAINER_SQUARE -> base + 4f
            else -> base
        }
    }

    /**
     * 2×2 のジャケ写の一辺（v3.1-beta6 → v3.1-beta7）。
     *
     * 左と上は 8dp だけ空けて左上いっぱいに置き、右には ▶（46dp）と ⏮ ⏭ の列を
     * 残す。曲名は下の全幅（2行 + 余白）を使う。
     *
     * v3.1-beta7: カプセル・ラウンデッドでは、枠の角丸からはみ出さないよう
     * 左右に [m3SquareCornerInsetDp] を足したぶんだけジャケ写が小さくなる。
     */
    internal fun m3SquareArtDp(widthDp: Float, heightDp: Float, container: String): Float {
        // v3.1-beta9: 案3。幅は「左の余白 + ジャケ写 + すき間 + 固定のボタン列」で決まる。
        // v3.1-beta11: 左右とも「余白 + 枠の角丸ぶんの追加余白」で空ける。片側だけ
        // 引いていたため、カプセル枠ではボタン列が 4dp 行からはみ出して、▶ の右端が
        // 切り取られていた（プレビューで発見）。
        val inset = m3SquareCornerInsetDp(container)
        // v3.1: 左だけ 3dp 足して、ジャケ写を少し右へ寄せる（右端は変えない）。
        val left = M3_SQUARE_PADDING_DP + inset + M3_SQUARE_START_SHIFT_DP
        val end = M3_SQUARE_PADDING_DP + inset
        val byWidth = widthDp - left - end -
            M3_SQUARE_ART_GAP_DP - M3_SQUARE_CONTROLS_W_DP
        val byHeight = heightDp - M3_SQUARE_PADDING_DP * 2f
        return minOf(104f, byWidth, byHeight).coerceAtLeast(48f)
    }

    /**
     * 実際に使う寸法（dp）。描画・プレビュー・タップ位置のすべてがこれを見る。
     *
     * v3.1-beta1:
     *  1行  : ジャケ写を縦いっぱい（上下左右の余白を同じに）、右は「曲名 / 操作列」の2段。
     *  2×2  : ジャケ写を左上に大きく、右に曲名、下に大きめの操作列。
     */
    internal class Metrics(
        val artDp: Float,
        val controlsDp: Float,
        val playDp: Float,
        /** ⏮ ⏭ の一辺（dp）。0 なら XML の値のまま。v3.1-beta6 で追加。 */
        val skipDp: Float = 0f,
        val paddingDp: Float,
        val endPaddingDp: Float,
        /** 枠の角丸からジャケ写を離すための、左だけの追加余白（dp）。 */
        val startExtraDp: Float,
        val titleSp: Float,
        val artistSp: Float,
        /** 実際にアーティスト名を出すか（1行で入らないときは false）。 */
        val showArtist: Boolean,
        /** 曲名の最大行数（v3.1-beta4: 1×2 だけ2行）。 */
        val titleLines: Int = 1,
        /**
         * v3.1-beta9: アーティスト名を曲名の**横**に出すレイアウトか。
         * true のとき、はみ出さないよう bind が setMaxWidth で幅を頭打ちにする。
         */
        val artistInline: Boolean = false,
        /**
         * v3.1-beta10: 操作列の幅（dp）。0 なら XML の値のまま（2×2 の縦一列で、
         * 再生ボタン 44dp に合わせて列の幅も広げるために使う）。
         */
        val controlsWidthDp: Float = 0f
    )

    internal fun metrics(
        variant: Variant,
        m3: Boolean,
        lines: Int,
        container: String,
        withArtist: Boolean,
        /** v3.2: 歌詞を出すときは、曲名1行＋歌詞のぶんだけ高さを空ける。 */
        lyrics: Boolean = false
    ): Metrics {
        val twoRows = variant.heightDp >= 120f
        val square = twoRows && variant.widthDp < 200f
        // 歌詞は 2行以上のサイズにだけ出し、出すときはアーティスト名を譲る
        // （曲名・歌詞・ボタンで縦が埋まるため）。
        val showArtist = withArtist && !lyrics

        // ------------------------------------------------------------ One UI --
        // v3.1-beta2: One UI は v3.0 の寸法に戻す。v3.1-beta1 では曲名を
        // titleSize() に通していたため、右エリアを2段にしたぶん曲名だけが
        // 小さくなっていた（1×4 で 20sp → 16sp）。One UI はレイアウトも
        // 2段のまま（元からこの形）なので、曲名は variant の基準サイズをそのまま使う。
        //
        // v3.1-beta5: 1×2 専用の縮小（11.5sp・2行・46dp）は、v3.1-beta4 の
        // 1行レイアウトに合わせたものだったので撤去。v3.0 のようにレイアウト
        // 自身の寸法に任せる（実行時の上書きは 2行設定のときのジャケ写だけ）。
        if (!m3) {
            // v3.2-bate11: One UI の 2×2 だけ鼻正寄りの「全面ジャケ写」。
            // ジャケ写はレイアウト側でセルいっぱい（実行時の寸法上書きはしない）。
            // 曲名は 2行まで、歌詞 ON のときは1行にして歌詞のぶんを空ける。
            if (twoRows && variant.widthDp < 200f) {
                return Metrics(
                    artDp = 0f,
                    controlsDp = 0f,
                    playDp = 0f,
                    skipDp = 0f,
                    paddingDp = 0f,
                    endPaddingDp = 0f,
                    startExtraDp = 0f,
                    titleSp = if (lyrics) 15.5f else 17f,
                    artistSp = if (lyrics) 10.5f else 11.5f,
                    showArtist = showArtist,
                    titleLines = if (lyrics) 1 else maxOf(lines, 2),
                    artistInline = false
                )
            }
            // v3.1-beta5: v3.0 の寸法の決め方（titleSize / controlsHeightDp / artSizeDp）を
            // そのまま使う。1行の曲名は layout の textSize ではなく、v3.0 と同じく
            // 内側の高さから逆算した値（1×2 は 17sp、2行なら 14.4sp）。
            //
            // v3.1.1: アーティスト名を出したときに曲名が小さくなるバグの修正。
            //
            // 1×3 / 1×4 は v3.1-beta9 からアーティスト名を曲名の**横**に並べて
            // いるので、曲名の下に1行ぶんの高さ（11dp）を空ける必要がない。
            // それでも withArtist=true を渡していたため、曲名が基準サイズ
            // （1×3 は 19.5sp、1×4 は 20sp）ではなく 14.4sp まで縮んでいた
            // （プレビューで発覚）。横に並ぶときは曲名の高さを削らない。
            //
            // 1×2 だけは文字欄が狭く（ジャケ写を引くと約 74dp）、アーティスト名を
            // 曲名の下に置くので、曲名を基準サイズまで広げると短い曲名まで
            // 「ハルジ…」と省略されてしまう（プレビューで確認）。1×2 は従来どおり
            // 下に出すアーティスト名のぶんだけ曲名を詰める。
            val inlineArtist = !twoRows && variant.widthDp >= 215f
            val artistBelow = showArtist && !inlineArtist
            val title = titleSize(variant.titleSp, twoRows, lines, artistBelow)
            return Metrics(
                // v3.2-bate6: 2×2 は「上段左に大きなジャケ写・右に縦並びの
                // 操作ボタン、下段に左寄せの文字」。歌詞 ON のときは 165dp に
                // 収めるため 88dp に詰める（歌詞 OFF は 104dp）。
                artDp = when {
                    square && lyrics -> 86f
                    square -> 104f
                    else -> 0f
                },
                controlsDp = if (square) (if (lyrics) 86f else 104f)
                else controlsHeightDp(twoRows, square, lines, false, withArtist) ?: 0f,
                playDp = if (square) (if (lyrics) 36f else 44f) else 0f,
                skipDp = if (square) (if (lyrics) 26f else 30f) else 0f,
                paddingDp = 0f,
                endPaddingDp = 0f,
                startExtraDp = 0f,
                titleSp = title,
                artistSp = artistSize(title, oneRow = !twoRows),
                showArtist = showArtist,
                titleLines = if (lyrics) 1 else lines,
                // v3.1-beta9: One UI の 1×3 / 1×4 はアーティスト名を曲名の横に
                // 並べる（widget_1x3 / 1x4）。1×2 と 2×2〜2×4 は文字欄が狭く、
                // 横に並べると曲名が 1〜3文字で切れてしまうため、従来どおり
                // 曲名の下に小さく置く（ボタン列は全幅なので左右には動かない）。
                artistInline = inlineArtist
            )
        }

        // ----------------------------------------------------------- Material 3 --
        val narrowRow = !twoRows && variant.widthDp < 215f
        val pill = container == M3Style.CONTAINER_PILL

        // v3.1-beta6: 1行（1×2〜1×4）。
        //  - 上下左右の余白を同じ 6dp にして、中身をセルの真ん中に置く
        //    （beta5 は下だけ +4dp していて、全体が2dp上に寄っていた）
        //  - ジャケ写は「はみ出さない最大」まで大きく（カプセルだけ丸の内側）
        //  - ⏮ ▶ ⏭ は大きくし、間隔を広げて右エリアの中央に
        if (!twoRows) {
            val pad = M3_ROW_PADDING_DP
            val capLimit = if (pill) variant.heightDp * 0.70f else variant.heightDp
            val artDp = minOf(variant.heightDp - pad * 2f, capLimit)
                .let { if (narrowRow) minOf(it, 58f) else it }
            val play = if (narrowRow) 30f else (artDp * 0.56f).coerceIn(30f, 37f)
            val skip = play * 0.78f
            // v3.1-beta7: 1×2 でも「1行」設定を守る（beta6 までは狭いので
            // 強制的に2行にしていて、1行を選んでも2行になっていた）。
            // v3.1-beta9: 狭い 1×2 でアーティスト名を出すときは、曲名の下に
            // 1行ぶん添えるので、曲名は1行に絞る（縦にはみ出さないため）。
            val titleLines = if (narrowRow && withArtist) 1 else lines.coerceIn(1, 2)
            val content = variant.heightDp - pad * 2f
            val fit = ((content - play - 2f) / (titleLines * 1.18f)).coerceAtLeast(9.5f)
            val title = minOf(if (narrowRow) 12.5f else variant.titleSp, fit)
            return Metrics(
                artDp = artDp,
                controlsDp = play,
                playDp = play,
                skipDp = skip,
                paddingDp = pad,
                // カプセルは右端も半円なので、操作列が枠の弧で切られないよう
                // 少し内側までにする（v3.1-beta7: 6 → 8dp）。
                endPaddingDp = if (pill) 8f else pad,
                // カプセルは左端が半円なので、ジャケ写を丸の中心へ寄せる。
                // v3.1-beta7: 丸の中心より 2dp 右へ（実機で「少し左寄り」に見えた）。
                // v3.1-beta8: さらに +3dp 右へ（本人の「ジャケ写と曲名を右に移動」）。
                startExtraDp = (if (pill) {
                    ((variant.heightDp - artDp) / 2f - pad + 2f).coerceAtLeast(0f)
                } else {
                    0f
                }) + M3_ROW_SHIFT_DP,
                titleSp = title,
                // v3.1-beta9: 狭い 1×2 は曲名の下に 9.5sp で小さく添える（縦 66dp に収める）。
                // 1×3 / 1×4 の、曲名の横に並べるアーティスト名は beta7 と同じ大きさ。
                artistSp = if (narrowRow) 9.5f else artistSize(title, oneRow = true, large = true),
                // v3.1-beta9: 1×2 でもアーティスト名を出せるようにした（曲名の下に
                // 小さく）。1×3 / 1×4 は曲名の横（artistInline）。
                showArtist = withArtist,
                titleLines = titleLines,
                artistInline = !narrowRow
            )
        }

        // v3.1-beta9: 2×2 は本人が選んだ案3（downloads/ideas/standard_2x2_idea_3.png）。
        //   左上: 大きなジャケ写 / 右: 縦一列の ⏮ ▶ ⏭ / 下: 全幅の曲名（+ アーティスト名）
        //   中身のブロックは縦中央なので、アーティスト名の有無で下だけ余らない。
        if (square) {
            // 曲名は 2行まで使う（1行だと長い曲名が切れる）。
            val squareLines = if (lyrics) 1 else maxOf(lines, 2)
            val pad = M3_SQUARE_PADDING_DP
            val inner = variant.heightDp - pad * 2f
            // v3.1-beta9: 実機の CJK フォントは行高が文字サイズの約 1.45 倍。
            // 1.28 で見積もると曲名2行＋アーティスト名でセルからはみ出し、
            // 下のアーティスト名が切れていた（プレビューで確認）。
            // v3.1-beta10: アーティスト名は曲名の横に並べるので、縦の1行分が不要に
            // なった（曲名の行の右に置く）。
            val titleLineH = 1.45f
            val preferredTitle = 16.5f
            val artistSp = artistSize(preferredTitle, large = true)
            // v3.1: アーティスト名は曲名の下に1行ぶん入るので、その高さも先に引く
            // （横並びだった beta10〜beta11 では不要だった）。
            val artistBlock = if (showArtist) artistSp * titleLineH + 1f else 0f
            // v3.2: 歌詞（現在＋次）のぶんも先に引く。2行を 10.5sp で見る。
            // v3.2-bate9: 現在行が2行に折り返すことがあるので、3行ぶん（40dp）を
            // 先に空ける。30dp のままだと、2行の歌詞＋次の行が枠の角丸に
            // かぶって見えていた。
            val lyricBlock = if (lyrics) 40f else 0f
            val byHeight = inner - M3_SQUARE_TITLE_GAP_DP - artistBlock - lyricBlock -
                preferredTitle * squareLines * titleLineH
            val artDp = minOf(
                m3SquareArtDp(variant.widthDp, variant.heightDp, container),
                byHeight
            ).coerceAtLeast(48f)
            val titleBlock = (inner - artDp - M3_SQUARE_TITLE_GAP_DP - artistBlock -
                lyricBlock)
                .coerceAtLeast(squareLines * 10.5f * titleLineH)
            val title = minOf(preferredTitle, titleBlock / (squareLines * titleLineH))
                .coerceAtLeast(10.5f)
            // ボタン（右の縦一列）はジャケ写の高さいっぱいに広げ、▶ を縦中央に。
            // v3.1-beta10: ▶ を 36 → 44dp に拡大し、⏮ ⏭ と余白はその分を詰めて
            // 縦3つがちょうどジャケ写の高さいっぱいに収まるようにする。
            // v3.1-beta11: ▶ 44 → 52dp（本人の「52〜54dp」）。幅 160dp のセルで
            // ジャケ写の底辺からはみ出さないように、⏮ ⏭ を 20dp に詰めて
            // 「20 + 2 + 52 + 2 + 20 = 96」＝ジャケ写の一辺ちょうどにする。
            val play = minOf(
                M3_SQUARE_PLAY_DP,
                artDp - 2f * 18f - M3_SQUARE_PLAY_MARGIN_DP * 2f
            ).coerceAtLeast(30f)
            val skip = minOf(
                M3_SQUARE_SKIP_DP,
                (artDp - play - M3_SQUARE_PLAY_MARGIN_DP * 2f) / 2f
            ).coerceAtLeast(18f)
            return Metrics(
                artDp = artDp,
                controlsDp = artDp,
                playDp = play,
                skipDp = skip,
                controlsWidthDp = maxOf(M3_SQUARE_CONTROLS_W_DP, play),
                paddingDp = pad,
                endPaddingDp = pad + m3SquareCornerInsetDp(container),
                // v3.1: 左だけさらに 3dp 足して、ジャケ写と曲名を少し右へ寄せる。
                startExtraDp = m3SquareCornerInsetDp(container) + M3_SQUARE_START_SHIFT_DP,
                titleSp = title,
                artistSp = artistSp,
                showArtist = showArtist,
                titleLines = squareLines,
                // v3.1: アーティスト名は曲名の下（縦並び）なので、横並びの幅計算はしない。
                artistInline = false
            )
        }

        // 2×3 / 2×4（横並び）は XML のまま。ジャケ写だけ大きくする。
        val artDp = m3ArtDp(variant.widthDp, true, container)
        val controls = controlsHeightDp(twoRows, false, lines, true, showArtist, artDp) ?: 46f
        val play = playSizeDp(twoRows, false, lines, true, showArtist, artDp)
        val title = titleSize(
            variant.titleSp, twoRows, if (lyrics) 1 else lines, showArtist,
            contentDp = artDp, artDp = artDp
        )
        return Metrics(
            artDp = artDp,
            controlsDp = controls,
            playDp = play,
            paddingDp = 0f,
            endPaddingDp = 0f,
            startExtraDp = 0f,
            titleSp = title,
            artistSp = artistSize(title, oneRow = false, large = true),
            showArtist = showArtist,
            titleLines = if (lyrics) 1 else lines
        )
    }

    private fun px(context: Context, dp: Float): Int =
        (dp * context.resources.displayMetrics.density).toInt()

    /**
     * v3.1-beta9: 曲名の横に並べるアーティスト名の最大幅（dp）。
     *
     * アーティスト名は wrap_content なので、長い名前だと曲名を押しつぶす。
     * テキスト列の 45% を上限にして、曲名（weight=1）の領域を必ず残す。
     * アーティスト名が長い場合は、この幅で ellipsize される。
     */
    internal fun inlineArtistMaxDp(
        widthDp: Float,
        twoRows: Boolean,
        m3: Boolean,
        artDp: Float,
        paddingDp: Float,
        startExtraDp: Float = 0f,
        endPaddingDp: Float = 0f
    ): Float {
        val text = inlineTextWidthDp(widthDp, twoRows, m3, artDp, paddingDp, startExtraDp, endPaddingDp)
        return (text * 0.45f).coerceIn(30f, 120f)
    }

    /**
     * v3.1: 曲名とアーティスト名を横に並べるときの「文字に使える幅」（dp）。
     *
     * アーティスト名の頭打ち（45%）と、曲名の setMaxWidth の両方がこの値から
     * 決まる。左の追加余白（カプセルの丸・1×X の右寄せ）も引いておかないと、
     * 実行時に曲名がジャケ写やボタンに重なる。
     */
    internal fun inlineTextWidthDp(
        widthDp: Float,
        twoRows: Boolean,
        m3: Boolean,
        artDp: Float,
        paddingDp: Float,
        startExtraDp: Float = 0f,
        endPaddingDp: Float = 0f
    ): Float {
        val endPad = if (endPaddingDp > 0f) endPaddingDp else paddingDp
        return when {
            // M3 1×3 / 1×4（ジャケ写の右、余白、ジャケ写との間 8dp）
            m3 && !twoRows -> widthDp - paddingDp - startExtraDp - artDp - 8f - endPad
            // v3.1-beta10: M3 2×2（曲名の行の全幅、左右 6dp ずつ）
            m3 && widthDp < 200f -> widthDp - paddingDp * 2f - 4f
            // One UI 1×3 / 1×4（左右余白と、ジャケ写の右の 12dp）
            !m3 && !twoRows -> widthDp - 25f - 62f - 12f
            // One UI 2×2（縦並び・左右 12dp）
            !m3 && widthDp < 200f -> widthDp - 24f
            // One UI 2×3 / 2×4（横並び）
            else -> widthDp - 26f - m3ArtDp(widthDp, true, M3Style.CONTAINER_CARD) - 14f
        }
    }

    /**
     * v3.1: 曲名（wrap_content）の setMaxWidth に渡す上限（dp）。
     *
     * 曲名が短ければ wrap_content のままアーティスト名のすぐ隣に詰まり、
     * 長ければこの幅で頭打ちになって ellipsize=end で省略される。
     * アーティスト名が消えているときは文字列いっぱいまで使う。
     *
     * @param artistWidthDp 実際に出すアーティスト名の幅（dp）。頭打ちの上限では
     *   なく「測った幅」を渡すので、短いアーティスト名のときに曲名との間に
     *   無駄な空白が残らない。
     */
    internal fun inlineTitleMaxDp(
        widthDp: Float,
        twoRows: Boolean,
        m3: Boolean,
        artDp: Float,
        paddingDp: Float,
        startExtraDp: Float,
        endPaddingDp: Float,
        artistWidthDp: Float,
        showArtist: Boolean
    ): Float {
        val text = inlineTextWidthDp(
            widthDp, twoRows, m3, artDp, paddingDp, startExtraDp, endPaddingDp
        )
        if (text <= 0f) return 0f
        val limit = if (showArtist) text - artistWidthDp - INLINE_TEXT_GAP_DP else text
        // 極端に狭いときも、曲名を 0dp にしない（読める最小だけ残す）。
        return limit.coerceIn(minOf(text, 24f), text)
    }

    /**
     * v3.1: アーティスト名の実測幅（dp）。TextView と同じ typeface・sp で測る。
     * 曲名に残す幅を決めるのに使う（短い名前で曲名が早く切れるのを防ぐ）。
     */
    internal fun artistWidthDp(context: Context, artist: String, sp: Float): Float {
        if (artist.isBlank()) return 0f
        val dm = context.resources.displayMetrics
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = sp * dm.scaledDensity
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }
        return paint.measureText(artist) / dm.density
    }

    /**
     * 行数に合わせて、余白・ジャケ写・操作列・再生ボタンの寸法を実行時に調整する。
     * 寸法の変更（setViewLayoutHeight）は API 31 以降。余白（setViewPadding）は
     * どの API でも効く。
     */
    private fun applyRuntimeLayout(
        context: Context,
        views: RemoteViews,
        m3: Boolean,
        twoRows: Boolean,
        metrics: Metrics
    ) {
        // v3.1-beta7: 2×2 でも左右の余白を実行時に決める（枠の角丸に合わせて
        // カプセルは +11dp、ラウンデッドは +2dp 内側へ）。
        if (m3 && (metrics.paddingDp > 0f)) {
            val pad = px(context, metrics.paddingDp)
            val end = if (metrics.endPaddingDp > 0f) metrics.endPaddingDp else metrics.paddingDp
            views.setViewPadding(
                R.id.widget_root,
                pad + px(context, metrics.startExtraDp),
                pad,
                px(context, end),
                pad
            )
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if (metrics.skipDp > 0f) {
            for (id in intArrayOf(R.id.widget_prev, R.id.widget_next)) {
                views.setViewLayoutHeight(id, metrics.skipDp, android.util.TypedValue.COMPLEX_UNIT_DIP)
                views.setViewLayoutWidth(id, metrics.skipDp, android.util.TypedValue.COMPLEX_UNIT_DIP)
            }
        }
        if (metrics.controlsDp > 0f) {
            views.setViewLayoutHeight(
                R.id.widget_controls, metrics.controlsDp, android.util.TypedValue.COMPLEX_UNIT_DIP
            )
        }
        // v3.1-beta10: 2×2 の縦一列は、再生ボタン 44dp に合わせて列の幅も広げる。
        if (metrics.controlsWidthDp > 0f) {
            views.setViewLayoutWidth(
                R.id.widget_controls, metrics.controlsWidthDp,
                android.util.TypedValue.COMPLEX_UNIT_DIP
            )
        }
        if (metrics.artDp > 0f) {
            views.setViewLayoutHeight(
                R.id.widget_art, metrics.artDp, android.util.TypedValue.COMPLEX_UNIT_DIP
            )
            views.setViewLayoutWidth(
                R.id.widget_art, metrics.artDp, android.util.TypedValue.COMPLEX_UNIT_DIP
            )
        }
        if (metrics.playDp > 0f) {
            views.setViewLayoutHeight(
                R.id.widget_play, metrics.playDp, android.util.TypedValue.COMPLEX_UNIT_DIP
            )
            views.setViewLayoutWidth(
                R.id.widget_play, metrics.playDp, android.util.TypedValue.COMPLEX_UNIT_DIP
            )
        }
    }

    /**
     * ジャケ写を何 px で作るか。小さいウィジェットに 320px の板を 6枚も
     * 載せないための上限。
     */
    internal fun artPixelSize(artDp: Float): Int {
        val px = ((artDp * 3f) / 64f).toInt() * 64 + 64
        return px.coerceIn(192, ART_SIZE_PX)
    }

    // Cached shaped album art, keyed by the source bitmap identity, shape and size.
    private var cachedSource: Bitmap? = null
    private var cachedShape: String = ""
    private var cachedPx: Int = 0
    private var cachedArt: Bitmap? = null

    /**
     * v3.1-beta1: ホームに1つでもウィジェットが置かれているか（1秒更新を回すかの判断）。
     * 毎秒 IPC しないよう、結果を5秒だけ覚えておく。
     */
    private var placedCheckedAt = 0L
    private var placedResult = false

    fun hasPlacedWidgets(context: Context): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        // v3.3.1: 「置かれている」と分かった結果だけを5秒キャッシュする。
        // 以前は「置かれていない」も5秒キャッシュしていたため、取得が一瞬
        // 失敗するとティッカーが止まり、曲の途中では再開するきっかけが無かった。
        if (placedResult && now - placedCheckedAt < 5_000L) return true
        val app = context.applicationContext
        val manager = AppWidgetManager.getInstance(app) ?: return placedResult
        var queryFailed = false
        val m3 = try {
            manager.getAppWidgetIds(ComponentName(app, MaterialMusicWidgetProvider::class.java))
        } catch (e: Exception) {
            queryFailed = true
            IntArray(0)
        }
        val oneUi = try {
            manager.getAppWidgetIds(ComponentName(app, MusicWidgetProvider::class.java))
        } catch (e: Exception) {
            queryFailed = true
            IntArray(0)
        }
        if (queryFailed && placedResult) {
            // 一時的な取得失敗で「置かれていない」に上書きしない。
            placedCheckedAt = now
            return true
        }
        placedResult = m3.isNotEmpty() || oneUi.isNotEmpty()
        placedCheckedAt = now
        return placedResult
    }

    // ------------------------------------------- v3.2-bate12: ジャケ写待ち --//

    private val artGateLock = Any()
    private var artGateToken = 0
    private var artGateKey: String? = null
    private var artGateTries = 0
    private val artGateHandler by lazy { Handler(Looper.getMainLooper()) }

    /** いまジャケ写を待っているか（テスト・診断用）。 */
    internal fun isWaitingForArt(): Boolean = synchronized(artGateLock) { artGateKey != null }

    /** いまの再試行回数（テスト用）。 */
    internal fun artRetryCount(): Int = synchronized(artGateLock) { artGateTries }

    private fun artGatePendingKey(): String? = synchronized(artGateLock) { artGateKey }

    /**
     * v3.2-bate12: 180ms 後に再試行を予約する。上限に達していたら false。
     *
     * 世代番号でキャンセル管理するので、連続で曲が変わっても古い再試行が
     * 新しい曲を上書きしない。
     */
    private fun scheduleArtRetry(context: Context, key: String): Boolean {
        val app = context.applicationContext
        val token: Int
        synchronized(artGateLock) {
            if (artGateKey != key) {
                artGateKey = key
                artGateTries = 0
            }
            if (artGateTries >= ArtGate.MAX_RETRIES) {
                artGateTries = 0
                artGateKey = null
                return false
            }
            artGateTries++
            artGateToken++
            token = artGateToken
        }
        artGateHandler.postDelayed({
            val alive = synchronized(artGateLock) { token == artGateToken }
            if (alive) updateAllAsync(app)
        }, ArtGate.RETRY_MS)
        return true
    }

    /** ジャケ写が届いた・あきらめた。待ち状態を解除する。 */
    private fun clearArtRetry() {
        synchronized(artGateLock) {
            artGateToken++
            artGateKey = null
            artGateTries = 0
        }
    }

    /** テスト用: ジャケ写待ちを解除する。 */
    internal fun clearArtWaitForTest() = clearArtRetry()

    /**
     * v3.2-bate3: [updateAll] を単一ワーカーへ逃がす。ホームのボタン操作・曲送りの
     * ハンドラから呼ぶと、(6サイズ×2デザインの組み立て)でメインスレッドが詰まらない。
     */
    fun updateAllAsync(context: Context) {
        val app = context.applicationContext
        if (!updateQueued.compareAndSet(false, true)) {
            // 実行中: 完了後にもう1回だけ走らせる。
            updateAgain.set(true)
            return
        }
        try {
            updateExecutor.execute {
                try {
                    do {
                        updateAgain.set(false)
                        try {
                            updateAll(app)
                        } catch (ignored: Throwable) {
                            // 次の更新で追いつく（アプリを落とさない）。
                            DiagnosticLog.add("widget", "updateAll failed: ${ignored.javaClass.simpleName}")
                        }
                    } while (updateAgain.get())
                } finally {
                    updateQueued.set(false)
                    // 解放した直後に積まれた依頼を取りこぼさない。
                    if (updateAgain.compareAndSet(true, false)) updateAllAsync(app)
                }
            }
        } catch (t: Throwable) {
            updateQueued.set(false)
            Log.i(TAG, "updateAllAsync could not be queued: ${t.javaClass.simpleName}")
        }
    }

    /**
     * v3.3.4 (1-2): AppWidgetProvider の入口（onUpdate / onEnabled /
     * onAppWidgetOptionsChanged）を、goAsync の PendingResult を伴って
     * 単一ワーカーへ逃がす。
     *
     * - 描画・IPC・PNG デコードをメインスレッドで行わない（ANR 対策）
     * - 例外は握りつぶさずクラス名をログに残し、プロセスを落とさない
     * - [BroadcastReceiver.PendingResult.finish] は finally で必ず呼ぶ
     */
    internal fun runProviderAsync(
        pending: BroadcastReceiver.PendingResult?,
        work: () -> Unit
    ) {
        try {
            updateExecutor.execute {
                try {
                    work()
                } catch (t: Throwable) {
                    Log.i(TAG, "provider work failed: ${t.javaClass.simpleName}")
                } finally {
                    try {
                        pending?.finish()
                    } catch (ignored: Throwable) {
                        // すでに終わっていても落とさない。
                    }
                }
            }
        } catch (t: Throwable) {
            Log.i(TAG, "provider work could not be queued: ${t.javaClass.simpleName}")
            try {
                pending?.finish()
            } catch (ignored: Throwable) {
                // すでに終わっていても落とさない。
            }
        }
    }

    /** Pushes the current state to every placed widget of BOTH designs. */
    fun updateAll(context: Context) {
        val app = context.applicationContext
        // v3.1.3 移植: 更新の有無を、前回から8時間以上経っていれば裏で見に行く。
        // ここは待たない（保存済みの結果で先に描く）。PRIVATE の間は 404 を
        // 静かに「更新なし」として扱う。
        try {
            UpdateState.maybeCheckAsync(app)
        } catch (t: Throwable) {
            // 確認の失敗でウィジェットの更新を止めない。
        }
        // v3.2-bate11: 送信は1本ずつ。1秒ティッカー（歌詞・バー）と曲送りの
        // 全体更新が重なると、古い状態を組み立てた RemoteViews が後から届いて
        // 新しい表示を上書きすることがあった（歌詞がたまに戻る・固まる）。
        // 組み立てと送信をまとめて直列化する。
        synchronized(pushLock) {
            val observation = WidgetTransition.observe()
            logDiagOnce("updateAll|changed=${observation.changed}", "updateAll changed=${observation.changed}")
            // v3.2-bate5: 設定は「フェード切り替え」の ON/OFF だけ。ON のとき、曲が
            // 実際に変わった更新で前の絵から新しい絵へクロスフェードする。
            if (observation.changed) {
                if (WidgetPrefs.fadeEnabled(app)) {
                    // v3.2-bate12: **ジャケ写が届くまで描き直さない**。
                    //
                    // 曲送り直後、Apple Music は「新しい曲名・ジャケ写なし」を
                    // 先に送ってくる。そこで描くと、ジャケ写も文字もない「白い絵」
                    // をフェードの新しい絵としてキャプチャしてしまい、白飛びして
                    // 見えていた（実機動画 1000020896 の真因）。
                    // ジャケ写が来るまで前の絵を出したまま、180ms ずつ再試行する。
                    if (NowPlaying.albumArtFor(NowPlaying.title, NowPlaying.artist) == null &&
                        ArtGate.decide(fade = true, hasArt = false, attempt = artRetryCount()) ==
                        ArtGate.Action.WAIT
                    ) {
                        scheduleArtRetry(app, observation.key)
                        logDiagOnce(
                            "updateAll|waitArt|${observation.changed}|${artRetryCount()}",
                            "updateAll wait art attempt=${artRetryCount()} changed=${observation.changed}"
                        )
                        return
                    }
                    clearArtRetry()
                    WidgetTransition.armFade()
                    updateAllQuiet(app)
                    LyricsRepository.maybeFetch(app)
                    return
                }
            } else if (artGatePendingKey() != null) {
                // v3.2-bate12: ジャケ写待ちの再試行。来ていたらフェード付きで描く。
                if (NowPlaying.albumArtFor(NowPlaying.title, NowPlaying.artist) != null) {
                    clearArtRetry()
                    WidgetTransition.armFade()
                    updateAllQuiet(app)
                    LyricsRepository.maybeFetch(app)
                    return
                }
                if (ArtGate.decide(
                        fade = true, hasArt = false, attempt = artRetryCount()
                    ) == ArtGate.Action.WAIT
                ) {
                    scheduleArtRetry(app, artGatePendingKey() ?: observation.key)
                    return
                }
                // タイムアウト: 最後の1枚（ジャケ写なし）で描く。
                clearArtRetry()
                WidgetTransition.armFade()
                updateAllQuiet(app)
                LyricsRepository.maybeFetch(app)
                return
            }
            // v3.2-bate9: 曲が変わっていない更新（再生/一時停止・シークバー・設定）が
            // フェードの最中に来ても、**その場で全体を作り直さない**。
            //
            // v3.2-bate12: 合成フレームの列を壊さないよう、フェード中は送らずに
            // 待ち、終わってから1回だけ最新の状態で送り直す。
            if (WidgetTransition.isFadeActive() || WidgetTransition.hasActiveSequence()) {
                WidgetTransition.refreshAfterFade(app)
                logDiagOnce("updateAll|fadeActive", "updateAll skipped: fadeActive")
                return
            }
            updateAllQuiet(app)
        }
        // v3.2: 歌詞が ON なら、この曲の歌詞を取りに行く（取得後にもう一度塗り直す）。
        LyricsRepository.maybeFetch(app)
    }

    /** 曲の変化を見ずに、いまの状態を送る（フェードの前後などから使う）。 */
    internal fun updateAllQuiet(context: Context) {
        val app = context.applicationContext
        val manager = AppWidgetManager.getInstance(app) ?: return
        val fade = WidgetTransition.consumeFade()
        updateProvider(
            app, manager, MusicWidgetProvider::class.java, Style.ONE_UI, null, fade,
            sendOffsetMs = 0L
        )
        // v3.2-bate14: One UI と M3 がまったく同じミリ秒に updateAppWidget を
        // 連発すると、ランチャー側が後発（M3）のフレームを間引いて、M3 だけ
        // フェードが弱く／一瞬で切り替わって見えていた（実機の指摘）。
        // 2つ目のプロバイダを少しだけ遅らせて、両方に全フレームを届ける。
        updateProvider(
            app, manager, MaterialMusicWidgetProvider::class.java, Style.M3, null, fade,
            sendOffsetMs = PROVIDER_SEND_OFFSET_MS
        )
        DiagnosticLog.add("widget", "updateAllQuiet sent (oneui + m3) fade=$fade")
    }

    /**
     * v3.2-bate14: 2つ目のプロバイダ（Material 3）を送るタイミングのずらし（ms）。
     *
     * 同じ瞬間に2つのウィジェットへ `updateAppWidget` を送ると、ホーム側の
     * キューで片方が落ちやすい。フレームの間隔（約95ms）より十分小さく、
     * かつ1フレームとして認識されない程度にずらす。
     */
    internal const val PROVIDER_SEND_OFFSET_MS = 18L

    /**
     * v3.2-bate12: フェードを仕掛けたときの「前の絵・新しい絵・実寸」を持ち帰る。
     *
     * bate11 の2段階送信（ViewFlipper）は廃止し、ここで持ち帰った2枚から
     * 中間の合成フレームを作って送る。
     */
    internal class FadeCapture {
        var previous: Bitmap? = null
        var fresh: Bitmap? = null
        var variant: Variant? = null

        /** キャプチャした実寸（dp）。フレームを送るサイズ（そのウィジェットの実寸）。 */
        var widthDp: Float = 0f
        var heightDp: Float = 0f

        /** 前の絵と新しい絵の両方が撮れていて、フェードできるか。 */
        fun hasFrames(): Boolean = previous != null && fresh != null && variant != null
    }

    /**
     * v3.2-bate12: フェードの中間フレーム1枚ぶんの RemoteViews。
     *
     * 本番のレイアウトではなく、**全画面ビットマップ1枚だけ** の専用レイアウト
     * （`widget_fade_frame.xml`）を使う。サイズ別 map で送る場合も、その
     * ウィジェットの実寸1エントリだけなので軽い（6サイズ×2デザインを毎フレーム
     * 組み立てない）。タップは効かないが、フレームは 0.1 秒単位で差し替わる。
     */
    internal fun fadeFrameViews(
        context: Context,
        bitmap: Bitmap,
        widthDp: Float,
        heightDp: Float
    ): RemoteViews {
        val single = fadeFrameSingle(context, bitmap)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && widthDp > 0f && heightDp > 0f) {
            val map = HashMap<SizeF, RemoteViews>()
            map[SizeF(widthDp, heightDp)] = single
            return RemoteViews(map)
        }
        return single
    }

    /** フレーム1枚（単一レイアウト）。テストと旧OSの経路。 */
    internal fun fadeFrameSingle(context: Context, bitmap: Bitmap): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_fade_frame)
        views.setImageViewBitmap(R.id.widget_fade_image, bitmap)
        return views
    }

    /**
     * v3.2-bate12: 合成フレームの列を送り、最後に実物の全体更新を送る。
     *
     * - フレームは 25 / 50 / 75%（decelerate）の3枚。間隔は
     *   [WidgetTransition.frameIntervalMs]（0.7 秒なら 175ms、0.4 秒なら 130ms）。
     * - フレームの合間には **何も送らない**（1秒ティッカーのバー・歌詞も止める）。
     * - 曲が連続で変わったら世代が変わり、古い列のフレームも最後の実物更新も
     *   捨てる（新しい列だけが走る）。
     * - フレームが1枚も描かれないランチャーでも、最後の実物更新で必ず正しい
     *   表示に戻る。
     */
    private fun sendCrossFade(
        context: Context,
        manager: AppWidgetManager,
        appWidgetId: Int,
        style: Style,
        capture: FadeCapture,
        finalViews: RemoteViews,
        /**
         * v3.2-bate14: このプロバイダの発送を遅らせる時間（ms）。
         * One UI と M3 が同じミリ秒に送ると、ランチャーが M3 のフレームを
         * 間引くため、2つ目（M3）だけ少し後ろへずらす。
         */
        sendOffsetMs: Long = 0L
    ) {
        val previous = capture.previous ?: return
        val fresh = capture.fresh ?: return
        val duration = WidgetPrefs.fadeDurationMs(context)
        val fade = WidgetTransition.crossFadeFrames(previous, fresh, duration)
        val key = WidgetTransition.sequenceKey(style.name, appWidgetId)
        val token = WidgetTransition.beginFrameSequence(key, duration)
        val widthDp = capture.widthDp
        val heightDp = capture.heightDp
        fade.bitmaps.forEachIndexed { index, frame ->
            val delay = sendOffsetMs + fade.intervalMs * (index + 1)
            frameHandler.postDelayed({
                if (!WidgetTransition.frameAlive(key, token)) return@postDelayed
                try {
                    manager.updateAppWidget(
                        appWidgetId,
                        fadeFrameViews(context, frame, widthDp, heightDp)
                    )
                } catch (ignored: Throwable) {
                    // 送れないランチャーでも、最後の実物更新で戻る。
                }
            }, delay)
        }
        val total = sendOffsetMs + fade.intervalMs * (fade.bitmaps.size + 1)
        frameHandler.postDelayed({
            if (!WidgetTransition.frameAlive(key, token)) return@postDelayed
            try {
                manager.updateAppWidget(appWidgetId, finalViews)
            } catch (ignored: Throwable) {
                // 次の更新で追いつく。
            }
            WidgetTransition.finishFrameSequence(key, token)
        }, total)
    }

    // v3.2-bate12: フレーム送信のタイマー（Looper の無いテストでも初期化できるよう遅延生成）。
    private val frameHandler by lazy { Handler(Looper.getMainLooper()) }


    /**
     * v3.2-bate2: 標準フェードの後始末。枠（widget_flipper_host）を隠すだけの
     * 部分更新を送る。ウィジェット全体を描き直さないので、フェード後に
     * チラつかない（以前の 0.38 秒後の全体再描画が原因だった）。
     */
    internal fun hideFadeOverlay(context: Context) {
        val app = context.applicationContext
        // v3.2-bate3: サイズ別 map の組み直し（12個）は重いので、メインスレッド
        // （フェード後の Handler）からではなく更新ワーカーで行う。
        updateExecutor.execute {
            try {
                synchronized(pushLock) {
                    val manager = AppWidgetManager.getInstance(app) ?: return@execute
                    hideFadeOverlayProvider(app, manager, MusicWidgetProvider::class.java, Style.ONE_UI)
                    hideFadeOverlayProvider(app, manager, MaterialMusicWidgetProvider::class.java, Style.M3)
                }
            } catch (ignored: Throwable) {
                // 次の全体更新で消える。
            }
        }
    }

    /**
     * v3.2-bate3: フェード後の枠消し。
     *
     * bate2 は単一レイアウトの RemoteViews を `partiallyUpdateAppWidget` して
     * いた。One UI は responsive（サイズ別 map）で配置されているため、単一
     * レイアウトの部分更新が適用されず、`widget_flipper_host` が GONE にならずに
     * 崩れた画像が残り続けることがあった（実機スクショの重大バグ）。
     *
     * いまは本番と同じ形（API 31+ はサイズ別 map、旧OSは単一）を組み直して
     * `updateAppWidget` で送る。各エントリで flipper は GONE、中身も今の曲で
     * 描き直されているので、見た目は変わらない（＝チラつかない）。
     */
    private fun hideFadeOverlayProvider(
        context: Context,
        manager: AppWidgetManager,
        provider: Class<*>,
        style: Style
    ) {
        val ids = try {
            manager.getAppWidgetIds(ComponentName(context, provider))
        } catch (e: Exception) {
            return
        }
        // v3.1.4 移植: 強制アップデート中にフェードの後始末が来ても、
        // 通常の絵で上書きしない（案内カードのまま）。
        val forced = try {
            UpdateState.forced(context)
        } catch (t: Throwable) {
            null
        }
        for (id in ids) {
            try {
                if (forced != null) {
                    val options: Bundle = try {
                        manager.getAppWidgetOptions(id)
                    } catch (e: Exception) {
                        Bundle()
                    }
                    manager.updateAppWidget(id, lockedRemoteViews(context, options, forced, style))
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    // v3.2-bate9: 後始末も **そのウィジェットの実寸** で組み直す。
                    // ここだけ実寸を渡さずに作ると、フェード中に送った絵と
                    // 余白・ジャケ写の寸法が微妙に違い、枠が消えた瞬間に
                    // 背景とボタンが1pxズレて見えていた。
                    val options: Bundle = try {
                        manager.getAppWidgetOptions(id)
                    } catch (e: Exception) {
                        Bundle()
                    }
                    manager.updateAppWidget(
                        id,
                        responsive(
                            context, style, null, false,
                            cellWidthDp = cellWidthDp(options, context),
                            cellHeightDp = cellHeightDp(options, context),
                            cellVariant = variantFor(options, variants(style), context),
                            // 後始末でキャプチャを増やさない。
                            captureFrames = false
                        )
                    )
                } else {
                    val options: Bundle = try {
                        manager.getAppWidgetOptions(id)
                    } catch (e: Exception) {
                        Bundle()
                    }
                    val views = legacy(context, options, style, null, false)
                    manager.partiallyUpdateAppWidget(id, views)
                }
            } catch (e: Exception) {
                // ランチャーによっては失敗する。次の全体更新で消える。
            }
        }
    }

    private fun updateProvider(
        context: Context,
        manager: AppWidgetManager,
        provider: Class<*>,
        style: Style,
        artOverride: Bitmap? = null,
        fade: Boolean = false,
        /** v3.2-bate14: このプロバイダの発送を遅らせる時間（ms）。 */
        sendOffsetMs: Long = 0L
    ) {
        val ids = try {
            manager.getAppWidgetIds(ComponentName(context, provider))
        } catch (e: Exception) {
            DiagnosticLog.add("widget", "full style=${style.name.lowercase()} ids read failed: ${e.javaClass.simpleName}")
            return
        }
        val diagSizes = ArrayList<String>(ids.size)
        // v3.3.2 (F-01): 強制アップデート中は、通常の絵（曲名・ジャケ写・ボタン）で
        // 案内カードを上書きしない。以前は provider の単発更新とフェードの後始末だけが
        // ロックを見ており、曲送り・再生状態の変化で走る全体更新（この関数）が
        // 通常の絵を送り返していた（ロックと通常表示が交互に出る・再生中は毎秒
        // バー更新でほぼ常にロックが外れる）。
        val forced = try {
            UpdateState.forced(context)
        } catch (t: Throwable) {
            null
        }
        // v3.2-bate9: ウィジェットごとに、その場所の実寸で組み立てる。
        // 以前は1つのウィジェットの options（＝サイズ）で全ウィジェット分の
        // フェード枠を作っていたため、別サイズで置いた2つ目以降は、違う寸法で
        // 撮った絵を fitXY で引き伸ばして「背景がズレて縮む」ように見えていた。
        for (id in ids) {
            // v3.3.4 (監査 P1): この (プロバイダ, appWidgetId) の送信世代。待機中に
            // 同じウィジェットへ新しい更新が走ったら、古い遅延送信は送らない
            // （古い絵が後着して新しい表示を上書きしない）。別 ID の更新では
            // この世代は変わらない。
            val sendGeneration = nextSendGeneration(provider, id)
            val options: Bundle = try {
                manager.getAppWidgetOptions(id)
            } catch (e: Exception) {
                Bundle()
            }
            diagSizes.add(
                "${options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)}x" +
                    "${options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)}"
            )
            if (forced != null) {
                // ロック中はサイズ別の案内カードを送るだけ（フェードも組み立てない）。
                try {
                    manager.updateAppWidget(id, lockedRemoteViews(context, options, forced, style))
                } catch (e: Exception) {
                    // ランチャーによっては失敗する。次の更新で追いつく。
                }
                continue
            }
            // v3.2-bate11: フェードのステップ2（約80ms 後に setDisplayedChild(1) を送る）が
            // 作れるよう、実際に使った絵とサイズを持ち帰る。
            // ウィジェットごとに作り直す（前のウィジェットの絵を別のサイズへ
            // 送ってしまわないように）。
            val capture = FadeCapture()
            val views = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                responsive(
                    context, style, artOverride, fade,
                    fadeVariant(context, style, options, fade),
                    cellWidthDp = cellWidthDp(options, context),
                    cellHeightDp = cellHeightDp(options, context),
                    cellVariant = variantFor(options, variants(style), context),
                    fadeCapture = capture
                )
            } else {
                legacy(context, options, style, artOverride, fade, capture)
            }
            // v3.2-bate12: フェードは「合成フレームを送ってから実物を送る」方式。
            // キャプチャした実寸でフレームを送るので、そのウィジェットだけの
            // 1エントリで軽い。前の絵が無い（初回）ときはそのまま送る。
            if (fade && capture.hasFrames()) {
                sendCrossFade(context, manager, id, style, capture, views, sendOffsetMs)
            } else if (sendOffsetMs > 0L) {
                // v3.2-bate14: ずらす指定があるときは、少し遅らせて送る。
                // v3.3.4 (18ms): 待機中に新しい更新が走っていたら、この古い送信は捨てる。
                frameHandler.postDelayed({
                    val current = providerSendGenerations[ProviderSendKey(provider, id)]?.get()
                    if (current != null && current != sendGeneration) {
                        Log.i(TAG, "stale delayed send skipped: ${provider.simpleName}")
                        return@postDelayed
                    }
                    try {
                        manager.updateAppWidget(id, views)
                    } catch (e: Exception) {
                        // ランチャーによっては失敗する。次の更新で追いつく。
                    }
                }, sendOffsetMs)
            } else {
                try {
                    manager.updateAppWidget(id, views)
                } catch (e: Exception) {
                    // ランチャーによっては失敗する。次の更新で追いつく。
                }
            }
        }
        if (ids.isEmpty()) {
            logDiagOnce(
                "full|${provider.simpleName}|noWidgets",
                "full style=${style.name.lowercase()} provider=${provider.simpleName} no widgets"
            )
        } else {
            // v3.3.6: 更新種別（全体更新）・ウィジェット数・各サイズ（dp）・フェード/ロック有無。
            DiagnosticLog.add(
                "widget",
                "full style=${style.name.lowercase()} provider=${provider.simpleName} " +
                    "widgets=${ids.size} sizes=${diagSizes.joinToString(",")} fade=$fade locked=${forced != null}"
            )
        }
        // v3.3.4 (1-3): 全体を描き直したので、バー送信の記録は一度捨てる
        // （次のバー更新が最新の状態を確実に1回送る）。
        synchronized(progressSentLock) { progressSentStates.clear() }
    }

    fun update(context: Context, manager: AppWidgetManager, appWidgetId: Int, style: Style) {
        val options: Bundle = try {
            manager.getAppWidgetOptions(appWidgetId)
        } catch (e: Exception) {
            Bundle()
        }
        update(context, manager, appWidgetId, options, style)
    }

    /** Uses the options handed to onAppWidgetOptionsChanged, which are fresher
     *  than getAppWidgetOptions() on some launchers. */
    fun update(
        context: Context,
        manager: AppWidgetManager,
        appWidgetId: Int,
        options: Bundle,
        style: Style
    ) {
        // v3.3.4 (1-2): 組み立てと送信を pushLock で直列化し、描画・送信の例外で
        // プロセスを落とさない（クラス名と経路をログに残し、次の更新で回復する）。
        synchronized(pushLock) {
            try {
                // v3.3.4 (監査 P1): 単発の update() も (プロバイダ, appWidgetId) の
                // 送信世代を進める。直前の updateProvider が 18ms 後に送ろうと
                // 待機している古い views は、ここで世代が変わるので破棄される
                // （別 ID の遅延送信は巻き込まない）。
                nextSendGeneration(providerClassFor(style), appWidgetId)
                // v3.1.4 移植: 強制アップデートの対象なら、通常の絵の代わりに案内カード。
                val forced = try {
                    UpdateState.forced(context)
                } catch (t: Throwable) {
                    null
                }
                if (forced != null) {
                    manager.updateAppWidget(
                        appWidgetId, lockedRemoteViews(context, options, forced, style)
                    )
                    DiagnosticLog.add(
                        "widget",
                        "single style=${style.name.lowercase()} id=$appWidgetId size=" +
                            "${options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)}x" +
                            "${options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)} locked=true"
                    )
                    return
                }
                val views = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    // v3.3.4: 配置されたウィジェットの実寸とサイズ種別を渡す（以前は
                    // 設計値のまま組み立てていて、リサイズ直後の寸法補正が効かなかった）。
                    responsive(
                        context, style, null, false,
                        cellWidthDp = cellWidthDp(options, context),
                        cellHeightDp = cellHeightDp(options, context),
                        cellVariant = variantFor(options, variants(style), context)
                    )
                } else {
                    legacy(context, options, style, null, false)
                }
                manager.updateAppWidget(appWidgetId, views)
                DiagnosticLog.add(
                    "widget",
                    "single style=${style.name.lowercase()} id=$appWidgetId size=" +
                        "${options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)}x" +
                        "${options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)} locked=false"
                )
            } catch (t: Throwable) {
                Log.i(TAG, "update failed (options): ${t.javaClass.simpleName}")
                DiagnosticLog.add("widget", "single update failed: ${t.javaClass.simpleName}")
            }
        }
    }

    /**
     * v3.1.4 移植: 強制アップデート中の案内カード。
     *
     * 1行（高さ 120dp 未満）は横並びのカプセル、2行以上は縦積みのカード。
     * Android 12 以上はサイズ別の地図で返し、ハンドルで大きさを変えても崩れない。
     * タップするとリリースページ（ブラウザ）が開く。
     */
    internal fun lockedRemoteViews(
        context: Context,
        options: Bundle,
        info: UpdateInfo,
        style: Style = Style.ONE_UI
    ): RemoteViews {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val map = HashMap<SizeF, RemoteViews>()
            for (variant in variants(style)) {
                map[SizeF(variant.widthDp, variant.heightDp)] =
                    lockedSingle(context, variant.heightDp < 120f, info)
            }
            return RemoteViews(map)
        }
        val height = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
        return lockedSingle(context, height <= 0 || height < 120, info)
    }

    /** 案内カード1枚（[wide] で 1行用の横並びを選ぶ）。 */
    internal fun lockedSingle(context: Context, wide: Boolean, info: UpdateInfo): RemoteViews {
        val views = RemoteViews(
            context.packageName,
            if (wide) R.layout.widget_locked_wide else R.layout.widget_locked
        )
        views.setTextViewText(R.id.widget_lock_title, context.getString(R.string.lock_title))
        views.setTextViewText(R.id.widget_lock_action, context.getString(R.string.lock_action))
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(info.htmlUrl))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        activityIntent(context, intent, RC_LOCK)?.let {
            views.setOnClickPendingIntent(R.id.widget_lock_root, it)
        }
        return views
    }

    /**
     * v3.2: 標準フェードの前後の絵を作るのは、そのウィジェットが実際に
     * 置かれているサイズ1つだけ（6サイズ×2枚を作ると重いため）。
     * サイズが分からないランチャーでは null（フェードせず普通に切り替える）。
     */
    private fun fadeVariant(context: Context, style: Style, options: Bundle, fade: Boolean): Variant? {
        if (!fade) return null
        val (width, height) = cellSizeDp(options, orientationOf(context))
        if (width <= 0f || height <= 0f) return null
        return variantFor(options, variants(style), context)
    }

    /** Every size pre-built, so One UI can reflow while the user drags the handle. */
    internal fun responsive(
        context: Context,
        style: Style,
        artOverride: Bitmap?,
        fade: Boolean,
        fadeVariant: Variant? = null,
        /** v3.2-bate3: 実際に置かれているセルの寸法（dp）。タップ位置の補正に使う。 */
        cellWidthDp: Float = 0f,
        cellHeightDp: Float = 0f,
        cellVariant: Variant? = null,
        /**
         * v3.2-bate4: false ならフェード用の現在絵を保存しない（歌詞の更新など、
         * フェードに関係ない全体更新でキャプチャを増やさない）。
         */
        captureFrames: Boolean = true,
        /** v3.2-bate11: フェードを仕掛けたときの絵とサイズ（ステップ2用）。 */
        fadeCapture: FadeCapture? = null
    ): RemoteViews {
        val list = variants(style)
        val map = HashMap<SizeF, RemoteViews>(list.size)
        val fadeMode = WidgetPrefs.fadeEnabled(context)
        for (variant in list) {
            // 実際に置かれているサイズのエントリだけ、セルの実寸を渡す。
            val cell = if (cellVariant != null && cellWidthDp > 0f && cellHeightDp > 0f &&
                sameSize(variant, cellVariant)
            ) {
                cellWidthDp to cellHeightDp
            } else {
                null
            }
            val views = boundViews(context, style, variant, artOverride, cell)
            // v3.2: 置かれているサイズだけ、前後の絵をキャプチャしてフェードする。
            // v3.2-bate2: `variant === fadeVariant` は毎回作り直した別インスタンス同士
            // なので決して一致せず、フェードが一度も出ていなかった。寸法で比べる。
            // v3.2-bate4: **実際のセル寸法でキャプチャする**（設計サイズで撮って
            // fitXY で引き伸ばすと、文字・ジャケ写・ボタンが肥大化して見えた）。
            // 通常の更新でも今の絵を保存しておくので、1回目の曲送りから
            // 前の絵があり、サイズのずれないフェードになる。
            val placed = (cellVariant != null && sameSize(variant, cellVariant)) ||
                (fadeVariant != null && sameSize(variant, fadeVariant))
            if (captureFrames && fadeMode && placed) {
                val capW = if (cellWidthDp > 0f) cellWidthDp else variant.widthDp
                val capH = if (cellHeightDp > 0f) cellHeightDp else variant.heightDp
                val key = frameKey(style, capW, capH)
                val fresh = WidgetTransition.capture(context, views, capW, capH)
                if (fresh != null) {
                    // フェードの枠を出すのは、ランチャーから実際のサイズが
                    // 分かっているときだけ（分からないのに 1×4 の設計で
                    // 枠を出すと、別サイズのセルで引き伸ばされて見える）。
                    //
                    // v3.2-bate10: bate9 の「設計サイズと15%以上違うセルは
                    // フェードしない」ガードは撤廃した。One UI Home が報告する
                    // セルの寸法は設計値と10〜20%ずれることが多く、実機では
                    // ほぼ毎回フェードがスキップされて「効かない」状態だった。
                    // 絵はどちらも **実際のセル寸法** で撮っているので、
                    // 設計値との差で止める必要はない。
                    if (fade && fadeVariant != null) {
                        val previous = WidgetTransition.frame(key)
                        if (previous != null) {
                            // v3.2-bate12: 前の絵と新しい絵をキャプチャして持ち帰る。
                            // 実際の送信（中間フレーム、実物）は updateProvider が行う。
                            fadeCapture?.let {
                                it.previous = previous
                                it.fresh = fresh
                                it.variant = variant
                                it.widthDp = capW
                                it.heightDp = capH
                            }
                        }
                    }
                    WidgetTransition.storeFrame(key, fresh)
                }
            }
            map[SizeF(variant.widthDp, variant.heightDp)] = views
        }
        // v3.3.4 (1-5): 1回の responsive() で同梱する Bitmap の概算量をデバッグログに出す
        // （削減前後の比較用。リリースビルドでは出力しない）。
        if (BuildConfig.DEBUG) {
            try {
                var total = 0L
                for (entry in map.values) total += estimateRemoteViewsBytes(entry)
                Log.d(TAG, "responsive bitmaps ($style): ${total / 1024L} KB")
            } catch (t: Throwable) {
                // 概算が出せなくても描画には影響しない。
            }
        }
        // The map must not be touched after the RemoteViews is created.
        return RemoteViews(map)
    }

    /**
     * v3.2-bate4: 標準フェードの「前の絵」を保存するキー。
     *
     * 設計サイズではなく **実際に置かれているセルの寸法** をキーに入れる。
     * 同じスタイルでも置き場所によってセルの大きさが違うため、設計サイズだけで
     * 共有すると別サイズの絵を引き伸ばして表示してしまう。
     */
    internal fun frameKey(style: Style, widthDp: Float, heightDp: Float): String =
        "${style.name}|${widthDp}x${heightDp}"

    /**
     * v3.2-bate4: 歌詞の行が変わったときの更新（API 31+ は本番と同じサイズ別 map）。
     *
     * `partiallyUpdateAppWidget` に単一レイアウトを渡すと、One UI の responsive
     * ウィジェットでは弾かれて歌詞が固まる。本番と同じ形で組み直し、歌詞用の
     * レイアウト・縮小寸法（`lyrics = true` の metrics）で送る。
     */
    internal fun lyricUpdateViews(
        context: Context,
        style: Style,
        options: Bundle
    ): RemoteViews = responsive(
        context, style, null, false, null,
        cellWidthDp = cellWidthDp(options, context), cellHeightDp = cellHeightDp(options, context),
        cellVariant = variantFor(options, variants(style), context), captureFrames = false
    )

    /** v3.2-bate2: 寸法だけで「同じサイズの設計」かを比べる（Variant は identity）。 */
    private fun sameSize(a: Variant, b: Variant): Boolean =
        a.widthDp == b.widthDp && a.heightDp == b.heightDp

    /** API < 31: one RemoteViews, re-picked whenever the launcher reports a new size. */
    private fun legacy(
        context: Context,
        options: Bundle,
        style: Style,
        artOverride: Bitmap?,
        fade: Boolean,
        fadeCapture: FadeCapture? = null
    ): RemoteViews {
        val variant = variantFor(options, variants(style), context)
        val cw = cellWidthDp(options, context)
        val ch = cellHeightDp(options, context)
        val views = boundViews(
            context, style, variant, artOverride,
            if (cw > 0f && ch > 0f) cw to ch else null
        )
        // v3.2-bate6: Android 11 以下も、常駐 ViewFlipper なら同じ仕組みで
        // フェードできる（以前は API 31 以上だけだった）。
        if (WidgetPrefs.fadeEnabled(context)) {
            val capW = if (cw > 0f) cw else variant.widthDp
            val capH = if (ch > 0f) ch else variant.heightDp
            val key = frameKey(style, capW, capH)
            val fresh = WidgetTransition.capture(context, views, capW, capH)
            if (fresh != null) {
                if (fade) {
                    val previous = WidgetTransition.frame(key)
                    if (previous != null) {
                        fadeCapture?.let {
                            it.previous = previous
                            it.fresh = fresh
                            it.variant = variant
                            it.widthDp = capW
                            it.heightDp = capH
                        }
                    }
                }
                WidgetTransition.storeFrame(key, fresh)
            }
        }
        return views
    }

    /** ランチャーが報告した実際のセル幅（dp）。分からなければ 0。 */
    private fun orientationOf(context: Context?): Int =
        context?.resources?.configuration?.orientation ?: Configuration.ORIENTATION_UNDEFINED

    /** ランチャーが報告した実際のセル幅（dp）。分からなければ 0。 */
    private fun cellWidthDp(options: Bundle, context: Context? = null): Float =
        cellSizeDp(options, orientationOf(context)).first

    /** ランチャーが報告した実際のセル高さ（dp）。分からなければ 0。 */
    private fun cellHeightDp(options: Bundle, context: Context? = null): Float =
        cellSizeDp(options, orientationOf(context)).second

    /**
     * v3.3.4 (1-4): `getAppWidgetOptions` の4値（MIN/MAX × 幅/高さ）から、
     * **同じ向きの組** で実寸（dp）を選ぶ。
     *
     * MIN/MAX は縦向き・横向きの両方での寸法なので、幅も高さも max を採ると
     * 「横向きの幅＋縦向きの高さ」という実在しないセルになりうる（フェードの絵の
     * 歪み・全面ジャケットの縦横比崩れ・キャンバスのタップ位置ズレの原因）。
     *
     *  - 縦向き: 幅 = MIN_WIDTH、高さ = MAX_HEIGHT
     *  - 横向き: 幅 = MAX_WIDTH、高さ = MIN_HEIGHT
     *  - MIN=MAX（多くのランチャー）・向き不明・片方の値が 0 のとき: 従来値へ戻す
     *
     * 向きは `context` ではなく引数 [orientation] で受け取る（表駆動テスト用）。
     */
    internal fun cellSizeDp(options: Bundle, orientation: Int): Pair<Float, Float> {
        val minW = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)
        val maxW = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 0)
        val minH = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
        val maxH = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0)
        // 従来値（幅・高さとも MIN/MAX の大きいほう）。MIN=MAX のときはこれと一致する。
        val legacyW = maxOf(minW, maxW).toFloat()
        val legacyH = maxOf(minH, maxH).toFloat()
        if (minW == maxW && minH == maxH) return legacyW to legacyH
        val w: Int
        val h: Int
        when (orientation) {
            Configuration.ORIENTATION_PORTRAIT -> {
                w = if (minW > 0) minW else maxW
                h = if (maxH > 0) maxH else minH
            }
            Configuration.ORIENTATION_LANDSCAPE -> {
                w = if (maxW > 0) maxW else minW
                h = if (minH > 0) minH else maxH
            }
            else -> return legacyW to legacyH
        }
        return w.toFloat() to h.toFloat()
    }

    /**
     * v3.3.4 (1-4): セル実寸から表示するサイズを選ぶ。判定入力も [cellSizeDp] と
     * 同じ組に揃えた（以前は MIN_WIDTH / MIN_HEIGHT だけを見ていて、寸法の組と
     * 食い違っていた）。閾値（幅 215/300、高さ 120）は現行の実機調整値のまま。
     */
    internal fun variantFor(options: Bundle, list: List<Variant>, context: Context? = null): Variant =
        variantFor(options, list, orientationOf(context))

    internal fun variantFor(options: Bundle, list: List<Variant>, orientation: Int): Variant {
        val (width, height) = cellSizeDp(options, orientation)
        if (width <= 0f || height <= 0f) return list[2]

        val tall = height >= 120f
        val column = when {
            width < 215f -> 0
            width < 300f -> 1
            else -> 2
        }
        return list[if (tall) 3 + column else column]
    }

    private fun bind(
        context: Context,
        views: RemoteViews,
        variant: Variant,
        style: Style,
        /** v3.2: ジャケ写の差し替え（プレビュー・テスト用）。 */
        artOverride: Bitmap? = null,
        /** v3.2-bate3: 実際のセル寸法（dp）。キャンバスのタップ位置補正に使う。 */
        cell: Pair<Float, Float>? = null
    ) {
        val m3 = style == Style.M3
        // v3.3.4 (Grok 指摘): グレース期間切れや新しい曲名の上に前の曲のジャケ写が
        // 残らないよう、その曲の絵だけを返す [NowPlaying.albumArtFor] を使う。
        // プレビュー・テストの差し替え（artOverride）はそのまま優先する。
        val art = artOverride ?: NowPlaying.albumArtFor(NowPlaying.title, NowPlaying.artist)
        // v3.2: 文字色（自動 / 白 / 黒）と歌詞。
        val forcedInk = WidgetPrefs.forcedInk(context)
        val twoRowsForLyrics = variant.heightDp >= 120f
        // v3.2-bate14: M3 の歌詞は **現在の行（最大2行）だけ**。One UI 2×2 と
        // 同じ見え方にそろえるため、前の行も次の行も使わない。
        // v3.2: One UI の 2×3 / 2×4 も M3 と同じく **現在の行だけ** にする
        // （v3.2-bate15 までは前・現在・次の3行を出していた）。
        // [Lrc.window] の shown=1 は「前も次も返さない」の意味。
        val lyricRows = if (m3) 2 else 1
        val lyric = if (twoRowsForLyrics && WidgetPrefs.showLyrics(context)) {
            LyricsRepository.currentWindow(context, lyricRows)
        } else {
            null
        }
        val colorMode = WidgetPrefs.m3Color(context)
        val artShape = if (m3) WidgetPrefs.m3ArtShape(context) else M3Style.ART_CIRCLE
        val palette = if (m3) M3Style.palette(context, colorMode, art) else null
        val container = WidgetPrefs.m3Container(context)
        val twoRows = variant.heightDp >= 120f
        val design = if (m3) {
            M3Design.resolve(WidgetPrefs.m3Design(context), variant.widthDp, twoRows)
        } else {
            M3Design.CLASSIC
        }
        // v3.3-beta1: 外部設定のデザインプリセット（JSON）。選んでいるときだけ、
        // 背景と装飾を1枚のビットマップにする（文字・ボタンは既存の View のまま）。
        // v3.3-beta3: 外部プリセットは、背景1枚を差し替えられるデザイン
        // （標準・ジャケットぼかし・2色背景）のときだけ使う。円形・レコード・
        // 全面ジャケットでは選んでいても適用しない（UI にも明記）。
        val remotePreset = if (m3 && RemoteConfigApplier.widgetPresetSupported(design)) {
            RemoteConfigApplier.widgetPreset(context, WidgetPrefs.remoteWidgetPreset(context))
        } else {
            null
        }
        val title = NowPlaying.title.ifBlank { context.getString(R.string.widget_idle_title) }
        val artistText = NowPlaying.artist
        val lines = WidgetPrefs.titleLines(context)
        val requestedArtist = WidgetPrefs.showArtist(context) && artistText.isNotBlank()
        // v3.3-beta3: 外部プリセットが components.lyrics = false なら、歌詞の
        // ぶんの高さも空けない（曲名が上にずれない）。定期更新でも同じ判定を通る。
        val lyricVisible = lyric != null && (remotePreset == null || remotePreset.components.lyrics)
        val metrics = metrics(variant, m3, lines, container, requestedArtist, lyrics = lyricVisible)
        val showArtist = metrics.showArtist
        // v3.1-beta5: ぼかし V1 / 2色グラデ / 円形（1×X）は、標準と同じ XML
        // レイアウトで背景だけ差し替える。
        val m3Bg = if (m3) {
            M3Design.forcedBackground(design, !twoRows) ?: WidgetPrefs.m3BgSource(context)
        } else {
            M3Background.DYNAMIC
        }
        // 面の色・文字色を決めるための入力（キャンバスを描かない標準でも使う）。
        val surfaceInputs = if (m3) canvasInputs(context, variant, design, palette!!,
            title, artistText, showArtist, lines, m3Bg, art = art) else null
        val m3Ink = forcedInk
            ?: (surfaceInputs?.let { M3Canvas.inkColor(it) } ?: palette?.onSurface ?: INK_WHITE)

        // v3.3-beta1: 「全面ジャケット」は写真1枚だけの専用レイアウト。
        if (m3 && M3Design.isFullCover(design)) {
            bindFullCover(context, views, variant, art, cell, artShape, palette!!)
            return
        }
        // v3.1-beta1: ビットマップ描画のスタイルは、共通レイアウトに1枚の
        // キャンバスを貼って終わり（クリックは透明な当たり判定）。
        if (m3 && M3Design.isCanvas(design, !twoRows)) {
            bindCanvas(context, views, variant, design, palette!!, metrics, title, artistText,
                showArtist, lines, forcedInk, lyric, cell, art = art)
            return
        }
        // v2.1-beta5: M3 の面はウィジェットそのものなので、One UI の「背景の濃さ」
        // （初期値 0%）に巻き込まれない。つねに不透明で塗る。
        val alpha = if (m3) 255 else WidgetPrefs.bgImageAlpha(context)
        // v3.1-beta4: 濃さ 100% 超の「もっと濃く」。透明度は 100% で振り切れるので、
        // それを超えた分は面の色を沈めるのに使う（300% まで）。
        val densityPercent = if (m3) 100 else WidgetPrefs.alphaPercent(context)
        val saturation = WidgetPrefs.saturationFactor(WidgetPrefs.bgSaturationPercent(context))

        // v1.5 ガラス: One UI のベース色・フチ線・文字色。透明のときは面が
        // 無いのでガラスも描かず、白文字＋影のままにする。
        val oneUiShape = if (m3) OneUiShape.STANDARD else WidgetPrefs.oneUiShape(context)
        val glass = if (m3) null else GlassStyle.surface(context, art)
        val glassOn = glass?.glass == true && alpha > 0        // v2.1-beta3.0.4: フラット（ガラス無し）でも面の色は塗るので、文字色は
        // 面の明るさで決める（白フラット＝濃い文字、黒フラット＝白文字）。
        val surfaceOn = glass != null && alpha > 0
        // v3.2: 設定で「白 / 黒」を選んだら、自動判定より優先する。
        val oneUiInk = forcedInk ?: if (surfaceOn) glass!!.onBase else INK_WHITE

        // ================================================================
        // v3.2-bate11: One UI の 2×2 だけ「純正寄り」デザイン（全面ジャケ写）。
        // 他のサイズ（1×2〜1×4 / 2×3 / 2×4）と Material 3 は従来のまま。
        //
        // 幕（下のグラデーション）の色は、v3.2.1 から「デザイン > 下部グラデーション」
        // で選ぶ（自動 / 白 / 黒 / ジャケット / カスタム）。未設定のときだけ、以前の
        // 見た目に合わせて文字色の設定とガラスのトーンから選ぶ。
        //  - 自動  : v3.3.6 から反転（明るいジャケ写→黒い幕＋白文字、暗いジャケ写→白い幕＋濃い文字）
        //  - 白    : 白い幕＋濃い文字
        //  - 黒    : 黒い幕＋白文字
        // 文字色は、文字色設定（白 / 黒）が無ければ幕の輝度で白 / 黒を決める（[TintInk]）。
        // ================================================================
        val stock = !m3 && twoRows && variant.widthDp < 200f
        // v3.2.1: 幕の色・濃さ・文字色は [stockVeil] 1か所で決める（プレビューも同じ）。
        val veil = stockVeil(context, art)
        val stockDarkScrim = veil.dark
        val stockInk = veil.ink
        val stockTint = veil.tint
        val stockAlpha = veil.alpha

        // v2.0 ジャケ写ぼかし: 背景の層そのものが写真になる（One UI だけ）。
        // M3 はカラーの仕組みが別なので、この選択でも M3 の面を描いたまま。
        val albumMode = !m3 && WidgetPrefs.bgMode(context) == WidgetPrefs.BG_ALBUM
        val albumBlurred = albumMode && alpha > 0
        // v3.1-beta4: ジャケ写ぼかしの上は、写真が明るいときだけ濃い文字にする
        // （明るくしたぶん、白文字が沈むジャケ写が出てきたため）。
        var albumInk = forcedInk ?: INK_WHITE

        // 塗り・ガラスのビットマップは、レイアウトの外側余白を引いた「実寸」で描く。
        val surface = surfaceSize(variant.widthDp, variant.heightDp, variant.capsule, m3)

        // 背景の層。濃さ（alpha）は透明 / 半透明 / 背景ありを1つの値で表す。
        //
        // v2.1-beta3.0.4: グラデーションを廃止した。2枚目の層（widget_bg_gradient）
        // は、いまは「ジャケ写ぼかし」の写真を敷くときだけ使う。写真をここに
        // 置くのは、ベース層に一度色フィルターが乗ると外せない（RemoteViews の
        // 制約）ため。M3 はどの選択でも自分の面（container + surface 色）を塗る。
        if (stock) {
            // 全面ジャケ写が主役なので、背景は「ジャケ写が無いときの下地」だけ。
            // ジャケ写ぼかしのレイヤーとガラス層は使わない（フチ線は1枚絵の中に描く）。
            //
            // v3.2-bate12: ジャケ写があるときは下地を **完全に透明** にする。
            // 2×3 → 2×2 に縮めた直後、角丸の外側に白いカードが透けて四隅が
            // 白く見えていた（実機動画 1000020902）。角の外側は壁紙が見えるべき。
            views.setViewVisibility(R.id.widget_bg_gradient, View.GONE)
            views.setViewVisibility(R.id.widget_bg_glass, View.GONE)
            views.setImageViewResource(
                R.id.widget_bg_image,
                WidgetPrefs.bgDrawable(variant.capsule)
            )
            views.setInt(
                R.id.widget_bg_image,
                "setColorFilter",
                WidgetPrefs.densityColor(
                    glass?.base ?: context.getColor(R.color.widget_bg_base),
                    densityPercent
                )
            )
            views.setInt(R.id.widget_bg_image, "setImageAlpha", if (art != null) 0 else 255)
        } else if (albumMode) {
            // 写真は2枚目の層に敷く。ベース層は色フィルターが残るので使わない。
            if (art != null) {
                // v3.2: ぼかし具合（0〜100%、既定65%）を設定から。
                val blurred = WidgetBackground.albumBlur(
                    surface.first,
                    surface.second,
                    if (twoRows) TWO_ROW_RADIUS_DP else null,
                    art,
                    scrim = 0x0C000000 or (WidgetPrefs.densityScrim(densityPercent) shl 24),
                    saturation = saturation,
                    sourcePx = WidgetPrefs.blurSourcePx(WidgetPrefs.blurPercent(context)),
                    radius = WidgetPrefs.blurRadius(WidgetPrefs.blurPercent(context)),
                    shape = oneUiShape
                )
                if (forcedInk == null && WidgetBackground.averageLuminance(blurred) > 0.42f) {
                    albumInk = 0xFF1E1C22.toInt()
                }
                views.setViewVisibility(R.id.widget_bg_gradient, View.VISIBLE)
                views.setImageViewBitmap(R.id.widget_bg_gradient, blurred)
                views.setInt(R.id.widget_bg_gradient, "setImageAlpha", alpha)
                views.setInt(R.id.widget_bg_image, "setImageAlpha", 0)
            } else {
                // ジャケットが無いときは、いちばん近い見た目（黒ガラス）に落とす。
                views.setViewVisibility(R.id.widget_bg_gradient, View.GONE)
                views.setImageViewResource(
                    R.id.widget_bg_image,
                    WidgetPrefs.bgDrawable(variant.capsule)
                )
                views.setInt(R.id.widget_bg_image, "setColorFilter", GlassStyle.FALLBACK_BASE)
                views.setInt(R.id.widget_bg_image, "setImageAlpha", alpha)
            }
        } else {
            views.setViewVisibility(R.id.widget_bg_gradient, View.GONE)
            if (m3 && remotePreset != null) {
                // v3.3-beta1: 外部デザインの背景（許可された描画命令だけ）。
                views.setImageViewBitmap(
                    R.id.widget_bg_image,
                    RemoteWidgetEngine.render(
                        preset = remotePreset,
                        widthDp = surface.first,
                        heightDp = surface.second,
                        art = art,
                        artShape = artShape,
                        containerShape = M3Style.containerShape(container),
                        configVersion = RemoteConfigApplier.config(context)?.configVersion ?: 0
                    )
                )
                views.setInt(R.id.widget_bg_image, "setImageAlpha", 255)
            } else if (m3) {
                if (m3Bg != M3Background.DYNAMIC && surfaceInputs != null) {
                    // v3.1-beta1: ぼかし / 2色 / 手動カラーは面をビットマップで描く。
                    // v3.2-bate3: 内容が同じなら作り直さない（入力ハッシュでキャッシュ）。
                    // 解像度も 2倍固定をやめ、長辺 520px に収める。
                    views.setImageViewBitmap(
                        R.id.widget_bg_image,
                        M3Canvas.surfaceBitmapCached(
                            context, surfaceInputs,
                            M3Canvas.surfaceScale(variant.widthDp, variant.heightDp)
                        )
                    )
                    views.setInt(R.id.widget_bg_image, "setImageAlpha", 255)
                } else if (M3Style.isLegacyContainer(container)) {
                    // A white shape tinted with the surface colour: one drawable per
                    // container shape instead of one per shape and colour.
                    views.setImageViewResource(
                        R.id.widget_bg_image,
                        M3Style.containerDrawable(container, twoRows)
                    )
                    views.setInt(R.id.widget_bg_image, "setColorFilter", palette!!.surface)
                } else {
                    // v3.3-beta1: 35 種類の「形」の枠。白い形をビットマップで描き、
                    // drawable と同じく色フィルターで面の色を乗せる。
                    views.setImageViewBitmap(
                        R.id.widget_bg_image,
                        WidgetBackground.containerSurface(
                            surface.first, surface.second, M3Style.containerShape(container)
                        )
                    )
                    views.setInt(R.id.widget_bg_image, "setColorFilter", palette!!.surface)
                }
            } else {
                if (oneUiShape == OneUiShape.STANDARD) {
                    views.setImageViewResource(
                        R.id.widget_bg_image,
                        WidgetPrefs.bgDrawable(variant.capsule)
                    )
                } else {
                    // v3.2-bate6: リーフ・しずく・まるは、角ごとに半径が違う白い面を
                    // ビットマップで描き、drawable と同じように色を乗せる。
                    val baseRadius = if (variant.capsule) null else TWO_ROW_RADIUS_DP
                    views.setImageViewBitmap(
                        R.id.widget_bg_image,
                        WidgetBackground.oneUiSurface(
                            surface.first, surface.second, baseRadius, oneUiShape
                        )
                    )
                }
                // v1.5: 黒 / 白 / ジャケ写 のベース色を、白い形に乗せる。
                // v3.1-beta4: 濃さ 100% 超は色を沈めて濃くする。
                views.setInt(
                    R.id.widget_bg_image,
                    "setColorFilter",
                    WidgetPrefs.densityColor(
                        glass?.base ?: context.getColor(R.color.widget_bg_base),
                        densityPercent
                    )
                )
            }
            views.setInt(R.id.widget_bg_image, "setImageAlpha", alpha)
        }

        // ガラス層（フチ線＋ツヤ）。ベースとは別の層なので、スライダーで
        // ベースを薄くしても縁は残り、ガラスらしく見える。
        // 質感「フラット」では描かない（塗りだけ）。
        // v3.2-bate11: 純正寄り 2×2 は1枚絵の中にフチを描くので使わない。
        if (!m3 && !stock) {
            if (albumBlurred || glassOn) {
                views.setViewVisibility(R.id.widget_bg_glass, View.VISIBLE)
                views.setImageViewBitmap(
                    R.id.widget_bg_glass,
                    WidgetBackground.glass(
                        surface.first,
                        surface.second,
                        if (twoRows) TWO_ROW_RADIUS_DP else null,
                        if (albumMode) true else glass!!.darkSurface,
                        // v3.2-bate8: フチ線は「ガラス」を選んでいるときだけ。
                        // これまではジャケ写ぼかしの上に常にフチを描いていたため、
                        // ガラス（フチON）→ フラットに切り替えてもフチが残って
                        // 見えていた（正式版で報告のバグ）。
                        oneUiRimEnabled(context),
                        // v2.1: ジャケ写ぼかしの上ではミルクを薄くして、写真の色を濁らせない。
                        milk = if (albumMode) 0x0FFFFFFF else null,
                        shape = oneUiShape
                    )
                )
                views.setInt(R.id.widget_bg_glass, "setImageAlpha", 255)
            } else {
                views.setViewVisibility(R.id.widget_bg_glass, View.GONE)
            }
        }

        val titleSp = metrics.titleSp
        val artistSp = metrics.artistSp
        applyRuntimeLayout(context, views, m3, twoRows, metrics)
        // v3.1-beta7: 2×2 の曲名・アーティスト名だけは、枠の角丸の内側へもう少し輌せる
        // （ジャケ写は自分の角が丸いので、そのままで収まる）。
        // v3.3-beta3: 曲名だけを中央寄せにしていたため、形を星・三角などに
        // 変えると「曲名は中央・歌詞は左」と揃わなかった（2026-12-13 の実機
        // スクショ 1000021528）。行ごとの揃えは [applyM3TextAlignment] にまとめ、
        // 形を戻したときも左寄せ・余白 0 に戻す。
        if (m3) applyM3TextAlignment(context, views, variant, twoRows)
        // v3.1-beta9: アーティスト名を曲名の横に並べるレイアウトでは、長い名前で
        // 曲名を押しつぶさないよう、テキスト列の 45% を上限にする。
        if (metrics.artistInline) {
            val artistMaxDp = inlineArtistMaxDp(
                variant.widthDp, twoRows, m3, metrics.artDp, metrics.paddingDp,
                metrics.startExtraDp, metrics.endPaddingDp
            )
            // v3.1: 実際に出すアーティスト名の幅を測って頭打ちにする（+1.5dp は
            // 端数の丸めで1文字欠けないための余裕）。長い名前は 45% の上限まで。
            val artistDp = if (showArtist) {
                minOf(
                    artistMaxDp,
                    artistWidthDp(context, artistText, metrics.artistSp) + 1.5f
                ).coerceAtLeast(8f)
            } else {
                artistMaxDp
            }
            val maxPx = px(context, artistDp)
            views.setInt(R.id.widget_artist, "setMaxWidth", maxPx)
            if (!m3) views.setInt(R.id.widget_artist_halo, "setMaxWidth", maxPx)
            // v3.1: 曲名（wrap_content）も、短ければ詰まり・長ければ省略されるよう
            // 実行時に幅を頭打ちにする（XML の weight=1 をやめたため）。
            val titleMaxPx = px(
                context,
                inlineTitleMaxDp(
                    variant.widthDp, twoRows, m3, metrics.artDp, metrics.paddingDp,
                    metrics.startExtraDp, metrics.endPaddingDp,
                    if (showArtist) artistDp else 0f, showArtist
                )
            )
            views.setInt(R.id.widget_title, "setMaxWidth", titleMaxPx)
            if (!m3) views.setInt(R.id.widget_title_halo, "setMaxWidth", titleMaxPx)
        }
        if (m3) {
            views.setTextViewText(R.id.widget_title, title)
            views.setTextColor(R.id.widget_title, m3Ink)
            views.setInt(R.id.widget_title, "setMaxLines", metrics.titleLines)
            views.setTextViewTextSize(
                R.id.widget_title,
                android.util.TypedValue.COMPLEX_UNIT_SP,
                titleSp
            )
            // v2.1: 曲名の下のアーティスト名（M3 は色だけ決める）。
            views.setTextViewText(R.id.widget_artist, artistText)
            views.setTextColor(R.id.widget_artist, artistInk(m3Ink))
            views.setTextViewTextSize(
                R.id.widget_artist,
                android.util.TypedValue.COMPLEX_UNIT_SP,
                artistSp
            )
            views.setViewVisibility(
                R.id.widget_artist,
                if (showArtist) View.VISIBLE else View.GONE
            )
            // v3.3-beta1: 外部デザインが「出さない」と言っている要素を隠す。
            if (remotePreset != null) {
                if (!remotePreset.components.title) {
                    views.setViewVisibility(R.id.widget_title, View.GONE)
                }
                if (!remotePreset.components.artist) {
                    views.setViewVisibility(R.id.widget_artist, View.GONE)
                }
            }
        } else {
            // v1.5.1: 白文字には読みやすさのための影を、白ガラスの濃い文字には
            // 影を付けない。同じ大きさの TextView を2枚重ねて片方だけ出す
            // （TextView.setShadowLayer は RemoteViews から呼べないため）。
            val ink = if (stock) stockInk else if (albumMode) albumInk else oneUiInk
            val halo = ink == INK_WHITE
            views.setTextViewText(R.id.widget_title, title)
            views.setTextColor(R.id.widget_title, ink)
            views.setTextViewText(R.id.widget_title_halo, title)
            views.setTextColor(R.id.widget_title_halo, ink)
            views.setInt(R.id.widget_title, "setMaxLines", metrics.titleLines)
            views.setInt(R.id.widget_title_halo, "setMaxLines", metrics.titleLines)
            views.setTextViewTextSize(
                R.id.widget_title,
                android.util.TypedValue.COMPLEX_UNIT_SP,
                titleSp
            )
            views.setTextViewTextSize(
                R.id.widget_title_halo,
                android.util.TypedValue.COMPLEX_UNIT_SP,
                titleSp
            )
            views.setViewVisibility(
                R.id.widget_title,
                if (halo) View.GONE else View.VISIBLE
            )
            views.setViewVisibility(
                R.id.widget_title_halo,
                if (halo) View.VISIBLE else View.GONE
            )
            // v2.1: アーティスト名も影あり／なしの2枚を切り替える。
            views.setTextViewText(R.id.widget_artist, artistText)
            views.setTextColor(R.id.widget_artist, artistInk(ink))
            views.setTextViewText(R.id.widget_artist_halo, artistText)
            views.setTextColor(R.id.widget_artist_halo, artistInk(ink))
            for (id in intArrayOf(R.id.widget_artist, R.id.widget_artist_halo)) {
                views.setTextViewTextSize(
                    id,
                    android.util.TypedValue.COMPLEX_UNIT_SP,
                    artistSp
                )
            }
            views.setViewVisibility(
                R.id.widget_artist,
                if (showArtist && !halo) View.VISIBLE else View.GONE
            )
            views.setViewVisibility(
                R.id.widget_artist_halo,
                if (showArtist && halo) View.VISIBLE else View.GONE
            )
        }

        // v3.2: 歌詞（2行以上のサイズだけ）。前の行・現在の行・次の行。
        if (twoRows) {
            bindLyrics(
                views,
                // v3.3-beta3: 外部プリセットの components.lyrics を反映する。
                if (lyricVisible) lyric else null,
                if (m3) m3Ink else if (stock) stockInk else (if (albumMode) albumInk else oneUiInk),
                variant,
                stock,
                // v3.2-bate14: M3 も One UI と同じ「次の歌詞は出さない」。
                hideNext = m3
            )
        }

        // v3.3-beta4: 外部デザインの背景（[RemoteWidgetEngine]）は、ジャケ写も
        // 同じ1枚に描く（`components.albumArt` が true のとき）。ここで
        // widget_art にも同じ絵を入れると、同じジャケ写が二重に・ズレて見えていた。
        // 選んでいる間は背景側に任せて widget_art を隠す（描画担当を1つに固定）。
        // v3.3.4 (1-5): GONE にする View には Bitmap を入れない（受け渡しの無駄）。
        // そのため、外部プリセットの判定を先に行う。
        val externalPreset = m3 && remotePreset != null
        if (externalPreset) {
            views.setViewVisibility(R.id.widget_art, View.GONE)
        } else if (art != null) {
            if (stock) {
                // v3.2-bate11: 全面ジャケ写＋下グラデーションを1枚のビットマップに。
                // 実際のセル寸法で描く（角丸は選んだシェイプ）。
                val capW = cell?.first ?: variant.widthDp
                val capH = cell?.second ?: variant.heightDp
                views.setViewVisibility(R.id.widget_art, View.VISIBLE)
                views.setImageViewBitmap(
                    R.id.widget_art,
                    WidgetBackground.stockHero(
                        widthDp = capW,
                        heightDp = capH,
                        radiusDp = TWO_ROW_RADIUS_DP,
                        shape = oneUiShape,
                        art = art,
                        saturation = saturation,
                        tint = stockTint,
                        tintAlpha = stockAlpha,
                        // v3.2.1: ぼかしを敷くかは、幕を決めたのと同じ判定（[veil]）を使う。
                        // 強さ 0% は幕もぼかしも描かない（ジャケ写そのまま）。
                        veilArt = veil.veilArt,
                        rim = oneUiRimEnabled(context)
                    )
                )
            } else {
                // v2.1-beta3.0.4: 小さいウィジェットには小さいジャケ写だけを渡す。
                // 6サイズ分の RemoteViews に 320px の板を6枚入れると 2MB を超え、
                // ランチャーへの受け渡しが重くなる（大きな実機ほど顕著）。
                val artDpForPixels = if (metrics.artDp > 0f) metrics.artDp
                else if (m3) m3ArtDp(variant.widthDp, twoRows, container) else 62f
                views.setImageViewBitmap(
                    R.id.widget_art,
                    shaped(art, artShape, artPixelSize(artDpForPixels))
                )
            }
        } else {
            if (stock) {
                // ジャケ写が無いときは全面の絵を隠し、下地の面をそのまま見せる。
                views.setViewVisibility(R.id.widget_art, View.GONE)
            } else {
                views.setViewVisibility(R.id.widget_art, View.VISIBLE)
                views.setImageViewResource(R.id.widget_art, M3Style.placeholder(artShape))
            }
        }

        val playing = NowPlaying.isPlaying
        val playIcon = if (playing) R.drawable.ic_m3_pause else R.drawable.ic_m3_play
        if (m3 && palette != null) {
            // Play/Pause FAB: shape + icon drawn into one bitmap, so カプセル /
            // スクエア / 角丸 / スカラップ and any accent colour (incl. ジャケ写) work.
            views.setImageViewBitmap(
                R.id.widget_play,
                M3Fab.bitmap(
                    context,
                    WidgetPrefs.m3ButtonShape(context),
                    palette.accent,
                    playIcon,
                    palette.onAccent
                )
            )
            views.setImageViewResource(R.id.widget_prev, R.drawable.ic_m3_previous)
            views.setImageViewResource(R.id.widget_next, R.drawable.ic_m3_next)
            views.setInt(R.id.widget_prev, "setColorFilter", m3Ink)
            views.setInt(R.id.widget_next, "setColorFilter", m3Ink)
        } else if (stock) {
            // v3.2-bate11: 純正寄り 2×2 は「白丸の中の ▶ / ⏸」と、その両側の白い
            // ⏮ ⏭。■円の色は幕の明るさに合わせる（暗い幕なら白丸＋黒い記号）。
            val circleFill = if (stockDarkScrim) 0xFFFFFFFF.toInt() else STOCK_INK_DARK
            val glyph = if (stockDarkScrim) STOCK_INK_DARK else 0xFFFFFFFF.toInt()
            views.setImageViewBitmap(
                R.id.widget_play,
                M3Fab.bitmap(context, M3Style.BUTTON_CIRCLE, circleFill, playIcon, glyph)
            )
            views.setImageViewResource(R.id.widget_prev, R.drawable.ic_previous)
            views.setImageViewResource(R.id.widget_next, R.drawable.ic_next)
            views.setInt(R.id.widget_prev, "setColorFilter", stockInk)
            views.setInt(R.id.widget_next, "setColorFilter", stockInk)
        } else {
            views.setImageViewResource(
                R.id.widget_play,
                if (playing) R.drawable.ic_pause else R.drawable.ic_play
            )
            views.setImageViewResource(R.id.widget_prev, R.drawable.ic_previous)
            views.setImageViewResource(R.id.widget_next, R.drawable.ic_next)
            // 白ガラスではアイコンを濃い色に。フラット / 黒 / ジャケ写は白。
            val iconInk = if (albumMode) albumInk else oneUiInk
            views.setInt(R.id.widget_play, "setColorFilter", iconInk)
            views.setInt(R.id.widget_prev, "setColorFilter", iconInk)
            views.setInt(R.id.widget_next, "setColorFilter", iconInk)
        }

        views.setOnClickPendingIntent(R.id.widget_prev, actionIntent(context, ACTION_PREVIOUS, RC_PREVIOUS))
        views.setOnClickPendingIntent(R.id.widget_play, actionIntent(context, ACTION_TOGGLE, RC_TOGGLE))
        views.setOnClickPendingIntent(R.id.widget_next, actionIntent(context, ACTION_NEXT, RC_NEXT))

        openIntent(context)?.let { open ->
            views.setOnClickPendingIntent(R.id.widget_art, open)
            views.setOnClickPendingIntent(R.id.widget_title, open)
            if (!m3) views.setOnClickPendingIntent(R.id.widget_title_halo, open)
            views.setOnClickPendingIntent(R.id.widget_root, open)
        }

        // v2.1-beta5: 曲の進み具合の極細バー（設定で ON/OFF）。
        bindProgress(
            context, views, m3, variant,
            palette = if (m3) palette else null,
            // v3.3.4 (Grok 指摘): ジャケ写ぼかしが明るいときは [albumInk] が濃い文字色に
            // なる。バーだけ白固定にすると明るいぼかしの上で見えなくなる。
            ink = if (m3) m3Ink else if (stock) stockInk
            else (if (albumMode) albumInk else oneUiInk)
        )

        if (m3 && remotePreset != null) {
            if (!remotePreset.components.progress) {
                views.setViewVisibility(R.id.widget_progress, View.GONE)
            }
            if (!remotePreset.components.playPause) {
                views.setViewVisibility(R.id.widget_play, View.GONE)
            }
        }

        // v3.3-beta2: 枠（コンテナ）が円・星などの等比の形でも、曲名は通常の位置
        // （左寄せ・通常のパディング）に固定する（v3.3 で形による中央寄せを廃止）。
        if (m3) applyM3TextAlignment(context, views, variant, twoRows)

        // v3.1.3 移植: 新しい版があるときだけ、右上に赤いドット（直径22dp）。
        // キャンバス系（円形・レコード）は M3Canvas が同じ位置に描く。
        bindUpdateDot(context, views, hasUpdateNow(context))
    }

    /**
     * v3.3-beta3: M3 の曲名・アーティスト名・歌詞の揃えと余白を、1か所で決める。
     *
     * v3.3: **形が何であろうと、曲名は通常の位置（左寄せ・通常のパディング）** に
     * 固定した（本人の指定）。beta3〜beta4 は、円・星などの等比の形のときだけ
     * 形の内側へ寄せて中央寄せにしていた（[WidgetShapes.contentInsetPx]）が、その
     * 特別扱いをやめた。形を長方形系へ戻したときに古い中央寄せ・余白が残らないよう、
     * 毎回、左寄せと通常のパディングを **明示して** 入れる。
     *
     * レイアウトに無い id は触らない（1×2 の狭いレイアウトには widget_title_row が
     * 無く、1行には歌詞欄が無い。RemoteViews は存在しない id で apply が失敗する）。
     */
    private fun applyM3TextAlignment(
        context: Context,
        views: RemoteViews,
        variant: Variant,
        twoRows: Boolean
    ) {
        val squareTwoRows = twoRows && variant.widthDp < 200f
        // 1行と 2×2 は曲名の行（widget_title_row）を持つ。狭い 1×2 は持たない。
        val hasTitleRow = squareTwoRows || (!twoRows && variant.widthDp >= 215f)
        val gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
        // 曲名・アーティスト名。
        views.setInt(R.id.widget_title, "setGravity", gravity)
        views.setInt(R.id.widget_artist, "setGravity", gravity)
        // 歌詞（2行以上のレイアウトだけにある）。前・現在・次を同じ揃えにする。
        if (twoRows) {
            views.setInt(R.id.widget_lyric_prev, "setGravity", gravity)
            views.setInt(R.id.widget_lyric_now, "setGravity", gravity)
            views.setInt(R.id.widget_lyric_next, "setGravity", gravity)
        }
        val base = px(context, if (squareTwoRows) M3_SQUARE_PADDING_DP else 0f)
        if (hasTitleRow) {
            views.setViewPadding(R.id.widget_title_row, base, 0, base, 0)
        }
        if (twoRows) {
            // 歌詞ブロックも、形による追加の余白は入れない（曲名と同じ左端）。
            // 前の形の中央寄せ・余白が残らないよう、0 を明示する。
            views.setViewPadding(R.id.widget_lyric_block, 0, 0, 0, 0)
        }
    }

    /** v3.3-beta1: このサイズで「全面ジャケット」のレイアウトを使うか。 */
    internal fun usesFullCoverLayout(context: Context, variant: Variant): Boolean {
        if (M3Design.resolve(WidgetPrefs.m3Design(context), variant.widthDp, variant.heightDp >= 120f) !=
            M3Design.FULL_COVER
        ) {
            return false
        }
        return true
    }

    /**
     * v3.3-beta3: 全面ジャケットの曲名の位置（left / center / right）を
     * Android の Gravity へ。本番（[bindFullCover]）とプレビューで同じ値を使う。
     */
    internal fun fullCoverTitleGravity(align: String): Int {
        val horizontal = when (align) {
            WidgetPrefs.FULL_COVER_TITLE_LEFT -> android.view.Gravity.START
            WidgetPrefs.FULL_COVER_TITLE_RIGHT -> android.view.Gravity.END
            else -> android.view.Gravity.CENTER_HORIZONTAL
        }
        return horizontal or android.view.Gravity.BOTTOM
    }

    /** v3.3-beta1: 全面ジャケットの曲名サイズ（sp）。セルの高さで決める。 */
    internal fun fullCoverTitleSp(heightDp: Float): Float = when {
        heightDp >= 200f -> 17f
        heightDp >= 120f -> 15f
        else -> 12f
    }

    /**
     * v3.3-beta6: 全面ジャケットのアーティスト名の大きさ（sp）。
     *
     * 曲名の下に出すので、曲名より 2〜3sp 小さくする（[fullCoverTitleSp] と
     * 同じ段で決める。2×2 は 12sp、1行は 10sp）。
     */
    internal fun fullCoverArtistSp(heightDp: Float): Float = when {
        heightDp >= 200f -> 14f
        heightDp >= 120f -> 12f
        else -> 10f
    }

    /**
     * v3.3-beta1: 「全面ジャケット」（試験的機能）の組み立て。
     *
     * セルいっぱいのジャケット写真1枚だけを置く。ボタン・シークバー・アーティスト名は
     * 置かない（本人の指定）。曲名は設定が ON のときだけ、下の薄い幕の上に重ねる。
     *
     * 写真は [WidgetBackground.fullCover] が「ジャケットの形」で切り抜いた1枚の
     * ビットマップにする（角の外側は透明）。タップはアプリを開く（既存の
     * PendingIntent だけで、JSON から任意の Intent は作れない）。
     */
    private fun bindFullCover(
        context: Context,
        views: RemoteViews,
        variant: Variant,
        art: Bitmap?,
        cell: Pair<Float, Float>?,
        artShape: String,
        palette: M3Style.Palette
    ) {
        val wDp = cell?.first ?: variant.widthDp
        val hDp = cell?.second ?: variant.heightDp
        val showTitle = WidgetPrefs.fullCoverTitle(context)
        // v3.3: 「枠で切り抜かない（ジャケット全体を表示）」が ON なら、形では
        // 切り抜かず、ジャケットを欠けずに収める（余白は透過）。
        val fitAll = WidgetPrefs.fullCoverFitAll(context)
        // v3.3-beta6: 「少し小さくする（角を尖らせる）」。四隅の透明な余白。
        val shrink = WidgetPrefs.fullCoverShrink(context)
        views.setImageViewBitmap(
            R.id.widget_art,
            WidgetBackground.fullCover(
                art = art,
                widthDp = wDp,
                heightDp = hDp,
                shape = artShape,
                scrim = showTitle,
                surface = palette.surface,
                fitAll = fitAll,
                shrink = shrink
            )
        )
        val title = NowPlaying.title.ifBlank { context.getString(R.string.widget_idle_title) }
        val artist = NowPlaying.artist
        // TalkBack: 写真1枚でも「何の曲か」が読めるようにする。
        views.setContentDescription(
            R.id.widget_art,
            if (artist.isBlank()) title else "$title - $artist"
        )
        if (showTitle) {
            views.setViewVisibility(R.id.widget_title, View.VISIBLE)
            views.setTextViewText(R.id.widget_title, title)
            views.setTextColor(R.id.widget_title, INK_WHITE)
            views.setTextViewTextSize(
                R.id.widget_title,
                android.util.TypedValue.COMPLEX_UNIT_SP,
                fullCoverTitleSp(hDp)
            )
            views.setInt(R.id.widget_title, "setMaxLines", if (hDp >= 120f) 2 else 1)
            /**
             * v3.3-beta6: 曲名の下にアーティスト名（表示設定の「アーティスト名を
             * 表示」が ON のときだけ）。曲名が GONE のときは、帯ごと出さない。
             */
            val showArtist = WidgetPrefs.showArtist(context) && artist.isNotBlank()
            if (showArtist) {
                views.setViewVisibility(R.id.widget_artist, View.VISIBLE)
                views.setTextViewText(R.id.widget_artist, artist)
                views.setTextColor(R.id.widget_artist, 0xE6FFFFFF.toInt())
                views.setTextViewTextSize(
                    R.id.widget_artist,
                    android.util.TypedValue.COMPLEX_UNIT_SP,
                    fullCoverArtistSp(hDp)
                )
            } else {
                views.setViewVisibility(R.id.widget_artist, View.GONE)
            }
            // v3.3-beta2: 曲名は、選んだ形の内側（枠で切り抜かないときは、実際に
            // 描いたジャケットの内側）に収まる帯へ。円・星などの形でも、文字が
            // 切り抜きの外へはみ出さない。
            val inset = WidgetBackground.fullCoverTitleInsetDp(
                wDp, hDp, artShape, fitAll = fitAll,
                artAspect = WidgetBackground.artAspect(art), shrink = shrink
            )
            val density = context.resources.displayMetrics.density
            // v3.3-beta6: 余白は曲名とアーティスト名の入れ物（縦並び）に付ける
            // （曲名だけに付けると、アーティスト名が帯の外へ出る）。
            views.setViewPadding(
                R.id.widget_full_cover_text,
                (inset.left * density).toInt(),
                0,
                (inset.right * density).toInt(),
                (inset.bottom * density).toInt()
            )
            views.setViewPadding(R.id.widget_title, 0, 0, 0, 0)
            // v3.3-beta3: 曲名の位置（左下 / 中央 / 右下）を設定から選べる。
            // v3.3-beta6: アーティスト名も同じ揃えにする（曲名と行の軸が揃う）。
            val gravity = fullCoverTitleGravity(WidgetPrefs.fullCoverTitleAlign(context))
            views.setInt(R.id.widget_title, "setGravity", gravity)
            views.setInt(R.id.widget_artist, "setGravity", gravity)
        } else {
            views.setViewVisibility(R.id.widget_title, View.GONE)
            views.setViewVisibility(R.id.widget_artist, View.GONE)
        }
        openIntent(context)?.let { open ->
            views.setOnClickPendingIntent(R.id.widget_art, open)
            views.setOnClickPendingIntent(R.id.widget_root, open)
            views.setOnClickPendingIntent(R.id.widget_title, open)
        }
    }

    /**
     * v3.2: 歌詞の3行。現在の行だけ濃く・大きく、前後は薄く・小さく。
     *
     * 2行以上のサイズにだけ `widget_lyric_block` がある（1行のピルには入らない）。
     * 歌詞が無いとき・OFF のときはブロックごと隠すので、レイアウトは変わらない。
     */
    private fun bindLyrics(
        views: RemoteViews,
        window: LyricWindow?,
        ink: Int,
        variant: Variant,
        /** v3.2-bate11: 純正寄り 2×2 は文字を少し大きめにする。 */
        stock: Boolean = false,
        /** v3.2-bate14: 次の歌詞を出さない（M3 も One UI と同じ見え方にする）。 */
        hideNext: Boolean = false
    ) {
        try {
            if (window == null || window.isEmpty) {
                views.setViewVisibility(R.id.widget_lyric_block, View.GONE)
                return
            }
            views.setViewVisibility(R.id.widget_lyric_block, View.VISIBLE)
            // v3.2-bate9: 現在行は1枚の TextView（ViewFlipper と切り替えアニメは廃止）。
            //  色・太さ・行間・上下の余白は XML 側で整え、ここでは文字と色だけを入れる
            //  （静止していても読みやすいバランスを崩さないため、大きさも固定）。
            val otherInk = secondaryLyricInk(ink)
            val nowInk = (ink and 0x00FFFFFF) or (0xFF shl 24)
            // v3.2-bate5: 現在の行は最大2行に折り返すので、狭い 2×2 では
            // 1行あたりを少し小さくして、前・現在（2行）・次とボタンが
            // 165dp のセルに収まるようにする。
            // v3.2-bate15: ただし 2×2（One UI 純正寄り・M3）は次の歌詞を
            // 出さないので、そのぶん現在行を大きくする（12.5sp）。
            val (nowSp, otherSp) = lyricSizesFor(variant.widthDp, stock, hideNext)
            views.setTextViewText(R.id.widget_lyric_prev, window.prev)
            views.setTextViewText(R.id.widget_lyric_next, window.next)
            views.setTextColor(R.id.widget_lyric_prev, otherInk)
            views.setTextColor(R.id.widget_lyric_next, otherInk)
            views.setTextViewTextSize(
                R.id.widget_lyric_prev, android.util.TypedValue.COMPLEX_UNIT_SP, otherSp
            )
            views.setTextViewTextSize(
                R.id.widget_lyric_next, android.util.TypedValue.COMPLEX_UNIT_SP, otherSp
            )
            bindLyricLine(views, R.id.widget_lyric_now, window.current, nowInk, nowSp)
            views.setViewVisibility(
                R.id.widget_lyric_prev,
                if (window.prev.isBlank()) View.GONE else View.VISIBLE
            )
            // v3.2-bate12: One UI 2×2（純正寄り）は **現在行だけ** を見せる。
            // 2行ぶんの高さを現在行に使い、次の歌詞は出さない（本人指定）。
            // 他のサイズと Material 3 は今までどおり前・現在・次。
            views.setViewVisibility(
                R.id.widget_lyric_next,
                if (stock || hideNext || window.next.isBlank()) View.GONE else View.VISIBLE
            )
        } catch (t: Throwable) {
            // レイアウトに歌詞欄が無い（1行など）ときは何もしない。
        }
    }

    /**
     * v3.2-bate9: 歌詞の文字サイズ（現在行 / 前後の行）。
     *
     * 狭い 2×2 は、現在行が2行に折り返しても前・現在・次の3行が 46dp の枠に
     * 収まる大きさにする。プレビューもこの値を使う（本番と同じ見た目にする）。
     */
    internal fun lyricSizes(widthDp: Float): Pair<Float, Float> =
        if (widthDp < 215f) 9f to 7.5f else 12.5f to 9.5f

    /**
     * v3.2-bate15: 2×2 の現在行の文字サイズ（One UI 純正寄り / Material 3 共通）。
     *
     * どちらも次の歌詞を出さないため、2行ぶんの高さを現在行に使える。
     * 狭い 2×2 でも 12.5sp の2行がレイアウトに収まる（M3 2×2 の XML も
     * もともと 12.5sp で組んでいる）。
     */
    internal const val BIG_LYRIC_NOW_SP = 12.5f

    /** v3.2-bate15: 2×2 の前の行の文字サイズ。 */
    internal const val BIG_LYRIC_OTHER_SP = 9.5f

    /**
     * v3.2-bate15: 歌詞の文字サイズ（本番とプレビューで同じ計算）。
     *
     * [stock]（One UI 2×2 の純正寄り）と [hideNext]（M3 2×2・次の歌詞を
     * 出さない）は、どちらも現在行だけを大きく見せるので同じサイズにする。
     * それ以外は [lyricSizes]（幅で決まる従来の値）。
     */
    internal fun lyricSizesFor(
        widthDp: Float,
        stock: Boolean,
        hideNext: Boolean
    ): Pair<Float, Float> =
        if (stock || hideNext) BIG_LYRIC_NOW_SP to BIG_LYRIC_OTHER_SP
        else lyricSizes(widthDp)

    /** 歌詞の1行ぶんの文字・色・大きさを入れる。 */
    private fun bindLyricLine(
        views: RemoteViews,
        id: Int,
        text: String,
        ink: Int,
        sp: Float
    ) {
        views.setTextViewText(id, text)
        views.setTextColor(id, ink)
        views.setTextViewTextSize(id, android.util.TypedValue.COMPLEX_UNIT_SP, sp)
    }

    /**
     * v3.1-beta1: キャンバス描画スタイルの入力（プレビューと本番で同じ）。
     */
    internal fun canvasInputs(
        context: Context,
        variant: Variant,
        design: String,
        palette: M3Style.Palette,
        title: String,
        artist: String,
        showArtist: Boolean,
        lines: Int,
        /** v3.1-beta5: スタイルが背景を固定しているときの上書き。 */
        bgSource: String = WidgetPrefs.m3BgSource(context),
        /** v3.2: 設定の文字色（白 / 黒）。null なら背景から自動。 */
        inkOverride: Int? = WidgetPrefs.forcedInk(context),
        lyric: LyricWindow? = null,
        /**
         * v3.2-bate4: ジャケ写の差し替え用。ジャケ写と背景を
         * 混ぜた1枚に差し替える（null なら今のジャケ写）。
         */
        art: Bitmap? = NowPlaying.albumArtFor(NowPlaying.title, NowPlaying.artist)
    ): M3Canvas.Inputs {
        val twoRows = variant.heightDp >= 120f
        val resolved = M3Design.resolve(design, variant.widthDp, twoRows)
        val window = lyric ?: if (twoRows && WidgetPrefs.showLyrics(context)) {
            LyricsRepository.currentWindow(context, 3)
        } else {
            null
        }
        // v3.2-bate3: 歌詞を出すときはアーティスト名の行を譲る（XML レイアウトの
        // metrics と同じ扱い）。これをしないと、円形の詰まった 2×2 で曲名・
        // アーティスト名・歌詞が重なって歌詞の余白が残らない。
        val artistForCanvas = showArtist && window == null
        return M3Canvas.Inputs(
            design = resolved,
            widthDp = variant.widthDp,
            heightDp = variant.heightDp,
            twoRows = twoRows,
            palette = palette,
            bgSource = bgSource,
            manualColor = WidgetPrefs.m3ManualColor(context),
            container = WidgetPrefs.m3Container(context),
            artShape = WidgetPrefs.m3ArtShape(context),
            buttonShape = WidgetPrefs.m3ButtonShape(context),
            art = art,
            title = title,
            artist = artist,
            showArtist = artistForCanvas,
            playing = NowPlaying.isPlaying,
            saturation = WidgetPrefs.saturationFactor(WidgetPrefs.bgSaturationPercent(context)),
            inkOverride = inkOverride,
            lyricNow = window?.current.orEmpty(),
            lyricNext = window?.next.orEmpty(),
            updateAvailable = hasUpdateNow(context)
        )
    }

    /**
     * キャンバスの解像度（dp あたり px）。
     *
     * v3.1-beta2: 長辺が [MAX_CANVAS_PX] を超えないようにする（1×4 などの横長で
     * density 2.8 のまま描くと 1枚 1MB を超え、6サイズぶんの受け渡しが重くなる）。
     */
    internal fun canvasScale(
        context: Context,
        widthDp: Float = 340f,
        heightDp: Float = 78f
    ): Float {
        val density = context.resources.displayMetrics.density
        val longest = maxOf(widthDp, heightDp).coerceAtLeast(1f)
        return min(min(density, 2f), MAX_CANVAS_PX / longest).coerceAtLeast(1f)
    }

    /**
     * v3.1-beta1: ビットマップ描画のスタイルを貼る。
     *
     * 見た目は [M3Canvas] が1枚に描き、タップ範囲は wrapper の padding で
     * 切り抜いた透明な View に任せる（RemoteViews でも自由な位置に置ける）。
     */
    private fun bindCanvas(
        context: Context,
        views: RemoteViews,
        variant: Variant,
        design: String,
        palette: M3Style.Palette,
        metrics: Metrics,
        title: String,
        artist: String,
        showArtist: Boolean,
        lines: Int,
        /** v3.2: 強制文字色（null = 自動）。 */
        forcedInk: Int?,
        /** v3.2: 歌詞（キャンバスでは現在の行を1行）。 */
        lyric: LyricWindow?,
        /** v3.2-bate3: 実際のセル寸法（dp）。fitCenter のレターボックスを補正する。 */
        cell: Pair<Float, Float>? = null,
        /** v3.2-bate4: 差し替えるジャケ写（null = 今の絵。プレビュー・テスト用）。 */
        art: Bitmap? = NowPlaying.albumArtFor(NowPlaying.title, NowPlaying.artist)
    ) {
        val inputs = canvasInputs(
            context, variant, design, palette, title, artist, showArtist, lines,
            inkOverride = forcedInk, lyric = lyric, art = art
        )
        views.setImageViewBitmap(
            R.id.widget_canvas,
            M3Canvas.renderCached(
                context, inputs, canvasScale(context, variant.widthDp, variant.heightDp)
            )
        )

        val density = context.resources.displayMetrics.density
        // v3.2-bate3: 実際のセルが設計サイズと違うと、fitCenter の絵は
        // レターボックス（左右または上下の余白）の中に縮む。当たり判定を
        // セル全体に張ると、見えているボタンより外側を押すことになる。
        // 実際のセル寸法が分かるときは、絵の位置・倍率に合わせて切り抜く。
        val cellW = cell?.first ?: variant.widthDp
        val cellH = cell?.second ?: variant.heightDp
        val wPx = (cellW * density).toInt()
        val hPx = (cellH * density).toInt()
        val hits = M3Canvas.hits(inputs)
        val wrappers = intArrayOf(
            R.id.widget_hit_wrap_prev, R.id.widget_hit_wrap_play,
            R.id.widget_hit_wrap_next, R.id.widget_hit_wrap_update
        )
        val children = intArrayOf(
            R.id.widget_prev, R.id.widget_play, R.id.widget_next, R.id.widget_update_dot_hit
        )
        val actions = arrayOf(ACTION_PREVIOUS, ACTION_TOGGLE, ACTION_NEXT)
        val requestCodes = intArrayOf(RC_PREVIOUS, RC_TOGGLE, RC_NEXT, RC_UPDATE)
        hits.forEachIndexed { index, hit ->
            val rect = M3Canvas.hitInsetsDp(
                hit, variant.widthDp, variant.heightDp, cellW, cellH
            )
            val left = (rect[0] * density).toInt().coerceAtLeast(0)
            val top = (rect[1] * density).toInt().coerceAtLeast(0)
            val right = (rect[2] * density).toInt().coerceAtLeast(0)
            val bottom = (rect[3] * density).toInt().coerceAtLeast(0)
            views.setViewVisibility(wrappers[index], View.VISIBLE)
            views.setViewPadding(wrappers[index], left, top, right, bottom)
            val pending = if (hit.action == M3Canvas.ACTION_UPDATE) {
                updateCheckIntent(context)
            } else {
                actionIntent(context, actions[index], requestCodes[index])
            }
            pending?.let { views.setOnClickPendingIntent(children[index], it) }
        }
        // 更新が無いときは、ドットの当たり判定も隠す（透明でも押せてしまうため）。
        if (hits.none { it.action == M3Canvas.ACTION_UPDATE }) {
            views.setViewVisibility(R.id.widget_hit_wrap_update, View.GONE)
        }

        openIntent(context)?.let { open ->
            views.setOnClickPendingIntent(R.id.widget_canvas, open)
            views.setOnClickPendingIntent(R.id.widget_root, open)
        }

        bindProgress(context, views, m3 = true, variant = variant, palette = palette,
            ink = M3Canvas.inkColor(inputs), circleArtInputs = inputs)
    }

    /**
     * v3.1-beta1: 曲の進み具合のバー。
     *
     * 位置はウィジェットの底辺ぴったり（レイアウトの ImageView は 4dp・余白0）。
     * 角丸からはみ出さないよう、ビットマップの左右を少し内側にして描く。
     * バーだけは 1秒ごとに部分的に差し替える（[updateProgressOnly]）。
     */
    private fun bindProgress(
        context: Context,
        views: RemoteViews,
        m3: Boolean,
        variant: Variant,
        palette: M3Style.Palette?,
        ink: Int,
        /** v3.1: 円形 2 の外周リングを描くための入力（キャンバス経由のときだけ）。 */
        circleArtInputs: M3Canvas.Inputs? = null
    ) {
        val fraction = NowPlaying.progressFraction()
        // v3.1-beta4: 外側が透明なスタイル（円形・レコード）は、底辺の
        // まっすぐなバーが浮いて見えるので出さない。
        val design = M3Design.resolve(
            WidgetPrefs.m3Design(context), variant.widthDp, variant.heightDp >= 120f
        )
        if (!WidgetPrefs.showProgress(context) || fraction < 0f) {
            views.setViewVisibility(R.id.widget_progress, View.GONE)
            return
        }
        // v3.1: 円形 2 は底辺のバーではなく、丸ジャケの外周にリングを描く。
        if (variant.heightDp >= 120f && design == M3Design.CIRCLE_ART && circleArtInputs != null) {
            views.setViewVisibility(R.id.widget_progress, View.VISIBLE)
            views.setImageViewBitmap(
                R.id.widget_progress,
                M3Canvas.progressRing(circleArtInputs, fraction, ringScale(context, variant))
            )
            return
        }
        val transparentStyle = variant.heightDp >= 120f &&
            (design == M3Design.CIRCLE || design == M3Design.VINYL)
        if (transparentStyle) {
            views.setViewVisibility(R.id.widget_progress, View.GONE)
            return
        }
        views.setViewVisibility(R.id.widget_progress, View.VISIBLE)
        views.setImageViewBitmap(
            R.id.widget_progress,
            progressStrip(
                widthDp = variant.widthDp,
                fraction = fraction,
                track = if (m3) (ink and 0x00FFFFFF) or (0x38 shl 24)
                else (ink and 0x00FFFFFF) or (0x3D shl 24),
                fill = if (m3 && palette != null) palette.accent
                else (ink and 0x00FFFFFF) or (0xF2 shl 24),
                scale = progressScale(context),
                insetDp = progressInsetDp(containerRadiusDp(context, variant, m3))
            )
        )
    }

    private fun progressScale(context: Context): Float =
        min(context.resources.displayMetrics.density, 2f)

    /**
     * v3.1: 円形 2 のリングの解像度。毎秒差し替えるので、キャンバス（2倍）より
     * 一段低い 1.5 倍までにして、受け渡すビットマップを軽くする。
     */
    private fun ringScale(context: Context, variant: Variant): Float =
        min(canvasScale(context, variant.widthDp, variant.heightDp), 1.5f)

    /**
     * v3.1-beta1: 底辺のバーの左右の余白（dp）。
     *
     * バーは底辺ぴったりなので、枠の角丸に沿って内側から始めないと、角の外側に
     * はみ出して見える。y = 高さ−4dp のところで枠の内側になる x を角丸から逆算する。
     */
    internal fun progressInsetDp(cornerRadiusDp: Float): Float {
        val r = cornerRadiusDp.coerceAtLeast(8f)
        val dy = 4f
        val inside = r - kotlin.math.sqrt((2f * r * dy - dy * dy).coerceAtLeast(0f))
        return (inside + 2f).coerceIn(10f, r + 2f)
    }

    /** 底辺ぴったりのバー1枚（左右は角丸の内側に収める）。 */
    internal fun progressStrip(
        widthDp: Float,
        fraction: Float,
        track: Int,
        fill: Int,
        scale: Float = 2f,
        insetDp: Float = 14f
    ): Bitmap {
        val w = (widthDp * scale).toInt().coerceAtLeast(8)
        val h = (4f * scale).toInt().coerceAtLeast(4)
        val output = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val inset = insetDp * scale
        // v3.3.3: 左右の余白でバーの幅が 0 以下になると描画できないので、
        // その場合は空のビットマップを返す。
        if (w <= inset * 2f) return output
        val rect = RectF(inset, 0f, w - inset, h.toFloat())
        val radius = h / 2f
        canvas.drawRoundRect(rect, radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = track })
        val played = rect.width() * fraction.coerceIn(0f, 1f)
        if (played > 0f) {
            canvas.save()
            canvas.clipRect(inset, 0f, inset + played, h.toFloat())
            canvas.drawRoundRect(rect, radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill })
            canvas.restore()
        }
        return output
    }

    /**
     * v3.1-beta1: 再生中の定期更新。ウィジェット全体ではなく、進み具合のバー
     * （widget_progress）と歌詞（widget_lyric_*）だけを partiallyUpdateAppWidget
     * で差し替える。
     *
     * v3.2-bate2: 歌詞は 0.25 秒ごとに見ているが、**行が変わったときだけ**
     * 描き直す（[lyricChanged]）。バーは従来どおり 1秒おき。
     */
    /**
     * v3.2.1: 更新結果のコールバックを受け取れる版。
     *
     * [onResult] は **実際にウィジェットへ送れたときだけ true** で呼ぶ
     * （対象のウィジェットが無いときは「送るものが無い」ので true）。
     * 呼び出し側（ティッカー）は、これが true のときにだけ「もう出した行」を
     * 確定する。以前は要求する前に確定していたため、送信に失敗しても
     * 次の行が来るまで再要求されず、歌詞が止まって見えた。
     */
    fun updateProgressOnly(
        context: Context,
        lyricChanged: Boolean = false,
        onResult: ((Boolean) -> Unit)? = null
    ) {
        if (!WidgetPrefs.showProgress(context) && !WidgetPrefs.showLyrics(context)) {
            logDiagOnce("progress|off", "progress skip: progress & lyrics off")
            deliverProgressResult(onResult, false)
            return
        }
        val app = context.applicationContext
        // v3.2-bate12: 合成フレームの列の最中は 1秒ティック（バー・歌詞）を
        // 送らない。途中で別の RemoteViews を送ると、フレーム列が途切れて
        // 「パッと切り替わる」ように見える。終わってから1回だけ送り直す。
        if (WidgetTransition.isFadeActive()) {
            if (lyricChanged) pendingLyric.set(true)
            Log.i(TAG, "progress skipped: fade active (lyric pending=$lyricChanged)")
            logDiagOnce("progress|fade|$lyricChanged", "progress skip: fadeActive lyric=$lyricChanged")
            if (fadeProgressPending.compareAndSet(false, true)) retryLyricsAfterFade(app)
            deliverProgressResult(onResult, false)
            return
        }
        // v3.2-bate11: 歌詞の行が変わったことを、実行待ちの間に落とさない。
        if (lyricChanged) pendingLyric.set(true)
        // v3.3.1: 要求とコールバックは一緒に積む。すでに実行待ちなら、
        // その実行が終わったあとに次の実行が必ずこの要求を読む。
        val startRun = synchronized(progressResultLock) {
            progressRequests.add(ProgressRequest(lyricChanged, onResult))
            progressQueued.compareAndSet(false, true)
        }
        if (startRun) queueProgressRun(app)
    }

    /** 実行待ちの要求を1回の更新にまとめて処理するジョブを投入する。 */
    private fun queueProgressRun(app: Context) {
        try {
            updateExecutor.execute { runProgressBatch(app) }
        } catch (t: Throwable) {
            progressQueued.set(false)
            val leftover = synchronized(progressResultLock) {
                val copy = ArrayList(progressRequests)
                progressRequests.clear()
                copy
            }
            if (leftover.any { it.lyricChanged }) pendingLyric.set(true)
            Log.i(TAG, "progress update could not be queued: ${t.javaClass.simpleName}")
            for (request in leftover) deliverProgressResult(request.onResult, false)
        }
    }

    /**
     * v3.3.1: 1回の更新。実行した要求（[batch]）にだけ結果を返し、
     * 実行中に増えた要求は次の実行で処理する（1件ずつ確実に結果が返る）。
     */
    private fun runProgressBatch(app: Context) {
        val batch = synchronized(progressResultLock) {
            val copy = ArrayList(progressRequests)
            progressRequests.clear()
            copy
        }
        if (batch.isEmpty()) {
            progressQueued.set(false)
            // v3.3.2: 空で終わる直前に追加された要求を取りこぼさない（Lost Wakeup）。
            // `progressQueued` を戻す前に要求が積まれると、積んだ側は「実行待ちが
            // ある」と見て自分では投入せず、こちらは何も残っていないと思って終わる。
            // 末尾と同じ形で、もう一度確かめてから戻す。
            val late = synchronized(progressResultLock) { progressRequests.isNotEmpty() }
            if (late) {
                val start = synchronized(progressResultLock) {
                    progressQueued.compareAndSet(false, true)
                }
                if (start) queueProgressRun(app)
            }
            return
        }
        val wantsLyrics = pendingLyric.getAndSet(false) || batch.any { it.lyricChanged }
        var delivered = false
        try {
            synchronized(pushLock) {
                val manager = AppWidgetManager.getInstance(app)
                if (manager != null) {
                    val oneUi = updateProgressProvider(
                        app, manager, MusicWidgetProvider::class.java, Style.ONE_UI, wantsLyrics
                    )
                    val m3 = updateProgressProvider(
                        app, manager, MaterialMusicWidgetProvider::class.java, Style.M3, wantsLyrics
                    )
                    delivered = combineProgressOutcomes(oneUi, m3)
                } else {
                    // 送る先が無い（ウィジェットが置かれていない）。再試行はしない。
                    delivered = true
                }
            }
        } catch (t: Throwable) {
            Log.i(TAG, "progress update failed: ${t.javaClass.simpleName}")
            delivered = false
        }
        if (!delivered) {
            // 歌詞の更新要求を落とさない（消費したあとでも戻す）。
            if (wantsLyrics) pendingLyric.set(true)
            scheduleProgressRetry(app)
        } else {
            progressRetryCount.set(0)
            fadeTimeoutRounds.set(0)
            Log.i(TAG, "progress update sent")
        }
        for (request in batch) deliverProgressResult(request.onResult, delivered)
        // 実行中に来た要求をチェックする。あれば続けて次の実行へ回す。
        val hasMore = synchronized(progressResultLock) { progressRequests.isNotEmpty() }
        if (hasMore) {
            // progressQueued は立てたままにする（別の呼び出しが二重に積まない）。
            queueProgressRun(app)
        } else {
            progressQueued.set(false)
            // 解放した直後に追加された要求を取りこぼさない。
            val late = synchronized(progressResultLock) { progressRequests.isNotEmpty() }
            if (late) {
                val start = synchronized(progressResultLock) {
                    progressQueued.compareAndSet(false, true)
                }
                if (start) queueProgressRun(app)
            }
        }
    }

    /**
     * v3.3.1: プロバイダごとの結果から「届いた」とみなしてよいかを決める。
     *
     * - どちらにもウィジェットが無い → 送るものが無いので true（再試行しない）。
     * - 置かれているプロバイダが1つでも失敗・保留 → false（ティッカーが行を
     *   確定せず、次のティックで同じ行を送り直す）。
     * - 置かれているプロバイダがすべて成功（または描き直すものが無い）→ true。
     *
     * 以前は `ids.isEmpty()` のプロバイダが true を返し、`oneUi || m3` で
     * 足していたため、片方だけ置いているときに更新失敗やフェード中のスキップが
     * 成功扱いになり、その行が二度と送り直されなかった。
     */
    internal fun combineProgressOutcomes(
        oneUi: ProgressOutcome,
        m3: ProgressOutcome
    ): Boolean {
        val outcomes = listOf(oneUi, m3).filter { it != ProgressOutcome.NO_WIDGETS }
        if (outcomes.isEmpty()) return true
        if (outcomes.any { it == ProgressOutcome.FAILED || it == ProgressOutcome.SKIPPED }) {
            return false
        }
        return true
    }

    /** コールバックを1つだけメインスレッドで呼ぶ。 */
    private fun deliverProgressResult(onResult: ((Boolean) -> Unit)?, delivered: Boolean) {
        if (onResult == null) return
        try {
            progressRetryHandler.post { onResult(delivered) }
        } catch (t: Throwable) {
            // ハンドラが使えなくても（テスト等）、結果は落とさない。
        }
    }

    /**
     * v3.2.1: 送信に失敗したときの再試行。
     *
     * 回数（[PROGRESS_MAX_RETRIES]）と間隔（[PROGRESS_RETRY_BASE_MS] から増やす）に
     * 上限を置き、短時間の連打や無限ループにしない。ウィジェットが置かれて
     * いない・プロバイダが無い場合は、呼び出し側が「送るものが無い」を成功として
     * 返すのでここには来ない。
     */
    private fun scheduleProgressRetry(app: Context) {
        val attempt = progressRetryCount.incrementAndGet()
        if (!PlaybackUpdatePolicy.shouldRetry(attempt)) {
            Log.i(TAG, "progress retry exhausted ($attempt)")
            return
        }
        if (!progressRetryPosted.compareAndSet(false, true)) return
        val delay = PlaybackUpdatePolicy.retryDelayMs(attempt)
        Log.i(TAG, "progress update failed; retry $attempt in ${delay}ms")
        progressRetryHandler.postDelayed({
            progressRetryPosted.set(false)
            try {
                if (WidgetPrefs.showLyrics(app) || WidgetPrefs.showProgress(app)) {
                    updateProgressOnly(app, lyricChanged = true)
                }
            } catch (t: Throwable) {
                Log.i(TAG, "progress retry skipped: ${t.javaClass.simpleName}")
            }
        }, delay)
    }

    // v3.2-bate4: 純粋な JVM テスト（Looper の無い環境）でも WidgetUpdater を
    // 初期化できるよう、Handler は必要になったときだけ作る。
    private val lyricRetryHandler by lazy { Handler(Looper.getMainLooper()) }
    private var lyricRetryToken = 0

    /** v3.2-bate12: フレーム列の後に1回だけ送り直すためのフラグ（連鎖を1本にする）。 */
    private val fadeProgressPending = AtomicBoolean(false)

    /**
     * v3.2-bate4: 標準フェードの最中に歌詞の行が変わったときの送り直し。
     *
     * フェード中にウィジェット全体（サイズ別 map）を送ると、枠（ViewFlipper）が
     * GONE に戻ってアニメが途中で切れてしまう。フェードのアニメが終わるころに
     * 1回だけ送り直す。連続で曲が変わったときは、最後の1回だけが生き残る。
     */
    private fun retryLyricsAfterFade(context: Context) {
        val app = context.applicationContext
        lyricRetryToken++
        val token = lyricRetryToken
        var attempt = 0
        // v3.2-bate11: フェードが終わったら必ず1回は送る。以前は1回見て
        // まだフェード中なら諦めていたため、行の変化が抜けることがあった。
        fun schedule() {
            lyricRetryHandler.postDelayed({
                if (token != lyricRetryToken) return@postDelayed
                if (WidgetTransition.isFadeActive()) {
                    attempt++
                    if (attempt < 8) {
                        schedule()
                    } else {
                        // v3.2-bate14: 以前はここで fadeProgressPending を戻し忘れて
                        // いた。一度タイムアウトすると「送り直し待ち」のフラグが
                        // 立ったままになり、以後 compareAndSet(false, true) が
                        // 通らない＝フェード後の歌詞の送り直しが二度と走らない
                        // （時間が経つと歌詞が止まる、の原因のひとつ）。
                        //
                        // v3.2.1: 保留を立ててフラグを戻すだけでは、次の行が
                        // 変わるまで送り直されない（フェードが詰まると止まる）。
                        // 上限付きで、保留中の歌詞を送り直す（ループはしない）。
                        pendingLyric.set(true)
                        fadeProgressPending.set(false)
                        val round = fadeTimeoutRounds.incrementAndGet()
                        Log.i(TAG, "fade did not settle (timeout $round)")
                        if (PlaybackUpdatePolicy.shouldRequeueAfterFadeTimeout(round) &&
                            (WidgetPrefs.showLyrics(app) || WidgetPrefs.showProgress(app))
                        ) {
                            lyricRetryHandler.postDelayed({
                                if (token != lyricRetryToken) return@postDelayed
                                try {
                                    updateProgressOnly(app, lyricChanged = true)
                                } catch (t: Throwable) {
                                    Log.i(TAG, "fade timeout requeue failed: ${t.javaClass.simpleName}")
                                }
                            }, 400L * round)
                        }
                    }
                    return@postDelayed
                }
                try {
                    fadeProgressPending.set(false)
                    updateProgressOnly(app, lyricChanged = true)
                } catch (ignored: Throwable) {
                    fadeProgressPending.set(false)
                }
            }, if (attempt == 0) WidgetTransition.fadeSettleDelayMs(context) + 120L else 150L)
        }
        schedule()
    }

    /**
     * v3.3.2: ウィジェットIDの取得。例外は null（＝取得できなかった）で返す。
     *
     * 「置かれていない」（空の配列）と「取得できなかった」（null）を、呼び出し側で
     * 区別できるようにするための小さな入口。テストではこの関数に直接、例外を投げる
     * 処理を渡して確かめる（`AppWidgetManager` は差し替えられないため）。
     */
    internal fun readWidgetIds(fetch: () -> IntArray): IntArray? =
        try {
            fetch()
        } catch (e: Exception) {
            null
        }

    private fun updateProgressProvider(
        context: Context,
        manager: AppWidgetManager,
        provider: Class<*>,
        style: Style,
        /** v3.2-bate2: 歌詞の行が変わったとき true（歌詞を描き直す）。 */
        lyricChanged: Boolean = false
    ): ProgressOutcome {
        // v3.3.2 (F-01): 強制アップデート中は、毎秒のバー・歌詞の更新で案内カードを
        // 上書きしない。何も送らないが「送る先が無い」と同じ扱い（再試行しない）。
        val forced = try {
            UpdateState.forced(context)
        } catch (t: Throwable) {
            null
        }
        if (forced != null) {
            logDiagOnce(
                "progress|${style.name}|locked",
                "progress skip: forcedUpdateLocked style=${style.name.lowercase()}"
            )
            return ProgressOutcome.DELIVERED
        }
        val ids = readWidgetIds { manager.getAppWidgetIds(ComponentName(context, provider)) }
        if (ids == null) {
            logDiagOnce(
                "progress|${style.name}|idsFailed",
                "progress ids read failed style=${style.name.lowercase()}"
            )
            // v3.3.2: 取得できなかったことを「置かれていない」と混同しない。
            // 以前は NO_WIDGETS を返していたため、両方のプロバイダで取得に失敗すると
            // 「送るものが無い＝成功」になり、再試行もされず、コールバックも
            // 成功で返っていた（更新できていないのに成功扱い）。
            Log.i(TAG, "widget ids could not be read: ${provider.simpleName}")
            return ProgressOutcome.FAILED
        }
        if (ids.isEmpty()) {
            logDiagOnce(
                "progress|${style.name}|noWidgets",
                "progress no widgets style=${style.name.lowercase()}"
            )
        }
        if (ids.isEmpty()) return ProgressOutcome.NO_WIDGETS
        // 送れた数・試した数（1つでも失敗したら再試行する）。
        var attempted = 0
        var succeeded = 0
        var skipped = 0
        var nothingToDo = 0
        val fraction = NowPlaying.progressFraction()
        val barOn = WidgetPrefs.showProgress(context)
        val lyricsOn = WidgetPrefs.showLyrics(context)
        // v3.2: 歌詞だけを更新したいときは、長さが分からなくても続ける。
        if (fraction < 0f && !lyricsOn) {
            logDiagOnce(
                "progress|${style.name}|noWork|$barOn|$lyricsOn",
                "progress no work style=${style.name.lowercase()} bar=$barOn lyrics=$lyricsOn"
            )
        }
        if (fraction < 0f && !lyricsOn) return ProgressOutcome.NO_WORK
        // いま置かれているウィジェットの実寸（dp）からバーの幅を出す。
        val m3 = style == Style.M3
        // v3.3-beta3: 外部プリセットが「歌詞を出さない」なら、定期更新でも
        // 歌詞を描き直さない（一度隠した歌詞が次の更新で戻らないように）。
        val lyricAllowed = if (!m3 || !RemoteConfigApplier.widgetPresetSupported(
                WidgetPrefs.m3Design(context)
            )
        ) {
            true
        } else {
            val preset = RemoteConfigApplier.widgetPreset(
                context, WidgetPrefs.remoteWidgetPreset(context)
            )
            preset == null || preset.components.lyrics
        }
        for (id in ids) {
            val options: Bundle = try {
                manager.getAppWidgetOptions(id)
            } catch (e: Exception) {
                Bundle()
            }
            var widthDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0).toFloat()
            if (widthDp <= 0f) widthDp = 255f
            widthDp = widthDp.coerceIn(120f, 480f)
            // 実際に置かれているサイズの寸法で文字色を出す（スタイルによって面の色が違う）。
            val variant = variantFor(options, variants(style), context)

            // v3.3.1: レスポンシブウィジェット（API 31+）は、歌詞も
            // バーも **同じ形式（サイズ別 map の updateAppWidget）だけ** で送る。
            //
            // v3.3.3（F-02 実機再現）: その統一を M3 にも広げた。v3.3.1 は
            // One UI だけを揃え、M3 は「歌詞の行が変わったときだけ map の
            // updateAppWidget、1秒ごとのバーは単一レイアウトの部分更新」の
            // ままだった（API 31+ のコードに部分更新の呼び出しは無い）。M3 も API 31+ では
            // 同じランチャーにサイズ別 map で置かれるため、2つの形式を交互に
            // 送るとランチャー側（AQUOS R10 / Android 17 で実機再現）で片方が
            // 弾かれ、歌詞が更新されず止まる。形式を1つに揃え、送った・
            // 送れなかったを正しく数える。
            //
            // v3.3.4 (1-3 / plan 3 + 監査 P0): 形式（サイズ別 map の updateAppWidget）は保ったまま、
            //  - バーを出さないデザイン（円形・レコード・全面・外部プリセットの progress=false）は
            //    バー更新の対象から外す
            //  - バーの描画ピクセルと歌詞行が前回と同じなら送らない
            //  - 曲長から「1px 動くのにかかる時間」を出し、1〜5秒でバー送信を間引く
            //  - バーだけの更新も、歌詞と同じ **フルの responsive() サイズ別 map** を送る
            //    （監査 P0: widget_progress だけの RemoteViews を updateAppWidget で
            //     送ると、ランチャー再起動・画面回転・リサイズ・ダークモード切替で
            //     曲名・ジャケ写・操作ボタンの PendingIntent が失われるため）
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val needsLyrics = lyricChanged && lyricsOn && lyricAllowed &&
                    variant.heightDp >= 120f
                val needsBar = barOn && fraction >= 0f &&
                    showsProgressBar(context, style, variant)
                if (!needsLyrics && !needsBar) {
                    // 1行サイズでバー OFF・歌詞の変化なし等、このウィジェットに
                    // 描き直すものは無い。
                    nothingToDo++
                    continue
                }
                // 標準フェードの最中に全体を送ると、枠が消えてアニメが途切れる。
                // 送らずに保留し、終わってから送り直す（成功扱いにはしない）。
                // バーだけの更新でも同じ（1秒後に次のティックが来る）。
                if (WidgetTransition.isFadeActive()) {
                    if (needsLyrics) retryLyricsAfterFade(context)
                    skipped++
                    continue
                }
                val nowMs = android.os.SystemClock.elapsedRealtime()
                val lineKey = if (lyricsOn && lyricAllowed && variant.heightDp >= 120f) {
                    LyricsRepository.lineKey(context)
                } else null
                val barKey = if (needsBar) barStateKey(context, style, variant, fraction) else null
                val stateKey = "${barKey ?: "-"}|${lineKey ?: "-"}"
                val previous = synchronized(progressSentLock) { progressSentStates[id] }
                if (!needsLyrics) {
                    // バーだけの更新。同じ絵（同じピクセル位置・同じ歌詞行）なら送らない。
                    if (previous != null && previous.stateKey == stateKey) {
                        nothingToDo++
                        continue
                    }
                    // 曲長に応じた間引き（1px 動くのに必要な時間。1〜5秒）。
                    if (previous != null && previous.lastBarAtMs > 0L) {
                        val minInterval = barSendIntervalMs(
                            NowPlaying.durationMs, variant.widthDp, progressScale(context),
                            progressInsetDp(containerRadiusDp(context, variant, m3))
                        )
                        if (nowMs - previous.lastBarAtMs < minInterval) {
                            nothingToDo++
                            continue
                        }
                    }
                }
                try {
                    attempted++
                    // v3.3.4 監査 (P0): バーだけの更新でも、歌詞の更新と同じ
                    // フルのサイズ別 map（responsive()）を送る。widget_progress だけを
                    // 差し替える RemoteViews を updateAppWidget で送ると、ランチャーが
                    // レイアウトを作り直したとき（再起動・画面回転・リサイズ・
                    // ダークモード切替）に曲名・ジャケ写・ボタンの PendingIntent が
                    // 失われる。軽さは stateKey スキップ・barSendIntervalMs の間引き・
                    // Bitmap 上限で保つ。
                    manager.updateAppWidget(id, lyricUpdateViews(context, style, options))
                    succeeded++
                    synchronized(progressSentLock) {
                        if (progressSentStates.size > 64) progressSentStates.clear()
                        progressSentStates[id] = SentProgressState(
                            stateKey = stateKey,
                            sentAtMs = nowMs,
                            lastBarAtMs = if (needsBar) nowMs else 0L
                        )
                    }
                } catch (e: Exception) {
                    // このウィジェットは失敗。ほかのウィジェット / 再試行で追いつく。
                    Log.i(TAG, "lyric update failed: ${e.javaClass.simpleName}")
                }
                continue
            }

            // API 30 以下: 配置も単一レイアウトなので、下の部分更新と整合する。
            if (lyricChanged && lyricsOn && variant.heightDp >= 120f &&
                WidgetTransition.isFadeActive()
            ) {
                // 標準フェードの最中に全体を送ると、枠（ViewFlipper）が
                // 消えてアニメが途切れる。終わってからもう一度送る。
                retryLyricsAfterFade(context)
                skipped++
                continue
            }
            // v3.1-beta5: 部分更新でも、本番と同じレイアウトの widget_progress を触る。
            val views = RemoteViews(context.packageName, layoutFor(context, variant, style))
            val palette = if (m3) {
                M3Style.palette(
                    context, WidgetPrefs.m3Color(context),
                    NowPlaying.albumArtFor(NowPlaying.title, NowPlaying.artist)
                )
            } else null
            // 外側が透明な2×2スタイルは、バーを出さない（全体の更新と同じ判断）。
            var design = M3Design.CLASSIC
            if (m3) {
                design = M3Design.resolve(
                    WidgetPrefs.m3Design(context), variant.widthDp, variant.heightDp >= 120f
                )
                // v3.2-bate3: 円形 1・円形 2・レコードはどれも1枚絵の中に歌詞を
                // 描いている。bate2 は CIRCLE / VINYL を `continue` で飛ばして
                // いたため、0.25 秒ティッカーの歌詞更新がこの2スタイルに
                // まったく届かず「歌詞が出ない・行が進まない」状態だった。
                // 3つとも同じ「行が変わったら1枚絵を描き直す」経路にまとめる。
                if (variant.heightDp >= 120f && M3Design.isCanvas(design, false)) {
                    val title = NowPlaying.title.ifBlank {
                        context.getString(R.string.widget_idle_title)
                    }
                    val artist = NowPlaying.artist
                    val lines = WidgetPrefs.titleLines(context)
                    val showArtist = WidgetPrefs.showArtist(context) && artist.isNotBlank()
                    val cell = canvasCell(options, context)
                    if (lyricChanged && lyricsOn) {
                        bindCanvas(
                            context, views, variant, design, palette!!,
                            metrics(
                                variant, true, lines, WidgetPrefs.m3Container(context),
                                showArtist, lyrics = true
                            ),
                            title, artist, showArtist, lines,
                            WidgetPrefs.forcedInk(context), null, cell
                        )
                    } else if (barOn && fraction >= 0f && design == M3Design.CIRCLE_ART) {
                        // 円形 2 だけは、歌詞が変わらない1秒ごとの更新では
                        // 外周リングの1枚だけを差し替える（軽い）。
                        val ringInputs = canvasInputs(
                            context, variant, design, palette!!,
                            title, artist, showArtist, lines,
                            M3Design.forcedBackground(design, false) ?: WidgetPrefs.m3BgSource(context)
                        )
                        views.setViewVisibility(R.id.widget_progress, View.VISIBLE)
                        views.setImageViewBitmap(
                            R.id.widget_progress,
                            M3Canvas.progressRing(ringInputs, fraction, ringScale(context, variant))
                        )
                    } else if (!lyricChanged) {
                        // 円形 1 / レコードは底辺バーもリングも無い。曲が同じ間は
                        // 何も送らない（無駄な部分更新でチラつかせない）。
                        nothingToDo++
                        continue
                    }
                    try {
                        attempted++
                        manager.partiallyUpdateAppWidget(id, views)
                        succeeded++
                    } catch (e: Exception) {
                        // ランチャーによっては部分更新を持たない。次の全体更新で追いつく。
                        Log.i(TAG, "canvas partial update failed: ${e.javaClass.simpleName}")
                    }
                    continue
                }
            }
            val ink = if (m3) {
                M3Canvas.inkColor(
                    canvasInputs(
                        context, variant, design, palette!!,
                        NowPlaying.title, NowPlaying.artist, WidgetPrefs.showArtist(context),
                        WidgetPrefs.titleLines(context),
                        M3Design.forcedBackground(design, variant.heightDp < 120f)
                            ?: WidgetPrefs.m3BgSource(context)
                    )
                )
            } else {
                INK_WHITE
            }
            if (barOn && fraction >= 0f) {
                views.setViewVisibility(R.id.widget_progress, View.VISIBLE)
                views.setImageViewBitmap(
                R.id.widget_progress,
                progressStrip(
                    widthDp = widthDp,
                    fraction = fraction,
                    track = (ink and 0x00FFFFFF) or (if (m3) 0x38 shl 24 else 0x3D shl 24),
                    fill = if (m3 && palette != null) palette.accent
                    else (ink and 0x00FFFFFF) or (0xF2 shl 24),
                    scale = progressScale(context),
                    insetDp = progressInsetDp(containerRadiusDp(context, variant, m3))
                )
                )
            }
            // v3.2: 歌詞も現在の行だけ差し替える（曲名・背景は触らない）。
            // v3.2-bate2: 0.25 秒ごとに呼ばれるが、行が変わったときだけ描く
            // （バーのための1秒更新で歌詞を描き直さない）。
            if (lyricChanged && variant.heightDp >= 120f && lyricsOn && lyricAllowed) {
                val rows = if (m3) 2 else 1
                bindLyrics(
                    views,
                    LyricsRepository.currentWindow(context, rows),
                    WidgetPrefs.forcedInk(context) ?: ink,
                    variant,
                    stock = !m3 && variant.widthDp < 200f,
                    hideNext = m3
                )
            }
            try {
                attempted++
                manager.partiallyUpdateAppWidget(id, views)
                succeeded++
            } catch (e: Exception) {
                // ランチャーによっては部分更新を持たない。次の全体更新で追いつく。
                Log.i(TAG, "progress partial update failed: ${e.javaClass.simpleName}")
            }
        }
        // v3.3.1: 「試した数」と「送れた数」を正しく分けて返す。
        // フェード中にスキップしただけ（attempted == 0 かつ skipped > 0）や、
        // 送ろうとして失敗した場合は成功にしない。
        return when {
            attempted > 0 && succeeded == attempted -> ProgressOutcome.DELIVERED
            attempted > 0 -> ProgressOutcome.FAILED
            skipped > 0 -> ProgressOutcome.SKIPPED
            else -> ProgressOutcome.NO_WORK
        }.also { outcome ->
            // v3.3.6: 部分更新（バー・歌詞）の結果とスキップ理由の内訳（曲名等は入れない）。
            logDiagOnce(
                "progress|${style.name}|$lyricChanged|$outcome|$attempted|$succeeded|$skipped|$nothingToDo|${ids.size}",
                "progress style=${style.name.lowercase()} lyric=$lyricChanged outcome=$outcome " +
                    "widgets=${ids.size} attempted=$attempted ok=$succeeded " +
                    "skippedFade=$skipped skippedNoop=$nothingToDo bar=$barOn lyrics=$lyricsOn " +
                    "fractionValid=${fraction >= 0f}"
            )
        }
    }

    /** v3.2-bate3: 実際のセル寸法（分かるときだけ）。キャンバスの当たり判定補正用。 */
    private fun canvasCell(options: Bundle, context: Context? = null): Pair<Float, Float>? {
        val w = cellWidthDp(options, context)
        val h = cellHeightDp(options, context)
        return if (w > 0f && h > 0f) w to h else null
    }

    // ------------------------------------------- v3.3.4: バーだけ更新の軽量化 --//

    /** v3.3.4 (1-3): 曲長に応じたバー送信の最大間隔（曲が長いときの上限）。 */
    internal const val MAX_BAR_SEND_INTERVAL_MS = 5_000L

    /**
     * v3.3.4 (1-3 / plan 3): そのサイズでバー（widget_progress）を出すか。
     *
     * [bindProgress] と同じ判定をここ一か所にまとめる。バーを出さないデザインを
     * 毎秒の更新対象から外す。
     *
     *  - M3 の円形・レコード（2行のキャンバス描画）はバーを出さない
     *  - 全面ジャケットは専用レイアウトで widget_progress 自体が無い
     *  - 外部デザインのプリセットが `components.progress = false` なら出さない
     */
    internal fun showsProgressBar(context: Context, style: Style, variant: Variant): Boolean {
        if (!WidgetPrefs.showProgress(context)) return false
        if (style != Style.M3) return true
        val twoRows = variant.heightDp >= 120f
        val design = M3Design.resolve(WidgetPrefs.m3Design(context), variant.widthDp, twoRows)
        if (M3Design.isFullCover(design)) return false
        if (twoRows && (design == M3Design.CIRCLE || design == M3Design.VINYL)) return false
        if (RemoteConfigApplier.widgetPresetSupported(design)) {
            val preset = RemoteConfigApplier.widgetPreset(
                context, WidgetPrefs.remoteWidgetPreset(context)
            )
            if (preset != null && !preset.components.progress) return false
        }
        return true
    }

    /**
     * v3.3.4 (1-3): バーの「塗られている幅（px）」。[progressStrip] と同じ寸法で計算する。
     * この値が前回送信時と変わらないなら、見た目も変わらないので送信を省く。
     */
    internal fun barFillPx(widthDp: Float, fraction: Float, scale: Float, insetDp: Float): Int {
        val w = (widthDp * scale).toInt().coerceAtLeast(8)
        val inset = insetDp * scale
        val barWidth = (w - inset * 2f).coerceAtLeast(0f)
        return (barWidth * fraction.coerceIn(0f, 1f)).roundToInt()
    }

    /**
     * v3.3.4 (1-3): バーだけの更新を送る最小間隔（ms）。
     *
     * 曲長（ms）÷ バーの幅（px）で「1px 動くのにかかる時間」を求め、1秒〜5秒に丸める。
     * 長い曲でも 1 秒ごとに同じ絵を送り続けない。
     */
    internal fun barSendIntervalMs(
        durationMs: Long,
        widthDp: Float,
        scale: Float,
        insetDp: Float
    ): Long {
        if (durationMs <= 0L) return ProgressSync.TICK_MS
        val w = (widthDp * scale).toInt().coerceAtLeast(8)
        val barPx = (w - insetDp * scale * 2f).coerceAtLeast(1f)
        val msPerPixel = durationMs.toDouble() / barPx.toDouble()
        return msPerPixel.roundToLong().coerceIn(ProgressSync.TICK_MS, MAX_BAR_SEND_INTERVAL_MS)
    }

    /** バーの状態キー（送信済みの見た目と比べるための文字列）。 */
    private fun barStateKey(
        context: Context,
        style: Style,
        variant: Variant,
        fraction: Float
    ): String {
        val m3 = style == Style.M3
        val scale = progressScale(context)
        val inset = progressInsetDp(containerRadiusDp(context, variant, m3))
        val px = barFillPx(variant.widthDp, fraction, scale, inset)
        return "${style.name}:${variant.widthDp.toInt()}:$px"
    }

    /** v3.3.4 (1-5): 1つの RemoteViews に同梱された Bitmap の概算バイト数（デバッグ用）。 */
    private fun estimateRemoteViewsBytes(views: RemoteViews): Long {
        var total = 0L
        try {
            val actionsField = RemoteViews::class.java.getDeclaredField("mActions")
            actionsField.isAccessible = true
            val actions = actionsField.get(views) as? List<*> ?: return 0L
            for (action in actions) {
                if (action == null) continue
                val bitmapField = try {
                    action.javaClass.getDeclaredField("mBitmap")
                } catch (e: NoSuchFieldException) {
                    continue
                }
                bitmapField.isAccessible = true
                val bmp = bitmapField.get(action) as? Bitmap ?: continue
                total += bmp.rowBytes.toLong() * bmp.height
            }
        } catch (t: Throwable) {
            // リフレクションの形が違う OS でも落とさない。
            return total
        }
        return total
    }

    /** そのウィジェットの枠の角丸（dp）。M3 は設定の枠、One UI はカプセル/カード。 */
    internal fun containerRadiusDp(context: Context, variant: Variant, m3: Boolean): Float {
        val twoRows = variant.heightDp >= 120f
        if (!m3) return if (variant.capsule) variant.heightDp / 2f else TWO_ROW_RADIUS_DP
        return when (WidgetPrefs.m3Container(context)) {
            M3Style.CONTAINER_PILL -> if (twoRows) 44f else variant.heightDp / 2f
            M3Style.CONTAINER_SQUARE -> 12f
            else -> 28f
        }
    }

    /**
     * v3.2-bate8: One UI のフチ線を描くか。
     *
     * 「質感 = ガラス」かつ「フチ線 ON」のときだけ true。フラットに切り替えたら
     * フチ線の設定値（既定 ON）が残っていても描かない。ジャケ写ぼかしの背景は
     * 写真の上にガラス層を重ねるので、そこでもこの判定を通す（フチが残るバグ）。
     */
    internal fun oneUiRimEnabled(context: Context): Boolean =
        WidgetPrefs.oneUiTexture(context) == GlassStyle.TEXTURE_GLASS &&
            WidgetPrefs.glassRim(context)

    /** v3.1.3 移植: いま新しい版があるか（保存値と今の版を比べる）。失敗しても落とさない。 */
    private fun hasUpdateNow(context: Context): Boolean = try {
        UpdateState.hasUpdate(context)
    } catch (t: Throwable) {
        false
    }

    /**
     * v3.1.3 移植: 右上の「更新あり」ドット。更新が無いときは GONE（タップも受けない）。
     */
    private fun bindUpdateDot(context: Context, views: RemoteViews, visible: Boolean) {
        views.setViewVisibility(
            R.id.widget_update_dot,
            if (visible) View.VISIBLE else View.GONE
        )
        if (!visible) return
        updateCheckIntent(context)?.let {
            views.setOnClickPendingIntent(R.id.widget_update_dot, it)
        }
    }

    /**
     * v3.1.3 移植: 更新ドットをタップしたときに開く、アプリの更新確認ダイアログ。
     * リリースページを直接ブラウザで開いてもよいが、アプリ側なら新しい版の内容と
     * 「GitHub を開く」がその場で読める。
     */
    private fun updateCheckIntent(context: Context): PendingIntent? {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(MainActivity.EXTRA_OPEN_UPDATE, true)
        return activityIntent(context, intent, RC_UPDATE)
    }

    /**
     * 再生/停止・前へ・次へボタンのタップ。
     *
     * v3.3.4（ユーザー決定）: Galaxy Android 16 の実機で、中継 Activity 方式
     * （v3.3.3）だと操作ボタンが全て無反応になった。そのため通常は
     * `PendingIntent.getBroadcast([MediaActionReceiver])` ＋
     * `Intent.FLAG_RECEIVER_FOREGROUND` に戻す。
     * 中継 Activity（[MediaActionActivity]）は `useRelay = true` のときだけ使う
     * 保険・検証用として残す。
     */
    internal fun actionIntent(
        context: Context,
        action: String,
        requestCode: Int,
        /**
         * v3.3.4: 中継 Activity（[MediaActionActivity]）経由にするか。
         *
         * Galaxy Android 16 の実機で中継 Activity 方式だとボタンが全て無反応に
         * なったため、**通常は false**（ブロードキャスト＋FLAG_RECEIVER_FOREGROUND）。
         * 中継 Activity は保険・検証用として残し、ここを true にしたときだけ使う。
         */
        useRelay: Boolean = false
    ): PendingIntent {
        if (useRelay) {
            val relay = try {
                PendingIntent.getActivity(
                    context,
                    requestCode,
                    MediaActionActivity.intent(context, action),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            } catch (t: Throwable) {
                null
            }
            if (relay != null) return relay
        }
        // v3.3.4: 全機種標準。Android 17 以降の制限を受けにくいよう
        // FLAG_RECEIVER_FOREGROUND を付け、MediaActionReceiver で直接実行する。
        val intent = Intent(context, MediaActionReceiver::class.java)
            .setAction(action)
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /**
     * Tapping the artwork / title / empty area opens the app that is actually
     * playing (Apple Music, Spotify, Amazon Music or LINE MUSIC).
     *
     * v3.3-beta4: 起動の道順は [PlayerLaunch] にまとめた。
     *  - ランチャーの Intent（標準 10 アプリは今までと同じ）
     *  - API 33+ でパッケージが見えないとき（外部設定で追加したアプリ）は、
     *    透明な起動役 [PlayerOpenActivity] 経由で `getLaunchIntentSenderForPackage`
     *  - セッションの `sessionActivity`
     *  - Play ストア（未インストールのときだけ）
     *
     * v3.3-beta4: 設定で OFF にしたアプリは開かない（「外部設定で有効化されて
     * いるアプリのみ起動」）。
     *
     * v3.3-beta5: OFF のときに `sessionActivity` を返していたのをやめた（指示書 1-1）。
     * ON のアプリの `sessionActivity` は「同じアプリの画面」だが、OFF のアプリでも
     * セッションが残っていれば開けてしまい、設定を無視してしまう。OFF のときは
     * ランチャー・IntentSender・sessionActivity・ストアの **どれも使わない**。
     */
    private fun openIntent(context: Context): PendingIntent? {
        val packageName = NowPlaying.packageName
        if (!WidgetPrefs.isPlayerEnabled(context, packageName)) {
            // ユーザーが OFF にしたアプリは、どの道でも開かない（何もしない）。
            return null
        }
        return PlayerLaunch.clickIntent(context, packageName)
    }

    private fun activityIntent(
        context: Context,
        intent: Intent,
        requestCode: Int = RC_OPEN
    ): PendingIntent? {
        return try {
            PendingIntent.getActivity(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Center-crops the cover into the shape the user picked: a circle for One UI,
     * and 丸 / 角丸 / スクエア / スカラップ for Material 3.
     */
    @Synchronized
    internal fun shaped(source: Bitmap, shape: String, px: Int = ART_SIZE_PX): Bitmap {
        val size = px.coerceIn(96, ART_SIZE_PX)
        if (cachedArt != null && cachedSource === source && cachedShape == shape && cachedPx == size) {
            cachedArt?.let { if (it.width == size) return it }
        }
        val output = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)

        // v3.3.3: 幅・高さが 0 の Bitmap でも 0 除算で落ちないようにする。
        val scale = size.toFloat() / min(source.width, source.height).coerceAtLeast(1).toFloat()
        val matrix = Matrix().apply {
            setScale(scale, scale)
            postTranslate(
                (size - source.width * scale) / 2f,
                (size - source.height * scale) / 2f
            )
        }
        shader.setLocalMatrix(matrix)
        paint.shader = shader
        Shapes.drawShape(canvas, shape, RectF(0f, 0f, size.toFloat(), size.toFloat()), paint)

        cachedSource = source
        cachedShape = shape
        cachedPx = size
        cachedArt = output
        return output
    }
}

/**
 * v3.3.4 (監査 P1): appWidgetId ごとに世代を数える。
 *
 * 連続リサイズで「同じウィジェットの最新の options だけ」を処理し、
 * 別 ID のウィジェットの更新を巻き込まない（以前はプロバイダ全体で1本だった）。
 */
internal class PerWidgetGeneration {
    private val generations = ConcurrentHashMap<Int, AtomicLong>()

    /** この appWidgetId の世代を1つ進めて返す。 */
    fun next(appWidgetId: Int): Long =
        generations.getOrPut(appWidgetId) { AtomicLong(0L) }.incrementAndGet()

    /** [generation] がこの appWidgetId の最新の世代か。 */
    fun isCurrent(appWidgetId: Int, generation: Long): Boolean =
        generations[appWidgetId]?.get() == generation

    /** テスト用: 記録を空にする。 */
    fun clearForTest() {
        generations.clear()
    }
}
