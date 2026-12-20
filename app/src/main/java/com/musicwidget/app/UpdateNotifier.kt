package com.musicwidget.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log

/**
 * v3.1.4: 新しい版が見つかったときに、端末の通知で1回だけ知らせる。
 *
 *  - 通知は **同じ `tagName` につき1回だけ**。出したタグを
 *    `SharedPreferences`（`update_notice`）に残すので、8時間おきの確認で
 *    同じ版を何度も見つけても増えない。ひとつ上の版が出れば、また1回出る。
 *  - タイトルは「Music Widget v3.1.5 が公開されました」、本文はリリースノートの
 *    要約1〜2行。タップすると APK の直リンク（無ければリリースページ）をブラウザで開く。
 *  - Android 13（API 33）以上は `POST_NOTIFICATIONS` の許可が要る。許可が
 *    無いときは静かに何もしない（アプリの動作は止めない）。
 *  - `[min_sdk: ...]` のために対象外になった版は、そもそも
 *    [UpdateChecker.parse] が返さないので、ここには来ない。
 */
object UpdateNotifier {

    const val CHANNEL_ID = "new_version"
    const val CHANNEL_NAME = "新しいバージョンのお知らせ"
    const val CHANNEL_DESCRIPTION = "新しい版が公開されたときに1回だけ知らせます"

    /** 更新のお知らせは常にこの1枠（別の版の通知で積み上がらない）。 */
    const val NOTIFICATION_ID = 3140

    private const val PREFS = "update_notice"
    private const val KEY_NOTIFIED_TAGS = "notified_tags"
    private const val TAG = "UpdateNotifier"

    /** 本文に出す行数と長さ（通知は畳まれるので短く）。 */
    internal const val BODY_LINES = 2
    internal const val BODY_MAX_CHARS = 110

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * v3.3.2 (F-09): 完全初期化で、通知済みの記録と「通知の許可を聞いた印」も消す。
     *
     * 以前は残していたため、初期化後も同じ版の通知を出さない状態が続いていた。
     */
    internal fun clear(context: Context): Boolean = try {
        prefs(context).edit().clear().commit()
    } catch (t: Throwable) {
        false
    }

    /** 通知のタイトル（仕様どおり「Music Widget {tagName} が公開されました」）。 */
    internal fun titleFor(tagName: String): String = "Music Widget $tagName が公開されました"

    /**
     * 通知の本文。リリースノートの要約から先頭1〜2行だけを使い、
     * 見出し（`## ...`）と制御用の `[min: ...]` は出さない。
     * 空なら定型文に落とす。
     */
    internal fun bodyFor(
        body: String,
        maxLines: Int = BODY_LINES,
        maxChars: Int = BODY_MAX_CHARS,
        fallback: String = "タップするとリリースページが開きます。"
    ): String {
        val mapped = UpdateChecker.withoutControlTags(body)
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .filterNot { it.startsWith("#") }   // 見出しは通知の本文にしない
            .filterNot { it.startsWith("|") }   // 表の行も出さない
            .map { line ->
                line.replace(Regex("^[-*+]\\s+"), "・")
                    .replace("**", "")
                    .replace("__", "")
                    .replace("`", "")
            }
            .filter { it.isNotEmpty() }
            .toList()
        // リリースノートの冒頭が「公開しました」のような見出しの文でも、通知には
        // 中身（箇条書き）を出す。箇条書きが無いときだけ、先頭の行を使う。
        val bullets = mapped.filter { it.startsWith("・") }
        val lines = (if (bullets.isNotEmpty()) bullets else mapped).take(maxLines)
        if (lines.isEmpty()) return fallback
        val text = lines.joinToString("\n")
        return if (text.length <= maxChars) text else text.take(maxChars).trimEnd() + "…"
    }

    /** このタグはもう知らせたか。 */
    internal fun alreadyNotified(context: Context, tagName: String): Boolean =
        prefs(context).getStringSet(KEY_NOTIFIED_TAGS, emptySet())?.contains(tagName) == true

    /** 知らせたタグとして残す。 */
    internal fun markNotified(context: Context, tagName: String) {
        val store = prefs(context)
        val tags = (store.getStringSet(KEY_NOTIFIED_TAGS, emptySet()) ?: emptySet())
            .toMutableSet()
            .apply { add(tagName) }
        store.edit().putStringSet(KEY_NOTIFIED_TAGS, tags).apply()
    }

