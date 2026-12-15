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
 * 失敗したときは **前回の正常な設定を壊さない**。外部設定が OFF のときは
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
     * 検証に使う公開鍵の差し替え（**テスト専用**。通常は null）。
     * 実機のリリースでは APK 内の公開鍵だけを使う。
     */
    @Volatile
    internal var verificationKeys: List<PublicKey>? = null

    data class UpdateOutcome(val status: String, val state: RemoteConfigState)

    /**
     * v3.3-beta7: 自動取得の間隔（6時間）。
     *
     * アプリの起動時（バージョン確認と同時）と、開いている間の定期確認で使う。
     * 何度も起動しても通信が増えないよう、前回の試行からこの時間が経つまで
     * 取りに行かない。
     */
    const val AUTO_CHECK_INTERVAL_MS: Long = 6L * 60L * 60L * 1000L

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
     * v3.3-beta7: 裏の自動取得。前回の試行から [AUTO_CHECK_INTERVAL_MS] 以内なら
     * 何もしない（通信の回数を増やさない）。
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
        val last = WidgetPrefs.remoteConfigLastAttempt(context)
        if (last > 0L && now >= last && now - last < AUTO_CHECK_INTERVAL_MS) return false
        // 試行したことを先に残す（失敗しても、起動のたびに再通信しない）。
        WidgetPrefs.setRemoteConfigLastAttempt(context, now)
        val outcome = try {
            updateNow(context, fetcher, now, keys)
        } catch (t: Throwable) {
            Log.i(TAG, "auto check failed: ${t.javaClass.simpleName}")
            return false
        }
        return outcome.status == RemoteConfigStatus.OK
    }

    /** いまの状態（設定画面の表示用）。 */
    fun state(context: Context): RemoteConfigState {
        val enabled = isEnabled(context)
        val config = if (enabled) active(context) else null
        return RemoteConfigState(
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
     */
    fun active(context: Context): RemoteConfig? {
        if (!isEnabled(context)) return null
        val pair = readStoredPair(context) ?: return null
        val stamp = pair.stamp
        cached?.let { if (stamp == cachedStamp) return it }
        if (pair.raw.size > RemoteConfigRepository.MAX_CONFIG_BYTES) {
            WidgetPrefs.setRemoteConfigStatus(context, RemoteConfigStatus.TOO_LARGE)
            return null
        }
        val keys = verificationKeys ?: RemoteConfigSignatureVerifier.activeKeys()
        if (!RemoteConfigSignatureVerifier.verify(pair.raw, pair.signature, keys).ok) {
            WidgetPrefs.setRemoteConfigStatus(context, RemoteConfigStatus.SIGNATURE_FAILED)
            return null
        }
        val text = try {
            String(pair.raw, Charsets.UTF_8)
        } catch (t: Throwable) {
            return null
        }
        val config = when (val result = RemoteConfigValidator.validate(text)) {
            is RemoteConfigValidator.Result.Ok -> result.config
            is RemoteConfigValidator.Result.Error -> {
                WidgetPrefs.setRemoteConfigStatus(context, result.status)
                return null
            }
        }
        // v3.3-beta3: 取得後に期限が切れた設定は使わない（検証時だけではなく、
        // 読み出すたびに確かめる）。期限切れなら APK 側の標準設定へ戻す。
        if (config.expiresAt in 1..System.currentTimeMillis()) {
            WidgetPrefs.setRemoteConfigStatus(context, RemoteConfigStatus.EXPIRED)
            return null
        }
        cached = config
        cachedStamp = stamp
        return config
    }

    /**
     * 設定を取得・検証して保存する。
     *
     * v3.3-beta7: 呼び出すのは裏の自動取得（[autoCheck]）だけ。以前の
     * 「今すぐ更新」（設定画面のボタン）は廃止した。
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
        val pair = RemoteConfigRepository.fetchBoth(fetcher)
        if (!pair.ok || pair.config == null || pair.signature == null) {
            WidgetPrefs.setRemoteConfigStatus(context, pair.status)
            return UpdateOutcome(pair.status, state(context))
        }
        val raw = pair.config
        if (raw.size > RemoteConfigRepository.MAX_CONFIG_BYTES) {
            WidgetPrefs.setRemoteConfigStatus(context, RemoteConfigStatus.TOO_LARGE)
            return UpdateOutcome(RemoteConfigStatus.TOO_LARGE, state(context))
        }
        // 署名検証は **取得したバイト列そのもの** に対して行う。
        val verified = RemoteConfigSignatureVerifier.verify(raw, pair.signature, keys)
        if (!verified.ok) {
            WidgetPrefs.setRemoteConfigStatus(context, RemoteConfigStatus.SIGNATURE_FAILED)
            return UpdateOutcome(RemoteConfigStatus.SIGNATURE_FAILED, state(context))
        }
        val text = try {
            String(raw, Charsets.UTF_8)
        } catch (t: Throwable) {
            WidgetPrefs.setRemoteConfigStatus(context, RemoteConfigStatus.INVALID)
            return UpdateOutcome(RemoteConfigStatus.INVALID, state(context))
        }
        val config = when (val result = RemoteConfigValidator.validate(text, now)) {
            is RemoteConfigValidator.Result.Ok -> result.config
            is RemoteConfigValidator.Result.Error -> {
                WidgetPrefs.setRemoteConfigStatus(context, result.status)
                return UpdateOutcome(result.status, state(context))
            }
        }
        val storedVersion = WidgetPrefs.remoteConfigVersion(context)
        val digest = sha256(raw)
        if (config.configVersion < storedVersion) {
            WidgetPrefs.setRemoteConfigStatus(context, RemoteConfigStatus.ROLLBACK)
            return UpdateOutcome(RemoteConfigStatus.ROLLBACK, state(context))
        }
        if (config.configVersion == storedVersion && storedVersion > 0 &&
            digest != WidgetPrefs.remoteConfigDigest(context)
        ) {
            // 同じ configVersion で内容が違う = 異常（改ざん・配信事故）。
            WidgetPrefs.setRemoteConfigStatus(context, RemoteConfigStatus.ROLLBACK)
            return UpdateOutcome(RemoteConfigStatus.ROLLBACK, state(context))
        }
        if (!saveAtomically(context, raw, pair.signature)) {
            WidgetPrefs.setRemoteConfigStatus(context, RemoteConfigStatus.FETCH_FAILED)
            return UpdateOutcome(RemoteConfigStatus.FETCH_FAILED, state(context))
        }
        WidgetPrefs.setRemoteConfigVersion(context, config.configVersion)
        WidgetPrefs.setRemoteConfigFetchedAt(context, now)
        WidgetPrefs.setRemoteConfigDigest(context, digest)
        WidgetPrefs.setRemoteConfigStatus(context, RemoteConfigStatus.OK)
        cached = null
        cachedStamp = ""
        // v3.3-beta2: 新しい設定が効いた瞬間に、古い背景 Bitmap・面を捨てる。
        RemoteWidgetEngine.clearCache()
        M3Canvas.clearSurfaceCache()
        return UpdateOutcome(RemoteConfigStatus.OK, state(context))
    }

    /** 完全初期化（設定のリセット）で呼ぶ。保存した設定と状態を消す。 */
    fun clear(context: Context) {
        try {
            val dir = directory(context)
            /**
             * v3.3-beta6（指示書 1-4 の点検で見つかった不具合）: 世代ごとの
             * サブディレクトリ（`gen-*`）の中身が残っていて、
             * `dir.delete()` が失敗していた（完全初期化のあとも外部設定の
             * ファイルが端末に残り、`active()` が古い設定を読むことがあった）。
             * 中から順に消す。
             */
            if (fileOps.exists(dir)) deleteTree(dir)
        } catch (t: Throwable) {
            Log.i(TAG, "clear failed: ${t.javaClass.simpleName}")
        }
        WidgetPrefs.setRemoteConfigVersion(context, 0)
        WidgetPrefs.setRemoteConfigFetchedAt(context, 0L)
        WidgetPrefs.setRemoteConfigDigest(context, "")
        WidgetPrefs.setRemoteConfigStatus(context, RemoteConfigStatus.NONE)
        WidgetPrefs.setRemoteConfigLastAttempt(context, 0L)
        WidgetPrefs.setRemoteColorPreset(context, "")
        WidgetPrefs.setRemoteWidgetPreset(context, "")
        cached = null
        cachedStamp = ""
        RemoteWidgetEngine.clearCache()
        M3Canvas.clearSurfaceCache()
    }

    // ------------------------------------------------------------ 保存 --//

    private fun directory(context: Context) = File(context.filesDir, DIR)

    /** v3.3-beta6: 中身から順に消す（ディレクトリは中が空でないと消せない）。 */
    private fun deleteTree(dir: File) {
        for (child in fileOps.list(dir)) {
            if (fileOps.list(child).isNotEmpty()) deleteTree(child) else fileOps.delete(child)
        }
        fileOps.delete(dir)
    }

    private fun configFile(context: Context) = File(directory(context), FILE_CONFIG)

    private fun signatureFile(context: Context) = File(directory(context), FILE_SIG)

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
    internal fun saveAtomically(context: Context, raw: ByteArray, signature: String): Boolean {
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
