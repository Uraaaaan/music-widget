package com.musicwidget.app

import android.content.Context
import android.util.Log
import java.io.File
import java.security.MessageDigest
import java.security.PublicKey

/**
 * v3.3-beta1: 外部設定の保存と適用の入口。
 *
 * 流れ: 取得（[RemoteConfigRepository]）→ 署名検証
 * （[RemoteConfigSignatureVerifier]）→ JSON 検証（[RemoteConfigValidator]）
 * → 巻き戻し確認 → 新しい世代ディレクトリへ保存 → `current` を差し替え。
 *
 * 失敗したときは **前回の正常な設定を壊さない**。外部設定が未取得・旧バージョンの OFF 保存値のときは
 * ファイルを参照しない（APK 内の標準設定で動く）。
 *
 * v3.3-beta2: JSON と署名を **1つの世代ディレクトリにまとめて** 保存する。
 *
 *  - `filesDir/remote_config/gen-<世代>/config.json` と `config.sig` を対で書く。
 *  - 両方を書き終えて、読み直して署名を検証できたときだけ、`current` の
 *    中身（世代名）を差し替える。JSON と署名を別々のファイルとして順に
 *    置き換える方式は使わない（片方だけ新しくなる状態を作らない）。
 *  - 途中で失敗・強制終了しても、`current` は前の世代を指したままなので、
 *    壊れた組を「正常な設定」として読み込まない。次回起動時は `current` が
 *    壊れていれば、新しい世代から順に検証し直して復旧する。
 *  - 保存が成功するまで古い世代は消さない。
 *
 * 保存先はアプリ専用領域（`filesDir/remote_config/`）だけ。Android の自動
 * バックアップの対象にもしない（バックアップ XML は `music_now.xml` だけ）。
 */
object RemoteConfigManager {

    private const val TAG = "RemoteConfig"
    private const val DIR = "remote_config"
    private const val FILE_CONFIG = "config.json"
    private const val FILE_SIG = "config.sig"
    private const val FILE_CURRENT = "current"
    private const val FILE_CURRENT_TEMP = "current.tmp"
    private const val GEN_PREFIX = "gen-"

    /** 残す世代の上限（現在＋予備2つ）。 */
    private const val MAX_GENERATIONS = 3

    /**
     * ファイル操作の差し替え口（**テスト専用**。通常は [RealFileOps]）。
     *
     * 保存途中の失敗（一時ファイルの書き込み失敗・置換失敗・例外）を
     * 注入して、「旧設定が残るか」を確かめるために使う。
     */
    internal interface FileOps {
        fun mkdirs(dir: File): Boolean
        fun write(file: File, bytes: ByteArray): Boolean
        fun read(file: File): ByteArray?
        fun rename(from: File, to: File): Boolean
        fun delete(file: File): Boolean
        fun list(dir: File): List<File>
        fun exists(file: File): Boolean
    }

    internal object RealFileOps : FileOps {
        override fun mkdirs(dir: File): Boolean = dir.isDirectory || dir.mkdirs()
        override fun write(file: File, bytes: ByteArray): Boolean = try {
            file.writeBytes(bytes)
            true
        } catch (t: Throwable) {
            false
        }

        override fun read(file: File): ByteArray? = try {
            if (file.isFile) file.readBytes() else null
        } catch (t: Throwable) {
            null
        }

        override fun rename(from: File, to: File): Boolean = try {
            from.renameTo(to)
        } catch (t: Throwable) {
            false
        }

        override fun delete(file: File): Boolean = try {
            if (!file.exists()) true else file.delete()
        } catch (t: Throwable) {
            false
        }

        override fun list(dir: File): List<File> = try {
            dir.listFiles()?.toList() ?: emptyList()
        } catch (t: Throwable) {
            emptyList()
        }

        override fun exists(file: File): Boolean = try {
            file.exists()
        } catch (t: Throwable) {
            false
        }
    }

    @Volatile
    internal var fileOps: FileOps = RealFileOps

    /** 読み込んだ設定のキャッシュ（ファイルが変わったら読み直す）。 */
    @Volatile
    private var cached: RemoteConfig? = null
    @Volatile
    private var cachedStamp: String = ""

