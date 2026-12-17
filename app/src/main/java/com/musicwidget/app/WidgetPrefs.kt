package com.musicwidget.app

import android.content.Context
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * User-chosen look of the widget, kept in SharedPreferences so the launcher can
 * rebuild the RemoteViews at any time (including after a reboot) with the same
 * background the user picked in [MainActivity].
 *
 * v1.2: the widget draws its background as a full-size ImageView layer behind
 * the content, so one continuous alpha value (0..255) covers all three modes:
 * 透明 = 0, 背景あり = 255, 半透明 = the percentage picked on the slider.
 */
object WidgetPrefs {

    private const val PREFS = "widget_prefs"
    private const val KEY_BG_MODE = "bg_mode"
    private const val KEY_BG_ALPHA = "bg_alpha"

    /** v2.1-beta3.0.4 で廃止（グラデーション削除）。読み書きしない。 */
    private const val KEY_BG_GRADIENT_LEGACY = "bg_gradient"
    private const val KEY_ONEUI_GLASS = "oneui_glass"
    private const val KEY_ONEUI_TEXTURE = "oneui_texture"
    private const val KEY_ONEUI_TONE = "oneui_tone"
    private const val KEY_GLASS_RIM = "glass_rim"

    /** v3.2-bate6: One UI のシェイプ（標準 / リーフA / リーフB / 右上しずく / 左上しずく / まる）。 */
    private const val KEY_ONEUI_SHAPE = "oneui_shape"
    private const val KEY_M3_COLOR = "m3_color"
    private const val KEY_M3_CONTAINER = "m3_container"
    private const val KEY_M3_ART_SHAPE = "m3_art_shape"
    private const val KEY_M3_BUTTON_SHAPE = "m3_button_shape"
    private const val KEY_LAST_MUSIC_APP = "last_music_package"
    private const val KEY_ENABLED_PLAYERS = "enabled_players"

    /**
     * v3.3-beta3: 外部設定で追加された対応アプリのうち、ユーザーが OFF にしたもの。
     * 既存の 9 アプリと同じ [KEY_ENABLED_PLAYERS]（ON の一覧）に入れると、
     * 新しいアプリが増えたときに「一覧に無い＝OFF」となってしまうため、
     * 追加アプリは **既定 ON・OFF だけ覚える** 方式にする。
     */
    private const val KEY_DISABLED_PLAYERS = "disabled_players"
    private const val KEY_TITLE_LINES = "title_lines"
    private const val KEY_SHOW_ARTIST = "show_artist"

    /** v2.1-beta5: ジャケ写ぼかし背景の彩度（0..300、100 = 控えめ、130 = これまで）。 */
    private const val KEY_BG_SATURATION = "bg_saturation"

    /** v2.1-beta5: 曲の進み具合を出す極細プログレスバー。 */
    private const val KEY_SHOW_PROGRESS = "show_progress"

    /** v3.1-beta1: M3 のスタイル（標準 / ぼかしV1 / 2色 / 円形 / レコード）。 */
    private const val KEY_M3_DESIGN = "m3_design"

    /** v3.1-beta1: M3 の背景色ソース（Material You / アルバム色 / 2色 / ぼかし / 手動）。 */
    private const val KEY_M3_BG = "m3_bg_source"

    /** v3.1-beta1: 手動カラーの色（ARGB）。 */
    private const val KEY_M3_MANUAL = "m3_manual_color"

    /**
     * v3.1.1: 前回起動したときの versionCode。
     *「v3.1.1 に更新しました」を一度だけ出すために使う（[UpdateNotice]）。
     */
    private const val KEY_LAST_SEEN_VERSION = "last_seen_version_code"

    /** v3.2: 文字色モード（自動 / 白 / 黒）。One UI・M3 の全スタイルに効く。 */
    private const val KEY_TEXT_INK = "text_ink"

    /** v3.2: 曲が変わったときの背景・ジャケ写の切り替え方（なし / 段階 / 標準フェード）。 */
    private const val KEY_TRANSITION = "bg_transition"

    /** v3.2: One UI ジャケ写ぼかしのぼかし具合（0..100、既定 65）。 */
    private const val KEY_BLUR_STRENGTH = "album_blur_strength"

    /** v3.2: ウィジェットに歌詞を出すか。 */
    private const val KEY_SHOW_LYRICS = "show_lyrics"

    /** v3.2-bate6: フェード切り替えの速さ（ミリ秒。400 / 700 / 1000）。 */
    private const val KEY_FADE_MS = "fade_duration_ms"

    /** v3.2-bate2: 歌詞のタイミング微調整（0.1 秒単位、-20..20）。 */
    private const val KEY_LYRIC_OFFSET = "lyric_offset_tenths"

    /** v3.2-bate13: at Music の集計 ON / OFF（既定 ON）。 */
    private const val KEY_AT_MUSIC_ENABLED = "at_music_enabled"

    /**
     * v3.2.1: 設定 > その他 > ラボ「間奏を自動検知する」（既定 OFF）。
     *
     * ON のとき、歌詞（LRC）に間奏の印が無くても、長い前奏や行と行の長い間を
     * 間奏とみなして、ウィジェットの現在行に「・・・」を出す（[Lrc] の判定）。
     */
    private const val KEY_INTERLUDE_DETECT = "interlude_detect"

    /** v3.3-beta1: 「全面ジャケット」で曲名を出すか（既定 OFF）。 */
    private const val KEY_FULL_COVER_TITLE = "full_cover_title"

    /** v3.3-beta3: 全面ジャケットの曲名の位置（left / center / right。既定 center）。 */
    private const val KEY_FULL_COVER_TITLE_ALIGN = "full_cover_title_align"

    /**
     * v3.3: 全面ジャケットを「枠で切り抜かない（ジャケット全体を表示）」（既定 OFF）。
     *
     * ON のときは、ウィジェットの形・角丸で切り抜かず、元のジャケットを
     * 真四角のまま fitCenter（欠けずに収める）で描く。
     */
    private const val KEY_FULL_COVER_FIT_ALL = "full_cover_fit_all"

    /**
     * v3.3-beta6: 全面ジャケットを「少し小さくする（角を尖らせる）」（既定 OFF）。
     *
     * ON のときは、1枚絵の四隅に数dp（[WidgetBackground.FULL_COVER_CORNER_INSET_DP]）の
     * 透明な余白を入れて、ランチャー（One UI Home 等）の自動の角丸クリップに
     * 四角の角を丸められないようにする。
     */
    private const val KEY_FULL_COVER_SHRINK = "full_cover_shrink"

    const val FULL_COVER_TITLE_LEFT = "left"
    const val FULL_COVER_TITLE_CENTER = "center"
    const val FULL_COVER_TITLE_RIGHT = "right"

    val FULL_COVER_TITLE_ALIGNS = listOf(
        FULL_COVER_TITLE_LEFT, FULL_COVER_TITLE_CENTER, FULL_COVER_TITLE_RIGHT
    )

    /**
     * v3.3-beta1: 「ラボ > ベータ版にする」（既定 OFF）。
     *
     * ON のときは更新確認をリリース一覧（プレリリース含む）から行う。
     * OFF のときは従来どおり安定版のみ。いまプレリリース版を入れていても、
     * 次の安定版が出るまで更新通知は出ない（ダウングレードは案内しない）。
     */
    private const val KEY_BETA_CHANNEL = "beta_channel"

    /** v3.3-beta1: 外部設定（署名済み JSON）の利用と状態。 */
    private const val KEY_REMOTE_ENABLED = "remote_config_enabled"
    private const val KEY_REMOTE_LAST_ATTEMPT = "remote_config_last_attempt"
    private const val KEY_REMOTE_VERSION = "remote_config_version"
    private const val KEY_REMOTE_FETCHED_AT = "remote_config_fetched_at"
    private const val KEY_REMOTE_STATUS = "remote_config_status"
    private const val KEY_REMOTE_DIGEST = "remote_config_digest"
    private const val KEY_REMOTE_COLOR_PRESET = "remote_color_preset"
    private const val KEY_REMOTE_WIDGET_PRESET = "remote_widget_preset"

