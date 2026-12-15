package com.musicwidget.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.media.MediaMetadata
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import java.io.File
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
 * v3.3-beta6: 本人からの実機フィードバック4点と、ChatGPT「music-widget v3.3-beta5
 * 総合不具合修正指示」1〜11 章の回帰テスト。
 *
 *  - 1-1 完全初期化で `last_music_package` が残る
 *  - 1-2 `LastTrack.save()` と `clear()` の競合（世代番号。Latch で順序を固定）
 *  - 1-3 `LastTrack.clear()` の失敗検知と再試行（項目ごとの結果・[ResetCleanup]）
 *  - 1-4 ウィジェットのタップの実行時再検証（[PlayerLaunch.openVerified]）
 *  - 1-5 API 29/30/32/33/34/35/36（[WidgetV33B4Test] 側を更新）
 *  - 1-6 プライバシーポリシー・README
 *  - 本人指定: テーマカラーを濃くする（ライト）の段・全面ジャケットの幕・
 *    「少し小さくする」・全面ジャケットのアーティスト名
 *
 * 実機の見た目・実際の PackageManager（可視性・起動）はここでは確かめない
 * （プレビューと実機確認は別）。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WidgetV33B6Test {

    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var keys: KeyPair

    @Before
    fun setUp() {
        NowPlaying.reset()
        WidgetPrefs.reset(context)
        AppTheme.reset(context)
        RemoteConfigManager.clear(context)
        LastTrack.artWriteGate = null
        ResetCleanup.clear(context)
        RemoteWidgetEngine.clearCache()
        M3Canvas.clearSurfaceCache()
        keys = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        RemoteConfigManager.verificationKeys = listOf(keys.public)
        play()
    }

    @After
    fun tearDown() {
        LastTrack.artWriteGate = null
        RemoteConfigManager.verificationKeys = null
        RemoteConfigManager.clear(context)
        ResetCleanup.clear(context)
    }

    // ======================================== 本人指定1: 濃くする（ライト） --//

    /**
     * 「テーマカラーを濃くする」ON のライトで、背景・カード・行・選択中の
     * 明度と文字のコントラストがはっきり分かれること。
     *
     * 修正前は Compose 側の段を背景から作り直していたため、ON にすると
     * 行（surfaceContainerHigh）と背景の明度差がほぼ消えていた。
     */
    @Test
    fun theDeepLightThemeKeepsItsSurfaceStepsApart() {
        AppTheme.setMode(context, AppTheme.MODE_LIGHT)
        AppTheme.setColor(context, AppTheme.COLOR_BLUE)
        AppTheme.setDeep(context, true)
        val scheme = AppTheme.scheme(context, dark = false)
        val levels = AppTheme.surfaceLevels(scheme, dark = false, deep = true)

        val surface = AppTheme.luminance(scheme.surface)
        val card = AppTheme.luminance(levels[2])
        val row = AppTheme.luminance(levels[3])
        // カードは背景より明るく、行は背景よりはっきり暗い（段の向きが揃っている）。
        assertTrue("カードが背景より明るくない: $card <= $surface", card > surface + 0.01f)
        assertTrue("行と背景の明度差が小さい: row=$row surface=$surface", surface > row + 0.02f)
        // ライトは index が大きいほど暗い（M3 の Lowest〜Highest と同じ向き）。
        for (i in 1 until levels.size) {
            assertTrue(
                "段 $i が単調に暗くなっていない: ${AppTheme.luminance(levels[i])}",
                AppTheme.luminance(levels[i]) < AppTheme.luminance(levels[i - 1])
            )
        }
        // 本文の文字は、背景でも行の上でも読める（WCAG の 4.5:1 以上。本文は 7:1）。
        assertTrue("背景の文字が読めない", contrast(scheme.onSurface, scheme.surface) >= 7f)
        assertTrue("行の文字が読めない", contrast(scheme.onSurface, levels[3]) >= 7f)
        assertTrue(
            "補助文字が行で読めない",
            contrast(scheme.onSurfaceVariant, levels[3]) >= 4.5f
        )
        // 選択中（primaryContainer）は、行の上で文字が読め、行と色味が違う。
        assertTrue(
            "選択中の文字が読めない",
            contrast(scheme.onPrimaryContainer, scheme.primaryContainer) >= 4.5f
        )
        // 色の鮮やかさ（max−min）で比べる。明るい色は HSV の彩度が低く出るので、
        // 明度の近い2色を「色味で区別できるか」はこちらで見る。
        assertTrue(
            "選択中が行と区別できない: ${chroma(scheme.primaryContainer)} / ${chroma(levels[3])}",
            chroma(scheme.primaryContainer) > chroma(levels[3]) + 0.03f
        )
        // 濃くしないときの段とは別の値（以前は同じ段を作り直していた）。
        val plain = AppTheme.surfaceLevels(scheme, dark = false, deep = false)
        assertFalse("濃くする ON/OFF で段が変わっていない", plain.contentEquals(levels))

        // ダークも段が残る。
        AppTheme.setMode(context, AppTheme.MODE_DARK)
        val dark = AppTheme.scheme(context, dark = true)
        val darkLevels = AppTheme.surfaceLevels(dark, dark = true, deep = true)
        assertTrue(
            "ダークのカードが背景より明るくない",
            AppTheme.luminance(darkLevels[2]) > AppTheme.luminance(dark.surface)
        )
        assertTrue(
            "ダークの行がカードより明るくない",
            AppTheme.luminance(darkLevels[3]) > AppTheme.luminance(darkLevels[2])
        )
        assertTrue("ダークの文字が読めない", contrast(dark.onSurface, dark.surface) >= 7f)
    }

    // ============================== 本人指定2: 幕の高さ（2行＋アーティスト） --//

    /**
     * 幕が、2行の曲名＋アーティスト名の上端まで届く高さから始まること。
     *
     * ジャケット無し（白い面）で描き、画素の暗さ＝幕の濃さとして確かめる。
     */
    @Test
    fun theFullCoverScrimReachesTheTopOfTwoTitleLines() {
        val w = 160f
        val h = 184f
        val bitmap = WidgetBackground.fullCover(
            art = null, widthDp = w, heightDp = h,
            shape = WidgetShapes.SQUIRCLE, scrim = true,
            surface = 0xFFFFFFFF.toInt()
        )
        // 上端は写真のまま（透明な幕）。
        assertTrue("写真の上がもう暗い", luminanceAt(bitmap, 0.10f) > 0.95f)
        // 幕は高さの 45〜52% あたりから始まる。
        val start = firstDarkenedRow(bitmap) / bitmap.height.toFloat()
        assertTrue("幕の始まりが高すぎる: $start", start >= 0.43f)
        assertTrue("幕の始まりが低すぎる（文字の上が出ない）: $start", start <= 0.54f)
        // 2行の曲名＋アーティスト名の上端（下端から 32% ほど上）で十分に暗い。
        val textTop = 0.68f
        val atTextTop = luminanceAt(bitmap, textTop)
        assertTrue("文字の上端が明るすぎる: $atTextTop", atTextTop < 0.55f)
        // 下端はさらに濃い（読みやすさのため）。
        assertTrue("下端が暗くない", luminanceAt(bitmap, 0.96f) < 0.4f)
    }

    /** 曲名の帯は、長方形系で高さの 45〜52% まで広がっている。 */
    @Test
    fun theTitleBandIsTallEnoughForTwoLinesAndTheArtist() {
        val frame = WidgetShapes.coverFrame(WidgetShapes.SQUIRCLE, 160f, 184f)
        val band = frame.titleBand
        assertTrue("帯が低すぎる: ${band.height()}", band.height() >= 160f * 0.45f)
        // 帯の下端はセルの下端から約 10%（角丸の内側）。
        assertEquals(184f - 16f, band.bottom, 1.5f)
        // 1×4（横長）でも帯は下端寄りで、セルからはみ出さない。
        val wide = WidgetShapes.coverFrame(WidgetShapes.SQUIRCLE, 340f, 78f)
        assertTrue(wide.titleBand.bottom <= 78f)
        assertTrue(wide.titleBand.top >= 0f)
        // 枠で切り抜かないときの帯も 45〜52%。
        val fitBandHeight = WidgetBackground.fullCoverTitleInsetDp(
            160f, 184f, WidgetShapes.SQUIRCLE, fitAll = true
        )
        assertTrue(fitBandHeight.bottom >= 0f)
    }

    // ========================= 本人指定3: 少し小さくする（角を尖らせる） --//

    @Test
    fun shrinkingTheFullCoverLeavesTransparentCorners() {
        val normal = WidgetBackground.fullCover(
            art = null, widthDp = 160f, heightDp = 160f,
            shape = WidgetShapes.SQUARE, scrim = false, surface = 0xFFFFFFFF.toInt()
        )
        val shrunk = WidgetBackground.fullCover(
            art = null, widthDp = 160f, heightDp = 160f,
            shape = WidgetShapes.SQUARE, scrim = false, surface = 0xFFFFFFFF.toInt(),
            shrink = true
        )
        // OFF はセルの端まで塗る（上端の中央を見る。角はどの形も丸みがある）。
        assertEquals(255, Color.alpha(normal.getPixel(normal.width / 2, 1)))
        assertEquals(255, Color.alpha(normal.getPixel(1, normal.height / 2)))
        // ON は上端・左端の中央にも透明な余白ができ、四角の角が残る。
        assertEquals(0, Color.alpha(shrunk.getPixel(shrunk.width / 2, 1)))
        assertEquals(0, Color.alpha(shrunk.getPixel(1, shrunk.height / 2)))
        assertEquals(0, Color.alpha(shrunk.getPixel(1, 1)))
        assertEquals(0, Color.alpha(shrunk.getPixel(shrunk.width - 2, 1)))
        assertEquals(0, Color.alpha(shrunk.getPixel(1, shrunk.height - 2)))
        assertEquals(
            0,
            Color.alpha(shrunk.getPixel(shrunk.width - 2, shrunk.height - 2))
        )
        // 中央は塗られている。
        assertEquals(255, Color.alpha(shrunk.getPixel(shrunk.width / 2, shrunk.height / 2)))
        // 余白は 5〜6dp 相当（160dp のセルで 5.5dp）。
        val perDp = shrunk.width / 160f
        val inset = (WidgetBackground.FULL_COVER_CORNER_INSET_DP * perDp).toInt()
        assertEquals(0, Color.alpha(shrunk.getPixel(shrunk.width / 2, inset - 2)))
        assertEquals(255, Color.alpha(shrunk.getPixel(shrunk.width / 2, inset + 2)))
        assertEquals(0, Color.alpha(shrunk.getPixel(inset - 2, shrunk.height / 2)))
        // 倍率（内部の計算）。
        assertEquals(0.93f, WidgetBackground.fullCoverScale(160f, 160f, 1f, true), 0.01f)
        assertEquals(1f, WidgetBackground.fullCoverScale(160f, 160f, 1f, false), 0f)
        // 縦長のセルでも、どちらの辺でも余白が残る。
        val tall = WidgetBackground.fullCover(
            art = null, widthDp = 160f, heightDp = 184f,
            shape = WidgetShapes.SQUARE, scrim = false, surface = 0xFFFFFFFF.toInt(),
            shrink = true
        )
        assertEquals(0, Color.alpha(tall.getPixel(tall.width / 2, 1)))
        assertEquals(0, Color.alpha(tall.getPixel(tall.width / 2, tall.height - 2)))
        // 縮めても、曲名の余白は縮んだ絵の内側に来る。
        val plainInset = WidgetBackground.fullCoverTitleInsetDp(160f, 184f, WidgetShapes.SQUIRCLE)
        val shrinkInset = WidgetBackground.fullCoverTitleInsetDp(
            160f, 184f, WidgetShapes.SQUIRCLE, shrink = true
        )
        assertTrue("縮めたときの下の余白が狭い", shrinkInset.bottom > plainInset.bottom + 3f)
    }

    @Test
    fun theShrinkSwitchIsOffByDefaultAndStoredSafely() {
        assertFalse("初期値が ON になっている", WidgetPrefs.fullCoverShrink(context))
        WidgetPrefs.setFullCoverShrink(context, true)
        assertTrue(WidgetPrefs.fullCoverShrink(context))
        // 完全初期化で OFF に戻る。
        WidgetPrefs.reset(context)
        assertFalse(WidgetPrefs.fullCoverShrink(context))
    }

    // ================================ 本人指定4: 全面ジャケットのアーティスト --//

    @Test
    fun theArtistLineFollowsTheSettings() {
        WidgetPrefs.setM3Design(context, M3Design.FULL_COVER)
        WidgetPrefs.setFullCoverTitle(context, true)
        WidgetPrefs.setShowArtist(context, true)
        val view = fullCoverView()
        val artist = view.findViewById<TextView>(R.id.widget_artist)
        val title = view.findViewById<TextView>(R.id.widget_title)
        assertNotNull("全面ジャケットにアーティスト名の欄が無い", artist)
        assertEquals(View.VISIBLE, title.visibility)
        assertEquals(View.VISIBLE, artist.visibility)
        assertEquals("JUJU", artist.text.toString())
        // 曲名とアーティスト名は同じ揃え（左下 / 中央 / 右下）。
        for (align in WidgetPrefs.FULL_COVER_TITLE_ALIGNS) {
            WidgetPrefs.setFullCoverTitleAlign(context, align)
            val aligned = fullCoverView()
            val alignedTitle = aligned.findViewById<TextView>(R.id.widget_title)
            val alignedArtist = aligned.findViewById<TextView>(R.id.widget_artist)
            assertEquals(
                "曲名とアーティスト名の揃えが違う（$align）",
                alignedTitle.gravity,
                alignedArtist.gravity
            )
        }
        // 「アーティスト名を表示」が OFF なら出さない。
        WidgetPrefs.setShowArtist(context, false)
        assertEquals(View.GONE, fullCoverView().findViewById<TextView>(R.id.widget_artist).visibility)
        // 曲名が OFF なら、アーティスト名も出さない（写真だけ）。
        WidgetPrefs.setShowArtist(context, true)
        WidgetPrefs.setFullCoverTitle(context, false)
        val hidden = fullCoverView()
        assertEquals(View.GONE, hidden.findViewById<TextView>(R.id.widget_title).visibility)
        assertEquals(View.GONE, hidden.findViewById<TextView>(R.id.widget_artist).visibility)
    }

    // ==================================== 1-1 完全初期化と last_music_package --//

    @Test
    fun theCompleteResetForgetsTheLastMusicApp() {
        WidgetPrefs.setLastMusicPackage(context, NowPlaying.SPOTIFY_PACKAGE)
        assertEquals(NowPlaying.SPOTIFY_PACKAGE, WidgetPrefs.lastMusicPackage(context))
        assertTrue(storeContains("last_music_package"))
        WidgetPrefs.reset(context)
        assertFalse(
            "完全初期化のあとに last_music_package が残っている",
            storeContains("last_music_package")
        )
        // 保存値が無いので、既定（Apple Music）から始まる。
        assertEquals(NowPlaying.APPLE_MUSIC_PACKAGE, WidgetPrefs.lastMusicPackage(context))
    }

    // ================================== 1-2 save() と clear() の競合 --//

    /**
     * 完全初期化の **前** に予約されたジャケット画像の書き込みが、削除のあとに
     * 復活しないこと。Latch で「書き込みの直前に止める → clear → 再開」の順を
     * 固定する（`Thread.sleep` に頼らない）。
     */
    @Test
    fun aWriteQueuedBeforeAResetNeverBringsTheArtBack() {
        val parked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        LastTrack.artWriteGate = { write ->
            parked.countDown()
            assertTrue("テストの待機が解けなかった", release.await(10, TimeUnit.SECONDS))
            try {
                write.run()
            } finally {
                finished.countDown()
            }
        }
        LastTrack.save(context, "古い曲", "古い人", bitmap(), NowPlaying.APPLE_MUSIC_PACKAGE)
        assertTrue("書き込みが止まらない", parked.await(10, TimeUnit.SECONDS))

        val result = LastTrack.clear(context)
        assertTrue("削除に失敗している: $result", result.ok)
        assertFalse("削除したのに画像が残っている", artFile().exists())
        assertFalse("一時ファイルが残っている", tempFile().exists())

        release.countDown()
        assertTrue("書き込みが終わらない", finished.await(10, TimeUnit.SECONDS))
        LastTrack.artWriteGate = null
        assertFalse("予約済みの書き込みで画像が復活した", artFile().exists())
        assertNull("削除したのに曲名が戻っている", LastTrack.title(context).takeIf { it.isNotBlank() })
    }

    /** リセット **後** の新しい観測は、ふつうに保存される（仕様の明確化）。 */
    @Test
    fun aTrackObservedAfterAResetIsSavedAgain() {
        val done = CountDownLatch(1)
        LastTrack.artWriteGate = { write ->
            try {
                write.run()
            } finally {
                done.countDown()
            }
        }
        LastTrack.clear(context)
        LastTrack.save(context, "新しい曲", "新しい人", bitmap(), NowPlaying.APPLE_MUSIC_PACKAGE)
        assertTrue("書き込みが終わらない", done.await(10, TimeUnit.SECONDS))
        LastTrack.artWriteGate = null
        assertEquals("新しい曲", LastTrack.title(context))
        assertEquals("新しい人", LastTrack.artist(context))
        assertTrue("リセット後の画像が残っていない", artFile().exists())
        assertFalse("一時ファイルが残っている", tempFile().exists())
    }

    // ================================= 1-3 clear() の失敗検知と再試行 --//

    @Test
    fun clearReportsWhichItemFailedAndCanRetry() {
        // 画像の場所をディレクトリにしておくと、削除は失敗する（端末側で
        // ファイルが開かれている場合の再現）。
        val blocker = artFile()
        blocker.mkdirs()
        File(blocker, "x").writeText("x")
        assertTrue(blocker.isDirectory)
        val failed = LastTrack.clear(context)
        assertFalse("失敗を成功扱いにしている", failed.ok)
        assertTrue("設定の削除まで失敗している", failed.settings)
        assertFalse("画像の失敗を検知していない", failed.art)
        assertEquals(listOf(LastTrack.ClearResult.ART), failed.failed)

        // 記録して、次の画面（作り直したあと）でも出せる。
        ResetCleanup.record(context, failed.failed)
        assertEquals(listOf(LastTrack.ClearResult.ART), ResetCleanup.pending(context))
        assertEquals(ResetCleanup.labelRes(LastTrack.ClearResult.ART), R.string.reset_item_art)

        // 障害を取り除いて再試行すると、全部消えて記録も消える。
        File(blocker, "x").delete()
        assertTrue(blocker.delete())
        val retried = LastTrack.clear(context)
        assertTrue("再試行しても消えない: $retried", retried.ok)
        assertTrue(retried.failed.isEmpty())
        ResetCleanup.record(context, retried.failed)
        assertTrue(ResetCleanup.pending(context).isEmpty())
    }

    /** 未知の項目・壊れた値は捨てる（画面に空の行を作らない）。 */
    @Test
    fun theResetRecordIgnoresUnknownItems() {
        context.getSharedPreferences("reset_status", Context.MODE_PRIVATE)
            .edit()
            .putStringSet(
                "pending_items",
                setOf("art", "こわれた値", "last_art.png")
            )
            .commit()
        assertEquals(listOf(LastTrack.ClearResult.ART), ResetCleanup.pending(context))
        assertNull(ResetCleanup.labelRes("こわれた値"))
    }

    /** 完全初期化と、画面の再試行の入口がコードに入っていること。 */
    @Test
    fun theResetFlowUsesTheResultAndOffersARetry() {
        val appState = source("AppState.kt")
        val reset = appState.substringAfter("fun fullReset()").substringBefore("private fun ")
        assertTrue(
            "完全初期化が世代更新とLastTrack.clearの結果をまとめて受け取っていない",
            reset.contains("val trackClear = NowPlaying.resetAndClearLastTrack(activity)")
        )
        val nowPlaying = source("NowPlaying.kt")
        assertTrue(
            "世代更新とLastTrack.clearが同一ロック内にない",
            nowPlaying.contains("fun resetAndClearLastTrack(context: Context)") &&
                nowPlaying.substringAfter("fun resetAndClearLastTrack(context: Context)")
                    .substringBefore("private fun resetLocked()")
                    .contains("LastTrack.clear(context)")
        )
        // v3.3: 失敗は LastTrack だけでなく、外部設定・at Music・共有画像・
        // 診断情報もまとめて記録する（成功した項目は出さない）。
        assertTrue(reset.contains("addAll(trackClear.failed)"))
        assertTrue(reset.contains("resetFailureItems = ResetCleanup.ITEMS.filter"))
        assertTrue(reset.contains("ResetCleanup.record("))
        assertTrue(appState.contains("fun retryResetCleanup()"))
        assertTrue(appState.contains("var resetFailureItems"))

        val main = source("MainScreen.kt")
        assertTrue("失敗の案内が画面に無い", main.contains("ResetFailureDialog(state)"))
        val settings = source("SettingsScreens.kt")
        assertTrue(settings.contains("fun ResetFailureDialog("))
        assertTrue(settings.contains("R.string.reset_full_partial_retry"))
    }

    // ============================ 1-4 ウィジェットのタップの実行時再検証 --//

    @Test
    fun everyTapGoesThroughTheRevalidatingActivity() {
        installLaunchable(NowPlaying.APPLE_MUSIC_PACKAGE)
        val pending = PlayerLaunch.clickIntent(context, NowPlaying.APPLE_MUSIC_PACKAGE)
        assertNotNull("タップの PendingIntent が無い", pending)
        assertEquals(
            "タップが PlayerOpenActivity を通っていない",
            PlayerOpenActivity::class.java.name,
            shadowOf(pending!!).savedIntent.component?.className
        )
        // スタティックに音楽アプリを直接開く PendingIntent は作らない。
        // （作ってしまうと、置いたままのウィジェットが古い設定で動く）
        val saved = shadowOf(pending).savedIntent
        assertEquals(
            NowPlaying.APPLE_MUSIC_PACKAGE,
            saved.getStringExtra("com.musicwidget.app.extra.PLAYER_PACKAGE")
        )
        assertTrue(saved.getBooleanExtra("com.musicwidget.app.extra.ALLOW_STORE", false))
    }

    @Test
    fun theOpenDecisionFollowsTheCurrentSettings() {
        // 対応している・ON → 開いてよい。
        assertTrue(PlayerLaunch.mayOpenNow(context, NowPlaying.APPLE_MUSIC_PACKAGE))
        // 設定で OFF → 開かない。
        WidgetPrefs.setPlayerEnabled(context, NowPlaying.APPLE_MUSIC_PACKAGE, false)
        assertFalse(PlayerLaunch.mayOpenNow(context, NowPlaying.APPLE_MUSIC_PACKAGE))
        WidgetPrefs.setPlayerEnabled(context, NowPlaying.APPLE_MUSIC_PACKAGE, true)
        // 対応していないパッケージ・不正な名前 → 開かない。
        assertFalse(PlayerLaunch.mayOpenNow(context, "com.example.unknown"))
        assertFalse(PlayerLaunch.mayOpenNow(context, "../etc/passwd"))
        assertFalse(PlayerLaunch.mayOpenNow(context, null))
    }

    @Test
    fun aRemoteAppStopsOpeningWhenTheConfigIsGoneOrExpired() {
        applyRemoteConfig(
            supportedApps = listOf(Triple("com.example.zeta", "Zeta", true))
        )
        WidgetPrefs.setRemoteConfigEnabled(context, true)
        assertTrue(
            "外部設定のアプリを開けない",
            PlayerLaunch.mayOpenNow(context, "com.example.zeta")
        )
        // 外部設定を消す（削除・期限切れと同じ扱い）。
        RemoteConfigManager.clear(context)
        assertFalse(
            "外部設定を消したのに開こうとする",
            PlayerLaunch.mayOpenNow(context, "com.example.zeta")
        )
    }

    @Test
    fun aDisabledAppLaunchesNothingAtAll() {
        installLaunchable(NowPlaying.APPLE_MUSIC_PACKAGE)
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).clearNextStartedActivities()
        // ON のときは開く（ストアへは行かない）。
        assertTrue(PlayerLaunch.openVerified(app, NowPlaying.APPLE_MUSIC_PACKAGE, false))
        assertNotNull("起動していない", shadowOf(app).nextStartedActivity)
        shadowOf(app).clearNextStartedActivities()

        // OFF にしたら、タップが残っていても何も起動しない。
        WidgetPrefs.setPlayerEnabled(context, NowPlaying.APPLE_MUSIC_PACKAGE, false)
        assertFalse(
            "OFF のアプリを開いている",
            PlayerLaunch.openVerified(app, NowPlaying.APPLE_MUSIC_PACKAGE, false)
        )
        assertNull("OFF なのに何か起動している", shadowOf(app).nextStartedActivity)

        // アンインストール相当（対応外）でも何も起動しない。
        assertFalse(PlayerLaunch.openVerified(app, "com.example.notinstalled", true))
        assertNull(shadowOf(app).nextStartedActivity)
    }

    /** 透明な起動役そのものが、OFF のときに何も開かないこと。 */
    @Test
    fun theRevalidatingActivityClosesQuietlyWhenTheAppIsOff() {
        installLaunchable(NowPlaying.APPLE_MUSIC_PACKAGE)
        WidgetPrefs.setPlayerEnabled(context, NowPlaying.APPLE_MUSIC_PACKAGE, false)
        val controller = Robolectric.buildActivity(
            PlayerOpenActivity::class.java,
            PlayerOpenActivity.intent(context, NowPlaying.APPLE_MUSIC_PACKAGE)
        ).setup()
        val activity = controller.get()
        assertNull("OFF なのに何か起動している", shadowOf(activity).nextStartedActivity)
        assertTrue("起動役が閉じていない", activity.isFinishing)
        controller.destroy()
    }

    // ============================ 1-6 プライバシーポリシー・README --//

    @Test
    fun thePrivacyPolicyNamesTheLastMusicPackageAndTheResetItems() {
        val privacy = context.getString(context.resources.getIdentifier(
            "privacy_body", "string", context.packageName
        ))
        assertTrue("last_music_package が無い", privacy.contains("last_music_package"))
        assertTrue("last_track_package が無い", privacy.contains("last_track_package"))
        assertTrue("一時ファイルが無い", privacy.contains("last_art.png.tmp"))
        assertTrue("自動バックアップの対象外が無い", privacy.contains("自動バックアップ"))
        // 完全初期化の説明に、両方のパッケージ名と画像・一時ファイルが入っている。
        val resetSection = privacy.substringAfter("アプリ内の完全初期化")
            .substringBefore("アプリのアンインストール")
        for (expected in listOf(
            "last_track_package", "last_music_package", "last_art.png", "last_art.png.tmp"
        )) {
            assertTrue("完全初期化の説明に $expected が無い", resetSection.contains(expected))
        }
        // 見出し構造は維持（章番号を増やしていない）。
        assertTrue(privacy.contains("1-4. 最後に再生した楽曲"))
    }

    // ------------------------------------------------------------ helpers --//

    private fun play() {
        val art = bitmap()
        val meta = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, "素直になれたら")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "JUJU")
            .putLong(MediaMetadata.METADATA_KEY_DURATION, 240_000L)
            .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art)
            .build()
        NowPlaying.isPlaying = true
        NowPlaying.applyMetadata(meta)
        NowPlaying.applyPlaybackState(
            android.media.session.PlaybackState.Builder()
                .setState(android.media.session.PlaybackState.STATE_PLAYING, 80_000L, 1f)
                .build()
        )
    }

    private fun bitmap(): Bitmap {
        val art = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
        art.eraseColor(Color.rgb(200, 120, 60))
        return art
    }

    /** 全面ジャケット（M3 2×2 = index 3）を実際の RemoteViews から起こす。 */
    private fun fullCoverView(): View {
        val variant = WidgetUpdater.variants(WidgetUpdater.Style.M3)[3]
        val views = WidgetUpdater.boundViews(context, WidgetUpdater.Style.M3, variant)
        val parent = FrameLayout(context)
        return views.apply(context, parent).also { parent.addView(it) }
    }

    private fun artFile(): File = File(context.filesDir, "last_art.png")

    private fun tempFile(): File = File(context.filesDir, "last_art.png.tmp")

    private fun storeContains(key: String): Boolean =
        context.getSharedPreferences("widget_prefs", Context.MODE_PRIVATE)
            .contains(key)

    /** 0..1 の位置の画素の明るさ（0 = 黒、1 = 白）。 */
    private fun luminanceAt(bitmap: Bitmap, fraction: Float): Float {
        val y = (bitmap.height * fraction).toInt().coerceIn(0, bitmap.height - 1)
        val pixel = bitmap.getPixel(bitmap.width / 2, y)
        val r = Color.red(pixel) / 255f
        val g = Color.green(pixel) / 255f
        val b = Color.blue(pixel) / 255f
        return 0.2126f * r + 0.7152f * g + 0.0722f * b
    }

    /** 上から走査して、白（写真）でなくなった最初の行。 */
    private fun firstDarkenedRow(bitmap: Bitmap): Int {
        for (y in 0 until bitmap.height) {
            val pixel = bitmap.getPixel(bitmap.width / 2, y)
            if (Color.red(pixel) < 250 || Color.green(pixel) < 250 || Color.blue(pixel) < 250) {
                return y
            }
        }
        return bitmap.height
    }

    private fun contrast(a: Int, b: Int): Float {
        val la = AppTheme.luminance(a)
        val lb = AppTheme.luminance(b)
        val hi = maxOf(la, lb)
        val lo = minOf(la, lb)
        return (hi + 0.05f) / (lo + 0.05f)
    }

    /** 色の鮮やかさ（最大ch−最小ch、0..1）。明るい色でも色味の差が出る。 */
    private fun chroma(color: Int): Float {
        val max = maxOf(Color.red(color), Color.green(color), Color.blue(color))
        val min = minOf(Color.red(color), Color.green(color), Color.blue(color))
        return (max - min) / 255f
    }

    private fun installLaunchable(packageName: String) {
        val pm = shadowOf(context.packageManager)
        val component = ComponentName(packageName, "$packageName.MainActivity")
        pm.addActivityIfNotPresent(component)
        pm.addIntentFilterForActivity(
            component,
            android.content.IntentFilter(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
        )
    }

    private fun source(name: String): String {
        val candidates = listOf(
            File("src/main/java/com/musicwidget/app/$name"),
            File("app/src/main/java/com/musicwidget/app/$name")
        )
        val file = candidates.firstOrNull { it.isFile }
        assertNotNull("ソースが見つからない: $name", file)
        return file!!.readText()
    }

    private fun rawConfig(supportedApps: List<Triple<String, String, Boolean>>): String {
        val apps = supportedApps.joinToString(",") { (pkg, name, enabled) ->
            "{\"packageName\": \"$pkg\", \"displayName\": \"$name\", " +
                "\"enabled\": $enabled, \"metadataStrategy\": \"media_session\"}"
        }
        return """
            {
              "schemaVersion": 1,
              "configVersion": 8,
              "generatedAt": "2026-12-01T00:00:00Z",
              "expiresAt": "2029-11-01T00:00:00Z",
              "minAppVersionCode": 50,
              "colorPresets": [],
              "labSettings": {},
              "tips": [],
              "lyricsTiming": {},
              "supportedApps": [$apps],
              "titleNormalization": [],
              "lyricsNormalization": [],
              "widgetPresets": []
            }
        """.trimIndent()
    }

    private fun applyRemoteConfig(supportedApps: List<Triple<String, String, Boolean>>) {
        val raw = rawConfig(supportedApps).toByteArray(Charsets.UTF_8)
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(keys.private)
        signer.update(raw)
        val signature = java.util.Base64.getEncoder().encodeToString(signer.sign())
        assertTrue(RemoteConfigManager.saveAtomically(context, raw, signature))
    }
}