    /**
     * v3.3.6: 外部設定の状態変更（検証結果の反映・保存・削除・キャッシュ）を
     * プロセス全体で直列化する単一ロック。
     *
     * 通信（[RemoteConfigRepository.fetchBoth]）はこのロックの外で行い、通信待ちで
     * 画面表示や完全初期化（[clear]）を止めない。ロックの中では、取得結果を適用して
     * よいかの世代確認・署名/内容の検証・バージョン検証・保存・状態更新までを
     * 原子的に一括で行う。
     */
    private val stateLock = Any()

    /**
     * v3.3.6: 完全初期化（[clear]）のたびに進む世代番号。
     *
     * [updateNow] は通信を始める前にこの値を控え、状態変更の直前に取り直して一致を
     * 確かめる。リセット開始後に古い取得が完了して設定を再保存するのを防ぐ
     * （Activity の dispose には依存しない）。
     */
    private var resetGeneration = 0L

    /**
     * 検証に使う公開鍵の差し替え（**テスト専用**。通常は null）。
     * 実機のリリースでは APK 内の公開鍵だけを使う。
     */
    @Volatile
    internal var verificationKeys: List<PublicKey>? = null

    data class UpdateOutcome(val status: String, val state: RemoteConfigState)

    /**
     * v3.3.5: 自動取得の「連打防止」の最小間隔（10秒）。
     *
     * 以前は 6時間に1回の制限で、アプリを開き直しても新しいお知らせをすぐ
     * 拾えなかった。v3.3.5 からはアプリを開くたび（起動・フォアグラウンド復帰）に
     * 取得しに行き、この短い間隔だけ連続の再取得を抑える。
     */
    const val AUTO_CHECK_INTERVAL_MS: Long = 10_000L

    /**
     * v3.3.5: アプリを開いている間の定期確認の間隔（従来どおり6時間）。
     * 開き直さなくても、長時間開いているときはこの間隔で更新を拾う。
     */
    const val PERIODIC_CHECK_INTERVAL_MS: Long = 6L * 60L * 60L * 1000L

    /**
     * v3.3-beta7: 外部設定は「標準機能」になった。
     *
     * 以前は専用画面の「外部設定を利用する」（初期 OFF）で切り替えていたが、
     * その画面・スイッチを廃止した。以前の保存値が OFF（未設定を含む）でも、
     * 取得した設定（署名・期限・内容を検証したもの）を使う。
     */
    @Suppress("UNUSED_PARAMETER")
    fun isEnabled(context: Context): Boolean = true

    /**
     * v3.3-beta7 / v3.3.5: 裏の自動取得。前回の試行から [AUTO_CHECK_INTERVAL_MS]
     * （ごく短い連打防止の間隔）以内なら何もしない。それ以外は毎回取りに行く。
     *
     * 見つかった設定が前回と同じ（configVersion も内容も同じ）でも、保存と検証は
     * 行う（`OK` を返す）。失敗しても今の設定は壊れない。
     *
     * @return 新しい設定を保存できたら true
     */
    fun autoCheck(
        context: Context,
        now: Long = System.currentTimeMillis(),
        fetcher: RemoteConfigRepository.Fetcher = RemoteConfigRepository.defaultFetcher(),
        keys: List<PublicKey> = verificationKeys ?: RemoteConfigSignatureVerifier.activeKeys()
    ): Boolean {
        // v3.3.6: 連打防止の確認と「試行した」記録を同じロック内で行う
        // （複数 AppState から同時に呼ばれても両方が通信を始めない）。
        val throttled = synchronized(stateLock) {
            val last = WidgetPrefs.remoteConfigLastAttempt(context)
            if (last > 0L && now >= last && now - last < AUTO_CHECK_INTERVAL_MS) {
                true
            } else {
                // 試行したことを先に残す（失敗しても、起動のたびに再通信しない）。
                WidgetPrefs.setRemoteConfigLastAttempt(context, now)
                false
            }
        }
        if (throttled) {
            DiagnosticLog.add("config", "autoCheck skipped (throttle)")
            return false
        }
        val outcome = try {
            updateNow(context, fetcher, now, keys)
        } catch (t: Throwable) {
            Log.i(TAG, "auto check failed: ${t.javaClass.simpleName}")
            DiagnosticLog.add("config", "autoCheck failed: ${t.javaClass.simpleName}")
            return false
        }
        return outcome.status == RemoteConfigStatus.OK
    }

