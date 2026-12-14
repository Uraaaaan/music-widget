package com.musicwidget.app

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.os.Build
import android.util.Log

/**
 * v3.3-beta4: 音楽アプリの起動を 1 か所にまとめる。
 *
 * これまでは [android.content.pm.PackageManager.getLaunchIntentForPackage] だけを
 * 使っていた。この API は **Android 11 以降のパッケージ可視性** の影響を受け、
 * `<queries>` に書いていないアプリ（＝外部設定で追加した音楽アプリ）は null を
 * 返す。そのため、セッションが無いときにウィジェットをタップすると Play ストアが
 * 開いていた。
 *
 * ここでは、API レベルごとに使える一番確実な道を順に試す:
 *
 *  1. API 33+ : [android.content.pm.PackageManager.getLaunchIntentSenderForPackage]
 *     （可視性の制限を受けない。外部追加アプリでも起動できる）
 *  2. すべて    : `getLaunchIntentForPackage`（`<queries>` にある既存 9 アプリ）
 *  3. すべて    : セッションが持つ `sessionActivity`（PendingIntent）
 *  4. すべて    : Play ストアの詳細ページ（未インストールのときの最後の逃げ道）
 *
 * `QUERY_ALL_PACKAGES` は **追加しない**（全アプリの一覧を読む権限は持たない）。
 * どの道も、例外・null・未インストール・ランチャー無しで落ちないようにする。
 */
object PlayerLaunch {

    private const val TAG = "PlayerLaunch"

    /**
     * v3.3-beta4: API レベルの判定。テストで 29 / 30 / 33 / 36 を切り替えられる
     * よう、上書き口を持つ（本番は [android.os.Build.VERSION.SDK_INT]）。
     */
    @Volatile
    internal var apiLevelOverride: Int? = null

    private val apiLevel: Int
        get() = apiLevelOverride ?: Build.VERSION.SDK_INT

    /** パッケージ名として妥当か（危ない文字列を Intent に渡さない）。 */
    private fun safe(packageName: String?): String? =
        packageName?.takeIf { RemoteConfigValidator.validPackage(it) }

    /** ランチャーの Intent（可視性の範囲内だけ）。無ければ null。 */
    fun launchIntent(context: Context, packageName: String?): Intent? {
        val pkg = safe(packageName) ?: return null
        return try {
            context.packageManager.getLaunchIntentForPackage(pkg)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } catch (t: Throwable) {
            null
        }
    }

    /**
     * API 33+ の起動口。パッケージが見えない（`<queries>` に無い）アプリでも、
     * ランチャーがあれば IntentSender が返る。API 32 以下は null。
     */
    fun intentSender(context: Context, packageName: String?): IntentSender? {
        val pkg = safe(packageName) ?: return null
        // 本番: Build.VERSION を直接見る（lint の NewApi 判定のため）。
        if (Build.VERSION.SDK_INT >= 33) return launchSender(context, pkg)
        // テスト用の差し替え口（apiLevelOverride）を 33 以上にしたときだけ通る。
        // lint は独自の判定を追えないので、この1か所だけ NewApi を抑える。
        @Suppress("NewApi")
        return if (apiLevel >= 33) launchSender(context, pkg) else null
    }

    @androidx.annotation.RequiresApi(33)
    private fun launchSender(context: Context, packageName: String): IntentSender? = try {
        context.packageManager.getLaunchIntentSenderForPackage(packageName)
    } catch (t: Throwable) {
        null
    }

    /** そのパッケージに「起動できる入口」があるか（ストアへ逃げる前に確かめる）。 */
    fun isLaunchable(context: Context, packageName: String?): Boolean =
        launchIntent(context, packageName) != null || intentSender(context, packageName) != null

    /** セッションが持つ「いま再生中の画面」。無ければ null。 */
    fun sessionActivity(context: Context, packageName: String?): PendingIntent? = try {
        SessionAccess.controllerFor(context, packageName)?.sessionActivity
    } catch (t: Throwable) {
        null
    }

