package com.musicwidget.app

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.util.Log
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * v2.0: the settings screen is a Material Design 3 app.
 *
 * v2.1-beta3.0.1: アプリの起動を不安定にしていた AppCompat の仕組みを全部外した。
 *  - 画面は 100% Jetpack Compose。表示モード（端末 / ライト / ダーク）と
 *    テーマカラーは [ComposeTheme] の中で完結する。
 *  - `AppCompatDelegate.setDefaultNightMode` / `DynamicColors.applyToActivitiesIfAvailable`
 *    は AppCompatActivity を前提にしていて、Compose だけの画面（ComponentActivity）
 *    では効かないうえ、起動直後に触るには危ないので呼ばない。
 *  - 代わりに、落ちたときの原因が実機で分かるように
 *    `Thread.setDefaultUncaughtExceptionHandler` を登録し、[CrashActivity] を出す。
 */
class WidgetApp : Application() {

    /**
     * v4.0-beta1.0: アプリ内言語（設定 > 言語）を、プロセス内の資源にも適用する。
     * ウィジェットや通知リスナーは Application の Context で文字列を読むため、
     * ここで包んでおくと選んだ言語の資源が使われる。
     */
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(AppLanguage.localized(base))
    }

    /**
     * v4.0-beta1.0: アプリ内言語（既定は日本語）を、Application の資源にも適用する。
     *
     * ウィジェット・通知リスナー・テストなど、Activity 以外の Context から
     * `getString()` を読む経路も選んだ言語で揃う。端末に合わせる（SYSTEM）のときは
     * OS の設定をそのまま使う（包まない）。
     */
    private var languageResources: Resources? = null
    private var languageResourcesSetting: String? = null
    private var languageResourcesConfigKey: String? = null

    /** v4.0-beta1.0 修正: ダークモード・文字サイズ・画面密度の変化でも包んだ資源を作り直す。 */
    private fun configKey(config: Configuration): String =
        "${config.uiMode}|${config.fontScale}|${config.densityDpi}|${config.screenWidthDp}|${config.screenHeightDp}"

    override fun onConfigurationChanged(newConfig: Configuration) {
        languageResources = null
        languageResourcesSetting = null
        languageResourcesConfigKey = null
        super.onConfigurationChanged(newConfig)
    }

    override fun getResources(): Resources {
        val base = super.getResources()
        return try {
            val setting = AppLanguage.setting(this)
            if (setting == AppLanguage.SYSTEM) return base
            val locale = AppLanguage.localeFor(setting) ?: return base
            val key = configKey(base.configuration)
            if (languageResources != null && languageResourcesSetting == setting &&
                languageResourcesConfigKey == key
            ) {
                return languageResources!!
            }
            val config = Configuration(base.configuration)
            config.setLocale(locale)
            // baseContext から作る（this から作ると getResources を再帰的に呼ぶ）。
            val wrapped = baseContext.createConfigurationContext(config).resources
            languageResources = wrapped
            languageResourcesSetting = setting
            languageResourcesConfigKey = key
            wrapped
        } catch (t: Throwable) {
            base
        }
    }

    override fun onCreate() {
        super.onCreate()

        // 何より先に入れる。起動直後に落ちてもエラーが画面に残るように。
        installCrashHandler()

        // v2.1-beta2: アプリ内アップデートを廃止した。以前のバージョンが保存した
        // 更新用トークン（update_prefs / github_token）は誰も読まないので、
        // 端末に残さないようにここで消す。
        try {
            deleteSharedPreferences("update_prefs")
        } catch (e: Exception) {
            // 消せなくても動作には影響しない。
        }

        // v3.2-bate14: 30日より古いクラッシュの診断情報は、起動時に自動で消す。
        try {
            CrashStore.prune(this)
        } catch (t: Throwable) {
            // 消せなくても起動は続ける。
        }
    }

    // --------------------------------------------------------------- クラッシュ --

    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                handleCrash(thread, error)
            } catch (t: Throwable) {
                Log.e(TAG, "the crash handler itself failed", t)
            }
            // 壊れた状態のまま動かさない。エラー画面を出す要求を先に投げてから、
            // 少し待ってプロセスを終わらせる（すぐ殺すと画面が出ないことがある）。
            try {
                Thread {
                    try {
                        Thread.sleep(800L)
                    } catch (e: InterruptedException) {
                        // 待てなければそのまま終了へ。
                    }
                    try {
                        previous?.uncaughtException(thread, error)
                    } catch (t: Throwable) {
                        android.os.Process.killProcess(android.os.Process.myPid())
                    }
                }.start()
            } catch (t: Throwable) {
                Log.e(TAG, "could not schedule the process exit", t)
                // v3.3.3: 終了用スレッドを作れない環境でも、壊れた状態のまま
                // 動かさない。前のハンドラ（無ければプロセス終了）へその場で渡す。
                try {
                    val handler = previous
                    if (handler != null) {
                        handler.uncaughtException(thread, error)
                    } else {
                        android.os.Process.killProcess(android.os.Process.myPid())
                    }
                } catch (inner: Throwable) {
                    android.os.Process.killProcess(android.os.Process.myPid())
                }
            }
        }
    }

    /** エラー文を作って残し、[CrashActivity] を開く。 */
    private fun handleCrash(thread: Thread, error: Throwable) {
        val text = describe(thread, error)
        CrashStore.save(this, BuildConfig.VERSION_NAME, text)
        CrashActivity.launch(this, text)
    }

    private fun describe(thread: Thread, error: Throwable): String {
        val trace = StringWriter()
        try {
            error.printStackTrace(PrintWriter(trace))
        } catch (t: Throwable) {
            trace.append(error.toString())
        }
        val time = try {
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.JAPAN).format(Date())
        } catch (t: Throwable) {
            ""
        }
        return buildString {
            append("アプリ: Apple Music ウィジェット v").append(BuildConfig.VERSION_NAME)
            append(" (versionCode ").append(BuildConfig.VERSION_CODE).append(")\n")
            append("端末: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
            append(" / Android ").append(Build.VERSION.RELEASE)
            append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
            append("時刻: ").append(time).append('\n')
            append("スレッド: ").append(thread.name).append("\n\n")
            append(trace.toString())
        }
    }

    private companion object {
        const val TAG = "WidgetApp"
    }
}
