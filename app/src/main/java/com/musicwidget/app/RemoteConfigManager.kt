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
 * → 巻き戻し確認 → 一時ファイルへ保存して置換。
 *
 * 失敗したときは **前回の正常な設定を壊さない**。外部設定が OFF のときは
 * ファイルを参照しない（APK 内の標準設定で動く）。
 *
 * 保存先はアプリ専用領域（`filesDir/remote_config/`）だけ。自動バックアップは
 * マニフェストで無効（`allowBackup=false`）にしてある。
 */
object RemoteConfigManager {

    private const val TAG = "RemoteConfig"
    private const val DIR = "remote_config"
    private const val FILE_CONFIG = "config.json"
    private const val FILE_SIG = "config.sig"
    private const val FILE_TEMP = "config.json.tmp"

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

    fun isEnabled(context: Context): Boolean = WidgetPrefs.remoteConfigEnabled(context)

    fun setEnabled(context: Context, enabled: Boolean) {
        WidgetPrefs.setRemoteConfigEnabled(context, enabled)
        if (!enabled) {
            // OFF: 以降は参照しない（標準設定に戻す）。ファイルは消さず、
            // 次に ON にしたときオフラインでも同じ設定を使えるようにする。
            WidgetPrefs.setRemoteConfigStatus(context, RemoteConfigStatus.DISABLED)
            cached = null
            cachedStamp = ""
        }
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
        val file = configFile(context)
        val sig = signatureFile(context)
        if (!file.exists() || !sig.exists()) return null
        val stamp = "${file.length()}:${file.lastModified()}"
        cached?.let { if (stamp == cachedStamp) return it }
        val raw = try {
            file.readBytes()
        } catch (t: Throwable) {
            Log.i(TAG, "cached config unreadable")
            return null
        }
        if (raw.size > RemoteConfigRepository.MAX_CONFIG_BYTES) {
            WidgetPrefs.setRemoteConfigStatus(context, RemoteConfigStatus.TOO_LARGE)
            return null
        }
        val signature = try {
            sig.readText().trim()
        } catch (t: Throwable) {
            return null
        }
        val keys = verificationKeys ?: RemoteConfigSignatureVerifier.activeKeys()
        if (!RemoteConfigSignatureVerifier.verify(raw, signature, keys).ok) {
            WidgetPrefs.setRemoteConfigStatus(context, RemoteConfigStatus.SIGNATURE_FAILED)
            return null
        }
        val text = try {
            String(raw, Charsets.UTF_8)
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
        cached = config
        cachedStamp = stamp
        return config
    }

    /**
     * 手動更新。「今すぐ更新」からだけ呼ぶ（自動更新・起動時通信は行わない）。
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
        cached = config
        cachedStamp = "${configFile(context).length()}:${configFile(context).lastModified()}"
        return UpdateOutcome(RemoteConfigStatus.OK, state(context))
    }

    /** 完全初期化（設定のリセット）で呼ぶ。保存した設定と状態を消す。 */
    fun clear(context: Context) {
        try {
            directory(context).deleteRecursively()
        } catch (t: Throwable) {
            Log.i(TAG, "clear failed: ${t.javaClass.simpleName}")
        }
        WidgetPrefs.setRemoteConfigVersion(context, 0)
        WidgetPrefs.setRemoteConfigFetchedAt(context, 0L)
        WidgetPrefs.setRemoteConfigDigest(context, "")
        WidgetPrefs.setRemoteConfigStatus(context, RemoteConfigStatus.NONE)
        WidgetPrefs.setRemoteColorPreset(context, "")
        WidgetPrefs.setRemoteWidgetPreset(context, "")
        cached = null
        cachedStamp = ""
    }

    // ------------------------------------------------------------ 保存 --//

    private fun directory(context: Context) = File(context.filesDir, DIR)

    private fun configFile(context: Context) = File(directory(context), FILE_CONFIG)

    private fun signatureFile(context: Context) = File(directory(context), FILE_SIG)

    /**
     * 一時ファイルへ書いてから置換する。
     *
     * 途中で失敗しても、前回の正常な設定（config.json / config.sig）は残す。
     */
    internal fun saveAtomically(context: Context, raw: ByteArray, signature: String): Boolean {
        val dir = directory(context)
        if (!dir.exists() && !dir.mkdirs()) return false
        val temp = File(dir, FILE_TEMP)
        return try {
            temp.writeBytes(raw)
            val target = configFile(context)
            val backup = File(dir, "config.json.bak")
            if (target.exists() && !target.renameTo(backup)) {
                temp.delete()
                return false
            }
            if (!temp.renameTo(target)) {
                // 置換に失敗したら元へ戻す（設定を失わない）。
                if (backup.exists()) backup.renameTo(target)
                temp.delete()
                return false
            }
            signatureFile(context).writeText(signature.trim() + "\n")
            backup.delete()
            true
        } catch (t: Throwable) {
            Log.i(TAG, "save failed: ${t.javaClass.simpleName}")
            temp.delete()
            false
        }
    }

    /** 保存した設定のハッシュ（同一バージョンの内容変更を検知する）。 */
    fun sha256(bytes: ByteArray): String = try {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        digest.joinToString("") { "%02x".format(it) }
    } catch (t: Throwable) {
        ""
    }
}
