package com.musicwidget.app

import android.util.Base64
import java.security.KeyFactory
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

/**
 * v3.3.6: 隠しメニュー「開発者オプション」の公開鍵認証。
 *
 * 設定 > その他 > 使い方 の本文を [TAP_COUNT] 回続けてタップすると認証ダイアログを開き、
 * ランダムなチャレンジコード（`mw-dev-v1.<nonce>.<issuedAtMs>`）を表示する。
 * 開発者が手元の **秘密鍵**（リポジトリ外の `/workspace/.keys/`）でチャレンジに署名した
 * 署名コードを貼り付けると、APK に埋め込んだ **公開鍵** で検証してロックを解除する。
 *
 *  - 方式は Android API 26+ の標準 `java.security` だけで動く EC P-256 + SHA-256
 *    （`SHA256withECDSA`）。外部ライブラリは使わない。
 *  - アプリにもリポジトリにも入れるのは **公開鍵だけ**（[DEVOPT_PUBLIC_KEY]）。
 *    秘密鍵は絶対にリポジトリへ入れない。
 *  - 署名コードの有効期限はチャレンジの発行時刻から **72時間**
 *    （[TTL_MS] = `72 * 3600 * 1000L` ms）。ちょうど72時間は有効、1ms 超えたら失効。
 *  - 未来時刻のずれは [CLOCK_SKEW_MS]（5分）まで許容する。
 *  - 使い回し防止: 1回成功するとそのチャレンジ（nonce）は使用済みになり、次の
 *    ダイアログでは必ず新しいチャレンジを発行する。失敗が [MAX_FAILED_ATTEMPTS] 回
 *    続いたとき、または期限切れのときもチャレンジを新しくする。
 *  - 解除状態はメモリ上（プロセス内）だけ。端末に保存しないので、アプリを再起動すると
 *    再認証が必要。解除の有効期限も署名の発行時刻から72時間（[isUnlocked]）。
 *  - 以前の4桁パスコード（SHA-256 ハッシュ照合）は、公開リポジトリではオフラインで
 *    すぐ総当たりされるため廃止した。4桁の数字・そのハッシュ値はコードに含めない。
 */
object DeveloperOptions {

    /**
     * 開発者オプション認証用の公開鍵（EC P-256 / X.509 SubjectPublicKeyInfo の Base64）。
     *
     * 外部設定の署名鍵（`RemoteConfigSignatureVerifier`）とは別の鍵ペア。
     * 対応する秘密鍵はリポジトリ外（`/workspace/.keys/music-widget-devopt-private.pem`）
     * にだけ置く。
     */
    internal const val DEVOPT_PUBLIC_KEY =
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEH2kMkEgOG2rZPVzSGXZQSOeoedZ6T/Jg6M+zt9eeo6ilp15DVyJLGFyCbXO+EoXqMUznTSo9KGP5S0vkTyprcA=="

    /** チャレンジコードの先頭（バージョン識別子）。 */
    internal const val CHALLENGE_PREFIX = "mw-dev-v1"

    /** チャレンジの nonce のバイト数（16バイト＝16進32文字）。 */
    internal const val NONCE_BYTES = 16

    /** チャレンジの nonce の16進文字数。 */
    internal const val NONCE_HEX_LEN = NONCE_BYTES * 2

    /** 「使い方」を何回続けてタップしたら認証ダイアログを開くか。 */
    internal const val TAP_COUNT = 7

    /** この時間以上タップが空いたら、連打のカウントを 1 からやり直す。 */
    internal const val TAP_RESET_MS = 3_000L

    /** 署名コード（チャレンジ）の有効期限: 72時間（ms）。 */
    const val TTL_MS: Long = 72L * 60L * 60L * 1000L

    /** 未来時刻のずれ（端末の時計のズレ）として許容する上限。 */
    internal const val CLOCK_SKEW_MS: Long = 5L * 60L * 1000L

    /** 貼り付ける署名コード（Base64）の最大文字数。DER 署名は約96文字。 */
    internal const val MAX_TOKEN_CHARS = 512

    /** 失敗がこの回数続いたらチャレンジを作り直す。 */
    internal const val MAX_FAILED_ATTEMPTS = 5

    /** 使い済み nonce を覚えておく上限（プロセス内のみ）。 */
    internal const val MAX_USED_NONCES = 32

    /** 検証結果。UI には短い固定文言だけを出し、内部の詳細は出さない。 */
    enum class VerifyResult {
        /** 署名と期限の両方が正しい。 */
        OK,
        /** 表示中のチャレンジが無い（未発行・成功済み・再生成待ち）。 */
        NO_CHALLENGE,
        /** このチャレンジは使い済み。 */
        USED,
        /** 署名コードの形式が壊れている。 */
        INVALID_TOKEN,
        /** 公開鍵で署名を検証できない（別のチャレンジ用・改ざん等）。 */
        BAD_SIGNATURE,
        /** 発行時刻から72時間を超えている。 */
        EXPIRED,
        /** 発行時刻が未来すぎる（端末の時計ずれが5分超）。 */
        NOT_YET_VALID
    }