    /**
     * v3.3（指示書 4-1）: 完全初期化で外部設定のファイルを消せなかったことを
     * 覚えておく印。立っている間は、残っているファイルを有効な設定として
     * 読まない（[RemoteConfigManager.active]）。
     */
    private const val KEY_REMOTE_PURGE_PENDING = "remote_config_purge_pending"

    /**
     * v3.3: 避けたお知らせ（外部設定の `announcement`）の id。
     * 同じ id は一度閉じたら再表示しない（完全初期化で消える）。
     */
    private const val KEY_SEEN_ANNOUNCEMENTS = "seen_announcement_ids"

    /**
     * v3.2.1: One UI 2×2 の下部グラデーションの色（白 / 黒 / ジャケット / カスタム）。
     *
     * 未設定のときは「従来の見た目」に合わせて、文字色の設定（白 / 黒）から
     * 白・黒のどちらかを選ぶ（[effectiveStockGradient]）。
     */
    private const val KEY_STOCK_GRADIENT = "stock_gradient"

    /** v3.2.1: 下部グラデーションの「カスタム」で選んだ色（ARGB）。 */
    private const val KEY_STOCK_GRADIENT_COLOR = "stock_gradient_color"

    /**
     * v3.2.1: One UI 2×2 の下部グラデーションの強さ（0..100%）。
     *
     * 0% は「グラデーションなし」で、幕も下半分のぼかしも乗せず、ジャケ写を
     * そのまま見せる（[WidgetUpdater.stockVeil]）。
     */
    private const val KEY_STOCK_GRADIENT_STRENGTH = "stock_gradient_strength"

    /**
     * v3.2-bate8: 歌詞の行が変わったときの切り替えアニメ（既定 ON）。
     * 標準の ViewFlipper で、下から上へ短くスライド＋フェードする。
     */

    /** No background: the wallpaper shows through. */
    const val BG_TRANSPARENT = "transparent"

    /** One UI / M3 style surface with a user-set opacity (slider). */
    const val BG_TRANSLUCENT = "translucent"

    /** Opaque surface (dark pill for One UI, M3 surface for Material 3). */
    const val BG_SOLID = "solid"

    /**
     * v2.0 ジャケ写ぼかし: the current album art, blurred and centre-cropped to the
     * pill / card shape, under a thin dark scrim. One UI only — Material 3 has its
     * own colour system, so it keeps painting its surface there.
     */
    const val BG_ALBUM = "album_blur"

    /**
     * v2.2-beta: 「透明 / 半透明 / 背景あり」の3区分をやめた。背景は
     *  **標準（スライダーの濃さ）** と **ジャケ写ぼかし** の2つだけで、
     *  濃さ 0% が完全な透明、100% が最大の濃さ。旧「透明」は 0%、
     *  旧「背景あり」は 100% として引き継ぐ（[migrate]）。
     */
    val BG_MODES = listOf(BG_TRANSLUCENT, BG_ALBUM)

    /** 濃さの初期値: 0%（何も敷かない、これまでどおりの見た目）。 */
    const val DEFAULT_ALPHA_PERCENT = 0

    /**
     * v2.2-beta: 旧バージョンが保存した bg_mode を新しい2択へ移す。
     * 透明 → 濃さ 0%、背景あり → 濃さ 100%。何度呼んでも安全。
     */
    private fun migrate(context: Context) {
        val store = prefs(context)
        val stored = store.getString(KEY_BG_MODE, null)
        if (stored == BG_TRANSPARENT || stored == BG_SOLID) {
            store.edit()
                .putString(KEY_BG_MODE, BG_TRANSLUCENT)
                .putInt(KEY_BG_ALPHA, if (stored == BG_SOLID) 100 else 0)
                .apply()
        }
    }

    fun bgMode(context: Context): String {
        migrate(context)
        val stored = prefs(context).getString(KEY_BG_MODE, BG_TRANSLUCENT)
        return if (stored != null && BG_MODES.contains(stored)) stored else BG_TRANSLUCENT
    }

    fun setBgMode(context: Context, mode: String) {
        // 旧値も受け付ける（設定画面から来るのは 標準 / ジャケ写ぼかし だけ）。
        if (!BG_MODES.contains(mode) && mode != BG_TRANSPARENT && mode != BG_SOLID) return
        prefs(context).edit().putString(KEY_BG_MODE, mode).apply()
    }

    /** 濃さ 0..100。0 は完全に透明、100 で一番濃く塗る（v3.1-beta5 で 0〜100% に戻した）。 */
    fun alphaPercent(context: Context): Int {
        migrate(context)
        return prefs(context).getInt(KEY_BG_ALPHA, DEFAULT_ALPHA_PERCENT)
            .coerceIn(ALPHA_RANGE.first, ALPHA_RANGE.last)
    }

    fun setAlphaPercent(context: Context, percent: Int) {
        prefs(context).edit()
            .putString(KEY_BG_MODE, bgMode(context))
            .putInt(KEY_BG_ALPHA, percent.coerceIn(ALPHA_RANGE.first, ALPHA_RANGE.last))
            .apply()
    }

    /**
     * 濃さスライダーの範囲。
     *
     * v3.1-beta4 で 300% まで広げたが、本人の「濃さは100でいい 彩度が300」で
     * v3.1-beta5 は 0〜100% に戻した（100% 超の濃さは彩度側で出せる）。
     */
    val ALPHA_RANGE = 0..100

    /**
     * 100% を超えた濃さの倍率（1.0..1.8）。
     *
     * いまは 0〜100% なので常に 1。古い設定（beta4 の 300% など）を読み込んでも
     * 壊れないよう、計算だけ残しておく（alphaPercent が 100 に丸める）。
     */
    fun densityFactor(percent: Int): Float {
        val p = percent.coerceIn(ALPHA_RANGE.first, ALPHA_RANGE.last)
        if (p <= 100) return 1f
        return 1f + (p - 100) / 200f * 0.8f
    }

