package com.musicwidget.app

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
import org.json.JSONObject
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.time.Instant

/**
 * v3.3-beta1: 署名付き外部設定（第1〜第4段階）・形・全面ジャケット・
 * ベータ版チャネルの単体テスト。
 *
 * 実機での見た目は previews/v3.3-beta1 と本人の端末で確認する（ここで
 * 「実機で確認済み」とは扱わない）。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class WidgetV33Test {

    private val context: android.content.Context = RuntimeEnvironment.getApplication()
    private val now = Instant.parse("2026-12-13T00:00:00Z").toEpochMilli()
    private lateinit var keys: KeyPair

    @Before
    fun setUp() {
        WidgetPrefs.reset(context)
        RemoteConfigManager.clear(context)
        RemoteWidgetEngine.clearCache()
        keys = generateKeys()
        // このクラスだけ、テストで作った鍵を受け付ける（実機は APK 内の鍵のみ）。
        RemoteConfigManager.verificationKeys = listOf(keys.public)
    }

    @org.junit.After
    fun tearDown() {
        RemoteConfigManager.verificationKeys = null
        RemoteConfigManager.clear(context)
    }

    // ------------------------------------------------------------- 形・デザイン --//

    @Test
    fun everyShapeBuildsANonEmptyPath() {
        // v3.3-beta4: 「円」を削除して 24 種類になった。
        assertEquals(24, WidgetShapes.IDS.size)
        assertEquals(WidgetShapes.IDS.size, WidgetShapes.IDS.toSet().size)
        // v3.3-beta4: 「円」はカタログには無い（描画の内部値としては残る）。
        assertFalse(WidgetShapes.IDS.contains(WidgetShapes.CIRCLE))
        assertEquals(WidgetShapes.SQUIRCLE, WidgetShapes.normalize(WidgetShapes.CIRCLE))
        for (id in WidgetShapes.IDS) {
            val path = WidgetShapes.path(id, android.graphics.RectF(0f, 0f, 100f, 100f))
            val bounds = android.graphics.RectF()
            path.computeBounds(bounds, true)
            assertTrue("$id の形が空", bounds.width() > 40f && bounds.height() > 40f)
        }
        // 内部固定値の円だけは、丸いい円として描ける。
        val circle = android.graphics.RectF()
        WidgetShapes.path(WidgetShapes.CIRCLE, android.graphics.RectF(0f, 0f, 100f, 100f))
            .computeBounds(circle, true)
        assertEquals(0f, circle.left, 0.6f)
        assertEquals(100f, circle.right, 0.6f)
    }

    @Test
    fun unknownShapeFallsBackToSquircle() {
        assertEquals(WidgetShapes.SQUIRCLE, WidgetShapes.normalize("triangle_unknown"))
        assertEquals(WidgetShapes.ROUND, M3Style.containerShape("card"))
        assertEquals(WidgetShapes.PILL, M3Style.containerShape("pill"))
        WidgetPrefs.setM3ArtShape(context, "not_a_shape")
        assertEquals(M3Style.ART_SQUIRCLE, WidgetPrefs.m3ArtShape(context))
        WidgetPrefs.setM3ArtShape(context, WidgetShapes.HEART)
        assertEquals(WidgetShapes.HEART, WidgetPrefs.m3ArtShape(context))
        WidgetPrefs.setM3ButtonShape(context, WidgetShapes.STAR5)
        assertEquals(WidgetShapes.STAR5, WidgetPrefs.m3ButtonShape(context))
    }

    @Test
    fun theOneUiVeilStartsAboveTheTitleAndCoversIt() {
        // v3.3-beta1: 幕は 0.34 から。曲名の帯（0.26〜）の上半分が背景に
        // 溶けて見えないよう、0.5 ではしっかり掛かっていること。
        assertEquals(0, TintInk.veilAlphaAt(0.34f, 242))
        assertTrue(TintInk.veilAlphaAt(0.42f, 242) in 1..242)
        assertTrue(TintInk.veilAlphaAt(0.5f, 242) >= 90)
        assertTrue(TintInk.veilAlphaAt(0.75f, 242) > TintInk.veilAlphaAt(0.5f, 242))
        assertEquals(242, TintInk.veilAlphaAt(1f, 242))
    }

    @Test
    fun fullCoverIsExperimentalAndAvailableInEverySize() {
        assertTrue(M3Design.ALL.contains(M3Design.FULL_COVER))
        for (width in listOf(170f, 255f, 340f)) {
            for (twoRows in listOf(false, true)) {
                assertEquals(
                    M3Design.FULL_COVER,
                    M3Design.resolve(M3Design.FULL_COVER, width, twoRows)
                )
            }
        }
        assertTrue(M3Design.showsFullCoverTitle(M3Design.FULL_COVER))
        assertFalse(M3Design.showsFullCoverTitle(M3Design.CLASSIC))
    }

    @Test
    fun fullCoverTitleIsOffByDefaultAndCanBeTurnedOn() {
        assertFalse(WidgetPrefs.fullCoverTitle(context))
        WidgetPrefs.setFullCoverTitle(context, true)
        assertTrue(WidgetPrefs.fullCoverTitle(context))
    }

    @Test
    fun theFullCoverLayoutHasNoControlsAndKeepsAccessibility() {
        val layout = File("src/main/res/layout/widget_m3_full_cover.xml").readText()
        assertFalse("再生ボタンが置かれている", layout.contains("widget_play"))
        assertFalse("前後ボタンが置かれている", layout.contains("widget_prev"))
        assertFalse("シークバーが置かれている", layout.contains("widget_progress"))
        assertTrue(layout.contains("widget_art"))
        assertTrue(layout.contains("android:contentDescription=\"@null\""))
        // 写真1枚でも読み上げられるよう、bind が曲名を contentDescription に入れる。
        val updater = File("src/main/java/com/musicwidget/app/WidgetUpdater.kt").readText()
        assertTrue(updater.contains("views.setContentDescription("))
    }

    @Test
    fun fullCoverBitmapUsesTheChosenShape() {
        val art = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(200, 60, 60))
        }
        val bitmap = WidgetBackground.fullCover(art, 170f, 170f, WidgetShapes.HEART, scrim = false)
        // ハートの外（左上の角）は透明、中央は写真の色。
        val corner = bitmap.getPixel(2, 2)
        val center = bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
        assertTrue("左上の角が透明でない: " + Integer.toHexString(corner), Color.alpha(corner) == 0)
        assertTrue("中央が写真の色でない: " + Integer.toHexString(center), center == Color.rgb(200, 60, 60))
    }

    // --------------------------------------------------------------- 通信 --//

    @Test
    fun onlyTheFixedHttpsUrlsAreAllowed() {
        assertTrue(RemoteConfigRepository.allowedUrl(RemoteConfigRepository.CONFIG_URL))
        assertTrue(RemoteConfigRepository.allowedUrl(RemoteConfigRepository.SIGNATURE_URL))
        assertFalse(
            RemoteConfigRepository.allowedUrl(
                "http://raw.githubusercontent.com/Uraaaaan/music-widget/main/remote-config/config.json"
            )
        )
        assertFalse(
            RemoteConfigRepository.allowedUrl(
                "https://evil.example.com/Uraaaaan/music-widget/main/remote-config/config.json"
            )
        )
        assertFalse(
            RemoteConfigRepository.allowedUrl(
                "https://user@raw.githubusercontent.com/Uraaaaan/music-widget/main/remote-config/config.json"
            )
        )
        assertFalse(RemoteConfigRepository.allowedUrl("file:///data/local/tmp/config.json"))
        // 別リポジトリのパスは許可しない。
        assertFalse(
            RemoteConfigRepository.allowedUrl(
                "https://raw.githubusercontent.com/someone/other/main/config.json"
            )
        )
    }

    @Test
    fun fetchBothNeedsBothFiles() {
        val onlyConfig = FakeFetcher(
            mapOf(RemoteConfigRepository.CONFIG_URL to "{}")
        )
        assertFalse(RemoteConfigRepository.fetchBoth(onlyConfig).ok)

        val both = FakeFetcher(
            mapOf(
                RemoteConfigRepository.CONFIG_URL to "{}",
                RemoteConfigRepository.SIGNATURE_URL to "c2ln"
            )
        )
        val pair = RemoteConfigRepository.fetchBoth(both)
        assertTrue(pair.ok)
        assertEquals("c2ln", pair.signature?.trim())
    }

    @Test
    fun oversizedConfigIsRejected() {
        val big = "x".repeat(RemoteConfigRepository.MAX_CONFIG_BYTES + 1)
        val fetcher = FakeFetcher(mapOf(RemoteConfigRepository.CONFIG_URL to big))
        val pair = RemoteConfigRepository.fetchBoth(fetcher)
        assertFalse(pair.ok)
        assertEquals(RemoteConfigStatus.TOO_LARGE, pair.status)
    }

    /**
     * v3.3-beta7: 「利用する」の ON/OFF を廃止したので、外部設定は常に有効。
     * 以前の保存値が OFF でも取得する（旧仕様の「OFF なら通信しない」は無い）。
     */
    @Test
    fun aLegacyOffValueNoLongerStopsTheFetch() {
        WidgetPrefs.setRemoteConfigEnabled(context, false)
        assertTrue(RemoteConfigManager.isEnabled(context))
        val fetcher = FakeFetcher(emptyMap())
        val outcome = RemoteConfigManager.updateNow(context, fetcher, now, listOf(keys.public))
        // 取得先が空なので失敗するが、「止めた」わけではない。
        assertEquals(RemoteConfigStatus.FETCH_FAILED, outcome.status)
        assertEquals("取得を試みていない", 1, fetcher.calls)
    }

    // --------------------------------------------------------------- 署名 --//

    @Test
    fun aCorrectlySignedConfigIsApplied() {
        WidgetPrefs.setRemoteConfigEnabled(context, true)
        val json = configJson(version = 2)
        val outcome = apply(json)
        assertEquals(RemoteConfigStatus.OK, outcome.status)
        val state = RemoteConfigManager.state(context)
        assertTrue(state.applied)
        assertEquals(2, state.version)
        assertNotNull(RemoteConfigManager.active(context))
    }

    @Test
    fun aTamperedPayloadIsRejected() {
        WidgetPrefs.setRemoteConfigEnabled(context, true)
        assertEquals(RemoteConfigStatus.OK, apply(configJson(version = 2)).status)
        val json = configJson(version = 3)
        val signature = sign(json)
        val tampered = json.replace("\"configVersion\": 3", "\"configVersion\": 4")
        val outcome = RemoteConfigManager.updateNow(
            context,
            FakeFetcher(
                mapOf(
                    RemoteConfigRepository.CONFIG_URL to tampered,
                    RemoteConfigRepository.SIGNATURE_URL to signature
                )
            ),
            now,
            listOf(keys.public)
        )
        assertEquals(RemoteConfigStatus.SIGNATURE_FAILED, outcome.status)
        assertNotNull("失敗しても前回の設定は壊さない", WidgetConfigFiles.marker(context))
    }

    @Test
    fun aSignatureFromAnotherKeyIsRejected() {
        WidgetPrefs.setRemoteConfigEnabled(context, true)
        val other = generateKeys()
        val json = configJson(version = 2)
        val signature = sign(json, other.private)
        val outcome = RemoteConfigManager.updateNow(
            context,
            FakeFetcher(
                mapOf(
                    RemoteConfigRepository.CONFIG_URL to json,
                    RemoteConfigRepository.SIGNATURE_URL to signature
                )
            ),
            now,
            listOf(keys.public)
        )
        assertEquals(RemoteConfigStatus.SIGNATURE_FAILED, outcome.status)
    }

    @Test
    fun emptyOrBrokenSignatureIsRejected() {
        val payload = "{}".toByteArray()
        assertFalse(RemoteConfigSignatureVerifier.verify(payload, "", listOf(keys.public)).ok)
        assertFalse(RemoteConfigSignatureVerifier.verify(payload, "not base64!!", listOf(keys.public)).ok)
        assertFalse(
            RemoteConfigSignatureVerifier.verify(payload, "YWJj", listOf(keys.public)).ok
        )
    }

    @Test
    fun anOlderConfigVersionIsRejected() {
        WidgetPrefs.setRemoteConfigEnabled(context, true)
        assertEquals(RemoteConfigStatus.OK, apply(configJson(version = 3)).status)
        val outcome = apply(configJson(version = 2))
        assertEquals(RemoteConfigStatus.ROLLBACK, outcome.status)
        assertEquals(3, WidgetPrefs.remoteConfigVersion(context))
    }

    @Test
    fun theSameVersionWithDifferentContentIsRejected() {
        WidgetPrefs.setRemoteConfigEnabled(context, true)
        assertEquals(RemoteConfigStatus.OK, apply(configJson(version = 2)).status)
        val changed = configJson(version = 2).replace("Minimal Dark", "Changed")
        assertEquals(RemoteConfigStatus.ROLLBACK, apply(changed).status)
    }

    // --------------------------------------------------------- JSON 検証 --//

    @Test
    fun aValidConfigParsesIntoEverySection() {
        val result = RemoteConfigValidator.validate(configJson(version = 1), now, 55)
        assertTrue(result is RemoteConfigValidator.Result.Ok)
        val config = (result as RemoteConfigValidator.Result.Ok).config
        assertEquals(1, config.configVersion)
        assertEquals(2, config.colorPresets.size)
        assertEquals(1, config.widgetPresets.size)
        assertEquals(1, config.titleNormalization.size)
        assertEquals(1, config.lyricsNormalization.size)
        assertEquals(2, config.tips.size)
        assertEquals(2000L, config.lyricsTiming.introThresholdMs)
        assertEquals(2000, config.labInt("interlude_intro_ms"))
    }

    @Test
    fun brokenJsonAndUnsupportedSchemaAreRejected() {
        assertEquals(
            RemoteConfigStatus.INVALID,
            (RemoteConfigValidator.validate("{", now, 55) as RemoteConfigValidator.Result.Error).status
        )
        assertEquals(
            RemoteConfigStatus.INVALID,
            (RemoteConfigValidator.validate(
                configJson(version = 1).replace("\"schemaVersion\": 1", "\"schemaVersion\": 2"),
                now, 55
            ) as RemoteConfigValidator.Result.Error).status
        )
    }

    @Test
    fun badTypesRangesAndDatesAreRejected() {
        fun statusOf(json: String) =
            (RemoteConfigValidator.validate(json, now, 55) as RemoteConfigValidator.Result.Error).status

        assertEquals(
            RemoteConfigStatus.INVALID,
            statusOf(configJson(version = 1).replace("\"configVersion\": 1", "\"configVersion\": \"1\""))
        )
        assertEquals(
            RemoteConfigStatus.INVALID,
            statusOf(configJson(version = 1).replace("\"angle\": 90", "\"angle\": 999"))
        )
        assertEquals(
            RemoteConfigStatus.INVALID,
            statusOf(configJson(version = 1).replace("\"width\": 0.9", "\"width\": 3.5"))
        )
        assertEquals(
            RemoteConfigStatus.INVALID,
            statusOf(configJson(version = 1).replace("2029-11-01T00:00:00Z", "2020-01-01T00:00:00Z"))
        )
    }

    @Test
    fun expiredAndTooNewAppConfigsAreRejected() {
        val expired = configJson(version = 1, generatedAt = "2026-01-01T00:00:00Z", expiresAt = "2026-02-01T00:00:00Z")
        assertEquals(
            RemoteConfigStatus.EXPIRED,
            (RemoteConfigValidator.validate(expired, now, 55) as RemoteConfigValidator.Result.Error).status
        )
        val futureApp = configJson(version = 1).replace("\"minAppVersionCode\": 55", "\"minAppVersionCode\": 99")
        assertEquals(
            RemoteConfigStatus.OLD_APP,
            (RemoteConfigValidator.validate(futureApp, now, 55) as RemoteConfigValidator.Result.Error).status
        )
    }

    @Test
    fun badColorsPackagesAndDuplicatesAreRejected() {
        fun statusOf(json: String) =
            (RemoteConfigValidator.validate(json, now, 55) as RemoteConfigValidator.Result.Error).status

        assertEquals(
            RemoteConfigStatus.INVALID,
            statusOf(configJson(version = 1).replace("#101827", "#10182"))
        )
        assertEquals(
            RemoteConfigStatus.INVALID,
            statusOf(configJson(version = 1).replace("#101827", "rgb(1,2,3)"))
        )
        val badPackage = configJson(version = 1).replace(
            "\"supportedApps\": []",
            "\"supportedApps\": [{\"packageName\": \"bad package!\", \"metadataStrategy\": \"media_session\"}]"
        )
        assertEquals(RemoteConfigStatus.INVALID, statusOf(badPackage))
        val duplicate = configJson(version = 1).replace(
            "\"supportedApps\": []",
            "\"supportedApps\": [" +
                "{\"packageName\": \"com.example.one\", \"metadataStrategy\": \"media_session\"}," +
                "{\"packageName\": \"com.example.one\", \"metadataStrategy\": \"media_session\"}]"
        )
        assertEquals(RemoteConfigStatus.INVALID, statusOf(duplicate))
        val badStrategy = configJson(version = 1).replace(
            "\"supportedApps\": []",
            "\"supportedApps\": [{\"packageName\": \"com.example.one\", \"metadataStrategy\": \"reflection\"}]"
        )
        assertEquals(RemoteConfigStatus.INVALID, statusOf(badStrategy))
    }

    @Test
    fun unknownCommandsAreRejected() {
        fun statusOf(json: String) =
            (RemoteConfigValidator.validate(json, now, 55) as RemoteConfigValidator.Result.Error).status

        val badOperation = configJson(version = 1)
            .replace("\"operation\": \"trim\"", "\"operation\": \"run_regex\"")
        assertEquals(RemoteConfigStatus.INVALID, statusOf(badOperation))
        val badElement = configJson(version = 1)
            .replace("\"type\": \"rounded_rect\"", "\"type\": \"web_view\"")
        assertEquals(RemoteConfigStatus.INVALID, statusOf(badElement))
        val badLab = configJson(version = 1)
            .replace("\"interlude_hold_ms\": 6000", "\"run_code\": 1")
        assertEquals(RemoteConfigStatus.INVALID, statusOf(badLab))
    }

    @Test
    fun tooManyItemsAndTooDeepJsonAreRejected() {
        val many = configJson(version = 1).replace(
            "\"tips\": [",
            "\"tips\": [" + (0 until 40).joinToString(",") {
                "{\"id\": \"t$it\", \"title\": \"T\"}"
            } + ","
        )
        assertTrue(
            RemoteConfigValidator.validate(many, now, 55) is RemoteConfigValidator.Result.Error
        )
        val deep = "{\"a\":" .repeat(10) + "1" + "}".repeat(10)
        assertFalse(RemoteConfigValidator.depthOk(deep))
    }

    // ------------------------------------------------------------ 適用 --//

    @Test
    fun theApplierFallsBackToBuiltInsWhenOff() {
        WidgetPrefs.setRemoteConfigEnabled(context, false)
        assertNull(RemoteConfigManager.active(context))
        assertEquals(RemoteLyricsTiming(), RemoteConfigApplier.lyricsTiming(context))
        assertTrue(RemoteConfigApplier.extraSupportedPackages(context).isEmpty())
        assertEquals("曲名", RemoteConfigApplier.normalize(context, "title", "曲名"))
    }

    @Test
    fun labAndTimingValuesUseTheValidatedRanges() {
        WidgetPrefs.setRemoteConfigEnabled(context, true)
        apply(configJson(version = 2))
        val timing = RemoteConfigApplier.lyricsTiming(context)
        assertEquals(2000L, timing.introThresholdMs)
        assertEquals(8000L, timing.gapThresholdMs)
        assertEquals(6000L, timing.holdMs)
        assertEquals(2500L, timing.switchBeforeNextMs)
        assertEquals(6000, RemoteConfigApplier.labInt(context, "interlude_hold_ms", 1))
        // 未知のキーは既定値へ。
        assertEquals(42, RemoteConfigApplier.labInt(context, "run_code", 42))
    }

    @Test
    fun normalizationRulesApplyInOrderAndNeverRecurse() {
        val rules = listOf(
            RemoteNormalizationRule("trim", null, null, null),
            RemoteNormalizationRule("remove_suffix", " - Remastered", null, null),
            RemoteNormalizationRule("replace_literal", null, "feat.", "ft."),
            RemoteNormalizationRule("collapse_whitespace", null, null, null)
        )
        assertEquals(
            "Song ft. X",
            RemoteConfigValidator.applyRules("  Song feat. X - Remastered  ", rules)
        )
        // 全部消える補正でも、元の文字列へ戻す（検索不能にしない）。
        assertEquals(
            "abc",
            RemoteConfigValidator.applyRules(
                "abc",
                listOf(RemoteNormalizationRule("remove_prefix", "abc", null, null))
            )
        )
    }

    @Test
    fun extraAppsFollowTheSupportedStrategiesOnly() {
        WidgetPrefs.setRemoteConfigEnabled(context, true)
        // v3.3-beta4: `notification_metadata` は未実装なので、含む設定は全体を拒否する。
        val rejected = apply(
            configJson(version = 2).replace(
                "\"supportedApps\": []",
                "\"supportedApps\": [{\"packageName\": \"com.example.two\", " +
                    "\"enabled\": true, \"metadataStrategy\": \"notification_metadata\"}]"
            )
        )
        assertFalse(
            "notification_metadata を含む設定を受け付けている",
            RemoteConfigStatus.isApplied(rejected.status)
        )
        assertEquals(RemoteConfigStatus.INVALID, rejected.status)
        assertEquals(RemoteConfigStatus.INVALID, RemoteConfigManager.state(context).status)
        assertEquals(emptySet<String>(), RemoteConfigApplier.extraSupportedPackages(context))

        // media_session だけの設定は通る。
        val accepted = apply(
            configJson(version = 3).replace(
                "\"supportedApps\": []",
                "\"supportedApps\": [" +
                    "{\"packageName\": \"com.example.one\", \"displayName\": \"One\", \"enabled\": true, \"metadataStrategy\": \"media_session\"}," +
                    "{\"packageName\": \"com.example.three\", \"displayName\": \"Three\", \"enabled\": false, \"metadataStrategy\": \"media_session\"}]"
            )
        )
        assertEquals(RemoteConfigStatus.OK, accepted.status)
        val extras = RemoteConfigApplier.extraSupportedPackages(context)
        // enabled = false のアプリは対応一覧に入らない。
        assertEquals(setOf("com.example.one"), extras)
        assertTrue(WidgetPrefs.enabledPlayers(context).contains("com.example.one"))
        // 設定画面に出す一覧にも、同じ判定で出る（表示名つき）。
        assertEquals("One", RemoteConfigApplier.remoteApps(context).single().displayName)
        // 既存の9アプリはそのまま。
        assertTrue(WidgetPrefs.enabledPlayers(context).contains(NowPlaying.APPLE_MUSIC_PACKAGE))
    }

    @Test
    fun theDesignEngineRendersAndKeepsItsBitmapSmall() {
        val preset = RemoteConfigApplier.widgetPresets(
            context
        ).firstOrNull() ?: run {
            WidgetPrefs.setRemoteConfigEnabled(context, true)
            apply(configJson(version = 2))
            RemoteConfigApplier.widgetPresets(context).first()
        }
        val bitmap = RemoteWidgetEngine.render(preset, 340f, 78f, art = null)
        assertTrue(bitmap.width <= RemoteWidgetEngine.MAX_PX)
        assertTrue(bitmap.height <= RemoteWidgetEngine.MAX_PX)
        // 背景のグラデーションが描かれている（左上と右下で色が違う）。
        // v3.3-beta3: 角は枠の形で切り抜かれて透明なので、中央の左右で比べる。
        // （プリセットのグラデーションは縦方向: 上と下で色が違う）
        val cx = bitmap.width / 2
        assertTrue(
            // プリセットの rounded_rect（5%〜95%）の外側で見る。
            bitmap.getPixel(cx, (bitmap.height * 0.03f).toInt()) !=
                bitmap.getPixel(cx, (bitmap.height * 0.97f).toInt())
        )
        // 2回目はキャッシュから同じ絵。
        assertTrue(bitmap === RemoteWidgetEngine.render(preset, 340f, 78f, art = null))
    }

    @Test
    fun theDesignEngineIgnoresUnknownElementsWithoutCrashing() {
        val elements = listOf(
            RemoteDesignElement("web_view", 0f, 0f, 1f, 1f, 0f, 0, 255, 0f, null)
        )
        val preset = RemoteWidgetPreset(
            id = "x", name = "x", renderer = "canvas_v1",
            background = null, backgroundColor = 0xFF000000.toInt(),
            elements = elements, components = RemoteDesignComponents()
        )
        val bitmap = RemoteWidgetEngine.render(preset, 100f, 100f, art = null)
        assertEquals(100 * 3, bitmap.width)
    }

    @Test
    fun existingDesignsPlayersAndLyricsStillWork() {
        for (design in listOf(
            M3Design.CLASSIC, M3Design.BLUR1, M3Design.TWOTONE,
            M3Design.CIRCLE, M3Design.CIRCLE_ART, M3Design.VINYL
        )) {
            assertTrue(design, M3Design.ALL.contains(design))
        }
        assertEquals(10, NowPlaying.SUPPORTED_PACKAGES.size)
        // 極端なタイミングでも window が落ちない。
        val lines = Lrc.parse("[00:00.00]a\n[00:20.00]b\n")
        val timing = RemoteLyricsTiming(
            introThresholdMs = 0, gapThresholdMs = 0, holdMs = 30_000,
            switchBeforeNextMs = 30_000
        )
        assertNotNull(Lrc.window(lines, 10_000L, 2, interlude = true, timing = timing))
    }

    // --------------------------------------------------------- ベータ版 --//

    @Test
    fun prereleaseVersionsSorting() {
        assertTrue(UpdateChecker.isNewer("3.3-beta1", "3.2.2"))
        assertTrue(UpdateChecker.isNewer("3.3-beta2", "3.3-beta1"))
        assertTrue(UpdateChecker.isNewer("3.3", "3.3-beta2"))
        assertFalse(UpdateChecker.isNewer("3.3-beta1", "3.3"))
        assertFalse(UpdateChecker.isNewer("3.2.2", "3.3-beta1"))
    }

    @Test
    fun theBetaChannelPicksTheNewestReleaseIncludingPrereleases() {
        val json = """
            [
              {"tag_name":"v3.2.2","draft":false,"prerelease":false,"body":"stable"},
              {"tag_name":"v3.3-beta1","draft":false,"prerelease":true,"body":"beta 1"},
              {"tag_name":"v3.3-beta2","draft":false,"prerelease":true,"body":"beta 2"},
              {"tag_name":"v4.0-beta9","draft":true,"prerelease":true,"body":"draft"}
            ]
        """.trimIndent()
        val result = UpdateChecker.checkFromList(json, "3.2.2")
        assertEquals("3.3-beta2", result.info?.versionName)
    }

    @Test
    fun theStableChannelIgnoresPrereleases() {
        val latest = """
            {"tag_name":"v3.3-beta2","draft":false,"prerelease":true,"body":"beta"}
        """.trimIndent()
        assertEquals(
            UpdateCheckResult.UP_TO_DATE,
            UpdateChecker.parseResult(latest, "3.2.2")
        )
    }

    @Test
    fun aBetaBuildGetsNoDowngradeNoticeWhileOff() {
        // 3.3-beta1 を入れた状態で OFF。安定版 3.2.2 しか無ければ通知しない。
        assertEquals(
            UpdateCheckResult.UP_TO_DATE,
            UpdateChecker.parseResult("{\"tag_name\":\"v3.2.2\"}", "3.3-beta1")
        )
    }

    // --------------------------------------------------------- プライバシー --//

    @Test
    fun remoteConfigSourcesNeverCollectIdentifiers() {
        val files = File("src/main/java/com/musicwidget/app").listFiles().orEmpty()
            .filter { it.name.startsWith("RemoteConfig") || it.name == "RemoteWidgetEngine.kt" }
        assertTrue(files.size >= 6)
        for (file in files) {
            // コメントは説明文なので除く（コードとして送っていないことを見る）。
            val text = file.readLines()
                .filterNot { line ->
                    val t = line.trim()
                    t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")
                }
                .joinToString("\n")
            for (banned in listOf(
                "ANDROID_ID", "AdvertisingId", "getImei", "getDeviceId",
                "Cookie", "Authorization", "addRequestProperty(\"X-"
            )) {
                assertFalse("${file.name} に $banned", text.contains(banned))
            }
        }
    }

    @Test
    fun remoteConfigIsFetchedAutomaticallyInsteadOfFromASettingsScreen() {
        // v3.3-beta7: 専用画面・ON/OFF・「今すぐ更新」を廃止し、標準機能として
        // バージョン確認と同時に裏で取得する。
        val sources = File("src/main/java/com/musicwidget/app").listFiles().orEmpty()
            .filter { it.extension == "kt" }
        assertFalse(
            "外部設定の専用画面が残っている",
            sources.any { it.name == "RemoteConfigScreen.kt" }
        )
        val appState = File("src/main/java/com/musicwidget/app/AppState.kt").readText()
        assertFalse("手動更新が残っている", appState.contains("fun updateRemoteConfig()"))
        assertFalse("ON/OFF の切り替えが残っている", appState.contains("fun setRemoteConfigEnabled("))
        // v3.3.2: 裏のスレッドへは applicationContext を渡す。
        assertTrue(
            "自動取得を呼んでいない",
            appState.contains("RemoteConfigManager.autoCheck(appContext)")
        )
        val routes = File("src/main/java/com/musicwidget/app/AppState.kt").readText()
        // v3.3: 完全初期化の失敗項目（ResetCleanup.REMOTE_CONFIG）は別物なので、
        // 画面のルート（Route.REMOTE_CONFIG）だけを見る。
        assertFalse("REMOTE_CONFIG ルートが残っている", routes.contains("Route.REMOTE_CONFIG"))
        // WorkManager などの定期実行は追加しない（起動時と、開いている間の6時間おき）。
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertFalse(manifest.contains("WorkManager"))
        assertFalse(manifest.contains("REMOTE_CONFIG"))
    }

    /**
     * v3.3-beta7 / v3.3.5: 自動取得は前回の試行から短い連打防止の間隔
     * （[RemoteConfigManager.AUTO_CHECK_INTERVAL_MS]）の間は通信しない。
     * 失敗しても記録し、起動のたびに再通信しないことも確かめる。
     */
    @Test
    fun theAutomaticRemoteConfigCheckIsThrottled() {
        RemoteConfigManager.clear(context)
        val json = configJson(7)
        val fetcher = FakeFetcher(
            mapOf(
                RemoteConfigRepository.CONFIG_URL to json,
                RemoteConfigRepository.SIGNATURE_URL to sign(json)
            )
        )
        val t0 = now
        assertTrue(
            "最初の自動取得が走らない",
            RemoteConfigManager.autoCheck(context, t0, fetcher, listOf(keys.public))
        )
        assertEquals("最初の取得で2回読んでいる", 2, fetcher.calls)
        // v3.3.5: 連打防止の短い間隔の内は通信しない。
        assertFalse(
            "間隔を空けずに再取得している",
            RemoteConfigManager.autoCheck(
                context, t0 + RemoteConfigManager.AUTO_CHECK_INTERVAL_MS - 1, fetcher,
                listOf(keys.public)
            )
        )
        assertEquals("間隔内に通信している", 2, fetcher.calls)
        // 6時間経てば取得する。
        assertTrue(
            "連打防止の間隔を過ぎても取得しない",
            RemoteConfigManager.autoCheck(
                context, t0 + RemoteConfigManager.AUTO_CHECK_INTERVAL_MS, fetcher,
                listOf(keys.public)
            )
        )
        assertEquals(4, fetcher.calls)
    }

    @Test
    fun theShippedSampleConfigIsSignedWithTheProductionKey() {
        val dir = listOf(
            File("remote-config"),
            File("../remote-config")
        ).firstOrNull { File(it, "config.json").exists() }
        org.junit.Assume.assumeTrue("配信ファイルが無い", dir != null)
        val json = File(dir, "config.json").readText()
        val sig = File(dir, "config.sig").readText()
        assertTrue(
            "本番公開鍵で署名を検証できない",
            RemoteConfigSignatureVerifier.verify(
                json.toByteArray(Charsets.UTF_8),
                sig,
                RemoteConfigSignatureVerifier.PRODUCTION_PUBLIC_KEYS.mapNotNull {
                    RemoteConfigSignatureVerifier.parseKey(it)
                }
            ).ok
        )
        // v3.3.2: 配信ファイルの generatedAt が更新されたので、固定の now ではなく
        // いまの時刻で検証する（generatedAt が未来すぎると INVALID になる）。
        assertTrue(
            RemoteConfigValidator.validate(json, System.currentTimeMillis(), 56)
                is RemoteConfigValidator.Result.Ok
        )
    }

    // ------------------------------------------------------------ 道具 --//

    private fun apply(json: String): RemoteConfigManager.UpdateOutcome {
        val signature = sign(json)
        return RemoteConfigManager.updateNow(
            context,
            FakeFetcher(
                mapOf(
                    RemoteConfigRepository.CONFIG_URL to json,
                    RemoteConfigRepository.SIGNATURE_URL to signature
                )
            ),
            now,
            listOf(keys.public)
        )
    }

    private class FakeFetcher(private val bodies: Map<String, String>) :
        RemoteConfigRepository.Fetcher {
        var calls = 0
        override fun get(url: String, maxBytes: Int): RemoteConfigRepository.FetchResult {
            calls++
            val body = bodies[url]
                ?: return RemoteConfigRepository.FetchResult(
                    false, RemoteConfigStatus.FETCH_FAILED
                )
            val bytes = body.toByteArray(Charsets.UTF_8)
            if (bytes.size > maxBytes) {
                return RemoteConfigRepository.FetchResult(false, RemoteConfigStatus.TOO_LARGE)
            }
            return RemoteConfigRepository.FetchResult(
                true, RemoteConfigStatus.OK, bytes
            )
        }
    }

    private fun generateKeys(): KeyPair {
        val generator = KeyPairGenerator.getInstance("EC")
        generator.initialize(ECGenParameterSpec("secp256r1"))
        return generator.generateKeyPair()
    }

    private fun sign(text: String, privateKey: java.security.PrivateKey = keys.private): String {
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(privateKey)
        signer.update(text.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(signer.sign(), Base64.NO_WRAP)
    }

    /**
     * テスト用の設定 JSON。値は本物の remote-config/config.json と同じ形。
     */
    private fun configJson(
        version: Int,
        generatedAt: String = "2026-12-01T00:00:00Z",
        expiresAt: String = "2029-11-01T00:00:00Z"
    ): String = """
        {
          "schemaVersion": 1,
          "configVersion": $version,
          "generatedAt": "$generatedAt",
          "expiresAt": "$expiresAt",
          "minAppVersionCode": 55,
          "colorPresets": [
            {
              "id": "midnight_blue",
              "name": "Midnight Blue",
              "backgroundColor": "#101827",
              "textColor": "#FFFFFF",
              "accentColor": "#6B9EFF",
              "gradient": {"type": "linear", "colors": ["#101827", "#253B61"], "angle": 90}
            },
            {
              "id": "sunset_amber",
              "name": "Sunset Amber",
              "backgroundColor": "#2A1A12",
              "textColor": "#FFF4E6",
              "accentColor": "#FFB35C"
            }
          ],
          "labSettings": {
            "interlude_intro_ms": 2000,
            "interlude_gap_ms": 8000,
            "interlude_hold_ms": 6000,
            "interlude_switch_before_next_ms": 2500
          },
          "tips": [
            {"id": "shape_grid", "title": "形は5列のグリッドから", "body": "35種類", "order": 1},
            {"id": "full_cover", "title": "全面ジャケット", "body": "写真だけ", "order": 2}
          ],
          "lyricsTiming": {
            "introThresholdMs": 2000,
            "gapThresholdMs": 8000,
            "holdMs": 6000,
            "switchBeforeNextMs": 2500,
            "fadeMs": 250,
            "offsetMs": 0,
            "refreshIntervalMs": 1000
          },
          "supportedApps": [],
          "titleNormalization": [
            {
              "id": "default_title_rules",
              "target": "title",
              "rules": [
                {"operation": "trim"},
                {"operation": "remove_suffix", "value": " - Remastered"},
                {"operation": "replace_literal", "from": "feat.", "to": "ft."}
              ]
            }
          ],
          "lyricsNormalization": [
            {
              "id": "default_lyrics_rules",
              "target": "lyrics",
              "rules": [
                {"operation": "trim"},
                {"operation": "remove_parenthetical_containing", "value": "Remaster"}
              ]
            }
          ],
          "widgetPresets": [
            {
              "id": "minimal_dark",
              "name": "Minimal Dark",
              "renderer": "canvas_v1",
              "background": {"type": "linear", "colors": ["#151515", "#343434"], "angle": 90},
              "elements": [
                {"type": "rounded_rect", "x": 0.05, "y": 0.05, "width": 0.9, "height": 0.9, "radius": 0.06, "color": "#303030"},
                {"type": "ring", "x": 0.06, "y": 0.06, "width": 0.88, "height": 0.88, "radius": 0.5, "color": "#55FFFFFF", "strokeWidth": 0.006}
              ],
              "components": {"title": true, "artist": true, "lyrics": false, "albumArt": true, "progress": true, "playPause": true}
            }
          ]
        }
    """.trimIndent()

    /** 前回の設定ファイルが残っているか（署名失敗で消さない）。 */
    /**
     * v3.3-beta2: 保存形式が「世代ディレクトリ＋current」になったので、
     * 「前回の設定が残っているか」は、保存済みの組が読めるかで確かめる。
     */
    private object WidgetConfigFiles {
        fun marker(context: android.content.Context): File? {
            val dir = File(context.filesDir, "remote_config")
            val current = File(dir, "current")
            if (!current.isFile) return null
            val gen = File(dir, current.readText().trim())
            return gen.takeIf { File(it, "config.json").isFile && File(it, "config.sig").isFile }
        }
    }
}