    /** 1回分のチャレンジ。 */
    data class Challenge(
        val text: String,
        val nonce: String,
        val issuedAtMs: Long
    ) {
        /** 有効期限（発行時刻 + 72時間）。 */
        val expiresAtMs: Long get() = issuedAtMs + TTL_MS
    }

    private val lock = Any()
    private val secureRandom = SecureRandom()
    private var active: Challenge? = null
    private val usedNonces = ArrayDeque<String>()
    private var unlockedUntilMs: Long = 0L
    private var failedAttempts: Int = 0

    /**
     * テスト専用: 検証に使う公開鍵の差し替え（通常は null で埋め込み鍵を使う）。
     * 本番の秘密鍵はリポジトリ外にあるため、ユニットテストはテスト用の鍵ペアを作って渡す。
     */
    @Volatile
    internal var verificationKeyOverride: PublicKey? = null

    /** 16バイトのランダム nonce（16進小文字32文字）。 */
    internal fun newNonce(random: SecureRandom = secureRandom): String {
        val bytes = ByteArray(NONCE_BYTES)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /** いまの時刻で新しいチャレンジを作る（状態には触れない純粋関数）。 */
    internal fun createChallenge(
        nowMs: Long = System.currentTimeMillis(),
        random: SecureRandom = secureRandom
    ): Challenge {
        val nonce = newNonce(random)
        val issuedAt = nowMs.coerceAtLeast(0L)
        return Challenge(
            text = "$CHALLENGE_PREFIX.$nonce.$issuedAt",
            nonce = nonce,
            issuedAtMs = issuedAt
        )
    }

    /**
     * 表示用のチャレンジを返す。いま有効な未使用チャレンジがあればそれを使い回し、
     * 無い・使い済み・期限切れなら新しく作る（画面の回転などで作り直さないため）。
     */
    fun ensureChallenge(nowMs: Long = System.currentTimeMillis()): Challenge =
        synchronized(lock) {
            val current = active
            if (current != null &&
                current.nonce !in usedNonces &&
                nowMs <= current.issuedAtMs + TTL_MS
            ) {
                return current
            }
            val fresh = createChallenge(nowMs)
            active = fresh
            failedAttempts = 0
            fresh
        }

    /** 表示中のチャレンジ（無ければ null）。 */
    fun currentChallenge(): Challenge? = synchronized(lock) { active }

    /** チャレンジ文字列 `mw-dev-v1.<nonce>.<issuedAtMs>` から発行時刻を読む。壊れていれば null。 */
    internal fun parseChallenge(text: String): Challenge? {
        val parts = text.trim().split('.')
        if (parts.size != 3) return null
        if (parts[0] != CHALLENGE_PREFIX) return null
        val nonce = parts[1]
        if (nonce.length != NONCE_HEX_LEN) return null
        if (nonce.any { it !in '0'..'9' && it !in 'a'..'f' }) return null
        val issued = parts[2].toLongOrNull() ?: return null
        if (issued < 0L) return null
        return Challenge(text = text.trim(), nonce = nonce, issuedAtMs = issued)
    }

    /** 公開鍵の Base64（X.509）を [PublicKey] にする。壊れていれば null。 */
    internal fun parsePublicKey(base64: String): PublicKey? = try {
        val bytes = Base64.decode(base64.trim(), Base64.DEFAULT)
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(bytes))
    } catch (t: Throwable) {
        null
    }

    /** APK に埋め込んだ公開鍵。 */
    internal fun embeddedPublicKey(): PublicKey? = parsePublicKey(DEVOPT_PUBLIC_KEY)

    /**
     * 署名コード（Base64 文字列）を DER 署名バイト列にする。
     *
     * チャットから貼り付けたときの改行・空白は無視し、標準 Base64 / URL-safe Base64 と
     * パディングの有無のどちらでも受け付ける。空・長すぎる・形が壊れている場合は null。
     */
    internal fun decodeToken(tokenInput: String): ByteArray? {
        val cleaned = tokenInput.filterNot { it.isWhitespace() }
        if (cleaned.isEmpty() || cleaned.length > MAX_TOKEN_CHARS) return null
        val standard = cleaned.replace('-', '+').replace('_', '/')
        val modulo = standard.length % 4
        val padded = when (modulo) {
            0 -> standard
            2 -> "$standard=="
            3 -> "$standard="
            else -> return null
        }
        if (!TOKEN_CHARS.matches(padded)) return null
        return try {
            Base64.decode(padded, Base64.DEFAULT)
        } catch (t: Throwable) {
            null
        }
    }

    private val TOKEN_CHARS = Regex("^[A-Za-z0-9+/]+={0,2}$")

