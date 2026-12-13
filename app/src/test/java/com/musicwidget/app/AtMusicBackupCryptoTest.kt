package com.musicwidget.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.util.Random

/**
 * v3.2.2: 引き継ぎファイルの暗号化（AES-256-GCM + PBKDF2 600,000回）のテスト。
 *
 * 仕様書の「暗号化」の9項目を、UI から切り離してそのまま確かめる。
 */
class AtMusicBackupCryptoTest {

    private val password = "correct horse battery"
    private val plain = """{"appId":"com.musicwidget.app","history":{"monthsJson":"{\"v\":1,\"months\":{}}"}}"""
        .toByteArray(Charsets.UTF_8)

    private fun encrypted(): ByteArray = AtMusicBackupCrypto.encrypt(plain, password)

    @Test
    fun theRightPasswordDecryptsTheSameBytes() {
        val file = encrypted()
        // 形式: Magic 8 + 版 1 + 反復 4 + Salt 16 + Nonce 12 = 41 バイト。
        assertEquals(8, String(file, 0, 8, Charsets.US_ASCII).length)
        assertEquals("ATMUSICB", String(file, 0, 8, Charsets.US_ASCII))
        assertEquals(AtMusicBackupCrypto.FORMAT_VERSION, file[8].toInt())
        assertEquals(
            AtMusicBackupCrypto.ITERATIONS,
            ByteBuffer.wrap(file, 9, 4).int
        )
        assertEquals(AtMusicBackupCrypto.HEADER_BYTES, 41)
        assertArrayEquals(plain, AtMusicBackupCrypto.decrypt(file, password))
    }

    @Test
    fun aDifferentPasswordCannotDecrypt() {
        val file = encrypted()
        val failed = runCatching {
            AtMusicBackupCrypto.decrypt(file, "another password 123")
        }
        assertTrue(failed.isFailure)
        assertTrue(failed.exceptionOrNull() is AtMusicBackupCrypto.InvalidBackupFileException)
    }

    @Test
    fun oneFlippedBitInTheCiphertextFailsAuthentication() {
        val file = encrypted().copyOf()
        val index = AtMusicBackupCrypto.HEADER_BYTES + 3
        file[index] = (file[index].toInt() xor 0x01).toByte()
        val failed = runCatching { AtMusicBackupCrypto.decrypt(file, password) }
        assertTrue(failed.isFailure)
    }

    @Test
    fun aBrokenHeaderIsRejected() {
        // Magic
        val magic = encrypted().copyOf()
        magic[0] = 'X'.code.toByte()
        assertTrue(runCatching { AtMusicBackupCrypto.decrypt(magic, password) }.isFailure)
        // Salt を1バイト変えると AAD が変わり、認証タグで検出される。
        val salt = encrypted().copyOf()
        salt[13] = (salt[13].toInt() xor 0x7F).toByte()
        val saltFailed = runCatching { AtMusicBackupCrypto.decrypt(salt, password) }
        assertTrue(saltFailed.isFailure)
        // Nonce を変えると復号できない。
        val nonce = encrypted().copyOf()
        nonce[29] = (nonce[29].toInt() xor 0x01).toByte()
        assertTrue(runCatching { AtMusicBackupCrypto.decrypt(nonce, password) }.isFailure)
    }

    @Test
    fun anUnsupportedFormatVersionIsRejected() {
        val file = encrypted().copyOf()
        file[8] = 2
        val failed = runCatching { AtMusicBackupCrypto.decrypt(file, password) }
        assertTrue(failed.isFailure)
        assertFalse(AtMusicBackupCrypto.iterationsOf(file) >= 0)
    }

    @Test
    fun aTamperedIterationCountIsRejectedBeforeTheKdfRuns() {
        val file = encrypted().copyOf()
        ByteBuffer.wrap(file, 9, 4).putInt(1_000_000)
        val started = System.currentTimeMillis()
        val failed = runCatching { AtMusicBackupCrypto.decrypt(file, password) }
        val elapsed = System.currentTimeMillis() - started
        assertTrue(failed.isFailure)
        // 600,000 回の KDF を回していたら、少なくとも数十ミリ秒はかかる。
        // 改ざんされた回数を実行していないことの目安。
        assertTrue("改ざんされた反復回数で KDF を実行している", elapsed < 400)
    }

    @Test
    fun filesOverTheSizeLimitAreRejected() {
        val tooLarge = ByteArray(AtMusicBackup.MAX_BYTES + 1)
        val failed = runCatching {
            AtMusicBackupCrypto.validateHeader(tooLarge)
        }
        assertTrue(failed.isFailure)
    }

    @Test
    fun aTruncatedFileIsRejected() {
        val file = encrypted()
        assertTrue(
            runCatching {
                AtMusicBackupCrypto.decrypt(file.copyOf(AtMusicBackupCrypto.HEADER_BYTES + 4), password)
            }.isFailure
        )
        assertTrue(
            runCatching { AtMusicBackupCrypto.decrypt(file.copyOf(20), password) }.isFailure
        )
    }

    @Test
    fun passwordLengthIsBetween12And128Characters() {
        assertFalse(AtMusicBackup.isValidPassword(""))
        assertFalse(AtMusicBackup.isValidPassword("12345678901"))
        assertTrue(AtMusicBackup.isValidPassword("123456789012"))
        assertTrue(AtMusicBackup.isValidPassword("a".repeat(128)))
        assertFalse(AtMusicBackup.isValidPassword("a".repeat(129)))
        // 前後の空白も文字として数える（トリムしない）。
        assertTrue(AtMusicBackup.isValidPassword("  short pass  "))
        assertTrue(
            runCatching {
                AtMusicBackupCrypto.encrypt(plain, "12345678901")
            }.isFailure
        )
    }

    @Test
    fun theSaltAndNonceAreRandomForEveryFile() {
        val one = encrypted()
        val two = encrypted()
        // Salt（13..28）と Nonce（29..40）が毎回変わる。
        val salt1 = one.copyOfRange(13, 29)
        val salt2 = two.copyOfRange(13, 29)
        assertFalse(salt1.contentEquals(salt2))
        val nonce1 = one.copyOfRange(29, 41)
        val nonce2 = two.copyOfRange(29, 41)
        assertFalse(nonce1.contentEquals(nonce2))
    }

    @Test
    fun aDeterministicRandomStillProducesAValidFile() {
        val fixed = object : java.security.SecureRandom() {
            private val random = Random(42)
            override fun nextBytes(bytes: ByteArray) {
                random.nextBytes(bytes)
            }
        }
        val file = AtMusicBackupCrypto.encrypt(plain, password, fixed)
        assertArrayEquals(plain, AtMusicBackupCrypto.decrypt(file, password))
    }
}