    /**
     * v3.1-beta4: 濃さに応じた面の色。100% 以下はそのまま、超えると暗く・濃くする。
     * 黒系はさらに黒く、白系はグレーへ沈む（どちらも「濃い」に見える）。
     */
    fun densityColor(base: Int, percent: Int): Int {
        val factor = densityFactor(percent)
        if (factor <= 1f) return base
        // 1.0 → 0.55 まで落とす（300%）。RGB を同じ比率で下げるので色味は保つ。
        val scale = (1f - (factor - 1f) / 0.8f * 0.45f).coerceIn(0.45f, 1f)
        fun channel(shift: Int): Int {
            val v = (base shr shift) and 0xFF
            return (v * scale).toInt().coerceIn(0, 255)
        }
        return (base and 0xFF000000.toInt()) or
            (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    /**
     * v3.1-beta4: ジャケ写ぼかしに足す追加の幕（黒のアルファ）。
     * 100% で 0、300% で 0x66（40%）。
     */
    fun densityScrim(percent: Int): Int {
        val p = percent.coerceIn(ALPHA_RANGE.first, ALPHA_RANGE.last)
        if (p <= 100) return 0
        return (((p - 100) / 200f) * 0x66).toInt().coerceIn(0, 0x66)
    }

    /**
     * v1.5 One UI ガラス: which glass look the One UI widget paints with
     * (フラット / 黒ガラス / 白ガラス / ジャケ写カラー). Material 3 has its own
     * surface colours and ignores this.
     */
    /**
     * v2.1-beta3.0.4: One UI の見た目は「質感（ガラス / フラット）」と
     * 「色（自動 / 黒 / 白）」の2つに分かれた。
     *
     * 前のバージョンは `oneui_glass` 1つに auto / off / black / white を
     * 詰めていたので、初回だけ読み替えて新しい2つのキーへ移す:
     *
     *   auto  → ガラス + 自動（これまでどおり端末に合わせる）
     *   black → ガラス + 黒
     *   white → ガラス + 白
     *   off   → フラット + 自動（旧フラットは黒固定だったが、いまは端末に合わせる）
     *   album → ガラス + 黒（v2.0-beta2 で廃止したジャケ写ガラス）
     *
     * `oneui_glass` はあとから読まれないよう、移したら消す（何度呼んでも安全）。
     */
    private fun migrateGlass(context: Context) {
        val store = prefs(context)
        if (!store.contains(KEY_ONEUI_GLASS)) return
        val stored = store.getString(KEY_ONEUI_GLASS, null)
        val texture: String
        val tone: String
        when (stored) {
            GlassStyle.GLASS_OFF -> {
                texture = GlassStyle.TEXTURE_FLAT
                tone = GlassStyle.TONE_AUTO
            }

            GlassStyle.GLASS_BLACK, GlassStyle.GLASS_ALBUM_LEGACY -> {
                texture = GlassStyle.TEXTURE_GLASS
                tone = GlassStyle.TONE_BLACK
            }

            GlassStyle.GLASS_WHITE -> {
                texture = GlassStyle.TEXTURE_GLASS
                tone = GlassStyle.TONE_WHITE
            }

            else -> {
                texture = GlassStyle.TEXTURE_GLASS
                tone = GlassStyle.TONE_AUTO
            }
        }
        store.edit()
            .putString(KEY_ONEUI_TEXTURE, texture)
            .putString(KEY_ONEUI_TONE, tone)
            .remove(KEY_ONEUI_GLASS)
            .apply()
    }

    /** 質感: ガラス（ツヤ・フチ線あり）/ フラット（塗りだけ）。 */
    fun oneUiTexture(context: Context): String {
        migrateGlass(context)
        val stored = prefs(context).getString(KEY_ONEUI_TEXTURE, GlassStyle.TEXTURE_GLASS)
        return if (stored != null && GlassStyle.TEXTURES.contains(stored)) {
            stored
        } else {
            GlassStyle.TEXTURE_GLASS
        }
    }

    fun setOneUiTexture(context: Context, value: String) {
        if (!GlassStyle.TEXTURES.contains(value)) return
        migrateGlass(context)
        prefs(context).edit().putString(KEY_ONEUI_TEXTURE, value).apply()
    }

    /** 色: 自動（端末のライト / ダークに追従）/ 黒 / 白。 */
    fun oneUiTone(context: Context): String {
        migrateGlass(context)
        val stored = prefs(context).getString(KEY_ONEUI_TONE, GlassStyle.TONE_AUTO)
        return if (stored != null && GlassStyle.TONES.contains(stored)) stored else GlassStyle.TONE_AUTO
    }

    fun setOneUiTone(context: Context, value: String) {
        if (!GlassStyle.TONES.contains(value)) return
        migrateGlass(context)
        prefs(context).edit().putString(KEY_ONEUI_TONE, value).apply()
    }

    /**
     * v3.2-bate13: One UI の「形」は廃止した（本人の「形は廃止で」）。
     *
     * 描画側がここだけを見るので、常に [OneUiShape.STANDARD]（2行は24dp角丸、
     * 1行はピル）を返す。旧バージョンが保存したリーフ・しずく・まるが残って
     * いても、標準として扱い、保存値も標準へ揃える。
     */
    fun oneUiShape(context: Context): String {
        val store = prefs(context)
        if (store.getString(KEY_ONEUI_SHAPE, OneUiShape.STANDARD) != OneUiShape.STANDARD) {
            store.edit().putString(KEY_ONEUI_SHAPE, OneUiShape.STANDARD).apply()
        }
        return OneUiShape.STANDARD
    }

    fun setOneUiShape(context: Context, value: String) {
        prefs(context).edit().putString(KEY_ONEUI_SHAPE, OneUiShape.STANDARD).apply()
    }

    /** ガラスのフチ線: the crisp 1dp border around the glass surface. */
    fun glassRim(context: Context): Boolean =
        prefs(context).getBoolean(KEY_GLASS_RIM, true)

    fun setGlassRim(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_GLASS_RIM, enabled).apply()
    }

    /**
     * Image alpha of the background layer, 0..255.
     *
     * Applied with `ImageView.setImageAlpha()` (a @RemotableViewMethod since
     * API 16), which is what allows a continuous slider value inside
     * RemoteViews instead of a fixed set of drawables.
     */
    fun bgImageAlpha(context: Context): Int = alphaForPercent(alphaPercent(context))

    /**
     * v2.0-beta2: slider 0..100 → image alpha 0..255.
     *
     * 前の `p^0.7` カーブは上側に寄っていて、30% と 50% の見た目の差が小さく、
     * 80% と 90% では「残りの透け」が 1/3 に減って急に濃く見えていた。
     * いまは残りの透け `(1 - p)` を 2.2 乗で潰すカーブ:
     *
     *   30% → 62% / 50% → 80% / 80% → 94% / 90% → 96%（カバー率）
     *
     * 下と中はぐんと上がって 30↔50 がはっきり違い、上はゆるやかに寝るので
     * 80↔90 はなめらかに見える。0 は 0 のまま（完全に透明）。
     *
     * v3.1-beta7: 100% のときに **アルファ 255（完全不透明）** になるようにした。
     * beta6 までは上限が 0.95（242）だったため、濃さを 100% にしても壁紙が
     * うっすら透けて「半透明」に見えていた（本人の実機スクショ 2026-12-01）。
     */
    fun alphaForPercent(percent: Int): Int {
        val p = percent.coerceIn(ALPHA_RANGE.first, ALPHA_RANGE.last)
        if (p == 0) return 0
        val eased = 1f - (1f - (p.coerceAtMost(100)) / 100f).pow(2.2f)
        val value = FROST_FLOOR + (FROST_CEIL - FROST_FLOOR) * eased
        return (value * 255f).roundToInt().coerceIn(0, 255)
    }

    /** Coverage of the lightest and densest slider position (fraction). */
    private const val FROST_FLOOR = 0.12f

    /** v3.1-beta7: 100% で 255（完全な不透明）。 */
    private const val FROST_CEIL = 1.0f

    /**
     * Shape of the One UI background layer:
     *  1 row  -> perfect capsule (radius = half the height)
     *  2 rows -> 24dp squircle card（v3.2-bate7）
     * (Material 3 picks its container through [m3Container].)
     */
    fun bgDrawable(capsule: Boolean): Int =
        if (capsule) R.drawable.widget_bg_pill else R.drawable.widget_bg_card

    // ------------------------------------------------- Material 3 デザイン --

    /** ダイナミック / ダーク / ライト */
    fun m3Color(context: Context): String {
        val stored = prefs(context).getString(KEY_M3_COLOR, M3Style.COLOR_DYNAMIC)
        return if (stored != null && M3Style.COLORS.contains(stored)) stored else M3Style.COLOR_DYNAMIC
    }

    fun setM3Color(context: Context, value: String) {
        if (!M3Style.COLORS.contains(value)) return
        prefs(context).edit().putString(KEY_M3_COLOR, value).apply()
    }

    /** ウィジェット枠: 角丸カード / カプセル / スクエア */
    fun m3Container(context: Context): String {
        val stored = prefs(context).getString(KEY_M3_CONTAINER, M3Style.CONTAINER_CARD)
        return if (stored == M3Style.CONTAINER_CARD || stored == M3Style.CONTAINER_PILL ||
            stored == M3Style.CONTAINER_SQUARE || WidgetShapes.isValid(stored)
        ) {
            stored!!
        } else {
            M3Style.CONTAINER_CARD
        }
    }

    fun setM3Container(context: Context, value: String) {
        if (!(value == M3Style.CONTAINER_CARD || value == M3Style.CONTAINER_PILL ||
                value == M3Style.CONTAINER_SQUARE || WidgetShapes.isValid(value))
        ) {
            return
        }
        prefs(context).edit().putString(KEY_M3_CONTAINER, value).apply()
    }

    // ------------------------------------------- v3.3-beta1 全面ジャケット --

    /**
     * v3.3-beta1: 「全面ジャケット」デザインで曲名を出すか（既定 OFF）。
     *
     * OFF はジャケット写真だけ（ボタン・シークバー・文字なし）。ON のときだけ、
     * 下に薄い幕を敷いて読みやすい曲名を1行重ねる。
     */
    fun betaChannel(context: Context): Boolean =
        prefs(context).getBoolean(KEY_BETA_CHANNEL, false)

    fun setBetaChannel(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_BETA_CHANNEL, enabled).apply()
    }

