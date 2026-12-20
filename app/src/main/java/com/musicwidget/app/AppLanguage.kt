package com.musicwidget.app

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/**
 * v4.0-beta1.0: アプリ内言語の切替（日本語 / English / 简体中文 / 한국어 / 端末に合わせる）。
 *
 * - 保存値は `app_language` の SharedPreferences に1つだけ持つ。
 *   既定は **日本語**（これまでと同じ表示を保つ）。英・中・韓の端末でも、設定で
 *   「端末に合わせる」を選ぶまでは日本語のまま。
 * - 端末に合わせる（[SYSTEM]）では OS の言語を ja / en / zh / ko に対応させ、
 *   それ以外の言語は英語として扱う。
 * - 言語を変えると [MainActivity] が作り直され、`attachBaseContext` で
 *   [localized] した Context が使われる（AppCompat を使わないので自前で包む）。
 * - **日本語以外が選ばれているときは歌詞（歌詞カード・歌詞の指定・ウィジェットの歌詞）を
 *   一切表示しない**（[lyricsVisible]）。各国の著作権・法令を満たしているか確認できないため。
 */
object AppLanguage {

    private const val PREFS = "app_language"
    private const val KEY = "language"

    const val SYSTEM = "system"
    const val JA = "ja"
    const val EN = "en"
    const val ZH = "zh"
    const val KO = "ko"

    val CHOICES = listOf(SYSTEM, JA, EN, ZH, KO)
    val SUPPORTED = listOf(JA, EN, ZH, KO)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 保存されている設定値（未設定・不正値は日本語）。 */
    fun setting(context: Context): String {
        val stored = try {
            prefs(context).getString(KEY, JA)
        } catch (t: Throwable) {
            JA
        }
        return if (stored != null && CHOICES.contains(stored)) stored else JA
    }

    fun setSetting(context: Context, value: String) {
        if (!CHOICES.contains(value)) return
        try {
            prefs(context).edit().putString(KEY, value).apply()
        } catch (t: Throwable) {
            // 保存できなくても既定の言語で動き続ける。
        }
    }

    /** 端末（OS）の言語コードを、対応している4言語のどれかへ寄せる。 */
    fun mapSystemLanguage(language: String?): String = when (language?.lowercase(Locale.ROOT)) {
        JA -> JA
        ZH -> ZH
        KO -> KO
        EN -> EN
        // 未対応の言語は日本語以外として英語扱い（歌詞は表示しない）。
        else -> EN
    }

    /** 実際に使う言語コード（ja / en / zh / ko のどれか）。 */
    fun effectiveLanguage(context: Context): String {
        val setting = setting(context)
        if (setting != SYSTEM) return setting
        val os = try {
            val locales = context.resources.configuration.locales
            if (locales.isEmpty) Locale.getDefault().language else locales[0].language
        } catch (t: Throwable) {
            Locale.getDefault().language
        }
        return mapSystemLanguage(os)
    }

    /** 日本語が選ばれているか（端末に合わせる場合は OS の言語で判断）。 */
    fun isJapanese(context: Context): Boolean = effectiveLanguage(context) == JA

    /**
     * 歌詞まわりの UI・設定・ウィジェット表示を出してよいか。
     * 日本語選択時のみ true。
     */
    fun lyricsVisible(context: Context): Boolean = isJapanese(context)

    /** 設定値に対応する Locale（端末に合わせるは null）。 */
    fun localeFor(setting: String): Locale? = when (setting) {
        JA -> Locale.JAPANESE
        EN -> Locale.ENGLISH
        ZH -> Locale.SIMPLIFIED_CHINESE
        KO -> Locale.KOREAN
        else -> null
    }

    /** 選ばれた言語で資源を読めるようにした Context を返す（端末に合わせるはそのまま）。 */
    fun localized(base: Context): Context {
        val setting = try {
            setting(base)
        } catch (t: Throwable) {
            JA
        }
        val locale = localeFor(setting) ?: return base
        return try {
            val config = Configuration(base.resources.configuration)
            config.setLocale(locale)
            base.createConfigurationContext(config)
        } catch (t: Throwable) {
            base
        }
    }
}
