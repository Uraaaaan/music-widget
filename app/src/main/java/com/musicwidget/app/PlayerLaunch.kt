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
     *
     * v3.3-beta6（指示書 1-4）: API の判定を **この1か所** にそろえた。
     * 以前は先に `Build.VERSION.SDK_INT` だけを見ていたので、テストが
     * [apiLevelOverride] を 29 にしても実機の SDK（Robolectric は 34）で
     * 33 以上の道を通ってしまい、「29 では使わない」ことを確かめられなかった。
     * いまは「実機の SDK が 33 以上」かつ「（テストの）[apiLevel] が 33 以上」
     * の両方が真のときだけ IntentSender を使う。
     */
    fun intentSender(context: Context, packageName: String?): IntentSender? {
        val pkg = safe(packageName) ?: return null
        // 実機側の下限（lint の NewApi 判定もこの1行で満たす）。
        if (Build.VERSION.SDK_INT < 33) return null
        // テスト用の差し替え口（apiLevelOverride）でも 33 未満なら使わない。
        if (apiLevel < 33) return null
        return launchSender(context, pkg)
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
     * v3.3-beta6（指示書 1-4）: **どの道順でも** 透明な起動役 [PlayerOpenActivity]
     * を経由し、**実行した時点で** もう一度確かめる（[openVerified]）。以前は
     * タップに付ける時点でランチャーの Intent・ストア・セッションの
     * PendingIntent を選んでいたため、ウィジェットを置いたままだと設定を
     * OFF にした後・外部設定のアプリが期限切れになった後・アプリを
     * アンインストールした後でも、古い PendingIntent がそのまま動いてしまった。
     *
     * 付ける時点では「開ける見込みがあるか」だけを見る（ストアへ逃げない
     * 設定で、起動の手段もセッションも無ければ、何も付けない）。
     *
     * [allowStore] が false のとき（設定で OFF にしたアプリ）は、ストアも含めて
     * 開かない。
     */
    fun clickIntent(
        context: Context,
        packageName: String?,
        allowStore: Boolean = true
    ): PendingIntent? {
        val pkg = safe(packageName) ?: return null
        if (!allowStore && launchIntent(context, pkg) == null &&
            intentSender(context, pkg) == null && sessionActivity(context, pkg) == null
        ) {
            // 開ける手段が一切無く、ストアにも行かないなら、タップを付けない。
            return null
        }
        return activityIntent(
            context,
            PlayerOpenActivity.intent(context, pkg, allowStore),
            creatorOptions = creatorBalBundle()
        )
    }

    /**
     * v3.3-beta6（指示書 1-4）: 実行時点で「このアプリを開いてよいか」。
     *
     *  - パッケージ名が不正（[RemoteConfigValidator.validPackage]）→ 開かない
     *  - 対応アプリでない（外部設定から削除・期限切れ・無効化を含む）→ 開かない
     *  - 設定で OFF にしたアプリ→ 開かない
     *
     * 対応一覧は [NowPlaying.supportedPackages] が、署名検証・期限・有効フラグを
     * すべて見た結果を返す（判定を 1か所に集めてある）。
     */
    fun mayOpenNow(context: Context, packageName: String?): Boolean {
        val pkg = safe(packageName) ?: return false
        if (!NowPlaying.isSupported(context, pkg)) return false
        if (!WidgetPrefs.isPlayerEnabled(context, pkg)) return false
        return true
    }

    /**
     * v3.3-beta6（1-4）: [PlayerOpenActivity] から呼ぶ、実行時点の起動。
     *
     * 1. 妥当性・対応・有効を確かめる（[mayOpenNow]）。無効なら **何も起動しない**
     * 2. ランチャーの Intent（既存 9 アプリはこれ）
     * 3. API 33+ の IntentSender（見えないパッケージ）
     * 4. セッションの `sessionActivity`
     * 5. ここまでで開けないときは、組み込みの 9 アプリだけストアへ（外部設定で
     *    追加したアプリは、ストアで「入っているのにストアが出る」誤誘導を避けるため行かない）
     *
     * @return 何かを開けたら true（ストアを開いた場合も true）
     */
    fun openVerified(context: Context, packageName: String?, allowStore: Boolean): Boolean {
        val pkg = safe(packageName)
        if (pkg == null) {
            Log.i(TAG, "open skipped: invalid package")
            return false
        }
        if (!mayOpenNow(context, pkg)) {
            Log.i(TAG, "open skipped: not allowed now")
            return false
        }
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
        // 外部設定で追加したアプリは、ストアへ逃げない（起動できる手段が無ければ終了）。
        val external = !NowPlaying.SUPPORTED_PACKAGES.contains(pkg)
        if (allowStore && !external) return openStore(context, pkg)
        Log.i(TAG, "open failed: no route (allowStore=$allowStore external=$external)")
        return false
    }

    /**
     * BroadcastReceiver など、ウィジェット操作のフォールバックから呼ぶ。
     * 実際の音楽アプリ起動は必ず PlayerOpenActivity に委ね、起動直前の
     * mayOpenNow() 再検証を通す。receiver からランチャー Intent / IntentSender /
     * sessionActivity を直接実行する経路を残さない。
     */
    fun open(context: Context, packageName: String?): Boolean {
        val pkg = safe(packageName) ?: return false
        if (!mayOpenNow(context, pkg)) return false
        val pending = activityIntent(
            context,
            PlayerOpenActivity.intent(context, pkg, allowStore = false),
            // v3.3.4: RC_LOCK(15) との重複を避け、専用の要求コードを使う。
            requestCode = WidgetUpdater.RC_OPEN_RELAY,
            // v3.3.4 監査 (P0): creator の BAL opt-in は PendingIntent.getActivity の
            // 第5引数（Bundle）に渡す（send 側の sender とは別物）。
            creatorOptions = creatorBalBundle()
        ) ?: return false
        // v3.3.4 監査 (P0): 送信側の BAL opt-in は pending.send の options に渡す。
        val opened = sendPendingIntent(context, pending)
        if (!opened) Log.i(TAG, "revalidation activity failed to send")
        return opened
    }

    /**
     * v3.3.4 監査 (P0): PendingIntent を、送信側（sender）の BAL opt-in を付けて送る。
     *
     * creator の opt-in は [activityIntent] が PendingIntent.getActivity の第5引数に渡し、
     * sender の opt-in はここで pending.send(..., options) に渡す（別物なので混ぜない）。
     */
    internal fun sendPendingIntent(context: Context, pending: PendingIntent): Boolean = try {
        val sender = senderBalBundle()
        if (sender != null) {
            pending.send(context.applicationContext, 0, null, null, null, null, sender)
        } else {
            pending.send()
        }
        true
    } catch (t: Throwable) {
        Log.i(TAG, "pending send failed: ${t.javaClass.simpleName}")
        false
    }

    /**
     * v3.3.4 監査 (P0): 作成側（creator）の BAL opt-in（Android 15 / API 35+）。
     *
     * PendingIntent.getActivity(context, requestCode, intent, flags, options) の
     * 第5引数（Bundle）に渡す。送信側の [senderBalBundle] とは別物。
     */
    internal fun creatorBalBundle(): android.os.Bundle? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            return try {
                creatorBalOptions().toBundle()
            } catch (t: Throwable) {
                Log.i(TAG, "creator bal options failed: ${t.javaClass.simpleName}")
                null
            }
        }
        return null
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private fun creatorBalOptions(): android.app.ActivityOptions {
        val options = android.app.ActivityOptions.makeBasic()
        options.setPendingIntentCreatorBackgroundActivityStartMode(
            android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
        )
        return options
    }

    /**
     * v3.3.4 監査 (P0): 送信側（sender）の BAL opt-in（Android 14 / API 34+）。
     *
     * pending.send(context, 0, null, null, null, null, options) に渡す。
     */
    internal fun senderBalBundle(): android.os.Bundle? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return try {
                senderBalOptions().toBundle()
            } catch (t: Throwable) {
                Log.i(TAG, "sender bal options failed: ${t.javaClass.simpleName}")
                null
            }
        }
        return null
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun senderBalOptions(): android.app.ActivityOptions {
        val options = android.app.ActivityOptions.makeBasic()
        options.setPendingIntentBackgroundActivityStartMode(
            android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
        )
        return options
    }

    /** Play ストアの詳細ページ。ストアが無い端末ではブラウザ。 */
    fun storeIntent(context: Context, packageName: String?): PendingIntent? {
        val pkg = safe(packageName) ?: return null
        activityIntent(context, marketIntent(pkg))?.let { return it }
        return activityIntent(context, webStoreIntent(pkg))
    }

    private fun marketIntent(pkg: String): Intent =
        Intent(Intent.ACTION_VIEW, android.net.Uri.parse("market://details?id=$pkg"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun webStoreIntent(pkg: String): Intent =
        Intent(
            Intent.ACTION_VIEW,
            android.net.Uri.parse("https://play.google.com/store/apps/details?id=$pkg")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /**
     * v3.3-beta6（1-4）: ストアをその場で開く（[openVerified] の最後の逃げ道）。
     * PendingIntent を経由せず、Activity の中から直接開く。
     */
    fun openStore(context: Context, packageName: String?): Boolean {
        val pkg = safe(packageName) ?: return false
        if (startSafely(context, marketIntent(pkg))) return true
        return startSafely(context, webStoreIntent(pkg))
    }

    /**
     * v3.3.4 監査 (P0): 作成時に creator の BAL opt-in を Bundle で受け取り、
     * PendingIntent.getActivity の **第5引数** に渡す。
     */
    internal fun activityIntent(
        context: Context,
        intent: Intent,
        requestCode: Int = WidgetUpdater.RC_OPEN,
        creatorOptions: android.os.Bundle? = null
    ): PendingIntent? = try {
        if (creatorOptions != null) {
            PendingIntent.getActivity(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                creatorOptions
            )
        } else {
            PendingIntent.getActivity(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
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
