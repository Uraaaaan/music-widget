package com.musicwidget.app

import android.util.Base64
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

/**
 * v3.3-beta1: 外部設定の電子署名検証（ECDSA P-256 + SHA-256）。
 *
 * 方式の選定理由: アプリの minSdk は 26（Android 8.0）。Ed25519 が標準 API
 * （java.security）で使えるのは API 33 以降で、26〜32 の端末では検証できない。
 * そのため、すべての対応端末で使える **ECDSA P-256 + SHA-256**
 * （`SHA256withECDSA`）を採用する。独自の署名アルゴリズムは使わない。
 *
 *  - 公開鍵は APK に埋め込む（[PRODUCTION_PUBLIC_KEY]）。
 *  - 秘密鍵は APK にも GitHub リポジトリにも入れず、開発者の `/workspace/keys/`
 *    だけに置く（[DEVELOPMENT_PUBLIC_KEY] は debug ビルドでのみ受け付ける）。
 *  - `config.sig` は `config.json` の **正確なバイト列** に対する署名。
 *    文字コード・改行・BOM を勝手に整えてから検証しない。
 *  - 検証に成功するまで JSON をパースしない。
 *
 * 鍵のローテーション: 新しい鍵を [PRODUCTION_PUBLIC_KEYS] の先頭に足し、
 * 旧鍵は移行期間中だけ後ろに残す（両方の署名を受け付ける）。APK 更新で
 * 旧鍵を外せば完了。秘密鍵は決してリポジトリへ入れない。
 */
object RemoteConfigSignatureVerifier {

    /** 本番用の公開鍵（X.509 SubjectPublicKeyInfo の Base64）。 */
    const val PRODUCTION_PUBLIC_KEY =
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEtvGKvyPxCo+99SJZOTLwHb+SmIfNoUEUVmCik+VwMwEcSxwyc1LBEwao2q5Kvk05BoEVqFaVOcY4N7GbEMY/qA=="

    /**
     * 開発・テスト用の公開鍵。**debug ビルドでだけ** 受け付ける。
     * リリース APK には含まれるが、release では検証対象にしない。
     */
    const val DEVELOPMENT_PUBLIC_KEY =
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEQQrvNyBFdfqAY4SooleavQyn/7liw/KH3DoixM6n0LK84nALRQPMy62GHsWtcGwVaFvAn+8NPzoHZuQy5eaE3Q=="

    /** 受け付ける公開鍵（ローテーション時はここへ追加する）。 */
    val PRODUCTION_PUBLIC_KEYS = listOf(PRODUCTION_PUBLIC_KEY)

    /** 署名ファイルの上限（Base64 の DER 署名は 100〜200 文字程度）。 */
    const val MAX_SIGNATURE_CHARS = 1024

    data class Result(val ok: Boolean, val reason: String? = null)

    /** いまのビルドで有効な公開鍵。 */
    fun activeKeys(debug: Boolean = BuildConfig.DEBUG): List<PublicKey> {
        val encoded = ArrayList<String>(PRODUCTION_PUBLIC_KEYS)
        if (debug) encoded += DEVELOPMENT_PUBLIC_KEY
        return encoded.mapNotNull { parseKey(it) }
    }

    /**
     * [payload] の **バイト列そのもの** に対する [signatureBase64] を検証する。
     *
     * 失敗の理由は利用者向けの詳細にせず、内部用の短い ID だけを返す
     * （攻撃者に検証の内訳を渡さない）。
     */
    fun verify(
        payload: ByteArray,
        signatureBase64: String,
        keys: List<PublicKey> = activeKeys()
    ): Result {
        if (payload.isEmpty()) return Result(false, "empty payload")
        val text = signatureBase64.trim()
        if (text.isEmpty()) return Result(false, "empty signature")
        if (text.length > MAX_SIGNATURE_CHARS) return Result(false, "signature too long")
        val signature = try {
            Base64.decode(text, Base64.DEFAULT)
        } catch (t: Throwable) {
            return Result(false, "signature base64")
        }
        if (signature.isEmpty()) return Result(false, "empty signature")
        if (keys.isEmpty()) return Result(false, "no key")
        for (key in keys) {
            try {
                val verifier = Signature.getInstance("SHA256withECDSA")
                verifier.initVerify(key)
                verifier.update(payload)
                if (verifier.verify(signature)) return Result(true)
            } catch (t: Throwable) {
                // 次の鍵で試す（壊れた鍵が1つあっても検証を止めない）。
            }
        }
        return Result(false, "signature mismatch")
    }

    /** 公開鍵の Base64（X.509）を [PublicKey] に。壊れていれば null。 */
    fun parseKey(base64: String): PublicKey? = try {
        val bytes = Base64.decode(base64, Base64.DEFAULT)
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(bytes))
    } catch (t: Throwable) {
        null
    }
}