    /** いまの状態（設定画面の表示用）。 */
    fun state(context: Context): RemoteConfigState = synchronized(stateLock) {
        val enabled = isEnabled(context)
        val config = if (enabled) active(context) else null
        RemoteConfigState(
            enabled = enabled,
            status = WidgetPrefs.remoteConfigStatus(context),
            version = if (config != null) config.configVersion else WidgetPrefs.remoteConfigVersion(context),
            fetchedAt = WidgetPrefs.remoteConfigFetchedAt(context),
            expiresAt = config?.expiresAt ?: 0L,
            applied = config != null,
            fromCache = config != null && WidgetPrefs.remoteConfigStatus(context) != RemoteConfigStatus.NONE
        )
    }

    /**
     * いま有効な設定（OFF・未取得・期限切れ・検証失敗なら null）。
     *
     * 期限切れの設定は使わない（APK 内の標準設定へ戻す）。オフラインでも
     * 有効期限内なら、最後に正常取得した設定を使える。
     *
     * v3.3.6: ファイル・キャッシュの読み書きが保存・削除と競合しないよう、
     * すべて [stateLock] の中で行う。
     */
    fun active(context: Context): RemoteConfig? = synchronized(stateLock) {
        if (!isEnabled(context)) return@synchronized null
        // v3.3（指示書 4-1）: 完全初期化で古いファイルを消せなかった間は、
        // 残っている設定を読まない（「削除できなかったのに古い設定が効く」状態を
        // 作らない）。次に clear() が成功するか、新しい設定を保存できた時点で解ける。
        if (WidgetPrefs.remoteConfigPurgePending(context)) return@synchronized null
        val pair = readStoredPair(context) ?: return@synchronized null
        val stamp = pair.stamp
        // v3.3.2 (F-03): キャッシュを返すときも、期限を読み出すたびに確かめる。
        // 以前は検証済みの `config` をそのまま返していたため、アプリを開いたまま
        // 期限を跨ぐと、期限切れのプリセット・お知らせ・補正ルールが効き続けた
        // （6時間おきの自動取得まで）。期限切れなら捨てて EXPIRED にする。
        cached?.let { hit ->
            if (stamp == cachedStamp) {
                if (hit.expiresAt in 1..System.currentTimeMillis()) {
                    cached = null
                    cachedStamp = ""
                    WidgetPrefs.setRemoteConfigStatus(context, RemoteConfigStatus.EXPIRED)
                    return@synchronized null
                }
                return@synchronized hit
            }
        }
        if (pair.raw.size > RemoteConfigRepository.MAX_CONFIG_BYTES) {
            WidgetPrefs.setRemoteConfigStatus(context, RemoteConfigStatus.TOO_LARGE)
            return@synchronized null
        }
        val keys = verificationKeys ?: RemoteConfigSignatureVerifier.activeKeys()
        if (!RemoteConfigSignatureVerifier.verify(pair.raw, pair.signature, keys).ok) {
            WidgetPrefs.setRemoteConfigStatus(context, RemoteConfigStatus.SIGNATURE_FAILED)
            return@synchronized null
        }
        val text = try {
            String(pair.raw, Charsets.UTF_8)
        } catch (t: Throwable) {
            return@synchronized null
        }
        val config = when (val result = RemoteConfigValidator.validate(text)) {
            is RemoteConfigValidator.Result.Ok -> result.config
            is RemoteConfigValidator.Result.Error -> {
                WidgetPrefs.setRemoteConfigStatus(context, result.status)
                return@synchronized null
            }
        }
        // v3.3-beta3: 取得後に期限が切れた設定は使わない（検証時だけではなく、
        // 読み出すたびに確かめる）。期限切れなら APK 側の標準設定へ戻す。
        if (config.expiresAt in 1..System.currentTimeMillis()) {
            WidgetPrefs.setRemoteConfigStatus(context, RemoteConfigStatus.EXPIRED)
            return@synchronized null
        }
        cached = config
        cachedStamp = stamp
        return@synchronized config
    }

