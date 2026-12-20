package com.musicwidget.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import java.io.File
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** 設定画面の行き先。メインだけが「深さ0」で、戻ると島が出る。 */
enum class Route(val depth: Int) {
    MAIN(0),
    THEME(1),
    PLAYERS(1),

    /** v3.2-bate13: 設定直下の「at Music」（集計の ON / OFF）。 */
    AT_MUSIC(1),

    /**
     * v3.1.1: 親項目「その他」。
     *
     * v3.2-bate10: 設定タブ直下にあった「準備」「使い方」「リセット」を、すべて
     * この中へ移した（本人の指定）。設定タブ直下は「対応アプリ → アプリテーマ →
     * バグ報告・お問い合わせ → その他」の4項目だけになる。
     */
    MISC(1),

    /** 「その他」の子項目。戻ると MISC へ戻る（1つ深い段なので奥から手前へ動く）。 */
    PREPARE(2),
    USAGE(2),
    RESET(2),
    PRIVACY(2),
    UPDATES(2),

    /** v3.2.1: 「その他 > ラボ」（試験的な機能。間奏の自動検知）。 */
    LAB(2),

    /** v3.2.2: 「at Music > 引き継ぎ」（別の端末へ再生履歴を移す）。 */
    AT_MUSIC_TRANSFER(2),

    // v3.3-beta7: 「その他 > ラボ > 外部設定」は廃止した（標準機能として裏で取得する）。

    /** v3.3-beta2: 「その他 > ラボ > 歌詞の指定」（曲ごとに LRCLIB のトラックを固定）。 */
    LYRICS_PIN(3),

    /** v3.3.6: 隠しメニュー「その他 > 使い方 > 開発者オプション」（パスコードで開く）。 */
    DEVELOPER(3),

    /** v4.0-beta1.0: 設定 > 言語（日本語 / English / 简体中文 / 한국어 / 端末に合わせる）。 */
    LANGUAGE(1),

    /** v4.0-beta1.0: その他 > すれ違い共有（BLE、既定 OFF）。 */
    PROXIMITY(2)
}

/**
 * v3.2-bate6: 下部バーの3タブ。
 *  - DESIGN    : ウィジェットのデザイン（プレビュー＋設定カード）
 *  - MUSIC_NOW : 今月・過去の月・年間まとめの再生集計
 *  - SETTINGS  : アプリテーマ・準備・対応アプリ・使い方・サポート・その他
 */
enum class MainTab { DESIGN, MUSIC_NOW, SETTINGS }

/**
 * v2.2-beta: 画面の状態と、これまで MainActivity が持っていた操作をまとめたもの。
 *
 * Compose は SharedPreferences を見ていないので、設定を変えたら [revision] を
 * 1つ進めて、画面が [Look] を読み直す（＝プレビューもウィジェットも更新する）。
 */
