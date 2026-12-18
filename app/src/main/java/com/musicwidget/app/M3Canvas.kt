package com.musicwidget.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * v3.1-beta1: 新しい Material 3 スタイルを1枚のビットマップに描く。
 *
 * RemoteViews はレイアウトの組み合わせでしか見た目を作れないので、レコード・
 * 円形のような「重なり」や「ウィジェット自体が円」は XML では作れない。
 * （v3.1-beta6 で斜めピルを削除したので、回転を使うスタイルはもう無い。）
 * そこで **ウィジェット全面を Bitmap に描き、その上に透明なクリック領域を
 * 置く** 方式にした（本番もプレビューも同じ [render] を通るので見た目が一致する）。
 *
 *  - [render] : 1枚のビットマップ（寸法 = widthDp × scale）
 *  - [hits]   : ⏮ ▶ ⏭ の当たり判定（dp・レイアウト側が padding で切り抜く）
 *  - [geometry] が両方の唯一の寸法ソースなので、絵とタップ位置がずれない。
 *
 * v3.1-beta3（2026-11-29 の実機スクショ8枚を受けて）:
 *  - **背景**: 新スタイルはどれも「ジャケ写の色」で塗る。これまでは
 *    ジャケ写から作った「深い面」（v=0.20）をそのまま敷いていたので、6種すべてが
 *    暗い紺色に見えていた。いまは [AlbumColors.Vivid] の鮮やかな色で
 *    2色グラデ・淡いカード・濃いカードを作り、ぼかし系は必ずジャケ写をぼかす。
 *  - **文字**: 曲名は「実際に測った幅」から文字サイズを決める（[fitTextSize]）ので、
 *    `ダンスホール` が `ダンス…` に切れない。
 *  - **レコード**: 溝と光沢のある盤＋トーンアーム。
 *  - **円形 / ぼかし**: 曲名がジャケ写に被らない配置に作り直した。
 *
 * v3.1-beta6（2026-12-01 の実機スクショ6枚を受けて）:
 *  - **円形**: 真円の中でジャケ写・曲名・操作を段に分けて「でっっっかく」。
 *  - **レコード**: 盤とボタンを大きくし、トーンアームの軸を枠の内側へ。
 *  - **斜めピル**: 完全削除（[M3Design] の `diagonal` は標準に読み替え）。
 *
 * 進み具合のバーだけは毎秒差し替えるため、ここには描かず別レイヤー
 * （[progressStrip]）にした。
 */
object M3Canvas {

    const val ACTION_PREV = 0
    const val ACTION_TOGGLE = 1
    const val ACTION_NEXT = 2

    /** v3.1.3 移植: 右上の「更新あり」ドット（タップで更新の確認ダイアログ）。 */
    const val ACTION_UPDATE = 3

    /** 更新ドットの直径（dp）。 */
    internal const val UPDATE_DOT_DP = 22f

    /** ドットの白フチ（dp）。 */
    internal const val UPDATE_DOT_RING_DP = 2f

    internal const val UPDATE_DOT_COLOR = 0xFFFF3B30.toInt()
    internal const val UPDATE_DOT_RING = 0xFFFFFFFF.toInt()

    /** ドットのタップ範囲の一辺（dp。22dp の丸は指には小さいので広げる）。 */
    internal const val UPDATE_HIT_DP = 40f

    /** 描画に使う入力（プレビューと本番で同じものを作る）。 */
    class Inputs(
        val design: String,
        val widthDp: Float,
        val heightDp: Float,
        val twoRows: Boolean,
        val palette: M3Style.Palette,
        val bgSource: String,
        val manualColor: Int,
        val container: String,
        val artShape: String,
        val buttonShape: String,
        val art: Bitmap?,
        val title: String,
        val artist: String,
        val showArtist: Boolean,
        val playing: Boolean,
        val saturation: Float,
        /** v3.2: 設定の文字色（null = 背景から自動）。 */
        val inkOverride: Int? = null,
        /** v3.2: 歌詞（現在の行・次の行）。キャンバスでは曲名の下に1〜2行。 */
        val lyricNow: String = "",
        val lyricNext: String = "",
        /** v3.1.3 移植: 新しい版があるか（右上の赤いドット）。 */
        val updateAvailable: Boolean = false
    ) {
        val isOneRow: Boolean get() = !twoRows || widthDp / heightDp > 2.4f
    }

    /** dp 座標のクリック領域。 */
    class Hit(val action: Int, val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
    }

    /** 1スタイルぶんの寸法（dp）。描画とタップ位置の両方がこれを見る。 */
    private class Geo(
        val art: RectF,
        val artCircle: Boolean,
        val title: RectF,
        val titleSize: Float,
        val titleAlign: Int,
        /** 曲名の行数（1 または 2。1×2 だけ2行）。 */
        val titleLines: Int = 1,
        val artist: RectF?,
        val artistSize: Float,
        val play: RectF,
        val playShape: String,
        val prev: RectF,
        val next: RectF,
        /** 背景が濃い（白文字）か。 */
        val lightText: Boolean = false
    )

    private const val ALIGN_LEFT = 0
    private const val ALIGN_CENTER = 1

    /** 背景の種類（bgSource とスタイルから決まる、実際に塗る面）。 */
    private const val BG_BLUR = "bg-blur"
    private const val BG_TWOTONE = "bg-twotone"
    private const val BG_PALE = "bg-pale"
    private const val BG_DEEP = "bg-deep"

    /** v3.1-beta4: 何も塗らない（壁紙が透ける）。レコード・円形の既定。 */
    private const val BG_NONE = "bg-none"

    /**
     * v3.1-beta11: すりガラスのぼかし（本人の「ぼかしを弱めに、ジャケ写の色彩と
     * ディテールが残るように」）。
     *
     * beta10 は芯 22px・半径 12 の強いぼかしで、外側の円がほぼ均一な色の壁に
     * なっていた。いまは「ぼかし V1」に近い細かさ（芯 72px・半径 5）にして、
     * ジャケ写の色の塊と大きめの形が読める弱さにしている。外側の円と内側の丸
     * ジャケが別の絵に見えないよう、彩度・明るさは元のジャケ写のまま。
     */
    internal const val FROST_SOURCE_PX = 72
    internal const val FROST_RADIUS = 5

    /**
     * 円形（下部ぼかし）用の、強めのぼかし（beta10 と同じ値）。
     *
     * このスタイルは円の上半分がシャープなジャケ写で、下半分だけがすりガラス。
     * 弱いぼかしにすると、切り替わる横一直線がはっきり見えてしまうので、
     * 下半分は溶けて見える強さのままにする。
     */
    private const val CIRCLE_FROST_SOURCE_PX = 22
    private const val CIRCLE_FROST_RADIUS = 12

    /**
     * v3.1: 円形 2（旧・円形（丸ジャケ））の寸法。参考画像
     * `downloads/ideas/circle_v2_final2.png` の比率に合わせる。
     *
     *  - 外円はセルいっぱい（四角いカードは描かない。参考画像の外側のカードは
     *    プレビュー用の背景なので、円はセルの短辺いっぱいにする）
     *  - 内側の丸ジャケは外円の直径の 57%（画像の約 60% から、リングと文字・
     *    ボタンが重ならないぶんだけ詰めた値）
     *  - ジャケ写の上は外円の上縁から 9%r 空ける（画像の「上の隙間確保」）
     *  - 外周の進捗リングは、丸ジャケの外側 2.4dp に 2.2dp の線で描く
     *  - ボタンは ▶ 0.33r / ⏮ ⏭ 0.22r / すき間 0.09r で、円の下縁の少し上
     */
    internal const val CIRCLE_ART_RADIUS_RATIO = 1.0f
    internal const val CIRCLE_ART_ART_RATIO = 0.57f
    private const val CIRCLE_ART_TOP_GAP_RATIO = 0.09f
    internal const val CIRCLE_ART_RING_GAP_DP = 2.4f
    internal const val CIRCLE_ART_RING_STROKE_DP = 2.2f

    // ---------------------------------------------------------------- public --

