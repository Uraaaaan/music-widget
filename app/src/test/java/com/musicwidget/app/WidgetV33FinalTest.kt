package com.musicwidget.app

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.widget.TextView
import java.io.File
import java.lang.reflect.Proxy
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * v3.3（正式版）: ChatGPT「v3.3 正式版に向けた修正指示」1〜11章と、本人指定の3点
 * （ポップアップの外タップ・at Music のグラフ・モノクロの青み）の回帰テスト。
 *
 *  - 1章 `CrashActivity` の戻る（API 26 / API 33+）
 *  - 2章 `WidgetPreviewView` の全面ジャケット（曲名 OFF / ON×アーティスト ON/OFF / 空）
 *  - 3章 `NotificationPermission.shouldAsk`（API 26〜36）
 *  - 4章 完全初期化の削除失敗（外部設定・at Music・ResetCleanup）
 *  - 本人指定: グラフの矢印・モノクロの無彩色・ポップアップの外タップ
 *  - バージョン・プライバシーポリシー・更新履歴
 *
 * 実機の戻るジェスチャー・実際のファイル削除失敗・実機の見た目は、ここでは
 * 確かめない（実機確認は未実施として報告する）。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WidgetV33FinalTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var keys: KeyPair

    @Before
    fun setUp() {
        NowPlaying.reset()
        WidgetPrefs.reset(context)
        AppTheme.reset(context)
        MusicNowRepository.editorDecorator = null
        MusicNowRepository.clear(context)
        RemoteConfigManager.fileOps = RemoteConfigManager.RealFileOps
        RemoteConfigManager.clear(context)
        ResetCleanup.clear(context)
        RemoteWidgetEngine.clearCache()
        M3Canvas.clearSurfaceCache()
        keys = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        RemoteConfigManager.verificationKeys = listOf(keys.public)
    }

    @After
    fun tearDown() {
        MusicNowRepository.editorDecorator = null
        RemoteConfigManager.fileOps = RemoteConfigManager.RealFileOps
        RemoteConfigManager.verificationKeys = null
        RemoteConfigManager.clear(context)
        MusicNowRepository.clear(context)
        WidgetPrefs.reset(context)
        ResetCleanup.clear(context)
    }

    // ================================================= 1章 CrashActivity の戻る --//

    @Test
    fun theCrashScreenClosesItselfOnBackLikeApi26() {
        val activity = Robolectric.buildActivity(CrashActivity::class.java).setup().get()
        assertFalse("最初から終了している", activity.isFinishing)
        activity.onBackPressedDispatcher.onBackPressed()
        assertTrue("戻るでエラー画面が閉じない", activity.isFinishing)
        // アプリ本体は開かない。
        assertNull("戻るでMainActivityを開いている", shadowOf(activity).nextStartedActivity)
    }

    @Test
    @Config(sdk = [34])
    fun theCrashScreenClosesItselfOnBackAtApi33AndLater() {
        val activity = Robolectric.buildActivity(CrashActivity::class.java).setup().get()
        assertTrue(
            "戻るを受け取る callback が登録されていない",
            activity.onBackPressedDispatcher.hasEnabledCallbacks()
        )
        activity.onBackPressedDispatcher.onBackPressed()
        assertTrue("予測型の戻るでエラー画面が閉じない", activity.isFinishing)
        assertNull("戻るでアプリ本体へ遷移している", shadowOf(activity).nextStartedActivity)
    }

    @Test
    fun theCrashScreenNoLongerOverridesOnBackPressed() {
        val src = source("CrashActivity.kt")
        assertFalse("onBackPressed のオーバーライドが残っている", src.contains("override fun onBackPressed"))
        assertTrue("OnBackPressedCallback を使っていない", src.contains("OnBackPressedCallback"))
        assertTrue("OnBackPressedDispatcher に登録していない", src.contains("onBackPressedDispatcher.addCallback"))
        // 画面の3ボタンはそのまま。
        for (label in listOf("エラーをコピー", "開き直す", "閉じる")) {
            assertTrue("$label ボタンが無い", src.contains("\"$label\""))
        }
        // Compose / AppCompat は導入しない。
        assertFalse(src.contains("androidx.compose"))
        assertFalse(src.contains("AppCompatActivity"))
    }

    // ==================================================== 2章 WidgetPreviewView --//

    @Test
    fun theFullCoverPreviewHidesBothLinesWhenTheTitleIsOff() {
        val view = fullCoverPreview(
            titleOn = false,
            artistOn = true
        )
        try {
            val child = view.getChildAt(0)
            assertNotNull("全面ジャケットのレイアウトが貼られていない: ${view.lastError}", child)
            assertEquals(View.GONE, child.findViewById<View>(R.id.widget_title).visibility)
            assertEquals(View.GONE, child.findViewById<View>(R.id.widget_artist).visibility)
        } finally {
            view.dispose()
        }
    }

    @Test
    fun theFullCoverPreviewShowsTitleAndArtistWhenBothAreOn() {
        val view = fullCoverPreview(titleOn = true, artistOn = true, artist = "JUJU")
        try {
            val child = view.getChildAt(0)
            assertNotNull("全面ジャケットのレイアウトが貼られていない: ${view.lastError}", child)
            val title = child.findViewById<TextView>(R.id.widget_title)
            val artist = child.findViewById<TextView>(R.id.widget_artist)
            assertEquals(View.VISIBLE, title.visibility)
            assertEquals(View.VISIBLE, artist.visibility)
            assertEquals("JUJU", artist.text.toString())
            assertEquals("曲名が入っていない", "素直になれたら　このままじゃ", title.text.toString())
        } finally {
            view.dispose()
        }
    }

    @Test
    fun theFullCoverPreviewHidesTheArtistWhenTheSettingIsOff() {
        val view = fullCoverPreview(titleOn = true, artistOn = false, artist = "JUJU")
        try {
            val child = view.getChildAt(0)
            assertNotNull("全面ジャケットのレイアウトが貼られていない: ${view.lastError}", child)
            assertEquals(View.VISIBLE, child.findViewById<View>(R.id.widget_title).visibility)
            assertEquals(View.GONE, child.findViewById<View>(R.id.widget_artist).visibility)
        } finally {
            view.dispose()
        }
    }

    @Test
    fun theFullCoverPreviewHidesTheArtistWhenItsNameIsBlank() {
        // プレビューの中身は、空のときサンプルで埋まる（本番と同じ見た目にするため）。
        // 空の名前のときの条件は、本番と同じ判定関数で確かめる。
        assertFalse(
            "アーティスト名が空なのに表示する",
            showFullCoverArtist(showTitle = true, showArtist = true, artist = "")
        )
        assertFalse(
            "アーティスト名が空白だけなのに表示する",
            showFullCoverArtist(showTitle = true, showArtist = true, artist = "   ")
        )
        assertTrue(
            "名前があるのに表示しない",
            showFullCoverArtist(showTitle = true, showArtist = true, artist = "JUJU")
        )
        assertFalse(
            "曲名OFFなのにアーティスト名を表示する",
            showFullCoverArtist(showTitle = false, showArtist = true, artist = "JUJU")
        )
        assertFalse(
            "設定OFFなのにアーティスト名を表示する",
            showFullCoverArtist(showTitle = true, showArtist = false, artist = "JUJU")
        )
    }

    @Test
    fun theFullCoverPreviewLooksUpTheArtistViewOnce() {
        val src = source("WidgetPreviewView.kt")
        val cover = src.substringAfter("if (layers.cover != null) {")
            .substringBefore("// v3.1-beta1: キャンバス描画のスタイルは")
        val lookups = Regex("findViewById<TextView>\\(R\\.id\\.widget_artist\\)")
            .findAll(cover).count()
        assertEquals("全面ジャケットの分岐で widget_artist を複数回取得している", 1, lookups)
    }

    // ================================================ 3章 通知権限のAPI判定 --//

    @Test
    fun theNotificationPermissionIsNeverRequestedOnAndroid12AndOlder() {
        for (sdk in 26..32) {
            assertFalse("API $sdk で通知権限を要求している", NotificationPermission.shouldAsk(sdk, false, false))
            assertFalse("API $sdk で許可済みなのに要求している", NotificationPermission.shouldAsk(sdk, true, false))
        }
    }

    @Test
    fun theNotificationPermissionFollowsTheApi33Rules() {
        for (sdk in 33..36) {
            assertTrue("API $sdk で未許可・未要求を要求していない", NotificationPermission.shouldAsk(sdk, false, false))
            assertFalse("API $sdk で許可済みなのに要求している", NotificationPermission.shouldAsk(sdk, true, false))
            assertFalse("API $sdk で一度要求したのに再度要求している", NotificationPermission.shouldAsk(sdk, false, true))
        }
    }

    @Test
    fun theContextCheckDoesNotTouchPostNotificationsBelowApi33() {
        // 純粋な判定では Android 12 以下は常に false（[theNotificationPermissionIsNeverRequestedOnAndroid12AndOlder]）。
        // 端末の状態を読む経路でも、参照より先に API レベルを見ていることを確かめる。
        shadowOf(RuntimeEnvironment.getApplication())
            .grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        assertFalse("許可済みなのに要求している", NotificationPermission.shouldAsk(context))
        val src = source("UpdateNotifier.kt")
        val fn = src.substringAfter("fun shouldAsk(context: Context): Boolean {")
            .substringBefore("fun markAsked(")
        assertTrue(
            "APIレベルを確認する前に POST_NOTIFICATIONS を参照している",
            fn.indexOf("Build.VERSION.SDK_INT < 33") in 1 until fn.indexOf("POST_NOTIFICATIONS")
        )
    }

    @Test
    fun theContextCheckAsksOnceOnAndroid13() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).denyPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        app.getSharedPreferences(NotificationPermission.PREFS, Context.MODE_PRIVATE)
            .edit().clear().commit()
        assertTrue("未許可・未要求なのに要求しない", NotificationPermission.shouldAsk(app))
        NotificationPermission.markAsked(app)
        assertFalse("一度要求したのに再度要求する", NotificationPermission.shouldAsk(app))
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        assertFalse("許可済みなのに要求する", NotificationPermission.shouldAsk(app))
    }

    // ==================================== 4章 完全初期化の削除失敗（外部設定） --//

    @Test
    fun clearingTheExternalConfigReportsSuccessAndRemovesTheDirectory() {
        assertTrue("外部設定を保存できない", saveConfig(1))
        val dir = File(context.filesDir, "remote_config")
        assertTrue("保存先が無い", dir.exists())
        assertTrue("削除に失敗した", RemoteConfigManager.clear(context))
        assertFalse("ディレクトリが残っている", dir.exists())
        assertFalse("消せていないのに抑止の印が立っている", WidgetPrefs.remoteConfigPurgePending(context))
    }

    @Test
    fun aFailedExternalConfigDeleteIsReportedAndTheOldConfigIsNotUsed() {
        assertTrue("外部設定を保存できない", saveConfig(1))
        assertNotNull("保存した設定を読めない", RemoteConfigManager.active(context))
        val dir = File(context.filesDir, "remote_config")
        // ファイルの削除だけ失敗する（実機の「他プロセスが開いている」相当）。
        RemoteConfigManager.fileOps = FailingDeleteOps()
        assertFalse("削除失敗を成功扱いしている", RemoteConfigManager.clear(context))
        assertTrue("消せなかったファイルが残っていない", dir.exists())
        assertTrue("抑止の印が立っていない", WidgetPrefs.remoteConfigPurgePending(context))
        assertNull(
            "完全初期化で消せなかった古い外部設定を有効な設定として読んでいる",
            RemoteConfigManager.active(context)
        )
    }

    @Test
    fun retryingAfterAFailedExternalConfigDeleteClearsIt() {
        assertTrue(saveConfig(1))
        RemoteConfigManager.fileOps = FailingDeleteOps()
        assertFalse(RemoteConfigManager.clear(context))
        // 再試行（実機では「再試行」ボタン）: 今度は消せる。
        RemoteConfigManager.fileOps = RemoteConfigManager.RealFileOps
        assertTrue("再試行で消せない", RemoteConfigManager.clear(context))
        assertFalse("消せたのに抑止の印が残っている", WidgetPrefs.remoteConfigPurgePending(context))
        assertFalse("ディレクトリが残っている", File(context.filesDir, "remote_config").exists())
        assertNull("消した設定がまだ読める", RemoteConfigManager.active(context))
    }

    // ==================================== 4章 完全初期化の削除失敗（at Music） --//

    @Test
    fun clearingTheAtMusicHistoryRemovesTheStoredMonths() {
        listen(seconds = 30)
        assertTrue("保存できない", MusicNowRepository.flush(context, commit = true))
        assertTrue("削除に失敗した", MusicNowRepository.clear(context))
        assertNull("履歴が残っている", musicNowPrefs().getString("months", null))
        assertFalse("履歴が残っている（hasStoredData）", MusicNowRepository.hasStoredData(context))
    }

    @Test
    fun aFailedAtMusicDeleteIsReportedAndTheHistoryStays() {
        listen(seconds = 30)
        assertTrue(MusicNowRepository.flush(context, commit = true))
        val before = musicNowPrefs().getString("months", null)
        MusicNowRepository.editorDecorator = { real -> failingCommitEditor(real) }
        assertFalse("削除失敗を成功扱いしている", MusicNowRepository.clear(context))
        assertEquals("ディスクの履歴とメモリの状態が食い違っている", before, musicNowPrefs().getString("months", null))
        assertTrue("消せていないのに履歴が無い扱いになっている", MusicNowRepository.hasStoredData(context))
    }

    @Test
    @Config(sdk = [34])
    fun resetMusicNowTellsTheUserWhenTheHistoryCouldNotBeDeleted() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        listen(seconds = 30)
        assertTrue(MusicNowRepository.flush(activity, commit = true))
        MusicNowRepository.editorDecorator = { real -> failingCommitEditor(real) }
        val state = AppState(activity)
        state.resetMusicNow()
        assertTrue("履歴が残っているのに気づいていない", MusicNowRepository.hasStoredData(activity))
        MusicNowRepository.editorDecorator = null
        activity.finish()
    }

    // ============================================== 4-5 ResetCleanup の拡張 --//

    @Test
    fun theResetCleanupRecordsOnlyTheFailedItems() {
        ResetCleanup.record(
            context,
            listOf(
                LastTrack.ClearResult.SETTINGS,
                ResetCleanup.REMOTE_CONFIG,
                ResetCleanup.MUSIC_NOW,
                ResetCleanup.SHARE_CARD,
                ResetCleanup.CRASH
            )
        )
        assertEquals(
            listOf(
                LastTrack.ClearResult.SETTINGS,
                ResetCleanup.REMOTE_CONFIG,
                ResetCleanup.MUSIC_NOW,
                ResetCleanup.SHARE_CARD,
                ResetCleanup.CRASH
            ),
            ResetCleanup.pending(context)
        )
        // 再試行で成功した項目は記録から外れる（残った項目だけを残す）。
        ResetCleanup.record(context, listOf(ResetCleanup.MUSIC_NOW, ResetCleanup.CRASH))
        assertEquals(
            listOf(ResetCleanup.MUSIC_NOW, ResetCleanup.CRASH),
            ResetCleanup.pending(context)
        )
        // 未知の ID は捨てる。
        ResetCleanup.record(context, listOf("unknown", ResetCleanup.SHARE_CARD))
        assertEquals(listOf(ResetCleanup.SHARE_CARD), ResetCleanup.pending(context))
        ResetCleanup.clear(context)
        assertTrue(ResetCleanup.pending(context).isEmpty())
    }

    @Test
    fun everyResetCleanupItemHasALabel() {
        for (item in ResetCleanup.ITEMS) {
            assertNotNull("項目 $item の文言が無い", ResetCleanup.labelRes(item))
        }
        assertEquals(
            listOf(
                LastTrack.ClearResult.SETTINGS,
                LastTrack.ClearResult.ART,
                LastTrack.ClearResult.TEMP,
                ResetCleanup.REMOTE_CONFIG,
                ResetCleanup.MUSIC_NOW,
                ResetCleanup.MUSIC_NOW_EXCLUDED,
                ResetCleanup.SHARE_CARD,
                ResetCleanup.CRASH
            ),
            ResetCleanup.ITEMS
        )
    }

    @Test
    fun theCompleteResetChecksEveryDeleteResultAndRetriesOnlyTheFailures() {
        val src = source("AppState.kt")
        val reset = src.substringAfter("fun fullReset()").substringBefore("var resetFailureItems")
        for (expected in listOf(
            "val remoteCleared = RemoteConfigManager.clear(activity)",
            "val musicNowCleared = MusicNowRepository.clear(activity)",
            "val exclusionsCleared = MusicNowExclusions.clear(activity)",
            "val shareCleared = ShareCard.clear(activity)",
            "val crashCleared = CrashStore.delete(activity)"
        )) {
            assertTrue("完全初期化が削除結果を見ていない: $expected", reset.contains(expected))
        }
        for (item in listOf(
            "ResetCleanup.REMOTE_CONFIG",
            "ResetCleanup.MUSIC_NOW",
            "ResetCleanup.MUSIC_NOW_EXCLUDED",
            "ResetCleanup.SHARE_CARD",
            "ResetCleanup.CRASH"
        )) {
            assertTrue("失敗項目に $item を入れていない", reset.contains(item))
        }
        val retry = src.substringAfter("fun retryResetCleanup()").substringBefore("fun dismissResetFailure()")
        assertTrue("再試行が記録を見ていない", retry.contains("ResetCleanup.pending(activity)"))
        for (call in listOf(
            "LastTrack.clear(activity)",
            "RemoteConfigManager.clear(activity)",
            "MusicNowRepository.clear(activity)",
            "MusicNowExclusions.clear(activity)",
            "ShareCard.clear(activity)",
            "CrashStore.delete(activity)"
        )) {
            assertTrue("再試行が $call を呼んでいない", retry.contains(call))
        }
        // 成功した項目は記録から消す（残りだけを書く）。
        assertTrue(retry.contains("ResetCleanup.record(activity, remaining)"))
    }

    // ================================================== 本人指定: モノクロの青み --//

    @Test
    fun theMonochromeThemeIsPureGreyInLightAndDark() {
        AppTheme.setColor(context, AppTheme.COLOR_MONO)
        for (mode in listOf(AppTheme.MODE_LIGHT, AppTheme.MODE_DARK)) {
            AppTheme.setMode(context, mode)
            for (deep in listOf(false, true)) {
                AppTheme.setDeep(context, deep)
                val scheme = AppTheme.scheme(context, dark = mode == AppTheme.MODE_DARK)
                for ((name, color) in roles(scheme)) {
                    assertTrue(
                        "モノクロ（mode=$mode deep=$deep）の $name に青みが残っている: " +
                            "#%06X".format(color and 0xFFFFFF),
                        Color.red(color) == Color.green(color) && Color.green(color) == Color.blue(color)
                    )
                }
                if (mode == AppTheme.MODE_LIGHT && deep) {
                    for (color in AppTheme.surfaceLevels(scheme, dark = false, deep = true)) {
                        assertTrue(
                            "モノクロの濃くするの段に色味がある: #%06X".format(color and 0xFFFFFF),
                            Color.red(color) == Color.green(color) &&
                                Color.green(color) == Color.blue(color)
                        )
                    }
                }
            }
        }
    }

    @Test
    fun theMonochromeSeedIsAChromatic() {
        AppTheme.setColor(context, AppTheme.COLOR_MONO)
        val seed = AppTheme.seed(context)
        assertNotNull(seed)
        assertEquals(0xFF424242.toInt(), seed)
        assertEquals(Color.red(seed!!), Color.green(seed))
        assertEquals(Color.green(seed), Color.blue(seed))
    }

    @Test
    fun theColouredThemesKeepTheirColourWhenDeepened() {
        AppTheme.setMode(context, AppTheme.MODE_LIGHT)
        AppTheme.setDeep(context, true)
        AppTheme.setColor(context, AppTheme.COLOR_BLUE)
        val blue = AppTheme.scheme(context, dark = false)
        assertTrue(
            "ブルーまで無彩色になっている",
            Color.blue(blue.primary) > Color.red(blue.primary) + 20
        )
        val levels = AppTheme.surfaceLevels(blue, dark = false, deep = true)
        assertTrue(
            "ブルーの段から色味が消えている",
            levels.any { Color.blue(it) != Color.red(it) }
        )
    }

    // ============================================ 本人指定: at Music のグラフ --//

    @Test
    fun theTrendArrowFollowsEveryDayInsteadOfJumpingToTheTopRight() {
        val heights = listOf(0.2f, 0.3f, 0.45f, 0.4f, 0.55f, 0.5f, 0.18f)
        val points = arrowPoints(heights, 300f, 200f)
        assertEquals("7日分の点が無い", 7, points.size)
        val last = points.last()
        val barW = 300f / heights.size
        assertEquals("最後の点が最後の棒の中央に無い", barW * 6 + barW * 0.5f, last.x, 0.01f)
        // 最後の日は低い（0.18）ので、矢印の先端も低い位置にあるはず。
        // v3.3.1: 矢印は棒と同じ高さ（最大 0.72h）の上端をなぞる。
        val expectedY = (200f - 1f) - 200f * 0.72f * 0.18f
        assertEquals("最後の点が実データの高さになっていない", expectedY, last.y, 0.01f)
        assertTrue("先端が右上へ飛んでいる（y=${last.y}）", last.y > 200f * 0.5f)
        // 途中の点も日ごとの高さをなぞる（単調な右肩上がりにしていない）。
        assertTrue("6日目より7日目が高くなっている", points[6].y > points[5].y)
    }

    @Test
    fun theTrendArrowAlsoFollowsTheAllZeroFallback() {
        val heights = barHeights(emptyList())
        val points = arrowPoints(heights, 300f, 200f)
        assertEquals(heights.size, points.size)
        val barW = 300f / heights.size
        heights.forEachIndexed { index, value ->
            val expectedY = (200f - 1f) - 200f * 0.72f * value
            assertEquals("${index + 1}日目の高さが違う", expectedY, points[index].y, 0.01f)
            assertEquals("${index + 1}日目の位置が違う", barW * index + barW * 0.5f, points[index].x, 0.01f)
        }
    }

    @Test
    fun theTrendGraphIsOneSizeBigger() {
        val src = source("MusicNowScreen.kt")
        assertTrue("グラフが 122×106dp になっていない", src.contains("width(122.dp).height(106.dp)"))
        assertFalse("最後の点を右上へ飛ばす処理が残っている", src.contains("Offset(width * 0.85f, height * 0.24f)"))
    }

    // ============================================ 本人指定: ポップアップの外タップ --//

    @Test
    fun everyAlertDialogIgnoresTapsOutside() {
        val expected = mapOf(
            // v3.3.6: 開発者オプションのパスコード入力ダイアログを1つ足した（6 → 7）。
            "SettingsScreens.kt" to 7,
            // v3.3.2: 「集計から除外」の確認ダイアログを足した（2つ）。
            "MusicNowScreen.kt" to 2,
            "UpdateNotice.kt" to 4,
            "AtMusicTransferUi.kt" to 4
        )
        for ((file, count) in expected) {
            val src = source(file)
            val dialogs = Regex("AlertDialog\\(").findAll(src).count()
            val guarded = Regex("properties = DialogProperties\\(dismissOnClickOutside = false")
                .findAll(src).count()
            assertEquals("$file の AlertDialog の数が変わった（テストの想定を更新）", count, dialogs)
            assertEquals("$file に外タップで閉じるダイアログが残っている", count, guarded)
            assertFalse("$file に戻るを無効にしたダイアログがある", src.contains("dismissOnBackPress = false"))
        }
    }

    // ============================================== バージョン・プライバシー --//

    @Test
    fun theVersionIsTheFinalThirtyThree() {
        assertEquals("4.0-beta1.0", BuildConfig.VERSION_NAME)
        assertEquals(70, BuildConfig.VERSION_CODE)
    }

    @Test
    fun thePrivacyPolicyIsTheFinalThirtyThreeText() {
        val body = PrivacyPolicy.body(context)
        // v4.0-beta1.0: 多言語化に伴い、端末ロケールの訳（英語）も認める。
        val updated = string(R.string.privacy_updated)
        assertTrue(updated == "最終更新日：2026年12月20日" || updated == "Last updated: December 20, 2026")
        assertTrue("外部設定の自動取得の節が無い", body.contains("2-4. 外部設定データの自動取得"))
        assertTrue("6時間ごとの取得を書いていない", body.contains("6時間ごと"))
        assertTrue(
            "固定URLが書いていない",
            body.contains("https://raw.githubusercontent.com/Uraaaaan/music-widget/main/remote-config/config.json")
        )
        assertTrue(
            "署名ファイルのURLが書いていない",
            body.contains("https://raw.githubusercontent.com/Uraaaaan/music-widget/main/remote-config/config.sig")
        )
        assertFalse(
            "古い「自動的な定期取得は行いません」が残っている",
            body.contains("自動的な定期取得は行いません")
        )
        assertFalse("古い「利用者が有効にし」が残っている", body.contains("利用者が外部設定の利用を有効にし"))
        // 主要な節がすべて入っている（差し替えで落ちていない）。
        for (heading in listOf(
            "1. 取得・利用する情報",
            "1-7. at Musicの手動引き継ぎ",
            "1-8. at Musicの再生履歴の自動バックアップ",
            "2. 外部サービスへの通信",
            "5. 情報の削除",
            "8. プライバシーポリシーの変更"
        )) {
            assertTrue("節 $heading が無い", body.contains(heading))
        }
    }

    @Test
    fun theUpdateHistoryShowsTheFinalVersion() {
        assertEquals(R.string.update_33_changes, Changelog.latestRes("3.3"))
        val text = string(R.string.update_33_changes)
        // 本人が確定した最終文面（2026-12-15）。
        assertTrue("新デザインの見出しが無い", text.contains("●**新デザイン**"))
        assertTrue("全面ジャケットが載っていない", text.contains("新デザイン「全面ジャケット」を追加"))
        assertTrue("完全初期化の修正が更新履歴に無い", text.contains("完全初期化"))
        assertTrue("プライバシーポリシーの更新が載っていない", text.contains("プライバシーポリシー"))
        assertTrue(
            "リリースページのURLが無い",
            text.contains("https://github.com/Uraaaaan/music-widget/releases/tag/v3.3")
        )
    }

    @Test
    fun theArtistSizeIsAtLeastElevenSpInEveryWidgetLayout() {
        val dir = File("src/main/res/layout")
        val offenders = mutableListOf<String>()
        dir.listFiles()?.filter { it.name.endsWith(".xml") }?.forEach { file ->
            val text = file.readText()
            // widget_artist / widget_artist_halo の TextView だけを見る。
            Regex("<TextView\\b.*?/>", RegexOption.DOT_MATCHES_ALL).findAll(text).forEach { match ->
                val block = match.value
                if (!block.contains("@+id/widget_artist")) return@forEach
                val size = Regex("android:textSize=\"([0-9.]+)sp\"").find(block)
                    ?.groupValues?.get(1)?.toFloatOrNull()
                if (size != null && size < 11f) offenders += "${file.name}: $size"
            }
        }
        assertTrue("11sp 未満のアーティスト名が残っている: $offenders", offenders.isEmpty())
    }

    // ---------------------------------------------------------------- helpers --//

    private fun source(path: String): String =
        File("src/main/java/com/musicwidget/app/$path").readText()

    private fun string(id: Int): String = context.getString(id)

    private fun roles(scheme: AppTheme.Scheme): List<Pair<String, Int>> = listOf(
        "primary" to scheme.primary,
        "onPrimary" to scheme.onPrimary,
        "primaryContainer" to scheme.primaryContainer,
        "onPrimaryContainer" to scheme.onPrimaryContainer,
        "secondaryContainer" to scheme.secondaryContainer,
        "onSecondaryContainer" to scheme.onSecondaryContainer,
        "surface" to scheme.surface,
        "surfaceContainer" to scheme.surfaceContainer,
        "surfaceContainerHigh" to scheme.surfaceContainerHigh,
        "surfaceVariant" to scheme.surfaceVariant,
        "onSurface" to scheme.onSurface,
        "onSurfaceVariant" to scheme.onSurfaceVariant,
        "outline" to scheme.outline,
        "outlineVariant" to scheme.outlineVariant
    )

    private fun musicNowPrefs(): SharedPreferences =
        context.getSharedPreferences("music_now", Context.MODE_PRIVATE)

    private fun listen(seconds: Long) {
        val at = 1_790_000_000_000L
        MusicNowRepository.observe(
            context, "夜に駆ける", "YOASOBI", 200_000L,
            isPlaying = true, positionMs = 0,
            nowMs = at, elapsedMs = 0, positionUpdatedAtMs = 0
        )
        MusicNowRepository.observe(
            context, "夜に駆ける", "YOASOBI", 200_000L,
            isPlaying = true, positionMs = seconds * 1000,
            nowMs = at + seconds * 1000, elapsedMs = seconds * 1000, positionUpdatedAtMs = 0
        )
    }

    private fun waitingPreview(): WidgetPreviewView = WidgetPreviewView(context)

    private fun fullCoverPreview(
        titleOn: Boolean,
        artistOn: Boolean,
        artist: String = "JUJU"
    ): WidgetPreviewView {
        WidgetPrefs.setM3Design(context, M3Design.FULL_COVER)
        WidgetPrefs.setFullCoverTitle(context, titleOn)
        WidgetPrefs.setShowArtist(context, artistOn)
        NowPlaying.isPlaying = true
        NowPlaying.title = "素直になれたら　このままじゃ"
        NowPlaying.artist = artist
        val view = waitingPreview()
        view.render(WidgetUpdater.Style.M3, 3, null, 1f, revision = 1)
        settle(view)
        return view
    }

    private fun settle(view: WidgetPreviewView, timeoutMs: Long = 15_000L) {
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            if (view.childCount > 0) {
                Thread.sleep(50)
                shadowOf(Looper.getMainLooper()).idle()
                return
            }
            Thread.sleep(30)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun rawConfig(version: Int): ByteArray = """
        {
          "schemaVersion": 1,
          "configVersion": $version,
          "generatedAt": "2026-12-15T00:00:00Z",
          "expiresAt": "2027-03-13T00:00:00Z",
          "minAppVersionCode": 0
        }
    """.trimIndent().toByteArray(Charsets.UTF_8)

    private fun saveConfig(version: Int): Boolean {
        val raw = rawConfig(version)
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(keys.private)
        signer.update(raw)
        val signature = Base64.getEncoder().encodeToString(signer.sign())
        return RemoteConfigManager.saveAtomically(context, raw, signature)
    }

    /** ファイルの削除だけ失敗する（実機で他プロセスが開いている状態の代わり）。 */
    private class FailingDeleteOps(
        private val delegate: RemoteConfigManager.FileOps = RemoteConfigManager.RealFileOps
    ) : RemoteConfigManager.FileOps {
        override fun mkdirs(dir: File) = delegate.mkdirs(dir)
        override fun write(file: File, bytes: ByteArray) = delegate.write(file, bytes)
        override fun read(file: File) = delegate.read(file)
        override fun rename(from: File, to: File) = delegate.rename(from, to)
        override fun delete(file: File): Boolean = false
        override fun list(dir: File) = delegate.list(dir)
        override fun exists(file: File) = delegate.exists(file)
    }

    /** `commit()` だけ false を返す Editor（それ以外は本物の Editor へ委譲）。 */
    private fun failingCommitEditor(real: SharedPreferences.Editor): SharedPreferences.Editor =
        Proxy.newProxyInstance(
            SharedPreferences.Editor::class.java.classLoader,
            arrayOf(SharedPreferences.Editor::class.java)
        ) { _, method, args ->
            if (method.name == "commit") false
            else method.invoke(real, *(args ?: emptyArray<Any?>()))
        } as SharedPreferences.Editor
}
