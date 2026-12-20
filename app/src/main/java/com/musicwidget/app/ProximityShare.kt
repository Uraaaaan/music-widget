package com.musicwidget.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.util.Log
import java.util.Random
import java.util.UUID
import java.util.zip.CRC32

/**
 * v4.0-beta1.0: 「すれ違い共有」のプロトコル（純粋な計算だけ）。
 *
 * 送るもの（BLE の Service Data、13 バイト）:
 *   [version 1B][匿名エフェメラルID 8B][楽曲タグ 4B]
 *
 * - 匿名エフェメラルID: 乱数8バイト。一定時間（[ROTATE_MS]）ごとに作り直し、
 *   端末にも保存しない。
 * - 楽曲タグ: 曲名とアーティスト名から作った CRC32 の先頭4バイト。
 *   曲名やアーティスト名そのものは送らない。
 * - 端末名・端末固有ID・位置情報・ユーザー名・長期追跡できる固定IDは
 *   一切含めない。
 */
object ProximityProtocol {

    /**
     * この機能専用のランダムな 128-bit UUID（UUIDv4 を固定値として使用）。
     *
     * v4.0-beta1.0 修正: 以前は 16-bit の 0xF1D0 を使っていたが、FIDO Alliance の
     * セキュリティキー等で使われている UUID と衝突するおそれがあったため、
     * 他と重ならない独自の 128-bit UUID へ変更した。
     *
     * 13バイトのペイロードと合わせて 2（長さ・種別）+ 16（UUID）+ 13 = 31 バイトに収め、
     * 旧来の広告パケットの上限（31バイト）にちょうど収まるようにしているため、
     * Service UUID のリストには入れず Service Data の中だけに含める（接続しない広告では
     * Flags は付かない）。スキャン側も Service Data の UUID と先頭の版バイトで絞り込む。
     */
    const val SERVICE_UUID_STRING = "db9cd72c-6012-4254-8447-b3d62b088e17"
    val SERVICE_UUID: UUID = UUID.fromString(SERVICE_UUID_STRING)

    const val VERSION = 1
    const val EPHEMERAL_BYTES = 8
    const val TRACK_BYTES = 4
    const val PAYLOAD_SIZE = 1 + EPHEMERAL_BYTES + TRACK_BYTES

    /** 匿名IDを切り替える間隔（5分）。 */
    const val ROTATE_MS = 5 * 60 * 1000L

    /** すれ違いの記録を残す期間（24時間）。 */
    const val ENCOUNTER_TTL_MS = 24 * 60 * 60 * 1000L

    /** 同じ時刻に近い再検出をまとめるための最短間隔（60秒）。 */
    const val REDETECT_WINDOW_MS = 60 * 1000L

    /** 保存するすれ違いの最大件数。 */
    const val MAX_ENCOUNTERS = 50

    data class Payload(
        val version: Int,
        val ephemeralId: String,
        val trackTag: String
    )

    /** すれ違った相手の記録（相手の匿名IDの短縮表示・楽曲タグ・時刻だけ）。 */
    data class Encounter(
        val code: String,
        val trackTag: String,
        val seenAtMs: Long
    )

    fun randomEphemeral(random: Random = Random()): ByteArray {
        val bytes = ByteArray(EPHEMERAL_BYTES)
        random.nextBytes(bytes)
        return bytes
    }

    /** 曲名・アーティスト名から作る4バイトの楽曲タグ（小文字化・前後空白を除く）。 */
    fun trackTag(title: String, artist: String): ByteArray {
        val normalized = (title.trim().lowercase() + "\u0000" + artist.trim().lowercase()).toByteArray(Charsets.UTF_8)
        val crc = CRC32()
        crc.update(normalized)
        val v = crc.value
        return byteArrayOf(
            ((v ushr 24) and 0xFF).toByte(),
            ((v ushr 16) and 0xFF).toByte(),
            ((v ushr 8) and 0xFF).toByte(),
            (v and 0xFF).toByte()
        )
    }

    fun encode(ephemeral: ByteArray, tag: ByteArray, version: Int = VERSION): ByteArray? {
        if (ephemeral.size != EPHEMERAL_BYTES || tag.size != TRACK_BYTES) return null
        val out = ByteArray(PAYLOAD_SIZE)
        out[0] = version.toByte()
        System.arraycopy(ephemeral, 0, out, 1, EPHEMERAL_BYTES)
        System.arraycopy(tag, 0, out, 1 + EPHEMERAL_BYTES, TRACK_BYTES)
        return out
    }