    /**
     * 設定を取得・検証して保存する。
     *
     * v3.3-beta7: 呼び出すのは裏の自動取得（[autoCheck]）だけ。以前の
     * 「今すぐ更新」（設定画面のボタン）は廃止した。
     *
     * v3.3.6: 通信はロックの外、取得結果の適用（世代確認・署名/内容の検証・
     * バージョン検証・保存・状態更新）は [stateLock] の中で原子的一括に行う。
     *  - 開始後に完全初期化（[clear]）されていたら、結果は保存せず破棄する（[RemoteConfigStatus.STALE]）。
     *  - 複数の取得が同時に完了しても、ロック内で保存済みバージョンと比べ直すので、
     *    古いバージョンが新しい設定を上書きしない。
     */
    fun updateNow(
        context: Context,
        fetcher: RemoteConfigRepository.Fetcher = RemoteConfigRepository.defaultFetcher(),
        now: Long = System.currentTimeMillis(),
        /** 検証に使う公開鍵（テストで差し替える。既定は APK 内の鍵）。 */
        keys: List<PublicKey> = verificationKeys ?: RemoteConfigSignatureVerifier.activeKeys()
    ): UpdateOutcome {
        if (!isEnabled(context)) {
            return UpdateOutcome(RemoteConfigStatus.DISABLED, state(context))
        }
        val startGeneration = synchronized(stateLock) { resetGeneration }
        DiagnosticLog.add("config", "fetch start generation=$startGeneration")
        val pair = RemoteConfigRepository.fetchBoth(fetcher)
        var applied = false
        val outcome = synchronized(stateLock) {
            // リセットが始まっていたら、古い取得結果は保存も状態更新もしない。
            if (startGeneration != resetGeneration) {
                DiagnosticLog.add(
                    "config",
                    "stale fetch discarded generation=$startGeneration now=$resetGeneration"
                )
                return@synchronized UpdateOutcome(RemoteConfigStatus.STALE, state(context))
            }
            if (!pair.ok || pair.config == null || pair.signature == null) {
                WidgetPrefs.setRemoteConfigStatus(context, pair.status)
                DiagnosticLog.add("config", "fetch failed status=${pair.status}")
                return@synchronized UpdateOutcome(pair.status, state(context))
            }
            val raw = pair.config
            if (raw.size > RemoteConfigRepository.MAX_CONFIG_BYTES) {
                WidgetPrefs.setRemoteConfigStatus(context, RemoteConfigStatus.TOO_LARGE)
                DiagnosticLog.add("config", "config too large bytes=${raw.size}")
                return@synchronized UpdateOutcome(RemoteConfigStatus.TOO_LARGE, state(context))
            }
            // 署名検証は **取得したバイト列そのもの** に対して行う。
            val verified = RemoteConfigSignatureVerifier.verify(raw, pair.signature, keys)
            if (!verified.ok) {
                WidgetPrefs.setRemoteConfigStatus(context, RemoteConfigStatus.SIGNATURE_FAILED)
                DiagnosticLog.add("config", "signature failed reason=${verified.reason}")
                return@synchronized UpdateOutcome(RemoteConfigStatus.SIGNATURE_FAILED, state(context))
            }
            DiagnosticLog.add(
                "config",
                "signature ok bytes=${raw.size} sigChars=${pair.signature.trim().length}"
            )
            val text = try {
                String(raw, Charsets.UTF_8)
            } catch (t: Throwable) {
                WidgetPrefs.setRemoteConfigStatus(context, RemoteConfigStatus.INVALID)
                return@synchronized UpdateOutcome(RemoteConfigStatus.INVALID, state(context))
            }
            val config = when (val result = RemoteConfigValidator.validate(text, now)) {
                is RemoteConfigValidator.Result.Ok -> result.config
                is RemoteConfigValidator.Result.Error -> {
                    WidgetPrefs.setRemoteConfigStatus(context, result.status)
                    DiagnosticLog.add("config", "invalid status=${result.status}")
                    return@synchronized UpdateOutcome(result.status, state(context))
                }
            }
            // バージョン検証〜保存完了〜状態更新まで同じロック内（原子的）。
            val storedVersion = WidgetPrefs.remoteConfigVersion(context)
            val digest = sha256(raw)
            if (config.configVersion < storedVersion) {
                WidgetPrefs.setRemoteConfigStatus(context, RemoteConfigStatus.ROLLBACK)
                DiagnosticLog.add("config", "rollback version=${config.configVersion} stored=$storedVersion")
                return@synchronized UpdateOutcome(RemoteConfigStatus.ROLLBACK, state(context))
            }
            if (config.configVersion == storedVersion && storedVersion > 0 &&
                digest != WidgetPrefs.remoteConfigDigest(context)
            ) {
                // 同じ configVersion で内容が違う = 異常（改ざん・配信事故）。
                WidgetPrefs.setRemoteConfigStatus(context, RemoteConfigStatus.ROLLBACK)
                DiagnosticLog.add(
                    "config",
                    "rollback same version content changed version=${config.configVersion}"
                )
                return@synchronized UpdateOutcome(RemoteConfigStatus.ROLLBACK, state(context))
            }
            if (!saveAtomicallyLocked(context, raw, pair.signature)) {
                WidgetPrefs.setRemoteConfigStatus(context, RemoteConfigStatus.FETCH_FAILED)
                DiagnosticLog.add("config", "save failed version=${config.configVersion}")
                return@synchronized UpdateOutcome(RemoteConfigStatus.FETCH_FAILED, state(context))
            }
            WidgetPrefs.setRemoteConfigVersion(context, config.configVersion)
            WidgetPrefs.setRemoteConfigFetchedAt(context, now)
            WidgetPrefs.setRemoteConfigDigest(context, digest)
            WidgetPrefs.setRemoteConfigStatus(context, RemoteConfigStatus.OK)
            DiagnosticLog.add(
                "config",
                "applied version=${config.configVersion} expiresAt=${config.expiresAt}"
            )
            cached = null
            cachedStamp = ""
            applied = true
            UpdateOutcome(RemoteConfigStatus.OK, state(context))
        }
        if (applied) {
            // v3.3-beta2: 新しい設定が効いた瞬間に、古い背景 Bitmap・面を捨てる。
            // 外部コンポーネントの呼び出しはロックの外で行う。
            RemoteWidgetEngine.clearCache()
            M3Canvas.clearSurfaceCache()
        }
        return outcome
    }

