package com.musicwidget.app

import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * v3.2.2: at Music の引き継ぎファイルの暗号化（AES-256-GCM + PBKDF2-HMAC-SHA256）。
 *
 * ファイル形式（すべてビッグエンディアン）:
 * ```
 * 0   .. 7   Magic "ATMUSICB" (8B)
 * 8          Format Version (1B) = 1
 * 9   .. 12  KDF Iterations (4B) = 600000
 * 13  .. 28  Salt (16B)
 * 29  .. 40  Nonce (12B)
 * 41  ..     AES-256-GCM 暗号文（128bit 認証タグを含む）
 * ```
 * **ヘッダー全体（0..40）を AAD として認証**する。ファイル内の反復回数は
 * 読み取ったあと必ず [ITERATIONS] と一致するか確かめ、任意の値で KDF を
 * 回さない（DoS 対策）。
 *
 * パスワードは保存・ログ出力しない。KDF は呼び出し側が IO スレッドで実行する
 * （この object 自身はスレッドを作らない）。平文は使ったあと可能な範囲で消す。
 *
 * minSdk は 26 で、`PBKDF2WithHmacSHA256` は API 26 以降の標準
 * SecretKeyFactory で利用できる（独自の暗号アルゴリズムは実装しない）。
 */
object AtMusicBackupCrypto {

    val MAGIC: ByteArray = byteArrayOf(
        'A'.code.toByte(), 'T'.code.toByte(), 'M'.code.toByte(), 'U'.code.toByte(),
        'S'.code.toByte(), 'I'.code.toByte(), 'C'.code.toByte(), 'B'.code.toByte()
    )

    const val FORMAT_VERSION: Int = 1
    const val ITERATIONS: Int = 600_000
    const val SALT_BYTES: Int = 16
    const val NONCE_BYTES: Int = 12
    const val HEADER_BYTES: Int = 8 + 1 + 4 + SALT_BYTES + NONCE_BYTES
    const val TAG_BITS: Int = 128
    const val KEY_BITS: Int = 256

    /** 認証タグぶんの最小長（空の平文でもこれだけある）。 */
    const val MIN_FILE_BYTES: Int = HEADER_BYTES + TAG_BITS / 8

    /** 暗号化でないもの・壊れているもの。 */
    class InvalidBackupFileException(message: String) : Exception(message)

    /**
     * 平文を暗号化する。
     *
     * @param plain 暗号化するバイト列（JSON の UTF-8）
     * @param password 12〜128文字（[AtMusicBackup.isValidPassword]）
     * @return ファイルにそのまま書けるバイト列
     */
    fun encrypt(
        plain: ByteArray,
        password: String,
        random: SecureRandom = SecureRandom()
    ): ByteArray {
        require(plain.size <= AtMusicBackup.MAX_BYTES - MIN_FILE_BYTES) { "too large" }
        if (!AtMusicBackup.isValidPassword(password)) {
            throw IllegalArgumentException("password length")
        }
        val salt = ByteArray(SALT_BYTES).also { random.nextBytes(it) }
        val nonce = ByteArray(NONCE_BYTES).also { random.nextBytes(it) }
        val header = buildHeader(salt, nonce)
        val chars = password.toCharArray()
        var keyBytes: ByteArray? = null
        try {
            keyBytes = deriveKey(chars, salt)
            val key = SecretKeySpec(keyBytes, "AES")
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.ENCRYPT_MODE,
                key,
                GCMParameterSpec(TAG_BITS, nonce)
            )
            // ヘッダー全体を AAD にして、Magic・版・反復回数・Salt・Nonce の
            // 改ざんを復号時に検出する。
            cipher.updateAAD(header)
            val body = cipher.doFinal(plain)
            return ByteArray(header.size + body.size).also {
                System.arraycopy(header, 0, it, 0, header.size)
                System.arraycopy(body, 0, it, header.size, body.size)
            }
        } finally {
            chars.fill('\u0000')
            keyBytes?.fill(0)
        }
    }

    /**
     * ファイル全体を復号する。
     *
     * 長さ・Magic・版・反復回数を先に検証し、そのうえで AES-GCM の認証タグを
     * 確かめる。1ビットでも違えば [InvalidBackupFileException]（平文は返さない）。
     */
    fun decrypt(file: ByteArray, password: String): ByteArray {
        validateHeader(file)
        if (!AtMusicBackup.isValidPassword(password)) {
            throw InvalidBackupFileException("password length")
        }
        val salt = file.copyOfRange(13, 13 + SALT_BYTES)
        val nonce = file.copyOfRange(29, 29 + NONCE_BYTES)
        val header = file.copyOfRange(0, HEADER_BYTES)
        val body = file.copyOfRange(HEADER_BYTES, file.size)
        val chars = password.toCharArray()
        var keyBytes: ByteArray? = null
        try {
            keyBytes = deriveKey(chars, salt)
            val key = SecretKeySpec(keyBytes, "AES")
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
            cipher.updateAAD(header)
            return try {
                cipher.doFinal(body)
            } catch (t: AEADBadTagException) {
                throw InvalidBackupFileException("auth")
            } catch (t: Throwable) {
                throw InvalidBackupFileException("decrypt")
            }
        } finally {
            chars.fill('\u0000')
            keyBytes?.fill(0)
        }
    }

    /**
     * パスワードを入力する前に、ファイルが少なくとも「at Music の暗号化
     * バックアップ」の形をしているか確かめる（Magic・版・反復回数・サイズ）。
     * 中身の認証は復号時に行う。
     */
    fun validateHeader(file: ByteArray) {
        if (file.size < MIN_FILE_BYTES) throw InvalidBackupFileException("short")
        if (file.size > AtMusicBackup.MAX_BYTES) throw InvalidBackupFileException("large")
        validateHeaderFields(file)
    }

    /**
     * 先頭 [HEADER_BYTES] バイトだけを検証する（受信時に全体をメモリへ
     * 読み込む前に確かめるため）。サイズの下限・上限は呼び出し側で見る。
     */
    fun validateHeaderFields(header: ByteArray) {
        if (header.size < HEADER_BYTES) throw InvalidBackupFileException("short")
        for (i in MAGIC.indices) {
            if (header[i] != MAGIC[i]) throw InvalidBackupFileException("magic")
        }
        val version = header[8].toInt() and 0xFF
        if (version != FORMAT_VERSION) throw InvalidBackupFileException("version")
        val iterations = ByteBuffer.wrap(header, 9, 4).int
        // ファイルの任意の値をそのまま実行しない（必ず固定値と一致）。
        if (iterations != ITERATIONS) throw InvalidBackupFileException("iterations")
    }

    /** 保存されている反復回数（テスト・診断用）。形式が不正なら -1。 */
    fun iterationsOf(file: ByteArray): Int = try {
        validateHeader(file)
        ByteBuffer.wrap(file, 9, 4).int
    } catch (t: Throwable) {
        -1
    }

    // --------------------------------------------------------------- helpers --

    private fun buildHeader(salt: ByteArray, nonce: ByteArray): ByteArray =
        ByteBuffer.allocate(HEADER_BYTES).apply {
            put(MAGIC)
            put(FORMAT_VERSION.toByte())
            putInt(ITERATIONS)
            put(salt)
            put(nonce)
        }.array()

    private fun deriveKey(password: CharArray, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(password, salt, ITERATIONS, KEY_BITS)
        try {
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            return factory.generateSecret(spec).encoded
        } finally {
            // PBEKeySpec が持っているパスワードのコピーも消す。
            spec.clearPassword()
        }
    }
}