    /** 受け取った Service Data を読む。長さ・版が違うものは null。 */
    fun decode(bytes: ByteArray?): Payload? {
        if (bytes == null || bytes.size != PAYLOAD_SIZE) return null
        val version = bytes[0].toInt() and 0xFF
        if (version != VERSION) return null
        val id = bytes.copyOfRange(1, 1 + EPHEMERAL_BYTES).joinToString("") { "%02x".format(it) }
        val tag = bytes.copyOfRange(1 + EPHEMERAL_BYTES, PAYLOAD_SIZE).joinToString("") { "%02x".format(it) }
        return Payload(version, id, tag)
    }

    /** 短縮コード（8文字の匿名IDの先頭4文字を大文字で表示）。 */
    fun codeFor(ephemeralId: String): String {
        val clean = ephemeralId.filter { it.isLetterOrDigit() }.uppercase()
        if (clean.isEmpty()) return "----"
        return clean.take(4).padEnd(4, '0')
    }

    fun shouldRotate(createdAtMs: Long, nowMs: Long, rotateMs: Long = ROTATE_MS): Boolean =
        createdAtMs <= 0L || nowMs < createdAtMs || nowMs - createdAtMs >= rotateMs

    fun isExpired(encounter: Encounter, nowMs: Long, ttlMs: Long = ENCOUNTER_TTL_MS): Boolean =
        nowMs < encounter.seenAtMs || nowMs - encounter.seenAtMs > ttlMs

    fun parseEncounters(raw: String?): List<Encounter> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.lineSequence().mapNotNull { line ->
            val parts = line.split(';')
            if (parts.size != 3) return@mapNotNull null
            val seenAt = parts[0].toLongOrNull() ?: return@mapNotNull null
            val code = parts[1].trim().take(8)
            val tag = parts[2].trim().take(16)
            if (code.isEmpty() || seenAt <= 0L) return@mapNotNull null
            Encounter(code, tag, seenAt)
        }.toList()
    }

    fun formatEncounters(list: List<Encounter>): String =
        list.joinToString("\n") { "${it.seenAtMs};${it.code};${it.trackTag}" }

    /** 期限切れを消し、新しい順に最大 [max] 件へ。 */
    fun prune(
        list: List<Encounter>,
        nowMs: Long,
        ttlMs: Long = ENCOUNTER_TTL_MS,
        max: Int = MAX_ENCOUNTERS
    ): List<Encounter> =
        list.filterNot { isExpired(it, nowMs, ttlMs) }
            .sortedByDescending { it.seenAtMs }
            .take(max)

    /**
     * 検出した1件を記録に足す。
     * 同じ短縮コード＋タグが直近 [REDETECT_WINDOW_MS] 以内にあれば時刻だけ新しくする。
     */
    fun addEncounter(
        list: List<Encounter>,
        encounter: Encounter,
        nowMs: Long,
        ttlMs: Long = ENCOUNTER_TTL_MS,
        max: Int = MAX_ENCOUNTERS
    ): List<Encounter> {
        val alive = list.filterNot { isExpired(it, nowMs, ttlMs) }
        val recentIndex = alive.indexOfFirst {
            it.code == encounter.code && it.trackTag == encounter.trackTag &&
                kotlin.math.abs(nowMs - it.seenAtMs) <= REDETECT_WINDOW_MS
        }
        val merged = if (recentIndex >= 0) {
            alive.toMutableList().apply { set(recentIndex, encounter) }
        } else {
            alive + encounter
        }
        return merged.sortedByDescending { it.seenAtMs }.take(max)
    }
}

/**
 * v4.0-beta1.0: すれ違い共有（BLE）の本体。
 *
 * - 既定は完全に OFF。利用者が設定画面で ON にしたときだけ広告とスキャンを行う。
 * - Android 12（API 31）以降のみ対応（位置情報権限を使わないため）。
 * - 権限（`BLUETOOTH_SCAN` / `BLUETOOTH_ADVERTISE`）が無いときは何もしない。
 * - 広告する内容は [ProximityProtocol] の13バイトのみ（端末名・固有IDなし）。
 * - 受信したすれ違いは短縮コード・楽曲タグ・時刻だけを最大50件・24時間で自動消去。
 * - アプリのプロセスが終了すると広告・スキャンも止まる。
 */
