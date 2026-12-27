# 第三者ソフトウェア・フォントのライセンス表示

対象アプリ: **Music Widget** (`com.musicwidget.app`)

対象バージョン: **v4.0-beta6.0**（versionCode 84）

## リポジトリと本ファイルについて

公開リポジトリ [Uraaaaan/music-widget](https://github.com/Uraaaaan/music-widget) は、Music Widget の **APK 配布専用リポジトリ**です。アプリ本体のソースコードは公開していません。

本ファイルは、アプリのビルドに使用する第三者ライブラリおよび同梱フォントについて、各ライセンスを表示するためのものです。**本ファイルは、Music Widget 本体にオープンソースライセンスを付与するものではありません。** アプリ本体の著作権および利用条件は、第三者コンポーネントのライセンスとは別に扱われます。

## 依存関係の記載範囲

以下は、v4.0-beta6.0 の Gradle ビルド設定で実際に依存関係を解決して得られた全依存関係です（推移的依存を含みます）。

- **セクション 1**: `releaseRuntimeClasspath` に解決される全 86 件（アプリ実行時に含まれる直接依存・推移的依存）
- **セクション 2**: `debugUnitTestRuntimeClasspath` にのみ含まれるテスト専用の 33 件（`releaseRuntimeClasspath` には含まれないもの）。このほか、release と共通する依存のうち 2 件はテスト実行時に異なるバージョンへ解決されます。

Gradle プラグインやビルドツール（Android Gradle Plugin など）は、アプリの実行時依存関係ではないため、この一覧には含めていません。テスト専用依存関係は、APK に同梱されるアプリ実行時ライブラリとは区別して記載しています。

### 解決方法

`./gradlew :app:dependencies --configuration releaseRuntimeClasspath` および `--configuration debugUnitTestRuntimeClasspath` を実行し、あわせて Gradle で各 configuration の解決済み artifact（`resolvedArtifacts`）を確認して、`group:name:version` を実測値として一覧化しました。表のバージョンは、競合解消後の実際の解決バージョンです。

## 1. アプリ実行時の依存関係（`releaseRuntimeClasspath`・推移的依存を含む）

v4.0-beta6.0 の `releaseRuntimeClasspath` で実際に解決された全 86 件です。`app/build.gradle.kts` で `implementation` として直接宣言した次の 7 件と、そこから推移的に解決された依存を含みます。

- `androidx.compose.material3:material3:1.4.0`
- `androidx.compose.ui:ui:1.8.2`
- `androidx.compose.ui:ui-graphics:1.8.2`
- `androidx.compose.foundation:foundation:1.8.1`
- `androidx.activity:activity-compose:1.10.1`
- `com.google.android.material:material:1.12.0`
- `androidx.appcompat:appcompat:1.7.0`

Compose などのマルチプラットフォーム向けモジュールは、宣言したモジュール名（例: `androidx.compose.ui:ui`）ではなく、解決後にクラスパスへ載る実体 artifact（例: `androidx.compose.ui:ui-android`）の名前で記載しています。

すべて **Apache License 2.0** です。全文は「4. Apache License 2.0」に掲載しています。

| ライブラリ | バージョン | ライセンス | 著作権表示・権利者 | 公式情報 |
| --- | --- | --- | --- | --- |
| `androidx.activity:activity-compose` | 1.10.1 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/activity |
| `androidx.activity:activity-ktx` | 1.10.1 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/activity |
| `androidx.activity:activity` | 1.10.1 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/activity |
| `androidx.annotation:annotation-experimental` | 1.4.1 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/annotation |
| `androidx.annotation:annotation-jvm` | 1.9.1 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/annotation |
| `androidx.appcompat:appcompat-resources` | 1.7.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/appcompat |
| `androidx.appcompat:appcompat` | 1.7.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/appcompat |
| `androidx.arch.core:core-common` | 2.2.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/core |
| `androidx.arch.core:core-runtime` | 2.2.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/core |
| `androidx.autofill:autofill` | 1.0.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/autofill |
| `androidx.cardview:cardview` | 1.0.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/cardview |
| `androidx.collection:collection-jvm` | 1.5.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/collection |
| `androidx.collection:collection-ktx` | 1.5.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/collection |
| `androidx.compose.animation:animation-android` | 1.8.1 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/animation |
| `androidx.compose.animation:animation-core-android` | 1.8.1 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/animation |
| `androidx.compose.foundation:foundation-android` | 1.8.1 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/foundation |
| `androidx.compose.foundation:foundation-layout-android` | 1.8.1 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/foundation |
| `androidx.compose.material3:material3-android` | 1.4.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/material3 |
| `androidx.compose.material:material-ripple-android` | 1.8.1 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/material |
| `androidx.compose.runtime:runtime-android` | 1.9.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/runtime |
| `androidx.compose.runtime:runtime-annotation-android` | 1.9.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/runtime |
| `androidx.compose.runtime:runtime-saveable-android` | 1.9.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/runtime |
| `androidx.compose.ui:ui-android` | 1.8.2 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/ui |
| `androidx.compose.ui:ui-geometry-android` | 1.8.2 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/ui |
| `androidx.compose.ui:ui-graphics-android` | 1.8.2 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/ui |
| `androidx.compose.ui:ui-text-android` | 1.8.2 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/ui |
| `androidx.compose.ui:ui-unit-android` | 1.8.2 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/ui |
| `androidx.compose.ui:ui-util-android` | 1.8.2 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/ui |
| `androidx.concurrent:concurrent-futures` | 1.1.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/concurrent |
| `androidx.constraintlayout:constraintlayout-solver` | 2.0.1 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/constraintlayout |
| `androidx.constraintlayout:constraintlayout` | 2.0.1 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/constraintlayout |
| `androidx.coordinatorlayout:coordinatorlayout` | 1.1.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/coordinatorlayout |
| `androidx.core:core-ktx` | 1.13.1 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/core |
| `androidx.core:core-viewtree` | 1.0.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/core |
| `androidx.core:core` | 1.13.1 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/core |
| `androidx.cursoradapter:cursoradapter` | 1.0.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/cursoradapter |
| `androidx.customview:customview-poolingcontainer` | 1.0.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/customview |
| `androidx.customview:customview` | 1.1.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/customview |
| `androidx.documentfile:documentfile` | 1.0.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/documentfile |
| `androidx.drawerlayout:drawerlayout` | 1.1.1 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/drawerlayout |
| `androidx.dynamicanimation:dynamicanimation` | 1.0.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/dynamicanimation |
| `androidx.emoji2:emoji2-views-helper` | 1.4.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/emoji2 |
| `androidx.emoji2:emoji2` | 1.4.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/emoji2 |
| `androidx.fragment:fragment` | 1.5.4 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/fragment |
| `androidx.graphics:graphics-path` | 1.0.1 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/graphics |
| `androidx.interpolator:interpolator` | 1.0.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/interpolator |
| `androidx.legacy:legacy-support-core-utils` | 1.0.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/legacy |
| `androidx.lifecycle:lifecycle-common-java8` | 2.9.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/lifecycle |
| `androidx.lifecycle:lifecycle-common-jvm` | 2.9.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/lifecycle |
| `androidx.lifecycle:lifecycle-livedata-core-ktx` | 2.9.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/lifecycle |
| `androidx.lifecycle:lifecycle-livedata-core` | 2.9.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/lifecycle |
| `androidx.lifecycle:lifecycle-livedata` | 2.9.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/lifecycle |
| `androidx.lifecycle:lifecycle-process` | 2.9.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/lifecycle |
| `androidx.lifecycle:lifecycle-runtime-android` | 2.9.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/lifecycle |
| `androidx.lifecycle:lifecycle-runtime-compose-android` | 2.9.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/lifecycle |
| `androidx.lifecycle:lifecycle-runtime-ktx-android` | 2.9.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/lifecycle |
| `androidx.lifecycle:lifecycle-viewmodel-android` | 2.9.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/lifecycle |
| `androidx.lifecycle:lifecycle-viewmodel-ktx` | 2.9.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/lifecycle |
| `androidx.lifecycle:lifecycle-viewmodel-savedstate-android` | 2.9.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/lifecycle |
| `androidx.lifecycle:lifecycle-viewmodel` | 2.9.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/lifecycle |
| `androidx.loader:loader` | 1.0.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/loader |
| `androidx.localbroadcastmanager:localbroadcastmanager` | 1.0.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/localbroadcastmanager |
| `androidx.print:print` | 1.0.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/print |
| `androidx.profileinstaller:profileinstaller` | 1.4.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/profileinstaller |
| `androidx.recyclerview:recyclerview` | 1.1.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/recyclerview |
| `androidx.resourceinspection:resourceinspection-annotation` | 1.0.1 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/resourceinspection |
| `androidx.savedstate:savedstate-android` | 1.3.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/savedstate |
| `androidx.savedstate:savedstate-compose-android` | 1.3.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/savedstate |
| `androidx.savedstate:savedstate-ktx` | 1.3.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/savedstate |
| `androidx.startup:startup-runtime` | 1.1.1 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/startup |
| `androidx.tracing:tracing` | 1.0.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/tracing |
| `androidx.transition:transition` | 1.5.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/transition |
| `androidx.vectordrawable:vectordrawable-animated` | 1.1.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/vectordrawable |
| `androidx.vectordrawable:vectordrawable` | 1.1.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/vectordrawable |
| `androidx.versionedparcelable:versionedparcelable` | 1.1.1 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/versionedparcelable |
| `androidx.viewpager2:viewpager2` | 1.0.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/viewpager2 |
| `androidx.viewpager:viewpager` | 1.0.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/viewpager |
| `com.google.android.material:material` | 1.12.0 | Apache License 2.0 | Google LLC | https://central.sonatype.com/artifact/com.google.android.material/material/1.12.0 |
| `com.google.errorprone:error_prone_annotations` | 2.15.0 | Apache License 2.0 | Google LLC | https://central.sonatype.com/artifact/com.google.errorprone/error_prone_annotations/2.15.0 |
| `com.google.guava:listenablefuture` | 1.0 | Apache License 2.0 | Google LLC | https://central.sonatype.com/artifact/com.google.guava/listenablefuture/1.0 |
| `org.jetbrains.kotlin:kotlin-stdlib` | 2.2.20 | Apache License 2.0 | JetBrains s.r.o. | https://central.sonatype.com/artifact/org.jetbrains.kotlin/kotlin-stdlib/2.2.20 |
| `org.jetbrains.kotlinx:kotlinx-coroutines-android` | 1.8.1 | Apache License 2.0 | JetBrains s.r.o. | https://central.sonatype.com/artifact/org.jetbrains.kotlinx/kotlinx-coroutines-android/1.8.1 |
| `org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm` | 1.8.1 | Apache License 2.0 | JetBrains s.r.o. | https://central.sonatype.com/artifact/org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm/1.8.1 |
| `org.jetbrains.kotlinx:kotlinx-serialization-core-jvm` | 1.7.3 | Apache License 2.0 | JetBrains s.r.o. | https://central.sonatype.com/artifact/org.jetbrains.kotlinx/kotlinx-serialization-core-jvm/1.7.3 |
| `org.jetbrains:annotations` | 23.0.0 | Apache License 2.0 | JetBrains s.r.o. | https://central.sonatype.com/artifact/org.jetbrains/annotations/23.0.0 |
| `org.jspecify:jspecify` | 1.0.0 | Apache License 2.0 | The JSpecify Authors | https://central.sonatype.com/artifact/org.jspecify/jspecify/1.0.0 |

参考リンク:

- AndroidX の各ライブラリ: https://developer.android.com/jetpack/androidx
- Google Maven: https://maven.google.com/
- Material Components for Android: https://github.com/material-components/material-components-android

## 2. テスト専用の依存関係（`debugUnitTestRuntimeClasspath` のうち release に含まれないもの）

v4.0-beta6.0 の `debugUnitTestRuntimeClasspath` の解決結果は、プロジェクト自身（`:app`）を含めて 120 件です。内訳は、release 実行時と同一の解決結果 84 件、release と共通の名前でテスト実行時にバージョンが異なるもの 2 件（下記「テスト実行時のバージョン差異」）、本セクションのテスト専用 33 件、プロジェクト自身（`:app`）1 件です。

テスト専用の依存は `testImplementation`（`junit:junit:4.13.2`、`org.robolectric:robolectric:4.16.1`）とその推移的依存で、Release APK には含まれません。

| ライブラリ | バージョン | ライセンス | 著作権表示・権利者 | 公式情報 |
| --- | --- | --- | --- | --- |
| `androidx.test.espresso:espresso-idling-resource` | 3.7.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/test |
| `androidx.test:monitor` | 1.8.0 | Apache License 2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx/releases/test |
| `com.almworks.sqlite4java:sqlite4java` | 1.0.392 | Apache License 2.0 | ALM Works | https://github.com/almworks/sqlite4java |
| `com.google.auto.value:auto-value-annotations` | 1.11.0 | Apache License 2.0 | Google LLC | https://github.com/google/auto |
| `com.google.errorprone:error_prone_annotation` | 2.41.0 | Apache License 2.0 | Google LLC | https://github.com/google/error-prone |
| `com.google.guava:failureaccess` | 1.0.3 | Apache License 2.0 | Google LLC | https://github.com/google/guava |
| `com.google.guava:guava` | 33.4.8-jre | Apache License 2.0 | Google LLC | https://github.com/google/guava |
| `com.google.j2objc:j2objc-annotations` | 3.0.0 | Apache License 2.0 | Google LLC | https://github.com/google/j2objc |
| `com.google.testparameterinjector:test-parameter-injector` | 1.18 | Apache License 2.0 | Google LLC | https://github.com/google/TestParameterInjector |
| `com.ibm.icu:icu4j` | 77.1 | Unicode License V3 | Unicode, Inc. | https://icu.unicode.org/ |
| `javax.annotation:javax.annotation-api` | 1.3.2 | CDDL 1.0 / GPL 2.0 with Classpath Exception | Oracle and/or its affiliates | https://github.com/javaee/javax.annotation |
| `javax.inject:javax.inject` | 1 | Apache License 2.0 | Google LLC | https://github.com/javax-inject/javax-inject |
| `junit:junit` | 4.13.2 | Eclipse Public License 1.0 | JUnit contributors | https://github.com/junit-team/junit4 |
| `org.bouncycastle:bcprov-jdk18on` | 1.81 | Bouncy Castle License（MIT 系） | The Legion of the Bouncy Castle Inc. | https://www.bouncycastle.org/ |
| `org.conscrypt:conscrypt-openjdk-uber` | 2.5.2 | Apache License 2.0 | Google LLC | https://github.com/google/conscrypt |
| `org.hamcrest:hamcrest-core` | 1.3 | BSD 3-Clause License | hamcrest.org | https://hamcrest.org/JavaHamcrest/ |
| `org.ow2.asm:asm` | 9.8 | BSD 3-Clause License | INRIA, France Telecom | https://asm.ow2.io/ |
| `org.ow2.asm:asm-commons` | 9.8 | BSD 3-Clause License | INRIA, France Telecom | https://asm.ow2.io/ |
| `org.ow2.asm:asm-tree` | 9.8 | BSD 3-Clause License | INRIA, France Telecom | https://asm.ow2.io/ |
| `org.robolectric:annotations` | 4.16.1 | MIT License | Xtreme Labs、Pivotal Labs、Google Inc. および貢献者 | https://robolectric.org/ |
| `org.robolectric:junit` | 4.16.1 | MIT License | Xtreme Labs、Pivotal Labs、Google Inc. および貢献者 | https://robolectric.org/ |
| `org.robolectric:nativeruntime` | 4.16.1 | MIT License | Xtreme Labs、Pivotal Labs、Google Inc. および貢献者 | https://robolectric.org/ |
| `org.robolectric:nativeruntime-dist-compat` | 1.0.18 | MIT License | Xtreme Labs、Pivotal Labs、Google Inc. および貢献者 | https://robolectric.org/ |
| `org.robolectric:pluginapi` | 4.16.1 | MIT License | Xtreme Labs、Pivotal Labs、Google Inc. および貢献者 | https://robolectric.org/ |
| `org.robolectric:plugins-maven-dependency-resolver` | 4.16.1 | MIT License | Xtreme Labs、Pivotal Labs、Google Inc. および貢献者 | https://robolectric.org/ |
| `org.robolectric:resources` | 4.16.1 | MIT License | Xtreme Labs、Pivotal Labs、Google Inc. および貢献者 | https://robolectric.org/ |
| `org.robolectric:robolectric` | 4.16.1 | MIT License | Xtreme Labs、Pivotal Labs、Google Inc. および貢献者 | https://robolectric.org/ |
| `org.robolectric:sandbox` | 4.16.1 | MIT License | Xtreme Labs、Pivotal Labs、Google Inc. および貢献者 | https://robolectric.org/ |
| `org.robolectric:shadowapi` | 4.16.1 | MIT License | Xtreme Labs、Pivotal Labs、Google Inc. および貢献者 | https://robolectric.org/ |
| `org.robolectric:shadows-framework` | 4.16.1 | MIT License | Xtreme Labs、Pivotal Labs、Google Inc. および貢献者 | https://robolectric.org/ |
| `org.robolectric:utils` | 4.16.1 | MIT License | Xtreme Labs、Pivotal Labs、Google Inc. および貢献者 | https://robolectric.org/ |
| `org.robolectric:utils-reflector` | 4.16.1 | MIT License | Xtreme Labs、Pivotal Labs、Google Inc. および貢献者 | https://robolectric.org/ |
| `org.yaml:snakeyaml` | 2.4 | Apache License 2.0 | SnakeYAML Project | https://bitbucket.org/snakeyaml/snakeyaml |

### テスト実行時のバージョン差異（release と共通の依存）

次の 2 件は、`debugUnitTestRuntimeClasspath` では release 実行時と異なるバージョンに解決されます。いずれも Apache License 2.0 です。

| ライブラリ | release 実行時 | debugUnitTestRuntimeClasspath（テスト実行時） | 著作権表示・権利者 | 公式情報 |
| --- | --- | --- | --- | --- |
| `com.google.errorprone:error_prone_annotations` | 2.15.0 | 2.36.0 | Google LLC | https://github.com/google/error-prone |
| `com.google.guava:listenablefuture` | 1.0 | 9999.0-empty-to-avoid-conflict-with-guava | Google LLC | https://github.com/google/guava |

### Apache License 2.0 以外のライセンス（テスト専用依存）

上記のテスト専用依存のうち、Apache License 2.0 以外のライセンスのライブラリは次のとおりです。配布条件の原文は、表のリンク先を参照してください。

| ライブラリ | ライセンス | ライセンス原文・公式情報 |
| --- | --- | --- |
| `junit:junit` | Eclipse Public License 1.0 | https://github.com/junit-team/junit4/blob/main/LICENSE-junit.txt |
| `org.robolectric:*`（13 件） | MIT License | https://github.com/robolectric/robolectric/blob/master/LICENSE |
| `org.hamcrest:hamcrest-core` | BSD 3-Clause License | https://hamcrest.org/JavaHamcrest/ |
| `org.ow2.asm:asm` / `asm-tree` / `asm-commons` | BSD 3-Clause License | https://asm.ow2.io/ |
| `com.ibm.icu:icu4j` | Unicode License V3 | https://icu.unicode.org/ |
| `org.bouncycastle:bcprov-jdk18on` | Bouncy Castle License（MIT 系） | https://www.bouncycastle.org/ |
| `javax.annotation:javax.annotation-api` | CDDL 1.0 / GPL 2.0 with Classpath Exception | https://github.com/javaee/javax.annotation |

参考リンク: AndroidX Test - https://developer.android.com/jetpack/androidx/releases/test

## 3. 同梱フォント

### Anton

- 使用ファイル: `app/src/main/res/font/anton_regular.ttf`
- 用途: at Music の見出し、再生時間、順位数字などの英数字表示
- ライセンス: SIL Open Font License, Version 1.1
- 取得元: [Google Fonts - Anton](https://github.com/google/fonts/tree/main/ofl/anton)
- ライセンス原文: [`licenses/Anton-OFL.txt`](licenses/Anton-OFL.txt)

フォントファイルには Basic Latin と数字を中心としたサブセットが使用されています。Anton の著作権表示と SIL Open Font License 1.1 の全文は、同梱の `licenses/Anton-OFL.txt`（および下記）を参照してください。

v4.0-beta6.0 でアプリに同梱しているフォントは Anton のみです（`app/src/main/res/font/` の `anton_regular.ttf`、`licenses/` の `Anton-OFL.txt`）。

### SIL Open Font License 1.1（Anton）

```
Copyright 2020 The Anton Project Authors (https://github.com/googlefonts/AntonFont.git)

This Font Software is licensed under the SIL Open Font License, Version 1.1.
This license is copied below, and is also available with a FAQ at:
http://scripts.sil.org/OFL


-----------------------------------------------------------
SIL OPEN FONT LICENSE Version 1.1 - 26 February 2007
-----------------------------------------------------------

PREAMBLE
The goals of the Open Font License (OFL) are to stimulate worldwide
development of collaborative font projects, to support the font creation
efforts of academic and linguistic communities, and to provide a free and
open framework in which fonts may be shared and improved in partnership
with others.

The OFL allows the licensed fonts to be used, studied, modified and
redistributed freely as long as they are not sold by themselves. The
fonts, including any derivative works, can be bundled, embedded, 
redistributed and/or sold with any software provided that any reserved
names are not used by derivative works. The fonts and derivatives,
however, cannot be released under any other type of license. The
requirement for fonts to remain under this license does not apply
to any document created using the fonts or their derivatives.

DEFINITIONS
"Font Software" refers to the set of files released by the Copyright
Holder(s) under this license and clearly marked as such. This may
include source files, build scripts and documentation.

"Reserved Font Name" refers to any names specified as such after the
copyright statement(s).

"Original Version" refers to the collection of Font Software components as
distributed by the Copyright Holder(s).

"Modified Version" refers to any derivative made by adding to, deleting,
or substituting -- in part or in whole -- any of the components of the
Original Version, by changing formats or by porting the Font Software to a
new environment.

"Author" refers to any designer, engineer, programmer, technical
writer or other person who contributed to the Font Software.

PERMISSION & CONDITIONS
Permission is hereby granted, free of charge, to any person obtaining
a copy of the Font Software, to use, study, copy, merge, embed, modify,
redistribute, and sell modified and unmodified copies of the Font
Software, subject to the following conditions:

1) Neither the Font Software nor any of its individual components,
in Original or Modified Versions, may be sold by itself.

2) Original or Modified Versions of the Font Software may be bundled,
redistributed and/or sold with any software, provided that each copy
contains the above copyright notice and this license. These can be
included either as stand-alone text files, human-readable headers or
in the appropriate machine-readable metadata fields within text or
binary files as long as those fields can be easily viewed by the user.

3) No Modified Version of the Font Software may use the Reserved Font
Name(s) unless explicit written permission is granted by the corresponding
Copyright Holder. This restriction only applies to the primary font name as
presented to the users.

4) The name(s) of the Copyright Holder(s) or the Author(s) of the Font
Software shall not be used to promote, endorse or advertise any
Modified Version, except to acknowledge the contribution(s) of the
Copyright Holder(s) and the Author(s) or with their explicit written
permission.

5) The Font Software, modified or unmodified, in part or in whole,
must be distributed entirely under this license, and must not be
distributed under any other license. The requirement for fonts to
remain under this license does not apply to any document created
using the Font Software.

TERMINATION
This license becomes null and void if any of the above conditions are
not met.

DISCLAIMER
THE FONT SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO ANY WARRANTIES OF
MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT
OF COPYRIGHT, PATENT, TRADEMARK, OR OTHER RIGHT. IN NO EVENT SHALL THE
COPYRIGHT HOLDER BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
INCLUDING ANY GENERAL, SPECIAL, INDIRECT, INCIDENTAL, OR CONSEQUENTIAL
DAMAGES, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING
FROM, OUT OF THE USE OR INABILITY TO USE THE FONT SOFTWARE OR FROM
OTHER DEALINGS IN THE FONT SOFTWARE.
```

## 4. Apache License 2.0

以下は Apache License 2.0 の全文です。

```
                                 Apache License
                           Version 2.0, January 2004
                        http://www.apache.org/licenses/

   TERMS AND CONDITIONS FOR USE, REPRODUCTION, AND DISTRIBUTION

   1. Definitions.

      "License" shall mean the terms and conditions for use, reproduction,
      and distribution as defined by Sections 1 through 9 of this document.

      "Licensor" shall mean the copyright owner or entity authorized by
      the copyright owner that is granting the License.

      "Legal Entity" shall mean the union of the acting entity and all
      other entities that control, are controlled by, or are under common
      control with that entity. For the purposes of this definition,
      "control" means (i) the power, direct or indirect, to cause the
      direction or management of such entity, whether by contract or
      otherwise, or (ii) ownership of fifty percent (50%) or more of the
      outstanding shares, or (iii) beneficial ownership of such entity.

      "You" (or "Your") shall mean an individual or Legal Entity
      exercising permissions granted by this License.

      "Source" form shall mean the preferred form for making modifications,
      including but not limited to software source code, documentation
      source, and configuration files.

      "Object" form shall mean any form resulting from mechanical
      transformation or translation of a Source form, including but
      not limited to compiled object code, generated documentation,
      and conversions to other media types.

      "Work" shall mean the work of authorship, whether in Source or
      Object form, made available under the License, as indicated by a
      copyright notice that is included in or attached to the work
      (an example is provided in the Appendix below).

      "Derivative Works" shall mean any work, whether in Source or Object
      form, that is based on (or derived from) the Work and for which the
      editorial revisions, annotations, elaborations, or other modifications
      represent, as a whole, an original work of authorship. For the purposes
      of this License, Derivative Works shall not include works that remain
      separable from, or merely link (or bind by name) to the interfaces of,
      the Work and Derivative Works thereof.

      "Contribution" shall mean any work of authorship, including
      the original version of the Work and any modifications or additions
      to that Work or Derivative Works thereof, that is intentionally
      submitted to Licensor for inclusion in the Work by the copyright owner
      or by an individual or Legal Entity authorized to submit on behalf of
      the copyright owner. For the purposes of this definition, "submitted"
      means any form of electronic, verbal, or written communication sent
      to the Licensor or its representatives, including but not limited to
      communication on electronic mailing lists, source code control systems,
      and issue tracking systems that are managed by, or on behalf of, the
      Licensor for the purpose of discussing and improving the Work, but
      excluding communication that is conspicuously marked or otherwise
      designated in writing by the copyright owner as "Not a Contribution."

      "Contributor" shall mean Licensor and any individual or Legal Entity
      on behalf of whom a Contribution has been received by Licensor and
      subsequently incorporated within the Work.

   2. Grant of Copyright License. Subject to the terms and conditions of
      this License, each Contributor hereby grants to You a perpetual,
      worldwide, non-exclusive, no-charge, royalty-free, irrevocable
      copyright license to reproduce, prepare Derivative Works of,
      publicly display, publicly perform, sublicense, and distribute the
      Work and such Derivative Works in Source or Object form.

   3. Grant of Patent License. Subject to the terms and conditions of
      this License, each Contributor hereby grants to You a perpetual,
      worldwide, non-exclusive, no-charge, royalty-free, irrevocable
      (except as stated in this section) patent license to make, have made,
      use, offer to sell, sell, import, and otherwise transfer the Work,
      where such license applies only to those patent claims licensable
      by such Contributor that are necessarily infringed by their
      Contribution(s) alone or by combination of their Contribution(s)
      with the Work to which such Contribution(s) was submitted. If You
      institute patent litigation against any entity (including a
      cross-claim or counterclaim in a lawsuit) alleging that the Work
      or a Contribution incorporated within the Work constitutes direct
      or contributory patent infringement, then any patent licenses
      granted to You under this License for that Work shall terminate
      as of the date such litigation is filed.

   4. Redistribution. You may reproduce and distribute copies of the
      Work or Derivative Works thereof in any medium, with or without
      modifications, and in Source or Object form, provided that You
      meet the following conditions:

      (a) You must give any other recipients of the Work or
          Derivative Works a copy of this License; and

      (b) You must cause any modified files to carry prominent notices
          stating that You changed the files; and

      (c) You must retain, in the Source form of any Derivative Works
          that You distribute, all copyright, patent, trademark, and
          attribution notices from the Source form of the Work,
          excluding those notices that do not pertain to any part of
          the Derivative Works; and

      (d) If the Work includes a "NOTICE" text file as part of its
          distribution, then any Derivative Works that You distribute must
          include a readable copy of the attribution notices contained
          within such NOTICE file, excluding those notices that do not
          pertain to any part of the Derivative Works, in at least one
          of the following places: within a NOTICE text file distributed
          as part of the Derivative Works; within the Source form or
          documentation, if provided along with the Derivative Works; or,
          within a display generated by the Derivative Works, if and
          wherever such third-party notices normally appear. The contents
          of the NOTICE file are for informational purposes only and
          do not modify the License. You may add Your own attribution
          notices within Derivative Works that You distribute, alongside
          or as an addendum to the NOTICE text from the Work, provided
          that such additional attribution notices cannot be construed
          as modifying the License.

      You may add Your own copyright statement to Your modifications and
      may provide additional or different license terms and conditions
      for use, reproduction, or distribution of Your modifications, or
      for any such Derivative Works as a whole, provided Your use,
      reproduction, and distribution of the Work otherwise complies with
      the conditions stated in this License.

   5. Submission of Contributions. Unless You explicitly state otherwise,
      any Contribution intentionally submitted for inclusion in the Work
      by You to the Licensor shall be under the terms and conditions of
      this License, without any additional terms or conditions.
      Notwithstanding the above, nothing herein shall supersede or modify
      the terms of any separate license agreement you may have executed
      with Licensor regarding such Contributions.

   6. Trademarks. This License does not grant permission to use the trade
      names, trademarks, service marks, or product names of the Licensor,
      except as required for reasonable and customary use in describing the
      origin of the Work and reproducing the content of the NOTICE file.

   7. Disclaimer of Warranty. Unless required by applicable law or
      agreed to in writing, Licensor provides the Work (and each
      Contributor provides its Contributions) on an "AS IS" BASIS,
      WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or
      implied, including, without limitation, any warranties or conditions
      of TITLE, NON-INFRINGEMENT, MERCHANTABILITY, or FITNESS FOR A
      PARTICULAR PURPOSE. You are solely responsible for determining the
      appropriateness of using or redistributing the Work and assume any
      risks associated with Your exercise of permissions under this License.

   8. Limitation of Liability. In no event and under no legal theory,
      whether in tort (including negligence), contract, or otherwise,
      unless required by applicable law (such as deliberate and grossly
      negligent acts) or agreed to in writing, shall any Contributor be
      liable to You for damages, including any direct, indirect, special,
      incidental, or consequential damages of any character arising as a
      result of this License or out of the use or inability to use the
      Work (including but not limited to damages for loss of goodwill,
      work stoppage, computer failure or malfunction, or any and all
      other commercial damages or losses), even if such Contributor
      has been advised of the possibility of such damages.

   9. Accepting Warranty or Additional Liability. While redistributing
      the Work or Derivative Works thereof, You may choose to offer,
      and charge a fee for, acceptance of support, warranty, indemnity,
      or other liability obligations and/or rights consistent with this
      License. However, in accepting such obligations, You may act only
      on Your own behalf and on Your sole responsibility, not on behalf
      of any other Contributor, and only if You agree to indemnify,
      defend, and hold each Contributor harmless for any liability
      incurred by, or claims asserted against, such Contributor by reason
      of your accepting any such warranty or additional liability.

   END OF TERMS AND CONDITIONS

   APPENDIX: How to apply the Apache License to your work.

      To apply the Apache License to your work, attach the following
      boilerplate notice, with the fields enclosed by brackets "[]"
      replaced with your own identifying information. (Don't include
      the brackets!)  The text should be enclosed in the appropriate
      comment syntax for the file format. We also recommend that a
      file or class name and description of purpose be included on the
      same "printed page" as the copyright notice for easier
      identification within third-party archives.

   Copyright [yyyy] [name of copyright owner]

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

       http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License.
```

---

最終更新: 2026年12月27日（v4.0-beta6.0）