    /**
     * 完全初期化（設定のリセット）で呼ぶ。保存した設定と状態を消す。
     *
     * v3.3（指示書 4-1）: 戻り値を Boolean にした。以前は `deleteTree()` の
     * 削除結果を確かめず、例外も握りつぶして「設定を初期化した」ことにしていた。
     * ディレクトリやファイルを1つでも消せなかったら false を返し、
     * `remote_config_purge_pending` を立てて [active] が残った設定を読まないように
     * する（次回の clear() 成功、または新しい設定の保存まで）。
     *
     * @return 保存ファイルをすべて消せたら true（元から無い場合も true）
     */
    fun clear(context: Context): Boolean {
        var generation = 0L
        var ok = false
        synchronized(stateLock) {
            // v3.3.6: 最初に世代番号を進める。これより前に始まった取得（updateNow）は
            // 完了しても世代が合わないため保存できない。
            resetGeneration++
            generation = resetGeneration
            val dir = directory(context)
            val removed = try {
                if (fileOps.exists(dir)) deleteTree(dir) else true
            } catch (t: Throwable) {
                Log.i(TAG, "clear failed: ${t.javaClass.simpleName}")
                false
            }
            // 「戻り値が true でも、まだ残っている」取りこぼしを防ぐため、最後に確かめる。
            val gone = try {
                !fileOps.exists(dir)
            } catch (t: Throwable) {
                false
            }
            ok = removed && gone
            // 消せなかったときは、古い外部設定を読まない状態を残す（プロセスを
            // 再起動しても、残ったファイルを有効な設定として読み込まない）。
            WidgetPrefs.setRemoteConfigPurgePending(context, !ok)
            WidgetPrefs.setRemoteConfigVersion(context, 0)
            WidgetPrefs.setRemoteConfigFetchedAt(context, 0L)
            WidgetPrefs.setRemoteConfigDigest(context, "")
            WidgetPrefs.setRemoteConfigStatus(context, RemoteConfigStatus.NONE)
            WidgetPrefs.setRemoteConfigLastAttempt(context, 0L)
            WidgetPrefs.setRemoteColorPreset(context, "")
            WidgetPrefs.setRemoteWidgetPreset(context, "")
            // 画面・ウィジェットが使っている古い設定（読み込み済みのキャッシュ）も捨てる。
            cached = null
            cachedStamp = ""
        }
        DiagnosticLog.add("config", "clear generation=$generation ok=$ok")
        // 外部コンポーネントの呼び出しはロックの外で行う。
        RemoteWidgetEngine.clearCache()
        M3Canvas.clearSurfaceCache()
        return ok
    }