@Stable
class AppState(
    val activity: MainActivity,
    /**
     * v3.3-beta7: `activity.recreate()` の前後で、開いていた画面（タブ・ルート）を
     * 戻すための保存値。表示モード（自動 / ライト / ダーク）を切り替えると
     * 画面を作り直すため、これが無いとデザインタブへ戻ってしまっていた。
     * 新規起動（null）ではこれまでどおりデザインタブから始まる。
     */
    restored: Bundle? = null
) {

    var route by mutableStateOf(restoredRoute(restored))
        private set

    /** v3.2-bate6: 下部バーの選択中タブ（メイン画面だけ）。 */
    var tab by mutableStateOf(restoredTab(restored))
        private set

    /** v3.2-bate6: Music Now で見ている期間（今月 / 過去の月 / 年間まとめ）。 */
    var musicNowPeriod by mutableStateOf<MusicNowRepository.Period>(
        MusicNowRepository.currentPeriod()
    )
        private set

    /** v3.2-bate10: 戻る先の履歴（「その他」の子項目から親へ戻るため）。 */
    private val history = ArrayDeque<Route>().apply {
        restored?.getStringArrayList(KEY_HISTORY)?.forEach { name ->
            restoredRouteName(name)?.let { addLast(it) }
        }
    }

    /**
     * v3.3-beta7: 開いているタブとルートを、Activity の作り直しに渡す。
     *
     * 表示モードの切り替え（[setThemeMode]）と完全初期化の `recreate()` では
     * `onSaveInstanceState` が呼ばれるので、そこでこれを書き出す。
     */
    fun saveUiState(outState: Bundle) {
        outState.putString(KEY_TAB, tab.name)
        outState.putString(KEY_ROUTE, route.name)
        outState.putStringArrayList(KEY_HISTORY, ArrayList(history.map { it.name }))
    }

    var sheetOpen by mutableStateOf(false)
    /** v4.0-beta1.0: デザインタブの大分類（デザイン / カスタム）。 */
    var designMode by mutableStateOf(DESIGN_MODE_DESIGN)
        private set
    /** v4.0-beta1.0: おやすみタイマーのダイアログを開いているか。 */
    var showSleepTimer by mutableStateOf(false)
        private set
    var style by mutableStateOf(
        if (WidgetPrefs.widgetStyle(activity) == WidgetPrefs.STYLE_M3) {
            WidgetUpdater.Style.M3
        } else {
            WidgetUpdater.Style.ONE_UI
        }
    )
        private set
    var sizeIndex by mutableIntStateOf(2)
        private set
    var revision by mutableIntStateOf(0)
        private set
    var liveAlpha by mutableStateOf<Int?>(null)
    var liveAlphaPercent by mutableStateOf<Int?>(null)

    /** v2.1-beta5: 彩度スライダーを動かしている間の値（0..300）。 */
    var liveSaturationPercent by mutableStateOf<Int?>(null)

    /** v3.2: ぼかし具合スライダーを動かしている間の値（0..100）。 */
    var liveBlurPercent by mutableStateOf<Int?>(null)
    var granted by mutableStateOf(false)
        private set
    var themeVersion by mutableIntStateOf(0)
        private set

    // ------------------------------------------------------- 最新版チェック --

    /** v3.1.2 移植: 見つかった新しい版（無ければ null）。 */
    var update by mutableStateOf<UpdateInfo?>(null)
        private set

    /** v3.2: プレビュー・テスト用に「見つかった新しい版」を差し替える。 */
    internal fun setUpdateForPreview(info: UpdateInfo?) {
        update = info
    }

    /** 直近の確認が「通信できなかった」で終わったか。 */
    var updateCheckFailed by mutableStateOf(false)
        private set

    /** v3.3.1: 一度でも確認が終わったか（更新履歴の「最新を確認」表示用）。 */
    var updateChecked by mutableStateOf(false)
        private set

    /** 確認中。 */
    var updateChecking by mutableStateOf(false)
        private set

    /** v3.1.4 移植: 強制アップデートの対象（`[必須]` / `[min: ...]`）。 */
    var forcedUpdate by mutableStateOf<UpdateInfo?>(null)
        private set

    /** v3.1.3 移植: 更新ドットから開かれたときの合図。 */
    var openUpdateOnLaunch by mutableStateOf(false)
        private set

    /** v3.1.2 移植: 右上のバージョンから開くダイアログ。 */
    var showUpdateDialog by mutableStateOf(false)
        private set
    var showVersionDialog by mutableStateOf(false)
        private set

    /** バージョン（または「更新があります」）をタップしたとき。 */
    fun openVersionInfo() {
        if (update != null) showUpdateDialog = true else showVersionDialog = true
    }

    fun closeUpdateDialog() {
        showUpdateDialog = false
        showVersionDialog = false
    }

    /** バージョン確認ダイアログから、更新のお知らせへ切り替える。 */
    fun showAvailableUpdate() {
        showVersionDialog = false
        showUpdateDialog = update != null
    }

    fun consumeUpdateDialogRequest() {
        openUpdateOnLaunch = false
    }

    private var updateCheckStarted = false
    private val updateCheckHandler = Handler(Looper.getMainLooper())

    /**
     * v3.1.2 移植: 最新版を裏のスレッドで調べる。結果は [UpdateState] に保存し、
     * ウィジェットのドットと画面のチップが同じ保存値を見る。
     * β版のリポジトリは PRIVATE なので、404 は静かに「更新なし」になる。
     */
    fun checkForUpdates() {
        if (updateChecking) return
        updateChecking = true
        // v3.3-beta7: 外部設定は標準機能。バージョン確認と同時に裏で取得する
        // （前回の取得から間隔が空いているときだけ通信する）。
        fetchRemoteConfigInBackground()
        // v3.3.2: 裏のスレッドへ Activity ではなく applicationContext を渡す
        // （Activity を掴んだまま通信・保存しない）。
        val appContext = activity.applicationContext
        Thread({
            val result = try {
                UpdateState.checkNow(appContext, BuildConfig.VERSION_NAME)
            } catch (t: Throwable) {
                UpdateCheckResult.FAILED
            }
            updateCheckHandler.post {
                update = result.info ?: UpdateState.pending(activity)
                forcedUpdate = UpdateState.forced(activity)
                updateCheckFailed = result.failed
                updateChecking = false
                updateChecked = true
                // ドットの有無（＝ウィジェットの絵）が変わったかもしれない。
                // プレビューも読み直すため revision を進める。
                revision++
                scheduleWidgetUpdate()
            }
        }, "update-check").apply { isDaemon = true }.start()
    }

    /**
     * v2.1-beta3.0.3: メイン画面のスクロール位置と開いているカード。
     *
     * 画面はルートごとに作り直されるので、これを画面の中の remember に
     * 置いておくと、設定から戻るたびに先頭に戻ってアコーディオンも閉じる。
     * AppState は Activity と同じ生き物なので、ここに持たせておくと戻っても
     * 見ていた場所のままになる。
     */
    val mainScroll = androidx.compose.foundation.ScrollState(0)

    /**
     * 開いているアコーディオン。
     *
     * v3.2.1: 起動直後は **全部閉じた状態** から始める。以前の版までは
     * `setOf("design")` で、アプリを開くたびに「デザイン」カードが開いたままに
     * なっていた（本人の「起動時にデザインが開きっぱなしにならないでほしい」）。
     * タブ移動・One UI ⇔ M3 の切り替え・完全初期化でも空に戻す。
     */
    var expandedCards by mutableStateOf(emptySet<String>())

    /** メイン画面のカードを開け閉めする（"bg" / "glass" / "text" / M3 の各カード）。 */
    fun toggleCard(key: String) {
        expandedCards = if (key in expandedCards) expandedCards - key else expandedCards + key
    }

    // ------------------------------------------------------------ 画面遷移 --

    /**
     * v3.2-bate10: 画面を開く。戻ったときの戻り先を覚えておくので、
     * 「その他 → リセット」のように2段目から戻ると、まず「その他」へ戻る。
     */
    fun open(route: Route) {
        if (route == this.route) return
        history.addLast(this.route)
        this.route = route
    }

    /** v3.2-bate6: 下部バーのタブを選ぶ。設定の詳細を開いていればメインへ戻す。 */
    fun selectTab(next: MainTab) {
        if (tab == next && route == Route.MAIN) return
        // v3.2-bate15: デザイン画面のアコーディオン（デザイン / 形 / 表示 /
        // アニメーション）は、別のタブへ移ったら閉じる。AppState は Activity と
        // 同じ生き物なので、そのままだと at Music や設定から戻ったときに
        // 開きっぱなしになる。閉じておけば、戻ったときは閉じた状態から始まる。
        if (tab == MainTab.DESIGN && next != MainTab.DESIGN) {
            expandedCards = emptySet()
        }
        tab = next
        route = Route.MAIN
        history.clear()
        // Music Now を開いたら、いまの月を初期表示にする（前回の古い期間のままにしない）。
        if (next == MainTab.MUSIC_NOW) {
            musicNowPeriod = MusicNowRepository.currentPeriod()
        }
    }

    /** v3.2-bate6: Music Now の期間を切り替える。 */
    fun selectMusicNowPeriod(period: MusicNowRepository.Period) {
        musicNowPeriod = period
    }

    fun back() {
        route = if (history.isEmpty()) Route.MAIN else history.removeLast()
    }

    // -------------------------------------------------------------- 再読込 --

    /** onResume / 初回。曲と通知アクセスの状態を取り直す。 */
    fun refresh() {
        granted = SessionAccess.hasNotificationAccess(activity)
        // v3.2-bate15: エラーログの有無も取り直す（クラッシュ画面から戻ったとき）。
        crashLogPresent = CrashStore.read(activity) != null
        NowPlaying.refreshOrRebind(activity)
        // v2.1-beta3.0.4: 鳴っていないときは、最後に聴いた曲をプレビューにも出す
        // （ウィジェットとプレビューが食い違わないように）。
        NowPlaying.restoreLast(activity)
        // v3.1.3 移植: 更新ドットから開かれたら、保存してある最新版を先に出す。
        if (activity.intent?.getBooleanExtra(MainActivity.EXTRA_OPEN_UPDATE, false) == true) {
            activity.intent.removeExtra(MainActivity.EXTRA_OPEN_UPDATE)
            openUpdateOnLaunch = true
            if (update == null) update = UpdateState.pending(activity)
        }
        // v3.3.4: ウィジェットの操作ボタンから「通知アクセス未許可」の案内で開かれたら
        // 準備画面（通知アクセスの許可の案内）へ移動する。
        if (activity.intent?.getBooleanExtra(MainActivity.EXTRA_OPEN_PREPARE, false) == true) {
            activity.intent.removeExtra(MainActivity.EXTRA_OPEN_PREPARE)
            open(Route.PREPARE)
        }
        // v3.1.4 移植: 強制アップデートの対象なら、保存値の時点で先にダイアログを出す。
        forcedUpdate = UpdateState.forced(activity)
        revision++
        if (granted) scheduleWidgetUpdate()
        // v3.3.5: アプリを開くたび（起動・フォアグラウンド復帰）に外部設定を取りに行く。
        // 短時間の連続 onResume は autoCheck 側の連打防止（AUTO_CHECK_INTERVAL_MS）で抑える。
        fetchRemoteConfigInBackground()
        // v3.1.2 移植: 起動したときに一度だけ最新版を見に行く。
        if (!updateCheckStarted) {
            updateCheckStarted = true
            checkForUpdates()
            // v3.3.5: 開いている間の定期確認は従来どおり6時間おき。
            scheduleRemoteConfigChecks()
        }
    }

    /** prefs を変えたあと: 画面を読み直し、置いてあるウィジェットも塗り直す。 */
    fun push() {
        revision++
        scheduleWidgetUpdate()
    }

    /**
     * v3.1-beta8: ウィジェットの塗り直しを 90ms まとめて、裏のスレッドで行う。
     *
     * beta7 までは設定を1つ変えるたびに、6サイズ分の RemoteViews（ジャケ写の
     * ぼかし・文字の実測を含む）を UI スレッドで作っていた。スライダーを動かすと
     * 1秒間に何十回も走り、プレビューが固まる・チラつく原因になっていた。
     */
    private val widgetUpdateHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var widgetUpdatePosted = false
    private val widgetUpdateTask = Runnable {
        widgetUpdatePosted = false
        try {
            // v3.3.4 (1-2): 例外捕捉・直列化済みの updateAllAsync に統一する。
            WidgetUpdater.updateAllAsync(activity.applicationContext)
        } catch (t: Throwable) {
            // Activity が終わったあとの依頼は捨てる。
        }
    }

    private fun scheduleWidgetUpdate() {
        if (widgetUpdatePosted) return
        widgetUpdatePosted = true
        widgetUpdateHandler.removeCallbacks(widgetUpdateTask)
        widgetUpdateHandler.postDelayed(widgetUpdateTask, 90L)
    }

    /** プレビューだけ（スライダーを動かしている間）。 */
    fun touchPreview(alpha: Int, percent: Int) {
        liveAlpha = alpha
        liveAlphaPercent = percent
    }

    fun clearLiveAlpha() {
        liveAlpha = null
        liveAlphaPercent = null
    }

    /** v2.1-beta5: 彩度スライダーを動かしている間だけ、プレビューに先に見せる。 */
    fun touchSaturation(percent: Int) {
        liveSaturationPercent = percent
    }

    // ------------------------------------------------------------ デザイン --

    /** v4.0-beta1.0: 「デザイン / カスタム」の切替。 */
    fun chooseDesignMode(mode: String) {
        designMode = if (mode == DESIGN_MODE_CUSTOM) DESIGN_MODE_CUSTOM else DESIGN_MODE_DESIGN
        expandedCards = emptySet()
    }

    fun chooseStyle(next: WidgetUpdater.Style) {
        if (next == style) return
        style = next
        // v4.0-beta1.0: 選んだ系統を保存する（起動し直しても同じデザインで開く）。
        WidgetPrefs.setWidgetStyle(
            activity,
            if (next == WidgetUpdater.Style.M3) WidgetPrefs.STYLE_M3 else WidgetPrefs.STYLE_ONE_UI
        )
        // v3.2-bate15: One UI ⇔ Material 3 を切り替えたら、アコーディオンは閉じる
        // （片方で開いていた「表示」「アニメーション」が、切り替え先でも
        //  開きっぱなしにならないように）。
        expandedCards = emptySet()
        // v3.1-beta10: 下部バーのバネを「タップした瞬間」に走らせる。
        //
        // Beta9 まではこの場で NowPlaying.refreshOrRebind（MediaSession の IPC）と
        // push() を呼んでいたため、クリックのハンドラがその分だけ長く走り、
        // 次のフレーム（＝バネの開始）が1テンポ遅れていた。状態（style）を先に
        // 変えて、重い処理は **このフレームを描いた後** に回す。
        val decor = activity.window?.decorView
        val follow = Runnable {
            NowPlaying.refreshOrRebind(activity)
            push()
        }
        if (decor != null) decor.post(follow) else follow.run()
    }

    /**
     * v4.0-beta1.0: デザイン選択カードから M3 系デザインを選ぶ。
     * 系統（M3）と M3 のデザインを同時に切り替える。
     */
    fun selectM3Design(design: String) {
        val normalized = M3Design.normalize(design)
        WidgetPrefs.setM3Design(activity, normalized)
        WidgetPrefs.setWidgetStyle(activity, WidgetPrefs.STYLE_M3)
        val changed = style != WidgetUpdater.Style.M3
        style = WidgetUpdater.Style.M3
        if (changed) expandedCards = emptySet()
        push()
    }

    /**
     * v4.0-beta1.0: デザイン選択カードから One UI 系デザインを選ぶ。
     * 系統（One UI）と背景（標準 / ジャケットぼかし）を同時に切り替える。
     */
    fun selectOneUiDesign(bgMode: String) {
        WidgetPrefs.setBgMode(activity, bgMode)
        WidgetPrefs.setWidgetStyle(activity, WidgetPrefs.STYLE_ONE_UI)
        val changed = style != WidgetUpdater.Style.ONE_UI
        style = WidgetUpdater.Style.ONE_UI
        if (changed) expandedCards = emptySet()
        push()
    }

    // ---------------------------------------------------- v4.0-beta1.0 言語 --

    /** 設定 > 言語。保存して画面を作り直す（タブ・ルートは保存値から戻る）。 */
    fun setAppLanguage(value: String) {
        AppLanguage.setSetting(activity, value)
        // v4.0-beta1.0 修正: 言語を変えたら、配置済みのウィジェット（日本語以外では
        // 歌詞を出さない等）もすぐに新しい言語で描き直す。
        try {
            WidgetUpdater.updateAllAsync(activity)
        } catch (t: Throwable) {
            // 更新できなくても言語切替は続ける。
        }
        try {
            TabWidgetUpdater.updateAll(activity)
        } catch (t: Throwable) {
            // for Tab ウィジェットが無い・更新できなくても続ける。
        }
        try {
            activity.recreate()
        } catch (t: Throwable) {
            themeVersion++
        }
    }

    // --------------------------------------------- v4.0-beta1.0 おやすみタイマー --

    fun openSleepTimer() {
        showSleepTimer = true
    }

    fun closeSleepTimer() {
        showSleepTimer = false
    }

    fun setSize(index: Int) {
        sizeIndex = index.coerceIn(0, 5)
    }

    // -------------------------------------------------------------- 背景 --

    fun setBgMode(mode: String) {
        // v3大巴9: 設定を変えるたびのトーストは全廃（画面とプレビューが即座に答える）。
        WidgetPrefs.setBgMode(activity, mode)
        push()
    }

    fun setAlpha(percent: Int) {
        WidgetPrefs.setAlphaPercent(activity, percent)
        clearLiveAlpha()
        push()
    }

    /** v2.1-beta5: ジャケ写ぼかしの彩度（0..300）。 */
    fun setSaturation(percent: Int) {
        WidgetPrefs.setBgSaturationPercent(activity, percent)
        liveSaturationPercent = null
        revision++
        WidgetBackground.prewarmAlbumBlur(
            NowPlaying.albumArt,
            WidgetPrefs.saturationFactor(percent)
        )
        scheduleWidgetUpdate()
    }

    fun setShowProgress(show: Boolean) {
        WidgetPrefs.setShowProgress(activity, show)
        push()
    }

    // -------------------------------------------------------- v3.2 文字色 --

    fun setTextInk(value: String) {
        WidgetPrefs.setTextInk(activity, value)
        push()
    }

    // ------------------------------------------------------ v3.2 切り替え --

    /**
     * v3.2-bate5: 「フェード切り替え」スイッチ。
     * 段階クロスフェードは廃止した（旧保存値は FADE として読み替える）。
     */
    fun setFadeEnabled(enabled: Boolean) {
        WidgetPrefs.setFadeEnabled(activity, enabled)
        push()
    }

    // --------------------------------------------------------- v3.2 ぼかし --

    /** スライダーを動かしている間はプレビューに先に見せる。 */
    fun touchBlur(percent: Int) {
        liveBlurPercent = percent
    }

    fun setBlur(percent: Int) {
        WidgetPrefs.setBlurPercent(activity, percent)
        liveBlurPercent = null
        revision++
        WidgetBackground.prewarmAlbumBlur(
            NowPlaying.albumArt,
            WidgetPrefs.saturationFactor(WidgetPrefs.bgSaturationPercent(activity)),
            WidgetPrefs.blurSourcePx(percent),
            WidgetPrefs.blurRadius(percent)
        )
        scheduleWidgetUpdate()
    }

    // ----------------------------------------------------------- v3.2 歌詞 --

    /**
     * v3.2-bate13: at Music の集計 ON / OFF。ON に戻したときは、再生中なら
     * すぐ集計を再開できるようリスナーへ合図する（過去の記録は消さない）。
     */
    fun setAtMusicEnabled(enabled: Boolean) {
        WidgetPrefs.setAtMusicEnabled(activity, enabled)
        if (enabled) MusicNotificationListener.requestProgressSync(activity)
        push()
    }

    fun atMusicEnabled(): Boolean = WidgetPrefs.atMusicEnabled(activity)

    /** 「オン」「オフ」の短い表示（設定の一覧・子画面用）。 */
    fun atMusicStateLabel(enabled: Boolean = atMusicEnabled()): String = activity.getString(
        if (enabled) R.string.at_music_on else R.string.at_music_off
    )

    fun setShowLyrics(show: Boolean) {
        WidgetPrefs.setShowLyrics(activity, show)
        if (show) {
            LyricsRepository.maybeFetch(activity)
        }
        push()
    }

    // ------------------------------------------------------ v3.2.1 ラボ --

    /**
     * v3.3-beta1: 「ラボ > ベータ版にする」。ON にしたら、すぐ新しい版を
     * 調べ直す（プレリリースが見つかれば更新カード・通知に出る）。
     */
    fun betaChannel(): Boolean = WidgetPrefs.betaChannel(activity)

    fun setBetaChannel(enabled: Boolean) {
        WidgetPrefs.setBetaChannel(activity, enabled)
        checkForUpdates()
        push()
    }

    // ------------------------------------- v3.3-beta1 全面ジャケット・外部設定 --//

    /** 「全面ジャケット」で曲名を出すか（既定 OFF）。 */
    fun setFullCoverTitle(show: Boolean) {
        WidgetPrefs.setFullCoverTitle(activity, show)
        push()
        scheduleWidgetUpdate()
    }

    /** v3.3-beta3: 全面ジャケットの曲名の位置（left / center / right）。 */
    fun setFullCoverTitleAlign(value: String) {
        WidgetPrefs.setFullCoverTitleAlign(activity, value)
        push()
        scheduleWidgetUpdate()
    }

    /**
     * v3.3: 全面ジャケットで「枠で切り抜かない（ジャケット全体を表示）」。
     * ON / OFF を変えたら、ウィジェットの1枚絵をすぐ塗り直す。
     */
    fun setFullCoverFitAll(fitAll: Boolean) {
        WidgetPrefs.setFullCoverFitAll(activity, fitAll)
        push()
        scheduleWidgetUpdate()
    }

    /**
     * v3.3-beta6: 全面ジャケットを「少し小さくする（角を尖らせる）」。
     * ON / OFF で四隅の透明な余白が変わるので、1枚絵をすぐ塗り直す。
     */
    fun setFullCoverShrink(shrink: Boolean) {
        WidgetPrefs.setFullCoverShrink(activity, shrink)
        push()
        scheduleWidgetUpdate()
    }

    /**
     * v3.3: 外部設定で配信する未読のお知らせ（無ければ null）。
     *
     * 起動時と、外部設定を取り直して新しい設定が入った時点で読み直す。
     * 表示するかどうか（他のダイアログとの優先順位）は
     * [AnnouncementGate.shouldShow] を見る。
     */
    var announcement by mutableStateOf(AnnouncementGate.pending(activity))
        private set

    /** 外部設定が更新されたときに、お知らせを読み直す。 */
    fun refreshAnnouncement() {
        announcement = AnnouncementGate.pending(activity)
    }

    /**
     * お知らせを閉じる（同じ id は再表示しない）。
     *
     * v3.3.6: `showEveryLaunch` のお知らせは永続の既読に記録せず、この起動の間だけ
     * 覚えて抑止する（[AnnouncementGate.markDismissedInSession]）。永続保存しないので、
     * 次の起動ではまた表示される。
     */
    fun dismissAnnouncement() {
        announcement?.let {
            if (it.showEveryLaunch) {
                AnnouncementGate.markDismissedInSession(it.id)
            } else {
                WidgetPrefs.markAnnouncementSeen(activity, it.id)
            }
        }
        announcement = null
    }

    /**
     * お知らせの「詳細を見る」。
     *
     * URL は受信時と表示直前の2回、https・許可ホストを確かめる。
     * v3.3: 開くだけで、ダイアログは閉じず既読にもしない（本文中のリンクと同じ）。
     * 続けて別のリンクを開いたり、戻ってから「閉じる」で既読にできる。
     * 既読になるのは「閉じる」・戻る（[dismissAnnouncement]）を押したときだけ。
     */
    fun openAnnouncement() {
        val current = announcement ?: return
        openAnnouncementUrl(current.url)
    }

    /**
     * v3.3（レビュー指摘3）: お知らせの URL を開く（本文中のリンクと「詳細を見る」）。
     *
     * 本文に書かれた URL も、受信時・表示直前と同じ規則（https・許可ホスト・
     * userInfo なし）を通ったものだけを開く（[AnnouncementGate.safeUrl]）。
     * 開いたあともダイアログは閉じず、既読にもしない（v3.3 の修正）。
     * 利用者が続けて複数のリンクを開いたり、戻ってから「閉じる」で既読にできる。
     * 既読にして閉じるのは [dismissAnnouncement] だけ。
     *
     * @return ブラウザを開けたか（不正な URL・開けるアプリが無いときは false）。
     */
    fun openAnnouncementUrl(rawUrl: String?): Boolean {
        val url = AnnouncementGate.safeUrl(rawUrl)
        if (url != null) {
            try {
                activity.startActivity(
                    Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (t: Throwable) {
                toast(activity.getString(R.string.status_denied))
            }
        }
        return url != null
    }

    /** 外部設定の変更を画面へ知らせるための版番号。 */
    var remoteVersion by mutableIntStateOf(0)
        private set

    fun remoteColorPresets(): List<RemoteColorPreset> = RemoteConfigApplier.colorPresets(activity)

    // v3.3-beta7: 外部設定の専用画面・ON/OFF スイッチ・「今すぐ更新」は廃止した。
    // バージョン確認と同じ裏の処理で、間隔を空けて自動で取得する（[checkForUpdates]）。

    /**
     * v3.3-beta7 / v3.3.5: 外部設定の自動取得（起動時・アプリを開くたび・定期）。
     *
     * 通信は裏のスレッドで行う。新しい設定が入ったときだけ画面とウィジェットを
     * 塗り直す（失敗しても今の設定は壊れないので、何も知らせない）。
     */
    private fun fetchRemoteConfigInBackground() {
        if (remoteFetching) return
        remoteFetching = true
        try {
            // v3.3.2: 裏のスレッドへ Activity ではなく applicationContext を渡す
            // （Activity を掴んだまま通信・保存しない）。
            val appContext = activity.applicationContext
            Thread({
                val applied = try {
                    RemoteConfigManager.autoCheck(appContext)
                } catch (t: Throwable) {
                    false
                }
                updateCheckHandler.post {
                    remoteFetching = false
                    if (!applied) return@post
                    remoteVersion++
                    refreshAnnouncement()
                    push()
                    scheduleWidgetUpdate()
                }
            }, "remote-config-auto").apply { isDaemon = true }.start()
        } catch (t: Throwable) {
            // v3.3.5: スレッドの作成・起動自体が失敗しても、次の取得が
            // remoteFetching のまま止まらないように戻す。
            remoteFetching = false
        }
    }

    /** 自動取得の多重実行を防ぐ。 */
    @Volatile
    private var remoteFetching = false

    /** v3.3-beta7 / v3.3.5: 開いている間の定期取得（6時間おき）の予約。 */
    private val remoteCheckHandler = Handler(Looper.getMainLooper())
    private val remoteCheckTask = object : Runnable {
        override fun run() {
            if (activity.isDestroyed || activity.isFinishing) return
            fetchRemoteConfigInBackground()
            remoteCheckHandler.postDelayed(this, RemoteConfigManager.PERIODIC_CHECK_INTERVAL_MS)
        }
    }

    /** アプリが開いている間、一定間隔で外部設定を見に行く（6時間おき）。 */
    private fun scheduleRemoteConfigChecks() {
        remoteCheckHandler.removeCallbacks(remoteCheckTask)
        remoteCheckHandler.postDelayed(remoteCheckTask, RemoteConfigManager.PERIODIC_CHECK_INTERVAL_MS)
    }

    /**
     * v3.3.5: Activity の破棄時に、予約済みの定期タスクと未処理の UI コールバックを解除する。
     * main looper のキューが AppState → Activity を掴んだままにしないため。
     */
    fun dispose() {
        remoteCheckHandler.removeCallbacks(remoteCheckTask)
        updateCheckHandler.removeCallbacksAndMessages(null)
    }

    fun setRemoteColorPreset(id: String) {
        WidgetPrefs.setRemoteColorPreset(activity, id)
        remoteVersion++
        push()
        scheduleWidgetUpdate()
    }

    fun setRemoteWidgetPreset(id: String) {
        WidgetPrefs.setRemoteWidgetPreset(activity, id)
        remoteVersion++
        push()
        scheduleWidgetUpdate()
    }

    // ------------------------------- v3.2.1 One UI 2×2 の下部グラデ --//

    /**
     * 下部グラデーションの色（白 / 黒 / ジャケット / カスタム）。
     *
     * 未設定のときは「従来の見た目」を返す。実際に描く幕と同じ値を返すよう、
     * ウィジェット側の [WidgetUpdater.stockVeil] に揃える（ジャケ写の明るさも見る）。
     */
    fun stockGradient(): String =
        WidgetUpdater.stockVeil(activity, NowPlaying.albumArt).mode

    fun setStockGradient(value: String) {
        WidgetPrefs.setStockGradient(activity, value)
        push()
    }

    /** 「カスタム」の色（ARGB）を変える。色を選んだらカスタムに切り替える。 */
    fun setStockGradientColor(argb: Int) {
        WidgetPrefs.setStockGradientColor(activity, argb)
        WidgetPrefs.setStockGradient(activity, WidgetPrefs.STOCK_GRADIENT_CUSTOM)
        push()
    }

    fun stockGradientColor(): Int = WidgetPrefs.stockGradientColor(activity)

    /**
     * v3.2.1: 下部グラデーションの強さ（0..100%）。
     * 0% は「グラデーションなし」で、幕も下半分のぼかしも乗せない。
     */
    fun stockGradientStrength(): Int = WidgetPrefs.stockGradientStrength(activity)

    fun setStockGradientStrength(percent: Int) {
        WidgetPrefs.setStockGradientStrength(activity, percent)
        push()
    }

    /** この曲の歌詞を取り直す。 */
    fun reloadLyrics() {
        LyricsRepository.maybeFetch(activity, force = true)
        toast(activity.getString(R.string.lyrics_reloading))
        push()
    }

    /**
     * v3.2-bate2: 歌詞のタイミング微調整（0.1 秒単位、-20..+20）。
     * ＋ で歌詞が遅く、− で早く出る。0 に戻すと元どおり。
     */
    fun setLyricOffset(tenths: Int) {
        WidgetPrefs.setLyricOffsetTenths(activity, tenths)
        push()
    }

    fun setGlassTexture(value: String) {
        WidgetPrefs.setOneUiTexture(activity, value)
        push()
    }

    fun setOneUiTone(value: String) {
        WidgetPrefs.setOneUiTone(activity, value)
        push()
    }

    fun setRim(enabled: Boolean) {
        WidgetPrefs.setGlassRim(activity, enabled)
        push()
    }

    fun setLines(lines: Int) {
        WidgetPrefs.setTitleLines(activity, lines)
        push()
    }

    fun setShowArtist(show: Boolean) {
        WidgetPrefs.setShowArtist(activity, show)
        push()
    }

    // ----------------------------------------------------------- Material 3 --

    fun setM3Color(value: String) {
        WidgetPrefs.setM3Color(activity, value)
        push()
    }

    fun setM3Container(value: String) {
        WidgetPrefs.setM3Container(activity, value)
        push()
    }

    fun setM3Art(value: String) {
        WidgetPrefs.setM3ArtShape(activity, value)
        push()
    }

    /** v3.1-beta1: M3 のスタイル。2×2 専用のスタイルは、他のサイズでは標準に落ちる。 */
    fun setM3Design(value: String) {
        WidgetPrefs.setM3Design(activity, value)
        push()
    }

    /** v3.1-beta1: M3 の背景色ソース。 */
    fun setM3BgSource(value: String) {
        WidgetPrefs.setM3BgSource(activity, value)
        push()
    }

    /** v3.1-beta1: 手動カラー（RGB スライダー）。 */
    fun setM3ManualColor(r: Int, g: Int, b: Int) {
        val color = (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or
            (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
        WidgetPrefs.setM3ManualColor(activity, color)
        if (WidgetPrefs.m3BgSource(activity) != M3Background.MANUAL) {
            WidgetPrefs.setM3BgSource(activity, M3Background.MANUAL)
        }
        push()
    }

    fun setM3Button(value: String) {
        WidgetPrefs.setM3ButtonShape(activity, value)
        push()
    }

    // ---------------------------------------------------------- アプリテーマ --

    fun setThemeMode(value: String) {
        AppTheme.setMode(activity, value)
        // 表示モードは Activity の作り直しで全画面に効く。
        activity.recreate()
    }

    fun setThemeColor(value: String) {
        AppTheme.setColor(activity, value)
        // v2.1-beta3.0.1: ダイナミック（壁紙連動）は Compose の
        // dynamicLightColorScheme / dynamicDarkColorScheme が読むので、
        // Material の DynamicColors（AppCompatActivity 前提）は使わない。
        themeVersion++
    }

    fun setCustomRgb(r: Int, g: Int, b: Int) {
        AppTheme.setCustomRgb(activity, r, g, b)
        if (AppTheme.color(activity) != AppTheme.COLOR_CUSTOM) {
            AppTheme.setColor(activity, AppTheme.COLOR_CUSTOM)
        }
        themeVersion++
    }

    /** v3.3-beta2: テーマカラーを濃くする（アプリ全体の配色を濃いめに）。 */
    fun setDeepTheme(enabled: Boolean) {
        AppTheme.setDeep(activity, enabled)
        themeVersion++
    }

    // ------------------------------------------------------------ 対応アプリ --

    /** 最後の1つはオフにできない（ウィジェットが何も読めなくなる）。 */
    fun togglePlayer(packageName: String, enabled: Boolean): Boolean {
        if (!enabled && WidgetPrefs.enabledPlayers(activity).size <= 1) {
            toast(activity.getString(R.string.players_empty))
            return false
        }
        WidgetPrefs.setPlayerEnabled(activity, packageName, enabled)
        NowPlaying.refresh(activity)
        if (SessionAccess.activeController(activity) == null) NowPlaying.clear()
        // v3.3.4 (1-6.4): startService ではなく requestRebind でシステムに再接続を頼む。
        MusicNotificationListener.requestRebind(activity)
        push()
        return true
    }

    // -------------------------------------------------------------- 操作 --

    fun toast(message: String) {
        Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
    }

    fun openInquiry() {
        SupportForm.open(activity)
    }

    fun openNotificationAccess() {
        val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            activity.startActivity(intent)
        } catch (e: Exception) {
            toast(activity.getString(R.string.status_denied))
        }
    }

    /** いま選んでいるデザインのウィジェットを、ホームに追加するよう頼む。 */
    fun pinCurrentWidget() {
        val provider = if (style == WidgetUpdater.Style.M3) {
            MaterialMusicWidgetProvider::class.java
        } else {
            MusicWidgetProvider::class.java
        }
        val manager = activity.getSystemService(android.appwidget.AppWidgetManager::class.java)
        val component = ComponentName(activity, provider)
        if (manager != null && manager.isRequestPinAppWidgetSupported) {
            manager.requestPinAppWidget(component, null, null)
        } else {
            toast(activity.getString(R.string.section_prepare))
        }
    }

    /**
     * v3.2-bate9: 「設定 > リセット > Music Now をリセット」。
     * 集計データ（再生時間・回数・よく聴いた曲とアーティスト）だけを消し、
     * 見た目の設定やウィジェットの配置はそのまま残す。
     */
    fun resetMusicNow() {
        // v3.3（指示書 4-4）: 削除は同期 commit() で行い、結果を確かめる。
        // 消せなかったときは「消しました」と言わない（履歴は端末に残っている）。
        val cleared = MusicNowRepository.clear(activity)
        musicNowPeriod = MusicNowRepository.currentPeriod()
        revision++
        if (!cleared) toast(activity.getString(R.string.reset_music_now_failed))
    }

    /**
     * v3.2-bate15: 端末にクラッシュの診断情報（last-crash.txt）があるか。
     *
     * 「設定 > その他 > リセット > エラーログを削除」は、無いときは押せない
     * ようにして「削除するエラーログはありません」と伝える。
     */
    var crashLogPresent by mutableStateOf(CrashStore.read(activity) != null)
        private set

    /**
     * v3.2-bate15: 「設定 > その他 > リセット > エラーログを削除」。
     *
     * v3.2-bate14 ではエラー画面（[CrashActivity]）のボタンから消していたが、
     * エラー画面は「起きたことを伝える・コピーする」に戻し、削除は設定側へ
     * 集めた（他のリセット項目と同じ確認ダイアログ・同じ見た目で扱う）。
     * アプリの設定・集計・ウィジェット・クリップボードには触らない。
     * 実際の削除は [CrashStore.delete]（last-crash.txt と seen・空の crash/）。
     */
    fun deleteCrashDiagnostics() {
        val deleted = CrashStore.delete(activity)
        crashLogPresent = CrashStore.read(activity) != null
        toast(
            activity.getString(
                if (deleted) R.string.reset_crash_done else R.string.reset_crash_failed
            )
        )
    }

    /**
     * v3.2-bate9: 「設定 > リセット > 完全初期化」。
     *
     * v3.2-bate14: 消す対象を全部そろえた。ウィジェットの設定（[WidgetPrefs]）・
     * アプリテーマ（[AppTheme]）・at Music の再生履歴（[MusicNowRepository]）・
     * 歌詞（メモリと旧ディスクキャッシュ・[LyricsRepository]）・最後に再生した曲
     * （[LastTrack]）・共有画像のキャッシュ（[ShareCard]）・クラッシュの診断情報
     * （[CrashStore]）を初期状態へ戻し、Activity を作り直して画面とウィジェットを
     * 組み直す。
     *
     * OS 側が持っている通知へのアクセス権限と、ホーム画面のウィジェットの配置は
     * 消さない（アプリからは消せない）。
     *
     * at Music の初期値は OFF（新規インストールと同じ）になる。
     */
    fun fullReset() {
        // 先に世代を更新して callback / tick を無効化し、LastTrack を同じロック内で削除。
        // その後に他の保存領域を消すことで、古い at Music callback の書き戻しも防ぐ。
        val trackClear = NowPlaying.resetAndClearLastTrack(activity)
        WidgetPrefs.reset(activity)
        // v3.3-beta1: 外部設定の保存ファイルと状態も消す（初期状態 OFF）。
        // v3.3（指示書 4-1）: 消せなかったファイルがあるかを戻り値で見る。
        val remoteCleared = RemoteConfigManager.clear(activity)
        AppTheme.reset(activity)
        // v3.3（指示書 4-4）: 再生履歴も同期 commit() の結果を見る。
        val musicNowCleared = MusicNowRepository.clear(activity)
        // v4.0-beta1.0: おやすみタイマー・すれ違い共有・言語も初期値へ戻す。
        SleepTimer.cancel(activity)
        ProximityShare.clearAll(activity)
        AppLanguage.setSetting(activity, AppLanguage.SYSTEM)
        // v3.3.2: 「集計から除外した曲」のリストも初期化する。
        // v3.3.3: 削除できたかを戻り値で確かめ、失敗なら記録して再試行できるようにする。
        val exclusionsCleared = MusicNowExclusions.clear(activity)
        LyricsRepository.clearCache(activity)
        // v3.2-bate14: 共有画像のキャッシュと、クラッシュの診断情報も消す。
        // v3.3（指示書 4-2 / 4-3）: こちらも戻り値を確かめ、失敗なら成功扱いに
        // しない（消せなかった項目として記録し、再試行できるようにする）。
        val shareCleared = ShareCard.clear(activity)
        val crashCleared = CrashStore.delete(activity)
        // v3.3.2 (F-09): 更新の確認履歴と「通知済み」の記録も初期化する。
        // （以前は残っていたため、初期化後も赤ドット・同じ版の通知の抑止が続いた）
        val updateStateCleared = UpdateState.clear(activity)
        val updateNoticeCleared = UpdateNotifier.clear(activity)
        crashLogPresent = CrashStore.read(activity) != null
        // v3.3（指示書 4-5）: 失敗した項目だけを記録する（成功した項目は出さない）。
        val failures = buildList {
            addAll(trackClear.failed)
            if (!remoteCleared) add(ResetCleanup.REMOTE_CONFIG)
            if (!musicNowCleared) add(ResetCleanup.MUSIC_NOW)
            if (!exclusionsCleared) add(ResetCleanup.MUSIC_NOW_EXCLUDED)
            if (!shareCleared) add(ResetCleanup.SHARE_CARD)
            if (!crashCleared) add(ResetCleanup.CRASH)
            // 更新の確認履歴・通知の記録は SharedPreferences なので、失敗しても
            // 次回の初期化で消える。記録（ResetCleanup）には項目を増やさず、
            // ここでは削除できたかだけを見る（画面の「消せなかった項目」は
            // 再試行できるものだけに保つ）。
            if (!updateStateCleared || !updateNoticeCleared) {
                android.util.Log.i("AppState", "update state/notice could not be cleared")
            }
        }
        resetFailureItems = ResetCleanup.ITEMS.filter { failures.contains(it) }
        ResetCleanup.record(activity, failures)
        // v3.3: 配信済みのお知らせの既読記録も初期化する（表示中のものも閉じる）。
        announcement = null
        musicNowPeriod = MusicNowRepository.currentPeriod()
        style = WidgetUpdater.Style.ONE_UI
        designMode = DESIGN_MODE_DESIGN
        // v3.2.1: デザイン画面のアコーディオンは、起動直後と同じ「全部閉じた」状態へ。
        expandedCards = emptySet()
        route = Route.MAIN
        history.clear()
        sheetOpen = false
        revision++
        themeVersion++
        scheduleWidgetUpdate()
        // 世代が更新されたので、既存 callback を破棄して現在の MediaSession を再購読する。
        MusicNotificationListener.requestRebind(activity)
        // テーマ（ライト/ダーク・配色）も初期値に戻るので、画面ごと作り直す。
        try {
            activity.recreate()
        } catch (t: Throwable) {
            // 作り直せない場面（テストなど）でも、状態はもう初期化済み。
        }
    }

    /**
     * v3.3-beta6（指示書 1-3）: 完全初期化で消せなかった項目。
     *
     * 空でなければ、画面に「一部だけ残っている」ことを出し、[retryResetCleanup]
     * で再試行できるようにする。Activity を作り直しても消えないよう、記録は
     * [ResetCleanup] に残し、ここはその写し。
     */
    var resetFailureItems by mutableStateOf(ResetCleanup.pending(activity))
        private set

    /**
     * v3.3-beta6: 完全初期化で消せなかったものを、もう一度消す。
     *
     * v3.3（指示書 4-5）: 記録に残っている項目 **だけ** を再処理する。
     * （前回成功した項目はもう一度消さない。）消せた項目は記録から外れ、
     * まだ残る項目だけを画面に出す。全部消せたら記録も消す。
     */
    fun retryResetCleanup() {
        val pending = ResetCleanup.pending(activity).toSet()
        val failed = mutableListOf<String>()
        // 最後に再生した曲（曲名などの設定・ジャケット画像・一時ファイル）。
        // ここだけは3項目をまとめて消す（[LastTrack.clear] が項目ごとの結果を返す）。
        // 世代管理の MediaSession 無効化は fullReset で済んでいるので、
        // ここではファイルと設定の削除だけを行う（callback を再登録しない）。
        if (pending.any { LastTrack.ClearResult.ITEMS.contains(it) }) {
            failed += LastTrack.clear(activity).failed
        }
        if (ResetCleanup.REMOTE_CONFIG in pending && !RemoteConfigManager.clear(activity)) {
            failed += ResetCleanup.REMOTE_CONFIG
        }
        if (ResetCleanup.MUSIC_NOW in pending && !MusicNowRepository.clear(activity)) {
            failed += ResetCleanup.MUSIC_NOW
        }
        if (ResetCleanup.MUSIC_NOW_EXCLUDED in pending && !MusicNowExclusions.clear(activity)) {
            failed += ResetCleanup.MUSIC_NOW_EXCLUDED
        }
        if (ResetCleanup.SHARE_CARD in pending && !ShareCard.clear(activity)) {
            failed += ResetCleanup.SHARE_CARD
        }
        if (ResetCleanup.CRASH in pending && !CrashStore.delete(activity)) {
            failed += ResetCleanup.CRASH
        }
        val remaining = ResetCleanup.ITEMS.filter { failed.contains(it) }
        resetFailureItems = remaining
        crashLogPresent = CrashStore.read(activity) != null
        ResetCleanup.record(activity, remaining)
        toast(
            activity.getString(
                if (remaining.isEmpty()) R.string.reset_full_retry_done
                else R.string.reset_full_retry_failed
            )
        )
        revision++
        scheduleWidgetUpdate()
    }

    /** 失敗の案内を閉じる（記録は残すので、アプリを開き直すとまた出る）。 */
    fun dismissResetFailure() {
        resetFailureDismissed = true
    }

    /** v3.3-beta6: 失敗の案内を閉じたか（この画面を開いている間だけ）。 */
    var resetFailureDismissed by mutableStateOf(false)
        private set

    // ------------------------------------------- v3.2.2 at Music の引き継ぎ --//

    /**
     * 受信したバックアップの画面状態。
     *
     * パスワードはこの中に持たない（入力欄のローカル変数のみ。保存もしない）。
     */
    sealed class BackupDialog {
        /** 一時ファイルを読み終え、パスワードの入力を待っている。 */
        data class Password(val file: File, val error: String? = null) : BackupDialog()

        /** 復号・検証が終わり、置き換えの確認を待っている。 */
        data class Confirm(val file: File, val payload: AtMusicBackup.Payload) : BackupDialog()

        /** 読み込み・復号・保存の最中。 */
        data class Working(val message: String) : BackupDialog()

        /** 結果の案内（成功・失敗）。 */
        data class Message(val text: String) : BackupDialog()
    }

    var backupDialog by mutableStateOf<BackupDialog?>(null)
        private set

    /**
     * v3.3.2 (F-08): 引き継ぎダイアログの世代。
     *
     * 「読み込み中」「復号中」に閉じても、裏のスレッドが終わったあとに
     * `backupDialog = ...` を無条件で書いていたため、閉じたダイアログが
     * 数百ミリ秒後に再び出ていた（幽霊ダイアログ）。閉じた時点で世代を進め、
     * 古い世代の結果は捨てる（作った一時ファイルも消す）。
     */
    private var backupDialogGeneration = 0L

    /** 引き継ぎ画面の「別の端末へ共有」を実行中か（二重押しを防ぐ）。 */
    var transferSharing by mutableStateOf(false)
        private set

    private var lastBackupToken: String? = null
    private var lastBackupAt = 0L

    /**
     * v3.2.2: 起動時（[MainActivity.onCreate]）と、アプリが開いたまま受信したとき
     * （[MainActivity.onNewIntent]）の両方から呼ぶ。
     *
     * MIME だけでは判断せず、拡張子か MIME が合うものだけを、20MiB 上限で
     * cacheDir へコピーする。同じ Intent を二重に処理しない（トークン＋5秒）。
     * コピーは IO スレッド。終わったらパスワード入力のダイアログを出す。
     */
    fun acceptBackupIntent(intent: Intent) {
        if (!AtMusicTransfer.looksLikeBackupIntent(intent)) return
        val uri = AtMusicTransfer.uriFromIntent(intent) ?: return
        val now = System.currentTimeMillis()
        val token = "${intent.action}|$uri"
        if (token == lastBackupToken && now - lastBackupAt < 5_000L) return
        lastBackupToken = token
        lastBackupAt = now
        // この Intent を「処理済み」にする（Activity の作り直しで再処理しない）。
        try {
            intent.data = null
            intent.removeExtra(Intent.EXTRA_STREAM)
            intent.clipData = null
        } catch (t: Throwable) {
            // 消せなくても、上のトークンで二重処理は防げる。
        }
        val app = activity.applicationContext
        backupDialog = BackupDialog.Working(
            activity.getString(R.string.at_music_transfer_reading)
        )
        val generation = ++backupDialogGeneration
        Thread({
            try {
                val file = AtMusicTransfer.copyIncoming(app, uri)
                onUi {
                    // 閉じられていたら出さない（一時ファイルも残さない）。
                    if (backupDialogGeneration != generation) {
                        AtMusicTransfer.discard(file)
                    } else {
                        backupDialog = BackupDialog.Password(file)
                    }
                }
            } catch (t: Throwable) {
                onUi {
                    if (backupDialogGeneration == generation) {
                        backupDialog = BackupDialog.Message(
                            activity.getString(R.string.at_music_transfer_invalid)
                        )
                    }
                }
            }
        }, "at-music-receive").apply { isDaemon = true }.start()
    }

    /**
     * 受信したバックアップのパスワードで復号し、JSON 全体を検証する。
     * パスワード違い・破損は、現在の履歴を一切変えずにエラーを出す。
     */
    fun submitBackupPassword(password: String) {
        val current = backupDialog as? BackupDialog.Password ?: return
        if (!AtMusicBackup.isValidPassword(password)) {
            backupDialog = current.copy(
                error = activity.getString(R.string.at_music_transfer_password_length)
            )
            return
        }
        backupDialog = BackupDialog.Working(
            activity.getString(R.string.at_music_transfer_reading)
        )
        val generation = ++backupDialogGeneration
        Thread({
            try {
                val payload = AtMusicTransfer.decryptAndParse(current.file, password)
                onUi {
                    if (backupDialogGeneration == generation) {
                        backupDialog = BackupDialog.Confirm(current.file, payload)
                    } else {
                        AtMusicTransfer.discard(current.file)
                    }
                }
            } catch (t: Throwable) {
                // パスワード・平文はログにも状態にも残さない。
                onUi {
                    if (backupDialogGeneration == generation) {
                        backupDialog = BackupDialog.Password(
                            current.file,
                            activity.getString(R.string.at_music_transfer_receive_error)
                        )
                    } else {
                        // v3.3.3: 復号の失敗より前にダイアログが閉じられていたら、
                        // 受信した一時ファイルを残さない。
                        AtMusicTransfer.discard(current.file)
                    }
                }
            }
        }, "at-music-decrypt").apply { isDaemon = true }.start()
    }

    /**
     * 確認ダイアログで「置き換える」を押したとき。検証済みの履歴で置き換える。
     * 保存に失敗したら、既存の履歴はそのまま（成功扱いにしない）。
     */
    fun confirmBackupImport() {
        val current = backupDialog as? BackupDialog.Confirm ?: return
        backupDialog = BackupDialog.Working(
            activity.getString(R.string.at_music_transfer_reading)
        )
        val app = activity.applicationContext
        val generation = ++backupDialogGeneration
        Thread({
            val ok = try {
                MusicNowRepository.importForTransfer(
                    app,
                    current.payload.monthsJson,
                    current.payload.lastActiveMonth
                )
            } catch (t: Throwable) {
                false
            }
            AtMusicTransfer.discard(current.file)
            onUi {
                // 置き換え自体は終わっているので、画面の結果表示だけを世代で守る。
                if (backupDialogGeneration != generation) return@onUi
                if (ok) {
                    musicNowPeriod = MusicNowRepository.currentPeriod()
                    revision++
                    backupDialog = BackupDialog.Message(
                        activity.getString(R.string.at_music_transfer_done)
                    )
                } else {
                    backupDialog = BackupDialog.Message(
                        activity.getString(R.string.at_music_transfer_import_failed)
                    )
                }
            }
        }, "at-music-import").apply { isDaemon = true }.start()
    }

    /** ダイアログを閉じる（受信中の一時ファイルは消す。現在の履歴には触らない）。 */
    fun dismissBackupDialog() {
        // v3.3.2 (F-08): 閉じたことを世代で記録し、進行中の読み込み・復号の
        // 結果が後からダイアログを開き直さないようにする。
        backupDialogGeneration++
        when (val current = backupDialog) {
            is BackupDialog.Password -> AtMusicTransfer.discard(current.file)
            is BackupDialog.Confirm -> AtMusicTransfer.discard(current.file)
            else -> Unit
        }
        backupDialog = null
    }

    // ------------------------------------------- v3.3.2 at Music の除外 --//

    /** 集計から除外した曲（設定 > at Music の一覧に出す）。 */
    fun musicNowExcluded(): List<MusicNowExclusions.Entry> = MusicNowExclusions.entries(activity)

    /** トップ曲から「集計から除外」を選んだとき。保存データは消さず、表示と合計から外す。 */
    fun excludeMusicNowTrack(title: String, artist: String) {
        if (MusicNowExclusions.exclude(activity, title, artist)) {
            revision++
            toast(activity.getString(R.string.music_now_exclude_done, title))
        }
    }

    /** 除外を1曲だけ戻す。 */
    fun restoreMusicNowTrack(key: String) {
        if (MusicNowExclusions.restore(activity, key)) {
            revision++
            toast(activity.getString(R.string.at_music_excluded_restored))
        }
    }

    /** 除外をすべて戻す。 */
    fun restoreAllMusicNowTracks() {
        if (MusicNowExclusions.restoreAll(activity)) {
            revision++
            toast(activity.getString(R.string.at_music_excluded_restored))
        }
    }

    /**
     * v3.2.2: 設定 > at Music > 引き継ぎ の「別の端末へ共有」。
     *
     * 600,000 回の KDF を IO スレッドで行い、できた暗号化ファイルを
     * Android 標準の共有画面（ACTION_SEND + createChooser）に渡す。
     * 失敗したら共有画面を開かない（平文は渡さない）。
     */
    fun shareAtMusicHistory(password: String) {
        if (transferSharing) return
        if (!AtMusicBackup.isValidPassword(password)) return
        transferSharing = true
        val app = activity.applicationContext
        Thread({
            val prepared = try {
                val file = AtMusicTransfer.createEncryptedBackup(app, password)
                file to AtMusicTransfer.shareIntent(app, file)
            } catch (t: Throwable) {
                null
            }
            onUi {
                transferSharing = false
                if (prepared == null) {
                    toast(activity.getString(R.string.at_music_transfer_share_failed))
                } else {
                    val (file, chooser) = prepared
                    try {
                        activity.startActivity(chooser)
                    } catch (t: Throwable) {
                        toast(activity.getString(R.string.at_music_transfer_share_failed))
                    } finally {
                        // v3.3.1: 共有シートを開いたら使用中の記録を外す（期限付きの
                        // 保護は残るが、24時間を過ぎた古いファイルは掃除できる）。
                        AtMusicTransfer.release(file)
                    }
                }
            }
        }, "at-music-share").apply { isDaemon = true }.start()
    }

    private fun onUi(block: () -> Unit) {
        updateCheckHandler.post(block)
    }

    /**
     * v3.2-bate9: Music Now タブの共有ボタン。
     *
     * 選んでいる期間の共有カード（PNG）を裏のスレッドで描き、共有シートを開く。
     * 共有シートで相手を選ぶのは本人（アプリから勝手に送らない）。
     */
    fun shareMusicNow() {
        val app = activity.applicationContext
        val period = musicNowPeriod
        Thread({
            val started = try {
                val snapshot = MusicNowRepository.snapshot(app, period)
                val days = MusicNowRepository.recentDays(app)
                val bitmap = ShareCard.render(app, snapshot, period, days)
                val file = ShareCard.save(app, bitmap, period)
                val intent = ShareCard.shareIntent(app, file)
                activity.runOnUiThread {
                    try {
                        activity.startActivity(intent)
                    } catch (t: Throwable) {
                        toast(activity.getString(R.string.share_card_failed))
                    }
                }
                true
            } catch (t: Throwable) {
                false
            }
            if (!started) {
                activity.runOnUiThread {
                    toast(activity.getString(R.string.share_card_failed))
                }
            }
        }, "share-card").apply { isDaemon = true }.start()
    }

    // -------------------------------------------------------------- labels --

    fun glassTextureLabel(value: String): String = activity.getString(
        when (value) {
            GlassStyle.TEXTURE_FLAT -> R.string.glass_texture_flat
            else -> R.string.glass_texture_glass
        }
    )

    fun glassToneLabel(value: String): String = activity.getString(
        when (value) {
            GlassStyle.TONE_BLACK -> R.string.tone_black
            GlassStyle.TONE_WHITE -> R.string.tone_white
            else -> R.string.glass_auto
        }
    )

    /** 例: 「ガラス ・ 白（自動）」— カードの1行目に出す。 */
    fun glassSummary(): String {
        val texture = WidgetPrefs.oneUiTexture(activity)
        val tone = WidgetPrefs.oneUiTone(activity)
        val parts = mutableListOf(glassTextureLabel(texture))
        parts += if (tone == GlassStyle.TONE_AUTO) {
            activity.getString(
                R.string.glass_auto_now_short,
                glassToneLabel(GlassStyle.resolveTone(activity))
            )
        } else {
            glassToneLabel(tone)
        }
        return parts.joinToString(" ・ ")
    }

    /**
     * v3.3-beta1: 枠・ジャケット・ボタンの形は、35 種類のカタログ
     * （[WidgetShapes]）の名前をそのまま使う。
     */
    fun m3ContainerLabel(value: String): String = activity.getString(
        WidgetShapes.labelRes(M3Style.containerShape(value))
    )

    /** v3.1-beta1: スタイル名。 */
    fun m3DesignLabel(value: String): String = activity.getString(
        when (value) {
            M3Design.BLUR1 -> R.string.design_blur1
            M3Design.TWOTONE -> R.string.design_twotone
            M3Design.CIRCLE -> R.string.design_circle
            M3Design.CIRCLE_ART -> R.string.design_circle_art
            M3Design.VINYL -> R.string.design_vinyl
            M3Design.FULL_COVER -> R.string.design_full_cover
            else -> R.string.design_classic
        }
    )

    companion object {
        /** v3.3-beta7: 画面の保存キー（[saveUiState] と MainActivity の保存で共有）。 */
        private const val KEY_TAB = "com.musicwidget.app.ui.TAB"
        private const val KEY_ROUTE = "com.musicwidget.app.ui.ROUTE"
        private const val KEY_HISTORY = "com.musicwidget.app.ui.HISTORY"

        /** 保存値の名前からルートを戻す（未知の名前は無視）。 */
        private fun restoredRouteName(name: String?): Route? =
            Route.values().firstOrNull { it.name == name }

        private fun restoredRoute(restored: Bundle?): Route =
            restoredRouteName(restored?.getString(KEY_ROUTE)) ?: Route.MAIN

        private fun restoredTab(restored: Bundle?): MainTab {
            val name = restored?.getString(KEY_TAB) ?: return MainTab.DESIGN
            return MainTab.values().firstOrNull { it.name == name } ?: MainTab.DESIGN
        }
    }
}

/**
 * いまの設定の読み取り専用スナップショット。[AppState.revision] が変わったときだけ
 * 読み直す（SharedPreferences は Compose の状態ではないため）。
 */
class Look private constructor(
    val bgMode: String,
    val alpha: Int,
    val glassTexture: String,
    val glassTone: String,
    val rim: Boolean,
    /** v3.2-bate6: One UI のシェイプ。 */
    val shape: String,
    val lines: Int,
    val artist: Boolean,
    val m3Color: String,
    val m3Container: String,
    val m3Art: String,
    val m3Button: String,
    val themeMode: String,
    val themeColor: String,
    val rgb: List<Int>,
    val players: List<String>,
    /** v2.1-beta5: ジャケ写ぼかしの彩度（0..300）。 */
    val saturation: Int,
    /** v2.1-beta5: 曲の進み具合の極細バー。 */
    val progress: Boolean,
    /** v3.1-beta1: M3 のスタイル。 */
    val design: String,
    /** v3.1-beta1: M3 の背景色ソース。 */
    val m3Bg: String,
    /** v3.1-beta1: 手動カラー（ARGB）。 */
    val m3Manual: Int,
    /** v3.2: 文字色（自動 / 白 / 黒）。 */
    val textInk: String,
    /** v3.2: 切り替えアニメーション（フェード ON/OFF）。 */
    val transition: String,
    /** v3.2: ぼかし具合（0..100）。 */
    val blur: Int,
    /** v3.2: 歌詞の表示。 */
    val lyrics: Boolean,
    /** v3.2-bate5: 歌詞の取得元は「自動」（v3.2-bate13 以降は LRCLIB のみ）。 */
    /** v3.2-bate2: 歌詞のタイミング微調整（0.1 秒単位、-20..+20）。 */
    val lyricOffset: Int,
    /** v3.3-beta1: 全面ジャケットで曲名を出すか。 */
    val fullCoverTitle: Boolean,
    /** v3.3-beta3: 全面ジャケットの曲名の位置（left / center / right）。 */
    val fullCoverTitleAlign: String,
    /** v3.3: 全面ジャケットを枠で切り抜かない（ジャケット全体を表示）。 */
    val fullCoverFitAll: Boolean,
    /** v3.3-beta6: 全面ジャケットを少し小さくする（角を尖らせる）。 */
    val fullCoverShrink: Boolean,
    /** v3.3-beta1: 外部設定のカラープリセット（空 = 標準）。 */
    val remoteColorPreset: String
) {
    val bgAlbum: Boolean get() = bgMode == WidgetPrefs.BG_ALBUM

    companion object {
        fun read(context: Context): Look = Look(
            bgMode = WidgetPrefs.bgMode(context),
            alpha = WidgetPrefs.alphaPercent(context),
            glassTexture = WidgetPrefs.oneUiTexture(context),
            glassTone = WidgetPrefs.oneUiTone(context),
            rim = WidgetPrefs.glassRim(context),
            shape = WidgetPrefs.oneUiShape(context),
            lines = WidgetPrefs.titleLines(context),
            artist = WidgetPrefs.showArtist(context),
            m3Color = WidgetPrefs.m3Color(context),
            m3Container = WidgetPrefs.m3Container(context),
            m3Art = WidgetPrefs.m3ArtShape(context),
            m3Button = WidgetPrefs.m3ButtonShape(context),
            themeMode = AppTheme.mode(context),
            themeColor = AppTheme.color(context),
            rgb = AppTheme.customRgb(context).toList(),
            players = WidgetPrefs.enabledPlayers(context),
            saturation = WidgetPrefs.bgSaturationPercent(context),
            progress = WidgetPrefs.showProgress(context),
            design = WidgetPrefs.m3Design(context),
            m3Bg = WidgetPrefs.m3BgSource(context),
            m3Manual = WidgetPrefs.m3ManualColor(context),
            textInk = WidgetPrefs.textInk(context),
            transition = WidgetPrefs.transition(context),
            blur = WidgetPrefs.blurPercent(context),
            lyrics = WidgetPrefs.showLyrics(context),
            lyricOffset = WidgetPrefs.lyricOffsetTenths(context),
            fullCoverTitle = WidgetPrefs.fullCoverTitle(context),
            fullCoverTitleAlign = WidgetPrefs.fullCoverTitleAlign(context),
            fullCoverFitAll = WidgetPrefs.fullCoverFitAll(context),
            fullCoverShrink = WidgetPrefs.fullCoverShrink(context),
            remoteColorPreset = WidgetPrefs.remoteColorPreset(context)
        )
    }
}
