plugins {
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.android") version "2.2.20" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.20" apply false
    // v3.2: 依存ライブラリの既知の脆弱性を調べる（dependencyCheckAnalyze）。
    // 通常のビルドには影響させず、検出してもビルドは失敗させない。
    id("org.owasp.dependencycheck") version "13.0.0" apply false
}
