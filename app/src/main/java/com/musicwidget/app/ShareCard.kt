package com.musicwidget.app

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream

/**
 * v3.2-bate9: Music Now の共有カード（本人承認済みの案B）。
 *
 *  - ライト背景（#F4F6FB）に白い角丸カードを2枚。
 *  - 上段: 期間（2026年12月 など）・合計再生時間・再生回数・隙間ゼロの棒グラフ＋
 *          右上がりの矢印。**「Music Now」のロゴ・文字列は入れない**（本人の指定）。
 *  - 1枚目: よく聴いた曲（1〜5位・回数）
 *  - 2枚目: よく聴いたアーティスト（1〜5位・回数と時間）
 *
 * v3.2-bate13: コンプライアンス対応で、共有画像から **アルバムアート（ジャケット
 * 画像）を削除** した。外部へ渡るのは曲名・アーティスト名・再生回数・再生時間
 * などの集計値だけで、ジャケット画像は含まない。曲名は空いた幅まで使える。
 * （ウィジェット本体と at Music 画面内のジャケット表示はそのまま。）
 *
 * 画像はアプリのキャッシュ（`cacheDir/share/`）に PNG で書き、[FileProvider] を
 * 通した `ACTION_SEND`（image/png）で共有シートを開く。外部へ出すのは、本人が
 * 共有シートで選んだ相手だけ。
 */
object ShareCard {

    const val WIDTH = 1080

    private const val BG = 0xFFF4F6FB.toInt()
    private const val CARD = 0xFFFFFFFF.toInt()
    private const val INK = 0xFF1B1D22.toInt()
    private const val SUB = 0xFF6B7280.toInt()
    private const val ACCENT = 0xFF2F5BFF.toInt()
    private const val ACCENT_END = 0xFF8B5CF6.toInt()
    private const val TRACK = 0xFFDDE4F5.toInt()
    private const val FOOTER = 0xFF9AA3B2.toInt()

    /** v3.3.1: 共有カードの棒グラフの高さの上限（グラフ領域に対する割合）。 */
    internal const val CHART_BAR_MAX_FRACTION = 0.82f

    private const val MARGIN = 64f
    private const val CARD_LEFT = MARGIN
    private const val CARD_RIGHT = WIDTH - MARGIN
    private const val CARD_RADIUS = 40f

    /**
     * カードに載る文字（テスト用）。「Music Now」を含まないことを確かめる。
     */
    data class Labels(
        val period: String,
        val duration: String,
        val plays: String,
        val songsTitle: String,
        val artistsTitle: String,
        val footer: String,
        val songLines: List<String>,
        val artistLines: List<String>
    )

