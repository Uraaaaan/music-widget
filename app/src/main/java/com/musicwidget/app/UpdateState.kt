package com.musicwidget.app

import android.content.Context
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

/**
 * v3.1.3: ウィジェットの「更新あり」ドットのための保存と定期チェック。
 *
 * 更新確認先は [UpdateChecker.REPO]（v3.2-bate14 からは公開用の
 * `Uraaaaan/music-widget`）。リリースがまだ無い・非公開・読めないときの
 * HTTP 404 を含む **200 以外の応答は、確認失敗（[UpdateCheckResult.FAILED]）**
 * になる（「新しい版が無い＝最新版」とは区別する）。失敗したときは保存済みの
 * 更新情報を**そのまま残し**、再試行の間隔（[RETRY_INTERVAL_MS]）を維持する。
 * アプリ起動時に1回だけだった [UpdateChecker] の確認を、
 * **曲の切り替わり・再生状態の変化・ウィジェットの更新のついで** にも
 * 裏のスレッドで回す（前回から6〜12時間以上経っているときだけ）。
 *
 *  - 結果は [SharedPreferences]（`update_state`）に保存する。ウィジェットの
 *    描画はプロセスが落ちても動くので、ファイルに残しておく必要がある。
 *  - 通信に失敗したときは、前に見つけた版を**そのまま残す**（ドットが
 *    勝手に消えない）。次は1時間後に再挑戦する。
 *  - 最新版に更新したあとは、保存している版が今の版と同じになるので
 *    [hasUpdate] が false を返し、ドットは自然に消える。
 */
object UpdateState {

    private const val PREFS = "update_state"
    private const val KEY_LAST_CHECK = "last_check_at"
    private const val KEY_LAST_FAILED = "last_check_failed"
    private const val KEY_VERSION = "latest_version"
    private const val KEY_TAG = "latest_tag"
    private const val KEY_URL = "latest_url"
    private const val KEY_BODY = "latest_body"
    private const val KEY_APK_URL = "latest_apk_url" // v3.3.6: APK の直リンク（任意）

    private const val TAG = "UpdateState"

    /**
     * 次に確認するまでの間隔。brief の「6〜12時間以上」の真ん中を取って8時間。
     * 1日に2〜3回、曲を変えたついでに軽く見に行く程度。
     */
    internal const val CHECK_INTERVAL_MS = 8L * 60L * 60L * 1000L

    /** 通信できなかったときの再挑戦（1時間）。圏外で何度も叩かないための間隔。 */
    internal const val RETRY_INTERVAL_MS = 60L * 60L * 1000L

    /** 同時に何本も確認スレッドを立てないためのフラグ。 */
    private val running = AtomicBoolean(false)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun lastCheckAt(context: Context): Long = prefs(context).getLong(KEY_LAST_CHECK, 0L)

    internal fun lastCheckFailed(context: Context): Boolean =
        prefs(context).getBoolean(KEY_LAST_FAILED, false)

    /**
     * v3.3.2 (F-09): 完全初期化で、更新の確認履歴（最新版・確認時刻・失敗フラグ）も消す。
     *
     * 以前は残していたため、初期化後もウィジェットの赤ドットや「更新あり」の
     * 表示が前の状態のままだった。`commit()` で結果を確かめ、失敗は呼び出し側が
     * 「消せなかった項目」として扱えるようにする。
     */
    internal fun clear(context: Context): Boolean = try {
        prefs(context).edit().clear().commit()
    } catch (t: Throwable) {
        false
    }

    /** 保存している最新版（いまの版より新しいかは見ない）。 */
    fun latest(context: Context): UpdateInfo? {
        val store = prefs(context)
        val version = store.getString(KEY_VERSION, null)?.takeIf { it.isNotBlank() } ?: return null
        val tag = store.getString(KEY_TAG, null)?.takeIf { it.isNotBlank() } ?: "v$version"
        val url = store.getString(KEY_URL, null)?.takeIf { it.isNotBlank() }
            ?: UpdateChecker.RELEASES_URL
        // v3.3.6: APK の直リンクは保存値も安全な URL（https の github.com）だけを使う。
        // 旧バージョンが保存した値（キー無し）や壊れた値は null → htmlUrl にフォールバック。
        val apk = SafeInput.safeHttpsUrl(
            store.getString(KEY_APK_URL, null),
            setOf("github.com", "www.github.com")
        )
        return UpdateInfo(
            tagName = tag,
            versionName = version,
            body = store.getString(KEY_BODY, "") ?: "",
            htmlUrl = url,
            apkUrl = apk
        )
    }

    /**
     * いまの版より新しい版が保存されているか（＝ウィジェットにドットを出すか）。
     * 保存値と [BuildConfig.VERSION_NAME] を毎回比べるので、上書き更新した
     * 直後から自動的に false になる（保存を消しに行く必要がない）。
     */
    fun hasUpdate(
        context: Context,
        current: String = BuildConfig.VERSION_NAME
    ): Boolean = pending(context, current) != null

