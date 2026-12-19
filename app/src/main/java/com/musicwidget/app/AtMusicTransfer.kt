package com.musicwidget.app

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Collections
import java.util.UUID

/**
 * v3.2.2: at Music の履歴を、Android 標準の共有画面だけで別端末へ渡す。
 *
 *  - 送信: 暗号化ファイルを `cacheDir/at_music_transfer/` に作り、[FileProvider]
 *    経由の `content://` URI を `ACTION_SEND` + `createChooser` に載せる。
 *    ユーザーに保存先を選ばせない（ACTION_CREATE_DOCUMENT は使わない）。
 *  - 受信: `ACTION_VIEW` / `ACTION_SEND` の `intent.data`・`EXTRA_STREAM`・
 *    `clipData` から URI を受け、20MiB を上限に cacheDir へコピーする。
 *    MIME だけを信用せず、Magic・版・反復回数・サイズを必ず確かめる。
 *  - 一時ファイルは共有直後には消さない（共有先が読む前に消えるため）。
 *    作成から24時間を過ぎたものだけ、起動時などに消す。
 *  - 独自サーバーへは送らない。Quick Share のパッケージや内部 Activity も
 *    指定しない（OS の共有画面に任せる）。
 */
object AtMusicTransfer {

    /** cacheDir の下の専用ディレクトリ（FileProvider が公開するのはここだけ）。 */
    const val DIR_NAME = "at_music_transfer"

    /** 古い一時ファイルを消すまでの時間。 */
    const val MAX_AGE_MS = 24L * 60 * 60 * 1000

    /**
     * v3.3.1: 「使用中」として削除を守る最大時間（10分）。
     *
     * 以前は使用中にしたファイルを解除する経路が一部に無く、一度使用中に
     * なるとプロセスが終わるまで（24時間を過ぎても）消されなかった。
     * 期限付きにし、共有シートを開いたあとは [release] で明示的に外す。
     */
    const val IN_USE_TTL_MS = 10L * 60 * 1000

    /** いま共有中・読み込み中のファイル名 → 使用中の期限（エポックミリ秒）。 */
    private val inUse: MutableMap<String, Long> = Collections.synchronizedMap(HashMap())

    /** ファイル名を決めるときの競合を防ぐロック。 */
    private val createLock = Any()

    fun directory(context: Context): File =
        File(context.cacheDir, DIR_NAME).apply { mkdirs() }

    // ------------------------------------------------------------------ 送信 --

    /**
     * 暗号化したバックアップを作る（**IO スレッドで呼ぶ**。KDF は 600,000 回）。
     *
     * 中身は at Music の履歴（months / last_active_month）だけ。作ったファイルは
     * 24時間は消さない。
     */
    fun createEncryptedBackup(
        context: Context,
        password: String,
        nowMs: Long = System.currentTimeMillis()
    ): File {
        if (!AtMusicBackup.isValidPassword(password)) {
            throw IllegalArgumentException("password length")
        }
        val snapshot = MusicNowRepository.exportForTransfer(context)
        val json = AtMusicBackup.buildJson(
            monthsJson = snapshot.monthsJson,
            lastActiveMonth = snapshot.lastActiveMonth,
            exportedAt = nowMs
        )
        val plain = json.toByteArray(Charsets.UTF_8)
        val encrypted = try {
            AtMusicBackupCrypto.encrypt(plain, password)
        } finally {
            // 平文はメモリから消す（ファイルにもログにも残さない）。
            plain.fill(0)
        }
        // v3.3.1: 同じ日に何度共有しても、またアプリを再起動したあとでも、
        // 既存のファイルを上書きしないよう一意な名前を作る（以前は使用中で
        // なければ同じ名前を上書きしていた）。作ったファイルは使用中として
        // 期限付きで記録する。
        val dir = directory(context)
        val file = synchronized(createLock) { createUniqueFile(dir, nowMs) }
        markInUse(file, nowMs)
        try {
            FileOutputStream(file).use { out ->
                out.write(encrypted)
                out.flush()
            }
        } catch (t: Throwable) {
            file.delete()
            inUse.remove(file.name)
            throw t
        } finally {
            encrypted.fill(0)
        }
        return file
    }

