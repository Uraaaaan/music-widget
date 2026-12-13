package com.musicwidget.app

/**
 * v3.1-beta1: Material 3 ウィジェットの「スタイル」。
 *
 *  - [CLASSIC]   : これまでの標準（枠の形・ジャケ写・FAB）
 *  - [BLUR1]     : ぼかし加工アルバムアート（全面ぼかし＋ジャケ＋曲名＋操作）
 *  - [TWOTONE]   : 2色背景（ジャケ写から出した2色のグラデ＋丸ジャケ）
 *  - [CIRCLE]    : 円形（ウィジェットそのものが円・ジャケ写フル背景・下はすりガラス）
 *  - [CIRCLE_ART]: 円形（丸ジャケ）（ぼかし円の上に大きめの丸ジャケ）
 *  - [VINYL]     : レコードプレーヤー（2×2 だけ・外側は透明）
 *
 * v3.1-beta4: ぼかし V2 を削除した（[BLUR1] と重なる割に、下部バーが窮屈
 * だったため）。保存値に `blur2` が残っていても [normalize] が [BLUR1] に
 * 読み替えるので、古い設定でもそのまま描ける。
 *
 * v3.1-beta6: **斜めピルを完全に削除**した（本人の「機能を完全削除して」）。
 * 保存値に `diagonal` が残っている端末では、[normalize] が [CLASSIC]（標準）へ
 * 安全に落とすので、設定を作り直さなくてもそのまま描ける。
 *
 * レコードは 2×2（正方形）専用。それ以外のサイズで選ばれていたら [resolve] が
 * [CLASSIC] に落とす（1×X はレコードの対象外）。
 */
object M3Design {

    const val CLASSIC = "classic"
    const val BLUR1 = "blur1"
    const val TWOTONE = "twotone"
    const val CIRCLE = "circle"
    /** v3.1-beta10: 円形（丸ジャケ）。ぼかし円ベース＋大きめの丸ジャケ。 */
    const val CIRCLE_ART = "circle_art"
    const val VINYL = "vinyl"

    /**
     * v3.3-beta1: 全面ジャケット（試験的機能）。
     *
     * ウィジェット全面にジャケット写真だけを敷く（ボタン・シークバーなし）。
     * 設定で曲名の表示 ON / OFF を選べる（既定 OFF）。角は「ジャケットの形」で
     * 選んだ形に切り抜く。
     */
    const val FULL_COVER = "full_cover"

    val ALL = listOf(CLASSIC, BLUR1, TWOTONE, CIRCLE, CIRCLE_ART, VINYL, FULL_COVER)

    /** v3.1-beta3 まで存在した「ぼかし V2」（削除。読み込み時は V1 へ）。 */
    const val BLUR2_LEGACY = "blur2"

    /** v3.1-beta5 まで存在した「斜めピル」（v3.1-beta6 で削除。読み込み時は標準へ）。 */
    const val DIAGONAL_LEGACY = "diagonal"

    /** 2×2（正方形）でだけ使えるスタイル。 */
    val SQUARE_ONLY = listOf(VINYL)

    /** 1行（1×2〜1×4）でも使えるスタイル。 */
    val ONE_ROW_OK = listOf(CLASSIC, BLUR1, TWOTONE, CIRCLE, CIRCLE_ART)

    fun normalize(value: String?): String = when {
        value == BLUR2_LEGACY -> BLUR1
        // v3.1-beta6: 斜めピルは廃止。古い設定が残っていても標準で描く。
        value == DIAGONAL_LEGACY -> CLASSIC
        value != null && ALL.contains(value) -> value
        else -> CLASSIC
    }

    /**
     * このサイズで使えるか。2×2 は widthDp < 200 かつ 2行。
     * （2×3 / 2×4 は正方形ではないので、レコードは標準に落ちる。）
     */
    fun supports(design: String, widthDp: Float, twoRows: Boolean): Boolean =
        when (normalize(design)) {
            VINYL -> twoRows && widthDp < 200f
            else -> true
        }

    /** 実際に描くデザイン（使えないときは標準）。 */
    fun resolve(design: String, widthDp: Float, twoRows: Boolean): String {
        val d = normalize(design)
        return if (supports(d, widthDp, twoRows)) d else CLASSIC
    }

    /**
     * ビットマップで描くデザインか（それ以外は標準の XML レイアウト）。
     *
     * v3.1-beta5: ぼかし V1・2色グラデ・円形の 1×X は **標準と同じ XML
     * レイアウト**で描く（背景だけ差し替える）。キャンバスで描き分けていた
     * ぶん、標準と配置がずれていたため。キャンバスが要るのは「ウィジェット
     * 自体が円」の2つだけになった（v3.1-beta6 で斜めピルを削除）。
     */
    fun isCanvas(design: String, oneRow: Boolean): Boolean = when (normalize(design)) {
        VINYL -> !oneRow
        CIRCLE -> !oneRow
        CIRCLE_ART -> !oneRow
        else -> false
    }

