package com.musicwidget.app

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString

/**
 * v3.3: 外部設定（`config.json` + `config.sig`）で配信する「お知らせ」の入口。
 *
 * APK を更新しなくても、署名付きの設定データを更新するだけで利用者への
 * お知らせを出せるようにするための小さな仕組み。実行コードは扱わない。
 *
 * 流れ:
 *  1. [RemoteConfigManager.active] が、署名・内容・期限を検証済みの設定を返す。
 *  2. その中の [RemoteAnnouncement] が、いまの版・期限の範囲内かを見る
 *     （[RemoteAnnouncement.isActive]）。
 *  3. 同じ `id` をすでに閉じていれば出さない（[WidgetPrefs.hasSeenAnnouncement]）。
 *
 * 表示の優先順位（強制アップデート・更新のお知らせ・更新履歴・引き継ぎの
 * ダイアログが開いている間は出さない）は [shouldShow] で判定し、
 * 画面（`AnnouncementDialog`）はその結果だけを見る。
 */
object AnnouncementGate {

    /** お知らせの「詳細を見る」で開けるホスト（配布元の GitHub だけ）。 */
    val ALLOWED_HOSTS: Set<String> = RemoteConfigValidator.ANNOUNCEMENT_HOSTS

    /**
     * いま出すべき未読のお知らせ（無ければ null）。
     *
     * 外部設定が無い・期限切れ・この版が対象外・既読のどれかなら null。
     */
    fun pending(context: Context, nowMs: Long = System.currentTimeMillis()): RemoteAnnouncement? {
        val announcement = try {
            RemoteConfigManager.active(context)?.announcement
        } catch (t: Throwable) {
            null
        } ?: return null
        if (!announcement.isActive(nowMs, BuildConfig.VERSION_NAME)) return null
        if (announcement.showEveryLaunch) {
            // v3.3.6: 毎回表示のお知らせ。永続の既読は見ないが、同じプロセス（起動）の
            // 間に「閉じる」で閉じた id は抑止する（自動取得後の refreshAnnouncement() で
            // 同じ起動中に再表示しないため）。プロセスが終われば忘れるので、次の起動で
            // また表示される。
            if (dismissedInSession.contains(announcement.id)) return null
        } else if (WidgetPrefs.hasSeenAnnouncement(context, announcement.id)) {
            return null
        }
        return announcement
    }

    /**
     * v3.3.6: このプロセス（アプリの1回の起動）の間に、"毎回表示" のお知らせを
     * 閉じた id。永続保存はしない（アプリを終了すれば空に戻る）。
     */
    private val dismissedInSession: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())

    /** v3.3.6: 閉じた "毎回表示" のお知らせを、この起動の間だけ覚えておく。 */
    fun markDismissedInSession(id: String) {
        if (id.isNotBlank()) dismissedInSession.add(id)
    }

    /** テスト用: 起動中に閉じた記録を消す（本番では使わない）。 */
    internal fun resetSessionForTest() {
        dismissedInSession.clear()
    }

    /**
     * お知らせを出してよいか（他のダイアログとの優先順位）。
     *
     * 強制アップデート・更新のお知らせ（新しい版あり／バージョン情報）・
     * 起動時の「更新しました」・at Music の引き継ぎが先に出すべきもので、
     * それらが開いている間は重ねて出さない。閉じたあと（次の画面更新）に、
     * まだ未読なら出す。
     */
    fun shouldShow(
        pending: RemoteAnnouncement?,
        forcedUpdate: Boolean,
        updateDialog: Boolean,
        updateNotice: Boolean,
        backupDialog: Boolean
    ): Boolean {
        if (pending == null) return false
        if (forcedUpdate || updateDialog || updateNotice || backupDialog) return false
        return true
    }

    /**
     * 「詳細を見る」の URL を、表示の直前にもう一度確かめる。
     *
     * 受信時に検証済みだが、保存値が壊れた場合に備えて https・許可ホスト・
     * userInfo なしを再確認する。確かめられなければ null（開かない）。
     */
    fun safeUrl(url: String?): String? = SafeInput.safeHttpsUrl(url, ALLOWED_HOSTS)

    /**
     * v3.3（レビュー指摘3）: 本文を、安全な URL だけリンクにした [AnnotatedString]。
     *
     * リンクは押したときに [onLink] を呼ぶだけ（ここから直接ブラウザを開かない）。
     * 開く処理は [AppState.openAnnouncementUrl] が、もう一度 URL を確かめてから行う。
     */
    fun annotatedBody(body: String, linkColor: Color, onLink: (String) -> Unit): AnnotatedString {
        // v3.3.2: お知らせ本文も、更新ダイアログ・更新履歴と同じ Markdown
        // （見出し・太字・斜体・取り消し線・インラインコード・箇条書き・
        // 番号付きリスト・引用・水平線）で表示する。
        //
        // リンクと装飾は [BoldText] 側で同時に扱う（URL をリンクにしたあと、
        // その外側の `**` などを装飾する）。リンク先の判定は
        // [RemoteConfigValidator.ANNOUNCEMENT_HOSTS] と [SafeInput.safeHttpsUrl] を
        // 使い、安全な URL だけをリンクにする。
        // v4.0-beta0.0: 旧 bodySegments()（BodySegment / URL_CANDIDATE / URL_TRAILING）は
        // この annotatedBody() に置き換わって使われていなかったため削除した。
        return BoldText.annotated(
            raw = body,
            style = BoldText.MarkdownStyle(linkColor = linkColor),
            onLink = onLink,
            allowedLinkHosts = RemoteConfigValidator.ANNOUNCEMENT_HOSTS
        )
    }
}