    /**
     * v3.3.1: まだ存在せず、使用中でもない一意なバックアップファイルを作る。
     *
     * 1回目は `at-music-backup-YYYYMMDD.atmusicbackup`、既にあれば
     * `-2`, `-3`, … を付ける（古いファイルは消さない・上書きしない）。
     * [createNewFile] で先に場所を確保するので、同時に呼ばれても同じ名前にならない。
     */
    private fun createUniqueFile(dir: File, nowMs: Long): File {
        val base = AtMusicBackup.backupFileName(nowMs)
        val ext = "." + AtMusicBackup.EXTENSION
        val stem = base.removeSuffix(ext)
        var index = 1
        while (index < 10_000) {
            val name = if (index == 1) base else "$stem-$index$ext"
            val candidate = File(dir, name)
            // v3.3.5: 期限切れの使用中記録も掃除する isInUse() で判定する。
            if (!candidate.exists() && !isInUse(candidate, nowMs)) {
                try {
                    if (candidate.createNewFile()) return candidate
                } catch (t: Throwable) {
                    // 作れなければ次の名前を試す（最終的には例外で共有を中止）。
                }
            }
            index++
        }
        // 現実には起きないが、念のための逃げ道（ミリ秒 + ランダムな印）。
        // v3.3.3: 無限ループにせず、有限回で失敗を返す。
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss-SSS", java.util.Locale.US)
            .format(java.util.Date(nowMs))
        val token = UUID.randomUUID().toString().replace("-", "").take(12)
        for (attempt in 1..16) {
            val suffix = if (attempt == 1) "" else "-$attempt"
            val name = "at-music-backup-$stamp-$token$suffix$ext"
            val candidate = File(dir, name)
            if (candidate.exists() || isInUse(candidate, nowMs)) continue
            try {
                if (candidate.createNewFile()) return candidate
            } catch (t: Throwable) {
                // 作れなければ次の候補を試す。
            }
        }
        throw IOException("could not create a unique backup file")
    }

    /**
     * 共有画面（`ACTION_SEND` + `createChooser`）を作る。
     *
     * MIME は専用の `application/vnd.com.musicwidget.atmusic-backup`。
     * `EXTRA_STREAM` と `ClipData` に同じ URI を入れ、読み取り許可を付ける。
     * ワイルドカードの MIME は使わない。
     */
    fun shareIntent(context: Context, file: File): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        val send = Intent(Intent.ACTION_SEND).apply {
            type = AtMusicBackup.MIME
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(context.contentResolver, "at Music backup", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(
            send,
            context.getString(R.string.at_music_transfer_share_title)
        ).apply {
            // 共有シートから戻っても、こちらの画面はそのまま。
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /**
     * 共有を開始したファイルを「使用中」として登録する（[nowMs] から
     * [IN_USE_TTL_MS] の期限付き）。期限が切れたものは消してもよい扱いになる。
     */
    fun markInUse(file: File, nowMs: Long = System.currentTimeMillis()) {
        inUse[file.name] = nowMs + IN_USE_TTL_MS
    }

    /** 共有を開始した・共有先が読み終えた（または失敗した）ときに使用中から外す。 */
    fun release(file: File) {
        inUse.remove(file.name)
    }

    /** いま使用中（期限内）か。期限切れの記録はここで外す。 */
    internal fun isInUse(file: File, nowMs: Long = System.currentTimeMillis()): Boolean {
        val until = inUse[file.name] ?: return false
        if (until <= nowMs) {
            inUse.remove(file.name)
            return false
        }
        return true
    }

    /** テスト用: 期限付きで使用中にする。 */
    internal fun markInUseUntilForTest(file: File, untilMs: Long) {
        inUse[file.name] = untilMs
    }

    /**
     * 24時間より古い一時ファイルを消す。
     *
     * 共有中のファイル（[inUse]）は、たとえ古くても消さない。起動時などに
     * 裏のスレッドから呼ぶ（失敗しても起動は続ける）。
     */
    fun cleanupOldFiles(context: Context, nowMs: Long = System.currentTimeMillis()) {
        val dir = directory(context)
        val files = dir.listFiles() ?: return
        // 期限切れの「使用中」記録はここで掃除する（残し続けない）。
        synchronized(inUse) {
            val it = inUse.entries.iterator()
            while (it.hasNext()) {
                if (it.next().value <= nowMs) it.remove()
            }
        }
        for (file in files) {
            if (!file.isFile) continue
            if (isInUse(file, nowMs)) continue
            val age = nowMs - file.lastModified()
            if (age > MAX_AGE_MS) {
                try {
                    file.delete()
                } catch (t: Throwable) {
                    // 消せなくても動作には影響しない。
                }
            }
        }
    }

    // ------------------------------------------------------------------ 受信 --

    /**
     * Intent から受け取る URI を取り出す。
     *
     * 経路は `intent.data` → `EXTRA_STREAM` → `clipData` の順。最初に見つかった
     * `content:` / `file:` の URI を返す（同じファイルの二重処理は呼び出し側で防ぐ）。
     */
    fun uriFromIntent(intent: Intent?): Uri? {
        if (intent == null) return null
        val candidates = ArrayList<Uri>(3)
        intent.data?.let { candidates += it }
        @Suppress("DEPRECATION")
        (intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)?.let { candidates += it }
        intent.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i)?.uri?.let { candidates += it }
            }
        }
        return candidates.firstOrNull { it.scheme == "content" || it.scheme == "file" }
    }

