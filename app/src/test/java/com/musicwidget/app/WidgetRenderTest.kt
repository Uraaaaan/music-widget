package com.musicwidget.app

import android.content.Context
import android.appwidget.AppWidgetManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.os.SystemClock
import android.view.View
import android.widget.FrameLayout
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/**
 * v3.1-beta4: 実コードレンダリング。
 *
 * 本番とまったく同じ [WidgetUpdater.previewRemoteViews]（= bind を通した
 * RemoteViews）を実際の View に適用し、Robolectric の NATIVE グラフィックスで
 * 実寸のビットマップに描く。プレビューの再現図ではなく、ウィジェットが
 * 本当に描く絵をそのまま確認するためのテスト。
 *
 * 出力先は `-Dwidget.render.out=<dir>`（既定は build/reports/widget-render）。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WidgetRenderTest {

    private val outDir: File by lazy {
        File(System.getProperty("widget.render.out") ?: "build/reports/widget-render").apply { mkdirs() }
    }

    private val title = "ギターと孤独と蒼い惑星"
    private val artist = "結束バンド"

    @Test
    fun renderEveryStyleAndSize() {
        val context: Context = RuntimeEnvironment.getApplication()
        prepareNowPlaying()

        val m3 = WidgetUpdater.Style.M3
        val styles = listOf(
            "classic" to M3Design.CLASSIC,
            "blur1" to M3Design.BLUR1,
            "twotone" to M3Design.TWOTONE,
            "circle" to M3Design.CIRCLE,
            "circle_art" to M3Design.CIRCLE_ART,
            "vinyl" to M3Design.VINYL
        )
        // 実機の見え方に合わせて「ジャケ写カラー」で描く（明るさの確認用）。
        WidgetPrefs.setM3Color(context, M3Style.COLOR_ALBUM)
        for ((name, design) in styles) {
            WidgetPrefs.setM3Design(context, design)
            for (index in 0..5) {
                render(context, m3, index, "$name-${sizeName(context, m3, index)}")
            }
        }
    }

    /**
     * 曲名2行（実機の設定）でも、ボタンや曲名が切れないかを目で見るための確認用。
     * 1×2・2×2 だけを、全スタイルで描く（プレビューシートには載せない）。
     */
    @Test
    fun renderTwoLineTitleChecks() {
        val context: Context = RuntimeEnvironment.getApplication()
        prepareNowPlaying()
        WidgetPrefs.setTitleLines(context, 2)
        WidgetPrefs.setM3Color(context, M3Style.COLOR_ALBUM)
        val styles = listOf(
            "classic" to M3Design.CLASSIC,
            "blur1" to M3Design.BLUR1,
            "twotone" to M3Design.TWOTONE,
            "circle" to M3Design.CIRCLE,
            "vinyl" to M3Design.VINYL
        )
        for ((name, design) in styles) {
            WidgetPrefs.setM3Design(context, design)
            render(context, WidgetUpdater.Style.M3, 0, "lines2-$name-170x78")
            render(context, WidgetUpdater.Style.M3, 3, "lines2-$name-170x165")
        }
        WidgetPrefs.setBgMode(context, WidgetPrefs.BG_ALBUM)
        render(context, WidgetUpdater.Style.ONE_UI, 0, "lines2-oneui-170x78")
        render(context, WidgetUpdater.Style.ONE_UI, 3, "lines2-oneui-170x165")
        render(context, WidgetUpdater.Style.ONE_UI, 2, "lines2-oneui-340x78")
    }

    /**
     * v3.1-beta6: 枠を「カプセル」にしたときも、ジャケ写が端の半円で欠けず、
     * 上下の重心が真ん中に来るかを見るための確認用。
     */
    @Test
    fun renderPillContainerChecks() {
        val context: Context = RuntimeEnvironment.getApplication()
        prepareNowPlaying()
        WidgetPrefs.setM3Color(context, M3Style.COLOR_ALBUM)
        WidgetPrefs.setM3Container(context, M3Style.CONTAINER_PILL)
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)
        render(context, WidgetUpdater.Style.M3, 0, "pill-classic-170x78")
        render(context, WidgetUpdater.Style.M3, 2, "pill-classic-340x78")
        render(context, WidgetUpdater.Style.M3, 3, "pill-classic-170x165")
        WidgetPrefs.setM3Design(context, M3Design.CIRCLE)
        render(context, WidgetUpdater.Style.M3, 3, "pill-circle-170x165")
        WidgetPrefs.setM3Design(context, M3Design.VINYL)
        render(context, WidgetUpdater.Style.M3, 3, "pill-vinyl-170x165")
    }

    /** One UI（ジャケ写ぼかし）: 明るさと再生バーの位置を確認する。 */
    @Test
    fun renderOneUi() {
        val context: Context = RuntimeEnvironment.getApplication()
        prepareNowPlaying()
        WidgetPrefs.setBgMode(context, WidgetPrefs.BG_ALBUM)
        WidgetPrefs.setAlphaPercent(context, 70)
        WidgetPrefs.setBgSaturationPercent(context, 130)
        for (index in 0..5) {
            render(context, WidgetUpdater.Style.ONE_UI, index, "oneui-${sizeName(context, WidgetUpdater.Style.ONE_UI, index)}")
        }
    }

    /**
     * 彩度 100% と 300%: スライダーの上限を 300% に広げたことが実際の描画に出るかを
     * 目で見るための1枚（v3.1-beta5 で濃さは 0〜100%、彩度が 0〜300%）。
     */
    @Test
    fun renderOneUiSaturationHundredAndThreeHundred() {
        val context: Context = RuntimeEnvironment.getApplication()
        prepareNowPlaying()
        WidgetPrefs.setBgMode(context, WidgetPrefs.BG_ALBUM)
        WidgetPrefs.setAlphaPercent(context, 70)
        WidgetPrefs.setBgSaturationPercent(context, 100)
        render(context, WidgetUpdater.Style.ONE_UI, 2, "oneui-saturation-100-340x78")
        WidgetPrefs.setBgSaturationPercent(context, 300)
        render(context, WidgetUpdater.Style.ONE_UI, 2, "oneui-saturation-300-340x78")
        // 濃さは 0〜100% に戻したので、100% と 300% は同じ絵になる（丸められる）。
        WidgetPrefs.setAlphaPercent(context, 100)
        render(context, WidgetUpdater.Style.ONE_UI, 2, "oneui-alpha-100-340x78")
        WidgetPrefs.setAlphaPercent(context, 300)
        render(context, WidgetUpdater.Style.ONE_UI, 2, "oneui-alpha-300-clamped-340x78")
    }

    /**
     * v3.1-beta7: 2026-12-01 の実機スクショ9点の確認用。
     *
     *  - 1×2 の「1行」設定 / 1×X・2×X のアーティスト名サイズ
     *  - 枠 カプセル / ラウンデッド の 2×2 が角丸からはみ出さないか
     *  - 円形・レコードのジャケ写とボタンの大きさ
     *  - One UI の濃さ 100%（完全不透明）と再生バーの底辺
     */
    @Test
    fun renderBeta7Checks() {
        val context: Context = RuntimeEnvironment.getApplication()
        prepareNowPlaying()
        WidgetPrefs.setShowArtist(context, true)
        WidgetPrefs.setM3Color(context, M3Style.COLOR_ALBUM)
        WidgetPrefs.setShowProgress(context, true)
        val m3 = WidgetUpdater.Style.M3

        for ((name, design) in listOf(
            "classic" to M3Design.CLASSIC,
            "blur1" to M3Design.BLUR1,
            "twotone" to M3Design.TWOTONE
        )) {
            WidgetPrefs.setM3Design(context, design)
            for (container in listOf(M3Style.CONTAINER_CARD, M3Style.CONTAINER_PILL)) {
                WidgetPrefs.setM3Container(context, container)
                WidgetPrefs.setTitleLines(context, 1)
                render(context, m3, 0, "b7-$name-$container-1x2-lines1")
                render(context, m3, 2, "b7-$name-$container-1x4-lines1")
                render(context, m3, 3, "b7-$name-$container-2x2")
            }
        }

        // 1×2 を2行設定にしたとき（行数設定が効いていることの確認）。
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)
        WidgetPrefs.setM3Container(context, M3Style.CONTAINER_CARD)
        WidgetPrefs.setTitleLines(context, 2)
        render(context, m3, 0, "b7-classic-card-1x2-lines2")
        WidgetPrefs.setTitleLines(context, 1)

        // 円形・レコード。
        WidgetPrefs.setM3Design(context, M3Design.CIRCLE)
        render(context, m3, 3, "b7-circle-2x2")
        WidgetPrefs.setM3Design(context, M3Design.VINYL)
        render(context, m3, 3, "b7-vinyl-2x2")

        // One UI: 濃さ 100%（beta6 までは 242 で少し透けていた）。
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)
        WidgetPrefs.setAlphaPercent(context, 100)
        WidgetPrefs.setBgSaturationPercent(context, 130)
        for (index in 0..5) {
            render(context, WidgetUpdater.Style.ONE_UI, index, "b7-oneui-alpha100-${sizeName(context, WidgetUpdater.Style.ONE_UI, index)}")
        }
        // ジャケ写ぼかし + 濃さ 100%。
        WidgetPrefs.setBgMode(context, WidgetPrefs.BG_ALBUM)
        render(context, WidgetUpdater.Style.ONE_UI, 2, "b7-oneui-blur-alpha100-340x78")
        WidgetPrefs.setBgMode(context, WidgetPrefs.BG_TRANSLUCENT)
        WidgetPrefs.setAlphaPercent(context, 0)
    }

    /**
     * v3.1-beta8: 2026-12-01 の指摘4点の確認用。
     *
     *  - 標準・ぼかし・2色: 1×2 / 1×4 のジャケ写と曲名を右へ、2×2 は余白を詰めて
     *    ジャケ写とボタンを大きく（曲名との間に 7dp の隙間）
     *  - 円形: 案1（ジャケ写フル背景 + 下部の暗いグラデ + 曲名と大きなボタン）
     *  - レコード: レーベル 75%・曲名ピルとボタンを盤の下側に
     */
    @Test
    fun renderBeta8Checks() {
        val context: Context = RuntimeEnvironment.getApplication()
        prepareNowPlaying()
        WidgetPrefs.setShowArtist(context, true)
        WidgetPrefs.setM3Color(context, M3Style.COLOR_ALBUM)
        WidgetPrefs.setShowProgress(context, true)
        WidgetPrefs.setTitleLines(context, 1)
        val m3 = WidgetUpdater.Style.M3

        for ((name, design) in listOf(
            "classic" to M3Design.CLASSIC,
            "blur1" to M3Design.BLUR1,
            "twotone" to M3Design.TWOTONE
        )) {
            WidgetPrefs.setM3Design(context, design)
            for (container in listOf(M3Style.CONTAINER_CARD, M3Style.CONTAINER_PILL)) {
                WidgetPrefs.setM3Container(context, container)
                render(context, m3, 0, "b8-$name-$container-1x2")
                render(context, m3, 1, "b8-$name-$container-1x3")
                render(context, m3, 2, "b8-$name-$container-1x4")
                render(context, m3, 3, "b8-$name-$container-2x2")
            }
        }

        // 曲名2行の実機設定でも 2×2 が崩れないか。
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)
        WidgetPrefs.setM3Container(context, M3Style.CONTAINER_CARD)
        WidgetPrefs.setTitleLines(context, 2)
        render(context, m3, 3, "b8-classic-card-2x2-lines2")
        WidgetPrefs.setTitleLines(context, 1)

        // 円形（案1）。アーティスト名あり / なし。
        WidgetPrefs.setM3Design(context, M3Design.CIRCLE)
        render(context, m3, 3, "b8-circle-2x2")
        WidgetPrefs.setShowArtist(context, false)
        render(context, m3, 3, "b8-circle-2x2-noartist")
        WidgetPrefs.setShowArtist(context, true)

        // レコード（75%）。
        WidgetPrefs.setM3Design(context, M3Design.VINYL)
        render(context, m3, 3, "b8-vinyl-2x2")
        // 枠カプセル・ジャケ写円のレコードも確認。
        WidgetPrefs.setM3Container(context, M3Style.CONTAINER_PILL)
        render(context, m3, 3, "b8-vinyl-2x2-pill")
        WidgetPrefs.setM3Container(context, M3Style.CONTAINER_CARD)

        // One UI（v3.0 の見た目のまま）。
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)
        for (index in 0..5) {
            render(context, WidgetUpdater.Style.ONE_UI, index, "b8-oneui-${sizeName(context, WidgetUpdater.Style.ONE_UI, index)}")
        }
    }

    /**
     * v3.1-beta9: 2026-12-02 の指摘。
     *
     *  - 2×2（標準・ぼかし・2色）が案3: 左上ジャケ写・右に縦一列のボタン・下に曲名
     *  - アーティスト名は曲名の横（1×3 / 1×4・One UI）
     *  - アーティスト名の ON / OFF でボタンの位置が変わらない
     */
    @Test
    fun renderBeta9Checks() {
        val context: Context = RuntimeEnvironment.getApplication()
        prepareNowPlaying()
        WidgetPrefs.setM3Color(context, M3Style.COLOR_ALBUM)
        WidgetPrefs.setShowProgress(context, true)
        WidgetPrefs.setTitleLines(context, 1)
        val m3 = WidgetUpdater.Style.M3

        for ((name, design) in listOf(
            "classic" to M3Design.CLASSIC,
            "blur1" to M3Design.BLUR1,
            "twotone" to M3Design.TWOTONE
        )) {
            WidgetPrefs.setM3Design(context, design)
            WidgetPrefs.setM3Container(context, M3Style.CONTAINER_CARD)
            WidgetPrefs.setShowArtist(context, true)
            render(context, m3, 3, "b9-$name-card-2x2-artist")
            WidgetPrefs.setShowArtist(context, false)
            render(context, m3, 3, "b9-$name-card-2x2-noartist")
            WidgetPrefs.setM3Container(context, M3Style.CONTAINER_PILL)
            WidgetPrefs.setShowArtist(context, true)
            render(context, m3, 3, "b9-$name-pill-2x2-artist")
        }
        WidgetPrefs.setM3Container(context, M3Style.CONTAINER_CARD)
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)

        // 1×X: アーティスト名を曲名の横に（ON / OFF でボタンが動かないこと）。
        WidgetPrefs.setShowArtist(context, true)
        for (index in 0..2) {
            render(context, m3, index, "b9-classic-card-${sizeName(context, m3, index)}-artist")
        }
        WidgetPrefs.setShowArtist(context, false)
        for (index in 0..2) {
            render(context, m3, index, "b9-classic-card-${sizeName(context, m3, index)}-noartist")
        }

        // 曲名2行の実機設定でも 1×2 / 2×2 が崩れないか。
        WidgetPrefs.setShowArtist(context, true)
        WidgetPrefs.setTitleLines(context, 2)
        render(context, m3, 0, "b9-classic-card-1x2-lines2-artist")
        render(context, m3, 3, "b9-classic-card-2x2-lines2-artist")
        WidgetPrefs.setTitleLines(context, 1)

        // One UI: アーティスト名あり / なし。
        for (index in 0..5) {
            WidgetPrefs.setShowArtist(context, true)
            render(context, WidgetUpdater.Style.ONE_UI, index, "b9-oneui-${sizeName(context, WidgetUpdater.Style.ONE_UI, index)}-artist")
        }
        WidgetPrefs.setShowArtist(context, false)
        render(context, WidgetUpdater.Style.ONE_UI, 2, "b9-oneui-340x78-noartist")
        render(context, WidgetUpdater.Style.ONE_UI, 3, "b9-oneui-170x165-noartist")
        WidgetPrefs.setShowArtist(context, true)
        WidgetPrefs.setBgMode(context, WidgetPrefs.BG_ALBUM)
        render(context, WidgetUpdater.Style.ONE_UI, 2, "b9-oneui-blur-340x78-artist")
        WidgetPrefs.setBgMode(context, WidgetPrefs.BG_TRANSLUCENT)
        WidgetPrefs.setAlphaPercent(context, 0)
    }

    /**
     * v3.1-beta10: 2026-12-02 の指摘の確認用。
     *
     *  - 2×2（標準・ぼかし・2色）の ▶ を 44dp に、アーティスト名を曲名の右横へ
     *  - 円形の下部を「ジャケ写のすりガラス」に
     *  - 新スタイル「円形（丸ジャケ）」の 2×2 と 1×X
     *  - レコードのレーベル 80%
     */
    @Test
    fun renderBeta10Checks() {
        val context: Context = RuntimeEnvironment.getApplication()
        prepareNowPlaying()
        WidgetPrefs.setM3Color(context, M3Style.COLOR_ALBUM)
        WidgetPrefs.setShowProgress(context, true)
        WidgetPrefs.setTitleLines(context, 1)
        val m3 = WidgetUpdater.Style.M3

        for ((name, design) in listOf(
            "classic" to M3Design.CLASSIC,
            "blur1" to M3Design.BLUR1,
            "twotone" to M3Design.TWOTONE
        )) {
            WidgetPrefs.setM3Design(context, design)
            WidgetPrefs.setM3Container(context, M3Style.CONTAINER_CARD)
            WidgetPrefs.setShowArtist(context, true)
            render(context, m3, 3, "b10-$name-card-2x2-artist")
            WidgetPrefs.setShowArtist(context, false)
            render(context, m3, 3, "b10-$name-card-2x2-noartist")
        }

        // 円形（下部すりガラス）。アーティストあり / なし。
        WidgetPrefs.setM3Design(context, M3Design.CIRCLE)
        WidgetPrefs.setShowArtist(context, true)
        render(context, m3, 3, "b10-circle-2x2-artist")
        WidgetPrefs.setShowArtist(context, false)
        render(context, m3, 3, "b10-circle-2x2-noartist")

        // 円形（丸ジャケ）: 2×2 と 1×2〜1×4。
        WidgetPrefs.setM3Design(context, M3Design.CIRCLE_ART)
        WidgetPrefs.setShowArtist(context, true)
        render(context, m3, 3, "b10-circleart-2x2-artist")
        WidgetPrefs.setShowArtist(context, false)
        render(context, m3, 3, "b10-circleart-2x2-noartist")
        for (index in 0..2) {
            render(context, m3, index, "b10-circleart-${sizeName(context, m3, index)}")
        }
        WidgetPrefs.setM3Container(context, M3Style.CONTAINER_PILL)
        render(context, m3, 3, "b10-circleart-2x2-pill")
        WidgetPrefs.setM3Container(context, M3Style.CONTAINER_CARD)

        // レコード（80%）。
        WidgetPrefs.setM3Design(context, M3Design.VINYL)
        WidgetPrefs.setShowArtist(context, true)
        render(context, m3, 3, "b10-vinyl-2x2")

        // One UI（v3.0 の見た目のまま）。
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)
        render(context, WidgetUpdater.Style.ONE_UI, 3, "b10-oneui-170x165")
    }

    /**
     * v3.1-beta11: 2026-12-02 の指摘4点の確認用。
     *
     *  - 2×2（標準・ぼかし・2色）の ▶ 52dp・⏮ ⏭ 20dp・余白 4dp・すき間 2dp
     *  - 円形（丸ジャケ）の弱いぼかし＋60%の丸ジャケ＋曲名→アーティスト→独立ボタン
     *  - 円形：すりガラスのぼかしが弱くなったことの比較
     */
    @Test
    fun renderBeta11Checks() {
        val context: Context = RuntimeEnvironment.getApplication()
        prepareNowPlaying()
        WidgetPrefs.setM3Color(context, M3Style.COLOR_ALBUM)
        WidgetPrefs.setShowProgress(context, true)
        WidgetPrefs.setTitleLines(context, 1)
        val m3 = WidgetUpdater.Style.M3

        for ((name, design) in listOf(
            "classic" to M3Design.CLASSIC,
            "blur1" to M3Design.BLUR1,
            "twotone" to M3Design.TWOTONE
        )) {
            WidgetPrefs.setM3Design(context, design)
            WidgetPrefs.setM3Container(context, M3Style.CONTAINER_CARD)
            WidgetPrefs.setShowArtist(context, true)
            render(context, m3, 3, "b11-$name-card-2x2-artist")
            WidgetPrefs.setShowArtist(context, false)
            render(context, m3, 3, "b11-$name-card-2x2-noartist")
            WidgetPrefs.setShowArtist(context, true)
            // 1×2〜1×4 も（▶ の変更が 1行に漏れていないか）。
            for (index in 0..2) {
                render(context, m3, index, "b11-$name-${sizeName(context, m3, index)}")
            }
        }

        // 円形（丸ジャケ）: 弱いぼかし・60%の丸ジャケ・曲名とアーティスト名。
        WidgetPrefs.setM3Design(context, M3Design.CIRCLE_ART)
        WidgetPrefs.setShowArtist(context, true)
        render(context, m3, 3, "b11-circleart-2x2-artist")
        WidgetPrefs.setShowArtist(context, false)
        render(context, m3, 3, "b11-circleart-2x2-noartist")
        WidgetPrefs.setM3Container(context, M3Style.CONTAINER_PILL)
        WidgetPrefs.setShowArtist(context, true)
        render(context, m3, 3, "b11-circleart-2x2-pill")
        WidgetPrefs.setM3Container(context, M3Style.CONTAINER_CARD)
        for (index in 0..2) {
            render(context, m3, index, "b11-circleart-${sizeName(context, m3, index)}")
        }

        // 円形（下部ぼかし）: すりガラスが弱くなったこと。
        WidgetPrefs.setM3Design(context, M3Design.CIRCLE)
        render(context, m3, 3, "b11-circle-2x2-artist")
        WidgetPrefs.setShowArtist(context, false)
        render(context, m3, 3, "b11-circle-2x2-noartist")
        WidgetPrefs.setShowArtist(context, true)

        // レコードと One UI（据え置きの確認）。
        WidgetPrefs.setM3Design(context, M3Design.VINYL)
        render(context, m3, 3, "b11-vinyl-2x2")
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)
        render(context, WidgetUpdater.Style.ONE_UI, 3, "b11-oneui-170x165")
    }

    /**
     * v3.1（正式版）: 2026-12-03 の要件の確認用。
     *
     *  - M3 2×2（標準・ぼかし・2色グラデ）: ジャケ写を右へ、アーティスト名を曲名の下へ
     *  - M3 1×2〜1×4 / One UI 1×3・1×4: 曲名が短いときアーティスト名がすぐ右隣、
     *    長いときは曲名が省略される
     *  - 円形 1 / 円形 2 / レコードは据え置き（描画ロジックは変えていない）
     */
    @Test
    fun renderRelease31Checks() {
        val context: Context = RuntimeEnvironment.getApplication()
        WidgetPrefs.reset(context)
        WidgetPrefs.setM3Color(context, M3Style.COLOR_ALBUM)
        WidgetPrefs.setShowProgress(context, true)
        WidgetPrefs.setTitleLines(context, 1)
        val m3 = WidgetUpdater.Style.M3
        val short = "ハルジオン"
        val long = "ギターと孤独と蒼い惑星（Acoustic Ver.）"

        for ((name, design) in listOf(
            "classic" to M3Design.CLASSIC,
            "blur1" to M3Design.BLUR1,
            "twotone" to M3Design.TWOTONE
        )) {
            WidgetPrefs.setM3Design(context, design)
            WidgetPrefs.setM3Container(context, M3Style.CONTAINER_CARD)
            applyNowPlaying(short, artist)
            WidgetPrefs.setShowArtist(context, true)
            render(context, m3, 3, "r31-$name-card-2x2-artist")
            applyNowPlaying(long, artist)
            render(context, m3, 3, "r31-$name-card-2x2-long")
            applyNowPlaying(short, artist)
            WidgetPrefs.setShowArtist(context, false)
            render(context, m3, 3, "r31-$name-card-2x2-noartist")
        }

        // M3 1×2〜1×4（曲名の横にアーティスト名）。短い曲名と長い曲名の両方。
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)
        WidgetPrefs.setM3Container(context, M3Style.CONTAINER_CARD)
        WidgetPrefs.setShowArtist(context, true)
        for (index in 0..2) {
            val size = sizeName(context, m3, index)
            applyNowPlaying(short, artist)
            render(context, m3, index, "r31-m3-$size-short")
            applyNowPlaying(long, artist)
            render(context, m3, index, "r31-m3-$size-long")
        }

        // One UI 1×2〜1×4（1×3 / 1×4 が横並び）。文字が見えるようジャケ写ぼかし＋
        // 濃さ 100% で描く（既定は透明なので、そのままだと背景が無い）。
        WidgetPrefs.setBgMode(context, WidgetPrefs.BG_ALBUM)
        WidgetPrefs.setAlphaPercent(context, 100)
        for (index in 0..5) {
            val size = sizeName(context, WidgetUpdater.Style.ONE_UI, index)
            applyNowPlaying(short, artist)
            render(context, WidgetUpdater.Style.ONE_UI, index, "r31-oneui-$size-short")
            applyNowPlaying(long, artist)
            render(context, WidgetUpdater.Style.ONE_UI, index, "r31-oneui-$size-long")
        }
        WidgetPrefs.setBgMode(context, WidgetPrefs.BG_ALBUM)
        applyNowPlaying(short, artist)
        render(context, WidgetUpdater.Style.ONE_UI, 2, "r31-oneui-blur-340x78-short")
        applyNowPlaying(long, artist)
        render(context, WidgetUpdater.Style.ONE_UI, 2, "r31-oneui-blur-340x78-long")
        WidgetPrefs.setBgMode(context, WidgetPrefs.BG_TRANSLUCENT)
        WidgetPrefs.setAlphaPercent(context, 0)

        // 円形 1・円形 2・レコード（据え置きの確認）。
        applyNowPlaying(short, artist)
        WidgetPrefs.setM3Design(context, M3Design.CIRCLE)
        render(context, m3, 3, "r31-circle-2x2")
        WidgetPrefs.setM3Design(context, M3Design.CIRCLE_ART)
        render(context, m3, 3, "r31-circleart-2x2")
        applyNowPlaying(long, artist)
        render(context, m3, 3, "r31-circleart-2x2-long")
        WidgetPrefs.setShowArtist(context, false)
        applyNowPlaying(short, artist)
        render(context, m3, 3, "r31-circleart-2x2-noartist")
        WidgetPrefs.setShowArtist(context, true)
        WidgetPrefs.setM3Design(context, M3Design.VINYL)
        render(context, m3, 3, "r31-vinyl-2x2")
    }

    /**
     * v3.1.1: One UI でアーティスト名を出したときに曲名が小さくなる不具合の修正確認。
     *
     *  - One UI 1×2 / 1×3 / 1×4: アーティスト ON / OFF を並べて、曲名の大きさが
     *    変わらないこと（1×3 / 1×4）を見る（1×2 は下に出すので一回り小さい）
     *  - 長い曲名の省略と、そのときにアーティスト名が潰れないこと
     *  - M3 の 1×3 / 1×4 にも同じ縮小がないこと（回帰確認）
     *  - 2×2 / 円形 1 / 円形 2 / レコードは壊れていないか
     */
    @Test
    fun renderV311Checks() {
        val context: Context = RuntimeEnvironment.getApplication()
        WidgetPrefs.reset(context)
        WidgetPrefs.setShowProgress(context, true)
        WidgetPrefs.setTitleLines(context, 1)
        WidgetPrefs.setM3Color(context, M3Style.COLOR_ALBUM)
        val short = "ハルジオン"
        val long = "ギターと孤独と蒼い惑星（Acoustic Ver.）"
        val artist = "結束バンド"

        // One UI（文字が見えるようジャケ写ぼかし＋濃さ 100%）。
        WidgetPrefs.setBgMode(context, WidgetPrefs.BG_ALBUM)
        WidgetPrefs.setAlphaPercent(context, 100)
        for (index in 0..2) {
            val size = sizeName(context, WidgetUpdater.Style.ONE_UI, index)
            applyNowPlaying(short, artist)
            WidgetPrefs.setShowArtist(context, true)
            render(context, WidgetUpdater.Style.ONE_UI, index, "v311-oneui-$size-artist")
            WidgetPrefs.setShowArtist(context, false)
            render(context, WidgetUpdater.Style.ONE_UI, index, "v311-oneui-$size-noartist")
        }
        WidgetPrefs.setShowArtist(context, true)
        for (index in 1..2) {
            val size = sizeName(context, WidgetUpdater.Style.ONE_UI, index)
            applyNowPlaying(long, artist)
            render(context, WidgetUpdater.Style.ONE_UI, index, "v311-oneui-$size-long")
        }
        applyNowPlaying(short, artist)
        render(context, WidgetUpdater.Style.ONE_UI, 3, "v311-oneui-170x165-artist")
        WidgetPrefs.setShowArtist(context, false)
        render(context, WidgetUpdater.Style.ONE_UI, 3, "v311-oneui-170x165-noartist")
        WidgetPrefs.setShowArtist(context, true)

        // M3（回帰確認）。
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)
        WidgetPrefs.setM3Container(context, M3Style.CONTAINER_CARD)
        for (index in 1..2) {
            val size = sizeName(context, WidgetUpdater.Style.M3, index)
            applyNowPlaying(short, artist)
            render(context, WidgetUpdater.Style.M3, index, "v311-m3-$size-short")
            applyNowPlaying(long, artist)
            render(context, WidgetUpdater.Style.M3, index, "v311-m3-$size-long")
        }
        applyNowPlaying(short, artist)
        render(context, WidgetUpdater.Style.M3, 3, "v311-m3-160x184-2x2")
        WidgetPrefs.setM3Design(context, M3Design.CIRCLE)
        render(context, WidgetUpdater.Style.M3, 3, "v311-circle-2x2")
        WidgetPrefs.setM3Design(context, M3Design.CIRCLE_ART)
        render(context, WidgetUpdater.Style.M3, 3, "v311-circleart-2x2")
        WidgetPrefs.setM3Design(context, M3Design.VINYL)
        render(context, WidgetUpdater.Style.M3, 3, "v311-vinyl-2x2")
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)

        WidgetPrefs.setBgMode(context, WidgetPrefs.BG_TRANSLUCENT)
        WidgetPrefs.setAlphaPercent(context, 0)
    }

    /**
     * v3.2: 文字色・ぼかし具合・彩度・歌詞の実寸プレビュー。
     *
     * `-Dwidget.render.out=/workspace/previews/music-widget-v3.2-bate1` で
     * 指定したフォルダに、そのまま人に見せられる PNG を書き出す。
     */
    @Test
    fun renderV32Checks() {
        val context: Context = RuntimeEnvironment.getApplication()
        WidgetPrefs.reset(context)
        WidgetPrefs.setM3Color(context, M3Style.COLOR_ALBUM)
        WidgetPrefs.setShowProgress(context, true)
        WidgetPrefs.setTitleLines(context, 1)
        WidgetPrefs.setShowArtist(context, true)
        val short = "ハルジオン"
        val artist = "結束バンド"
        applyNowPlaying(short, artist)

        // ---- One UI: ぼかし弱 / 強、歌詞、白文字 / 黒文字、彩度 300% ----
        WidgetPrefs.setBgMode(context, WidgetPrefs.BG_ALBUM)
        WidgetPrefs.setAlphaPercent(context, 100)
        WidgetPrefs.setTransition(context, WidgetPrefs.TRANSITION_FADE)
        WidgetPrefs.setBlurPercent(context, 20)
        render(context, WidgetUpdater.Style.ONE_UI, 4, "v32-oneui-2x3-blur20")
        WidgetPrefs.setBlurPercent(context, 95)
        render(context, WidgetUpdater.Style.ONE_UI, 4, "v32-oneui-2x3-blur95")
        WidgetPrefs.setBlurPercent(context, WidgetPrefs.DEFAULT_BLUR_PERCENT)
        WidgetPrefs.setTextInk(context, WidgetPrefs.INK_WHITE)
        render(context, WidgetUpdater.Style.ONE_UI, 4, "v32-oneui-2x3-white")
        WidgetPrefs.setTextInk(context, WidgetPrefs.INK_BLACK)
        render(context, WidgetUpdater.Style.ONE_UI, 4, "v32-oneui-2x3-black")
        WidgetPrefs.setTextInk(context, WidgetPrefs.INK_AUTO)
        WidgetPrefs.setBgSaturationPercent(context, 300)
        render(context, WidgetUpdater.Style.ONE_UI, 4, "v32-oneui-2x3-sat300")
        WidgetPrefs.setBgSaturationPercent(context, WidgetPrefs.DEFAULT_SATURATION_PERCENT)

        // ---- 歌詞（2×3 は前・現在・次、2×2 は現在・次） ----
        val lrc = """
            [00:00.00]夢の中で君と
            [00:06.00]手をつないで歩いた
            [00:12.00]夜明けまでの距離を
            [00:18.00]数えながら笑う
            [00:24.00]忘れないように
        """.trimIndent()
        LyricsRepository.save(context, short, artist, lrc)
        WidgetPrefs.setShowLyrics(context, true)
        // 曲の途中（3行目のあたり）に進めておく。
        NowPlaying.applyPlaybackState(
            PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, 13_000L, 1f)
                .build()
        )
        render(context, WidgetUpdater.Style.ONE_UI, 4, "v32-oneui-2x3-lyrics")
        render(context, WidgetUpdater.Style.ONE_UI, 3, "v32-oneui-2x2-lyrics")
        WidgetPrefs.setTextInk(context, WidgetPrefs.INK_WHITE)
        render(context, WidgetUpdater.Style.ONE_UI, 4, "v32-oneui-2x3-lyrics-white")
        WidgetPrefs.setTextInk(context, WidgetPrefs.INK_AUTO)

        // ---- Material 3: 歌詞・文字色・彩度 ----
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)
        WidgetPrefs.setM3Container(context, M3Style.CONTAINER_CARD)
        render(context, WidgetUpdater.Style.M3, 4, "v32-m3-2x3-lyrics")
        render(context, WidgetUpdater.Style.M3, 3, "v32-m3-2x2-lyrics")
        WidgetPrefs.setTextInk(context, WidgetPrefs.INK_WHITE)
        render(context, WidgetUpdater.Style.M3, 4, "v32-m3-2x3-white")
        WidgetPrefs.setTextInk(context, WidgetPrefs.INK_BLACK)
        render(context, WidgetUpdater.Style.M3, 4, "v32-m3-2x3-black")
        WidgetPrefs.setTextInk(context, WidgetPrefs.INK_AUTO)
        WidgetPrefs.setM3BgSource(context, M3Background.ALBUM)
        WidgetPrefs.setBgSaturationPercent(context, 300)
        render(context, WidgetUpdater.Style.M3, 0, "v32-m3-1x2-sat300")
        WidgetPrefs.setBgSaturationPercent(context, WidgetPrefs.DEFAULT_SATURATION_PERCENT)
        WidgetPrefs.setM3BgSource(context, M3Background.DYNAMIC)
        WidgetPrefs.setM3Design(context, M3Design.CIRCLE_ART)
        render(context, WidgetUpdater.Style.M3, 3, "v32-m3-circleart-lyrics")
        WidgetPrefs.setM3Design(context, M3Design.VINYL)
        render(context, WidgetUpdater.Style.M3, 3, "v32-m3-vinyl-lyrics")
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)
        WidgetPrefs.setShowLyrics(context, false)
        WidgetPrefs.setBgMode(context, WidgetPrefs.BG_TRANSLUCENT)
        WidgetPrefs.setAlphaPercent(context, 0)
    }

    /**
     * v3.2-bate2: 歌詞のタイミング微調整と、彩度を落ち着かせた 300% の実寸プレビュー。
     *
     * `-Dwidget.render.out=/workspace/previews/music-widget-v3.2-bate2` で
     * 指定したフォルダに PNG を書き出す。
     */
    @Test
    fun renderV32B2Checks() {
        val context: Context = RuntimeEnvironment.getApplication()
        WidgetPrefs.reset(context)
        WidgetPrefs.setM3Color(context, M3Style.COLOR_ALBUM)
        WidgetPrefs.setShowProgress(context, true)
        WidgetPrefs.setTitleLines(context, 1)
        WidgetPrefs.setShowArtist(context, true)
        WidgetPrefs.setBgMode(context, WidgetPrefs.BG_ALBUM)
        WidgetPrefs.setAlphaPercent(context, 100)
        val short = "ハルジオン"
        val artist = "結束バンド"
        applyNowPlaying(short, artist)

        val lrc = """
            [00:00.00]夢の中で君と
            [00:06.00]手をつないで歩いた
            [00:12.00]夜明けまでの距離を
            [00:18.00]数えながら笑う
            [00:24.00]忘れないように
        """.trimIndent()
        LyricsRepository.save(context, short, artist, lrc)
        WidgetPrefs.setShowLyrics(context, true)
        // 曲の途中（11 秒 = 2行目）に進める。
        NowPlaying.applyPlaybackState(
            PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, 11_000L, 1f)
                .build()
        )

        // ---- タイミング微調整（0 と −2.0 秒で行が1つ先へ） ----
        WidgetPrefs.setLyricOffsetTenths(context, 0)
        render(context, WidgetUpdater.Style.ONE_UI, 4, "v32b2-oneui-2x3-lyrics-offset0")
        render(context, WidgetUpdater.Style.M3, 4, "v32b2-m3-2x3-lyrics-offset0")
        WidgetPrefs.setLyricOffsetTenths(context, -20)
        render(context, WidgetUpdater.Style.ONE_UI, 4, "v32b2-oneui-2x3-lyrics-early2s")
        WidgetPrefs.setLyricOffsetTenths(context, 0)

        // ---- 彩度 300%（v3.2-bate2 は 4.6 倍。蛍光に飛ばない上限） ----
        WidgetPrefs.setBgSaturationPercent(context, 300)
        render(context, WidgetUpdater.Style.ONE_UI, 4, "v32b2-oneui-2x3-sat300")
        WidgetPrefs.setBgSaturationPercent(context, 200)
        render(context, WidgetUpdater.Style.ONE_UI, 4, "v32b2-oneui-2x3-sat200")
        WidgetPrefs.setM3BgSource(context, M3Background.ALBUM)
        WidgetPrefs.setBgSaturationPercent(context, 300)
        render(context, WidgetUpdater.Style.M3, 4, "v32b2-m3-2x3-sat300")
        WidgetPrefs.setM3BgSource(context, M3Background.DYNAMIC)
        WidgetPrefs.setBgSaturationPercent(context, WidgetPrefs.DEFAULT_SATURATION_PERCENT)

        // ---- 歌詞なしの基準（遷移以外の見た目は bate1 と同じことの確認） ----
        WidgetPrefs.setShowLyrics(context, false)
        render(context, WidgetUpdater.Style.ONE_UI, 4, "v32b2-oneui-2x3-plain")
        WidgetPrefs.setBgMode(context, WidgetPrefs.BG_TRANSLUCENT)
        WidgetPrefs.setAlphaPercent(context, 0)
    }

    /**
     * v3.2-bate3: 今回直した「円形 1 / 円形 2 / レコードの歌詞」「One UI 2×2＋歌詞」
     * 「1×3 / 1×4」の実寸プレビュー。
     *
     * `-Dwidget.render.out=/workspace/previews/music-widget-v3.2-bate3` で PNG を書き出す。
     */
    @Test
    fun renderV32B3Checks() {
        val context: Context = RuntimeEnvironment.getApplication()
        WidgetPrefs.reset(context)
        WidgetPrefs.setM3Color(context, M3Style.COLOR_ALBUM)
        WidgetPrefs.setShowProgress(context, true)
        WidgetPrefs.setTitleLines(context, 1)
        WidgetPrefs.setShowArtist(context, true)
        WidgetPrefs.setBgMode(context, WidgetPrefs.BG_ALBUM)
        WidgetPrefs.setAlphaPercent(context, 100)
        val short = "ハルジオン"
        val artist = "結束バンド"
        applyNowPlaying(short, artist)

        val lrc = """
            [00:00.00]夢の中で君と
            [00:06.00]手をつないで歩いた
            [00:12.00]夜明けまでの距離を
            [00:18.00]数えながら笑う
            [00:24.00]忘れないように
        """.trimIndent()
        LyricsRepository.save(context, short, artist, lrc)
        NowPlaying.applyPlaybackState(
            PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, 13_000L, 1f)
                .build()
        )

        // ---- 歌詞 OFF（レイアウトの基準） ----
        WidgetPrefs.setShowLyrics(context, false)
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)
        WidgetPrefs.setM3Container(context, M3Style.CONTAINER_CARD)
        render(context, WidgetUpdater.Style.ONE_UI, 3, "v32b3-oneui-2x2-nolyrics")
        render(context, WidgetUpdater.Style.ONE_UI, 1, "v32b3-oneui-1x3-nolyrics")
        render(context, WidgetUpdater.Style.ONE_UI, 2, "v32b3-oneui-1x4-nolyrics")

        // ---- 歌詞 ON：One UI 2×2 は専用レイアウト（52dp ジャケ・34dp ボタン） ----
        WidgetPrefs.setShowLyrics(context, true)
        render(context, WidgetUpdater.Style.ONE_UI, 3, "v32b3-oneui-2x2-lyrics")
        render(context, WidgetUpdater.Style.M3, 3, "v32b3-m3-2x2-lyrics")

        // ---- Material 3 の 3スタイル（キャンバス内の歌詞） ----
        WidgetPrefs.setM3Design(context, M3Design.CIRCLE)
        render(context, WidgetUpdater.Style.M3, 3, "v32b3-m3-circle-1-lyrics")
        WidgetPrefs.setM3Design(context, M3Design.CIRCLE_ART)
        render(context, WidgetUpdater.Style.M3, 3, "v32b3-m3-circle-2-lyrics")
        WidgetPrefs.setM3Design(context, M3Design.VINYL)
        render(context, WidgetUpdater.Style.M3, 3, "v32b3-m3-vinyl-lyrics")

        // ---- 歌詞 OFF の同じ3スタイル（歌詞の場所だけが変わることの確認） ----
        WidgetPrefs.setShowLyrics(context, false)
        WidgetPrefs.setM3Design(context, M3Design.CIRCLE)
        render(context, WidgetUpdater.Style.M3, 3, "v32b3-m3-circle-1-nolyrics")
        WidgetPrefs.setM3Design(context, M3Design.CIRCLE_ART)
        render(context, WidgetUpdater.Style.M3, 3, "v32b3-m3-circle-2-nolyrics")
        WidgetPrefs.setM3Design(context, M3Design.VINYL)
        render(context, WidgetUpdater.Style.M3, 3, "v32b3-m3-vinyl-nolyrics")
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)
        WidgetPrefs.setBgMode(context, WidgetPrefs.BG_TRANSLUCENT)
        WidgetPrefs.setAlphaPercent(context, 0)
    }

    /**
     * v3.2-bate4: 修正後の歌詞表示・アプリアイコン（β バッジ）、標準フェードの
     * キャプチャ（実セル寸法）の実寸プレビュー。
     *
     * `-Dwidget.render.out=/workspace/previews/music-widget-v3.2-bate4` で書き出す。
     */
    @Test
    fun renderV32B4Checks() {
        val context: Context = RuntimeEnvironment.getApplication()
        WidgetPrefs.reset(context)
        WidgetPrefs.setM3Color(context, M3Style.COLOR_ALBUM)
        WidgetPrefs.setShowProgress(context, true)
        WidgetPrefs.setTitleLines(context, 1)
        WidgetPrefs.setShowArtist(context, true)
        WidgetPrefs.setBgMode(context, WidgetPrefs.BG_ALBUM)
        WidgetPrefs.setAlphaPercent(context, 100)
        val short = "ハルジオン"
        val artist = "結束バンド"
        applyNowPlaying(short, artist)

        val lrc = """
            [00:00.00]夢の中で君と
            [00:06.00]手をつないで歩いた
            [00:12.00]夜明けまでの距離を
            [00:18.00]数えながら笑う
            [00:24.00]忘れないように
        """.trimIndent()
        LyricsRepository.save(context, short, artist, lrc)
        WidgetPrefs.setShowLyrics(context, true)
        NowPlaying.applyPlaybackState(
            PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, 13_000L, 1f)
                .build()
        )

        // ---- 歌詞：One UI 2×2（専用レイアウト）と M3 の3スタイル ----
        render(context, WidgetUpdater.Style.ONE_UI, 3, "v32b4-oneui-2x2-lyrics")
        render(context, WidgetUpdater.Style.M3, 3, "v32b4-m3-2x2-lyrics")
        WidgetPrefs.setM3Design(context, M3Design.CIRCLE)
        render(context, WidgetUpdater.Style.M3, 3, "v32b4-m3-circle-1-lyrics")
        WidgetPrefs.setM3Design(context, M3Design.CIRCLE_ART)
        render(context, WidgetUpdater.Style.M3, 3, "v32b4-m3-circle-2-lyrics")
        WidgetPrefs.setM3Design(context, M3Design.VINYL)
        render(context, WidgetUpdater.Style.M3, 3, "v32b4-m3-vinyl-lyrics")
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)

        // ---- 標準フェードの「前の絵」: 実際のセル（170×185dp）で撮ったもの ----
        WidgetPrefs.setTransition(context, WidgetPrefs.TRANSITION_FADE)
        val options = android.os.Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 170)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 185)
        }
        val style = WidgetUpdater.Style.ONE_UI
        val variant = WidgetUpdater.variantFor(options, WidgetUpdater.variants(style))
        val frame = WidgetTransition.capture(
            context,
            WidgetUpdater.boundViews(context, style, variant, null, 170f to 185f),
            170f,
            185f
        )
        frame?.let {
            FileOutputStream(File(outDir, "v32b4-fade-frame-170x185.png")).use { out ->
                it.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        }
        WidgetPrefs.setTransition(context, WidgetPrefs.TRANSITION_FADE)

        // ---- アプリアイコン（β バッジ）----
        renderAppIcon(context, "v32b4-app-icon.png")

        WidgetPrefs.setShowLyrics(context, false)
        WidgetPrefs.setBgMode(context, WidgetPrefs.BG_TRANSLUCENT)
        WidgetPrefs.setAlphaPercent(context, 0)
    }

    /**
     * v3.2-bate4: ランチャーに出るアプリアイコン（背景色＋アダプティブの前景）を
     * 丸いマスクで実寸描いて、右下の β バッジを確認できるようにする。
     */
    private fun renderAppIcon(context: Context, name: String) {
        val size = 432
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val rect = android.graphics.RectF(0f, 0f, size.toFloat(), size.toFloat())
        val round = android.graphics.Path().apply {
            addRoundRect(rect, size * 0.22f, size * 0.22f, android.graphics.Path.Direction.CW)
        }
        canvas.save()
        canvas.clipPath(round)
        canvas.drawColor(context.getColor(R.color.ic_launcher_background))
        context.getDrawable(R.drawable.ic_launcher_foreground)?.let {
            it.setBounds(0, 0, size, size)
            it.draw(canvas)
        }
        canvas.restore()
        FileOutputStream(File(outDir, name)).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
    }

    private fun applyNowPlaying(title: String, artist: String) {
        val meta = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, 213_000L)
            .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, SampleArt.bitmap())
            .build()
        NowPlaying.isPlaying = true
        NowPlaying.applyMetadata(meta)
        NowPlaying.applyPlaybackState(
            PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, 78_000L, 1f)
                .build()
        )
    }

    private fun prepareNowPlaying() {
        WidgetPrefs.reset(RuntimeEnvironment.getApplication())
        // 実機のスクリーンショット（2026-11-30）と同じ「アーティスト名なし」で描く。
        WidgetPrefs.setShowArtist(RuntimeEnvironment.getApplication(), false)
        val meta = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, 213_000L)
            .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, SampleArt.bitmap())
            .build()
        NowPlaying.isPlaying = true
        NowPlaying.applyMetadata(meta)
        NowPlaying.applyPlaybackState(
            PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, 78_000L, 1f)
                .build()
        )
        // applyPlaybackState は「タップ直後の揺れ防止」でいまの時刻を使う。ここでは
        // そのまま反映させたいので、楽観ホールドを外しておく。
        SystemClock.elapsedRealtime()
    }

    private fun sizeName(context: Context, style: WidgetUpdater.Style, index: Int): String {
        val spec = WidgetUpdater.previewSpec(context, style, index)
        return "${spec.widthDp.toInt()}x${spec.heightDp.toInt()}"
    }

    /**
     * v3.2-bate5: 長い歌詞の「…」省略対策（最大2行折り返し）の実寸プレビュー。
     *
     * `-Dwidget.render.out=/workspace/previews/music-widget-v3.2-bate5` で書き出す。
     */
    @Test
    fun renderV32B5Checks() {
        val context: Context = RuntimeEnvironment.getApplication()
        WidgetPrefs.reset(context)
        WidgetPrefs.setM3Color(context, M3Style.COLOR_ALBUM)
        WidgetPrefs.setShowProgress(context, true)
        WidgetPrefs.setTitleLines(context, 1)
        WidgetPrefs.setShowArtist(context, true)
        WidgetPrefs.setBgMode(context, WidgetPrefs.BG_ALBUM)
        WidgetPrefs.setAlphaPercent(context, 100)
        WidgetPrefs.setFadeEnabled(context, true)
        val short = "ハルジオン"
        val artist = "結束バンド"
        applyNowPlaying(short, artist)

        // 2×2 でも折り返しが要る、長い現在の行。
        val lrc = """
            [00:00.00]夢の中で君と
            [00:10.00]君の名前を何度も呼んだ夜の向こう側で
            [00:20.00]数えながら笑う
            [00:30.00]忘れないように
        """.trimIndent()
        LyricsRepository.save(context, short, artist, lrc)
        WidgetPrefs.setShowLyrics(context, true)
        NowPlaying.applyPlaybackState(
            PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, 12_000L, 1f)
                .build()
        )

        // One UI: 2×2（専用レイアウト）と 2×3・2×4
        render(context, WidgetUpdater.Style.ONE_UI, 3, "v32b5-oneui-2x2-long-lyric")
        render(context, WidgetUpdater.Style.ONE_UI, 4, "v32b5-oneui-2x3-long-lyric")
        render(context, WidgetUpdater.Style.ONE_UI, 5, "v32b5-oneui-2x4-long-lyric")

        // Material 3: 標準・円形1・円形2・レコード
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)
        render(context, WidgetUpdater.Style.M3, 3, "v32b5-m3-2x2-long-lyric")
        WidgetPrefs.setM3Design(context, M3Design.CIRCLE)
        render(context, WidgetUpdater.Style.M3, 3, "v32b5-m3-circle-1-long-lyric")
        WidgetPrefs.setM3Design(context, M3Design.CIRCLE_ART)
        render(context, WidgetUpdater.Style.M3, 3, "v32b5-m3-circle-2-long-lyric")
        WidgetPrefs.setM3Design(context, M3Design.VINYL)
        render(context, WidgetUpdater.Style.M3, 3, "v32b5-m3-vinyl-long-lyric")
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)
        WidgetPrefs.setShowLyrics(context, false)
        WidgetPrefs.setBgMode(context, WidgetPrefs.BG_TRANSLUCENT)
        WidgetPrefs.setAlphaPercent(context, 0)
    }

    private fun render(context: Context, style: WidgetUpdater.Style, index: Int, name: String) {
        val spec = WidgetUpdater.previewSpec(context, style, index)
        // 端末の密度で描く（dp→px もレイアウトも同じ密度で計算される）。
        val density = context.resources.displayMetrics.density
        val w = (spec.widthDp * density).toInt()
        val h = (spec.heightDp * density).toInt()
        val remote = WidgetUpdater.previewRemoteViews(context, style, index)
        val parent = FrameLayout(context)
        val view: View = remote.apply(context, parent)
        parent.addView(view, FrameLayout.LayoutParams(w, h))
        parent.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        parent.layout(0, 0, w, h)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.rgb(52, 58, 68))
        parent.draw(canvas)
        FileOutputStream(File(outDir, "$name.png")).use {
            out.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
