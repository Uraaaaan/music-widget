package com.musicwidget.app

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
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
import org.robolectric.shadows.ShadowDialog
import android.os.Looper
import java.io.File

/**
 * v3.2.2: 引き継ぎの共有・受信のテスト。
 *
 * 仕様書の「共有処理」10項目と「受信処理」15項目のうち、UI を出さずに
 * 確かめられるものをまとめる（ダイアログの表示は [AtMusicBackupPrivacyTest]）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AtMusicTransferTest {

    private lateinit var context: Context
    private val password = "long enough password"

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        WidgetPrefs.reset(context)
        AtMusicTransfer.clearInUseForTest()
        AtMusicTransfer.directory(context).listFiles()?.forEach { it.delete() }
    }

    @After
    fun tearDown() {
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        WidgetPrefs.reset(context)
        AtMusicTransfer.clearInUseForTest()
        AtMusicTransfer.directory(context).listFiles()?.forEach { it.delete() }
    }

    private fun listen(seconds: Long = 20) {
        MusicNowRepository.observe(
            context, "曲A", "歌手A", 200_000L,
            isPlaying = true, positionMs = 0, nowMs = 1_797_000_000_000L,
            elapsedMs = 0, positionUpdatedAtMs = 0
        )
        MusicNowRepository.observe(
            context, "曲A", "歌手A", 200_000L,
            isPlaying = true, positionMs = seconds * 1000,
            nowMs = 1_797_000_000_000L + seconds * 1000,
            elapsedMs = seconds * 1000, positionUpdatedAtMs = 0
        )
    }

    // ------------------------------------------------------------ 共有処理 --

    @Test
    fun theEncryptedFileIsCreatedInTheDedicatedCacheDirectory() {
        listen()
        val file = AtMusicTransfer.createEncryptedBackup(context, password, 1_797_000_000_000L)
        assertEquals(AtMusicTransfer.directory(context).absolutePath, file.parentFile!!.absolutePath)
        assertEquals(AtMusicBackup.backupFileName(1_797_000_000_000L), file.name)
        assertTrue(file.name.startsWith("at-music-backup-"))
        assertTrue(file.name.endsWith(".atmusicbackup"))
        assertTrue(file.length() > AtMusicBackupCrypto.MIN_FILE_BYTES)
        AtMusicTransfer.validateFileHeader(file)
    }

    @Test
    fun theSharedFileDoesNotContainPlaintextJson() {
        listen()
        val file = AtMusicTransfer.createEncryptedBackup(context, password)
        val bytes = file.readBytes()
        val text = String(bytes, Charsets.ISO_8859_1)
        assertFalse("平文の JSON が共有ファイルに入っている", text.contains("monthsJson"))
        assertFalse(text.contains("曲A"))
        assertFalse(text.contains("歌手A"))
        assertFalse(text.contains("\"months\""))
    }

    @Test
    fun theShareIntentUsesTheDedicatedMimeAndOneReadableUri() {
        listen()
        val file = AtMusicTransfer.createEncryptedBackup(context, password)
        val chooser = AtMusicTransfer.shareIntent(context, file)
        // createChooser の EXTRA_INTENT に ACTION_SEND が入っている。
        val send = chooser.getParcelableExtra(Intent.EXTRA_INTENT) as Intent? ?: error("chooser")
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals(AtMusicBackup.MIME, send.type)
        val stream = send.getParcelableExtra(Intent.EXTRA_STREAM) as Uri? ?: error("stream")
        assertEquals("content", stream.scheme)
        assertTrue(stream.toString().contains("${context.packageName}.fileprovider"))
        assertTrue(stream.toString().contains(AtMusicTransfer.DIR_NAME))
        assertEquals(stream, send.clipData!!.getItemAt(0).uri)
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
    }

    @Test
    fun theFileProviderOnlyExposesTheShareAndTransferDirectories() {
        val xml = File("src/main/res/xml/file_paths.xml").readText()
        assertTrue(xml.contains("path=\"share/\""))
        assertTrue(xml.contains("path=\"at_music_transfer/\""))
        // ほかのディレクトリ（cache 全体・files など）は公開しない。
        assertFalse(xml.contains("path=\".\""))
        assertFalse(xml.contains("cache-path name=\"root\""))
        assertFalse(xml.contains("<files-path"))
        assertFalse(xml.contains("<external-path"))
    }

    @Test
    fun aShortPasswordNeverCreatesAShare() {
        listen()
        val before = AtMusicTransfer.directory(context).listFiles()?.size ?: 0
        assertTrue(
            runCatching { AtMusicTransfer.createEncryptedBackup(context, "short") }.isFailure
        )
        assertEquals(before, AtMusicTransfer.directory(context).listFiles()?.size ?: 0)
    }

    @Test
    fun oldFilesAreDeletedButSharedOnesAreKept() {
        val dir = AtMusicTransfer.directory(context)
        val old = File(dir, "old.atmusicbackup").apply {
            writeText("x")
            setLastModified(1_000L)
        }
        val fresh = File(dir, "fresh.atmusicbackup").apply {
            writeText("x")
            setLastModified(System.currentTimeMillis())
        }
        val shared = File(dir, "shared.atmusicbackup").apply {
            writeText("x")
            setLastModified(1_000L)
        }
        AtMusicTransfer.markInUse(shared)
        AtMusicTransfer.cleanupOldFiles(context, System.currentTimeMillis())
        assertFalse("古いファイルが残っている", old.exists())
        assertTrue("新しいファイルを消してしまった", fresh.exists())
        assertTrue("共有中のファイルを消してしまった", shared.exists())
    }

    // ------------------------------------------------------------ 受信処理 --

    private fun backupFile(seconds: Long = 20): File {
        listen(seconds)
        return AtMusicTransfer.createEncryptedBackup(context, password)
    }

    private fun fileUri(file: File): Uri = Uri.fromFile(file)

    /** Robolectric の ContentResolver は file:// を読まないので、読み取りを登録する。 */
    private fun copyFrom(file: File): File {
        val uri = fileUri(file)
        shadowOf(context.contentResolver).registerInputStream(uri, file.inputStream())
        return AtMusicTransfer.copyIncoming(context, uri)
    }

    @Test
    fun anActionViewUriIsCopiedAndValidated() {
        val source = backupFile()
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(fileUri(source), AtMusicBackup.MIME)
        }
        assertTrue(AtMusicTransfer.looksLikeBackupIntent(intent))
        val copied = copyFrom(source)
        assertTrue(copied.exists())
        assertTrue(copied.length() > 0)
        assertTrue(copied.name.startsWith("incoming-"))
        AtMusicTransfer.validateFileHeader(copied)
        AtMusicTransfer.discard(copied)
    }

    @Test
    fun anActionSendExtraStreamUriIsAlsoAccepted() {
        val source = backupFile()
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = AtMusicBackup.MIME
            putExtra(Intent.EXTRA_STREAM, fileUri(source))
        }
        val uri = AtMusicTransfer.uriFromIntent(intent)
        assertNotNull(uri)
        val copied = copyFrom(source)
        AtMusicTransfer.validateFileHeader(copied)
        AtMusicTransfer.discard(copied)
    }

    @Test
    fun aClipDataUriIsAlsoAccepted() {
        val source = backupFile()
        val uri = fileUri(source)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = AtMusicBackup.FALLBACK_MIME
            clipData = ClipData.newUri(context.contentResolver, "backup", uri)
        }
        assertEquals(uri, AtMusicTransfer.uriFromIntent(intent))
        val copied = copyFrom(source)
        AtMusicTransfer.validateFileHeader(copied)
        AtMusicTransfer.discard(copied)
    }

    @Test
    fun aFileWithoutTheMagicIsRejectedEvenIfTheMimeLooksRight() {
        val fake = File(AtMusicTransfer.directory(context), "fake.atmusicbackup").apply {
            writeBytes(ByteArray(128) { 7 })
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(fileUri(fake), AtMusicBackup.MIME)
        }
        assertTrue("MIME だけで受け付けてしまった", AtMusicTransfer.looksLikeBackupIntent(intent))
        assertTrue(
            runCatching { copyFrom(fake) }.isFailure
        )
        // 失敗したコピーは残さない（部分データを正常扱いしない）。
        assertTrue(
            AtMusicTransfer.directory(context).listFiles()!!.none { it.name.startsWith("incoming-") }
        )
    }

    @Test
    fun aFileOver20MiBIsRejectedWhileCopying() {
        val huge = File(AtMusicTransfer.directory(context), "huge.atmusicbackup")
        huge.outputStream().use { out ->
            out.write(AtMusicBackupCrypto.MAGIC)
            out.write(byteArrayOf(1))
            out.write(java.nio.ByteBuffer.allocate(4).putInt(AtMusicBackupCrypto.ITERATIONS).array())
            out.write(ByteArray(AtMusicBackupCrypto.SALT_BYTES))
            out.write(ByteArray(AtMusicBackupCrypto.NONCE_BYTES))
            val chunk = ByteArray(256 * 1024)
            var written = AtMusicBackupCrypto.HEADER_BYTES.toLong()
            while (written <= AtMusicBackup.MAX_BYTES) {
                out.write(chunk)
                written += chunk.size
            }
        }
        assertTrue(
            runCatching { copyFrom(huge) }.isFailure
        )
    }

    @Test
    fun aTruncatedFileIsRejected() {
        val source = backupFile()
        val short = File(AtMusicTransfer.directory(context), "short.atmusicbackup").apply {
            writeBytes(source.readBytes().copyOf(30))
        }
        assertTrue(
            runCatching { copyFrom(short) }.isFailure
        )
    }

    @Test
    fun theRightPasswordRestoresTheHistoryAndTheWrongOneDoesNot() {
        val source = backupFile()
        val payload = AtMusicTransfer.decryptAndParse(source, password)
        assertTrue(payload.monthsJson.contains("\"months\""))
        assertTrue(
            runCatching { AtMusicTransfer.decryptAndParse(source, "wrong password 123") }.isFailure
        )

        val before = MusicNowRepository.archivedMonths(context)
        assertTrue(MusicNowRepository.importForTransfer(context, payload.monthsJson, payload.lastActiveMonth))
        assertEquals(before, MusicNowRepository.archivedMonths(context))
    }

    @Test
    fun aReceivedFileOpensTheAppAndHandlesTheIntentOnlyOnce() {
        val source = backupFile()
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(fileUri(source), AtMusicBackup.MIME)
        }
        assertTrue(AtMusicTransfer.looksLikeBackupIntent(intent))

        // MainActivity と同じく、アプリが起動していない状態から受け取る。
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val state = AppState(activity)
        state.acceptBackupIntent(intent)
        // 処理した Intent は消される（Activity の作り直しで二重処理しない）。
        assertNull(intent.data)
        assertFalse(AtMusicTransfer.looksLikeBackupIntent(intent))
        // 同じものをもう一度渡しても、何も起きない。
        state.acceptBackupIntent(intent)
        shadowOf(Looper.getMainLooper()).idle()
        activity.finish()
    }

    @Test
    fun aWrongPasswordFromTheReceiveDialogKeepsThePasswordDialogOpen() {
        val source = backupFile()
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val state = AppState(activity)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(fileUri(source), AtMusicBackup.MIME)
        }
        shadowOf(context.contentResolver).registerInputStream(fileUri(source), source.inputStream())
        state.acceptBackupIntent(intent)
        // 裏のコピー（と復号）が終わるまで待つ。
        waitUntil(8_000L) { state.backupDialog !is AppState.BackupDialog.Working }
        val dialog = state.backupDialog
        assertTrue("パスワード入力が出ていない: $dialog", dialog is AppState.BackupDialog.Password)
        state.submitBackupPassword("wrong password 123")
        waitUntil(20_000L) {
            val current = state.backupDialog
            current is AppState.BackupDialog.Password && current.error != null
        }
        val after = state.backupDialog
        assertTrue("誤ったパスワードでエラーが出ていない: $after", after is AppState.BackupDialog.Password)
        assertNotNull((after as AppState.BackupDialog.Password).error)
        state.dismissBackupDialog()
        activity.finish()
    }

    /** メインルーパーを回しながら、条件が真になるまで待つ。 */
    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(20)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }
}