    fun fullCoverTitle(context: Context): Boolean =
        prefs(context).getBoolean(KEY_FULL_COVER_TITLE, false)

    fun setFullCoverTitle(context: Context, show: Boolean) {
        prefs(context).edit().putBoolean(KEY_FULL_COVER_TITLE, show).apply()
    }

    /**
     * v3.3-beta3: 全面ジャケットの曲名を左下 / 中央 / 右下のどこに置くか。
     * 未知の値（古い設定・壊れた値）は「中央」に読み替える。
     */
    fun fullCoverTitleAlign(context: Context): String {
        val value = prefs(context).getString(KEY_FULL_COVER_TITLE_ALIGN, null)
        return if (value != null && FULL_COVER_TITLE_ALIGNS.contains(value)) {
            value
        } else {
            FULL_COVER_TITLE_CENTER
        }
    }

    fun setFullCoverTitleAlign(context: Context, value: String) {
        val safe = if (FULL_COVER_TITLE_ALIGNS.contains(value)) value else FULL_COVER_TITLE_CENTER
        prefs(context).edit().putString(KEY_FULL_COVER_TITLE_ALIGN, safe).apply()
    }

    /**
     * v3.3: 全面ジャケットで「枠で切り抜かない（ジャケット全体を表示）」（既定 OFF）。
     *
     * OFF は従来どおり「ジャケットの形」で切り抜いてセルいっぱい。ON は形で
     * 切り抜かず、ジャケットを欠けずに収める（余白は透過）。
     */
    fun fullCoverFitAll(context: Context): Boolean =
        prefs(context).getBoolean(KEY_FULL_COVER_FIT_ALL, false)

    fun setFullCoverFitAll(context: Context, fitAll: Boolean) {
        prefs(context).edit().putBoolean(KEY_FULL_COVER_FIT_ALL, fitAll).apply()
    }

    /**
     * v3.3-beta6: 全面ジャケットを「少し小さくする（角を尖らせる）」（既定 OFF）。
     *
     * ON のときは、写真の四隅に 5〜6dp の透明な余白を入れて、ランチャーの角丸
     * クリップの内側に四角の角が残るようにする（[WidgetBackground.fullCover]）。
     */
    fun fullCoverShrink(context: Context): Boolean =
        prefs(context).getBoolean(KEY_FULL_COVER_SHRINK, false)

    fun setFullCoverShrink(context: Context, shrink: Boolean) {
        prefs(context).edit().putBoolean(KEY_FULL_COVER_SHRINK, shrink).apply()
    }

    // ------------------------------------------- v3.3-beta1 外部設定（遠隔） --

