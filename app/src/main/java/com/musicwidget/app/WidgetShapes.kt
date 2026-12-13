package com.musicwidget.app

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Region
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * v3.3-beta1: Material 3 Expressive の「形」カタログ。
 *
 * これまでジャケット・枠・ボタンの形は数種類の固定値だった。ここでは
 * 30 種類を超える形を **1つの正規化パス（0..1 の正方形）** として持ち、
 * ジャケット・ウィジェットの枠・ボタンのどれにも同じ形を使えるようにする。
 *
 *  - 図形はすべて [unitPath] が返す 0..1 のパスで定義する（Android の
 *    Path だけを使い、任意コードの実行はしない）。
 *  - 実際のサイズへは [path] が行列で拡大縮小する（ジャケットは正方形、
 *    枠は長方形。長方形では形が横に伸びるが、角の丸みは見た目どおり残る）。
 *  - 結果は [cachedPaths] に覚えておく（ウィジェット更新のたびに作り直さない）。
 *
 * 形の ID は保存値でもあるので、**既存の ID を消さない**（古い設定が
 * 残っていても [normalize] が近い形へ読み替える）。
 */
object WidgetShapes {

    // ------------------------------------------------------- 既存の ID（互換） --

    const val CIRCLE = "circle"
    const val SQUIRCLE = "squircle"
    const val SQUARE = "square"
    const val SCALLOP = "scallop"
    const val ROUND = "round"
    const val PILL = "pill"

    /** v3.3-beta1 で追加した形。 */
    const val ARCH = "arch"
    const val QUARTER = "quarter"
    const val LEAF = "leaf"
    const val DOME = "dome"
    const val ELLIPSE = "ellipse"
    const val BLOB = "blob"
    const val TRIANGLE = "triangle"
    const val DIAMOND = "diamond"
    const val HEXAGON = "hexagon"
    const val PENTAGON = "pentagon"
    const val HEPTAGON = "heptagon"
    const val OCTAGON = "octagon"
    const val SCALLOP4 = "scallop4"
    const val SCALLOP6 = "scallop6"
    const val SCALLOP8 = "scallop8"
    const val SCALLOP10 = "scallop10"
    const val SCALLOP16 = "scallop16"
    const val CLOVER = "clover"
    const val FLOWER = "flower"
    const val STAR5 = "star5"
    const val STAR8 = "star8"
    const val BURST = "burst"
    const val HEART = "heart"
    const val PIXEL = "pixel"
    const val ARROW = "arrow"
    const val BOWTIE = "bowtie"
    const val SHIELD = "shield"
    const val TEARDROP = "teardrop"
    const val EGG = "egg"

    /**
     * 設定のグリッドに並べる順番（参考スクショと同じ「丸い形 → 多角形 →
     * 花・星 → 記号」の流れ）。5列 × 5行 = 25 種類。
     *
     * v3.3-beta2: 本人がスクショにピンクの斜線を引いた 10 種類
     * （2行5列目 ellipse、4行4列目 scallop6、5行3〜5列目 scallop/clover/flower、
     * 6行3列目 burst、7行2〜5列目 bowtie/shield/teardrop/egg）を削除した。
     * 定数は古い保存値の読み替えのために残すが、[IDS] には入れない。
     */
    val IDS = listOf(
        CIRCLE, SQUIRCLE, ROUND, PILL, SQUARE,
        ARCH, QUARTER, LEAF, DOME,
        BLOB, TRIANGLE, DIAMOND, HEXAGON, PENTAGON,
        HEPTAGON, OCTAGON, SCALLOP4, SCALLOP8,
        SCALLOP10, SCALLOP16,
        STAR5, STAR8, HEART, PIXEL,
        ARROW
    )