    /**
     * チャレンジ文字列と署名コードを、指定した公開鍵と時刻で検証する（純粋関数）。
     *
     * 1. 署名コードの形式（[decodeToken]）
     * 2. `SHA256withECDSA` で [challengeText] の UTF-8 バイト列に対する署名を検証
     * 3. 発行時刻が未来すぎない（[CLOCK_SKEW_MS] 以内）
     * 4. 発行時刻から [TTL_MS]（72時間）を超えていない（ちょうど72時間は有効）
     */
    internal fun verifyToken(
        challengeText: String,
        tokenInput: String,
        nowMs: Long,
        publicKey: PublicKey
    ): VerifyResult {
        val challenge = parseChallenge(challengeText) ?: return VerifyResult.NO_CHALLENGE
        val signatureBytes = decodeToken(tokenInput) ?: return VerifyResult.INVALID_TOKEN
        val valid = try {
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(publicKey)
            verifier.update(signableBytes(challengeText))
            verifier.verify(signatureBytes)
        } catch (t: Throwable) {
            false
        }
        if (!valid) return VerifyResult.BAD_SIGNATURE
        if (nowMs + CLOCK_SKEW_MS < challenge.issuedAtMs) return VerifyResult.NOT_YET_VALID
        if (nowMs > challenge.issuedAtMs + TTL_MS) return VerifyResult.EXPIRED
        return VerifyResult.OK
    }

    /** 検証に使う鍵（テスト用の差し替えがあればそれ、無ければ埋め込みの公開鍵）。 */
    private fun verificationKey(): PublicKey? = verificationKeyOverride ?: embeddedPublicKey()

    /**
     * 表示中のチャレンジに対して署名コードを検証し、正しければロックを解除する。
     *
     * 成功したらチャレンジを使用済みにして破棄し、解除の有効期限を
     * 「チャレンジの発行時刻 + 72時間」にする。失敗が続いたとき・期限切れのときは
     * チャレンジを破棄して次の [ensureChallenge] で新しいものを作る。
     */
    fun verifyAndUnlock(
        tokenInput: String,
        nowMs: Long = System.currentTimeMillis()
    ): VerifyResult = synchronized(lock) {
        val current = active ?: return VerifyResult.NO_CHALLENGE
        if (current.nonce in usedNonces) {
            active = null
            return VerifyResult.USED
        }
        // いまのチャレンジがすでに72時間を過ぎていれば、署名を試す前に失効。
        if (nowMs > current.issuedAtMs + TTL_MS) {
            active = null
            failedAttempts = 0
            return VerifyResult.EXPIRED
        }
        val key = verificationKey() ?: return VerifyResult.BAD_SIGNATURE
        val result = verifyToken(current.text, tokenInput, nowMs, key)
        when (result) {
            VerifyResult.OK -> {
                usedNonces.addLast(current.nonce)
                while (usedNonces.size > MAX_USED_NONCES) usedNonces.removeFirst()
                active = null
                failedAttempts = 0
                // 解除は署名の発行時刻から72時間まで（メモリ上のみ）。
                unlockedUntilMs = current.issuedAtMs + TTL_MS
            }
            else -> {
                failedAttempts++
                if (failedAttempts >= MAX_FAILED_ATTEMPTS ||
                    result == VerifyResult.EXPIRED ||
                    result == VerifyResult.NOT_YET_VALID
                ) {
                    active = null
                    failedAttempts = 0
                }
            }
        }
        result
    }

    /**
     * いま開発者オプションが解除されているか（メモリ上のみ・アプリ再起動でリセット）。
     *
     * 解除の有効期限は署名の発行時刻 + 72時間。ちょうど72時間は有効、1ms 過ぎたら失効。
     */
    fun isUnlocked(nowMs: Long = System.currentTimeMillis()): Boolean = synchronized(lock) {
        val until = unlockedUntilMs
        if (until <= 0L) return false
        if (nowMs > until) {
            unlockedUntilMs = 0L
            return false
        }
        true
    }

    /** テスト用: すべての認証状態を初期化する。 */
    internal fun resetForTest() {
        synchronized(lock) {
            active = null
            usedNonces.clear()
            unlockedUntilMs = 0L
            failedAttempts = 0
        }
        verificationKeyOverride = null
    }

    /**
     * 連打の回数を進める（純粋関数・テスト用）。
     *
     * 前回のタップから [TAP_RESET_MS] 以内なら +1、空いた・未タップなら 1 から。
     */
    internal fun nextTapCount(count: Int, lastTapAt: Long, nowMs: Long): Int =
        if (count > 0 && nowMs >= lastTapAt && nowMs - lastTapAt <= TAP_RESET_MS) count + 1 else 1

    /** 連打が [TAP_COUNT] に届いたか。 */
    internal fun isTapComplete(count: Int): Boolean = count >= TAP_COUNT

    /** テスト・確認用: 公開鍵が P-256 の EC 鍵として読めるか。 */
    internal fun embeddedKeyIsValid(): Boolean = embeddedPublicKey() != null

    /** テスト用: 失敗回数（通常は 0）。 */
    internal fun failedAttemptsForTest(): Int = synchronized(lock) { failedAttempts }

    /** テスト用: 使い済み nonce の数。 */
    internal fun usedNonceCountForTest(): Int = synchronized(lock) { usedNonces.size }

    /** 署名対象の正規化（チャレンジ文字列そのままの UTF-8 バイト列）。 */
    internal fun signableBytes(challengeText: String): ByteArray =
        challengeText.trim().toByteArray(Charsets.UTF_8)
}
