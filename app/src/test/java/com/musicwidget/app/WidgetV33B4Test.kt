package com.musicwidget.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.media.MediaMetadata
import android.view.View
import android.widget.FrameLayout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/**
 * v3.3-beta4: 「形」の作り直し（方式 A）と、ChatGPT 指示書 1〜8 章の回帰テスト。
 *
 *  - 形: 円の削除・スタジアム廃止・縦横同じ倍率の最大化・中央の正方形への等比フィット
 *  - 8-1 外部追加アプリの設定画面への反映（並び・名前のフォールバック・OFF の維持）
 *  - 8-2 外部追加アプリの起動（API 29 / 33 / 36・未インストール・不正な名前・可視性）
 *  - 8-3 `notification_metadata` の拒否と理由
 *  - 8-4 外部デザインのジャケ写が二重に出ないこと
 *  - 8-5 プロセス再起動後の起動先の復元
 *
 * 実機の見た目はここでは確かめない（プレビューと実機確認は別）。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WidgetV33B4Test {

    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var keys: KeyPair

    @Before
    fun setUp() {
        // v3.3-beta4: シングルトンが前のテストの Application を握ったままだと
        // LastTrack が別の SharedPreferences に書いてしまうので、まず空にする。
        NowPlaying.reset()
        WidgetPrefs.reset(context)
        RemoteConfigManager.clear(context)
        RemoteWidgetEngine.clearCache()
        M3Canvas.clearSurfaceCache()
        LyricsRepository.clearCache(context)
        keys = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        RemoteConfigManager.verificationKeys = listOf(keys.public)
        play()
    }

    @After
    fun tearDown() {
        RemoteConfigManager.verificationKeys = null
        RemoteConfigManager.clear(context)
    }

    // ================================================== 1. 形のカタログ --//

    @Test
    fun theCircleIsRemovedFromTheCatalogButSafeToRestore() {
        assertEquals(24, WidgetShapes.IDS.size)
        assertFalse(WidgetShapes.IDS.contains(WidgetShapes.CIRCLE))
        // 保存値に circle が残っていても、スクワークルとして描ける（クラッシュしない）。
        assertEquals(WidgetShapes.SQUIRCLE, WidgetShapes.normalize(WidgetShapes.CIRCLE))
        assertFalse(WidgetShapes.isValid(WidgetShapes.CIRCLE))
        WidgetPrefs.setM3Container(context, WidgetShapes.CIRCLE)
        assertFalse(WidgetPrefs.m3Container(context) == WidgetShapes.CIRCLE)
        // 設定画面のグリッドは 24 種類（重複なし）。
        assertEquals(WidgetShapes.IDS.size, WidgetShapes.IDS.toSet().size)
    }

    /** 長方形系は、短辺基準の角丸でセルいっぱいに描く（縦長の 2×2 でも）。 */
    @Test
    fun rectangleShapesStillFillTheWholeCell() {
        for (id in listOf(
            WidgetShapes.SQUIRCLE, WidgetShapes.ROUND, WidgetShapes.PILL, WidgetShapes.SQUARE,
            WidgetShapes.ARCH, WidgetShapes.QUARTER, WidgetShapes.LEAF, WidgetShapes.DOME,
            WidgetShapes.PIXEL
        )) {
            for (rect in listOf(RectF(0f, 0f, 160f, 184f), RectF(0f, 0f, 340f, 78f))) {
                val bounds = RectF()
                WidgetShapes.framePath(id, rect).computeBounds(bounds, true)
                assertEquals("$id の左端", rect.left, bounds.left, 0.6f)
                assertEquals("$id の右端", rect.right, bounds.right, 0.6f)
                assertEquals("$id の上端", rect.top, bounds.top, 0.6f)
                assertEquals("$id の下端", rect.bottom, bounds.bottom, 0.6f)
            }
        }
    }

    /** ドームは「下が平ら・上が半円」、ピクセルは「2段の階段の角」。 */
    @Test
    fun domeAndPixelHaveTheirOwnOutline() {
        val w = 340
        val h = 78
        val dome = WidgetBackground.containerSurface(w.toFloat(), h.toFloat(), WidgetShapes.DOME)
        // 上は半円（左上の角は透明・上の中央は塗られている）。
        assertEquals(0, Color.alpha(dome.getPixel(2, 2)))
        assertEquals(255, Color.alpha(dome.getPixel(dome.width / 2, 2)))
        // 下は平ら（左下・右下とも塗られている）。
        assertEquals(255, Color.alpha(dome.getPixel(2, dome.height - 2)))
        assertEquals(255, Color.alpha(dome.getPixel(dome.width - 2, dome.height - 2)))

        val pixel = WidgetBackground.containerSurface(w.toFloat(), h.toFloat(), WidgetShapes.PIXEL)
        // 角は 2段で落ちる（角そのものは透明・上の辺の中央は塗られている）。
        assertEquals(0, Color.alpha(pixel.getPixel(1, 1)))
        assertEquals(255, Color.alpha(pixel.getPixel(pixel.width / 2, 1)))
        assertEquals(255, Color.alpha(pixel.getPixel(pixel.width / 2, pixel.height / 2)))
    }

    /**
     * 等比の形は、どのサイズでも「セルの中央の正方形」に収まり、
     * 縦横比を変えない（スタジアムのように長方形を挟まない）。
     */
    @Test
    fun organicShapesAreCenteredSquaresInEverySize() {
        val sizes = listOf(
            170f to 78f, 255f to 78f, 340f to 78f,
            160f to 184f, 255f to 165f, 340f to 165f
        )
        for (id in listOf(
            WidgetShapes.TRIANGLE, WidgetShapes.PENTAGON, WidgetShapes.HEXAGON,
            WidgetShapes.STAR5, WidgetShapes.HEART, WidgetShapes.ARROW
        )) {
            for ((wd, hd) in sizes) {
                val rect = RectF(0f, 0f, wd, hd)
                val bounds = RectF()
                WidgetShapes.framePath(id, rect).computeBounds(bounds, true)
                val side = minOf(wd, hd)
                // 正方形の中に収まっている（はみ出さない）。
                assertTrue("$id ${wd}x$hd がセルからはみ出している: $bounds", bounds.left >= -0.6f)
                assertTrue("$id ${wd}x$hd がセルからはみ出している: $bounds", bounds.right <= wd + 0.6f)
                assertTrue("$id ${wd}x$hd がセルからはみ出している: $bounds", bounds.top >= -0.6f)
                assertTrue("$id ${wd}x$hd がセルからはみ出している: $bounds", bounds.bottom <= hd + 0.6f)
                // 短辺より大きくならない（引き伸ばしていない）。
                assertTrue("$id ${wd}x$hd が引き伸ばされている: $bounds", bounds.width() <= side + 0.6f)
                assertTrue("$id ${wd}x$hd が引き伸ばされている: $bounds", bounds.height() <= side + 0.6f)
                // 中央に置かれている（左右・上下に均等）。
                assertEquals("$id ${wd}x$hd の中心 X", wd / 2f, bounds.centerX(), 0.6f)
                assertEquals("$id ${wd}x$hd の中心 Y", hd / 2f, bounds.centerY(), 0.6f)
            }
        }
    }

    /** 縦長の 2×2 では、形の上下に必ず余白（12dp）ができる＝中身も内側へ。 */
    @Test
    fun theTextInsetsFollowTheCenteredSquare() {
        val density = context.resources.displayMetrics.density
        val (insetX, insetY) = WidgetShapes.contentInsetPx(
            WidgetShapes.TRIANGLE, 160f * density, 184f * density, maxFraction = 0.35f
        )
        // 上下は、少なくとも正方形の外側（12dp）ぶん空ける。
        assertTrue("上下の余白が足りない: $insetY", insetY >= 12f * density - 1f)
        // 左右は、三角形の内側に収まるぶんだけ（広すぎない）。
        assertTrue("左右の余白が広すぎる: $insetX", insetX > 0f && insetX <= 160f * density * 0.35f)
    }

    /** 全面ジャケットも同じ当てはめ（横長セルで等比の形を歪めない）。 */
    @Test
    fun theFullCoverUsesTheSameCenteredSquare() {
        val frame = WidgetShapes.coverFrame(WidgetShapes.STAR5, 340f, 78f)
        assertTrue("等比の形が全面扱いになっている", frame.square)
        assertEquals(78f, frame.rect.width(), 0.6f)
        assertEquals(78f, frame.rect.height(), 0.6f)
        assertEquals(170f, frame.rect.centerX(), 0.6f)
        // 曲名の帯は形の内側（セルの外に出ない）。
        assertTrue(frame.titleBand.left >= 0f && frame.titleBand.right <= 340f)
        val bleed = WidgetShapes.coverFrame(WidgetShapes.SQUIRCLE, 340f, 78f)
        assertFalse("長方形系が中央の正方形に縮んでいる", bleed.square)
        assertEquals(340f, bleed.rect.width(), 0.6f)
    }

    // ============================================ 8-1 設定画面への反映 --//

    @Test
    fun remoteAppsFollowTheBuiltInsAndFallBackToThePackageName() {
        applyRemoteConfig(supportedApps = listOf(
            Triple("com.example.zeta", "Zeta Player", true),
            Triple("com.example.alpha", "", true)
        ))
        WidgetPrefs.setRemoteConfigEnabled(context, true)
        val entries = orderedPlayerEntries(RemoteConfigApplier.remoteApps(context))
        // 標準 10 アプリは先頭のまま（並び順も変えない）。
        assertEquals(10, entries.count { !it.remote })
        assertEquals(
            PLAYER_ROWS.map { it.packageName }.toSet(),
            entries.take(10).map { it.packageName }.toSet()
        )
        // 追加アプリは後ろ。名前が無ければパッケージ名で出す。
        assertEquals(listOf("com.example.alpha", "com.example.zeta"), entries.drop(10).map { it.packageName })
        assertEquals("com.example.alpha", entries.first { it.packageName == "com.example.alpha" }.label)
        assertEquals("Zeta Player", entries.first { it.packageName == "com.example.zeta" }.label)
        // 対応アプリ数は、標準 10 + 追加 2。
        assertEquals(12, NowPlaying.supportedPackages(context).size)
        assertEquals(12, WidgetPrefs.enabledPlayers(context).size)
    }

    @Test
    fun turningOffARemoteAppSurvivesARefetch() {
        applyRemoteConfig(supportedApps = listOf(Triple("com.example.zeta", "Zeta", true)))
        WidgetPrefs.setRemoteConfigEnabled(context, true)
        WidgetPrefs.setPlayerEnabled(context, "com.example.zeta", false)
        assertFalse(WidgetPrefs.enabledPlayers(context).contains("com.example.zeta"))
        // もう一度取得しても（同じ内容でも）、OFF は戻らない。
        applyRemoteConfig(configVersion = 6, supportedApps = listOf(Triple("com.example.zeta", "Zeta", true)))
        assertFalse(WidgetPrefs.enabledPlayers(context).contains("com.example.zeta"))
        // 対応一覧（分母）には残る。
        assertEquals(11, NowPlaying.supportedPackages(context).size)
    }

    // ========================================= 8-2 起動と可視性の安全さ --//

    @Test
    fun invalidPackageNamesNeverReachTheLauncher() {
        for (bad in listOf("", " ", "a", "../x", "com.example.one;rm", "com.example..one")) {
            assertNull("$bad を起動しようとしている", PlayerLaunch.launchIntent(context, bad))
            assertFalse("$bad を起動しようとしている", PlayerLaunch.open(context, bad))
        }
    }

    @Test
    fun anUnknownPackageFallsBackToTheStoreWithoutCrashing() {
        // 未インストールのパッケージ: 起動できず、クラッシュもしない。
        assertFalse(PlayerLaunch.launchIntent(context, "com.example.notinstalled") != null)
        assertFalse(PlayerLaunch.open(context, "com.example.notinstalled"))
        // タップ用の PendingIntent は、ストアへの逃げ道が必ずある。
        assertNotNull(PlayerLaunch.clickIntent(context, "com.example.notinstalled"))
        // 有効化していない（allowStore = false）なら、何も返さない。
        assertNull(PlayerLaunch.clickIntent(context, "com.example.notinstalled", allowStore = false))
    }

    @Test
    fun aVisibleLauncherIsUsedFirst() {
        val pkg = "com.example.player"
        installLaunchable(pkg)
        val intent = PlayerLaunch.launchIntent(context, pkg)
        assertNotNull("可視性のあるアプリの起動 Intent が取れない", intent)
        assertEquals(pkg, intent!!.component?.packageName)
        assertNotNull(PlayerLaunch.clickIntent(context, pkg))
        assertTrue(PlayerLaunch.isLaunchable(context, pkg))
    }

    /**
     * API 29 / 30 / 32 / 33 / 34 / 35 / 36 で、起動の判定が落ちないこと。
     *
     * API レベルの分岐は [PlayerLaunch.apiLevelOverride] で差し替える
     * （Robolectric のオフライン環境には Android 10 / 13 / 16 の jar が無いため、
     *  実機の SDK 差し替えではなく判定の分岐を直接確かめる）。
     * v3.3-beta6（指示書 1-5）: 検証する値を 29/30/32/33/34/35/36 にそろえ、
     * **33 未満では IntentSender を使わない** ことも確かめる（以前は
     * 先に `Build.VERSION.SDK_INT` だけを見ていたので、差し替えが効かなかった）。
     * API 33+ の `getLaunchIntentSenderForPackage` は Robolectric が実装して
     * いないことがあるので、結果そのものではなく「例外を出さない」を確かめる。
     * 実機の PackageManager（可視性・本当に起動できるか）は実機テストの項目。
     */
    @Test
    fun launchChecksAreSafeOnEveryApiLevel() {
        val pkg = "com.example.player"
        installLaunchable(pkg)
        try {
            for (level in listOf(29, 30, 32, 33, 34, 35, 36)) {
                PlayerLaunch.apiLevelOverride = level
                assertNotNull("API $level: 可視の起動 Intent が取れない", PlayerLaunch.launchIntent(context, pkg))
                if (level < 33) {
                    assertNull(
                        "API $level: 33 未満なのに IntentSender を使っている",
                        PlayerLaunch.intentSender(context, pkg)
                    )
                } else {
                    // 実装されていない環境では null が返る（例外を出さないこと）。
                    PlayerLaunch.intentSender(context, pkg)
                }
                PlayerLaunch.intentSender(context, "com.example.notinstalled")
                assertFalse(PlayerLaunch.open(context, "com.example.notinstalled"))
                assertNotNull("API $level: タップの PendingIntent が無い", PlayerLaunch.clickIntent(context, pkg))
            }
        } finally {
            PlayerLaunch.apiLevelOverride = null
        }
    }

    /** `QUERY_ALL_PACKAGES` を持たない（全アプリを読む権限は取らない）。 */
    @Test
    fun theAppDoesNotRequestQueryAllPackages() {
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS
        )
        val permissions = info.requestedPermissions?.toList().orEmpty()
        assertFalse(
            "QUERY_ALL_PACKAGES を持っている: $permissions",
            permissions.contains("android.permission.QUERY_ALL_PACKAGES")
        )
    }

    // ====================================== 8-3 notification_metadata --//

    @Test
    fun notificationMetadataIsRejectedWithAReadableReason() {
        assertFalse(RemoteConfigValidator.METADATA_STRATEGIES.contains("notification_metadata"))
        assertEquals(setOf("media_session"), RemoteConfigValidator.METADATA_STRATEGIES)
        val result = RemoteConfigValidator.validate(
            rawConfig(
                supportedApps = listOf(Triple("com.example.zeta", "Zeta", true)),
                strategy = "notification_metadata"
            )
        )
        assertTrue("notification_metadata を受け付けている", result is RemoteConfigValidator.Result.Error)
        val error = result as RemoteConfigValidator.Result.Error
        assertEquals(RemoteConfigStatus.INVALID, error.status)
        assertTrue(
            "失敗理由から方式が分からない: ${error.detail}",
            error.detail.contains("notification_metadata")
        )
        // JSON に normalizationProfile が残っていても、もう項目として持たない
        // （無視され、設定そのものは通る）。
        val ok = RemoteConfigValidator.validate(
            rawConfig(supportedApps = listOf(Triple("com.example.zeta", "Zeta", true)))
                .replace(
                    "\"metadataStrategy\": \"media_session\"",
                    "\"metadataStrategy\": \"media_session\", \"normalizationProfile\": \"old\""
                )
        )
        assertTrue("normalizationProfile で設定ごと弾いている", ok is RemoteConfigValidator.Result.Ok)
    }

    // ==================================== 8-4 ジャケ写の二重表示なし --//

    @Test
    fun theRemotePresetOwnsTheAlbumArt() {
        WidgetPrefs.setRemoteConfigEnabled(context, true)
        WidgetPrefs.setM3Color(context, M3Style.COLOR_DARK)
        WidgetPrefs.setM3Design(context, M3Design.CLASSIC)
        WidgetPrefs.setM3Container(context, WidgetShapes.SQUIRCLE)

        // 外部プリセットなし: これまでどおり widget_art にジャケ写が出る。
        assertEquals(View.VISIBLE, artVisibility())

        // albumArt = true: 背景1枚が描くので widget_art は隠す（二重にしない）。
        applyRemoteConfig(albumArt = true, supportedApps = emptyList())
        WidgetPrefs.setRemoteWidgetPreset(context, "b4_art")
        assertEquals(View.GONE, artVisibility())

        // albumArt = false: ジャケ写を出さない。
        applyRemoteConfig(configVersion = 7, albumArt = false, supportedApps = emptyList())
        WidgetPrefs.setRemoteWidgetPreset(context, "b4_art")
        assertEquals(View.GONE, artVisibility())

        // プリセットを外せば元に戻る。
        WidgetPrefs.setRemoteWidgetPreset(context, "")
        assertEquals(View.VISIBLE, artVisibility())
    }

    // ========================================= 8-5 起動先の復元 --//

    @Test
    fun chooseStartPackageFollowsTheDocumentedOrder() {
        val supported = NowPlaying.SUPPORTED_PACKAGES
        val all = supported.toList()
        // ① 再生中のセッション。
        assertEquals(
            NowPlaying.SPOTIFY_PACKAGE,
            NowPlaying.chooseStartPackage(
                playing = NowPlaying.SPOTIFY_PACKAGE,
                followed = NowPlaying.APPLE_MUSIC_PACKAGE,
                last = NowPlaying.APPLE_MUSIC_PACKAGE,
                saved = null, supported = all, enabled = all
            )
        )
        // ② フォロー中のアプリ。
        assertEquals(
            NowPlaying.APPLE_MUSIC_PACKAGE,
            NowPlaying.chooseStartPackage(
                playing = null,
                followed = NowPlaying.APPLE_MUSIC_PACKAGE,
                last = NowPlaying.SPOTIFY_PACKAGE,
                saved = null, supported = all, enabled = all
            )
        )
        // ③ 最後に操作したアプリ。
        assertEquals(
            NowPlaying.SPOTIFY_PACKAGE,
            NowPlaying.chooseStartPackage(
                playing = null, followed = null,
                last = NowPlaying.SPOTIFY_PACKAGE,
                saved = NowPlaying.AWA_PACKAGE, supported = all, enabled = all
            )
        )
        // ④ 最後に曲を届けたアプリ（③が対応外・OFF のとき）。
        assertEquals(
            NowPlaying.AWA_PACKAGE,
            NowPlaying.chooseStartPackage(
                playing = "com.example.unknown", followed = null,
                last = "com.example.unknown",
                saved = NowPlaying.AWA_PACKAGE, supported = all, enabled = all
            )
        )
        // ⑤ Apple Music が OFF なら、有効なものの先頭。
        assertEquals(
            NowPlaying.SPOTIFY_PACKAGE,
            NowPlaying.chooseStartPackage(
                playing = null, followed = null, last = null, saved = null,
                supported = all, enabled = listOf(NowPlaying.SPOTIFY_PACKAGE)
            )
        )
        // どれも無ければ既定（Apple Music）。
        assertEquals(
            NowPlaying.APPLE_MUSIC_PACKAGE,
            NowPlaying.chooseStartPackage(
                playing = null, followed = null, last = null, saved = null,
                supported = all, enabled = emptyList()
            )
        )
    }

    @Test
    fun theLastUsedPlayerIsRestoredAfterAProcessRestart() {
        WidgetPrefs.setPlayerEnabled(context, NowPlaying.APPLE_MUSIC_PACKAGE, false)
        WidgetPrefs.setPlayerEnabled(context, NowPlaying.SPOTIFY_PACKAGE, true)
        WidgetPrefs.setLastMusicPackage(context, NowPlaying.SPOTIFY_PACKAGE)
        // プロセスのメモリが空の状態を作る。
        NowPlaying.reset()
        NowPlaying.restoreLast(context)
        assertEquals(NowPlaying.SPOTIFY_PACKAGE, NowPlaying.packageName)
    }

    @Test
    fun theSavedTrackRemembersWhichAppPlayedIt() {
        NowPlaying.packageName = NowPlaying.AWA_PACKAGE
        NowPlaying.applyMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, "新しい曲")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "誰か")
                .build()
        )
        assertEquals(NowPlaying.AWA_PACKAGE, LastTrack.packageName(context))
        // 既存のキー（曲名・アーティスト）はそのまま。
        assertEquals("新しい曲", LastTrack.title(context))
        assertEquals("誰か", LastTrack.artist(context))
    }

    // ------------------------------------------------------------ helpers --//

    private class Texts(val root: View, val art: View)

    private fun applyRemoteViews(style: WidgetUpdater.Style, index: Int): View {
        val variant = WidgetUpdater.variants(style)[index]
        val views = WidgetUpdater.boundViews(context, style, variant)
        val parent = FrameLayout(context)
        return views.apply(context, parent).also { parent.addView(it) }
    }

    /** 2×2（index 3）の widget_art の表示状態。 */
    private fun artVisibility(): Int =
        applyRemoteViews(WidgetUpdater.Style.M3, 3).findViewById<View>(R.id.widget_art).visibility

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

    private fun play() {
        NowPlaying.attach(context)
        val art = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
        art.eraseColor(Color.rgb(200, 120, 60))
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

    private fun rawConfig(
        supportedApps: List<Triple<String, String, Boolean>>,
        strategy: String = "media_session"
    ): String {
        val apps = supportedApps.joinToString(",") { (pkg, name, enabled) ->
            "{\"packageName\": \"$pkg\", \"displayName\": \"$name\", " +
                "\"enabled\": $enabled, \"metadataStrategy\": \"$strategy\"}"
        }
        return """
            {
              "schemaVersion": 1,
              "configVersion": 5,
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

    /**
     * テスト用の外部設定を、署名付きの組として保存する
     * （[RemoteConfigManager.saveAtomically] は本物の検証を通さない入口）。
     */
    private fun applyRemoteConfig(
        configVersion: Int = 5,
        supportedApps: List<Triple<String, String, Boolean>>,
        albumArt: Boolean = false
    ) {
        val json = rawConfig(supportedApps).replace(
            "\"configVersion\": 5",
            "\"configVersion\": $configVersion"
        ).replace(
            "\"widgetPresets\": []",
            """
            "widgetPresets": [
              {
                "id": "b4_art",
                "name": "B4 Art",
                "renderer": "canvas_v1",
                "backgroundColor": "#101418",
                "elements": [],
                "components": {
                  "title": true, "artist": true, "lyrics": false,
                  "albumArt": $albumArt, "progress": true, "playPause": true
                }
              }
            ]
            """.trimIndent()
        )
        val raw = json.toByteArray(Charsets.UTF_8)
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(keys.private)
        signer.update(raw)
        val signature = java.util.Base64.getEncoder().encodeToString(signer.sign())
        assertTrue(RemoteConfigManager.saveAtomically(context, raw, signature))
    }
}