    /**
     * v3.3-beta2: 削除した形の読み替え先（保存値が残っていても安全に描く）。
     * すべて [IDS] に含まれる形へ落とす。
     */
    private val RETIRED: Map<String, String> = mapOf(
        ELLIPSE to ROUND,
        SCALLOP6 to SCALLOP4,
        SCALLOP to SCALLOP16,
        CLOVER to SCALLOP4,
        FLOWER to SCALLOP8,
        BURST to STAR8,
        BOWTIE to DIAMOND,
        SHIELD to OCTAGON,
        TEARDROP to DOME,
        EGG to CIRCLE
    )

    /**
     * 古い保存値・旧定数の読み替え。
     *
     * 削除した形（[RETIRED]）は近い形へ、未知の値はスクワークルへ落とす。
     */
    fun normalize(value: String?): String = when {
        value == null -> SQUIRCLE
        IDS.contains(value) -> value
        RETIRED.containsKey(value) -> RETIRED.getValue(value)
        // 旧コンテナ（card）はラウンデッドへ。
        value == "card" -> ROUND
        else -> SQUIRCLE
    }

    fun isValid(value: String?): Boolean = value != null && IDS.contains(value)

    /** 設定画面に出す名前（文字列リソース）。 */
    fun labelRes(id: String): Int = when (normalize(id)) {
        CIRCLE -> R.string.shape_name_circle
        SQUIRCLE -> R.string.shape_name_squircle
        ROUND -> R.string.shape_name_round
        PILL -> R.string.shape_name_pill
        SQUARE -> R.string.shape_name_square
        ARCH -> R.string.shape_name_arch
        QUARTER -> R.string.shape_name_quarter
        LEAF -> R.string.shape_name_leaf
        DOME -> R.string.shape_name_dome
        ELLIPSE -> R.string.shape_name_ellipse
        BLOB -> R.string.shape_name_blob
        TRIANGLE -> R.string.shape_name_triangle
        DIAMOND -> R.string.shape_name_diamond
        HEXAGON -> R.string.shape_name_hexagon
        PENTAGON -> R.string.shape_name_pentagon
        HEPTAGON -> R.string.shape_name_heptagon
        OCTAGON -> R.string.shape_name_octagon
        SCALLOP4 -> R.string.shape_name_scallop4
        SCALLOP6 -> R.string.shape_name_scallop6
        SCALLOP8 -> R.string.shape_name_scallop8
        SCALLOP10 -> R.string.shape_name_scallop10
        SCALLOP16 -> R.string.shape_name_scallop16
        SCALLOP -> R.string.shape_name_scallop12
        CLOVER -> R.string.shape_name_clover
        FLOWER -> R.string.shape_name_flower
        STAR5 -> R.string.shape_name_star5
        STAR8 -> R.string.shape_name_star8
        BURST -> R.string.shape_name_burst
        HEART -> R.string.shape_name_heart
        PIXEL -> R.string.shape_name_pixel
        ARROW -> R.string.shape_name_arrow
        BOWTIE -> R.string.shape_name_bowtie
        SHIELD -> R.string.shape_name_shield
        TEARDROP -> R.string.shape_name_teardrop
        else -> R.string.shape_name_egg
    }

    // ------------------------------------------------------------- パス生成 --//

    private const val STEPS = 240
    private val cachedPaths = HashMap<String, Path>()

    /**
     * 0..1 の正方形に収まる形のパス。同じ ID は一度だけ作る。
     *
     * 返す Path は共有インスタンスなので、呼び出し側で書き換えないこと
     * （実寸へ移すときは [path] がコピーする）。
     */
    @Synchronized
    fun unitPath(id: String): Path {
        val key = normalize(id)
        cachedPaths[key]?.let { return it }
        val path = build(key)
        if (cachedPaths.size > 80) cachedPaths.clear()
        cachedPaths[key] = path
        return path
    }

    /** 実寸の矩形に合わせた形（新しい Path を返す）。 */
    fun path(id: String, rect: RectF): Path {
        val out = Path()
        val matrix = Matrix()
        matrix.setScale(rect.width(), rect.height())
        matrix.postTranslate(rect.left, rect.top)
        out.set(unitPath(id))
        out.transform(matrix)
        return out
    }