    // ------------------------------------------------------------ 保存 --//

    private fun directory(context: Context) = File(context.filesDir, DIR)

    /**
     * v3.3（指示書 4-1）: 中身から順に消し、**消せたかどうか** を返す。
     *
     * 以前は `fileOps.delete(child)` の戻り値を捨てていたため、消せないファイルが
     * あっても黙って進み、ディレクトリだけ残ることがあった。いまは1つでも
     * 消せなければ false（呼び出し側が失敗として扱う）。
     */
    private fun deleteTree(dir: File): Boolean {
        var ok = true
        for (child in fileOps.list(dir)) {
            val removed = if (fileOps.list(child).isNotEmpty()) {
                deleteTree(child)
            } else {
                fileOps.delete(child)
            }
            if (!removed) ok = false
        }
        if (!fileOps.delete(dir)) ok = false
        return ok
    }

    private fun currentFile(context: Context) = File(directory(context), FILE_CURRENT)

    /** `gen-` で始まる世代ディレクトリ（新しい順）。 */
    private fun generations(context: Context): List<File> =
        fileOps.list(directory(context))
            .filter { it.isDirectory && it.name.startsWith(GEN_PREFIX) }
            .sortedByDescending { it.name }

    /** 保存済みの1組（JSON と署名）。 */
    private class StoredPair(
        val raw: ByteArray,
        val signature: String,
        val stamp: String,
        val generation: String
    )

    /**
     * 保存済みの組を読む。壊れていれば、新しい世代から順に検証し直して復旧する。
     *
     * - `current` が指す世代が読める・署名が通る → それを使う。
     * - だめなら、ほかの世代を新しい順に試し、通ったものを `current` に戻す。
     * - `current` が無い（v3.3-beta1 の保存形式）なら、ルートの
     *   `config.json` / `config.sig` をそのまま読む（次の保存で世代へ移行）。
     */
    private fun readStoredPair(context: Context): StoredPair? {
        val dir = directory(context)
        val keys = verificationKeys ?: RemoteConfigSignatureVerifier.activeKeys()
        val current = readGeneration(context, currentName(context))
        if (current != null && verifies(current, keys)) return current

        // current が壊れている: 新しい世代から順に試す。
        for (gen in generations(context)) {
            val candidate = readGeneration(context, gen.name) ?: continue
            if (!verifies(candidate, keys)) continue
            // 復旧: 検証できた世代を current にする（次の起動でも同じ設定）。
            writeCurrent(context, gen.name)
            return candidate
        }

        // v3.3-beta1 の保存形式（ルート直下）からの読み込み。
        val legacyRaw = fileOps.read(File(dir, FILE_CONFIG))
        val legacySig = fileOps.read(File(dir, FILE_SIG))?.toString(Charsets.UTF_8)?.trim()
        if (legacyRaw != null && !legacySig.isNullOrBlank()) {
            val legacy = StoredPair(
                raw = legacyRaw,
                signature = legacySig,
                stamp = "legacy:${legacyRaw.size}:${sha256(legacyRaw)}",
                generation = "legacy"
            )
            if (verifies(legacy, keys)) return legacy
        }
        return null
    }

    private fun currentName(context: Context): String? {
        val bytes = fileOps.read(currentFile(context)) ?: return null
        val name = try {
            String(bytes, Charsets.UTF_8).trim()
        } catch (t: Throwable) {
            return null
        }
        // 世代名は gen-<数字>-<数字> だけを受け付ける（パス移動を防ぐ）。
        return if (GEN_PATTERN.matches(name)) name else null
    }

    private fun readGeneration(context: Context, name: String?): StoredPair? {
        if (name == null) return null
        val gen = File(directory(context), name)
        val raw = fileOps.read(File(gen, FILE_CONFIG)) ?: return null
        val sig = fileOps.read(File(gen, FILE_SIG))?.toString(Charsets.UTF_8)?.trim() ?: return null
        if (sig.isBlank()) return null
        return StoredPair(
            raw = raw,
            signature = sig,
            stamp = "gen:$name:${raw.size}:${sha256(raw)}",
            generation = name
        )
    }

