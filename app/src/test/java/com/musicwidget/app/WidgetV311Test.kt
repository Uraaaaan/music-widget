package com.musicwidget.app

import android.content.Context
import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * v3.1.1 の要件のうち、計算・XML・実寸描画で確かめられるもの。
 *
 *  1. One UI でアーティスト名を出しても曲名が小さくならない（バグ修正）
 *  2. 設定の「その他」親項目・プライバシーポリシー・更新履歴の配線
 *  3. 他機種でも読める「使い方」とプライバシーポリシーの文面
 *  4. 対応アプリ9個（YouTube Music / AWA / SoundCloud / Nintendo Music / ボカコレ）
 *  5. 更新のお知らせの初回だけ表示
 *  6. versionCode 38 / versionName 3.2-bate3（現行）
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WidgetV311Test {

    private val shortTitle = "ハルジオン"
    private val artist = "結束バンド"

    // ------------------------------------------------- 1. 曲名のサイズ -------

    /**
     * 本番と同じ bind を通した RemoteViews を実寸で inflate し、実際に見えて
     * いる曲名（影あり／なしのどちらか）の文字サイズ（sp）と行の高さ（dp）を返す。
     */
    private fun titleMetrics(index: Int, withArtist: Boolean, lines: Int = 1): Pair<Float, Float> {
        val context: Context = RuntimeEnvironment.getApplication()
        WidgetPrefs.reset(context)
        WidgetPrefs.setShowArtist(context, withArtist)
        WidgetPrefs.setTitleLines(context, lines)
        WidgetPrefs.setBgMode(context, WidgetPrefs.BG_ALBUM)
        WidgetPrefs.setAlphaPercent(context, 100)
        setNowPlaying(shortTitle, artist)
        val spec = WidgetUpdater.previewSpec(context, WidgetUpdater.Style.ONE_UI, index)
        val density = context.resources.displayMetrics.density
        val w = (spec.widthDp * density).toInt()
        val h = (spec.heightDp * density).toInt()
        val remote = WidgetUpdater.previewRemoteViews(context, WidgetUpdater.Style.ONE_UI, index)
        val parent = FrameLayout(context)
        val view: View = remote.apply(context, parent)
        parent.addView(view, FrameLayout.LayoutParams(w, h))
        parent.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        parent.layout(0, 0, w, h)
        val title = view.findViewById<TextView>(R.id.widget_title)
        val halo = view.findViewById<TextView>(R.id.widget_title_halo)
        val shown = if (title.visibility == View.VISIBLE) title else halo
        return (shown.textSize / density) to (shown.height / density)
    }

    @Test
    fun oneUiLongPillsKeepTheTitleSizeWhenTheArtistIsShown() {
        // 1×3（255dp）と 1×4（340dp）。v3.1 ではアーティスト名を出すと
        // 曲名が 19.5 / 20sp から 14.4sp まで縮んでいた。
        for (index in 1..2) {
            val off = titleMetrics(index, withArtist = false)
            val on = titleMetrics(index, withArtist = true)
            assertEquals("size=$index sp", off.first, on.first, 0.01f)
            assertEquals("size=$index height", off.second, on.second, 0.01f)
            // 基準サイズ（1×3 = 19.5sp、1×4 = 20sp）のまま。
            assertTrue("size=$index sp=${on.first}", on.first >= 19f)
        }
    }

    @Test
    fun oneUiLongPillsUseTheSameTitleSizeAsBeforeTheArtistWasInline() {
        val context: Context = RuntimeEnvironment.getApplication()
        WidgetPrefs.reset(context)
        for (index in 1..2) {
            val spec = WidgetUpdater.previewSpec(context, WidgetUpdater.Style.ONE_UI, index)
            val variant = WidgetUpdater.Variant(
                spec.widthDp, spec.heightDp, spec.layout, spec.capsule, spec.titleSp
            )
            for (artistOn in listOf(false, true)) {
                val m = WidgetUpdater.metrics(
                    variant, m3 = false, lines = 1,
                    container = M3Style.CONTAINER_CARD, withArtist = artistOn
                )
                assertEquals("size=$index artist=$artistOn", spec.titleSp, m.titleSp, 0.01f)
                // 横に並ぶモードのまま（曲名の下にアーティスト名を置かない）。
                assertTrue("size=$index", m.artistInline)
            }
        }
    }

    @Test
    fun oneUiTwoByTwoKeepsTheTitleSizeWhenTheArtistIsShown() {
        val off = titleMetrics(3, withArtist = false)
        val on = titleMetrics(3, withArtist = true)
        assertEquals(off.first, on.first, 0.01f)
    }

    @Test
    fun oneUiOneByTwoStillFitsTheTitleAndTheArtist() {
        // 1×2 は文字欄が狭く、アーティスト名を曲名の下に置く。曲名は詰めるが、
        // 読める大きさ（14sp 以上）を保ち、アーティスト名が枠からはみ出さない。
        val (sp, _) = titleMetrics(0, withArtist = true)
        assertTrue("sp=$sp", sp >= 14f)

        val context: Context = RuntimeEnvironment.getApplication()
        WidgetPrefs.reset(context)
        WidgetPrefs.setShowArtist(context, true)
        WidgetPrefs.setTitleLines(context, 1)
        setNowPlaying(shortTitle, artist)
        val spec = WidgetUpdater.previewSpec(context, WidgetUpdater.Style.ONE_UI, 0)
        val density = context.resources.displayMetrics.density
        val w = (spec.widthDp * density).toInt()
        val h = (spec.heightDp * density).toInt()
        val remote = WidgetUpdater.previewRemoteViews(context, WidgetUpdater.Style.ONE_UI, 0)
        val parent = FrameLayout(context)
        val view: View = remote.apply(context, parent)
        parent.addView(view, FrameLayout.LayoutParams(w, h))
        parent.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        parent.layout(0, 0, w, h)
        val controls = view.findViewById<View>(R.id.widget_controls)
        assertTrue(
            "controlsBottom=${controls.bottom} cell=${h}",
            controls.bottom <= h - 4 * density
        )
    }

    @Test
    fun materialLongPillsAreNotAffectedByTheArtistEither() {
        // M3 の 1×3 / 1×4 も確認（同じ縮小が起きていないこと）。
        val context: Context = RuntimeEnvironment.getApplication()
        for (index in 1..2) {
            val sizes = ArrayList<Float>()
            for (artistOn in listOf(false, true)) {
                WidgetPrefs.reset(context)
                WidgetPrefs.setShowArtist(context, artistOn)
                WidgetPrefs.setTitleLines(context, 1)
                setNowPlaying(shortTitle, artist)
                val spec = WidgetUpdater.previewSpec(context, WidgetUpdater.Style.M3, index)
                val variant = WidgetUpdater.Variant(
                    spec.widthDp, spec.heightDp, spec.layout, spec.capsule, spec.titleSp
                )
                val m = WidgetUpdater.metrics(
                    variant, m3 = true, lines = 1,
                    container = M3Style.CONTAINER_CARD, withArtist = artistOn
                )
                sizes.add(m.titleSp)
            }
            assertEquals("size=$index", sizes[0], sizes[1], 0.01f)
            assertTrue("size=$index sp=${sizes[1]}", sizes[1] >= 17f)
        }
    }

    // ------------------------------------- 2. 設定の「その他」親項目 ---------

    @Test
    fun theMiscParentOwnsPrivacyAndUpdates() {
        // 親（MISC）が1段目、子が2段目。戻ると親へ戻る段構成になっている。
        assertEquals(1, Route.MISC.depth)
        // v3.2-bate10: 準備・使い方・リセットは「その他」の中（2段目）へ移した。
        assertEquals(2, Route.RESET.depth)
        assertEquals(2, Route.PREPARE.depth)
        assertEquals(2, Route.USAGE.depth)
        assertEquals(2, Route.PRIVACY.depth)
        assertEquals(2, Route.UPDATES.depth)
        // 文面が揃っている。
        for (name in listOf(
            "misc_title", "reset_subtitle",
            "privacy_title", "privacy_subtitle", "privacy_updated",
            // v3.3.5: 本文は privacy_body_1〜3 に分割（PrivacyPolicy.body で連結）。
            "privacy_body_1", "privacy_body_2", "privacy_body_3",
            "updates_title", "updates_subtitle", "update_32_changes",
            "update_dialog_title", "update_dialog_ok"
        )) {
            assertTrue("$name が空", string(name).isNotBlank())
        }
        // v3.2: update_dialog_body は表示しない（空でよい。資源としては残す）。
        assertTrue(string("update_dialog_body").isEmpty())
        assertEquals("その他", string("misc_title"))
        assertEquals("プライバシーポリシー", string("privacy_title"))
    }

    // --------------------------------------------- 3. 文面（他機種対応） ----

    @Test
    fun theUsageTextWorksOnAnyAndroidDevice() {
        // v3.2-bate13: 本人指定の文面へ全面差し替え。
        val steps = string("steps_body")
        assertTrue(steps.contains("■通知へのアクセスを許可する"))
        assertTrue(steps.contains("■ウィジェットを使う"))
        assertTrue(steps.contains("■うまく動かない場合"))
        assertTrue(steps.contains("「設定」"))
        assertTrue(steps.contains("「アプリ」"))
        assertTrue(steps.contains("通知へのアクセス"))
        assertTrue(steps.contains("ウィジェット"))
        assertTrue(steps.contains("バッテリー"))
        assertTrue(steps.contains("制限なし（最適化しない）"))
        // 機種で表示が違うことの補足。
        assertTrue(steps.contains("お使いの端末によって表示が異なる場合があります。"))
        for (galaxyOnly in listOf("Galaxy の設定", "Samsung", "One UI の設定")) {
            assertFalse("Galaxy 限定の言い回し: $galaxyOnly", steps.contains(galaxyOnly))
        }
    }

    @Test
    fun thePrivacyPolicyMatchesWhatTheAppActuallyDoes() {
        val policy = PrivacyPolicy.body(RuntimeEnvironment.getApplication())
        // 実際に扱うもの。
        assertTrue(policy.contains("通知へのアクセス"))
        assertTrue(policy.contains("メディアセッション"))
        assertTrue(policy.contains("設定"))
        assertTrue(policy.contains("最後に再生した曲"))
        // v3.2-bate13: 外部通信を「一切しない」とは書かず、通信先を明記している。
        assertTrue(policy.contains("外部サービスと通信"))
        assertTrue(policy.contains("LRCLIB"))
        assertTrue(policy.contains("歌詞"))
        // アンインストールで消えること。
        assertTrue(policy.contains("アンインストール"))
        // 断定的に嘘をつかない（保存しているものは保存していると書く）。
        assertTrue(policy.contains("アルバムアート"))
    }

    @Test
    fun theInternetPermissionIsOnlyForLyrics() {
        // v3.2: 歌詞の取得のためだけに INTERNET を持つ。更新用の
        // REQUEST_INSTALL_PACKAGES は持たない（Play プロテクト対策のまま）。
        val manifest = File("src/main/AndroidManifest.xml").let {
            if (it.isFile) it else File("app/src/main/AndroidManifest.xml")
        }.readText()
        assertTrue(manifest.contains("android.permission.INTERNET"))
        assertFalse(
            manifest.contains("android.permission.REQUEST_INSTALL_PACKAGES")
        )
    }

    // ------------------------------------------------ 4. 対応アプリ10個 ------

    @Test
    fun ninePlayersAreSupported() {
        // v3.3.6: 楽天ミュージックを末尾に追加して標準10アプリ。
        assertEquals(10, NowPlaying.SUPPORTED_PACKAGES.size)
        val expected = listOf(
            "com.apple.android.music",
            "com.spotify.music",
            "com.google.android.apps.youtube.music",
            "com.amazon.mp3",
            "jp.linecorp.linemusic.android",
            "fm.awa.liverpool",
            "com.soundcloud.android",
            "com.nintendo.znba",
            "jp.nicovideo.nicobox",
            "jp.co.rakuten.music"
        )
        assertEquals(expected, NowPlaying.SUPPORTED_PACKAGES)
        for (pkg in expected) {
            assertTrue("$pkg", NowPlaying.isSupported(pkg))
        }
        // 通常の YouTube は入れない（本人の「YouTubeはいいや」）。
        assertFalse(NowPlaying.isSupported("com.google.android.youtube"))
        // YouTube Music と通常 YouTube を取り違えていない。
        assertEquals("com.google.android.apps.youtube.music", NowPlaying.YOUTUBE_MUSIC_PACKAGE)
    }

    @Test
    fun theManifestQueriesEverySupportedPlayer() {
        val manifest = File("src/main/AndroidManifest.xml").let {
            if (it.isFile) it else File("app/src/main/AndroidManifest.xml")
        }.readText()
        for (pkg in NowPlaying.SUPPORTED_PACKAGES) {
            assertTrue("queries に $pkg が無い", manifest.contains("android:name=\"$pkg\""))
        }
        assertFalse(manifest.contains("android:name=\"com.google.android.youtube\""))
    }

    @Test
    fun theUpdateNotesMentionTheNewFeatures() {
        val changes = string("update_32_changes")
        // v3.2 の見どころが書いてある。
        for (word in listOf("UI", "at Music", "歌詞", "プライバシー", "バグ")) {
            assertTrue("$word が更新内容に無い", changes.contains(word))
        }
    }

    // --------------------------------------------- 5. 更新のお知らせ ---------

    @Test
    fun theUpdateNoticeShowsOnceForAnUpgrade() {
        // 旧バージョン（36）から 37 へ上がった → 出す。
        assertTrue(UpdateNotice.shouldShow(lastSeen = 36, current = 37, hasStoredSettings = true))
        // 一度出したら（37 を保存済み）→ 出さない。
        assertFalse(UpdateNotice.shouldShow(lastSeen = 37, current = 37, hasStoredSettings = true))
        // 新規インストール（設定も前回の版も無い）→ 出さない。
        assertFalse(UpdateNotice.shouldShow(lastSeen = 0, current = 37, hasStoredSettings = false))
        // 旧版から上書きした直後（前回の版は未保存でも設定がある）→ 出す。
        assertTrue(UpdateNotice.shouldShow(lastSeen = 0, current = 37, hasStoredSettings = true))
        // APK を入れ直して版が戻ったとき → 出さない。
        assertFalse(UpdateNotice.shouldShow(lastSeen = 40, current = 37, hasStoredSettings = true))
    }

    @Test
    fun theSeenVersionIsStoredInThePreferences() {
        val context: Context = RuntimeEnvironment.getApplication()
        WidgetPrefs.reset(context)
        // 設定を保存した端末は「新規インストール」ではない。
        assertTrue(WidgetPrefs.hasStoredSettings(context))
        assertEquals(0, WidgetPrefs.lastSeenVersionCode(context))
        WidgetPrefs.setLastSeenVersionCode(context, 37)
        assertEquals(37, WidgetPrefs.lastSeenVersionCode(context))
        // 同じ版ではもう出ない。
        assertFalse(
            UpdateNotice.shouldShow(
                WidgetPrefs.lastSeenVersionCode(context),
                current = 37,
                hasStoredSettings = true
            )
        )
    }

    // ---------------------------------------------------------- 6. 版 ------

    @Test
    fun theVersionIsThePatchRelease() {
        val gradle = File("build.gradle.kts").let {
            if (it.isFile) it else File("app/build.gradle.kts")
        }.readText()
        assertTrue(gradle.contains("versionCode = 69"))
        assertTrue(gradle.contains("versionName = \"4.0-beta0.0\""))
    }

    // ------------------------------------------------------ helpers ---------

    private fun setNowPlaying(title: String, artist: String) {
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

    private fun string(name: String): String {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(valuesDir(), "strings.xml"))
        val nodes = doc.getElementsByTagName("string")
        for (i in 0 until nodes.length) {
            val element = nodes.item(i) as? Element ?: continue
            if (element.getAttribute("name") == name) return element.textContent
        }
        throw IllegalStateException("strings.xml に $name が無い")
    }

    private fun valuesDir(): File =
        listOf(File("src/main/res/values"), File("app/src/main/res/values"))
            .firstOrNull { it.isDirectory }
            ?: throw IllegalStateException("values のフォルダが見つからない")
}