    /**
     * 外部設定（GitHub の署名済み JSON）を使うか（旧バージョンの保存値）。
     *
     * v3.3-beta7: 標準機能になったため参照しない（[RemoteConfigManager.isEnabled]）。
     * キー自体は残し、完全初期化で false に戻す（以前の版から更新した端末でも
     * 読めるようにしてある）。
     */
    fun remoteConfigEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_REMOTE_ENABLED, false)

    /**
     * v3.3-beta7: 外部設定は標準機能になり、この切り替えは使わない。
     *
     * 以前の版から更新した端末のテスト（旧仕様の前提を確かめるもの）が
     * そのまま動くよう、値の読み書きだけは残してある。
     * [RemoteConfigManager.isEnabled] はこの値を参照しない。
     */
    fun setRemoteConfigEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_REMOTE_ENABLED, enabled).apply()
    }

    /**
     * v3.3-beta7: 最後に **試行** した日時（Unix ミリ秒。0 = 未試行）。
     * 失敗を含めて記録し、起動のたびに通信しないようにする。
     */
    fun remoteConfigLastAttempt(context: Context): Long =
        prefs(context).getLong(KEY_REMOTE_LAST_ATTEMPT, 0L)

    fun setRemoteConfigLastAttempt(context: Context, at: Long) {
        prefs(context).edit().putLong(KEY_REMOTE_LAST_ATTEMPT, at).apply()
    }

    /** 最後に正常に取得・適用した設定の configVersion（巻き戻し検知に使う）。 */
    fun remoteConfigVersion(context: Context): Int =
        prefs(context).getInt(KEY_REMOTE_VERSION, 0)

    fun setRemoteConfigVersion(context: Context, version: Int) {
        prefs(context).edit().putInt(KEY_REMOTE_VERSION, version.coerceAtLeast(0)).apply()
    }

    /** 最後に正常取得した日時（Unix ミリ秒。0 = 未取得）。 */
    fun remoteConfigFetchedAt(context: Context): Long =
        prefs(context).getLong(KEY_REMOTE_FETCHED_AT, 0L)

    fun setRemoteConfigFetchedAt(context: Context, at: Long) {
        prefs(context).edit().putLong(KEY_REMOTE_FETCHED_AT, at).apply()
    }

    /** 最後の取得の結果（[RemoteConfigStatus] の ID）。 */
    fun remoteConfigStatus(context: Context): String =
        prefs(context).getString(KEY_REMOTE_STATUS, RemoteConfigStatus.NONE)
            ?: RemoteConfigStatus.NONE

    fun setRemoteConfigStatus(context: Context, status: String) {
        prefs(context).edit().putString(KEY_REMOTE_STATUS, status).apply()
    }

    /** 最後に取得した config.json の SHA-256（同一バージョンの内容変更検知）。 */
    fun remoteConfigDigest(context: Context): String =
        prefs(context).getString(KEY_REMOTE_DIGEST, "") ?: ""

    fun setRemoteConfigDigest(context: Context, digest: String) {
        prefs(context).edit().putString(KEY_REMOTE_DIGEST, digest).apply()
    }

    /** 色プリセット（外部設定）の選択。空 = 使わない。 */
    fun remoteColorPreset(context: Context): String =
        prefs(context).getString(KEY_REMOTE_COLOR_PRESET, "") ?: ""

    fun setRemoteColorPreset(context: Context, id: String) {
        prefs(context).edit().putString(KEY_REMOTE_COLOR_PRESET, id).apply()
    }

    /** ウィジェットのデザインプリセット（外部設定）の選択。空 = 使わない。 */
    fun remoteWidgetPreset(context: Context): String =
        prefs(context).getString(KEY_REMOTE_WIDGET_PRESET, "") ?: ""

    fun setRemoteWidgetPreset(context: Context, id: String) {
        prefs(context).edit().putString(KEY_REMOTE_WIDGET_PRESET, id).apply()
    }

    /** v3.3: 完全初期化で外部設定を消しきれなかったか（残っている設定を読まない印）。 */
    fun remoteConfigPurgePending(context: Context): Boolean =
        prefs(context).getBoolean(KEY_REMOTE_PURGE_PENDING, false)

    fun setRemoteConfigPurgePending(context: Context, pending: Boolean) {
        prefs(context).edit().putBoolean(KEY_REMOTE_PURGE_PENDING, pending).apply()
    }

    /** v3.3: 確認済みのお知らせの id（最大 [MAX_SEEN_ANNOUNCEMENTS] 件）。 */
    fun seenAnnouncements(context: Context): Set<String> = try {
        prefs(context).getStringSet(KEY_SEEN_ANNOUNCEMENTS, emptySet()) ?: emptySet()
    } catch (t: Throwable) {
        emptySet()
    }

    fun hasSeenAnnouncement(context: Context, id: String): Boolean =
        id.isNotBlank() && seenAnnouncements(context).contains(id)

    /**
     * v3.3: お知らせを確認済みにする（同じ id は出さない）。
     *
     * 無駄に増えないよう、上限を超えたら記録を捨てる（次回そこまで届いた
     * お知らせはもう配信されない想定）。書き込みは小さく、UI を待たせない
     * `apply()` でよい（表示の制御はすぐ次のフレームで反映される）。
     */
    fun markAnnouncementSeen(context: Context, id: String) {
        if (id.isBlank()) return
        val current = seenAnnouncements(context)
        if (current.contains(id)) return
        // 古いものから落とす（上限を超えても記録が育ち続けない）。
        val next = LinkedHashSet(current)
        next.add(id)
        while (next.size > MAX_SEEN_ANNOUNCEMENTS) {
            next.remove(next.first())
        }
        prefs(context).edit().putStringSet(KEY_SEEN_ANNOUNCEMENTS, next).apply()
    }

    /** 確認済みのお知らせの記録を消す（完全初期化用）。 */
    fun clearSeenAnnouncements(context: Context) {
        prefs(context).edit().remove(KEY_SEEN_ANNOUNCEMENTS).apply()
    }

    /** 覚えておく確認済み id の上限。 */
    private const val MAX_SEEN_ANNOUNCEMENTS = 50

    /**
     * ジャケットの形: 丸 / 角丸 / スクエア。
     *
     * v3.2-bate13: スカラップ（花形）は削除した。保存値がスカラップだった
     * 場合はラウンデッド（角丸）へ戻す。
     */
    fun m3ArtShape(context: Context): String {
        val stored = prefs(context).getString(KEY_M3_ART_SHAPE, M3Style.ART_SQUIRCLE)
        return if (WidgetShapes.isValid(stored)) stored!! else M3Style.ART_SQUIRCLE
    }

    fun setM3ArtShape(context: Context, value: String) {
        if (!WidgetShapes.isValid(value)) return
        prefs(context).edit().putString(KEY_M3_ART_SHAPE, value).apply()
    }

    /**
     * ボタンの枠: 丸 / 角丸 / スクエア。
     *
     * v3.2-bate13: スカラップ（花形）は削除。保存値がスカラップだった場合は
     * ラウンデッドへ戻す。
     */
    fun m3ButtonShape(context: Context): String {
        val stored = prefs(context).getString(KEY_M3_BUTTON_SHAPE, M3Style.BUTTON_ROUND)
        return if (WidgetShapes.isValid(stored)) stored!! else M3Style.BUTTON_ROUND
    }

    fun setM3ButtonShape(context: Context, value: String) {
        if (!WidgetShapes.isValid(value)) return
        prefs(context).edit().putString(KEY_M3_BUTTON_SHAPE, value).apply()
    }

    // ------------------------------------------- 曲名の行数 / アーティスト --

    /**
     * v2.1: 曲名の最大行数（1 または 2）。1行のピルでも 2行にすると、
     * 文字を一段小さくして収める（[com.musicwidget.app.WidgetUpdater.titleSize]）。
     */
    fun titleLines(context: Context): Int =
        prefs(context).getInt(KEY_TITLE_LINES, 1).coerceIn(1, 2)

    fun setTitleLines(context: Context, lines: Int) {
        prefs(context).edit().putInt(KEY_TITLE_LINES, lines.coerceIn(1, 2)).apply()
    }

    /** v2.1: 曲名の下にアーティスト名を出すか（既定は表示）。 */
    fun showArtist(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SHOW_ARTIST, true)

    fun setShowArtist(context: Context, show: Boolean) {
        prefs(context).edit().putBoolean(KEY_SHOW_ARTIST, show).apply()
    }

    // -------------------------------------------------- 背景の彩度 --

    /** 彩度の初期値: 130%（倍率は約 1.75。素のジャケ写 100% より少し色を起こす）。 */
    const val DEFAULT_SATURATION_PERCENT = 130

    /** 彩度スライダーの範囲（0 = モノクロ、300 = かなりビビッド）。 */
    val SATURATION_RANGE = 0..300

    /**
     * ジャケ写ぼかし背景の彩度（0..300）。
     * 100% でジャケ写そのままの色、130% でこれまでの鮮やかさ、上げるほどビビッド。
     */
    fun bgSaturationPercent(context: Context): Int =
        prefs(context).getInt(KEY_BG_SATURATION, DEFAULT_SATURATION_PERCENT)
            .coerceIn(SATURATION_RANGE.first, SATURATION_RANGE.last)

    fun setBgSaturationPercent(context: Context, percent: Int) {
        prefs(context).edit()
            .putInt(KEY_BG_SATURATION, percent.coerceIn(SATURATION_RANGE.first, SATURATION_RANGE.last))
            .apply()
    }

    /**
     * 彩度スライダーの値 → `ColorMatrix.setSaturation()` に渡す倍率。
     *
     * v3.2: 「300% にしても薄い」という指摘を受けて、上側を大きく広げた。
     * v3.2-bate2: 300% の 6.7 倍はカラフルなジャケ写で蛍光色に飛びすぎた
     *   （本人の実機動画）ので、全体を落ち着かせた。
     *   0% → 0（モノクロ）
     *   100% → 1.25（ジャケ写の色を少しだけ起こす）
     *   300% → 4.6（鮮やかだけど破綻しない上限）
     */
    fun saturationFactor(percent: Int): Float {
        val p = percent.coerceIn(SATURATION_RANGE.first, SATURATION_RANGE.last)
        return if (p <= 100) {
            p / 100f * 1.25f
        } else {
            1.25f + (p - 100) / 200f * (4.6f - 1.25f)
        }
    }

    // ------------------------------------------------- v3.1 M3 スタイル --

    /** 選んでいる M3 のスタイル（保存値。サイズ対応は M3Design.resolve が見る）。 */
    fun m3Design(context: Context): String =
        M3Design.normalize(prefs(context).getString(KEY_M3_DESIGN, M3Design.CLASSIC))

    fun setM3Design(context: Context, value: String) {
        if (!M3Design.ALL.contains(value)) return
        prefs(context).edit().putString(KEY_M3_DESIGN, value).apply()
    }

    /**
     * M3 の背景色ソース。既定は Material You（これまでの見た目）。
     *
     * v3.1-beta11: 選択肢から「ぼかし背景」（[M3Background.BLUR]）を外した。
     * 保存値に残っている端末は、いちばん近い見た目の「アルバム色」へ安全に
     * 読み替える（ジャケ写から色を作るので、古い設定でも破綻しない）。
     */
    fun m3BgSource(context: Context): String =
        M3Background.normalizeChoice(prefs(context).getString(KEY_M3_BG, M3Background.DYNAMIC))

    fun setM3BgSource(context: Context, value: String) {
        if (!M3Background.ALL.contains(value)) return
        prefs(context).edit().putString(KEY_M3_BG, value).apply()
    }

    /** 手動カラー（ARGB）。不透明にそろえて返す。 */
    fun m3ManualColor(context: Context): Int =
        prefs(context).getInt(KEY_M3_MANUAL, M3Background.DEFAULT_MANUAL) or (0xFF shl 24)

    fun setM3ManualColor(context: Context, color: Int) {
        prefs(context).edit().putInt(KEY_M3_MANUAL, color or (0xFF shl 24)).apply()
    }

    // ------------------------------------------------- プログレスバー --

    /** v2.1-beta5: 曲の進み具合の極細バーを出すか（既定は表示）。 */
    fun showProgress(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SHOW_PROGRESS, true)

    fun setShowProgress(context: Context, show: Boolean) {
        prefs(context).edit().putBoolean(KEY_SHOW_PROGRESS, show).apply()
    }

    // ------------------------------------------------ 最後に使った音楽アプリ --

    // ------------------------------------------------- 対応アプリの取捨選択 --

    /**
     * v2.0-beta3: ウィジェットが読み取り・操作してよい音楽アプリ。
     *
     * 既定は対応4アプリすべて。Apple Music だけにしたい人が、Amazon Music の
     * 止まったセッションを拾ったり、Amazon Music を開いたりしないようにする。
     */
    fun enabledPlayers(context: Context): List<String> {
        // v3.3-beta1: 外部設定で追加された対応アプリ（media_session 等で読めるもの）。
        // JSON で enabled=true のものは、端末の設定一覧に出していなくても有効にする。
        // v3.3-beta3: 「対応アプリ」の一覧は [NowPlaying.supportedPackages] に
        // 一元化した（MediaSession の選択と同じ順番・同じ期限切れ判定を使う）。
        val all = NowPlaying.supportedPackages(context)
        val extras = all.filterNot { NowPlaying.SUPPORTED_PACKAGES.contains(it) }
        val stored = prefs(context).getStringSet(KEY_ENABLED_PLAYERS, null)
        val disabled = prefs(context).getStringSet(KEY_DISABLED_PLAYERS, emptySet()) ?: emptySet()
        val baseOn = if (stored == null) all.filterNot { extras.contains(it) }
        else all.filter { stored.contains(it) && !extras.contains(it) }
        return (baseOn + extras)
            .filterNot { disabled.contains(it) }
            .sortedBy { all.indexOf(it) }
    }

    fun isPlayerEnabled(context: Context, packageName: String?): Boolean {
        if (packageName == null) return false
        return enabledPlayers(context).contains(packageName)
    }

    fun setPlayerEnabled(context: Context, packageName: String, enabled: Boolean) {
        // v3.3-beta3: 外部設定で追加された対応アプリも、ON / OFF を保存できる。
        if (!NowPlaying.isSupported(context, packageName)) return
        if (NowPlaying.SUPPORTED_PACKAGES.contains(packageName)) {
            val next = enabledPlayers(context).toMutableSet()
            if (enabled) next.add(packageName) else next.remove(packageName)
            prefs(context).edit().putStringSet(KEY_ENABLED_PLAYERS, next).apply()
        } else {
            // 追加アプリは「OFF の一覧」だけを覚える（既定 ON）。
            val disabled = (prefs(context).getStringSet(KEY_DISABLED_PLAYERS, emptySet())
                ?: emptySet()).toMutableSet()
            if (enabled) disabled.remove(packageName) else disabled.add(packageName)
            prefs(context).edit().putStringSet(KEY_DISABLED_PLAYERS, disabled).apply()
        }
    }

    /**
     * v2.0-beta2: 最後にウィジェットが操作した音楽アプリ。
     *
     * タスクキル後は MediaSession 自体が消えるので、セッションが見つからない
     * ときに「どのアプリを起こしにいくか」をここから決める。
     */
    fun lastMusicPackage(context: Context): String {
        val stored = prefs(context).getString(KEY_LAST_MUSIC_APP, null)
        val enabled = enabledPlayers(context)
        // v2.0-beta3: オフにしたアプリには戻らない（Amazon Music を開かない）。
        if (stored != null && enabled.contains(stored)) return stored
        if (enabled.contains(NowPlaying.APPLE_MUSIC_PACKAGE)) return NowPlaying.APPLE_MUSIC_PACKAGE
        return enabled.firstOrNull() ?: NowPlaying.APPLE_MUSIC_PACKAGE
    }

    fun setLastMusicPackage(context: Context, packageName: String?) {
        if (packageName == null) return
        if (!NowPlaying.isSupported(context, packageName)) return
        prefs(context).edit().putString(KEY_LAST_MUSIC_APP, packageName).apply()
    }

    /**
     * v2.0 リセット: back to the look a fresh install paints.
     * The notification-access grant and the placed widgets are not touched.
     */
    fun reset(context: Context) {
        prefs(context).edit()
            .putString(KEY_BG_MODE, BG_TRANSLUCENT)
            .putInt(KEY_BG_ALPHA, DEFAULT_ALPHA_PERCENT)
            .remove(KEY_BG_GRADIENT_LEGACY)
            .remove(KEY_ONEUI_GLASS)
            .putString(KEY_ONEUI_TEXTURE, GlassStyle.TEXTURE_GLASS)
            .putString(KEY_ONEUI_TONE, GlassStyle.TONE_AUTO)
            .putBoolean(KEY_GLASS_RIM, true)
            .putString(KEY_ONEUI_SHAPE, OneUiShape.STANDARD)
            .putString(KEY_M3_COLOR, M3Style.COLOR_DYNAMIC)
            .putString(KEY_M3_CONTAINER, M3Style.CONTAINER_CARD)
            .putString(KEY_M3_ART_SHAPE, M3Style.ART_SQUIRCLE)
            .putString(KEY_M3_BUTTON_SHAPE, M3Style.BUTTON_ROUND)
            .putInt(KEY_TITLE_LINES, 1)
            .putBoolean(KEY_SHOW_ARTIST, true)
            .putInt(KEY_BG_SATURATION, DEFAULT_SATURATION_PERCENT)
            .putBoolean(KEY_SHOW_PROGRESS, true)
            .putString(KEY_M3_DESIGN, M3Design.CLASSIC)
            .putString(KEY_M3_BG, M3Background.DYNAMIC)
            .putInt(KEY_M3_MANUAL, M3Background.DEFAULT_MANUAL)
            // v3.2: 文字色・切り替え・ぼかし具合・歌詞も初期値へ。
            .putString(KEY_TEXT_INK, INK_AUTO)
            .putString(KEY_TRANSITION, TRANSITION_NONE)
            .putInt(KEY_BLUR_STRENGTH, DEFAULT_BLUR_PERCENT)
            .putBoolean(KEY_SHOW_LYRICS, false)
            .putInt(KEY_LYRIC_OFFSET, 0)
            // v3.3-beta1: 全面ジャケットの曲名表示・ベータ版チャネル・外部設定。
            .putBoolean(KEY_FULL_COVER_TITLE, false)
            .putString(KEY_FULL_COVER_TITLE_ALIGN, FULL_COVER_TITLE_CENTER)
            .putBoolean(KEY_FULL_COVER_FIT_ALL, false)
            .putBoolean(KEY_FULL_COVER_SHRINK, false)
            .putBoolean(KEY_BETA_CHANNEL, false)
            .putBoolean(KEY_REMOTE_ENABLED, false)
            .putInt(KEY_REMOTE_VERSION, 0)
            .putLong(KEY_REMOTE_FETCHED_AT, 0L)
            .putString(KEY_REMOTE_STATUS, RemoteConfigStatus.NONE)
            .putString(KEY_REMOTE_DIGEST, "")
            .putString(KEY_REMOTE_COLOR_PRESET, "")
            .putString(KEY_REMOTE_WIDGET_PRESET, "")
            // v3.3: 消しきれていない印も初期値へ（次の clear() の結果で入れ直す）。
            .putBoolean(KEY_REMOTE_PURGE_PENDING, false)
            // v3.3: 確認済みのお知らせの記録も消す（初期化後は同じお知らせも出せる）。
            .remove(KEY_SEEN_ANNOUNCEMENTS)
            // v3.2.1: ラボの間奏検知（既定 OFF）と、2×2 の下部グラデーション
            // （未設定＝従来の文字色設定から決める）も初期値へ戻す。
            // v3.3-beta2: 間奏検知は標準機能（保存値は互換のため残す）。
            .putBoolean(KEY_INTERLUDE_DETECT, true)
            .remove(KEY_STOCK_GRADIENT)
            .remove(KEY_STOCK_GRADIENT_COLOR)
            .putInt(KEY_STOCK_GRADIENT_STRENGTH, DEFAULT_STOCK_GRADIENT_STRENGTH)
            // v3.2-bate14: at Music の初期値は OFF（新規インストールと同じ）。
            // 既存利用者の移行は [atMusicEnabled] が面倒を見る。
            .putBoolean(KEY_AT_MUSIC_ENABLED, false)
            // v3.2-bate5: フェードは既定の 0.5 秒。
            .putInt(KEY_FADE_MS, FADE_DEFAULT_MS)
            .remove(KEY_ENABLED_PLAYERS)
            .remove(KEY_DISABLED_PLAYERS)
            // v3.3-beta6（指示書 1-1）: 最後に使った音楽アプリ（last_music_package）も
            // 消す。残すと、完全初期化のあとに過去のアプリが復元されてしまう
            // （[lastMusicPackage] が保存値を優先するため）。
            .remove(KEY_LAST_MUSIC_APP)
            // v3.3-beta2: 「歌詞の指定」も全部消す（widget_prefs）。
            .remove("lyrics_pins")
            .apply()
    }

    /**
     * v3.1.1: 前回起動したときの versionCode（未保存なら 0）。
     */
    fun lastSeenVersionCode(context: Context): Int =
        prefs(context).getInt(KEY_LAST_SEEN_VERSION, 0)

    fun setLastSeenVersionCode(context: Context, versionCode: Int) {
        prefs(context).edit().putInt(KEY_LAST_SEEN_VERSION, versionCode).apply()
    }

    // ------------------------------------------------------- v3.2 文字色 --

    /** 文字色: 背景に合わせて自動で決める（これまでどおり）。 */
    const val INK_AUTO = "auto"

    /** 文字色: どの背景でも白。 */
    const val INK_WHITE = "white"

    /** 文字色: どの背景でも黒。 */
    const val INK_BLACK = "black"

    val INK_MODES = listOf(INK_AUTO, INK_WHITE, INK_BLACK)

    fun textInk(context: Context): String {
        val stored = prefs(context).getString(KEY_TEXT_INK, INK_AUTO)
        return if (stored != null && INK_MODES.contains(stored)) stored else INK_AUTO
    }

    fun setTextInk(context: Context, value: String) {
        if (!INK_MODES.contains(value)) return
        prefs(context).edit().putString(KEY_TEXT_INK, value).apply()
    }

    /**
     * v3.2: 強制的に使う文字・アイコンの色（null = 自動判定）。
     * One UI も Material 3 も、キャンバス描画もこの1か所を見る。
     */
    fun forcedInk(context: Context): Int? = when (textInk(context)) {
        INK_WHITE -> 0xFFFFFFFF.toInt()
        INK_BLACK -> 0xFF17171C.toInt()
        else -> null
    }

    // ------------------------------------------------------ v3.2 切り替え --

    /** 曲が変わったときの切り替え方: なし（これまでどおり即時）。 */
    const val TRANSITION_NONE = "none"

    /** 前後の絵を ViewFlipper のフェードで切り替える（速さは [fadeDurationMs]）。 */
    const val TRANSITION_FADE = "fade"

    /**
     * v3.2-bate5: 廃止した「段階クロスフェード」の旧保存値。
     *
     * 読み込み時にだけ使い、見つけたら「フェード ON」として保存し直す
     * （[transition]）。設定画面から新しく保存されることはない。
     */
    private const val TRANSITION_STEPS_LEGACY = "steps"

    val TRANSITIONS = listOf(TRANSITION_NONE, TRANSITION_FADE)

    /**
     * v3.2-bate5: 曲が変わったときの切り替え方。
     *
     * 「段階クロスフェード」は廃止した。旧バージョンが保存した `steps` は
     * その場で `fade` に読み替えて保存する（本人の指定どおり、STEPS だった
     * ときは FADE 扱いにフォールバック）。
     */
    fun transition(context: Context): String {
        val stored = prefs(context).getString(KEY_TRANSITION, TRANSITION_NONE)
        if (stored == TRANSITION_STEPS_LEGACY) {
            prefs(context).edit().putString(KEY_TRANSITION, TRANSITION_FADE).apply()
            return TRANSITION_FADE
        }
        return if (stored != null && TRANSITIONS.contains(stored)) stored else TRANSITION_NONE
    }

    fun setTransition(context: Context, value: String) {
        val normalized = if (value == TRANSITION_STEPS_LEGACY) TRANSITION_FADE else value
        if (!TRANSITIONS.contains(normalized)) return
        prefs(context).edit().putString(KEY_TRANSITION, normalized).apply()
    }

    /** v3.2-bate5: 「フェード切り替え」スイッチが ON か。 */
    fun fadeEnabled(context: Context): Boolean = transition(context) == TRANSITION_FADE

    /**
     * v3.2-bate13: at Music の集計 ON / OFF。
     *
     * OFF のあいだは [MusicNowRepository.observe] を呼ばないだけで、保存済みの
     * 集計は消さない（本人の「過去の保存データは消さない」）。
     *
     * v3.2-bate14: 初期値を **OFF** にした（再生履歴を勝手に集めない）。
     * ただし、キーが無い旧バージョンから更新した利用者は、すでに集計があるなら
     * ON を維持する（黙って集計が止まらないように）。新規インストールと
     * 完全初期化のあとは OFF（[reset] が false を書く）。
     */
    fun atMusicEnabled(context: Context): Boolean {
        val store = prefs(context)
        if (store.contains(KEY_AT_MUSIC_ENABLED)) {
            return store.getBoolean(KEY_AT_MUSIC_ENABLED, false)
        }
        // 未設定: 旧バージョンからの更新か、新規インストール。
        val existing = MusicNowRepository.hasStoredData(context)
        store.edit().putBoolean(KEY_AT_MUSIC_ENABLED, existing).apply()
        return existing
    }

    fun setAtMusicEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AT_MUSIC_ENABLED, enabled).apply()
    }

    fun setFadeEnabled(context: Context, enabled: Boolean) {
        setTransition(context, if (enabled) TRANSITION_FADE else TRANSITION_NONE)
    }

    /**
     * v3.2-bate13: フェード全体の長さ。本人の「アニメーションが長い」「fps が
     * 出ていない」を受けて、0.7 秒 → **0.38 秒** に短縮した。
     *
     * v3.2-bate15: さらに **0.27 秒** へ。中間フレームは 2 枚（3枚から減らすと
     * One UI Home に間引かれにくい）、90ms 間隔 × 2枚 + 最後の実物更新（3つ目）
     * ＝およそ 0.27 秒。溶け方は ease-out quad のままで、パッと切り替わらない。
     * 旧バージョンが保存した速さ（300 / 400 / 500 / 700 / 800 / 1000）は、
     * 読み込み時に 0.27 秒へ寄せて保存し直す。
     */
    const val FADE_DEFAULT_MS = 270

    /** フェードの速さ（ミリ秒）。速さの選択は無いので常に [FADE_DEFAULT_MS]。 */
    fun fadeDurationMs(context: Context): Int {
        val store = prefs(context)
        if (store.getInt(KEY_FADE_MS, FADE_DEFAULT_MS) != FADE_DEFAULT_MS) {
            store.edit().putInt(KEY_FADE_MS, FADE_DEFAULT_MS).apply()
        }
        return FADE_DEFAULT_MS
    }

    /**
     * 旧バージョンの呼び出しとの互換用。渡された値に関係なく 0.27 秒で保存する
     * （速さの選択 UI はもう無い）。
     */
    fun setFadeDurationMs(context: Context, durationMs: Int) {
        prefs(context).edit().putInt(KEY_FADE_MS, FADE_DEFAULT_MS).apply()
    }

    // -------------------------------------------------------- v3.2 ぼかし --

    /** ぼかし具合の初期値: これまでの見た目（芯 40px・半径 7）に相当する 65%。 */
    const val DEFAULT_BLUR_PERCENT = 65

    val BLUR_RANGE = 0..100

    fun blurPercent(context: Context): Int =
        prefs(context).getInt(KEY_BLUR_STRENGTH, DEFAULT_BLUR_PERCENT)
            .coerceIn(BLUR_RANGE.first, BLUR_RANGE.last)

    fun setBlurPercent(context: Context, percent: Int) {
        prefs(context).edit()
            .putInt(KEY_BLUR_STRENGTH, percent.coerceIn(BLUR_RANGE.first, BLUR_RANGE.last))
            .apply()
    }

    /**
     * v3.2: ぼかし具合 → ぼかしの芯の解像度（px）。
     *
     * 0%（くっきり）で 200px・半径 0、65%（これまで）で 40px・半径 7、
     * 100%（強ぼかし）で 18px・半径 15。ジャケ写の形が分かる 65% を基準に、
     * 下は「写真そのまま」、上は「色の塊」まで動く。数値は [WidgetBackground.albumBlur]。
     */
    fun blurSourcePx(percent: Int): Int {
        val p = percent.coerceIn(BLUR_RANGE.first, BLUR_RANGE.last)
        return when {
            p <= DEFAULT_BLUR_PERCENT -> lerpInt(200, 40, p / DEFAULT_BLUR_PERCENT.toFloat())
            else -> lerpInt(40, 18, (p - DEFAULT_BLUR_PERCENT) / (100f - DEFAULT_BLUR_PERCENT))
        }
    }

    /** v3.2: ぼかし具合 → ぼかし半径（芯の px）。0% は 0（ぼかさない）。 */
    fun blurRadius(percent: Int): Int {
        val p = percent.coerceIn(BLUR_RANGE.first, BLUR_RANGE.last)
        return when {
            p <= DEFAULT_BLUR_PERCENT -> lerpInt(0, 7, p / DEFAULT_BLUR_PERCENT.toFloat())
            else -> lerpInt(7, 15, (p - DEFAULT_BLUR_PERCENT) / (100f - DEFAULT_BLUR_PERCENT))
        }
    }

    private fun lerpInt(from: Int, to: Int, t: Float): Int =
        (from + (to - from) * t.coerceIn(0f, 1f)).roundToInt()

    // ---------------------------------------------------------- v3.2 歌詞 --

    /** LRCLIB のベース URL（歌詞の自動取得の1つ目）。 */
    const val LRCLIB_BASE = "https://lrclib.net"

    /**
     * v3.2-bate2: 歌詞のタイミング微調整（0.1 秒単位の整数、-20..+20）。
     * ＋ で歌詞が遅く、− で早く出る。
     */
    val LYRIC_OFFSET_RANGE = -20..20

    fun lyricOffsetTenths(context: Context): Int =
        prefs(context).getInt(KEY_LYRIC_OFFSET, 0)
            .coerceIn(LYRIC_OFFSET_RANGE.first, LYRIC_OFFSET_RANGE.last)

    fun setLyricOffsetTenths(context: Context, tenths: Int) {
        prefs(context).edit()
            .putInt(KEY_LYRIC_OFFSET, tenths.coerceIn(LYRIC_OFFSET_RANGE.first, LYRIC_OFFSET_RANGE.last))
            .apply()
    }

    /** タイミング微調整（ミリ秒）。 */
    fun lyricOffsetMs(context: Context): Long = lyricOffsetTenths(context) * 100L


    fun showLyrics(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SHOW_LYRICS, false)

    fun setShowLyrics(context: Context, show: Boolean) {
        prefs(context).edit().putBoolean(KEY_SHOW_LYRICS, show).apply()
    }

    /**
     * v3.2.1: 設定 > その他 > ラボ「間奏を自動検知する」（既定 OFF）。
     *
     * 未設定なら false。完全初期化（[reset]）でも false に戻る。
     */
    /**
     * v3.3-beta2: 間奏の自動検知は **標準機能**（常時有効）。
     *
     * v3.2.1〜v3.3-beta1 はラボのスイッチ（既定 OFF）で切り替えていたが、
     * 本人の指定（2026-12-13）で標準機能へ昇格した。保存値
     * （[KEY_INTERLUDE_DETECT]）は、古いバージョンへ戻したときのために残し、
     * ここでは常に true を返す（OFF にはできない）。
     */
    fun interludeDetection(@Suppress("UNUSED_PARAMETER") context: Context): Boolean = true

    /** 互換用。標準化したので保存するだけで、[interludeDetection] は常に true。 */
    fun setInterludeDetection(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_INTERLUDE_DETECT, enabled).apply()
    }

    // -------------------------------------- v3.2.1 One UI 2×2 下部グラデ --//

    /** 下部グラデーション: 白い幕（明るい背景＋濃い文字）。 */
    /**
     * v3.2.2: ジャケットの色に応じて、白または黒の幕を自動で選ぶ。
     * （暗いジャケット→黒、明るいジャケット→白）
     */
    const val STOCK_GRADIENT_AUTO = "auto"

    const val STOCK_GRADIENT_WHITE = "white"

    /** 下部グラデーション: 黒い幕（暗い背景＋白い文字）。従来の見た目。 */
    const val STOCK_GRADIENT_BLACK = "black"

    /** 下部グラデーション: ジャケ写から取った色（暗すぎないトーン）。 */
    const val STOCK_GRADIENT_ALBUM = "album"

    /** 下部グラデーション: 利用者が選んだ色。 */
    const val STOCK_GRADIENT_CUSTOM = "custom"

    /** v3.2.2: 画面に出す順（自動 / 白 / 黒 / ジャケット / カスタム）。 */
    val STOCK_GRADIENTS = listOf(
        STOCK_GRADIENT_AUTO,
        STOCK_GRADIENT_WHITE,
        STOCK_GRADIENT_BLACK,
        STOCK_GRADIENT_ALBUM,
        STOCK_GRADIENT_CUSTOM
    )

    /** 「カスタム」の初期色（落ち着いた濃いグレー。白文字が読めるトーン）。 */
    val DEFAULT_STOCK_GRADIENT_COLOR = 0xFF2B2B33.toInt()

    /**
     * 下部グラデーションの強さの範囲（%）。
     *
     * 0 = グラデーションなし（ジャケ写そのまま）、100 = 幕が一番濃い。
     */
    val STOCK_GRADIENT_STRENGTH_RANGE = 0..100

    /**
     * 下部グラデーションの強さの初期値（%）。
     *
     * 下半分が自然に沈んで、文字が読みやすくなる濃さ。ジャケ写の柄は残る。
     */
    const val DEFAULT_STOCK_GRADIENT_STRENGTH = 70

    /**
     * v3.2.1: 保存されている下部グラデーションの色。null は未設定
     * （＝従来の見た目。文字色の設定から白・黒を選ぶ）。
     */
    fun stockGradient(context: Context): String? {
        val stored = prefs(context).getString(KEY_STOCK_GRADIENT, null)
        return if (stored != null && STOCK_GRADIENTS.contains(stored)) stored else null
    }

    fun setStockGradient(context: Context, value: String) {
        if (!STOCK_GRADIENTS.contains(value)) return
        prefs(context).edit().putString(KEY_STOCK_GRADIENT, value).apply()
    }

    /**
     * 未設定のときに使う値（従来の見た目に合わせる）。
     *
     * @param legacyDark 「従来の見た目」が暗い幕（白文字）かどうか。
     *                   実機の描画では、アートの明るさも見て決めた値を渡す
     *                   （[WidgetUpdater.stockVeil]）。
     */
    fun effectiveStockGradient(context: Context, legacyDark: Boolean = true): String =
        stockGradient(context) ?: if (legacyDark) {
            STOCK_GRADIENT_BLACK
        } else {
            STOCK_GRADIENT_WHITE
        }

    /** 「カスタム」で選んだ色（ARGB）。未設定なら [DEFAULT_STOCK_GRADIENT_COLOR]。 */
    fun stockGradientColor(context: Context): Int =
        prefs(context).getInt(KEY_STOCK_GRADIENT_COLOR, DEFAULT_STOCK_GRADIENT_COLOR)

    fun setStockGradientColor(context: Context, argb: Int) {
        prefs(context).edit()
            .putInt(KEY_STOCK_GRADIENT_COLOR, argb or (0xFF shl 24))
            .apply()
    }

    /**
     * v3.2.1: 下部グラデーションの強さ（0..100%）。
     *
     * 0% は「グラデーションなし」。未設定なら [DEFAULT_STOCK_GRADIENT_STRENGTH]。
     */
    fun stockGradientStrength(context: Context): Int =
        prefs(context).getInt(KEY_STOCK_GRADIENT_STRENGTH, DEFAULT_STOCK_GRADIENT_STRENGTH)
            .coerceIn(STOCK_GRADIENT_STRENGTH_RANGE.first, STOCK_GRADIENT_STRENGTH_RANGE.last)

    fun setStockGradientStrength(context: Context, percent: Int) {
        prefs(context).edit()
            .putInt(
                KEY_STOCK_GRADIENT_STRENGTH,
                percent.coerceIn(STOCK_GRADIENT_STRENGTH_RANGE.first, STOCK_GRADIENT_STRENGTH_RANGE.last)
            )
            .apply()
    }

    /** 強さ（0..1）。幕の不透明度に掛ける係数。 */
    fun stockGradientFactor(context: Context): Float =
        stockGradientStrength(context) / 100f



    /**
     * v3.1.1: このアプリが設定を一度でも保存したか。
     *
     * 新規インストール直後（何も保存されていない）は「更新しました」を出さない、
     * という判定に使う。旧バージョンから上書きした端末は既に設定があるので、
     * `last_seen_version_code` が無くても更新として扱える。
     */
    fun hasStoredSettings(context: Context): Boolean =
        prefs(context).all.isNotEmpty()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** v2.1-beta5: プレビューが変更通知を受け取るための入り口（読み取り専用の用途）。 */
    internal fun store(context: Context) = prefs(context)
}