object ProximityShare {

    private const val TAG = "ProximityShare"
    private const val PREFS = "proximity_share"
    private const val KEY_ENABLED = "enabled"
    private const val PREFS_ENCOUNTERS = "proximity_encounters"
    private const val KEY_ENCOUNTERS = "list"

    const val MAX_ENCOUNTERS = ProximityProtocol.MAX_ENCOUNTERS
    const val ENCOUNTER_TTL_MS = ProximityProtocol.ENCOUNTER_TTL_MS

    /** Android 12（API 31）以降で対応。それより古い端末では使わない。 */
    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    fun requiredPermissions(): Array<String> = arrayOf(
        Manifest.permission.BLUETOOTH_SCAN,
        Manifest.permission.BLUETOOTH_ADVERTISE
    )

    fun missingPermissions(context: Context): List<String> =
        if (!isSupported()) requiredPermissions().toList()
        else requiredPermissions().filter {
            context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }

    fun hasPermissions(context: Context): Boolean =
        isSupported() && missingPermissions(context).isEmpty()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun encounterPrefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_ENCOUNTERS, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean = try {
        prefs(context).getBoolean(KEY_ENABLED, false)
    } catch (t: Throwable) {
        false
    }

    /** 実行中か（広告・スキャンのどちらかが動いている）。 */
    val isRunning: Boolean get() = running