    fun render(context: Context, i: Inputs, scale: Float): Bitmap {
        // v3.3.3: 極端な寸法・倍率でも巨大な Bitmap を作らないよう上限を設ける
        // （[RemoteWidgetEngine.MAX_PX] と同じ 1080px）。
        val wPx = (i.widthDp * scale).roundToInt().coerceIn(8, RemoteWidgetEngine.MAX_PX)
        val hPx = (i.heightDp * scale).roundToInt().coerceIn(8, RemoteWidgetEngine.MAX_PX)
        val output = Bitmap.createBitmap(wPx, hPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val geo = geometry(i)
        val design = M3Design.normalize(i.design)
        // 円形と円形（丸ジャケ）は 2×2（正方形）のときだけ。1×X では普通の1行
        // レイアウトで描く。
        val circular = (design == M3Design.CIRCLE || design == M3Design.CIRCLE_ART) && !i.isOneRow
        canvas.save()
        if (circular) {
            // 円形はウィジェット自体が円（四角いカードは描かない）。
            val r = min(wPx, hPx) / 2f
            canvas.clipPath(Path().apply {
                addCircle(wPx / 2f, hPx / 2f, r, Path.Direction.CW)
            })
        } else {
            val radius = containerRadiusDp(i) * scale
            canvas.clipPath(Path().apply {
                addRoundRect(RectF(0f, 0f, wPx.toFloat(), hPx.toFloat()), radius, radius, Path.Direction.CW)
            })
        }
        val w = wPx.toFloat()
        val h = hPx.toFloat()
        drawBackdrop(canvas, context, i, scale, w, h)
        val ink = inkFor(i)
        when (design) {
            M3Design.VINYL -> drawVinyl(canvas, context, i, scale, i.widthDp, i.heightDp)
            M3Design.CIRCLE -> {
                if (circular) {
                    // 上はジャケ写のまま、下へ行くほどすりガラスに溶ける。
                    drawFrostedCircle(canvas, i, w, h)
                    drawArtMeltingIntoFrost(canvas, i, geo, scale, h)
                    drawCircleFrostFinish(canvas, w, h)
                } else {
                    drawArt(canvas, i, geo, scale)
                }
                drawTexts(canvas, i, geo, scale, ink)
                drawButtons(canvas, context, i, geo, scale, ink)
            }
            M3Design.CIRCLE_ART -> {
                // v3.1: ぼかし背景円 → 暗いスクリム → 丸ジャケ → 文字下の沈み、
                // の順。スクリムは背景にだけ乗せ、丸ジャケの色は沈めない。
                if (circular) drawFrostedCircle(canvas, i, w, h)
                if (circular) drawCircleArtScrim(canvas, w, h, circleArtRadius(w, h))
                if (circular) drawArtShadow(canvas, geo, scale)
                drawArt(canvas, i, geo, scale)
                if (circular) drawCircleArtTextScrim(canvas, i, geo, w, h)
                drawTexts(canvas, i, geo, scale, ink)
                drawButtons(canvas, context, i, geo, scale, ink)
            }
            else -> {
                drawArt(canvas, i, geo, scale)
                drawTexts(canvas, i, geo, scale, ink)
                drawButtons(canvas, context, i, geo, scale, ink)
            }
        }
        canvas.restore()
        // v3.1.3 移植: 更新ありのドットは、円・盤の右上に載せる。
        if (i.updateAvailable) drawUpdateDot(canvas, i, scale)
        return output
    }

    /**
     * v3.2-bate3: キャンバスの絵は `fitCenter` で置かれる。実際のセルが設計サイズと
     * 違うと、絵は縦横同じ倍率で縮み、余った側にレターボックスができる。
     * 当たり判定の矩形を、セル座標の「左・上・右・下の余白（dp）」に直す。
     *
     * セルが設計と同じなら、これまでどおりの値になる。
     */
    internal fun hitInsetsDp(
        hit: Hit,
        designWidthDp: Float,
        designHeightDp: Float,
        cellWidthDp: Float,
        cellHeightDp: Float
    ): FloatArray {
        val dw = designWidthDp.coerceAtLeast(1f)
        val dh = designHeightDp.coerceAtLeast(1f)
        val cw = cellWidthDp.coerceAtLeast(1f)
        val ch = cellHeightDp.coerceAtLeast(1f)
        val scale = min(cw / dw, ch / dh)
        val offsetX = (cw - dw * scale) / 2f
        val offsetY = (ch - dh * scale) / 2f
        return floatArrayOf(
            (offsetX + hit.left * scale).coerceAtLeast(0f),
            (offsetY + hit.top * scale).coerceAtLeast(0f),
            (cw - (offsetX + hit.right * scale)).coerceAtLeast(0f),
            (ch - (offsetY + hit.bottom * scale)).coerceAtLeast(0f)
        )
    }

    /** ⏮ ▶ ⏭（＋更新ありドット）の当たり判定（dp）。 */
    fun hits(i: Inputs): List<Hit> {
        val g = geometry(i)
        fun hit(action: Int, r: RectF) = Hit(action, r.left, r.top, r.right, r.bottom)
        val controls = listOf(
            hit(ACTION_PREV, g.prev),
            hit(ACTION_TOGGLE, g.play),
            hit(ACTION_NEXT, g.next)
        )
        val dot = updateDotRect(i) ?: return controls
        return controls + hit(ACTION_UPDATE, dot)
    }

    /**
     * v3.1.3 移植: 更新ドットの中心（dp）。円・盤の右上の縁から少し内側。
     */
    private fun updateDotCenter(i: Inputs): Pair<Float, Float>? {
        if (i.isOneRow) return null
        val w = i.widthDp
        val h = i.heightDp
        val corner = UPDATE_DOT_DP / 2f * 1.4143f
        return when (M3Design.normalize(i.design)) {
            M3Design.CIRCLE, M3Design.CIRCLE_ART -> {
                val r = min(w, h) / 2f
                val d = (r - corner - 2f).coerceAtLeast(UPDATE_DOT_DP)
                (w / 2f + d * 0.7071f) to (h / 2f - d * 0.7071f)
            }
            M3Design.VINYL -> {
                val discR = min(w, h) * 0.45f
                val d = (discR - corner - 2f).coerceAtLeast(UPDATE_DOT_DP)
                (w * 0.50f + d * 0.966f) to (h * 0.445f - d * 0.259f)
            }
            else -> null
        }
    }

    /** ドットのタップ範囲（dp）。指で押しやすいよう 40dp まで広げる。 */
    internal fun updateDotRect(i: Inputs): RectF? {
        val center = updateDotCenter(i) ?: return null
        val half = maxOf(UPDATE_DOT_DP, UPDATE_HIT_DP) / 2f
        return RectF(
            (center.first - half).coerceAtLeast(0f),
            (center.second - half).coerceAtLeast(0f),
            (center.first + half).coerceAtMost(i.widthDp),
            (center.second + half).coerceAtMost(i.heightDp)
        )
    }

    /** 白い円の上に赤い円を重ねる（drawable/widget_update_dot.xml と同じ）。 */
    private fun drawUpdateDot(canvas: Canvas, i: Inputs, scale: Float) {
        val center = updateDotCenter(i) ?: return
        val cx = center.first * scale
        val cy = center.second * scale
        val r = UPDATE_DOT_DP / 2f * scale
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = UPDATE_DOT_RING
        canvas.drawCircle(cx, cy, r, paint)
        paint.color = UPDATE_DOT_COLOR
        canvas.drawCircle(cx, cy, (r - UPDATE_DOT_RING_DP * scale).coerceAtLeast(1f), paint)
    }

    /**
     * v3.1: 円形 2 の外周プログレスリング（丸ジャケのまわりの円弧）。
     *
     * 透明な1枚に「薄いトラック円＋白い進捗弧」だけを描く。ウィジェットの
     * `widget_progress` に毎秒差し替えるので、曲の進みに合わせて弧が伸びる。
     * 12時の位置から時計回り。位置が分からないとき（[fraction] < 0）は描かない。
     */
    fun progressRing(i: Inputs, fraction: Float, scale: Float): Bitmap {
        val wPx = (i.widthDp * scale).roundToInt().coerceIn(8, RemoteWidgetEngine.MAX_PX)
        val hPx = (i.heightDp * scale).roundToInt().coerceIn(8, RemoteWidgetEngine.MAX_PX)
        val output = Bitmap.createBitmap(wPx, hPx, Bitmap.Config.ARGB_8888)
        val c = Canvas(output)
        val art = scaled(geometry(i).art, scale)
        val stroke = CIRCLE_ART_RING_STROKE_DP * scale
        val radius = art.width() / 2f +
            (CIRCLE_ART_RING_GAP_DP + CIRCLE_ART_RING_STROKE_DP / 2f) * scale
        val cx = art.centerX()
        val cy = art.centerY()
        c.drawCircle(cx, cy, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = stroke
            color = 0x40FFFFFF
        })
        val f = fraction.coerceIn(0f, 1f)
        if (f > 0f) {
            c.drawArc(
                RectF(cx - radius, cy - radius, cx + radius, cy + radius),
                -90f, 360f * f, false,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = stroke
                    strokeCap = Paint.Cap.ROUND
                    color = 0xFFF4F5F8.toInt()
                }
            )
        }
        return output
    }

    /** 背景の上に置く文字・アイコンの色。 */
    fun inkColor(i: Inputs): Int = inkFor(i)

    /** 開発用: 各パーツの矩形（プレビューで重なりを点検する）。 */
    internal fun debugRects(i: Inputs): List<Pair<String, RectF>> {
        val g = geometry(i)
        return listOfNotNull(
            "art" to g.art,
            "title" to g.title,
            "artist" to (g.artist ?: RectF()),
            "play" to g.play,
            "prev" to g.prev,
            "next" to g.next
        )
    }

    /**
     * v3.2-bate3: 面のビットマップの解像度。
     *
     * 以前は `2f` 固定だったため、2×4（340dp）で長辺 680px の絵を6サイズ分
     * 作っていた（1枚 1.8MB）。長辺 520px に収め、2倍を上限にする。
     */
    internal fun surfaceScale(widthDp: Float, heightDp: Float): Float {
        val longest = maxOf(widthDp, heightDp).coerceAtLeast(1f)
        return min(2f, 520f / longest).coerceAtLeast(1f)
    }

    /** 同じ入力なら作り直さない [surfaceBitmap]（入力ハッシュのキャッシュ）。 */
    fun surfaceBitmapCached(context: Context, i: Inputs, scale: Float): Bitmap {
        val key = "S|" + cacheKey(i, scale)
        synchronized(surfaceCache) { surfaceCache[key]?.let { return it } }
        val fresh = surfaceBitmap(context, i, scale)
        synchronized(surfaceCache) { surfaceCache[key] = fresh }
        return fresh
    }

    private val surfaceCache = object : LinkedHashMap<String, Bitmap>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>): Boolean =
            size > 4
    }

    /**
     * v3.3-beta2: 外部設定を更新したとき・OFF にしたときに、面のビットマップを
     * 捨てる（古い色・背景が残らないように）。
     */
    fun clearSurfaceCache() {
        synchronized(surfaceCache) { surfaceCache.clear() }
        synchronized(cache) { cache.clear() }
    }

    /**
     * 背景（面）だけの1枚。標準レイアウトで背景色ソース（ぼかし / 2色 / 手動）を
     * 選んだときに widget_bg_image へ貼る。
     */
    fun surfaceBitmap(context: Context, i: Inputs, scale: Float): Bitmap {
        val wPx = (i.widthDp * scale).roundToInt().coerceIn(8, RemoteWidgetEngine.MAX_PX)
        val hPx = (i.heightDp * scale).roundToInt().coerceIn(8, RemoteWidgetEngine.MAX_PX)
        val output = Bitmap.createBitmap(wPx, hPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        // v3.3-beta2: 面も「いま選んでいる M3 の枠の形」で切り抜く。
        //
        // 以前はここが常に 28dp の角丸矩形で、形（スクワークル・円・星…）を
        // 選んでも「ジャケットぼかし」などの背景では枠の形が効かず、暗い角丸の
        // カードに見えていた。旧コンテナ（card / pill / square）だけは、
        // drawable と同じ角丸を維持する。
        val shapePath = if (M3Style.isLegacyContainer(i.container)) {
            val radius = containerRadiusDp(i) * scale
            Path().apply {
                addRoundRect(
                    RectF(0f, 0f, wPx.toFloat(), hPx.toFloat()),
                    radius, radius, Path.Direction.CW
                )
            }
        } else {
            // v3.3-beta3: 形の枠は、枠（containerSurface）と同じ当てはめにする。
            // [WidgetShapes.framePath] は、横長・縦長のセルで等比の形を
            // スタジアム（短辺のキャップ＋伸ばした真ん中）にするので、
            // 円が楕円に引き伸ばされない。背景と枠の輪郭も 1dp もずれない。
            WidgetShapes.framePath(
                M3Style.containerShape(i.container),
                RectF(0f, 0f, wPx.toFloat(), hPx.toFloat())
            )
        }
        canvas.save()
        canvas.clipPath(shapePath)
        drawBackdrop(canvas, context, i, scale, wPx.toFloat(), hPx.toFloat())
        canvas.restore()
        return output
    }

    /**
     * 同じ内容なら作り直さないキャッシュ付きの [render]。
     * 1秒ごとの再生バー更新や曲送りのたびに 6サイズ分を描き直さないためのもの。
     */
    private val cache = object : LinkedHashMap<String, Bitmap>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>): Boolean =
            size > 6
    }
    fun renderCached(context: Context, i: Inputs, scale: Float): Bitmap {
        val key = cacheKey(i, scale)
        synchronized(cache) { cache[key]?.let { return it } }
        val fresh = render(context, i, scale)
        synchronized(cache) { cache[key] = fresh }
        return fresh
    }

    private fun cacheKey(i: Inputs, scale: Float): String = buildString {
        append(i.design).append('|').append(i.widthDp).append('x').append(i.heightDp)
        append('|').append(i.palette.surface).append(i.palette.onSurface)
        append(i.palette.accent).append(i.palette.alt).append(i.palette.onAccent)
        append('|').append(i.bgSource).append(i.manualColor)
        append('|').append(i.container).append(i.artShape).append(i.buttonShape)
        append('|').append(System.identityHashCode(i.art))
        append('|').append(i.title).append('|').append(i.artist).append(i.showArtist)
        append('|').append(i.playing).append('|').append(i.saturation).append('|').append(scale)
        // v3.2: 文字色の強制と歌詞もキャッシュキーに含める。
        append('|').append(i.inkOverride).append('|').append(i.lyricNow).append('|').append(i.lyricNext)
        // v3.3.4 (2-1/4): 更新ありドットもキャッシュに含める。以前は同じ曲のまま
        // 更新が見つかっても、キャッシュから古い（ドットなしの）絵が返っていた。
        append('|').append(i.updateAvailable)
    }

    /**
     * コンテナ（枠）の角丸（dp）。XML の drawable（widget_bg_m3_pill /
     * widget_bg_m3_pill_2row）と同じ値にしておくこと。
     *
     * v3.1-beta6: 2行のカプセルは 44dp（1行は高さの半分の全カプセル）。
     * 以前は 2行でも高さ半分（82.5dp）で切り抜いていたため、レコードの
     * トーンアームの軸が実際の枠より内側で欠けていた。
     */
    fun containerRadiusDp(i: Inputs): Float = when (i.container) {
        M3Style.CONTAINER_PILL -> if (i.twoRows) 44f else min(i.heightDp, i.widthDp) / 2f
        M3Style.CONTAINER_SQUARE -> 12f
        else -> 28f
    }

    // -------------------------------------------------------------- geometry --

    private fun geometry(i: Inputs): Geo {
        val w = i.widthDp
        val h = i.heightDp
        return when (M3Design.normalize(i.design)) {
            M3Design.VINYL -> vinylGeometry(i, w, h)
            M3Design.BLUR1 -> blur1Geometry(i, w, h)
            M3Design.TWOTONE -> twotoneGeometry(i, w, h)
            M3Design.CIRCLE -> circleGeometry(i, w, h)
            M3Design.CIRCLE_ART -> circleArtGeometry(i, w, h)
            else -> classicGeometry(i, w, h)
        }
    }

    /**
     * v3.2-bate3: 曲名（＋アーティスト名）の下、ボタンの上に残っている高さ（dp）。
     * 歌詞はここが 8dp 以上あるときだけ描かれる（[drawTexts]）。テストと診断用。
     */
    internal fun lyricRoomDp(i: Inputs): Float {
        val g = geometry(i)
        val top = (g.artist?.bottom ?: g.title.bottom) + 2f
        return g.play.top - 1f - top
    }

    // ---- shared 1-row skeleton -------------------------------------------------

    /**
     * 1行の共通骨格（v3.1-beta4 で組み直し）:
     *  左   : ジャケ写
     *  右上 : 曲名（欄いっぱい。狭い 1×2 は2行）
     *  左下 : アーティスト名
     *  右下 : ⏮ ▶ ⏭（▶ を大きめに・右寄せ）
     *
     * これまでは「曲名が上・操作列が全幅で均等割り」だったので、標準では
     * 中央に ▶ が浮き、ぼかし V1 / 2色背景では右下の隅に小さなボタンが
     * 押し込まれて中央が空いていた。曲名・アーティスト・操作を1列に並べ、
     * 操作は右に寄せる。
     */
    private fun oneRowGeo(i: Inputs, w: Float, h: Float, artCircle: Boolean): Geo {
        val narrow = w < 215f
        val pad = if (narrow) 7f else 8f
        val artSize = if (narrow) {
            44f
        } else {
            min(h - pad * 2f, if (w < 300f) 52f else 56f)
        }
        // カプセルは端が半円なので、ジャケ写を少し内側に入れる（角で削られない）。
        val leftExtra = if (i.container == M3Style.CONTAINER_PILL) 5f else 0f
        val art = RectF(pad + leftExtra, (h - artSize) / 2f,
            pad + leftExtra + artSize, (h + artSize) / 2f)
        val textL = art.right + if (narrow) 8f else 10f
        // 右下は角が丸いので、ボタンが角で削られないよう少し持ち上げて内側に寄せる
        // （カプセルは半径が大きいのでさらに 4dp 上げる）。
        val pill = i.container == M3Style.CONTAINER_PILL
        val lift = if (pill) 10f else 6f
        val textR = w - pad - (if (pill) 6f else 2f)
        val columnW = (textR - textL).coerceAtLeast(20f)
        val playD = if (narrow) 28f else if (w < 300f) 32f else 34f
        val skipD = playD * 0.72f
        val gap = if (narrow) 3f else 5f
        val bottom = h - pad - lift
        val play = RectF(textR - playD, bottom - playD, textR, bottom)
        val next = RectF(
            play.left - gap - skipD, play.centerY() - skipD / 2f,
            play.left - gap, play.centerY() + skipD / 2f
        )
        val prev = RectF(next.left - gap - skipD, next.top, next.left - gap, next.bottom)

        // 曲名は操作列の上まで。狭い 1×2 だけ2行にする（1行だと極端に切れる）。
        val lines = if (narrow) 2 else 1
        val titleArea = (play.top - 2f - pad).coerceAtLeast(12f)
        val titleSize = fitTextSize(
            i.title,
            columnW,
            maxSize = min(titleArea / (lines * 1.18f), h * 0.30f).coerceAtLeast(10f),
            minSize = 9.5f,
            lines = lines
        )
        val title = RectF(textL, pad, textR, pad + titleSize * 1.18f * lines)

        // アーティスト名は左下（操作列の左隣）。狭い 1×2 では入らないので出さない。
        val artistW = prev.left - 8f - textL
        val artistSize = (h * 0.145f).coerceIn(8.5f, 11f)
        val artist = if (!narrow && artistW >= 44f) {
            RectF(
                textL, play.centerY() - artistSize * 0.62f,
                prev.left - 8f, play.centerY() + artistSize * 0.62f
            )
        } else {
            null
        }
        return Geo(
            art = art,
            artCircle = artCircle,
            title = title,
            titleSize = titleSize,
            titleLines = lines,
            titleAlign = ALIGN_LEFT,
            artist = artist,
            artistSize = artistSize,
            play = play,
            playShape = M3Style.BUTTON_CIRCLE,
            prev = prev,
            next = next,
            lightText = true
        )
    }

    /** ぼかし V1: 全面ぼかし＋左に角丸ジャケ＋右上の丸▶＋下の曲名。 */
    private fun blur1Geometry(i: Inputs, w: Float, h: Float): Geo {
        if (i.isOneRow) return oneRowGeo(i, w, h, artCircle = i.artShape == M3Style.ART_CIRCLE)
        return squareGeo(i, w, h, artCircle = i.artShape == M3Style.ART_CIRCLE)
    }

    /**
     * 2×2 の共通骨格（標準 / ぼかし V1 / 2色背景）。v3.1-beta11 で本番 XML
     * （widget_m3_2x2.xml）に合わせた:
     *
     *  左   : ジャケ写（幅から決まる。160dp のセルで 96dp）
     *  右   : ⏮ ▶ ⏭ を縦一列（▶ 52dp、⏮ ⏭ 各 20dp、すき間 2dp）
     *  下   : 全幅の曲名（最大2行、右横にアーティスト名）
     *
     * 本番は XML がそのまま描くが、キャンバス経由のプレビューとタップ位置も
     * 同じ寸法になるよう、ここも同じ数字で組む。
     */
    private fun squareGeo(i: Inputs, w: Float, h: Float, artCircle: Boolean): Geo {
        val pad = 4f
        val gap = 2f
        val playD = min(52f, w * 0.34f)
        val skipD = playD * (20f / 52f)
        val colW = playD
        val artSize = min(w - pad * 2f - gap - colW, h - pad * 2f)
        val artistSize = (h * 0.070f).coerceIn(9f, 12f)
        val titleR = w - pad
        val titleSize = fitTextSize(
            i.title, titleR - pad,
            maxSize = min(h * 0.115f, 20f).coerceAtLeast(11f), minSize = 10.5f, lines = 2
        )
        val artistBottom = h - pad
        val artist = RectF(pad, artistBottom - artistSize * 1.25f, titleR, artistBottom)
        val title = RectF(pad, artist.top - 1f - titleSize * 1.18f * 2f, titleR, artist.top - 1f)
        // 右の縦一列はジャケ写の高さいっぱい。▶ は縦中央。
        val colLeft = w - pad - colW
        val colTop = pad
        val colBottom = colTop + artSize
        val rowCy = (colTop + colBottom) / 2f
        val play = RectF(colLeft, rowCy - playD / 2f, colLeft + colW, rowCy + playD / 2f)
        val prev = RectF(colLeft, colTop, colLeft + colW, colTop + skipD)
        val next = RectF(colLeft, colBottom - skipD, colLeft + colW, colBottom)
        return Geo(
            art = RectF(pad, pad, pad + artSize, pad + artSize),
            artCircle = artCircle,
            title = title,
            titleSize = titleSize,
            titleLines = 2,
            titleAlign = ALIGN_LEFT,
            artist = artist,
            artistSize = artistSize,
            play = play,
            playShape = M3Style.BUTTON_CIRCLE,
            prev = prev,
            next = next,
            lightText = true
        )
    }

    /**
     * 円形フルカード（v3.1-beta8・本人が選んだ案1）。
     *
     *  全体 : ジャケ写を**円いっぱいにフル背景**として敷く（ぼかさない）
     *  下半分: 暗いグラデを重ねる（[drawCircleScrim]）
     *  下     : その上に曲名（表示設定があればアーティスト名も）と大きな ⏮ ▶ ⏭
     *
     * v3.1-beta7 までは「ぼかした円の上に小さめのジャケ写」だったため、
     * ジャケ写と曲名が別々の段に見えていた。案1はジャケ写が主役で、文字と
     * ボタンは写真の上に重ねる。曲名・アーティスト名は円の下側（幅が狭くなる
     * ところ）に収まるよう、ボタン列の幅から逆算した位置に置く。
     */
    private fun circleGeometry(i: Inputs, w: Float, h: Float): Geo {
        if (i.isOneRow) return oneRowGeo(i, w, h, artCircle = true)
        val r = min(w, h) / 2f
        val cx = w / 2f
        val cy = h / 2f
        // ジャケ写は円全体（フル背景）。四角いカードは描かない。
        val art = RectF(cx - r, cy - r, cx + r, cy + r)
        val titleSize = fitTextSize(
            i.title, width = r * 1.55f,
            maxSize = (r * 0.165f).coerceIn(11.5f, 14.5f), minSize = 10.5f
        )
        val artistSize = (r * 0.105f).coerceIn(8.5f, 10.5f)
        val showArtistRow = i.showArtist && i.artist.isNotBlank()
        val titleH = titleSize * 1.18f
        val artistH = if (showArtistRow) artistSize * 1.30f else 0f
        val blockH = titleH + artistH + (if (showArtistRow) 1f else 0f)
        // v3.2-bate3: 歌詞（現在の行・次の行）を曲名の下に出すぶんを先に空ける。
        // 以前はボタンとの間が 0dp になり、drawTexts が歌詞を描かない（room < 8dp）
        // ため「円形 1 で歌詞が出ない」状態だった。
        val hasLyrics = i.lyricNow.isNotBlank()
        val lyricRoom = if (hasLyrics) min(34f, r * 0.44f) else 0f
        // ボタンは円の下縁のすぐ内側。⏮ ⏭ の外側の角が円から切れすぎない大きさ。
        val playD = r * 0.46f
        val skipD = r * 0.34f
        val gap = r * 0.045f
        val controlsBottom = cy + r - r * 0.14f
        val rowCy = controlsBottom - playD / 2f
        val play = RectF(
            cx - playD / 2f, rowCy - playD / 2f, cx + playD / 2f, rowCy + playD / 2f
        )
        val next = RectF(play.right + gap, rowCy - skipD / 2f,
            play.right + gap + skipD, rowCy + skipD / 2f)
        val prev = RectF(play.left - gap - skipD, next.top, play.left - gap, next.bottom)
        // 曲名（＋アーティスト名）はボタン列の真上。歌詞があるときはその分だけ上へ。
        val blockBottom = play.top - r * 0.05f - lyricRoom
        val title = RectF(
            cx - r * 0.80f, blockBottom - blockH, cx + r * 0.80f, blockBottom - blockH + titleH
        )
        val artist = if (showArtistRow) {
            RectF(cx - r * 0.80f, title.bottom + 1f, cx + r * 0.80f, blockBottom)
        } else {
            null
        }
        return Geo(
            art = art,
            artCircle = true,
            title = title,
            titleSize = titleSize,
            titleAlign = ALIGN_CENTER,
            artist = artist,
            artistSize = artistSize,
            play = play,
            playShape = M3Style.BUTTON_CIRCLE,
            prev = prev,
            next = next,
            lightText = true
        )
    }

    /**
     * v3.1-beta11: 円形（丸ジャケ）の 2×2。参考画像
     * （downloads/ideas/circle_proposal_balanced_weakblur.png）の比率を、
     * 160dp の円に収まる範囲で組む。
     *
     *  ベース: ジャケ写を弱くぼかした円（外側の丸。色が残る）
     *  上〜中: 内側の丸ジャケ（円の直径の約 60%）
     *  下   : 曲名→アーティスト名→3つの独立した丸ボタン
     *
     * 円の直径は 160dp しかないので、参考画像の「62〜65%」をそのまま入れると
     * 2行の文字とボタンが円の外へ出てしまう。文字（13sp＋9sp）と ⏮ ▶ ⏭ が
     * 重ならずに収まる最大が 60% なので、そこに合わせて比率を調和させる。
     * ジャケ写は円の上端から 4.5%r 下、ボタンは下端から 5%r 上に固定するので、
     * アーティスト名の ON/OFF でジャケ写とボタンは動かない。
     */
    /** v3.1: 円形 2 の外円の半径（セルの短辺の 94%）。 */
    private fun circleArtRadius(w: Float, h: Float): Float =
        min(w, h) / 2f * CIRCLE_ART_RADIUS_RATIO

    /**
     * v3.1: 円形 2（旧・円形（丸ジャケ））の 2×2。参考画像
     * `downloads/ideas/circle_v2_final2.png` の比率に合わせて組み直した。
     *
     *  外円  : ジャケ写のぼかし背景（上に暗いスクリム）
     *  中    : 外円の直径の約 58% の丸ジャケ。上縁から 9%r 空ける
     *  リング: 丸ジャケの外周に、再生の進み具合を示す円弧
     *  下    : 曲名→アーティスト名（中央揃え）→ 独立した3つの丸ボタン
     *
     * 円の直径が 94%・丸ジャケが 58% と大きいので、リングと文字・ボタンが
     * 重ならないよう、文字の大きさは「リングの下からボタンの上まで」の高さから
     * 逆算する（曲名 10〜12.5sp・アーティスト名 8〜10sp）。
     */
    private fun circleArtGeometry(i: Inputs, w: Float, h: Float): Geo {
        if (i.isOneRow) return oneRowGeo(i, w, h, artCircle = true)
        val r = circleArtRadius(w, h)
        val cx = w / 2f
        val cy = h / 2f
        val showArtistRow = i.showArtist && i.artist.isNotBlank()
        // 下端のボタン列（独立した3つの丸）。▶ を大きく、両端に ⏮ ⏭。
        // 参考画像の比率（▶ 約 0.35r / ⏮⏭ 約 0.24r / すき間 約 0.13r）。
        val playD = r * 0.33f
        val skipD = r * 0.22f
        val gap = r * 0.09f
        val controlsBottom = cy + r - 2.6f
        val rowCy = controlsBottom - playD / 2f
        val play = RectF(cx - playD / 2f, rowCy - playD / 2f, cx + playD / 2f, rowCy + playD / 2f)
        val next = RectF(play.right + gap, rowCy - skipD / 2f,
            play.right + gap + skipD, rowCy + skipD / 2f)
        val prev = RectF(play.left - gap - skipD, next.top, play.left - gap, next.bottom)
        // 丸ジャケ。上は外円の上縁から 9%r 空ける（参考画像の「上の隙間確保」）。
        // v3.2-bate3: 歌詞を出すときは、丸ジャケを少し小さくして曲名と歌詞の
        // 場所を作る（160×184 の 2×2 に 57% のままだと、曲名〜▶ の間が
        // 8dp しか残らず歌詞が描けなかった）。
        val hasLyrics = i.lyricNow.isNotBlank()
        val artRatio = if (hasLyrics) 0.48f else CIRCLE_ART_ART_RATIO
        val topGapRatio = if (hasLyrics) 0.05f else CIRCLE_ART_TOP_GAP_RATIO
        val artD = 2f * r * artRatio
        val artTop = cy - r + r * topGapRatio
        val art = RectF(cx - artD / 2f, artTop, cx + artD / 2f, artTop + artD)
        // 曲名とアーティスト名は、リングのすぐ下からボタンの少し上まで。
        val ringOuter = artD / 2f + CIRCLE_ART_RING_GAP_DP + CIRCLE_ART_RING_STROKE_DP
        val blockTop = art.centerY() + ringOuter + 1f
        // v3.2-bate3: 歌詞1〜2行分（約 26dp）を先に空ける。bate2 は曲名・
        // アーティスト名で埋め切っていたため、余白が 8dp 未満になり歌詞が
        // 描かれなかった（「円形 2 で歌詞が出ない・行が進まない」）。
        val lyricRoom = if (hasLyrics) 28f else 0f
        val blockBottom = (play.top - 1f - lyricRoom).coerceAtLeast(blockTop + 9f)
        val artistSize = if (showArtistRow) (r * 0.105f).coerceIn(8f, 10f) else 0f
        val artistH = if (showArtistRow) artistSize * 1.22f else 0f
        val room = (blockBottom - blockTop - (if (showArtistRow) 1f else 0f) - artistH)
            .coerceAtLeast(9f)
        val titleSize = min(
            fitTextSize(
                i.title, width = 2f * r * 0.82f,
                maxSize = (r * 0.162f).coerceIn(10f, 12.5f), minSize = 9f
            ),
            (room / 1.18f).coerceAtLeast(9f)
        )
        val titleH = titleSize * 1.18f
        val title = RectF(cx - r * 0.82f, blockTop, cx + r * 0.82f, blockTop + titleH)
        val artist = if (showArtistRow) {
            RectF(cx - r * 0.82f, title.bottom + 1f, cx + r * 0.82f, title.bottom + 1f + artistH)
        } else {
            null
        }
        return Geo(
            art = art,
            artCircle = true,
            title = title,
            titleSize = titleSize,
            titleAlign = ALIGN_CENTER,
            artist = artist,
            artistSize = artistSize,
            play = play,
            playShape = M3Style.BUTTON_CIRCLE,
            prev = prev,
            next = next,
            lightText = true
        )
    }

    /** 2色背景: ジャケ写由来の鮮やかな2色グラデ＋丸ジャケ＋曲名＋操作。 */
    private fun twotoneGeometry(i: Inputs, w: Float, h: Float): Geo {
        if (i.isOneRow) return oneRowGeo(i, w, h, artCircle = true)
        return squareGeo(i, w, h, artCircle = true)
    }

    /**
     * 標準（XML レイアウト）用の寸法。本番は XML が描くが、プレビューでは同じ
     * 寸法規則でここに描いて、実機と同じ余白・文字サイズを確認できるようにしている
     * （v3.1-beta3: 1行はアーティスト名なし・曲名を大きく・操作を大きめ）。
     */
    private fun classicGeometry(i: Inputs, w: Float, h: Float): Geo {
        if (!i.isOneRow) {
            return squareGeo(i, w, h, artCircle = i.artShape == M3Style.ART_CIRCLE)
        }
        val pad = (h * 0.085f).coerceAtLeast(5f)
        val leftExtra = if (i.container == M3Style.CONTAINER_PILL) 2f else 5f
        val artSize = if (w < 215f) 46f else 60f
        val top = (h - artSize) / 2f
        val art = RectF(pad + leftExtra, top, pad + leftExtra + artSize, top + artSize)
        val textL = art.right + 10f
        val textR = w - pad - 8f
        val controlH = (artSize * 0.60f).coerceIn(27f, 34f)
        val bottom = h - pad
        val controlTop = bottom - controlH
        val playD = controlH
        val skipD = playD * 0.72f
        val gap = if (w < 215f) 4f else 8f
        val rowW = playD + (skipD + gap) * 2f
        val rowL = textL + ((textR - textL) - rowW) / 2f
        val playRect = RectF(rowL + skipD + gap, controlTop + (controlH - playD) / 2f,
            rowL + skipD + gap + playD, controlTop + (controlH + playD) / 2f)
        val prevRect = RectF(rowL, controlTop + (controlH - skipD) / 2f,
            rowL + skipD, controlTop + (controlH + skipD) / 2f)
        val nextRect = RectF(rowL + skipD + gap + playD + gap, controlTop + (controlH - skipD) / 2f,
            rowL + skipD + gap + playD + gap + skipD, controlTop + (controlH + skipD) / 2f)
        val titleSize = fitTextSize(
            i.title, textR - textL,
            maxSize = min((controlTop - pad) * 0.90f, h * 0.26f).coerceAtLeast(10f), minSize = 10f
        )
        val title = RectF(textL, pad, textR, pad + titleSize * 1.18f)
        val artist = RectF(textL, title.bottom, textR, controlTop - 1f)
        return Geo(
            art = art,
            artCircle = i.artShape == M3Style.ART_CIRCLE,
            title = title,
            titleSize = titleSize,
            titleAlign = ALIGN_CENTER,
            artist = artist,
            artistSize = artistSizeOf(titleSize, oneRow = true),
            play = playRect,
            playShape = i.buttonShape,
            prev = prevRect,
            next = nextRect,
            lightText = false
        )
    }

    private fun artistSizeOf(titleSize: Float, oneRow: Boolean): Float =
        (titleSize * 0.66f).coerceIn(8.5f, if (oneRow) 10f else 12.5f)

    /**
     * レコードプレーヤー（2×2 のみ・v3.1-beta10 = レーベル 80%）。
     *
     *  - 盤の大きさは beta6 から変わらず **0.90r**（盤はそのまま）
     *  - 真ん中のジャケ写（レーベル）を **0.80 discD** に拡大（v3.1-beta10。
     *    beta8 の 75% から 80% へ。本人の「75% → 80%」の指定）
     *  - 円形スタイルに近い位置感で、曲名ピルをレーベルの下端に重ね、
     *    大きな ⏮ ▶ ⏭ を盤の下縁に重ねて配置する
     *  - 盤はウィジェットの上下の真ん中（cy = 0.50h）に置き、下に余白を残さない
     *
     * 外側の四角い背景（スリーブ）は描かない（壁紙が透ける）。
     */
    private fun vinylGeometry(i: Inputs, w: Float, h: Float): Geo {
        val r = min(w, h)
        val discD = r * 0.90f
        val discR = discD / 2f
        val cx = w * 0.50f
        // 盤は少し上に寄せ、曲名ピルとボタンを盤の下側に重ねて収める（v3.1-beta8）。
        val cy = h * 0.445f
        val maxTitle = (r * 0.100f).coerceIn(13f, 17f)
        val titleSize = fitTextSize(
            i.title, width = r * 0.86f - 24f, maxSize = maxTitle, minSize = 11f
        )
        val playD = r * 0.245f
        val skipD = r * 0.175f
        val gap = r * 0.048f
        // ボタン列は盤の下縁からしっかりはみ出す位置（円形のボタンと同じ「重ねる」感）。
        val controlsBottom = minOf(h - 5f, cy + discR + r * 0.20f)
        val play = RectF(cx - playD / 2f, controlsBottom - playD,
            cx + playD / 2f, controlsBottom)
        val rowCy = play.centerY()
        val next = RectF(play.right + gap, rowCy - skipD / 2f,
            play.right + gap + skipD, rowCy + skipD / 2f)
        val prev = RectF(play.left - gap - skipD, next.top, play.left - gap, next.bottom)
        // 曲名ピルはレーベルの下側に重なる位置（ボタンの真上）。
        // v3.2-bate3: 歌詞（現在の行）をピルとボタンの間に出すぶんを空ける。
        // v3.2-bate5: 幅に収まらない行を2行に折り返せるよう、少し広げた。
        val lyricRoom = if (i.lyricNow.isNotBlank()) 22f else 0f
        val pillH = titleSize + 10f
        val pillBottom = play.top - 2f - lyricRoom
        val pillCy = pillBottom - pillH / 2f
        return Geo(
            art = RectF(cx - discR, cy - discR, cx + discR, cy + discR),
            artCircle = true,
            title = RectF(cx - r * 0.43f, pillCy - pillH / 2f,
                cx + r * 0.43f, pillCy + pillH / 2f),
            titleSize = titleSize,
            titleAlign = ALIGN_CENTER,
            artist = null,
            artistSize = (r * 0.055f).coerceIn(9f, 12f),
            play = play,
            playShape = M3Style.BUTTON_CIRCLE,
            prev = prev,
            next = next
        )
    }

    /** レコード中央のジャケ写（レーベル）の直径（dp）。v3.1-beta10: 盤直径の 80%。 */
    internal fun vinylLabelD(w: Float, h: Float): Float = min(w, h) * 0.90f * 0.80f

    // ------------------------------------------------------------ background --

    /**
     * 実際に塗る背景。スタイルが「何色で見せたいか」を持ち、ユーザーが
     * 背景色ソースを明示したときだけそちらを優先する（手動カラーは常に優先）。
     *
     * v3.1-beta4: レコードは **既定で透明**（外側の四角いカードを
     * 描かない）。背景色を明示的に選んだときだけ、その面を敷く。
     * 円形は四角いカードを描かず、円の内側だけを塗る。
     */
    private fun backdrop(i: Inputs): String {
        val chosen = M3Background.normalize(i.bgSource)
        val design = M3Design.normalize(i.design)
        return when (design) {
            // v3.1-beta5: ぼかし V1・2色グラデは「標準の配置で背景だけ変える」
            // スタイル。キャンバスは描かないが、面の色・文字色を決めるのに入力だけ通る。
            // ジャケ写が無いときは、白文字が沈まないよう2色グラデで涂る。
            M3Design.BLUR1 -> if (i.art != null) BG_BLUR else BG_TWOTONE

            M3Design.TWOTONE -> BG_TWOTONE

            // レコード: 外側は常に透明（盤だけを見せる）。
            M3Design.VINYL -> BG_NONE

            // 円形は 2×2 では円そのものが面（ジャケ写をフル背景に敷く）。
            // 円形（丸ジャケ）は円全体をジャケ写の"すりガラス"で埋める。
            // 1×X は標準レイアウトにぼかしを敷く。
            M3Design.CIRCLE, M3Design.CIRCLE_ART ->
                if (!i.isOneRow) BG_NONE else if (i.art != null) BG_BLUR else BG_TWOTONE

            else -> when (chosen) {
                M3Background.MANUAL -> M3Background.MANUAL
                M3Background.NONE -> BG_NONE
                else -> chosen
            }
        }
    }

    private fun vividOf(i: Inputs): AlbumColors.Vivid =
        AlbumColors.vivid(i.art) ?: AlbumColors.Vivid(
            primary = i.palette.accent,
            secondary = i.palette.alt,
            deep = i.palette.surface,
            pale = M3Style.mix(i.palette.surface, 0xFFFFFFFF.toInt(), 0.86f)
        )

    private fun drawBackdrop(c: Canvas, context: Context, i: Inputs, s: Float, w: Float, h: Float) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        // v3.1-beta8: 円形はジャケ写がフル背景。ジャケ写が無いときだけ、
        // 空の円にならないようジャケ写の色（無ければアクセント色）で塗る。
        if ((M3Design.normalize(i.design) == M3Design.CIRCLE ||
                M3Design.normalize(i.design) == M3Design.CIRCLE_ART) &&
            !i.isOneRow && i.art == null
        ) {
            val v = vividOf(i)
            c.drawCircle(w / 2f, h / 2f, min(w, h) / 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, w, h, v.primary, v.secondary, Shader.TileMode.CLAMP
                )
            })
            return
        }
        val bg = backdrop(i)
        when (bg) {
            BG_BLUR -> {
                val art = i.art
                if (art != null) {
                    // v3.3-beta3: ぼかしは形で切り抜かず、全面に描く。切り抜きは
                    // 呼び出し側（[surfaceBitmap]）が選んだ枠 [WidgetShapes.framePath]
                    // で行う。以前はここで「カプセル」に切り抜いていたため、
                    // 枠が 44dp の角丸のときに四隅が半透明になっていた。
                    val blurred = WidgetBackground.albumBlur(
                        i.widthDp, i.heightDp, null, art,
                        scrim = 0x12000000, saturation = i.saturation,
                        sourcePx = WidgetBackground.M3_BLUR_SOURCE_PX,
                        radius = WidgetBackground.M3_BLUR_RADIUS,
                        masked = false
                    )
                    c.drawBitmap(blurred, null, RectF(0f, 0f, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
                    // 淡いジャケ写（白・パステル）だと白い曲名が沈むので、
                    // できあがったぼかしの明るさを測って、明るいときだけ幕を濃くする。
                    val bright = averageLuminance(blurred)
                    val veil = ((bright - 0.52f) * 190f).toInt().coerceIn(0, 84)
                    if (veil > 0) {
                        c.drawRect(0f, 0f, w, h, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = (veil shl 24)
                        })
                    }
                } else {
                    paint.color = i.palette.surface
                    c.drawRect(0f, 0f, w, h, paint)
                }
            }

            BG_TWOTONE -> {
                val v = vividOf(i)
                paint.shader = LinearGradient(
                    -w * 0.10f, 0f, w * 1.00f, h,
                    intArrayOf(v.primary, v.primary, v.secondary),
                    floatArrayOf(0f, 0.42f, 1f), Shader.TileMode.CLAMP
                )
                c.drawRect(0f, 0f, w, h, paint)
                // 明るいにじみ（参考画像の「色がにじむ」感じ）。
                val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(
                        w * 0.72f, h * 0.34f, maxOf(w, h) * 0.80f,
                        intArrayOf(withAlpha(v.secondary, 0x99), withAlpha(v.secondary, 0x00)),
                        floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
                    )
                }
                c.drawRect(0f, 0f, w, h, glow)
                val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = LinearGradient(
                        0f, h * 0.45f, 0f, h,
                        0x00000000, 0x38000000, Shader.TileMode.CLAMP
                    )
                }
                c.drawRect(0f, 0f, w, h, shade)
            }

            BG_PALE -> {
                val v = vividOf(i)
                paint.shader = LinearGradient(
                    0f, 0f, w, h,
                    v.pale, M3Style.mix(v.secondary, 0xFFFFFFFF.toInt(), 0.88f),
                    Shader.TileMode.CLAMP
                )
                c.drawRect(0f, 0f, w, h, paint)
                val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(
                        w * 0.18f, h * 0.12f, maxOf(w, h) * 0.85f,
                        intArrayOf(withAlpha(v.primary, 0x22), withAlpha(v.primary, 0x00)),
                        floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
                    )
                }
                c.drawRect(0f, 0f, w, h, glow)
            }

            BG_DEEP -> {
                val v = vividOf(i)
                paint.shader = LinearGradient(
                    0f, 0f, w, h,
                    M3Style.mix(v.primary, v.deep, 0.25f), v.deep, Shader.TileMode.CLAMP
                )
                c.drawRect(0f, 0f, w, h, paint)
                val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(
                        w * 0.30f, h * 0.22f, maxOf(w, h) * 0.75f,
                        intArrayOf(withAlpha(v.primary, 0xAA), withAlpha(v.primary, 0x00)),
                        floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
                    )
                }
                c.drawRect(0f, 0f, w, h, glow)
            }

            M3Background.MANUAL -> {
                paint.color = i.manualColor
                c.drawRect(0f, 0f, w, h, paint)
                val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = LinearGradient(
                        0f, 0f, 0f, h, 0x22FFFFFF, 0x22000000, Shader.TileMode.CLAMP
                    )
                }
                c.drawRect(0f, 0f, w, h, shade)
            }

            M3Background.ALBUM -> {
                paint.color = i.palette.surface
                c.drawRect(0f, 0f, w, h, paint)
            }

            // v3.1-beta4: レコードの既定。外側は塗らない。
            BG_NONE -> Unit

            else -> {
                paint.color = i.palette.surface
                c.drawRect(0f, 0f, w, h, paint)
            }
        }
        if (bg == BG_BLUR) {
            // 写真の上でも文字が沈まないよう、上下にごく薄い幕を敷く。
            val scrim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, 0f, h,
                    intArrayOf(0x26000000, 0x00000000, 0x00000000, 0x22000000),
                    floatArrayOf(0f, 0.34f, 0.62f, 1f), Shader.TileMode.CLAMP
                )
            }
            c.drawRect(0f, 0f, w, h, scrim)
        }
    }

    /**
     * 円形（v3.1-beta10）: 上はジャケ写のまま、下へ行くほど「ジャケ写のすりガラス」
     * へ溶ける。
     *
     * 参考: downloads/ideas/circle_blur_bottom.png。下に別のぼかし画像を重ねると、
     * 上との境目が横一直線に見えて不自然だったので、**同じジャケ写を2枚**（シャープな
     * ものと強くぼかしたもの）重ね、シャープ側のアルファを下へ向かって抜く。
     * 色が同じなので、境目がどこにも出ない。
     */
    private fun drawArtMeltingIntoFrost(
        c: Canvas,
        i: Inputs,
        g: Geo,
        s: Float,
        h: Float
    ) {
        if (i.art == null) return
        val top = h * 0.34f
        val bottom = h * 0.80f
        c.saveLayer(0f, 0f, c.width.toFloat(), c.height.toFloat(), null)
        drawArt(c, i, g, s)
        c.drawRect(0f, top, c.width.toFloat(), bottom, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, top, 0f, bottom,
                intArrayOf(0xFFFFFFFF.toInt(), 0xB3FFFFFF.toInt(), 0x00FFFFFF),
                floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP
            )
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        })
        c.restore()
    }

    /**
     * 円形のすりガラスの仕上げ: ガラスのツヤ（上端の細いハイライトと淡い白）と、
     * 文字・ボタンの下だけの沈み。
     */
    private fun drawCircleFrostFinish(c: Canvas, w: Float, h: Float) {
        if (w <= 0f || h <= 0f) return
        val top = h * 0.34f
        // すりガラスの面をほんのり明るく（ガラスらしいツヤ）。
        c.drawRect(0f, top, w, h, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, top, 0f, h,
                intArrayOf(0x0DFFFFFF, 0x00FFFFFF), floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
            )
        })
        // すりガラスが始まる線の、ごく細いハイライト。
        c.drawRect(0f, top, w, top + maxOf(0.8f, h * 0.003f), Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, top, 0f, top + maxOf(0.8f, h * 0.003f),
                0x1FFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP
            )
        })
        // 文字とボタンの下だけ、ごく少し沈めて白文字を読ませる。
        c.drawRect(0f, h * 0.52f, w, h, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, h * 0.52f, 0f, h,
                intArrayOf(0x00000000, 0x2E000000, 0x4D000000),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
            )
        })
    }

    /**
     * v3.1-beta10: 円形（丸ジャケ）のベース。ジャケ写を強くぼかした円で埋める。
     *
     * 参考: downloads/ideas/circle_initial_large.png。ジャケ写の色が円の面で
     * にじんで、中の丸ジャケを引き立てる。縁だけ少し沈めて奥行きを出す。
     */
    private fun drawFrostedCircle(c: Canvas, i: Inputs, w: Float, h: Float) {
        val art = i.art ?: return
        // v3.1: 円形 2 は外円がセルの 94%（まわりに少し余白を残す）。
        val r = if (M3Design.normalize(i.design) == M3Design.CIRCLE_ART) {
            min(w, h) / 2f * CIRCLE_ART_RADIUS_RATIO
        } else {
            min(w, h) / 2f
        }
        c.save()
        c.clipPath(Path().apply { addCircle(w / 2f, h / 2f, r, Path.Direction.CW) })
        // 円形（下部ぼかし）は下半分だけのすりガラスなので強め（beta10 のまま）。
        // 円形（丸ジャケ）は円の全面が外側の丸なので、弱め（色と形が残る）。
        val strong = M3Design.normalize(i.design) == M3Design.CIRCLE
        val frost = WidgetBackground.albumBlur(
            i.widthDp, i.heightDp, null, art,
            scrim = 0x00000000,
            saturation = i.saturation,
            sourcePx = if (strong) CIRCLE_FROST_SOURCE_PX else FROST_SOURCE_PX,
            radius = if (strong) CIRCLE_FROST_RADIUS else FROST_RADIUS
        )
        c.drawBitmap(frost, null, RectF(0f, 0f, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
        // v3.1-beta11: 弱いぼかしにしたため、外側の円と内側の丸ジャケの明るさが
        // 同じに見えた。外側だけ微かに沈めて、内側のジャケ写が主役に見えるように。
        if (!strong) {
            c.drawCircle(w / 2f, h / 2f, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0x26000000
            })
        }
        c.drawCircle(w / 2f, h / 2f, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                w / 2f, h / 2f, r,
                intArrayOf(0x00000000, 0x33000000),
                floatArrayOf(0.62f, 1f), Shader.TileMode.CLAMP
            )
        })
        c.restore()
    }

    /** 丸ジャケの下に落とす、ごく柔らかい影（ぼかし円から浮かせる）。
     *  v3.1-beta11: beta10 の濃いリング（0x66 が半径の 80〜100% に帯で出る）だと
     *  ジャケ写の周りに黒い輪が見えたので、外側へゆっくり薄くなる形にした。 */
    private fun drawArtShadow(c: Canvas, g: Geo, scale: Float) {
        val rect = scaled(g.art, scale)
        val r = rect.width() / 2f
        if (r <= 1f) return
        c.drawCircle(rect.centerX(), rect.centerY() + r * 0.05f, r * 1.09f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    rect.centerX(), rect.centerY(), r * 1.09f,
                    intArrayOf(0x00000000, 0x00000000, 0x3D000000),
                    floatArrayOf(0.0f, 0.90f, 1f), Shader.TileMode.CLAMP
                )
            })
    }

    /**
     * v3.1: 円形 2 の背景スクリム。ジャケ写のぼかし円の上に、文字が読める程度の
     * 暗い半透明を乗せる（参考画像 `circle_v2_final2.png`）。
     *
     * 丸ジャケより先に描くので、内側のジャケ写の色は沈まない。外周は少しだけ
     * 暗くして、壁紙との境目を落ち着かせる。
     */
    private fun drawCircleArtScrim(c: Canvas, w: Float, h: Float, r: Float) {
        val cx = w / 2f
        val cy = h / 2f
        c.save()
        c.clipPath(Path().apply { addCircle(cx, cy, r, Path.Direction.CW) })
        // 全体を 35% 沈める（参考画像はジャケ写の色が残る程度の暗さ）。
        c.drawCircle(cx, cy, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x59000000 })
        // 下（文字とボタン）はもう少し濃く。
        c.drawRect(cx - r, cy, cx + r, cy + r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, cy, 0f, cy + r,
                intArrayOf(0x00000000, 0x3D000000, 0x66000000),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
            )
        })
        c.restore()
        // 外円の縁を、ごく薄いリムで締める。
        c.drawCircle(cx, cy, r - 1f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f
            color = 0x33FFFFFF
        })
    }

    /**
     * v3.1: 円形 2 の、文字とボタンの後ろだけの沈み。ジャケ写の下端から
     * 円の底まで、ゆるく暗くして白文字を読ませる。
     */
    private fun drawCircleArtTextScrim(c: Canvas, i: Inputs, g: Geo, w: Float, h: Float) {
        val top = g.art.bottom
        val bottom = h / 2f + circleArtRadius(w, h)
        if (bottom <= top) return
        c.drawRect(0f, top, w, bottom, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, top, 0f, bottom,
                intArrayOf(0x00000000, 0x26000000, 0x4D000000),
                floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP
            )
        })
    }

    /** 円形の下半分に重ねる暗いグラデーション（v3.1-beta8・案1）。
     *
     * ジャケ写をフル背景にしたので、曲名とボタンのある下側だけを沈めて
     * 白文字・白ボタンが読めるようにする。上側は写真の色をそのまま見せる。
     */
    private fun drawCircleScrim(c: Canvas, w: Float, h: Float, r: Float) {
        val top = h * 0.36f
        c.drawRect(0f, top, w, h, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, top, 0f, h,
                intArrayOf(0x00000000, 0xB3000000.toInt(), 0xF0000000.toInt()),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
        })
        // 円らしさを出す外周のごく薄いリム。
        c.drawCircle(w / 2f, h / 2f, r - 1f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = 0x33FFFFFF
        })
    }

    /** 背景の上に置く文字の色（明るい面なら濃く、暗い面なら白）。 */
    private fun inkFor(i: Inputs): Int {
        // v3.2: 設定で「白 / 黒」を選んだら、背景に関係なくそれを使う。
        i.inkOverride?.let { return it }
        val v = vividOf(i)
        return when (val bg = backdrop(i)) {
            BG_BLUR -> 0xFFFFFFFF.toInt()
            BG_TWOTONE -> AlbumColors.inkOn(v.primary, v.secondary)
            BG_DEEP -> 0xFFFFFFFF.toInt()
            BG_PALE -> 0xFF1E1C22.toInt()
            BG_NONE -> 0xFFFFFFFF.toInt()
            M3Background.MANUAL -> onColor(i.manualColor)
            M3Background.ALBUM -> onColor(i.palette.surface)
            else -> i.palette.onSurface
        }
    }

    /** ビットマップの平均の明るさ（間引いて読む）。 */
    private fun averageLuminance(bitmap: Bitmap): Float {
        var sum = 0f
        var count = 0
        val stepX = (bitmap.width / 12).coerceAtLeast(1)
        val stepY = (bitmap.height / 8).coerceAtLeast(1)
        var y = stepY / 2
        while (y < bitmap.height) {
            var x = stepX / 2
            while (x < bitmap.width) {
                sum += AlbumColors.luminance(bitmap.getPixel(x, y))
                count++
                x += stepX
            }
            y += stepY
        }
        return if (count == 0) 0f else sum / count
    }

    private fun onColor(color: Int): Int =
        if (AlbumColors.luminance(color) > 0.45f) 0xFF1B1B1F.toInt() else 0xFFF4F2F7.toInt()

    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or ((alpha.coerceIn(0, 255)) shl 24)

    // ------------------------------------------------------------------ art --

    private fun drawArt(c: Canvas, i: Inputs, g: Geo, s: Float) {
        val rect = RectF(g.art.left * s, g.art.top * s, g.art.right * s, g.art.bottom * s)
        val shape = if (g.artCircle) M3Style.ART_CIRCLE else i.artShape
        drawArtInto(c, i, rect, shape, s)
        if (i.art == null) {
            val note = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = withAlpha(inkFor(i), 0x70)
            }
            c.drawCircle(rect.centerX(), rect.centerY(), rect.width() * 0.06f, note)
        }
    }

    private fun drawArtInto(c: Canvas, i: Inputs, rect: RectF, shape: String, s: Float) {
        val art = i.art
        if (art == null) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = withAlpha(inkFor(i), 0x2A)
            }
            Shapes.drawShape(c, shape, rect, paint)
            return
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val shader = BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val side = min(rect.width(), rect.height()).coerceAtLeast(1f)
        val scale = side / min(art.width, art.height).toFloat()
        shader.setLocalMatrix(Matrix().apply {
            setScale(scale, scale)
            postTranslate(
                rect.left + (rect.width() - art.width * scale) / 2f,
                rect.top + (rect.height() - art.height * scale) / 2f
            )
        })
        paint.shader = shader
        Shapes.drawShape(c, shape, rect, paint)
    }

    // ----------------------------------------------------------------- text --

    /** 曲名が入る大きさまで文字サイズを落とす（実測）。 */
    /** 曲名が入る大きさまで文字サイズを落とす（実測）。[lines] 行で入るかを測る。 */
    private fun fitTextSize(
        text: String,
        width: Float,
        maxSize: Float,
        minSize: Float,
        lines: Int = 1
    ): Float {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        var size = maxSize.coerceAtLeast(minSize)
        // 実測ぴったりだと、px に直したときの丸めで1文字ぶんはみ出すことがある。
        val w = (width * lines * 0.93f).coerceAtLeast(1f)
        while (size > minSize) {
            paint.textSize = size
            if (paint.measureText(text.ifBlank { "あ" }) <= w) return size
            size -= 0.5f
        }
        return minSize
    }

    private fun drawTexts(c: Canvas, i: Inputs, g: Geo, s: Float, ink: Int) {
        val color = if (g.lightText) ink else inkFor(i)
        val titlePaint = textPaint(g.titleSize * s, color, medium = true)
        val titleRect = scaled(g.title, s)
        val artistPaint = if (i.showArtist && g.artist != null && i.artist.isNotBlank()) {
            textPaint(g.artistSize * s, withAlpha(color, 0xD0), medium = false)
        } else {
            null
        }
        // 写真の上でも読めるよう、白文字にはごく薄い影を付ける（v3.1-beta4）。
        if (color == 0xFFFFFFFF.toInt()) {
            val shadow = textPaint(g.titleSize * s, 0x66000000, medium = true)
            c.save()
            c.translate(0f, maxOf(1f, 0.9f * s))
            drawEllipsized(c, i.title, shadow, titleRect, g.titleAlign == ALIGN_CENTER,
                lines = g.titleLines)
            if (artistPaint != null) {
                val artistShadow = textPaint(g.artistSize * s, 0x66000000, medium = false)
                drawEllipsized(c, i.artist, artistShadow, scaled(g.artist!!, s),
                    g.titleAlign == ALIGN_CENTER, lines = 1)
            }
            c.restore()
        }
        drawEllipsized(c, i.title, titlePaint, titleRect, g.titleAlign == ALIGN_CENTER,
            lines = g.titleLines)
        if (artistPaint != null) {
            drawEllipsized(c, i.artist, artistPaint, scaled(g.artist!!, s),
                g.titleAlign == ALIGN_CENTER, lines = 1)
        }
        // v3.2: 歌詞（現在の行・次の行）。曲名のすぐ下の余白に、ボタンに
        // 重ならない範囲で描く。入らないサイズ（円形の詰まった2×2など）では
        // 描かない（文字を潰さない）。
        if (i.lyricNow.isNotBlank()) {
            val top = (g.artist?.bottom ?: g.title.bottom) + 2f
            val bottom = g.play.top - 1f
            val room = bottom - top
            if (room >= 8f) {
                // v3.2-bate5: 幅に収まらない行は、最大2行へ折り返す。
                // 2行ぶんの高さ（次の行があればその分も）が残るときだけ、
                // 文字を少し小さくして2行にする。判定はテストできるよう
                // [lyricSizeAndLines] に切り出している。
                val (nowSize, lines) = lyricSizeAndLines(
                    text = i.lyricNow,
                    width = g.title.width(),
                    room = room,
                    maxSize = g.titleSize * 0.86f,
                    hasNext = i.lyricNext.isNotBlank()
                )
                val nowHeight = nowSize * 1.2f * lines
                val nowRect = RectF(g.title.left, top, g.title.right, top + nowHeight)
                val nowPaint = textPaint(nowSize * s, withAlpha(color, 0xEE), medium = true)
                drawEllipsized(
                    c, i.lyricNow, nowPaint, scaled(nowRect, s),
                    g.titleAlign == ALIGN_CENTER, lines = lines
                )
                // v3.2-bate3: 2行目は「実際に必要な高さ」で判定する。
                val nextSize = (nowSize * 0.82f).coerceAtLeast(6.5f)
                if (i.lyricNext.isNotBlank() &&
                    room >= nowHeight + 1f + nextSize * 1.2f
                ) {
                    val nextRect = RectF(
                        g.title.left, nowRect.bottom + 1f, g.title.right,
                        nowRect.bottom + 1f + nextSize * 1.2f
                    )
                    drawEllipsized(
                        c, i.lyricNext, textPaint(nextSize * s, withAlpha(color, 0x99), medium = false),
                        scaled(nextRect, s), g.titleAlign == ALIGN_CENTER, lines = 1
                    )
                }
            }
        }
    }

    private fun textPaint(size: Float, color: Int, medium: Boolean): Paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = size.coerceAtLeast(1f)
            typeface = Typeface.create(if (medium) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
        }

    /**
     * v3.2-bate5: 現在の歌詞を何行で、どの大きさで描くか。
     *
     * 1行で幅に収まるなら、これまでどおり1行（大きさは高さから逆算）。
     * 収まらないときは、2行ぶん（次の行があればその分も）の高さが残って
     * いる場合だけ、文字を小さくして最大2行へ折り返す。
     *
     * @return (文字サイズ, 行数 1 or 2)
     */
    internal fun lyricSizeAndLines(
        text: String,
        width: Float,
        room: Float,
        maxSize: Float,
        hasNext: Boolean
    ): Pair<Float, Int> {
        var size = (room / 1.30f).coerceIn(7.5f, maxSize)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        if (text.isBlank() || width <= 1f || paint.measureText(text) <= width) {
            return size to 1
        }
        val nextRoom = if (hasNext) 0.82f * 1.2f + 1f else 0f
        val maxByHeight = (room - nextRoom) / (1.2f * 2f)
        if (maxByHeight < 7f) return size to 1
        size = minOf(size, maxByHeight).coerceIn(7f, maxSize)
        return size to 2
    }

    /**
     * 曲名を [lines] 行に収めて描く。v3.1-beta4: 複数行のときは1行目で
     * 省略せず、幅に合うところで折り返し、最後の行だけ省略する
     * （1行目で「ギターと孤…」になって2行目が空くのを直した）。
     */
    private fun drawEllipsized(
        c: Canvas,
        text: String,
        paint: Paint,
        rect: RectF,
        center: Boolean,
        lines: Int
    ) {
        if (text.isBlank() || rect.width() <= 1f) return
        val lineHeight = paint.textSize * 1.16f
        val maxLines = lines.coerceAtLeast(1)
        var remaining = text
        var baseline = rect.top - paint.fontMetrics.ascent
        for (line in 0 until maxLines) {
            if (remaining.isEmpty()) break
            var cut = remaining
            val lastLine = line == maxLines - 1
            if (paint.measureText(cut) > rect.width()) {
                if (lastLine) {
                    cut = ellipsize(remaining, paint, rect.width())
                } else {
                    cut = breakAt(remaining, paint, rect.width())
                }
            }
            if (cut.isEmpty()) break
            val x = if (center) rect.centerX() - paint.measureText(cut) / 2f else rect.left
            c.drawText(cut, x, baseline, paint)
            if (lastLine || cut == remaining) break
            remaining = remaining.substring(cut.length).trimStart()
            baseline += lineHeight
            if (baseline > rect.bottom + lineHeight) break
        }
    }

    /** 幅に収まる最大の文字数で切る（語の途中でもよい。日本語向け）。 */
    private fun breakAt(text: String, paint: Paint, width: Float): String {
        var end = text.length
        while (end > 0 && paint.measureText(text.substring(0, end)) > width) end--
        return if (end <= 0) "" else text.substring(0, end)
    }

    private fun ellipsize(text: String, paint: Paint, width: Float): String {
        val ellipsis = "…"
        var end = text.length
        while (end > 0 && paint.measureText(text.substring(0, end) + ellipsis) > width) end--
        return if (end <= 0) ellipsis else text.substring(0, end).trimEnd() + ellipsis
    }

    // --------------------------------------------------------------- buttons --

    private fun drawButtons(c: Canvas, context: Context, i: Inputs, g: Geo, s: Float, ink: Int) {
        val v = vividOf(i)
        // ▶: 濃い背景では白い円＋濃いアイコン、淡い面ではアクセント色。
        val playFill: Int
        val playInk: Int
        when (backdrop(i)) {
            BG_PALE -> {
                playFill = v.deep
                playInk = 0xFFFFFFFF.toInt()
            }

            BG_TWOTONE, BG_DEEP, BG_BLUR, BG_NONE -> {
                playFill = 0xF2FFFFFF.toInt()
                playInk = 0xFF16141A.toInt()
            }

            else -> {
                playFill = i.palette.accent
                playInk = i.palette.onAccent
            }
        }
        drawButton(c, context, scaled(g.play, s), g.playShape, playFill, playIcon(i.playing), playInk)
        val bead = if (ink == 0xFFFFFFFF.toInt()) 0x40000000 else 0x1F000000
        drawButton(c, context, scaled(g.prev, s), M3Style.BUTTON_CIRCLE, bead,
            R.drawable.ic_m3_previous, ink)
        drawButton(c, context, scaled(g.next, s), M3Style.BUTTON_CIRCLE, bead,
            R.drawable.ic_m3_next, ink)
    }

    private fun playIcon(playing: Boolean): Int =
        if (playing) R.drawable.ic_m3_pause else R.drawable.ic_m3_play

    private fun drawButton(
        c: Canvas,
        context: Context,
        rect: RectF,
        shape: String,
        fill: Int,
        iconRes: Int,
        iconColor: Int
    ) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill }
        Shapes.drawShape(c, shape, rect, paint)
        val icon = drawable(context, iconRes) ?: return
        icon.colorFilter = PorterDuffColorFilter(iconColor, PorterDuff.Mode.SRC_IN)
        val inset = min(rect.width(), rect.height()) * 0.26f
        icon.setBounds(
            (rect.left + inset).toInt(), (rect.top + inset).toInt(),
            (rect.right - inset).toInt(), (rect.bottom - inset).toInt()
        )
        icon.draw(c)
    }

    private fun drawable(context: Context, res: Int): Drawable? = try {
        context.getDrawable(res)
    } catch (e: Exception) {
        null
    }

    // ------------------------------------------------------- レコード (2x2) --

    /**
     * 参考画像（1000019021）: 明るいアクセント色のスリーブに黒いレコード盤、
     * 中央にジャケ写のラベル、右上からトーンアーム、下に操作ボタン。
     *
     * v3.1-beta3: 盤に「溝（同心円）」「光沢（斜めのハイライト）」「外周のリム」
     * を足してレコードらしくし、スリーブはジャケ写から起こした明るい色にした。
     */
    private fun drawVinyl(c: Canvas, context: Context, i: Inputs, s: Float, w: Float, h: Float) {
        c.save()
        c.scale(s, s)
        // v3.1-beta4: スリーブ（四角い背景）は描かない。盤そのものを主役にする。
        val geo = vinylGeometry(i, w, h)
        val cx = geo.art.centerX()
        val cy = geo.art.centerY()
        val discD = geo.art.width()
        val discR = discD / 2f
        val inkWhite = 0xFFFFFFFF.toInt()

        // 盤が壁紙から浮いて見えるよう、外側に柔らかい影を落とす。
        c.drawCircle(cx, cy + discR * 0.06f, discR * 1.10f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                cx, cy + discR * 0.08f, discR * 1.18f,
                intArrayOf(0x4D000000, 0x00000000), floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
            )
        })
        // 盤本体: 中心がごく少し明るい黒（光を受けたビニール）。
        c.drawCircle(cx, cy, discR, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                cx, cy, discR,
                intArrayOf(0xFF191A1E.toInt(), 0xFF0B0C0E.toInt()),
                floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
            )
        })

        drawVinylBezel(c, cx, cy, discR, discD)
        drawVinylGrooves(c, cx, cy, discR, discD)
        // ビニールの扇状光沢（45°/225° と 135°/315°）。
        drawVinylSheen(c, cx, cy, discR, 45f, 0x2A)
        drawVinylSheen(c, cx, cy, discR, 135f, 0x18)

        // ---- レーベル（ジャケ写）: 盤径の 80% ----
        val labelD = vinylLabelD(w, h)
        val labelR = labelD / 2f
        // レーベルの外周に落ちる影（盤の溝に少し沈んで見える）。
        c.drawCircle(cx, cy + maxOf(0.4f, discD * 0.006f), labelR * 1.05f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    cx, cy, labelR * 1.05f,
                    intArrayOf(0x00000000, 0x99000000.toInt()),
                    floatArrayOf(0.88f, 1f), Shader.TileMode.CLAMP
                )
            })
        val label = RectF(cx - labelR, cy - labelR, cx + labelR, cy + labelR)
        drawArtInto(c, i, label, M3Style.ART_CIRCLE, s)
        // 外周境界の極細の凹みリング: 外側に暗い線、内側に微かな白。
        c.drawCircle(cx, cy, labelR + maxOf(0.6f, discD * 0.0035f),
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = maxOf(1f, discD * 0.006f)
                color = 0xB3000000.toInt()
            })
        c.drawCircle(cx, cy, labelR - maxOf(0.4f, discD * 0.0028f),
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = maxOf(0.8f, discD * 0.004f)
                color = 0x40FFFFFF
            })

        drawVinylSpindle(c, cx, cy, discD)
        drawVinylToneArm(c, i, w, h, cx, cy, discR, discD)

        // ---- 曲名: 盤面下部に自然な暗いグラデーションを馴染ませて白文字 ----
        c.save()
        c.clipPath(Path().apply { addCircle(cx, cy, discR, Path.Direction.CW) })
        val gradTop = geo.title.top - discD * 0.24f
        c.drawRect(cx - discR, gradTop, cx + discR, cy + discR,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, gradTop, 0f, cy + discR * 0.96f,
                    intArrayOf(0x00000000, 0x66000000, 0xA6000000.toInt()),
                    floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
                )
            })
        c.restore()

        val titlePaint = textPaint(geo.titleSize, inkWhite, medium = true)
        val shown = if (titlePaint.measureText(i.title) > geo.title.width()) {
            ellipsize(i.title, titlePaint, geo.title.width())
        } else {
            i.title
        }
        val textW = titlePaint.measureText(shown)
        val baseline = geo.title.centerY() - (titlePaint.descent() + titlePaint.ascent()) / 2f
        val shadow = textPaint(geo.titleSize, 0x73000000, medium = true)
        c.drawText(shown, cx - textW / 2f + 0.5f, baseline + maxOf(0.8f, discD * 0.006f), shadow)
        c.drawText(shown, cx - textW / 2f, baseline, titlePaint)

        // v3.2-bate3: レコードでも歌詞（現在の行）を出す。曲名ピルと
        // ボタンの間に、読める大きさで。入らないときは描かない。
        // v3.2-bate5: 幅に収まらない行は、最大2行へ折り返す。
        if (i.lyricNow.isNotBlank()) {
            var lyricSize = (geo.titleSize * 0.72f).coerceIn(8.5f, 11.5f)
            val lyricRect = RectF(
                geo.title.left + 8f, geo.title.bottom + 2f,
                geo.title.right - 8f, geo.play.top - 1f
            )
            if (lyricRect.height() >= 8f) {
                var lines = 1
                val needsWrap = textPaint(lyricSize, 0xF2FFFFFF.toInt(), medium = true)
                    .measureText(i.lyricNow) > lyricRect.width()
                if (needsWrap && lyricRect.height() >= 1.16f * 2f * 7.5f) {
                    lyricSize = minOf(lyricSize, lyricRect.height() / (1.16f * 2f))
                        .coerceIn(7.5f, lyricSize)
                    lines = 2
                }
                drawEllipsized(
                    c, i.lyricNow,
                    textPaint(lyricSize, 0xF2FFFFFF.toInt(), medium = true),
                    lyricRect, center = true, lines = lines
                )
            }
        }

        // ---- 操作ボタン ----
        // ▶ は白基調（既存どおり大きめ）。
        drawButton(c, context, geo.play, M3Style.BUTTON_CIRCLE,
            0xF7FFFFFF.toInt(), playIcon(i.playing), 0xFF16141A.toInt())
        // ⏮ ⏭ は半透明のフロストガラス（壁紙に馴染む）。
        drawFrostButton(c, context, geo.prev, R.drawable.ic_m3_previous, discD)
        drawFrostButton(c, context, geo.next, R.drawable.ic_m3_next, discD)
        c.restore()
    }

    /** 盤の外周のベベル（外側の細い光 → 暗い段 → 内側の細い光）。 */
    private fun drawVinylBezel(c: Canvas, cx: Float, cy: Float, discR: Float, discD: Float) {
        fun ring(radius: Float, width: Float, color: Int) {
            c.drawCircle(cx, cy, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = width
                this.color = color
            })
        }
        // 外縁: 上からの光を受けた細いシルバーの線。
        ring(discR - maxOf(0.5f, discD * 0.002f), maxOf(0.8f, discD * 0.004f), 0x33FFFFFF)
        // すぐ内側の暗い段（ベベルの落ち込み）。
        ring(discR - maxOf(1.2f, discD * 0.009f), maxOf(1.2f, discD * 0.012f), 0x8C000000.toInt())
        // さらに内側のごく淡い光。
        ring(discR - maxOf(2.2f, discD * 0.020f), maxOf(0.6f, discD * 0.003f), 0x1AFFFFFF)
    }

    /** 繊細な同心円の溝。中心に寄るほど細かく、淡く。 */
    private fun drawVinylGrooves(c: Canvas, cx: Float, cy: Float, discR: Float, discD: Float) {
        val groove = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = maxOf(0.5f, discD * 0.0026f)
        }
        var ring = 0.965f
        var alpha = 0x2E
        while (ring > 0.41f) {
            groove.color = (alpha shl 24) or 0x00FFFFFF
            c.drawCircle(cx, cy, discR * ring, groove)
            ring -= 0.0075f
            alpha = if (alpha <= 0x0C) 0x18 else alpha - 1
        }
        // 溝の影（暗い細線を1本おきに）で、ベタ黒に見えないようにする。
        var dark = 0.970f
        while (dark > 0.42f) {
            c.drawCircle(cx, cy, discR * dark, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = maxOf(0.5f, discD * 0.0022f)
                color = 0x30000000
            })
            dark -= 0.015f
        }
    }

    /**
     * 扇状のビニール光沢。
     *
     * 中心を通る一直線のグラデーション（白 → 透明 → 白）を [angleDeg] だけ回して
     * 盤に重ねる。45° と 135° の2枚で、本物のレコードの「斜め4方向のツヤ」になる。
     */
    private fun drawVinylSheen(
        c: Canvas,
        cx: Float,
        cy: Float,
        discR: Float,
        angleDeg: Float,
        alpha: Int
    ) {
        if (alpha <= 0) return
        c.save()
        c.rotate(angleDeg, cx, cy)
        c.drawCircle(cx, cy, discR, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                cx - discR, cy, cx + discR, cy,
                intArrayOf(
                    0x00FFFFFF,
                    (alpha shl 24) or 0x00FFFFFF,
                    0x00FFFFFF,
                    ((alpha * 2 / 3) shl 24) or 0x00FFFFFF,
                    0x00FFFFFF
                ),
                floatArrayOf(0f, 0.26f, 0.50f, 0.74f, 1f),
                Shader.TileMode.CLAMP
            )
        })
        c.restore()
    }

    /** 中央のスピンドル: シルバーの金属リング（内側は黒い穴）。 */
    private fun drawVinylSpindle(c: Canvas, cx: Float, cy: Float, discD: Float) {
        val r = discD * 0.032f
        // 外側のシルバーリング（左上から光が当たった金属。リングは細く）。
        c.drawCircle(cx, cy, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                cx - r * 0.42f, cy - r * 0.42f, r * 1.75f,
                intArrayOf(0xFFFFFFFF.toInt(), 0xFFCBD1D8.toInt(), 0xFF777E86.toInt(), 0xFF4A5058.toInt()),
                floatArrayOf(0f, 0.52f, 0.86f, 1f), Shader.TileMode.CLAMP
            )
        })
        // リングの外周の暗い縁（はめ込みの段）。
        c.drawCircle(cx, cy, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = maxOf(0.7f, discD * 0.0035f)
            color = 0x8C000000.toInt()
        })
        // リングの内側の段（金属 → 穴の落ち込み）。
        c.drawCircle(cx, cy, r * 0.66f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = maxOf(0.8f, discD * 0.004f)
            color = 0xB3000000.toInt()
        })
        // 内側の黒い穴。
        c.drawCircle(cx, cy, r * 0.60f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF050506.toInt()
        })
    }

    /**
     * トーンアーム（案A）: 立体の金属ピボット → 軽く屈曲したシルバーのアーム →
     * 角型のヘッドシェル（黒ベース＋シルバー天板＋赤い針先）。
     * アームとピボットの下には、盤面へ落ちる柔らかい影を描く。
     */
    private fun drawVinylToneArm(
        c: Canvas,
        i: Inputs,
        w: Float,
        h: Float,
        cx: Float,
        cy: Float,
        discR: Float,
        discD: Float
    ) {
        val pivotX = w * 0.835f
        val pivotY = h * 0.115f
        // アームの先（ヘッドシェルの中心）: レーベルの右上あたり。
        val tipX = cx + discR * 0.20f
        val tipY = cy - discR * 0.30f
        // 軽い屈曲: 2点を結ぶ線の少し上へふくらませる。
        val midX = (pivotX + tipX) / 2f + discD * 0.012f
        val midY = (pivotY + tipY) / 2f - discD * 0.016f
        val arm = Path().apply {
            moveTo(pivotX, pivotY)
            quadTo(midX, midY, tipX, tipY)
        }
        val armW = maxOf(2.2f, discD * 0.020f)

        // 盤面に落ちる影（少し右下へずらして、ぼかす）。
        c.save()
        c.translate(discD * 0.012f, discD * 0.020f)
        drawShadowPath(c, arm, armW * 1.9f, 0x59000000, discD * 0.018f)
        c.restore()

        // アーム: 下地の暗い線 → シルバー → 上面の細いハイライト。
        fun stroke(width: Float, color: Int, cap: Paint.Cap = Paint.Cap.ROUND) {
            c.drawPath(arm, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = width
                strokeCap = cap
                this.color = color
            })
        }
        stroke(armW + maxOf(1.2f, discD * 0.010f), 0x99000000.toInt())
        stroke(armW, 0xFFC9CED5.toInt())
        stroke(armW * 0.45f, 0xE6FFFFFF.toInt())

        // ヘッドシェル（アームの向きに合わせて回す）。
        val angle = Math.toDegrees(
            Math.atan2((tipY - midY).toDouble(), (tipX - midX).toDouble())
        ).toFloat()
        val headW = discD * 0.175f
        val headH = discD * 0.062f
        c.save()
        c.rotate(angle, tipX, tipY)
        val head = RectF(
            tipX - headW * 0.30f, tipY - headH / 2f,
            tipX + headW * 0.70f, tipY + headH / 2f
        )
        val radius = headH * 0.32f
        // 影。
        c.drawRoundRect(
            RectF(head.left + discD * 0.008f, head.top + discD * 0.014f,
                head.right + discD * 0.008f, head.bottom + discD * 0.014f),
            radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x4D000000 }
        )
        // 黒ベース。
        c.drawRoundRect(head, radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF16181C.toInt()
        })
        // シルバーの天板（上側 55%）。黒ベースとの境目に細い暗い線。
        val plate = RectF(
            head.left + headH * 0.08f, head.top + headH * 0.09f,
            head.right - headH * 0.08f, head.top + headH * 0.55f
        )
        c.drawRoundRect(plate, radius * 0.7f, radius * 0.7f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    plate.left, plate.top, plate.right, plate.bottom,
                    0xFFF7F9FB.toInt(), 0xFFA7AEB6.toInt(), Shader.TileMode.CLAMP
                )
            })
        c.drawLine(
            plate.left, plate.bottom, plate.right, plate.bottom,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                strokeWidth = maxOf(0.6f, headH * 0.05f)
                color = 0x66000000
            }
        )
        // 先端の赤い針先（ヘッドの前端 = アームと反対側）。
        c.drawCircle(
            head.left + headH * 0.26f, head.centerY() + headH * 0.16f,
            headH * 0.20f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE23B3B.toInt() }
        )
        c.restore()

        // ピボット（台座 + 軸受け）。アームの付け根を隠すように最後に描く。
        val baseR = discD * 0.085f
        // 台座の影。
        c.drawCircle(pivotX + discD * 0.010f, pivotY + discD * 0.018f, baseR * 1.12f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    pivotX, pivotY, baseR * 1.12f,
                    intArrayOf(0x00000000, 0x59000000),
                    floatArrayOf(0.72f, 1f), Shader.TileMode.CLAMP
                )
            })
        // 台座（金属の円盤）。
        c.drawCircle(pivotX, pivotY, baseR, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                pivotX - baseR * 0.35f, pivotY - baseR * 0.40f, baseR * 1.7f,
                intArrayOf(0xFFFFFFFF.toInt(), 0xFFB9BFC7.toInt(), 0xFF6F757D.toInt()),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
            )
        })
        c.drawCircle(pivotX, pivotY, baseR, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = maxOf(0.8f, discD * 0.004f)
            color = 0x66000000
        })
        // 軸受け。
        val bearingR = baseR * 0.52f
        c.drawCircle(pivotX, pivotY, bearingR, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                pivotX - bearingR * 0.4f, pivotY - bearingR * 0.4f, bearingR * 1.8f,
                intArrayOf(0xFFE9EDF2.toInt(), 0xFF8E959D.toInt()),
                floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
            )
        })
        c.drawCircle(pivotX, pivotY, bearingR * 0.44f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF3A3F46.toInt()
        })
        c.drawCircle(pivotX - bearingR * 0.16f, pivotY - bearingR * 0.18f, bearingR * 0.13f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xD9FFFFFF.toInt() })
    }

    /** パスに沿った柔らかい影（ぼかし。BlurMaskFilter が使えない環境では薄い線で代用）。 */
    private fun drawShadowPath(c: Canvas, path: Path, width: Float, color: Int, blur: Float) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = width
            strokeCap = Paint.Cap.ROUND
            this.color = color
        }
        try {
            paint.maskFilter = android.graphics.BlurMaskFilter(blur, android.graphics.BlurMaskFilter.Blur.NORMAL)
        } catch (ignored: Throwable) {
            // ぼかせなくても、半透明の線で影らしく見せる。
        }
        c.drawPath(path, paint)
    }

    /** フロストガラスの丸ボタン（半透明白＋極細の白枠＋白アイコン）。 */
    private fun drawFrostButton(
        c: Canvas,
        context: Context,
        rect: RectF,
        iconRes: Int,
        discD: Float
    ) {
        val size = min(rect.width(), rect.height())
        c.drawCircle(rect.centerX(), rect.centerY(), size / 2f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x59FFFFFF })
        c.drawCircle(rect.centerX(), rect.centerY(), size / 2f - maxOf(0.4f, discD * 0.002f),
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = maxOf(0.8f, size * 0.035f)
                color = 0x99FFFFFF.toInt()
            })
        val icon = drawable(context, iconRes) ?: return
        icon.colorFilter = PorterDuffColorFilter(0xF2FFFFFF.toInt(), PorterDuff.Mode.SRC_IN)
        val inset = size * 0.30f
        icon.setBounds(
            (rect.left + inset).toInt(), (rect.top + inset).toInt(),
            (rect.right - inset).toInt(), (rect.bottom - inset).toInt()
        )
        icon.draw(c)
    }
    private fun scaled(rect: RectF, s: Float): RectF =
        RectF(rect.left * s, rect.top * s, rect.right * s, rect.bottom * s)
}