    /**
     * そもそも引き継ぎファイルを受け取る Intent か。
     *
     * MIME だけでは判断しない（MIME は送信元が自由に名乗れる）。拡張子か
     * MIME のどちらかが合っていれば受け付け、そのあと Magic で確かめる。
     */
    fun looksLikeBackupIntent(intent: Intent?): Boolean {
        if (intent == null) return false
        val action = intent.action
        if (action != Intent.ACTION_VIEW && action != Intent.ACTION_SEND) return false
        val uri = uriFromIntent(intent) ?: return false
        val type = intent.type
        val mimeOk = type == AtMusicBackup.MIME || type == AtMusicBackup.FALLBACK_MIME
        return mimeOk || hasBackupExtension(uri)
    }

    fun hasBackupExtension(uri: Uri): Boolean {
        val path = uri.lastPathSegment ?: uri.path ?: return false
        return path.lowercase().endsWith(".${AtMusicBackup.EXTENSION}")
    }

    /**
     * 受信した URI を cacheDir へコピーする（**IO スレッド**）。
     *
     * 20MiB を超えた時点で中止する。読み込み中に例外が出たら、途中のファイルを
     * 返さない（部分データを正常扱いしない）。コピー後は元の URI に依存しない。
     */
    fun copyIncoming(
        context: Context,
        uri: Uri,
        nowMs: Long = System.currentTimeMillis()
    ): File {
        val dir = directory(context)
        // v3.3.2: 受信ファイルの名前は **作った時点で一意** にする。
        //
        // 以前は `incoming-<nowMs>.atmusicbackup` と時刻だけで決めていたため、
        // 同じミリ秒に2件受けたとき・前回の失敗したファイルが残っていたときに、
        // `FileOutputStream` が既存ファイルを切り詰めて上書きしていた（受信中・
        // パスワード入力待ちのファイルが壊れる）。`createTempFile` は空きを
        // 確保してから名前を返すので、同時に呼ばれても互いを上書きしない。
        val target = synchronized(createLock) {
            File.createTempFile("incoming-$nowMs-", ".${AtMusicBackup.EXTENSION}", dir)
        }
        markInUse(target, nowMs)
        var input: InputStream? = null
        try {
            input = context.contentResolver.openInputStream(uri)
                ?: throw AtMusicBackupCrypto.InvalidBackupFileException("open")
            FileOutputStream(target).use { out ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > AtMusicBackup.MAX_BYTES) {
                        throw AtMusicBackupCrypto.InvalidBackupFileException("large")
                    }
                    out.write(buffer, 0, read)
                }
            }
            validateFileHeader(target)
            return target
        } catch (t: Throwable) {
            try {
                target.delete()
            } catch (ignored: Throwable) {
                // ignore
            }
            inUse.remove(target.name)
            throw t
        } finally {
            try {
                input?.close()
            } catch (t: Throwable) {
                // ignore
            }
        }
    }

    /** ファイルの先頭 [AtMusicBackupCrypto.HEADER_BYTES] バイトを読んで検証する。 */
    fun validateFileHeader(file: File) {
        if (file.length() < AtMusicBackupCrypto.MIN_FILE_BYTES) {
            throw AtMusicBackupCrypto.InvalidBackupFileException("short")
        }
        if (file.length() > AtMusicBackup.MAX_BYTES) {
            throw AtMusicBackupCrypto.InvalidBackupFileException("large")
        }
        val header = ByteArray(AtMusicBackupCrypto.HEADER_BYTES)
        file.inputStream().use { input ->
            var offset = 0
            while (offset < header.size) {
                val read = input.read(header, offset, header.size - offset)
                if (read < 0) break
                offset += read
            }
            if (offset < header.size) {
                throw AtMusicBackupCrypto.InvalidBackupFileException("short")
            }
        }
        AtMusicBackupCrypto.validateHeaderFields(header)
    }

    /** 受信したファイルを復号して、JSON を検証する（**IO スレッド**）。 */
    fun decryptAndParse(file: File, password: String): AtMusicBackup.Payload {
        if (file.length() > AtMusicBackup.MAX_BYTES) {
            throw AtMusicBackupCrypto.InvalidBackupFileException("large")
        }
        val encrypted = file.readBytes()
        val plain = try {
            AtMusicBackupCrypto.decrypt(encrypted, password)
        } finally {
            encrypted.fill(0)
        }
        val json = try {
            String(plain, Charsets.UTF_8)
        } finally {
            plain.fill(0)
        }
        return AtMusicBackup.parse(json)
    }

    /** 受信した一時ファイルを消す（キャンセル・失敗時）。 */
    fun discard(file: File?) {
        if (file == null) return
        try {
            file.delete()
        } catch (t: Throwable) {
            // ignore
        }
        inUse.remove(file.name)
    }

    /** テスト用: 使用中の一覧を空にする。 */
    internal fun clearInUseForTest() {
        inUse.clear()
    }
}