    // ------------------------------------------------------------ 実行状態 --//

    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }

    @Volatile
    private var running = false
    private var appContext: Context? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var scanner: android.bluetooth.le.BluetoothLeScanner? = null
    private var advertiseCallback: AdvertiseCallback? = null
    private var scanCallback: ScanCallback? = null

    /** 匿名エフェメラルID（メモリ上だけ。保存しない）。 */
    private var ephemeral: ByteArray = ProximityProtocol.randomEphemeral()
    private var ephemeralCreatedAtMs = 0L

    /** すれ違いの記録の読み書きを1つずつ行うためのロック。 */
    private val encounterLock = Any()

    private val rotateTask: Runnable = object : Runnable {
        override fun run() {
            if (!running) return
            rotateEphemeral(System.currentTimeMillis())
            // v4.0-beta1.0 修正: 5分ごとに繰り返し作り直す（以前は1回で止まっていた）。
            val ok = restartAdvertising()
            if (!ok) {
                onRuntimeFailure()
                return
            }
            if (running) {
                try {
                    mainHandler.postDelayed(this, ProximityProtocol.ROTATE_MS)
                } catch (t: Throwable) {
                    // 予約できなくても動き続ける。
                }
            }
        }
    }

    internal fun currentEphemeralHex(): String =
        ephemeral.joinToString("") { "%02x".format(it) }

    private fun rotateEphemeral(nowMs: Long = System.currentTimeMillis()) {
        ephemeral = ProximityProtocol.randomEphemeral()
        ephemeralCreatedAtMs = nowMs
    }

    private fun currentPayload(): ByteArray {
        val tag = ProximityProtocol.trackTag(NowPlaying.title, NowPlaying.artist)
        return ProximityProtocol.encode(ephemeral, tag) ?: ByteArray(0)
    }

    /**
     * 設定の ON / OFF。ON にできるのは対応端末・権限あり・Bluetooth が使えるときだけ。
     * @return 実際に ON にできたか
     */
    fun setEnabled(context: Context, enabled: Boolean): Boolean {
        val app = context.applicationContext
        if (!enabled) {
            try {
                prefs(app).edit().putBoolean(KEY_ENABLED, false).apply()
            } catch (t: Throwable) {
                // 保存できなくても止める。
            }
            stop()
            return false
        }
        if (!isSupported() || !hasPermissions(app)) {
            try {
                prefs(app).edit().putBoolean(KEY_ENABLED, false).apply()
            } catch (t: Throwable) {
                // ignore
            }
            return false
        }
        try {
            prefs(app).edit().putBoolean(KEY_ENABLED, true).apply()
        } catch (t: Throwable) {
            // 保存できなければ ON にしない。
            return false
        }
        return start(app)
    }

    @SuppressLint("MissingPermission")
    fun start(context: Context): Boolean {
        val app = context.applicationContext
        if (!isSupported() || !hasPermissions(app)) return false
        val adapter = bluetoothAdapter(app) ?: return false
        if (!adapter.isEnabled) return false
        appContext = app
        rotateEphemeral(System.currentTimeMillis())
        stopInternal(cancelRotation = true)
        running = true
        var ok = false
        try {
            ok = startAdvertising(adapter) || ok
            ok = startScanning(adapter) || ok
        } catch (t: Throwable) {
            Log.i(TAG, "start failed: ${t.javaClass.simpleName}")
        }
        if (!ok) {
            stopInternal(cancelRotation = true)
            return false
        }
        try {
            mainHandler.removeCallbacks(rotateTask)
            mainHandler.postDelayed(rotateTask, ProximityProtocol.ROTATE_MS)
        } catch (t: Throwable) {
            // 予約できなくても動き続ける。
        }
        return true
    }

    fun stop() {
        stopInternal(cancelRotation = true)
    }

    @SuppressLint("MissingPermission")
    private fun stopInternal(cancelRotation: Boolean) {
        running = false
        if (cancelRotation) {
            try {
                mainHandler.removeCallbacks(rotateTask)
            } catch (t: Throwable) {
                // ignore
            }
        }
        try {
            advertiseCallback?.let { advertiser?.stopAdvertising(it) }
        } catch (t: Throwable) {
            // ignore
        }
        try {
            scanCallback?.let { scanner?.stopScan(it) }
        } catch (t: Throwable) {
            // ignore
        }
        advertiser = null
        scanner = null
        advertiseCallback = null
        scanCallback = null
    }

    /** 曲が変わったとき、広告の楽曲タグを新しい曲へ更新する（実行中のときだけ）。 */
    fun onTrackChanged(context: Context) {
        if (!running) return
        try {
            if (!restartAdvertising()) onRuntimeFailure()
        } catch (t: Throwable) {
            onRuntimeFailure()
        }
    }

    /**
     * 広告・スキャンが実行時に失敗したときの後始末（v4.0-beta1.0 追加）。
     * 失敗したまま「ON・動作中」に見え続けないよう、停止して設定も OFF に戻す。
     */
    private fun onRuntimeFailure() {
        try {
            mainHandler.post {
                val app = appContext
                if (app != null) {
                    try {
                        prefs(app).edit().putBoolean(KEY_ENABLED, false).apply()
                    } catch (t: Throwable) {
                        // 保存できなくても停止はする。
                    }
                }
                stopInternal(cancelRotation = true)
            }
        } catch (t: Throwable) {
            // メインスレッドへ戻せなくても、その場で止める。
            stopInternal(cancelRotation = true)
        }
    }

    @SuppressLint("MissingPermission")
    private fun restartAdvertising(): Boolean {
        val app = appContext ?: return false
        if (!running || !hasPermissions(app)) return false
        val adapter = bluetoothAdapter(app) ?: return false
        if (!adapter.isEnabled) return false
        try {
            advertiseCallback?.let { advertiser?.stopAdvertising(it) }
        } catch (t: Throwable) {
            // ignore
        }
        advertiseCallback = null
        advertiser = null
        return startAdvertising(adapter)
    }

    @SuppressLint("MissingPermission")
    private fun startAdvertising(adapter: BluetoothAdapter): Boolean {
        return try {
            val adv = adapter.bluetoothLeAdvertiser ?: return false
            val settings = AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_POWER)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_LOW)
                .setConnectable(false)
                .setTimeout(0)
                .build()
            val uuid = ParcelUuid(ProximityProtocol.SERVICE_UUID)
            // v4.0-beta1.0 修正: 128-bit UUID は Service Data にだけ含める
            // （Service UUID リストにも入れると 31 バイトの上限を超えて失敗するため）。
            val data = AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .addServiceData(uuid, currentPayload())
                .build()
            val callback = object : AdvertiseCallback() {
                override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
                    Log.i(TAG, "advertise started")
                }

                override fun onStartFailure(errorCode: Int) {
                    Log.i(TAG, "advertise failed code=$errorCode")
                    DiagnosticLog.add("proximity", "advertise failed code=$errorCode")
                    // v4.0-beta1.0 修正: 非同期の失敗でも ON のままにしない。
                    onRuntimeFailure()
                }
            }
            advertiser = adv
            advertiseCallback = callback
            adv.startAdvertising(settings, data, callback)
            true
        } catch (t: Throwable) {
            Log.i(TAG, "startAdvertising failed: ${t.javaClass.simpleName}")
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun startScanning(adapter: BluetoothAdapter): Boolean {
        return try {
            val sc = adapter.bluetoothLeScanner ?: return false
            // v4.0-beta1.0 修正: Service UUID リストではなく Service Data の UUID と
            // 先頭の版バイト（1）で絞り込む。
            val filter = ScanFilter.Builder()
                .setServiceData(
                    ParcelUuid(ProximityProtocol.SERVICE_UUID),
                    byteArrayOf(ProximityProtocol.VERSION.toByte())
                )
                .build()
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
                .setReportDelay(0L)
                .build()
            val callback = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult?) {
                    try {
                        handleScanResult(result)
                    } catch (t: Throwable) {
                        // 1件の解析失敗でスキャンを止めない。
                    }
                }

                override fun onScanFailed(errorCode: Int) {
                    Log.i(TAG, "scan failed code=$errorCode")
                    DiagnosticLog.add("proximity", "scan failed code=$errorCode")
                    // v4.0-beta1.0 修正: 非同期の失敗でも ON のままにしない。
                    onRuntimeFailure()
                }
            }
            scanner = sc
            scanCallback = callback
            sc.startScan(listOf(filter), settings, callback)
            true
        } catch (t: Throwable) {
            Log.i(TAG, "startScanning failed: ${t.javaClass.simpleName}")
            false
        }
    }

    private fun handleScanResult(result: ScanResult?) {
        val app = appContext ?: return
        if (!running) return
        val record = result?.scanRecord ?: return
        val data = record.getServiceData(ParcelUuid(ProximityProtocol.SERVICE_UUID)) ?: return
        val payload = ProximityProtocol.decode(data) ?: return
        // 自分の広告は数えない。
        if (payload.ephemeralId == currentEphemeralHex()) return
        val now = System.currentTimeMillis()
        val encounter = ProximityProtocol.Encounter(
            code = ProximityProtocol.codeFor(payload.ephemeralId),
            trackTag = payload.trackTag,
            seenAtMs = now
        )
        recordEncounter(app, encounter, now)
    }

    // ------------------------------------------------------------ 記録 --//

    fun encounters(context: Context, nowMs: Long = System.currentTimeMillis()): List<ProximityProtocol.Encounter> =
        synchronized(encounterLock) {
            val stored = try {
                ProximityProtocol.parseEncounters(encounterPrefs(context).getString(KEY_ENCOUNTERS, ""))
            } catch (t: Throwable) {
                emptyList()
            }
            val pruned = ProximityProtocol.prune(stored, nowMs, ENCOUNTER_TTL_MS, MAX_ENCOUNTERS)
            if (pruned != stored) {
                try {
                    encounterPrefs(context).edit()
                        .putString(KEY_ENCOUNTERS, ProximityProtocol.formatEncounters(pruned)).apply()
                } catch (t: Throwable) {
                    // 書き戻せなくても表示はできる。
                }
            }
            pruned
        }

    internal fun recordEncounter(
        context: Context,
        encounter: ProximityProtocol.Encounter,
        nowMs: Long = System.currentTimeMillis()
    ) {
        // v4.0-beta1.0 修正: BLE コールバックからの連続検出で記録を取りこぼさないよう排他する。
        synchronized(encounterLock) {
            try {
                val prefs = encounterPrefs(context)
                val stored = ProximityProtocol.parseEncounters(prefs.getString(KEY_ENCOUNTERS, ""))
                val next = ProximityProtocol.addEncounter(stored, encounter, nowMs, ENCOUNTER_TTL_MS, MAX_ENCOUNTERS)
                prefs.edit().putString(KEY_ENCOUNTERS, ProximityProtocol.formatEncounters(next)).apply()
            } catch (t: Throwable) {
                // 記録できなくても通信は続ける。
            }
        }
    }

    fun clearEncounters(context: Context) {
        synchronized(encounterLock) {
            try {
                encounterPrefs(context).edit().clear().apply()
            } catch (t: Throwable) {
                // ignore
            }
        }
    }

    /** 完全初期化用: OFF にして記録も消す。 */
    fun clearAll(context: Context) {
        stop()
        try {
            prefs(context).edit().clear().apply()
        } catch (t: Throwable) {
            // ignore
        }
        clearEncounters(context)
    }

    private fun bluetoothAdapter(context: Context): BluetoothAdapter? {
        return try {
            val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            manager?.adapter
        } catch (t: Throwable) {
            null
        }
    }
}
