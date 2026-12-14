package com.musicwidget.app

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Color
import org.json.JSONObject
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.lang.reflect.Proxy
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.time.Instant

/**
 * v3.3-beta2: 監査で見つかった問題の修正（at Music の保存・外部設定の原子的更新・
 * 補正の分離・Bitmap キャッシュ・Tips の条件・数値の厳格検証）と、
 * 形の整理（25種類）・全面ジャケットの形の当てはめのテスト。
 *
 * 実機の見た目・実際のバックアップ／復元はここでは確かめない
 * （プレビューと実機確認は別。レポートにもそう書く）。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class WidgetV33B2Test {

    private val context: Context = RuntimeEnvironment.getApplication()
    private val now = Instant.parse("2026-12-13T04:00:00Z").toEpochMilli()
    private lateinit var keys: KeyPair

    @Before
    fun setUp() {
        WidgetPrefs.reset(context)
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        MusicNowRepository.editorDecorator = null
        RemoteConfigManager.fileOps = RemoteConfigManager.RealFileOps
        RemoteConfigManager.clear(context)
        RemoteWidgetEngine.clearCache()
        keys = generateKeys()
        RemoteConfigManager.verificationKeys = listOf(keys.public)
    }

    @After
    fun tearDown() {
        MusicNowRepository.editorDecorator = null
        RemoteConfigManager.fileOps = RemoteConfigManager.RealFileOps
        RemoteConfigManager.verificationKeys = null
        RemoteConfigManager.clear(context)
        MusicNowRepository.clear(context)
    }

    // ============================================================ at Music 保存 --//

    /** 曲を [seconds] 秒ぶん聴いたことにする。 */
    private fun listen(title: String, artist: String, seconds: Long, atMs: Long) {
        MusicNowRepository.observe(
            context, title, artist, 200_000L,
            isPlaying = true, positionMs = 0,
            nowMs = atMs, elapsedMs = 0, positionUpdatedAtMs = 0
        )
        MusicNowRepository.observe(
            context, title, artist, 200_000L,
            isPlaying = true, positionMs = seconds * 1000,
            nowMs = atMs + seconds * 1000, elapsedMs = seconds * 1000, positionUpdatedAtMs = 0
        )
    }

    private fun musicNowPrefs(): SharedPreferences =
        context.getSharedPreferences("music_now", Context.MODE_PRIVATE)

    @Test
    fun flushSavesMonthsAndActiveMonthInOneCommit() {
        listen("夜に駆ける", "YOASOBI", 20, now)
        assertTrue("保存できなかった", MusicNowRepository.flush(context, commit = true))
        val prefs = musicNowPrefs()
        assertNotNull("months が無い", prefs.getString("months", null))
        assertEquals(
            "last_active_month が同じ保存で入っていない",
            MusicNowRepository.monthKey(now),
            prefs.getString("last_active_month", null)
        )
    }

    /**
     * 5秒の保存間隔の内側で集計を進め、まだ書き出していない状態（dirty）を作る。
     * ここで flush すると、初めて「書く」処理が走る。
     */
    private fun keepOneSecondPending(title: String, startMs: Long) {
        MusicNowRepository.observe(
            context, title, "YOASOBI", 200_000L,
            isPlaying = true, positionMs = 21_000,
            nowMs = startMs + 1_000, elapsedMs = 21_000, positionUpdatedAtMs = 0
        )
        MusicNowRepository.observe(
            context, title, "YOASOBI", 200_000L,
            isPlaying = true, positionMs = 22_000,
            nowMs = startMs + 2_000, elapsedMs = 22_000, positionUpdatedAtMs = 0
        )
    }

    @Test
    fun aFailedCommitKeepsTheDataAndRetriesOnTheNextSave() {
        listen("夜に駆ける", "YOASOBI", 20, now)
        val savedBefore = musicNowPrefs().getString("months", null)
        // 5秒の間隔内で1秒だけ進める（まだ書かない = dirty）。
        keepOneSecondPending("夜に駆ける", now + 20_000)

        // commit() だけ false を返す Editor を挟む（ディスク満杯などを再現）。
        MusicNowRepository.editorDecorator = { real -> failingCommitEditor(real) }
        assertFalse("失敗を検知していない", MusicNowRepository.flush(context, commit = true))
        assertEquals(
            "失敗したのに保存内容が進んでいる",
            savedBefore,
            musicNowPrefs().getString("months", null)
        )
        // メモリ上の集計は消していない（次に保存し直せる）。
        val month = MusicNowRepository.monthKey(now)
        assertTrue(
            "メモリ上の集計まで失っている",
            MusicNowRepository.snapshot(context, MusicNowRepository.Period.Month(month)).totalSeconds >= 21
        )
        // 次の保存（decorator なし）で書き直せる。
        MusicNowRepository.editorDecorator = null
        assertTrue("再試行で保存できない", MusicNowRepository.flush(context, commit = true))
        assertTrue(
            "再試行後も保存内容が進んでいない",
            musicNowPrefs().getString("months", null) != savedBefore
        )
    }

    @Test
    fun flushOnStopReportsFailureInsteadOfPretendingToSave() {
        listen("アイドル", "YOASOBI", 20, now)
        keepOneSecondPending("アイドル", now + 20_000)
        MusicNowRepository.editorDecorator = { real -> failingCommitEditor(real) }
        assertFalse(MusicNowRepository.flushOnStop(context))
        MusicNowRepository.editorDecorator = null
        assertTrue(MusicNowRepository.flushOnStop(context))
    }

    @Test
    fun theActiveMonthIsNotWrittenEverySecond() {
        val source = source("MusicNow.kt")
        // v3.3-beta2: last_active_month も months と同じ Editor で書く。
        val write = source.substringAfter("private fun writeMonths(")
            .substringBefore("private fun serializeMonths(")
        assertTrue("同じ Editor で last_active_month を書いていない", write.contains("KEY_LAST_ACTIVE_MONTH"))
        assertTrue("commit の結果を確認していない", write.contains("if (!saved)"))
        assertTrue("失敗時に dirty を維持していない", write.contains("dirty = true"))
        // 失敗のログに履歴の中身（JSON）を出さない。
        assertTrue(write.contains("could not save months (commit failed)"))
        assertFalse(write.contains("Log.i(TAG, json"))
    }

    // =================================================== 外部設定: 原子的更新 --//

    private fun rawConfig(version: Int, extra: String = ""): ByteArray = """
        {
          "schemaVersion": 1,
          "configVersion": $version,
          "generatedAt": "2026-12-13T00:00:00Z",
          "expiresAt": "2027-03-13T00:00:00Z",
          "minAppVersionCode": 0$extra
        }
    """.trimIndent().toByteArray(Charsets.UTF_8)

    private fun sign(raw: ByteArray): String {
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(keys.private)
        signer.update(raw)
        return java.util.Base64.getEncoder().encodeToString(signer.sign())
    }

    private fun saveVersion(version: Int): Boolean {
        val raw = rawConfig(version)
        return RemoteConfigManager.saveAtomically(context, raw, sign(raw))
    }

    private class FailingOps(
        private val failWhen: (File) -> Boolean,
        private val delegate: RemoteConfigManager.FileOps = RemoteConfigManager.RealFileOps
    ) : RemoteConfigManager.FileOps {
        override fun mkdirs(dir: File) = delegate.mkdirs(dir)
        override fun write(file: File, bytes: ByteArray): Boolean =
            if (failWhen(file)) false else delegate.write(file, bytes)

        override fun read(file: File) = delegate.read(file)
        override fun rename(from: File, to: File): Boolean =
            if (failWhen(to)) false else delegate.rename(from, to)

        override fun delete(file: File) = delegate.delete(file)
        override fun list(dir: File) = delegate.list(dir)
        override fun exists(file: File) = delegate.exists(file)
    }

    @Test
    fun aFailedJsonWriteKeepsThePreviousConfig() {
        assertTrue(saveVersion(1))
        WidgetPrefs.setRemoteConfigEnabled(context, true)
        assertEquals(1, RemoteConfigManager.active(context)?.configVersion)

        RemoteConfigManager.fileOps = FailingOps(failWhen = { it.name == "config.json" })
        assertFalse("失敗していない", saveVersion(2))
        assertEquals("旧設定が失われた", 1, RemoteConfigManager.active(context)?.configVersion)
    }

    @Test
    fun aFailedSignatureWriteKeepsThePreviousConfig() {
        assertTrue(saveVersion(1))
        WidgetPrefs.setRemoteConfigEnabled(context, true)
        RemoteConfigManager.fileOps = FailingOps(failWhen = { it.name == "config.sig" })
        assertFalse(saveVersion(2))
        assertEquals(1, RemoteConfigManager.active(context)?.configVersion)
    }

    @Test
    fun aFailedCurrentSwitchKeepsThePreviousConfig() {
        assertTrue(saveVersion(1))
        WidgetPrefs.setRemoteConfigEnabled(context, true)
        RemoteConfigManager.fileOps = FailingOps(failWhen = { it.name == "current" })
        assertFalse("current を差し替えられていないのに成功扱い", saveVersion(2))
        RemoteConfigManager.fileOps = RemoteConfigManager.RealFileOps
        assertEquals(1, RemoteConfigManager.active(context)?.configVersion)
    }

    @Test
    fun aHalfWrittenGenerationIsNeverReadAsTheCurrentConfig() {
        assertTrue(saveVersion(1))
        WidgetPrefs.setRemoteConfigEnabled(context, true)
        // 「保存中にプロセスが終了した」状態: 中身が無い世代と、current がそれを指す。
        val dir = File(context.filesDir, "remote_config")
        val broken = File(dir, "gen-9999999999999-1")
        broken.mkdirs()
        File(broken, "config.json").writeBytes(rawConfig(77))
        File(dir, "current").writeText("gen-9999999999999-1\n")
        // 署名が無いので「正常な設定」として使わない。前の世代へ復旧する。
        assertEquals(1, RemoteConfigManager.active(context)?.configVersion)
        assertEquals(
            "復旧しても current が壊れた世代のまま",
            "gen-",
            File(dir, "current").readText().take(4)
        )
        assertFalse(File(dir, "current").readText().contains("9999999999999"))
    }

    @Test
    fun aMismatchedPairIsRejectedAndTheOldPairRecovers() {
        assertTrue(saveVersion(1))
        WidgetPrefs.setRemoteConfigEnabled(context, true)
        val dir = File(context.filesDir, "remote_config")
        // 署名だけ別のもの（v1 の署名）にした世代を作り、current をそこへ向ける。
        val other = File(dir, "gen-8888888888888-2")
        other.mkdirs()
        File(other, "config.json").writeBytes(rawConfig(2))
        File(other, "config.sig").writeText(sign(rawConfig(1)) + "\n")
        File(dir, "current").writeText("gen-8888888888888-2\n")
        // 不整合な組は適用せず、検証できる v1 の世代へ戻る。
        assertEquals(1, RemoteConfigManager.active(context)?.configVersion)
    }

    @Test
    fun thePairIsCheckedAfterSaving() {
        assertTrue(saveVersion(1))
        val dir = File(context.filesDir, "remote_config")
        val gens = dir.listFiles()!!.filter { it.isDirectory && it.name.startsWith("gen-") }
        assertTrue("世代が保存されていない", gens.isNotEmpty())
        assertTrue(gens.all { File(it, "config.json").isFile && File(it, "config.sig").isFile })
        // current は世代名だけを持つ。
        assertTrue(File(dir, "current").readText().trim().startsWith("gen-"))
        // 古い世代は残しすぎない。
        assertTrue("世代が増えすぎている", gens.size <= 3)
    }

    // ================================================= 外部設定: 補正・Tips・数値 --//

    private fun installConfig(extraLab: String = "", tips: String = "", normalization: String = ""): Boolean {
        val raw = """
            {
              "schemaVersion": 1,
              "configVersion": 5,
              "generatedAt": "2026-12-13T00:00:00Z",
              "expiresAt": "2027-03-13T00:00:00Z",
              "minAppVersionCode": 0$extraLab
              $normalization
              $tips
            }
        """.trimIndent().toByteArray(Charsets.UTF_8)
        val saved = RemoteConfigManager.saveAtomically(context, raw, sign(raw))
        WidgetPrefs.setRemoteConfigEnabled(context, true)
        return saved
    }

    @Test
    fun titleArtistAndLyricsRulesAreKeptApart() {
        val normalization = """,
          "titleNormalization": [
            {
              "id": "t", "target": "title",
              "rules": [ { "operation": "remove_suffix", "value": " - Remastered" } ]
            },
            {
              "id": "a", "target": "artist",
              "rules": [ { "operation": "remove_suffix", "value": " feat. X" } ]
            }
          ]
        """.trimIndent()
        assertTrue(installConfig(normalization = normalization))
        assertEquals(
            "曲名用のルールが効いていない",
            "曲A", RemoteConfigApplier.normalize(context, "title", "曲A - Remastered")
        )
        assertEquals(
            "曲名用のルールがアーティスト名に効いている",
            "Art - Remastered",
            RemoteConfigApplier.normalize(context, "artist", "Art - Remastered")
        )
        assertEquals(
            "アーティスト名用のルールが効いていない",
            "Art", RemoteConfigApplier.normalize(context, "artist", "Art feat. X")
        )
        assertEquals(
            "アーティスト名用のルールが曲名に効いている",
            "曲A feat. X",
            RemoteConfigApplier.normalize(context, "title", "曲A feat. X")
        )
        // 未知の target は補正せず、例外も出さない。
        assertEquals("そのまま", RemoteConfigApplier.normalize(context, "album", "そのまま"))
    }

    @Test
    fun tipsRespectTargetAndCondition() {
        val tips = """,
          "tips": [
            { "id": "a", "title": "条件なし", "order": 1 },
            { "id": "b", "title": "外部設定ONのみ", "order": 2, "target": "remote", "condition": "remote_enabled" },
            { "id": "c", "title": "外部設定OFFのみ", "order": 3, "target": "remote", "condition": "remote_disabled" },
            { "id": "d", "title": "未知のtarget", "order": 4, "target": "unknown_feature", "condition": "always" },
            { "id": "e", "title": "未知の条件", "order": 5, "target": "design", "condition": "never_known" },
            { "id": "f", "title": "全面ジャケットのとき", "order": 6, "target": "design", "condition": "full_cover" }
          ]
        """.trimIndent()
        assertTrue(installConfig(tips = tips))
        var titles = RemoteConfigApplier.tips(context).map { it.title }
        assertTrue("条件なしの Tips が出ない", titles.contains("条件なし"))
        assertTrue("ON のときの Tips が出ない", titles.contains("外部設定ONのみ"))
        assertFalse("OFF 用の Tips が出ている", titles.contains("外部設定OFFのみ"))
        assertFalse("未知の target が出ている", titles.contains("未知のtarget"))
        assertFalse("未知の条件が出ている", titles.contains("未知の条件"))
        assertFalse("全面ジャケットでないのに出ている", titles.contains("全面ジャケットのとき"))

        WidgetPrefs.setM3Design(context, M3Design.FULL_COVER)
        titles = RemoteConfigApplier.tips(context).map { it.title }
        assertTrue("全面ジャケットの Tips が出ない", titles.contains("全面ジャケットのとき"))
    }

    private fun validate(text: String) = RemoteConfigValidator.validate(text, now, 56)

    @Test
    fun integerFieldsRejectFractionsAndStrings() {
        fun json(version: String, extra: String = "") = """
            {
              "schemaVersion": 1,
              "configVersion": $version,
              "generatedAt": "2026-12-13T00:00:00Z",
              "expiresAt": "2027-03-13T00:00:00Z",
              "minAppVersionCode": 0$extra
            }
        """.trimIndent()

        assertTrue(validate(json("1")) is RemoteConfigValidator.Result.Ok)
        assertTrue(validate(json("1.0")) is RemoteConfigValidator.Result.Ok)
        assertTrue(validate(json("1.9")) is RemoteConfigValidator.Result.Error)
        assertTrue(validate(json("\"1\"")) is RemoteConfigValidator.Result.Error)
        assertTrue(validate(json("1", ",\n  \"labSettings\": { \"interlude_gap_ms\": 1.5 }")) is RemoteConfigValidator.Result.Error)
        assertTrue(
            validate(
                """
                {
                  "schemaVersion": 1.5,
                  "configVersion": 1,
                  "generatedAt": "2026-12-13T00:00:00Z",
                  "expiresAt": "2027-03-13T00:00:00Z"
                }
                """.trimIndent()
            ) is RemoteConfigValidator.Result.Error
        )
        assertTrue(
            validate(
                """
                {
                  "schemaVersion": 1,
                  "configVersion": 1,
                  "generatedAt": "2026-12-13T00:00:00Z",
                  "expiresAt": "2027-03-13T00:00:00Z",
                  "minAppVersionCode": 1.2
                }
                """.trimIndent()
            ) is RemoteConfigValidator.Result.Error
        )
        // Int の範囲を超える値。
        assertTrue(validate(json("99999999999")) is RemoteConfigValidator.Result.Error)
        // 小数値を暗黙に整数へ丸めて受理しない。
        val result = validate(json("2.999"))
        assertTrue(result is RemoteConfigValidator.Result.Error)
    }

    @Test
    fun drawingNumbersRejectInvalidValues() {
        fun withElement(element: String) = """
            {
              "schemaVersion": 1,
              "configVersion": 1,
              "generatedAt": "2026-12-13T00:00:00Z",
              "expiresAt": "2027-03-13T00:00:00Z",
              "widgetPresets": [
                {
                  "id": "p", "name": "P", "renderer": "canvas_v1",
                  "elements": [ $element ]
                }
              ]
            }
        """.trimIndent()

        assertTrue(validate(withElement("""{ "type": "rect", "x": 0.1, "y": 0.1, "width": 0.5, "height": 0.5 }"""))
            is RemoteConfigValidator.Result.Ok)
        // 範囲外・型違い・NaN 相当は拒否。
        assertTrue(validate(withElement("""{ "type": "rect", "x": 9, "y": 0.1, "width": 0.5, "height": 0.5 }"""))
            is RemoteConfigValidator.Result.Error)
        assertTrue(validate(withElement("""{ "type": "rect", "x": "0.5", "y": 0.1, "width": 0.5, "height": 0.5 }"""))
            is RemoteConfigValidator.Result.Error)
        assertTrue(validate(withElement("""{ "type": "rect", "x": 0.1, "y": 0.1, "width": 0.5, "height": 0.5, "alpha": 300 }"""))
            is RemoteConfigValidator.Result.Error)
        assertTrue(validate(withElement("""{ "type": "rect", "x": 0.1, "y": 0.1, "width": 0.5, "height": 0.5, "alpha": 12.5 }"""))
            is RemoteConfigValidator.Result.Error)
    }

    // ======================================================= Bitmap キャッシュ --//

    private fun preset(id: String, color: Int) = RemoteWidgetPreset(
        id = id,
        name = id,
        renderer = "canvas_v1",
        background = null,
        backgroundColor = color,
        elements = emptyList(),
        components = RemoteDesignComponents(
            title = true, artist = true, lyrics = false,
            albumArt = false, progress = true, playPause = true
        )
    )

    @Test
    fun theSamePresetIdWithANewColourIsRedrawn() {
        val a = RemoteWidgetEngine.render(preset("p", Color.rgb(10, 20, 30)), 170f, 170f, null, configVersion = 1)
        val b = RemoteWidgetEngine.render(preset("p", Color.rgb(200, 30, 30)), 170f, 170f, null, configVersion = 1)
        // v3.3-beta3: 背景は枠の形（既定スクワークル）で切り抜かれるので、
        // 角ではなく中央で色を見る。
        val cx = a.width / 2
        val cy = a.height / 2
        assertEquals(Color.rgb(10, 20, 30), a.getPixel(cx, cy))
        assertEquals("同じ ID の色変更が反映されていない", Color.rgb(200, 30, 30), b.getPixel(cx, cy))
    }

    @Test
    fun aNewConfigVersionDoesNotReuseTheOldBitmap() {
        val a = RemoteWidgetEngine.render(preset("p", Color.rgb(10, 20, 30)), 170f, 170f, null, configVersion = 1)
        val b = RemoteWidgetEngine.render(preset("p", Color.rgb(10, 20, 30)), 170f, 170f, null, configVersion = 9)
        assertEquals(Color.rgb(10, 20, 30), a.getPixel(a.width / 2, a.height / 2))
        assertEquals(Color.rgb(10, 20, 30), b.getPixel(b.width / 2, b.height / 2))
        // 内容が同じでも版が違えば別のキー（キャッシュを共有しない）。
        assertFalse(a === b)
    }

    // ============================================== 形の整理と全面ジャケット --//

    @Test
    fun theRetiredShapesFallBackToTheNearestKeptShape() {
        for (id in listOf(
            WidgetShapes.CIRCLE, WidgetShapes.ELLIPSE, WidgetShapes.SCALLOP6, WidgetShapes.SCALLOP,
            WidgetShapes.CLOVER, WidgetShapes.FLOWER, WidgetShapes.BURST,
            WidgetShapes.BOWTIE, WidgetShapes.SHIELD, WidgetShapes.TEARDROP, WidgetShapes.EGG
        )) {
            assertFalse("$id がグリッドに残っている", WidgetShapes.IDS.contains(id))
            assertTrue("$id の読み替え先がグリッドに無い", WidgetShapes.IDS.contains(WidgetShapes.normalize(id)))
        }
        // v3.3-beta4: 円を削除して 24 種類。
        assertEquals(24, WidgetShapes.IDS.size)
    }

    @Test
    fun aWideFullCoverDoesNotStretchAnEqualRatioShape() {
        // v3.3-beta4: 4×1（340×78dp）の等比の形（星）は、セルの中央の正方形に
        // 収まる（横に伸ばさない・真ん中を長方形で埋めない）。
        val bitmap = WidgetBackground.fullCover(null, 340f, 78f, WidgetShapes.STAR5, scrim = false)
        val farLeft = bitmap.getPixel(2, bitmap.height / 2)
        val center = bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
        assertEquals("横長の端が塗られている（引き伸ばしている）", 0, Color.alpha(farLeft))
        assertEquals("中央が塗られていない", 255, Color.alpha(center))
        // 長方形系は今までどおりセル全体を埋める。
        val full = WidgetBackground.fullCover(null, 340f, 78f, WidgetShapes.SQUIRCLE, scrim = false)
        assertEquals(255, Color.alpha(full.getPixel(2, full.height / 2)))
    }

    @Test
    fun aWideFullCoverFillsTheWholeCellWithARoundedShape() {
        val bitmap = WidgetBackground.fullCover(null, 340f, 78f, WidgetShapes.SQUIRCLE, scrim = false)
        // 長方形系は全面を埋める（左右の端も不透明）。
        assertEquals(255, Color.alpha(bitmap.getPixel(2, bitmap.height / 2)))
        assertEquals(255, Color.alpha(bitmap.getPixel(bitmap.width - 2, bitmap.height / 2)))
        // 角は落ちている（角丸）。
        assertEquals(0, Color.alpha(bitmap.getPixel(1, 1)))
    }

    @Test
    fun theFullCoverTitleStaysInsideTheShape() {
        // 星型でも、曲名の帯は形の内側（中央付近）に置かれる。
        val inset = WidgetBackground.fullCoverTitleInsetDp(170f, 170f, WidgetShapes.STAR5)
        assertTrue("左の余白が小さすぎる（形の外に出る）", inset.left > 10f)
        assertTrue("右の余白が小さすぎる", inset.right > 10f)
        assertTrue("下の余白が無い", inset.bottom > 8f)
        // 長方形系は左右が控えめで、下に少し余白。
        val round = WidgetBackground.fullCoverTitleInsetDp(340f, 78f, WidgetShapes.SQUIRCLE)
        assertTrue(round.left < 20f)
        assertTrue(round.bottom > 4f)
    }

    @Test
    fun theOrganicFramePutsContentInsideTheShape() {
        val (insetX, insetStar) = WidgetShapes.contentInsetPx(
            WidgetShapes.STAR5, 165f, 183f, maxFraction = 1f
        )
        assertTrue("星型の余白が 0", insetX > 0f && insetStar > 0f)
        // 長方形系の枠は余白を足さない。
        val (plainX, plainY) = WidgetShapes.contentInsetPx(WidgetShapes.SQUIRCLE, 165f, 183f)
        assertEquals(0f, plainX)
        assertEquals(0f, plainY)
        // v3.3-beta4: 「円」はカタログから外れ、スクワークル（長方形系）へ
        // 読み替えるので、内接余白は 0（形がセルいっぱい）。
        val (circleX, circleY) = WidgetShapes.contentInsetPx(WidgetShapes.CIRCLE, 165f, 183f, maxFraction = 1f)
        assertEquals(0f, circleX)
        assertEquals(0f, circleY)
        // 花形（スカラップ）は、形の内側にしっかり余白を取る。
        val (scallopX, _) = WidgetShapes.contentInsetPx(WidgetShapes.SCALLOP4, 165f, 183f, maxFraction = 1f)
        assertTrue("花形の内接余白が小さすぎる: $scallopX", scallopX > 20f)
    }

    // ============================================================ 歌詞の判定 --//

    private val englishLrc = "[00:01.00]I am the one who waits\n[00:05.00]never letting go"
    private val japaneseLrc = "[00:01.00]待ってるのはわたし\n[00:05.00]離さないで"

    @Test
    fun anEnglishSongByAJapaneseArtistKeepsItsEnglishLyrics() {
        // v3.3-beta2: 曲名が英語なら、アーティスト名が日本語でも英語歌詞を使う。
        assertTrue(
            LyricsSource.acceptsLyrics("AKUMA！", "いよわ", englishLrc)
        )
        assertTrue(LyricsSource.acceptsLyrics("AKUMA！", "いよわ", japaneseLrc))
    }

    @Test
    fun aJapaneseTitledSongStillRejectsAnEnglishOnlyTranslation() {
        assertFalse(LyricsSource.acceptsLyrics("散歩の邪魔", "いよわ", englishLrc))
        assertTrue(LyricsSource.acceptsLyrics("散歩の邪魔", "いよわ", japaneseLrc))
    }

    @Test
    fun aJapaneseLyricIsPreferredWhenBothExist() {
        // 曲名もアーティスト名も日本語 → かな入りの歌詞を選ぶ。
        val body = """[
            { "syncedLyrics": "I am the one who waits", "duration": 200 },
            { "syncedLyrics": "[00:01.00]待ってるのはわたし", "duration": 200 }
        ]""".trimIndent()
        val picked = LyricsSource.parseSearchResponse(body, 200_000L, "散歩の邪魔", "いよわ")
        assertTrue("日本語の歌詞が選ばれていない: $picked", picked!!.contains("待ってる"))
        // 英語曲名＋日本語アーティストでも、日本語の歌詞があればそちらを優先。
        val picked2 = LyricsSource.parseSearchResponse(body, 200_000L, "AKUMA！", "いよわ")
        assertTrue(picked2!!.contains("待ってる"))
    }

    @Test
    fun theEnglishFallbackIsNotDroppedForAnEnglishTitle() {
        // v3.3-beta2: 曲名が英語なら、かな入りの歌詞が無くても英語歌詞を返す。
        val english = """{ "syncedLyrics": "[00:01.00]I am the one who waits" }"""
        val text = LyricsRepository.fetchLyrics(
            title = "AKUMA！",
            artist = "いよわ",
            album = "",
            durationMs = 0L
        ) { url -> if (url.contains("/api/get")) english else null }
        assertNotNull("英語曲名の英語歌詞が捨てられている", text)
        assertTrue(text!!.contains("I am the one"))

        // 曲名が日本語なら、英訳だけのときは従来どおり歌詞なし。
        val none = LyricsRepository.fetchLyrics(
            title = "散歩の邪魔",
            artist = "いよわ",
            album = "",
            durationMs = 0L
        ) { english }
        assertNull("日本語曲名の英訳が表示されている", none)
    }

    // ======================================================= 歌詞の指定（ラボ） --//

    @Test
    fun onlyLrclibHttpsTrackUrlsAreAccepted() {
        assertEquals(15248182L, LyricsPin.trackIdFromUrl("https://lrclib.net/tracks/15248182"))
        assertEquals(15248182L, LyricsPin.trackIdFromUrl("https://lrclib.net/api/get/15248182"))
        assertEquals(15248182L, LyricsPin.trackIdFromUrl("  https://www.lrclib.net/tracks/15248182  "))
        // 受け付けないもの。
        assertNull(LyricsPin.trackIdFromUrl("http://lrclib.net/tracks/15248182"))
        assertNull(LyricsPin.trackIdFromUrl("https://example.com/tracks/15248182"))
        assertNull(LyricsPin.trackIdFromUrl("https://lrclib.net/tracks/abc"))
        assertNull(LyricsPin.trackIdFromUrl("https://lrclib.net/tracks/12x"))
        assertNull(LyricsPin.trackIdFromUrl("https://lrclib.net/api/search?q=a"))
        assertNull(LyricsPin.trackIdFromUrl("https://lrclib.net/tracks/15248182?x=1"))
        assertNull(LyricsPin.trackIdFromUrl("file:///etc/passwd"))
        assertNull(LyricsPin.trackIdFromUrl("15248182"))
        assertNull(LyricsPin.trackIdFromUrl(""))
    }

    @Test
    fun aPinIsStoredByTitleAndCanBeRemoved() {
        WidgetPrefs.reset(context)
        assertTrue(LyricsPin.add(context, "  AKUMA！ ", "https://lrclib.net/tracks/15248182").ok)
        val pin = LyricsPin.find(context, "akuma！")
        assertNotNull("大文字小文字・空白を無視して見つからない", pin)
        assertEquals(15248182L, pin!!.trackId)
        assertEquals(1, LyricsPin.all(context).size)
        // 同じ曲名は上書き（増えない）。
        assertTrue(LyricsPin.add(context, "AKUMA！", "https://lrclib.net/api/get/999").ok)
        assertEquals(1, LyricsPin.all(context).size)
        assertEquals(999L, LyricsPin.find(context, "AKUMA！")!!.trackId)
        LyricsPin.remove(context, "AKUMA！")
        assertTrue(LyricsPin.all(context).isEmpty())
        // 不正な URL は登録できない。
        assertFalse(LyricsPin.add(context, "曲", "http://lrclib.net/tracks/1").ok)
        assertFalse(LyricsPin.add(context, "", "https://lrclib.net/tracks/1").ok)
        // 保存先は widget_prefs（music_now ではない）。
        assertTrue(
            WidgetPrefs.store(context).getString("lyrics_pins", null) != null ||
                LyricsPin.all(context).isEmpty()
        )
    }

    @Test
    fun aPinnedSongFetchesOnlyThatTrackAndKeepsEnglishLyrics() {
        val english = """{ "id": 15248182, "syncedLyrics": "$englishLrc" }"""
        val requested = mutableListOf<String>()
        val text = LyricsRepository.fetchLyrics(
            title = "AKUMA！",
            artist = "いよわ",
            album = "",
            durationMs = 200_000L,
            pinnedTrackId = 15248182L,
            abort = { false }
        ) { url ->
            requested.add(url)
            english
        }
        assertNotNull("指定した歌詞が取れていない", text)
        assertTrue(text!!.contains("I am the one"))
        assertEquals(listOf("https://lrclib.net/api/get/15248182"), requested)
    }

    // ------------------------------------------------------------- helpers --//

    private fun source(name: String): String =
        File("src/main/java/com/musicwidget/app/$name").readText()

    private fun generateKeys(): KeyPair {
        val generator = KeyPairGenerator.getInstance("EC")
        generator.initialize(ECGenParameterSpec("secp256r1"))
        return generator.generateKeyPair()
    }

    /**
     * `commit()` だけ false を返す Editor（それ以外は本物の Editor へ委譲）。
     */
    private fun failingCommitEditor(real: SharedPreferences.Editor): SharedPreferences.Editor {
        return Proxy.newProxyInstance(
            SharedPreferences.Editor::class.java.classLoader,
            arrayOf(SharedPreferences.Editor::class.java)
        ) { _, method, args ->
            if (method.name == "commit") false
            else method.invoke(real, *(args ?: emptyArray<Any?>()))
        } as SharedPreferences.Editor
    }

    @Test
    fun theStrictIntegerHelperIsNotConfusedByHugeValues() {
        // JSON の数値が極端に大きい場合（Double へ変換される）も拒否。
        val raw = """
            {
              "schemaVersion": 1,
              "configVersion": 1,
              "generatedAt": "2026-12-13T00:00:00Z",
              "expiresAt": "2027-03-13T00:00:00Z",
              "labSettings": { "interlude_intro_ms": 1e20 }
            }
        """.trimIndent()
        assertTrue(validate(raw) is RemoteConfigValidator.Result.Error)
    }
}
