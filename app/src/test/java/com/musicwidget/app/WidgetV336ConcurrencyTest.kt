package com.musicwidget.app

import android.content.Context
import java.io.File
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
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

/**
 * v3.3.6 回帰テスト: 外部設定（RemoteConfigManager）の並行処理・完全初期化との競合。
 *
 *  - 取得中に clear() されても古い取得結果が再保存されない
 *  - 複数取得が同時に完了しても古いバージョンが新しい設定を上書きしない
 *  - clear() と updateNow() が競合してもデータ整合性が維持される
 *  - リセット後に新しく開始した取得は正常に保存できる
 *  - Activity 再生成で複数の取得が発生しても正常に動作する
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WidgetV336ConcurrencyTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()
    private lateinit var keys: KeyPair

    @Before
    fun setUp() {
        RemoteConfigManager.fileOps = RemoteConfigManager.RealFileOps
        RemoteConfigManager.verificationKeys = null
        RemoteConfigManager.clear(context)
        WidgetPrefs.reset(context)
        DiagnosticLog.resetForTest()
        keys = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        RemoteConfigManager.verificationKeys = listOf(keys.public)
    }

    @After
    fun tearDown() {
        RemoteConfigManager.fileOps = RemoteConfigManager.RealFileOps
        RemoteConfigManager.verificationKeys = null
        RemoteConfigManager.clear(context)
        WidgetPrefs.reset(context)
        DiagnosticLog.resetForTest()
    }

    // ------------------------------------------------------------ helpers --//

    private fun configJson(version: Int, note: String = ""): String = """
        {
          "schemaVersion": 1,
          "configVersion": $version,
          "generatedAt": "2026-12-10T00:00:00Z",
          "expiresAt": "2027-03-13T00:00:00Z",
          "minAppVersionCode": 0,
          "supportedApps": [],
          "tips": []
        }
    """.trimIndent() + if (note.isEmpty()) "" else "\n"

    private fun sign(json: String): String {
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(keys.private)
        signer.update(json.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(signer.sign())
    }

    private fun configDir(): File = File(context.filesDir, "remote_config")

    private fun configFileCount(): Int =
        configDir().walkTopDown().count { it.isFile }

    /** 決まった JSON と署名を返す偽の取得（fetchBoth は config → sig の順に呼ぶ）。 */
    private inner class MapFetcher(private val json: String) : RemoteConfigRepository.Fetcher {
        private val signature = sign(json)
        val calls = AtomicInteger(0)
        override fun get(url: String, maxBytes: Int): RemoteConfigRepository.FetchResult {
            calls.incrementAndGet()
            return when (url) {
                RemoteConfigRepository.CONFIG_URL ->
                    RemoteConfigRepository.FetchResult(true, RemoteConfigStatus.OK, json.toByteArray(Charsets.UTF_8))
                RemoteConfigRepository.SIGNATURE_URL ->
                    RemoteConfigRepository.FetchResult(true, RemoteConfigStatus.OK, signature.toByteArray(Charsets.UTF_8))
                else -> RemoteConfigRepository.FetchResult(false, RemoteConfigStatus.FETCH_FAILED)
            }
        }
    }

    /**
     * config の取得で止まる偽の取得。テストが [release] を開くまで updateNow は
     * 通信の途中（ロックの外）で待つ。
     */
    private inner class GatedFetcher(private val json: String) : RemoteConfigRepository.Fetcher {
        private val signature = sign(json)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        override fun get(url: String, maxBytes: Int): RemoteConfigRepository.FetchResult {
            if (url == RemoteConfigRepository.CONFIG_URL) {
                started.countDown()
                // テストが「取得中」の状態を作ってから解放する。
                if (!release.await(15, TimeUnit.SECONDS)) {
                    return RemoteConfigRepository.FetchResult(false, RemoteConfigStatus.FETCH_FAILED)
                }
            }
            return when (url) {
                RemoteConfigRepository.CONFIG_URL ->
                    RemoteConfigRepository.FetchResult(true, RemoteConfigStatus.OK, json.toByteArray(Charsets.UTF_8))
                RemoteConfigRepository.SIGNATURE_URL ->
                    RemoteConfigRepository.FetchResult(true, RemoteConfigStatus.OK, signature.toByteArray(Charsets.UTF_8))
                else -> RemoteConfigRepository.FetchResult(false, RemoteConfigStatus.FETCH_FAILED)
            }
        }
    }

    private fun runInThread(block: () -> Unit): Thread = Thread(block, "test-remote-config").apply {
        isDaemon = true
        start()
    }

    private fun assertNoConfigFiles() {
        assertEquals("リセット後に外部設定のファイルが残っている", 0, configFileCount())
    }

    private fun assertSavedVersion(version: Int, requireOkStatus: Boolean = true) {
        val active = RemoteConfigManager.active(context)
        assertNotNull("active() が設定を読めない", active)
        assertEquals("保存された configVersion が違う", version, active!!.configVersion)
        assertEquals(version, WidgetPrefs.remoteConfigVersion(context))
        if (requireOkStatus) {
            assertEquals(RemoteConfigStatus.OK, WidgetPrefs.remoteConfigStatus(context))
        } else {
            // 同時実行では、あとから完了した古い取得が ROLLBACK を記録することがある
            // （保存済みの設定と版は新しいまま）。
            assertTrue(
                "想定外の状態: ${WidgetPrefs.remoteConfigStatus(context)}",
                WidgetPrefs.remoteConfigStatus(context) in setOf(
                    RemoteConfigStatus.OK, RemoteConfigStatus.ROLLBACK
                )
            )
        }
        assertTrue("ファイルが保存されていない", configFileCount() > 0)
    }

    // ============================== 1. 取得中に完全初期化 ==================== //

    @Test
    fun fetchInProgressIsDiscardedWhenFullResetClearsBeforeItCompletes() {
        // 最初は v1 が保存されている状態にする。
        val initial = RemoteConfigManager.updateNow(context, MapFetcher(configJson(1)))
        assertEquals(RemoteConfigStatus.OK, initial.status)
        assertSavedVersion(1)

        // v2 の取得を始めて、通信の途中で止める。
        val gated = GatedFetcher(configJson(2))
        val started = CountDownLatch(1)
        var staleStatus: String? = null
        val worker = runInThread {
            val outcome = RemoteConfigManager.updateNow(context, gated)
            staleStatus = outcome.status
            started.countDown()
        }
        assertTrue("取得が始まらない", gated.started.await(5, TimeUnit.SECONDS))

        // 取得中に完全初期化（clear）。世代番号が進み、ファイルと状態が消える。
        assertTrue("clear が失敗した", RemoteConfigManager.clear(context))
        assertNoConfigFiles()
        assertEquals(0, WidgetPrefs.remoteConfigVersion(context))
        assertEquals(RemoteConfigStatus.NONE, WidgetPrefs.remoteConfigStatus(context))

        // 古い取得を完了させる。完了しても保存・状態更新はされない。
        gated.release.countDown()
        assertTrue("古い取得が終わらない", started.await(5, TimeUnit.SECONDS))
        worker.join(5_000)
        assertEquals(
            "リセット前に始まった取得が破棄されていない",
            RemoteConfigStatus.STALE,
            staleStatus
        )
        assertNoConfigFiles()
        assertNull("古い設定が active() で復活している", RemoteConfigManager.active(context))
        assertEquals("古い取得がバージョンを戻している", 0, WidgetPrefs.remoteConfigVersion(context))
        assertEquals(RemoteConfigStatus.NONE, WidgetPrefs.remoteConfigStatus(context))
    }

    // ============================== 2. 複数取得の同時実行 =================== //

    @Test
    fun concurrentFetchesDoNotOverwriteNewerConfigWithOlderVersion() {
        // 古い v1 の取得を先に始めて止める。
        val oldFetch = GatedFetcher(configJson(1))
        var oldStatus: String? = null
        val oldDone = CountDownLatch(1)
        val oldWorker = runInThread {
            oldStatus = RemoteConfigManager.updateNow(context, oldFetch).status
            oldDone.countDown()
        }
        assertTrue("古い取得が始まらない", oldFetch.started.await(5, TimeUnit.SECONDS))

        // 並行して新しい v2 の取得が完了する。
        val newStatus = RemoteConfigManager.updateNow(context, MapFetcher(configJson(2))).status
        assertEquals(RemoteConfigStatus.OK, newStatus)
        assertSavedVersion(2)

        // あとから古い v1 の取得が完了しても、v2 を上書きしない。
        oldFetch.release.countDown()
        assertTrue("古い取得が終わらない", oldDone.await(5, TimeUnit.SECONDS))
        oldWorker.join(5_000)
        assertEquals(
            "古いバージョンが新しい設定を上書きしている",
            RemoteConfigStatus.ROLLBACK,
            oldStatus
        )
        // 古い取得は ROLLBACK として拒否され、保存済みの新しい設定（v2）はそのまま。
        assertSavedVersion(2, requireOkStatus = false)
    }

    // ============================== 3. clear と updateNow の競合 ============= //

    @Test
    fun clearAndUpdateNowRaceKeepsDataConsistent() {
        // (a) 取得が通信中のときに clear が入る場合。
        val gated = GatedFetcher(configJson(7))
        var gatedStatus: String? = null
        val gatedDone = CountDownLatch(1)
        val gatedWorker = runInThread {
            gatedStatus = RemoteConfigManager.updateNow(context, gated).status
            gatedDone.countDown()
        }
        assertTrue(gated.started.await(5, TimeUnit.SECONDS))
        RemoteConfigManager.clear(context)
        gated.release.countDown()
        assertTrue(gatedDone.await(5, TimeUnit.SECONDS))
        gatedWorker.join(5_000)
        assertEquals(RemoteConfigStatus.STALE, gatedStatus)
        assertNoConfigFiles()
        assertNull(RemoteConfigManager.active(context))
        assertEquals(0, WidgetPrefs.remoteConfigVersion(context))

        // (b) 保存と clear が同時に走る場合を繰り返す。最終状態は必ず
        //     「完全にリセット済み（版0・ファイルなし・active なし）」か
        //     「新しい版が正しく保存済み（署名検証も通る）」のどちらかで、
        //     中途半端な状態（版だけ残る・壊れたファイルが残る）にならない。
        val expectedVersion = 10
        val expectedStatuses = setOf(RemoteConfigStatus.OK, RemoteConfigStatus.STALE)
        repeat(12) { round ->
            val gate = CountDownLatch(1)
            var status: String? = null
            val worker = runInThread {
                gate.await(5, TimeUnit.SECONDS)
                status = RemoteConfigManager.updateNow(
                    context, MapFetcher(configJson(expectedVersion))
                ).status
            }
            val clearer = runInThread {
                gate.await(5, TimeUnit.SECONDS)
                RemoteConfigManager.clear(context)
            }
            gate.countDown()
            worker.join(10_000)
            clearer.join(10_000)
            assertFalse("取得スレッドが残っている", worker.isAlive)
            assertFalse("clear スレッドが残っている", clearer.isAlive)

            assertTrue(
                "想定外の結果 status=$status (round=$round)",
                status == null || status in expectedStatuses
            )
            val version = WidgetPrefs.remoteConfigVersion(context)
            val active = RemoteConfigManager.active(context)
            val dirEmpty = configFileCount() == 0
            if (version == 0) {
                assertNull("版0なのに設定が読める (round=$round)", active)
                assertTrue("版0なのにファイルが残っている (round=$round)", dirEmpty)
                assertEquals(RemoteConfigStatus.NONE, WidgetPrefs.remoteConfigStatus(context))
            } else {
                assertEquals("保存された版が違う (round=$round)", expectedVersion, version)
                assertNotNull("版があるのに設定が読めない (round=$round)", active)
                assertEquals(expectedVersion, active!!.configVersion)
                assertFalse("設定があるのにファイルが無い (round=$round)", dirEmpty)
                assertEquals(RemoteConfigStatus.OK, WidgetPrefs.remoteConfigStatus(context))
            }
        }
    }

    // ============================== 4. リセット後の新規取得 ================= //

    @Test
    fun fetchStartedAfterResetSavesNormally() {
        // 先に v1 を保存しておく。
        assertEquals(RemoteConfigStatus.OK, RemoteConfigManager.updateNow(context, MapFetcher(configJson(1))).status)
        assertSavedVersion(1)

        // 取得中のリセットで古い取得（v2）を破棄する。
        val gated = GatedFetcher(configJson(2))
        var staleStatus: String? = null
        val staleDone = CountDownLatch(1)
        val staleWorker = runInThread {
            staleStatus = RemoteConfigManager.updateNow(context, gated).status
            staleDone.countDown()
        }
        assertTrue(gated.started.await(5, TimeUnit.SECONDS))
        assertTrue(RemoteConfigManager.clear(context))
        gated.release.countDown()
        assertTrue(staleDone.await(5, TimeUnit.SECONDS))
        staleWorker.join(5_000)
        assertEquals(RemoteConfigStatus.STALE, staleStatus)
        assertNoConfigFiles()

        // リセット後に新しく始めた取得（v3）は正常に保存でき、active() も読める。
        val after = RemoteConfigManager.updateNow(context, MapFetcher(configJson(3)))
        assertEquals("リセット後の取得が保存できない", RemoteConfigStatus.OK, after.status)
        assertSavedVersion(3)
        // 署名検証・内容検証・状態表示も従来どおり機能する。
        assertEquals(3, RemoteConfigManager.state(context).version)
        assertEquals(RemoteConfigStatus.OK, RemoteConfigManager.state(context).status)
        assertTrue(RemoteConfigManager.state(context).applied)
    }

    // ============================== 5. Activity 再生成の複数取得 ============= //

    @Test
    fun activityRecreationConcurrentFetchesCompleteConsistently() {
        // 複数の AppState（Activity 再生成で残った古い処理 + 新しい処理）から
        // 同じ時刻に自動取得が呼ばれても、連打防止の確認はロック内なので
        // 実際の通信は1回だけになり、残りはスキップされる。
        val shared = MapFetcher(configJson(4))
        val sameNow = 1_800_000_000_000L
        val gate = CountDownLatch(1)
        val successes = AtomicInteger(0)
        val threads = (1..4).map {
            runInThread {
                gate.await(5, TimeUnit.SECONDS)
                if (RemoteConfigManager.autoCheck(context, sameNow, shared)) {
                    successes.incrementAndGet()
                }
            }
        }
        gate.countDown()
        threads.forEach { it.join(10_000) }
        threads.forEach { assertFalse("自動取得スレッドが残っている", it.isAlive) }
        assertEquals("同じ時刻の自動取得が1回に絞られていない", 1, successes.get())
        assertEquals("同時に複数の通信が走っている", 2, shared.calls.get())
        assertSavedVersion(4)

        // さらに、再生成の前後で複数の updateNow が同時に走っても、
        // 一番新しい版が残り、ファイルと状態が壊れない。
        RemoteConfigManager.clear(context)
        val versions = listOf(10, 13, 11, 12, 14)
        val barrier = CountDownLatch(1)
        val results = java.util.Collections.synchronizedMap(HashMap<Int, String>())
        val workers = versions.map { v ->
            runInThread {
                barrier.await(5, TimeUnit.SECONDS)
                results[v] = RemoteConfigManager.updateNow(context, MapFetcher(configJson(v))).status
            }
        }
        barrier.countDown()
        workers.forEach { it.join(10_000) }
        workers.forEach { assertFalse("取得スレッドが残っている", it.isAlive) }

        // 各取得は OK か ROLLBACK のどちらかで、失敗（破壊）は無い。
        results.values.forEach { status ->
            assertTrue("想定外の結果: $status", status == RemoteConfigStatus.OK || status == RemoteConfigStatus.ROLLBACK)
        }
        // 最終状態は必ず最新版 14 で整合している（署名検証も通る active() が読める）。
        assertSavedVersion(14, requireOkStatus = false)
        assertEquals("最新版の取得が成功していない: $results", RemoteConfigStatus.OK, results[14])
    }

    // ============================== 6. clear 失敗後の古い取得 ================ //

    /**
     * Gemini 事後レビュー提案の追加テスト。
     * clear() がファイルを消せず失敗した（purgePending=true）状態で、リセット前に始まった
     * 古い取得が完了しても STALE で破棄され、purgePending を誤って解除しないこと。
     */
    @Test
    fun staleFetchAfterFailedClearDoesNotClearPurgePending() {
        val initial = RemoteConfigManager.updateNow(context, MapFetcher(configJson(1)))
        assertEquals(RemoteConfigStatus.OK, initial.status)
        assertSavedVersion(1)

        val gated = GatedFetcher(configJson(2))
        var staleStatus: String? = null
        val done = CountDownLatch(1)
        val worker = runInThread {
            staleStatus = RemoteConfigManager.updateNow(context, gated).status
            done.countDown()
        }
        assertTrue(gated.started.await(5, TimeUnit.SECONDS))

        // 削除だけ失敗する FileOps に差し替えて clear() を失敗させる。
        val real = RemoteConfigManager.RealFileOps
        RemoteConfigManager.fileOps = object : RemoteConfigManager.FileOps {
            override fun mkdirs(dir: File): Boolean = real.mkdirs(dir)
            override fun write(file: File, bytes: ByteArray): Boolean = real.write(file, bytes)
            override fun read(file: File): ByteArray? = real.read(file)
            override fun rename(from: File, to: File): Boolean = real.rename(from, to)
            override fun delete(file: File): Boolean = false
            override fun list(dir: File): List<File> = real.list(dir)
            override fun exists(file: File): Boolean = real.exists(file)
        }
        assertFalse("削除失敗なのに clear が成功した", RemoteConfigManager.clear(context))
        assertTrue("失敗した clear で purgePending が立っていない",
            WidgetPrefs.remoteConfigPurgePending(context))
        assertNull("purgePending 中なのに古い設定が読める", RemoteConfigManager.active(context))

        // 古い取得が後から完了しても保存されず、purgePending も解除されない。
        gated.release.countDown()
        assertTrue(done.await(5, TimeUnit.SECONDS))
        worker.join(5_000)
        assertEquals(RemoteConfigStatus.STALE, staleStatus)
        assertTrue("古い取得が purgePending を解除した",
            WidgetPrefs.remoteConfigPurgePending(context))
        assertNull("古い取得後に設定が読める", RemoteConfigManager.active(context))
        assertEquals(0, WidgetPrefs.remoteConfigVersion(context))
        assertEquals(RemoteConfigStatus.NONE, WidgetPrefs.remoteConfigStatus(context))

        // 次の clear() は成功し、ファイルも消えて purgePending が解ける。
        RemoteConfigManager.fileOps = real
        assertTrue(RemoteConfigManager.clear(context))
        assertFalse(WidgetPrefs.remoteConfigPurgePending(context))
        assertNoConfigFiles()
    }
}