    fun labels(
        context: Context,
        snapshot: MusicNowRepository.MonthSnapshot,
        period: MusicNowRepository.Period
    ): Labels = Labels(
        period = MusicNowRepository.periodTitle(period),
        duration = durationText(snapshot.totalSeconds),
        plays = context.getString(R.string.share_card_plays, snapshot.totalPlays),
        songsTitle = context.getString(R.string.music_now_top_songs),
        artistsTitle = context.getString(R.string.music_now_top_artists),
        footer = context.getString(R.string.share_card_footer),
        songLines = snapshot.songs.take(5).map { song ->
            "${song.title} · ${context.getString(R.string.music_now_plays, song.plays)}"
        },
        artistLines = snapshot.artists.take(5).map { artist ->
            "${artist.artist} · ${context.getString(
                R.string.music_now_plays_time, artist.plays, durationText(artist.seconds)
            )}"
        }
    )

    /**
     * 1枚の PNG（幅 [WIDTH]）を描く。高さは曲・アーティストの件数で決まる。
     */
    fun render(
        context: Context,
        snapshot: MusicNowRepository.MonthSnapshot,
        period: MusicNowRepository.Period,
        days: List<MusicNowRepository.DayStat> = emptyList()
    ): Bitmap {
        val text = labels(context, snapshot, period)
        val songs = snapshot.songs.take(5)
        val artists = snapshot.artists.take(5)

        val top = 72f
        val heroBottom = 380f
        val songsTop = 430f
        val songsHeight = 96f + songs.size.coerceAtLeast(1) * 92f + 28f
        val artistsTop = songsTop + songsHeight + 34f
        val artistsHeight = 96f + artists.size.coerceAtLeast(1) * 92f + 24f
        val footerY = artistsTop + artistsHeight + 92f
        val height = (footerY + 40f).toInt()

        val bitmap = Bitmap.createBitmap(WIDTH, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(BG)

        val font = Typeface.create("sans-serif", Typeface.NORMAL)
        val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        val bold = Typeface.create("sans-serif", Typeface.BOLD)

        // ---- 上段: 期間・合計時間・回数・グラフ ----
        val periodPaint = paint(40f, SUB, medium)
        canvas.drawText(text.period, MARGIN, top + 46f, periodPaint)

        val durationPaint = paint(94f, INK, bold)
        canvas.drawText(text.duration, MARGIN, top + 190f, shrink(durationPaint, text.duration, 560f))

        val playsPaint = paint(42f, SUB, medium)
        canvas.drawText(text.plays, MARGIN, top + 262f, playsPaint)

        // 右上: 隙間ゼロの棒グラフ＋右上がりの矢印（画面の TrendGraph と同じ考え方）。
        drawChart(
            canvas,
            RectF(640f, top + 30f, CARD_RIGHT - 8f, heroBottom - 30f),
            barHeights(days, snapshot.totalSeconds)
        )

        // ---- よく聴いた曲 ----
        drawCard(canvas, songsTop, songsTop + songsHeight)
        canvas.drawText(text.songsTitle, CARD_LEFT + 40f, songsTop + 70f, paint(42f, INK, bold))
        drawSongs(canvas, snapshot, songs, songsTop + 96f, font, medium, bold)

        // ---- よく聴いたアーティスト ----
        drawCard(canvas, artistsTop, artistsTop + artistsHeight)
        canvas.drawText(
            text.artistsTitle, CARD_LEFT + 40f, artistsTop + 70f, paint(42f, INK, bold)
        )
        drawArtists(canvas, artists, artistsTop + 96f, font, medium, bold)

        // ---- フッター ----
        canvas.drawText(text.footer, MARGIN, footerY, paint(30f, FOOTER, medium))
        return bitmap
    }

    private fun drawCard(canvas: Canvas, top: Float, bottom: Float) {
        canvas.drawRoundRect(
            RectF(CARD_LEFT, top, CARD_RIGHT, bottom),
            CARD_RADIUS, CARD_RADIUS, paint(0f, CARD, Typeface.DEFAULT).apply {
                style = Paint.Style.FILL
                color = CARD
            }
        )
    }

    private fun drawSongs(
        canvas: Canvas,
        snapshot: MusicNowRepository.MonthSnapshot,
        songs: List<MusicNowRepository.SongStat>,
        startY: Float,
        font: Typeface,
        medium: Typeface,
        bold: Typeface
    ) {
        if (songs.isEmpty()) {
            canvas.drawText(
                "まだ記録がありません", CARD_LEFT + 40f, startY + 46f, paint(34f, SUB, font)
            )
            return
        }
        val rankPaint = paint(34f, SUB, bold)
        val titlePaint = paint(36f, INK, bold)
        val playsPaint = paint(32f, ACCENT, bold)
        val rowStep = 92f
        // v3.2-bate13: ジャケ写を置かないので、曲名はカードの右端近くまで使える
        // （右端には回数の列を残す）。
        val playsLeft = CARD_RIGHT - 40f - 96f
        val textMax = playsLeft - 20f - (CARD_LEFT + 84f)
        songs.forEachIndexed { index, song ->
            val y = startY + 62f + index * rowStep
            canvas.drawText(
                "${index + 1}",
                CARD_LEFT + 40f,
                y,
                rankPaint.apply { color = if (index == 0) ACCENT else SUB }
            )
            val title = ellipsize(titlePaint, song.title, textMax)
            canvas.drawText(title, CARD_LEFT + 84f, y, titlePaint)
            canvas.drawText(
                "${song.plays}回",
                CARD_RIGHT - 40f,
                y,
                playsPaint.apply { textAlign = Paint.Align.RIGHT }
            )
        }
    }

    private fun drawArtists(
        canvas: Canvas,
        artists: List<MusicNowRepository.ArtistStat>,
        startY: Float,
        font: Typeface,
        medium: Typeface,
        bold: Typeface
    ) {
        if (artists.isEmpty()) {
            canvas.drawText(
                "まだ記録がありません", CARD_LEFT + 40f, startY + 46f, paint(34f, SUB, font)
            )
            return
        }
        val rankPaint = paint(34f, SUB, bold)
        val namePaint = paint(36f, INK, bold)
        val detailPaint = paint(30f, SUB, medium)
        val rowStep = 92f
        artists.forEachIndexed { index, artist ->
            val y = startY + 62f + index * rowStep
            canvas.drawText(
                "${index + 1}",
                CARD_LEFT + 40f,
                y,
                rankPaint.apply { color = if (index == 0) ACCENT else SUB }
            )
            val detail = "${artist.plays}回 ・ ${durationText(artist.seconds)}"
            val detailWidth = detailPaint.measureText(detail)
            canvas.drawText(detail, CARD_RIGHT - 40f, y, detailPaint.apply {
                textAlign = Paint.Align.RIGHT
            })
            val nameMax = CARD_RIGHT - 40f - detailWidth - 24f - (CARD_LEFT + 84f)
            canvas.drawText(
                ellipsize(namePaint, artist.artist, nameMax), CARD_LEFT + 84f, y, namePaint
            )
        }
    }

    /** 隙間 0dp の棒グラフ＋右上がりの矢印（各バーの上端をたどる）。 */
    private fun drawChart(canvas: Canvas, area: RectF, heights: List<Float>) {
        val count = heights.size.coerceAtLeast(1)
        val barW = area.width() / count
        val bottom = area.bottom
        val maxBar = area.height() * CHART_BAR_MAX_FRACTION
        val barPaint = paint(0f, TRACK, Typeface.DEFAULT)
        heights.forEachIndexed { index, value ->
            val h = (maxBar * value).coerceAtLeast(6f)
            val left = area.left + index * barW
            val top = bottom - h
            val radius = minOf(barW * 0.5f, 10f)
            val path = Path().apply {
                moveTo(left, bottom)
                lineTo(left, top + radius)
                quadTo(left, top, left + radius, top)
                lineTo(left + barW - radius, top)
                quadTo(left + barW, top, left + barW, top + radius)
                lineTo(left + barW, bottom)
                close()
            }
            canvas.drawPath(path, barPaint)
        }

        // 矢印: 7日分すべてを、実データの各バーの上端に沿ってたどる。
        // v3.3.1: 以前は最後の点だけ右上へ強制的に跳ね上げ、さらに全体を
        // 0.08h 上へ浮かせていた（本人の「共有画面のグラフの矢印がおかしい」）。
        // 棒と同じ高さの式を使い、最後の日も実データどおりにする。
        val points = chartPoints(area, heights)

        val stroke = 8f
        val tip = points.last()
        val prev = points[points.size - 2]
        val dx = tip.first - prev.first
        val dy = tip.second - prev.second
        val len = kotlin.math.sqrt(dx * dx + dy * dy).coerceAtLeast(0.001f)
        val ux = dx / len
        val uy = dy / len
        val headLen = 30f
        val headHalf = 17f
        val baseX = tip.first - ux * headLen
        val baseY = tip.second - uy * headLen

        val line = Path().apply {
            moveTo(points.first().first, points.first().second)
            for (i in 1 until points.size - 1) lineTo(points[i].first, points[i].second)
            lineTo(baseX, baseY)
        }
        val arrowPaint = paint(0f, ACCENT, Typeface.DEFAULT).apply {
            style = Paint.Style.STROKE
            strokeWidth = stroke
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            shader = LinearGradient(
                points.first().first, points.first().second,
                tip.first, tip.second,
                ACCENT, ACCENT_END, Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(line, arrowPaint)

        val nx = -uy
        val ny = ux
        val head = Path().apply {
            moveTo(tip.first, tip.second)
            lineTo(baseX + nx * headHalf, baseY + ny * headHalf)
            lineTo(baseX - nx * headHalf, baseY - ny * headHalf)
            close()
        }
        canvas.drawPath(head, arrowPaint.apply { style = Paint.Style.FILL })
    }

    /**
     * v3.3.1: 共有カードのグラフの矢印の頂点（各バーの横中央・上端）。
     *
     * [heights] は [barHeights] の値（0..1）。棒の高さと同じ式
     * `max(6f, 領域の高さ * [CHART_BAR_MAX_FRACTION] * value)` を使うので、
     * 矢印は各バーの上端にぴったり沿う。最後の点も実データのまま（強制跳ね上げなし）。
     */
    internal fun chartPoints(
        area: RectF,
        heights: List<Float>
    ): List<Pair<Float, Float>> {
        val count = heights.size.coerceAtLeast(1)
        val barW = area.width() / count
        val bottom = area.bottom
        val maxBar = area.height() * CHART_BAR_MAX_FRACTION
        val points = ArrayList<Pair<Float, Float>>(heights.size)
        heights.forEachIndexed { index, value ->
            val x = area.left + barW * index + barW * 0.5f
            val barTop = bottom - (maxBar * value).coerceAtLeast(6f)
            points += x to barTop
        }
        return points
    }

    private fun paint(size: Float, color: Int, typeface: Typeface): Paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = size
            this.typeface = typeface
            textAlign = Paint.Align.LEFT
        }

    /** [maxWidth] に収まるよう、末尾を「…」にする。 */
    private fun ellipsize(paint: Paint, text: String, maxWidth: Float): String {
        if (maxWidth <= 0f || paint.measureText(text) <= maxWidth) return text
        var end = text.length
        while (end > 1 && paint.measureText(text.substring(0, end) + "…") > maxWidth) end--
        return text.substring(0, end) + "…"
    }

    /** 文字が大きすぎてはみ出すときだけ縮める（拡大はしない）。 */
    private fun shrink(paint: Paint, text: String, maxWidth: Float): Paint {
        var size = paint.textSize
        while (size > 40f && paint.measureText(text) > maxWidth) {
            size -= 4f
            paint.textSize = size
        }
        return paint
    }

    // ------------------------------------------------------------- 保存・共有 --//

    /**
     * v3.2-bate14: 共有画像をキャッシュに残しておく期間（7日）。
     *
     * 共有シートに渡した直後は消せない（相手のアプリが読みに来る）ので、
     * **次の共有画像を作ったとき**に、7日を過ぎた古いファイルだけを消す。
     */
    internal const val SHARE_KEEP_MS = 7L * 24L * 60L * 60L * 1000L

    /** 共有画像の置き場（`cacheDir/share/`）。 */
    internal fun shareDir(context: Context): File = File(context.cacheDir, "share")

    /** キャッシュに PNG を書く（`cacheDir/share/music-now-<期間>.png`）。 */
    fun save(context: Context, bitmap: Bitmap, period: MusicNowRepository.Period): File {
        val dir = shareDir(context).apply { mkdirs() }
        // v3.2-bate14: 古い共有画像は、新しい画像を作るときに片付ける
        // （共有シートに出したばかりのものは、7日経つまで残す）。
        pruneOld(context)
        val name = "music-now-" + period.id.replace(':', '-').replace('/', '-') + ".png"
        val file = File(dir, name)
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return file
    }

    /**
     * v3.2-bate14: [SHARE_KEEP_MS]（7日）より古い共有画像を消す。
     * 消した枚数を返す。ファイルが無ければ何もしない。
     */
    internal fun pruneOld(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        keepMs: Long = SHARE_KEEP_MS
    ): Int {
        val dir = shareDir(context)
        val files = try {
            dir.listFiles()
        } catch (t: Throwable) {
            null
        } ?: return 0
        var removed = 0
        for (file in files) {
            try {
                if (file.isFile && nowMs - file.lastModified() > keepMs && file.delete()) {
                    removed++
                }
            } catch (t: Throwable) {
                // 消せないファイルは残す（次の共有で再挑戦する）。
            }
        }
        return removed
    }

    /**
     * v3.2-bate14: 共有画像のキャッシュをすべて消す（アプリの完全初期化で呼ぶ）。
     *
     * 共有シートが開いている最中に呼ばれることはない（完全初期化は画面から
     * 操作するため）。消せないときは false。
     */
    fun clear(context: Context): Boolean {
        val dir = shareDir(context)
        val files = try {
            dir.listFiles()
        } catch (t: Throwable) {
            null
        }
        files?.forEach { file ->
            try {
                if (file.isFile) file.delete()
            } catch (t: Throwable) {
                // 1枚消せなくても、他は消す。
            }
        }
        return try {
            !dir.exists() || (dir.listFiles()?.isEmpty() != false && dir.delete())
        } catch (t: Throwable) {
            false
        }
    }

    /**
     * 共有シートを開く Intent（FileProvider 経由・読み取りだけ許可）。
     *
     * v3.2-bate10: `clipData` と `FLAG_GRANT_READ_URI_PERMISSION` を **send と
     * chooser の両方** に付けた。bate9 は send にしか付けておらず、共有シート
     * 自身（別プロセス）が画像を読めなかったため、上部の「1件の画像」プレビューが
     * 画像ではなくコピーのアイコンになっていた。chooser に clipData があると、
     * Android 13 以降のプレビューがその URI からサムネイルを描ける。
     */
    fun shareIntent(context: Context, file: File): Intent {
        val uri: Uri = FileProvider.getUriForFile(
            context, "${context.packageName}.fileprovider", file
        )
        val clip = ClipData.newUri(context.contentResolver, CLIP_LABEL, uri)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.share_card_subject))
            clipData = clip
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, context.getString(R.string.share_card_chooser)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            // 共有シートのプレビュー用（chooser 側にも同じ URI を載せる）。
            clipData = clip
        }
    }

    /** 共有シートのプレビューに出すラベル（ファイル名ではなく読みやすい名前）。 */
    private const val CLIP_LABEL = "at Music"
}