    /**
     * ウィジェットのタップに付ける PendingIntent。
     *
     * 1. ランチャーの Intent（既存 9 アプリは今までと同じ）
     * 2. API 33+ でパッケージが見えないとき: 透明な起動役 [PlayerOpenActivity] を
     *    経由して IntentSender で開く（ウィジェットのタップは「ユーザーの操作」なので、
     *    ここからアプリを開ける）
     * 3. セッションの `sessionActivity`
     * 4. Play ストア
     *
     * [allowStore] が false のとき（設定で OFF にしたアプリ）は 4 を返さない。
     *
     * v3.3-beta5（指示書 1-2）: 外部設定で追加したアプリは、`<queries>` に無いため
     * API 30〜32 では `getLaunchIntentForPackage` が null になる。しかし実際には
     * 端末に入っていることが多いので、そこで Play ストアを開くと「入っているのに
     * ストアが出る」誤誘導になる。外部追加アプリではストアを一切使わない
     * （起動できる手段が無ければ null を返し、何もしない）。
     */
    fun clickIntent(
        context: Context,
        packageName: String?,
        allowStore: Boolean = true
    ): PendingIntent? {
        val pkg = safe(packageName)
        if (pkg == null) return storeIntent(context, null)

        launchIntent(context, pkg)?.let { intent ->
            activityIntent(context, intent)?.let { return it }
        }
        // API 33+: 見えないパッケージでも、ランチャーがあれば開ける。
        if (intentSender(context, pkg) != null) {
            activityIntent(context, PlayerOpenActivity.intent(context, pkg))?.let { return it }
        }
        sessionActivity(context, pkg)?.let { return it }
        // 外部設定で追加したアプリ（対応一覧にあるが既存9アプリではない）はストアへ逃げない。
        // どの一覧にも無いパッケージは「未インストール」の可能性があるので、従来どおりストアへ。
        val external = NowPlaying.isSupported(context, pkg) &&
            !NowPlaying.SUPPORTED_PACKAGES.contains(pkg)
        return if (allowStore && !external) storeIntent(context, pkg) else null
    }

    /**
     * バックグラウンド（受信側）からそのアプリを開く。
     *
     * ウィジェットのボタン・タップから呼ばれる想定。Android 10+ のバックグラウンド
     * 起動制限で拒否されることがあるので、失敗しても例外は投げない。
     */
    fun open(context: Context, packageName: String?): Boolean {
        val pkg = safe(packageName) ?: return false
        launchIntent(context, pkg)?.let { intent ->
            if (startSafely(context, intent)) return true
        }
        intentSender(context, pkg)?.let { sender ->
            try {
                context.startIntentSender(sender, null, 0, 0, 0)
                return true
            } catch (t: Throwable) {
                Log.i(TAG, "startIntentSender failed: ${t.javaClass.simpleName}")
            }
        }
        sessionActivity(context, pkg)?.let { pending ->
            try {
                pending.send()
                return true
            } catch (t: Throwable) {
                Log.i(TAG, "sessionActivity failed: ${t.javaClass.simpleName}")
            }
        }
        return false
    }

    /** Play ストアの詳細ページ。ストアが無い端末ではブラウザ。 */
    fun storeIntent(context: Context, packageName: String?): PendingIntent? {
        val pkg = safe(packageName) ?: return null
        val market = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("market://details?id=$pkg"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        activityIntent(context, market)?.let { return it }
        val web = Intent(
            Intent.ACTION_VIEW,
            android.net.Uri.parse("https://play.google.com/store/apps/details?id=$pkg")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return activityIntent(context, web)
    }

    private fun activityIntent(
        context: Context,
        intent: Intent,
        requestCode: Int = WidgetUpdater.RC_OPEN
    ): PendingIntent? = try {
        PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    } catch (t: Throwable) {
        null
    }

    private fun startSafely(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent)
        true
    } catch (t: Throwable) {
        // 未インストール・ランチャー無し・バックグラウンド起動の制限。
        Log.i(TAG, "startActivity failed: ${t.javaClass.simpleName}")
        false
    }
}