    /** Android 13 以上で、通知を出してよいか。 */
    internal fun canPost(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    }

    /**
     * 同じタグにつき1回だけ通知する。タップでリリースページ（ブラウザ）を開く。
     * 途中で何が起きてもアプリの動作は止めない。
     */
    fun notifyOnce(context: Context, info: UpdateInfo) {
        try {
            if (alreadyNotified(context, info.tagName)) return
            if (!canPost(context)) return
            val app = context.applicationContext
            val manager = app.getSystemService(NotificationManager::class.java) ?: return
            ensureChannel(app, manager)
            manager.notify(NOTIFICATION_ID, buildNotification(app, info))
            markNotified(context, info.tagName)
        } catch (t: Throwable) {
            Log.i(TAG, "notification skipped: ${t.javaClass.simpleName}")
        }
    }

    private fun ensureChannel(context: Context, manager: NotificationManager) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = CHANNEL_DESCRIPTION
            setShowBadge(true)
        }
        manager.createNotificationChannel(channel)
    }

    internal fun buildNotification(context: Context, info: UpdateInfo): android.app.Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            android.app.Notification.Builder(context, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            android.app.Notification.Builder(context)
        }
        // v3.3.6: 本文の定型文も、直リンクがあるときは「APK のダウンロードが始まる」旨にする。
        val fallback = if (info.apkUrl != null) {
            "タップするとAPKのダウンロードが始まります。"
        } else {
            "タップするとリリースページが開きます。"
        }
        return builder
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(titleFor(info.tagName))
            .setContentText(bodyFor(info.body, fallback = fallback))
            .setStyle(android.app.Notification.BigTextStyle().bigText(bodyFor(info.body, fallback = fallback)))
            .setAutoCancel(true)
            // v3.3.6: 通知のタップも APK の直リンク（無ければリリースページ）を開く。
            .setContentIntent(releaseIntent(context, info.apkUrl ?: info.htmlUrl))
            .build()
    }

    /** タップしたときにリリースページを開く。開けない端末でも通知自体は出す。 */
    private fun releaseIntent(context: Context, url: String): PendingIntent? = activityIntent(
        context,
        Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )

    /** フォームやリリースページをブラウザで開くときの PendingIntent。 */
    internal fun activityIntent(context: Context, intent: Intent, requestCode: Int = 3141): PendingIntent? =
        try {
            PendingIntent.getActivity(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        } catch (t: Throwable) {
            null
        }
}

/**
 * v3.1.4: Android 13 以上の通知権限（`POST_NOTIFICATIONS`）。
 *
 * 初回起動のときに一度だけ聞く。断られたあとは、毎回の起動で聞き直さない
 * （「あとで」を選んだ人に、起動のたびダイアログを出すのはうるさいため）。
 * 通知が要る機能は「新しい版のお知らせ」だけなので、許可が無くても
 * アプリのほかの部分はそのまま動く。
 */
object NotificationPermission {

    const val PREFS = "update_notice"
    const val KEY_ASKED = "notification_permission_asked"

    /** この起動で権限を聞くべきか（純粋な判定。テスト用に SDK を渡せる）。 */
    fun shouldAsk(
        sdkInt: Int,
        granted: Boolean,
        alreadyAsked: Boolean
    ): Boolean = sdkInt >= 33 && !granted && !alreadyAsked

    /**
     * 端末の状態を読んで判定する。
     *
     * v3.3（指示書 3章）: 先に API レベルを見る。`POST_NOTIFICATIONS` は
     * Android 13（API 33）で追加された定数なので、Android 12 以下で
     * `checkSelfPermission(...)` に渡すと Lint の InlinedApi になる（実際には
     * 権限が無いので DENIED が返るだけだが、参照自体を避ける）。
     * API 32 以下では通知権限の確認をせず false を返す。
     */
    fun shouldAsk(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 33) return false
        val granted = context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        val asked = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_ASKED, false)
        return shouldAsk(Build.VERSION.SDK_INT, granted, asked)
    }

    /** 聞いたことを残す（許可・不許可にかかわらず、次からは聞かない）。 */
    fun markAsked(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ASKED, true)
            .apply()
    }
}