    /** 実寸の一辺 [size] の正方形に描く。 */
    fun draw(canvas: Canvas, id: String, rect: RectF, paint: Paint) {
        canvas.drawPath(path(id, rect), paint)
    }

    // ------------------------------------------------------------ 個別の形 --//

    private fun build(id: String): Path = when (id) {
        CIRCLE -> Path().apply { addOval(RectF(0.02f, 0.02f, 0.98f, 0.98f), Path.Direction.CW) }
        SQUIRCLE -> roundRect(0.30f)
        ROUND -> roundRect(0.20f)
        PILL -> roundRect(0.50f)
        SQUARE -> roundRect(0.07f)
        ARCH -> cornerRect(floatArrayOf(0.50f, 0.50f, 0.06f, 0.06f))
        QUARTER -> cornerRect(floatArrayOf(0.06f, 0.50f, 0.50f, 0.50f))
        LEAF -> cornerRect(floatArrayOf(0.50f, 0.06f, 0.50f, 0.06f))
        DOME -> Path().apply {
            // 下が平らな半円（おわん）。
            moveTo(0.02f, 1f)
            lineTo(0.02f, 0.5f)
            arcTo(RectF(0.02f, 0f, 0.98f, 0.98f), 180f, 180f, false)
            lineTo(0.98f, 1f)
            close()
        }
        ELLIPSE -> Path().apply {
            addOval(RectF(0.06f, 0.22f, 0.94f, 0.78f), Path.Direction.CW)
            transform(Matrix().apply { setRotate(-45f, 0.5f, 0.5f) })
        }
        BLOB -> polar { t -> 0.90f + 0.08f * cos(3f * t) + 0.03f * cos(5f * t) }
        TRIANGLE -> roundedPolygon(
            listOf(PointF(0.5f, 0.06f), PointF(0.96f, 0.9f), PointF(0.04f, 0.9f)), 0.07f
        )
        DIAMOND -> roundedPolygon(
            listOf(PointF(0.5f, 0.02f), PointF(0.98f, 0.5f), PointF(0.5f, 0.98f), PointF(0.02f, 0.5f)),
            0.05f
        )
        HEXAGON -> roundedPolygon(polygonPoints(6), 0.04f)
        PENTAGON -> roundedPolygon(polygonPoints(5), 0.04f)
        HEPTAGON -> roundedPolygon(polygonPoints(7), 0.04f)
        OCTAGON -> roundedPolygon(polygonPoints(8), 0.04f)
        SCALLOP4 -> polar { t -> 0.80f + 0.20f * cos(4f * t) }
        SCALLOP6 -> polar { t -> 0.82f + 0.18f * cos(6f * t) }
        SCALLOP8 -> polar { t -> 0.84f + 0.16f * cos(8f * t) }
        SCALLOP10 -> polar { t -> 0.86f + 0.14f * cos(10f * t) }
        SCALLOP16 -> polar { t -> 0.89f + 0.11f * cos(16f * t) }
        // v3.2 までのスカラップ（12 ローブ）。Shapes.scallopPath と同じ式。
        SCALLOP -> polar { t -> 0.86f + 0.14f * cos(12f * t) }
        CLOVER -> polar { t -> 0.68f + 0.32f * cos(4f * t) }
        FLOWER -> polar { t -> 0.62f + 0.38f * cos(6f * t) }
        STAR5 -> starPolygon(5, 0.48f, 0.20f)
        STAR8 -> starPolygon(8, 0.48f, 0.30f)
        BURST -> polar { t -> 0.60f + 0.40f * cos(12f * t) }
        HEART -> Path().apply {
            // 上に2つの丸い山、下に1つのとがり。左右対称。
            moveTo(0.5f, 0.96f)
            cubicTo(0.10f, 0.66f, 0.0f, 0.30f, 0.22f, 0.16f)
            cubicTo(0.36f, 0.06f, 0.48f, 0.14f, 0.5f, 0.30f)
            cubicTo(0.52f, 0.14f, 0.64f, 0.06f, 0.78f, 0.16f)
            cubicTo(1.0f, 0.30f, 0.90f, 0.66f, 0.5f, 0.96f)
            close()
        }
        PIXEL -> Path().apply {
            // 円を 1/8 の格子に量子化した、カクカクの丸（ピクセル形）。
            val grid = 8f
            fun snap(v: Float) = kotlin.math.round((0.5f + 0.47f * v) * grid) / grid
            for (i in 0 until 24) {
                val t = 2.0 * PI * i / 24
                val x = snap(cos(t).toFloat())
                val y = snap(sin(t).toFloat())
                if (i == 0) moveTo(x, y) else lineTo(x, y)
            }
            close()
        }
        ARROW -> roundedPolygon(
            listOf(PointF(0.12f, 0.06f), PointF(0.94f, 0.5f), PointF(0.12f, 0.94f)), 0.06f
        )
        BOWTIE -> Path().apply {
            moveTo(0.5f, 0.5f)
            cubicTo(0.36f, 0.14f, 0.06f, 0.04f, 0.06f, 0.5f)
            cubicTo(0.06f, 0.96f, 0.36f, 0.86f, 0.5f, 0.5f)
            cubicTo(0.64f, 0.14f, 0.94f, 0.04f, 0.94f, 0.5f)
            cubicTo(0.94f, 0.96f, 0.64f, 0.86f, 0.5f, 0.5f)
            close()
        }
        SHIELD -> Path().apply {
            moveTo(0.5f, 0.03f)
            lineTo(0.95f, 0.17f)
            lineTo(0.95f, 0.52f)
            quadTo(0.95f, 0.84f, 0.5f, 0.98f)
            quadTo(0.05f, 0.84f, 0.05f, 0.52f)
            lineTo(0.05f, 0.17f)
            close()
        }
        TEARDROP -> Path().apply {
            moveTo(0.5f, 0.02f)
            cubicTo(0.88f, 0.26f, 0.96f, 0.62f, 0.5f, 0.98f)
            cubicTo(0.04f, 0.62f, 0.12f, 0.26f, 0.5f, 0.02f)
            close()
        }
        else -> Path().apply {
            // EGG: 上が細い卵。
            moveTo(0.5f, 0.02f)
            cubicTo(0.82f, 0.10f, 0.98f, 0.56f, 0.5f, 0.98f)
            cubicTo(0.02f, 0.56f, 0.18f, 0.10f, 0.5f, 0.02f)
            close()
        }
    }