    /**
     * v3.3-beta1: 専用の XML レイアウトで描くデザインか（全面ジャケット）。
     *
     * キャンバス描画（[isCanvas]）とは別扱いで、レイアウト自体を
     * `widget_m3_full_cover.xml` に差し替える。
     */
    fun isFullCover(design: String): Boolean = normalize(design) == FULL_COVER

    /**
     * v3.1-beta5: スタイルが背景を固定するか（null ならユーザーの「背景色」設定）。
     *
     *  - [BLUR1]   : ジャケ写ぼかし（標準と同じ配置で背景だけ写真）
     *  - [TWOTONE] : ジャケ写から出した2色のグラデ
     *  - [CIRCLE]  : 1×X では円にならないので、標準＋ジャケ写ぼかし
     *
     * レコードは背景を描画側で決める（透明）。
     */
    fun forcedBackground(design: String, oneRow: Boolean): String? = when (normalize(design)) {
        BLUR1 -> M3Background.BLUR
        TWOTONE -> M3Background.TWOTONE
        CIRCLE -> if (oneRow) M3Background.BLUR else null
        CIRCLE_ART -> if (oneRow) M3Background.BLUR else null
        else -> null
    }

    // ------------------------------------------------- v3.1-beta10: 設定の表示 --

    /**
     * v3.1-beta10: 設定画面に「実際に効く項目」だけを出すための判定。
     *
     * 円形・円形（丸ジャケ）・レコードは、枠の形・ジャケ写の形・ボタンの枠を
     * 描画側が決めてしまう（円・丸ジャケ・盤）。それらを選んでいるのに設定を
     * 出しておくと「変えたのに変わらない」項目になるので隠す。
     *
     * @param design [resolve] を通した、いまのサイズで実際に描くデザイン
     */
    fun showsShapeSettings(design: String): Boolean = when (normalize(design)) {
        CIRCLE, CIRCLE_ART, VINYL -> false
        else -> true
    }

    /** v3.3-beta1: 「全面ジャケット」でだけ出す「曲名を表示」の設定。 */
    fun showsFullCoverTitle(design: String): Boolean = normalize(design) == FULL_COVER

    /**
     * 背景色（Material You / アルバム色 / 2色 / ぼかし / 手動 / 透明）が効くか。
     *
     * 標準だけが選べる。ほかのスタイルは背景を自分で決める（[forcedBackground]、
     * レコードと円形は透明かジャケ写そのもの）。
     */
    fun showsBackground(design: String): Boolean = normalize(design) == CLASSIC
}

/**
 * v3.1-beta1: Material 3 の背景色ソース（「背景色はいじれるようにしたい」）。
 *
 *  - [DYNAMIC] : Material You（壁紙連動）
 *  - [ALBUM]   : アルバム色（ジャケ写から抽出）
 *  - [TWOTONE] : 2色グラデ（ジャケ写から出した2色）
 *  - [BLUR]    : ジャケ写ぼかし
 *  - [MANUAL]  : 手動カラー（RGB スライダーで指定）
 *  - [NONE]    : 透明（v3.1-beta4。レコードの既定）
 */
object M3Background {

    const val DYNAMIC = "dynamic"
    const val ALBUM = "album"
    const val TWOTONE = "twotone"
    const val BLUR = "blur"
    const val MANUAL = "manual"
    const val NONE = "none"

    val ALL = listOf(DYNAMIC, ALBUM, TWOTONE, BLUR, MANUAL, NONE)

    /**
     * v3.1-beta11: 設定で選べる背景色（「ぼかし背景」を外した）。
     *
     * [BLUR] は「ぼかし V1」スタイルと同じ見た目になって重複するため、
     * 標準の背景色の選択肢からは消した。定数と [ALL] は、古い保存値を
     * 読み替えるために残している。
     */
    val CHOICES = listOf(DYNAMIC, ALBUM, TWOTONE, MANUAL, NONE)

    fun normalize(value: String?): String =
        if (value != null && ALL.contains(value)) value else DYNAMIC

    /** 設定として保存された値を、いま選べる値へ（[BLUR] → [ALBUM]）。 */
    fun normalizeChoice(value: String?): String {
        val v = normalize(value)
        return if (v == BLUR) ALBUM else v
    }

    /** 手動カラーの初期値（M3 のプライマリに近い紫）。 */
    const val DEFAULT_MANUAL = 0xFF6D4C9F.toInt()
}