    /**
     * 保存している版が、いまの版より新しいときだけ [UpdateInfo]。
     *
     * v3.1.4: `[min_sdk: N]` でこの端末が対象外になっている版は、新しいと
     * しても返さない（赤ドットも通知も、強制ロックもしない）。
     */
    fun pending(
        context: Context,
        current: String = BuildConfig.VERSION_NAME
    ): UpdateInfo? {
        val stored = latest(context) ?: return null
        if (!UpdateChecker.isNewer(stored.versionName, current)) return null
        if (!UpdateChecker.supportedOn(UpdateChecker.minSdk(stored.body))) return null
        return stored
    }

    /**
     * v3.1.4: 強制アップデートの対象なら、その新しい版。
     *
     * リリースノートの `[必須]`（新しい版がある限り）か `[min: X.Y.Z]`
     * （いまの版が X.Y.Z 未満）か `[from: X.Y.Z]`（いまの版が X.Y.Z 以上）が
     * 当てはまるときだけ返す。当てはまらなければ
     * null で、従来どおり「任意の更新（赤ドット＋通知）」になる。
     */
    fun forced(
        context: Context,
        current: String = BuildConfig.VERSION_NAME
    ): UpdateInfo? = pending(context, current)?.takeIf {
        UpdateChecker.forceRequired(it.body, current)
    }

    /**
     * 1回の確認結果を保存する。
     *
     *  - 成功して新しい版があった: その版・タグ・URL・リリースノートを保存。
     *  - 成功して最新版だった: 前の保存を消す（入れたあとにドットが残らない）。
     *  - 失敗: 前の保存をそのまま残す（ドットを消さない）。
     */
    internal fun save(
        context: Context,
        result: UpdateCheckResult,
        now: Long = System.currentTimeMillis()
    ) {
        val editor = prefs(context).edit()
        if (!result.failed) {
            val info = result.info
            if (info == null) {
                editor.remove(KEY_VERSION).remove(KEY_TAG).remove(KEY_URL).remove(KEY_BODY)
                    .remove(KEY_APK_URL)
            } else {
                editor.putString(KEY_VERSION, info.versionName)
                    .putString(KEY_TAG, info.tagName)
                    .putString(KEY_URL, info.htmlUrl)
                    .putString(KEY_BODY, info.body)
                val apk = info.apkUrl?.takeIf { it.isNotBlank() }
                if (apk != null) editor.putString(KEY_APK_URL, apk) else editor.remove(KEY_APK_URL)
            }
        }
        editor.putLong(KEY_LAST_CHECK, now)
            .putBoolean(KEY_LAST_FAILED, result.failed)
            .apply()
    }

    /** いますぐ確認して保存する（アプリ起動時・手動・裏の定期チェック共通）。 */
    fun checkNow(
        context: Context,
        current: String = BuildConfig.VERSION_NAME
    ): UpdateCheckResult {
        val result = try {
            // v3.3-beta1: 「ラボ > ベータ版にする」が ON なら、プレリリースも
            // 含めた一覧から探す（OFF は従来どおり安定版のみ）。
            UpdateChecker.check(current, WidgetPrefs.betaChannel(context))
        } catch (t: Throwable) {
            Log.i(TAG, "check failed: ${t.javaClass.simpleName}")
            UpdateCheckResult.FAILED
        }
        save(context, result)
        // v3.1.4: 新しい版を見つけたら、同じタグにつき1回だけ通知する。
        // （通知の許可が無い・既に出した、のどちらでも静かに何もしない）
        result.info?.let { info ->
            try {
                UpdateNotifier.notifyOnce(context, info)
            } catch (t: Throwable) {
                Log.i(TAG, "notify skipped: ${t.javaClass.simpleName}")
            }
        }
        return result
    }

    /**
     * 前回から6〜12時間（失敗のあとは1時間）経っていれば、裏のスレッドで
     * 最新版を見に行く。呼ぶ側は待たない（ウィジェットの描画は先に進む）。
     *
     * 結果が変わった（ドットが出た／消えた）ときだけ、ウィジェットをもう一度
     * 塗り直す。次に曲が変わったときを待たずに、数秒でドットが出る。
     */
    fun maybeCheckAsync(
        context: Context,
        current: String = BuildConfig.VERSION_NAME
    ) {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        val wait = if (lastCheckFailed(app)) RETRY_INTERVAL_MS else CHECK_INTERVAL_MS
        if (now - lastCheckAt(app) < wait) return
        if (!running.compareAndSet(false, true)) return
        Thread({
            val before = try {
                pending(app, current)?.let { it.tagName + ":" + UpdateChecker.forceRequired(it.body, current) }
            } catch (t: Throwable) {
                null
            }
            try {
                checkNow(app, current)
            } finally {
                running.set(false)
            }
            val after = try {
                pending(app, current)?.let { it.tagName + ":" + UpdateChecker.forceRequired(it.body, current) }
            } catch (t: Throwable) {
                before
            }
            if (before != after) {
                // 描画し直しはここ（裏のスレッド）で行う。呼び出し元を待たせない。
                try {
                    WidgetUpdater.updateAll(app)
                } catch (t: Throwable) {
                    Log.i(TAG, "repaint skipped: ${t.javaClass.simpleName}")
                }
            }
        }, "update-check-bg").apply { isDaemon = true }.start()
    }
}