    /** 角ごとの丸み（[左上, 右上, 右下, 左下]。0.5 = 一辺の半分）。 */
    private fun cornerRect(radii: FloatArray): Path = Path().apply {
        val r = radii.map { it * 1f }
        addRoundRect(
            RectF(0f, 0f, 1f, 1f),
            floatArrayOf(r[0], r[0], r[1], r[1], r[2], r[2], r[3], r[3]),
            Path.Direction.CW
        )
    }

    private fun roundRect(radius: Float): Path = cornerRect(floatArrayOf(radius, radius, radius, radius))

    /** 円周上の多角形（頂点が上に来る向き）。 */
    private fun polygonPoints(sides: Int): List<PointF> {
        val points = ArrayList<PointF>(sides)
        for (i in 0 until sides) {
            val angle = (-PI / 2 + 2 * PI * i / sides)
            points += PointF(
                (0.5f + 0.47f * cos(angle)).toFloat(),
                (0.5f + 0.47f * sin(angle)).toFloat()
            )
        }
        return points
    }

    /** 角を丸めた多角形（[radius] は正規化座標の丸み）。 */
    private fun roundedPolygon(points: List<PointF>, radius: Float): Path = Path().apply {
        if (points.size < 3) return@apply
        fun dist(a: PointF, b: PointF) = kotlin.math.hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble()).toFloat()
        fun toward(from: PointF, to: PointF, d: Float): PointF {
            val len = dist(from, to)
            if (len <= 0.0001f) return PointF(from.x, from.y)
            val k = (d / len).coerceIn(0f, 0.45f)
            return PointF(from.x + (to.x - from.x) * k, from.y + (to.y - from.y) * k)
        }
        val n = points.size
        for (i in 0 until n) {
            val prev = points[(i - 1 + n) % n]
            val cur = points[i]
            val next = points[(i + 1) % n]
            val start = toward(cur, prev, radius)
            val end = toward(cur, next, radius)
            if (i == 0) moveTo(start.x, start.y) else lineTo(start.x, start.y)
            quadTo(cur.x, cur.y, end.x, end.y)
        }
        close()
    }

    /** とがった星形（外径 [outer]、内径 [inner] を交互に）。 */
    private fun starPolygon(points: Int, outer: Float, inner: Float): Path = Path().apply {
        for (i in 0 until points * 2) {
            val angle = -PI / 2 + PI * i / points
            val r = if (i % 2 == 0) outer else inner
            val x = (0.5f + r * cos(angle)).toFloat()
            val y = (0.5f + r * sin(angle)).toFloat()
            if (i == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }

    /**
     * 極座標の花形（θ ごとの半径 [radiusAt] は 0..1。1 で一辺いっぱい）。
     *
     * v3.3-beta1: 以前は「0.91±0.09」のような値をそのまま半径にしていたため、
     * 0.5 を超える値が全部 0.5 に丸められ、花形がただの円になっていた。
     * ここで 0.5 を掛けて、振幅がそのまま見た目に出るようにする。
     */
    private fun polar(radiusAt: (Float) -> Float): Path = Path().apply {
        for (i in 0 until STEPS) {
            val t = (2.0 * PI * i / STEPS).toFloat()
            val r = (radiusAt(t) * 0.5f).coerceIn(0.05f, 0.5f)
            val x = 0.5f + r * cos(t)
            val y = 0.5f + r * sin(t)
            if (i == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }

    // ============================================================ 全面ジャケット --//

    /**
     * v3.3-beta2: 短辺基準の角丸でウィジェット全面を埋める形（長方形の枠）。
     *
     * これらは横長・縦長のセルにそのまま当てはめてよい（角の丸みだけを
     * 短辺で決めるので、ラグビーボール型の歪みにならない）。
     */
    private val FULL_BLEED: Set<String> = setOf(
        SQUIRCLE, ROUND, PILL, SQUARE, ARCH, QUARTER, LEAF, DOME, PIXEL
    )

    /** 全面に敷いてよい形か（false なら等比の形として中央の正方形に収める）。 */
    fun isFullBleed(shape: String): Boolean = FULL_BLEED.contains(normalize(shape))

    /** 角ごとの丸み（短辺に対する割合。[左上, 右上, 右下, 左下]）。 */
    private fun cornerFractions(id: String): FloatArray = when (normalize(id)) {
        SQUARE -> floatArrayOf(0.07f, 0.07f, 0.07f, 0.07f)
        ROUND -> floatArrayOf(0.20f, 0.20f, 0.20f, 0.20f)
        SQUIRCLE -> floatArrayOf(0.30f, 0.30f, 0.30f, 0.30f)
        PILL -> floatArrayOf(0.50f, 0.50f, 0.50f, 0.50f)
        ARCH -> floatArrayOf(0.50f, 0.50f, 0.06f, 0.06f)
        QUARTER -> floatArrayOf(0.06f, 0.50f, 0.50f, 0.50f)
        LEAF -> floatArrayOf(0.50f, 0.06f, 0.50f, 0.06f)
        DOME -> floatArrayOf(0.50f, 0.50f, 0.02f, 0.02f)
        PIXEL -> floatArrayOf(0.12f, 0.12f, 0.12f, 0.12f)
        else -> floatArrayOf(0.30f, 0.30f, 0.30f, 0.30f)
    }

    /** 短辺基準の角丸を持つ長方形のパス（実寸）。 */
    private fun fullBleedPath(id: String, rect: RectF): Path {
        val side = minOf(rect.width(), rect.height())
        val f = cornerFractions(id)
        val radii = floatArrayOf(
            f[0] * side, f[0] * side,
            f[1] * side, f[1] * side,
            f[2] * side, f[2] * side,
            f[3] * side, f[3] * side
        )
        return Path().apply {
            addRoundRect(RectF(rect), radii, Path.Direction.CW)
        }
    }

    /** 中央の正方形（長辺の中央に置く）。 */
    private fun centeredSquare(rect: RectF): RectF {
        val side = minOf(rect.width(), rect.height())
        return RectF(
            rect.centerX() - side / 2f,
            rect.centerY() - side / 2f,
            rect.centerX() + side / 2f,
            rect.centerY() + side / 2f
        )
    }

    /** 全面ジャケットの1枚絵の配置（切り抜きの形と、曲名を置いてよい帯）。 */
    data class CoverFrame(
        /** 切り抜きの形（実寸）。 */
        val path: Path,
        /** 形を当てはめた矩形（全面 or 中央の正方形）。 */
        val rect: RectF,
        /** 等比の形を中央の正方形に収めたか。 */
        val square: Boolean,
        /** 曲名を置いてよい帯（実寸）。この帯に文字を収める。 */
        val titleBand: RectF
    )

    /**
     * v3.3-beta2: 全面ジャケットの形を、セルの実寸に合わせて決める。
     *
     * - 長方形系（スクワークル・ラウンド・ピル・スクエア・アーチ等）は、
     *   短辺基準の角丸で **ウィジェット全体** を埋める（横長でも楕円にならない）。
     * - 円・星・ハート等の等比の形は、**短辺の正方形** に収めて中央に置く
     *   （横長セルでもラグビーボール型に引き伸ばさない）。
     * - 曲名は、実際の形の内側に収まる帯を探して返す（形からはみ出させない）。
     */
    fun coverFrame(shape: String, width: Float, height: Float): CoverFrame {
        val full = RectF(0f, 0f, width, height)
        val normalized = normalize(shape)
        val bleed = isFullBleed(normalized)
        val rect = if (bleed) full else centeredSquare(full)
        val path = if (bleed) fullBleedPath(normalized, rect) else path(normalized, rect)
        return CoverFrame(
            path = path,
            rect = rect,
            square = !bleed,
            titleBand = titleBand(path, normalized, rect, width, height, bleed)
        )
    }

    /**
     * 形の内側に収まる曲名の帯を探す。
     *
     * 長方形系は下端（角丸の内側）、等比の形は下寄り → 中央の順に試し、
     * 四隅が形の内側に入る最初の帯を使う。どれも入らなければ中央に小さく。
     */
    private fun titleBand(
        path: Path,
        id: String,
        frame: RectF,
        fullWidth: Float,
        fullHeight: Float,
        bleed: Boolean
    ): RectF {
        val side = minOf(frame.width(), frame.height())
        val bandH = (side * 0.30f).coerceAtMost(frame.height() * 0.34f)
        if (bleed) {
            // 角丸の分だけ左右を内側へ。ピルは左右の丸みが大きい。
            val inset = if (id == PILL) side * 0.22f else side * 0.10f
            val bottom = 0.10f * side
            return RectF(
                frame.left + inset,
                frame.bottom - bottom - bandH,
                frame.right - inset,
                frame.bottom - bottom
            )
        }
        // 等比の形: 下寄り〜中央の候補のうち、形の内側に完全に入る
        // **いちばん広い帯** を選ぶ（下寄りを少し優先）。円のように下が狭い形は、
        // 中央の広い位置に文字が来る。
        val anchors = floatArrayOf(0.84f, 0.74f, 0.62f, 0.5f)
        val widths = floatArrayOf(0.86f, 0.68f, 0.5f, 0.34f)
        var best: RectF? = null
        var bestScore = 0f
        for (anchor in anchors) {
            for (wf in widths) {
                val bw = frame.width() * wf
                val cy = frame.top + frame.height() * anchor
                val band = RectF(
                    frame.centerX() - bw / 2f,
                    cy - bandH / 2f,
                    frame.centerX() + bw / 2f,
                    cy + bandH / 2f
                )
                if (!inside(path, band, fullWidth, fullHeight)) continue
                // 面積（幅）を優先し、下寄りを少し加点する。
                val score = bw * (1f + 0.12f * anchor)
                if (score > bestScore) {
                    bestScore = score
                    best = band
                }
            }
        }
        best?.let { return it }
        val bw = frame.width() * 0.26f
        return RectF(
            frame.centerX() - bw / 2f,
            frame.centerY() - bandH / 2f,
            frame.centerX() + bw / 2f,
            frame.centerY() + bandH / 2f
        )
    }

    /**
     * 長方形 [rect] が形 [path] の内側に完全に入るか。
     *
     * v3.3-beta2: Region の差分演算（op）は環境によって結果が変わることがあるため、
     * **点が入っているか**（[Region.contains]）を格子状に確かめる方式にした。
     * 四隅＋辺＋内部の 5×3 点がすべて内側なら「入っている」とみなす。
     */
    private fun inside(path: Path, rect: RectF, clipWidth: Float, clipHeight: Float): Boolean {
        if (rect.width() <= 0f || rect.height() <= 0f) return false
        return try {
            val clip = Region(
                0, 0,
                clipWidth.toInt().coerceAtLeast(1),
                clipHeight.toInt().coerceAtLeast(1)
            )
            val region = Region()
            if (!region.setPath(path, clip)) return false
            for (gy in 0..2) {
                for (gx in 0..4) {
                    val x = rect.left + rect.width() * gx / 4f
                    val y = rect.top + rect.height() * gy / 2f
                    if (!region.contains(x.toInt(), y.toInt())) return false
                }
            }
            true
        } catch (t: Throwable) {
            false
        }
    }

    /**
     * v3.3-beta2: M3 のウィジェット枠が円・星などの等比の形のときに、
     * 中身が枠からはみ出さないための均等な余白（px）。
     *
     * 中央の矩形を徐々に小さくして「形の内側に完全に入る大きさ」を探し、
     * 左右・上下の余白として返す。行き過ぎないよう上限（[maxFraction]）を設ける。
     */
    fun contentInsetPx(
        shape: String,
        widthPx: Float,
        heightPx: Float,
        maxFraction: Float = 0.20f
    ): Pair<Float, Float> {
        val normalized = normalize(shape)
        if (isFullBleed(normalized)) return 0f to 0f
        val full = RectF(0f, 0f, widthPx, heightPx)
        val square = centeredSquare(full)
        val path = path(normalized, square)
        // 形の内側に完全に入る最大の中央矩形を2分探索で探す。
        // 最初から入らない場合は、最も小さい候補（[lo]）を採用する。
        var bestScale = 0.45f
        var lo = 0.45f
        var hi = 1f
        // 8回の2分探索（描画のたびに呼ばれても軽い）。
        repeat(8) {
            val mid = (lo + hi) / 2f
            val box = RectF(
                full.centerX() - widthPx * mid / 2f,
                full.centerY() - heightPx * mid / 2f,
                full.centerX() + widthPx * mid / 2f,
                full.centerY() + heightPx * mid / 2f
            )
            if (inside(path, box, widthPx, heightPx)) {
                bestScale = mid
                lo = mid
            } else {
                hi = mid
            }
        }
        val insetX = (widthPx * (1f - bestScale) / 2f).coerceIn(0f, widthPx * maxFraction)
        val insetY = (heightPx * (1f - bestScale) / 2f).coerceIn(0f, heightPx * maxFraction)
        return insetX to insetY
    }
}