    private fun verifies(pair: StoredPair, keys: List<PublicKey>): Boolean =
        RemoteConfigSignatureVerifier.verify(pair.raw, pair.signature, keys).ok

    /**
     * 新しい世代ディレクトリに JSON と署名を対で書き、検証できたら `current` を差し替える。
     *
     * どの段階で失敗しても、`current` は前の世代を指したままなので
     * 前回の正常な設定がそのまま使える。成功するまで古い世代は消さない。
     */
    internal fun saveAtomically(context: Context, raw: ByteArray, signature: String): Boolean =
        synchronized(stateLock) { saveAtomicallyLocked(context, raw, signature) }

    /** [stateLock] を取得した状態で呼ぶ保存本体（[updateNow] と [saveAtomically] から使う）。 */
    private fun saveAtomicallyLocked(context: Context, raw: ByteArray, signature: String): Boolean {
        val dir = directory(context)
        if (!fileOps.mkdirs(dir)) return false
        val keys = verificationKeys ?: RemoteConfigSignatureVerifier.activeKeys()
        val name = GEN_PREFIX + System.currentTimeMillis() + "-" + (generationSeq++ % 1000)
        val gen = File(dir, name)
        if (!fileOps.mkdirs(gen)) return false
        val sigText = signature.trim() + "\n"
        if (!fileOps.write(File(gen, FILE_CONFIG), raw)) {
            fileOps.delete(gen)
            return false
        }
        if (!fileOps.write(File(gen, FILE_SIG), sigText.toByteArray(Charsets.UTF_8))) {
            fileOps.delete(gen)
            return false
        }
        // 保存完了後に、書けた組が本当に一致しているか読み直して確かめる。
        val written = readGeneration(context, name)
        if (written == null || written.raw.size != raw.size || written.signature != signature.trim()) {
            fileOps.delete(gen)
            return false
        }
        if (!verifies(written, keys)) {
            fileOps.delete(gen)
            return false
        }
        if (!writeCurrent(context, name)) {
            // current を差し替えられない = 新しい設定は使わない。旧設定は残る。
            fileOps.delete(gen)
            return false
        }
        // 差し替え後に、あらためて「いまの設定」が読めることを確かめる。
        val applied = readGeneration(context, currentName(context)) ?: return false
        if (!verifies(applied, keys)) return false
        pruneGenerations(context, keep = name)
        cached = null
        cachedStamp = ""
        // v3.3: 新しい組を保存・検証できたので、前回の完全初期化で残った古い
        // ファイルは「使う設定」ではなくなった。抑止を解く（残ったファイルは
        // 次回の clear() で消す）。
        WidgetPrefs.setRemoteConfigPurgePending(context, false)
        return true
    }

    /** `current` を一時ファイル＋置換で差し替える（途中の書きかけを読ませない）。 */
    private fun writeCurrent(context: Context, name: String): Boolean {
        val dir = directory(context)
        val temp = File(dir, FILE_CURRENT_TEMP)
        if (!fileOps.write(temp, (name + "\n").toByteArray(Charsets.UTF_8))) return false
        val target = currentFile(context)
        // 一時ファイルを current へ移す。失敗したら一時ファイルだけ消す（旧 current は残る）。
        if (!fileOps.rename(temp, target)) {
            fileOps.delete(temp)
            return false
        }
        return true
    }

    /** 古い世代を、現在＋予備 [MAX_GENERATIONS]-1 個まで減らす（新しいものから残す）。 */
    private fun pruneGenerations(context: Context, keep: String) {
        val gens = generations(context)
        val others = gens.filter { it.name != keep }
        val keepOthers = (MAX_GENERATIONS - 1).coerceAtLeast(0)
        others.drop(keepOthers).forEach { fileOps.delete(it) }
    }

    @Volatile
    private var generationSeq = 0

    /** 保存した設定のハッシュ（同一バージョンの内容変更を検知する）。 */
    fun sha256(bytes: ByteArray): String = try {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        digest.joinToString("") { "%02x".format(it) }
    } catch (t: Throwable) {
        ""
    }

    private val GEN_PATTERN = Regex("gen-[0-9]{1,20}-[0-9]{1,3}")
}
