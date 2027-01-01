# Third-party notices for Golos 3.0.0

Android versionCode: 958. Upstream application: Dmytro Ponomarenko, Apache-2.0 (LICENCE).

The runtime graph includes dependency metadata platforms; build and test scopes describe development tooling.
License texts and available artifact/source notices are retained verbatim. Model licenses are separate from the application license.

The TinyASR flavor includes the [TinyASR runtime](https://github.com/dkaraush/tinyasr/tree/c2e03f26442ab2e4b9e14c3919a85eede2f86d84)
and [Telegram's en-ru-uk and TinyLID models](https://huggingface.co/TelegramMessenger/TinyASR/tree/0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239)
under Apache-2.0. Golos exports the Medium weights to TZF3 with per-row INT8
quantization and uses the supplied dequantized end-of-turn head. Silero VAD is
distributed under the [MIT license](third_party/transcribe.cpp/src/third_party/silero_vad/LICENSE).
The [TinyASR preparation script](tools/tinyasr/prepare.py) pins the source revisions
and checksums. The APK includes the notices and license texts in `assets/licenses/tinyasr*.txt`.

Each APK lists the selected model and runtime dependencies in `assets/licenses/manifest.json`.
GigaAM and Parakeet include their own model notices and the combined native library
notices in `assets/models/`.

The TinyASR instrumentation test APK uses two [Google FLEURS](https://huggingface.co/datasets/google/fleurs)
clips under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/).
The [sample inventory](third_party/transcribe.cpp/samples/README.md) lists
the English and Russian utterances. The application APK omits test recordings.

| Component | Scopes | License |
| --- | --- | --- |
| androidx.activity:activity-compose:1.13.0 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.activity:activity-ktx:1.13.0 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.activity:activity:1.13.0 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.annotation:annotation-experimental:1.5.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.annotation:annotation-jvm:1.11.0 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.annotation:annotation:1.10.0 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.appcompat:appcompat-resources:1.7.1 | runtime, test | Apache-2.0 |
| androidx.arch.core:core-common:2.2.0 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.arch.core:core-runtime:2.2.0 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.autofill:autofill:1.0.0 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.collection:collection-jvm:1.6.0 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.collection:collection-ktx:1.6.0 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.collection:collection:1.6.0 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.compose.animation:animation-android:1.13.1 | runtime, test | Apache-2.0 |
| androidx.compose.animation:animation-core-android:1.13.1 | runtime, test | Apache-2.0 |
| androidx.compose.animation:animation-core:1.13.1 | runtime, test | Apache-2.0 |
| androidx.compose.animation:animation:1.13.1 | runtime, test | Apache-2.0 |
| androidx.compose.foundation:foundation-android:1.13.1 | runtime, test | Apache-2.0 |
| androidx.compose.foundation:foundation-layout-android:1.13.1 | runtime, test | Apache-2.0 |
| androidx.compose.foundation:foundation-layout:1.13.1 | runtime, test | Apache-2.0 |
| androidx.compose.foundation:foundation:1.13.1 | runtime, test | Apache-2.0 |
| androidx.compose.material3.adaptive:adaptive-android:1.3.0 | runtime, test | Apache-2.0 |
| androidx.compose.material3.adaptive:adaptive:1.3.0 | runtime, test | Apache-2.0 |
| androidx.compose.material3:material3-android:1.5.0 | runtime, test | Apache-2.0 |
| androidx.compose.material3:material3-ripple-android:1.5.0 | runtime, test | Apache-2.0 |
| androidx.compose.material3:material3-ripple:1.5.0 | runtime, test | Apache-2.0 |
| androidx.compose.material3:material3:1.5.0 | runtime, test | Apache-2.0 |
| androidx.compose.material:material-icons-core-android:1.7.8 | runtime, test | Apache-2.0 |
| androidx.compose.material:material-icons-core:1.7.8 | runtime, test | Apache-2.0 |
| androidx.compose.material:material-icons-extended-android:1.7.8 | runtime, test | Apache-2.0 |
| androidx.compose.material:material-icons-extended:1.7.8 | runtime, test | Apache-2.0 |
| androidx.compose.material:material-ripple-android:1.13.1 | runtime, test | Apache-2.0 |
| androidx.compose.material:material-ripple:1.13.1 | runtime, test | Apache-2.0 |
| androidx.compose.runtime:runtime-android:1.13.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.compose.runtime:runtime-annotation-android:1.13.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.compose.runtime:runtime-annotation:1.13.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.compose.runtime:runtime-retain-android:1.13.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.compose.runtime:runtime-retain:1.13.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.compose.runtime:runtime-saveable-android:1.13.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.compose.runtime:runtime-saveable:1.13.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.compose.runtime:runtime:1.13.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.compose.ui:ui-android:1.13.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.compose.ui:ui-geometry-android:1.13.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.compose.ui:ui-geometry:1.13.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.compose.ui:ui-graphics-android:1.13.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.compose.ui:ui-graphics:1.13.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.compose.ui:ui-test-android:1.13.1 | instrumented-test | Apache-2.0 |
| androidx.compose.ui:ui-test-junit4-android:1.13.1 | instrumented-test | Apache-2.0 |
| androidx.compose.ui:ui-test-junit4:1.13.1 | instrumented-test | Apache-2.0 |
| androidx.compose.ui:ui-test-manifest:1.13.1 | test | Apache-2.0 |
| androidx.compose.ui:ui-test:1.13.1 | instrumented-test | Apache-2.0 |
| androidx.compose.ui:ui-text-android:1.13.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.compose.ui:ui-text:1.13.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.compose.ui:ui-tooling-android:1.13.1 | runtime, test | Apache-2.0 |
| androidx.compose.ui:ui-tooling-data-android:1.13.1 | runtime, test | Apache-2.0 |
| androidx.compose.ui:ui-tooling-data:1.13.1 | runtime, test | Apache-2.0 |
| androidx.compose.ui:ui-tooling-preview-android:1.13.1 | runtime, test | Apache-2.0 |
| androidx.compose.ui:ui-tooling-preview:1.13.1 | runtime, test | Apache-2.0 |
| androidx.compose.ui:ui-tooling:1.13.1 | runtime, test | Apache-2.0 |
| androidx.compose.ui:ui-unit-android:1.13.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.compose.ui:ui-unit:1.13.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.compose.ui:ui-util-android:1.13.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.compose.ui:ui-util:1.13.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.compose.ui:ui:1.13.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.compose:compose-bom:2026.12.00 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.concurrent:concurrent-futures-ktx:1.2.0 | instrumented-test, test | Apache-2.0 |
| androidx.concurrent:concurrent-futures:1.1.0 | instrumented-test, runtime | Apache-2.0 |
| androidx.concurrent:concurrent-futures:1.2.0 | test | Apache-2.0 |
| androidx.constraintlayout:constraintlayout-compose-android:1.1.2 | runtime, test | Apache-2.0 |
| androidx.constraintlayout:constraintlayout-compose:1.1.2 | runtime, test | Apache-2.0 |
| androidx.constraintlayout:constraintlayout-core:1.1.2 | runtime, test | Apache-2.0 |
| androidx.core:core-ktx:1.19.0 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.core:core-splashscreen:1.2.0 | runtime, test | Apache-2.0 |
| androidx.core:core-viewtree:1.0.0 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.core:core:1.19.0 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.customview:customview-poolingcontainer:1.0.0 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.customview:customview:1.0.0 | runtime, test | Apache-2.0 |
| androidx.databinding:databinding-common:9.5.3 | build | Apache-2.0 |
| androidx.databinding:databinding-compiler-common:9.5.3 | build | Apache-2.0 |
| androidx.documentfile:documentfile:1.1.0 | runtime, test | Apache-2.0 |
| androidx.emoji2:emoji2:1.7.0 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.exifinterface:exifinterface:1.3.6 | runtime, test | Apache-2.0 |
| androidx.fragment:fragment:1.5.4 | runtime, test | Apache-2.0 |
| androidx.graphics:graphics-path:1.1.0 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.graphics:graphics-shapes-android:1.0.1 | runtime, test | Apache-2.0 |
| androidx.graphics:graphics-shapes:1.0.1 | runtime, test | Apache-2.0 |
| androidx.hilt:hilt-lifecycle-viewmodel-compose:1.4.0 | runtime, test | Apache-2.0 |
| androidx.hilt:hilt-lifecycle-viewmodel:1.4.0 | runtime, test | Apache-2.0 |
| androidx.hilt:hilt-navigation-compose:1.4.0 | runtime, test | Apache-2.0 |
| androidx.interpolator:interpolator:1.0.0 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.lifecycle:lifecycle-common-java8:2.11.1 | runtime, test | Apache-2.0 |
| androidx.lifecycle:lifecycle-common-jvm:2.11.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.lifecycle:lifecycle-common:2.11.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.lifecycle:lifecycle-livedata-core-ktx:2.11.1 | runtime, test | Apache-2.0 |
| androidx.lifecycle:lifecycle-livedata-core:2.11.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.lifecycle:lifecycle-livedata:2.11.1 | runtime, test | Apache-2.0 |
| androidx.lifecycle:lifecycle-process:2.11.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.lifecycle:lifecycle-runtime-android:2.11.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.lifecycle:lifecycle-runtime-compose-android:2.11.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.lifecycle:lifecycle-runtime-compose:2.11.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.lifecycle:lifecycle-runtime-ktx-android:2.11.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.lifecycle:lifecycle-runtime-ktx:2.11.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.lifecycle:lifecycle-runtime:2.11.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.lifecycle:lifecycle-viewmodel-android:2.11.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.lifecycle:lifecycle-viewmodel-compose-android:2.11.1 | runtime, test | Apache-2.0 |
| androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1 | runtime, test | Apache-2.0 |
| androidx.lifecycle:lifecycle-viewmodel-ktx:2.11.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.lifecycle:lifecycle-viewmodel-savedstate-android:2.11.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.lifecycle:lifecycle-viewmodel-savedstate:2.11.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.lifecycle:lifecycle-viewmodel:2.11.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.loader:loader:1.0.0 | runtime, test | Apache-2.0 |
| androidx.media3:media3-common:1.11.1 | runtime, test | Apache-2.0 |
| androidx.media3:media3-container:1.11.1 | runtime, test | Apache-2.0 |
| androidx.media3:media3-database:1.11.1 | runtime, test | Apache-2.0 |
| androidx.media3:media3-datasource:1.11.1 | runtime, test | Apache-2.0 |
| androidx.media3:media3-decoder:1.11.1 | runtime, test | Apache-2.0 |
| androidx.media3:media3-exoplayer:1.11.1 | runtime, test | Apache-2.0 |
| androidx.media3:media3-extractor:1.11.1 | runtime, test | Apache-2.0 |
| androidx.media:media:1.8.0 | runtime, test | Apache-2.0 |
| androidx.navigation:navigation-common-android:2.10.2 | runtime, test | Apache-2.0 |
| androidx.navigation:navigation-common:2.10.2 | runtime, test | Apache-2.0 |
| androidx.navigation:navigation-compose-android:2.10.2 | runtime, test | Apache-2.0 |
| androidx.navigation:navigation-compose:2.10.2 | runtime, test | Apache-2.0 |
| androidx.navigation:navigation-runtime-android:2.10.2 | runtime, test | Apache-2.0 |
| androidx.navigation:navigation-runtime:2.10.2 | runtime, test | Apache-2.0 |
| androidx.navigationevent:navigationevent-android:1.1.2 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.navigationevent:navigationevent-compose-android:1.1.2 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.navigationevent:navigationevent-compose:1.1.2 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.navigationevent:navigationevent:1.1.2 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.profileinstaller:profileinstaller:1.4.0 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.room:room-common-jvm:2.8.5 | runtime, test | Apache-2.0 |
| androidx.room:room-common:2.8.5 | runtime, test | Apache-2.0 |
| androidx.room:room-ktx:2.8.5 | runtime, test | Apache-2.0 |
| androidx.room:room-runtime-android:2.8.5 | runtime, test | Apache-2.0 |
| androidx.room:room-runtime:2.8.5 | runtime, test | Apache-2.0 |
| androidx.savedstate:savedstate-android:1.5.0 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.savedstate:savedstate-compose-android:1.5.0 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.savedstate:savedstate-compose:1.5.0 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.savedstate:savedstate-ktx:1.5.0 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.savedstate:savedstate:1.5.0 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.sqlite:sqlite-android:2.6.2 | runtime, test | Apache-2.0 |
| androidx.sqlite:sqlite-framework-android:2.6.2 | runtime, test | Apache-2.0 |
| androidx.sqlite:sqlite-framework:2.6.2 | runtime, test | Apache-2.0 |
| androidx.sqlite:sqlite:2.6.2 | runtime, test | Apache-2.0 |
| androidx.startup:startup-runtime:1.1.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.test.espresso:espresso-core:3.7.0 | instrumented-test | Apache-2.0 |
| androidx.test.espresso:espresso-idling-resource:3.7.0 | instrumented-test, test | Apache-2.0 |
| androidx.test.ext:junit-ktx:1.3.0 | test | Apache-2.0 |
| androidx.test.ext:junit:1.3.0 | instrumented-test, test | Apache-2.0 |
| androidx.test.services:storage:1.6.0 | instrumented-test, test | Apache-2.0 |
| androidx.test:core:1.7.0 | instrumented-test, test | Apache-2.0 |
| androidx.test:monitor:1.8.0 | instrumented-test, test | Apache-2.0 |
| androidx.test:runner:1.7.0 | instrumented-test | Apache-2.0 |
| androidx.tracing:tracing:1.2.0 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.vectordrawable:vectordrawable-animated:1.2.0 | runtime, test | Apache-2.0 |
| androidx.vectordrawable:vectordrawable:1.2.0 | runtime, test | Apache-2.0 |
| androidx.versionedparcelable:versionedparcelable:1.1.1 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.viewpager:viewpager:1.0.0 | runtime, test | Apache-2.0 |
| androidx.window:window-core-android:1.5.0 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.window:window-core:1.5.0 | instrumented-test, runtime, test | Apache-2.0 |
| androidx.window:window:1.5.0 | instrumented-test, runtime, test | Apache-2.0 |
| com.almworks.sqlite4java:sqlite4java:1.0.392 | test | Apache-2.0 |
| com.android.application:com.android.application.gradle.plugin:9.5.3 | build | Apache-2.0 |
| com.android.databinding:baseLibrary:9.5.3 | build | Apache-2.0 |
| com.android.test:com.android.test.gradle.plugin:9.5.3 | build | Apache-2.0 |
| com.android.tools.analytics-library:crash:32.5.3 | build | Apache-2.0 |
| com.android.tools.analytics-library:protos:32.5.3 | build | Apache-2.0 |
| com.android.tools.analytics-library:shared:32.5.3 | build | Apache-2.0 |
| com.android.tools.analytics-library:tracker:32.5.3 | build | Apache-2.0 |
| com.android.tools.build.jetifier:jetifier-core:1.0.0-beta10 | build | Apache-2.0 |
| com.android.tools.build.jetifier:jetifier-processor:1.0.0-beta10 | build | Apache-2.0 |
| com.android.tools.build:aapt2-proto:9.5.3-16666295 | build | Apache-2.0 |
| com.android.tools.build:aaptcompiler:9.5.3 | build | Apache-2.0 |
| com.android.tools.build:apksig:9.5.3 | build | Apache-2.0 |
| com.android.tools.build:apkzlib:9.5.3 | build | Apache-2.0 |
| com.android.tools.build:builder-model:9.5.3 | build | Apache-2.0 |
| com.android.tools.build:builder-test-api:9.5.3 | build | Apache-2.0 |
| com.android.tools.build:builder:9.5.3 | build | Apache-2.0 |
| com.android.tools.build:bundletool:1.18.3 | build | Apache-2.0 |
| com.android.tools.build:gradle-api:9.5.3 | build | Apache-2.0 |
| com.android.tools.build:gradle-common-api:9.5.3 | build | Apache-2.0 |
| com.android.tools.build:gradle-settings-api:9.5.3 | build | Apache-2.0 |
| com.android.tools.build:gradle:9.5.3 | build | Apache-2.0 |
| com.android.tools.build:manifest-merger:32.5.3 | build | Apache-2.0 |
| com.android.tools.ddms:ddmlib:32.5.3 | build | Apache-2.0 |
| com.android.tools.layoutlib:layoutlib-api:32.5.3 | build | Apache-2.0 |
| com.android.tools.lint:lint-model:32.5.3 | build | Apache-2.0 |
| com.android.tools.lint:lint-typedef-remover:32.5.3 | build | Apache-2.0 |
| com.android.tools.utp:gradle-work-action-api:32.5.3 | build | Apache-2.0 |
| com.android.tools:annotations:32.5.3 | build | Apache-2.0 |
| com.android.tools:common:32.5.3 | build | Apache-2.0 |
| com.android.tools:dvlib:32.5.3 | build | Apache-2.0 |
| com.android.tools:repository:32.5.3 | build | Apache-2.0 |
| com.android.tools:sdk-common:32.5.3 | build | Apache-2.0 |
| com.android.tools:sdklib:32.5.3 | build | Apache-2.0 |
| com.android:signflinger:9.5.3 | build | Apache-2.0 |
| com.android:zipflinger:9.5.3 | build | Apache-2.0 |
| com.google.auto.value:auto-value-annotations:1.11.1 | test | Apache-2.0 |
| com.google.auto.value:auto-value-annotations:1.6.2 | build | Apache-2.0 |
| com.google.code.findbugs:jsr305:3.0.2 | build, instrumented-test, runtime, test | Apache-2.0 |
| com.google.code.gson:gson:2.11.0 | build | Apache-2.0 |
| com.google.code.gson:gson:2.15.0 | runtime, test | Apache-2.0 |
| com.google.crypto.tink:tink:1.7.0 | build | Apache-2.0 |
| com.google.dagger.hilt.android:com.google.dagger.hilt.android.gradle.plugin:2.60.1 | build | Apache-2.0 |
| com.google.dagger:dagger-lint-aar:2.60.1 | runtime, test | Apache-2.0 |
| com.google.dagger:dagger:2.28.3 | build | Apache-2.0 |
| com.google.dagger:dagger:2.60.1 | runtime, test | Apache-2.0 |
| com.google.dagger:hilt-android-gradle-plugin:2.60.1 | build | Apache-2.0 |
| com.google.dagger:hilt-android:2.60.1 | runtime, test | Apache-2.0 |
| com.google.dagger:hilt-core:2.60.1 | runtime, test | Apache-2.0 |
| com.google.devtools.ksp:com.google.devtools.ksp.gradle.plugin:2.3.14 | build | Apache-2.0 |
| com.google.devtools.ksp:symbol-processing-api:2.3.14 | build | Apache-2.0 |
| com.google.devtools.ksp:symbol-processing-common-deps:2.3.14 | build | Apache-2.0 |
| com.google.devtools.ksp:symbol-processing-gradle-plugin:2.3.14 | build | Apache-2.0 |
| com.google.errorprone:error_prone_annotations:2.36.0 | build | Apache-2.0 |
| com.google.errorprone:error_prone_annotations:2.50.0 | instrumented-test, runtime, test | Apache-2.0 |
| com.google.flatbuffers:flatbuffers-java:1.12.0 | build | Apache-2.0 |
| com.google.guava:failureaccess:1.0.2 | build | Apache-2.0 |
| com.google.guava:failureaccess:1.0.3 | runtime, test | Apache-2.0 |
| com.google.guava:guava:33.4.0-jre | build | Apache-2.0 |
| com.google.guava:guava:33.6.0-android | runtime | Apache-2.0 |
| com.google.guava:guava:33.7.2-jre | test | Apache-2.0 |
| com.google.guava:listenablefuture:9999.0-empty-to-avoid-conflict-with-guava | build, instrumented-test, runtime, test | Apache-2.0 |
| com.google.j2objc:j2objc-annotations:3.0.0 | build | Apache-2.0 |
| com.google.j2objc:j2objc-annotations:3.1 | test | Apache-2.0 |
| com.google.jimfs:jimfs:1.1 | build | Apache-2.0 |
| com.google.protobuf:protobuf-java-util:3.25.5 | build | BSD-3-Clause |
| com.google.protobuf:protobuf-java:3.25.5 | build | BSD-3-Clause |
| com.google.testparameterinjector:test-parameter-injector:1.25 | test | Apache-2.0 |
| com.googlecode.juniversalchardet:juniversalchardet:1.0.3 | build | MPL-1.1 |
| com.ibm.icu:icu4j:79.1 | test | Unicode-3.0 |
| com.jakewharton.android.repackaged:dalvik-dx:9.0.0_r3 | instrumented-test, test | Apache-2.0 |
| com.jakewharton.timber:timber:5.0.1 | runtime, test | Apache-2.0 |
| com.linkedin.dexmaker:dexmaker:2.28.6 | instrumented-test, test | Apache-2.0 |
| com.squareup:javapoet:1.13.0 | build | Apache-2.0 |
| com.squareup:javawriter:2.5.0 | build | Apache-2.0 |
| com.sun.istack:istack-commons-runtime:3.0.8 | build | BSD-3-Clause |
| com.sun.xml.fastinfoset:FastInfoset:1.2.16 | build | Apache-2.0, BSD-3-Clause |
| commons-codec:commons-codec:1.17.1 | build | Apache-2.0 |
| commons-io:commons-io:2.16.1 | build | Apache-2.0 |
| commons-logging:commons-logging:1.2 | build | Apache-2.0 |
| io.mockk:mockk-agent-android:1.14.12 | instrumented-test, test | Apache-2.0 |
| io.mockk:mockk-agent-api-jvm:1.14.12 | instrumented-test, test | Apache-2.0 |
| io.mockk:mockk-agent-api:1.14.12 | instrumented-test, test | Apache-2.0 |
| io.mockk:mockk-agent-jvm:1.14.12 | instrumented-test, test | Apache-2.0 |
| io.mockk:mockk-agent:1.14.12 | instrumented-test, test | Apache-2.0 |
| io.mockk:mockk-android:1.14.12 | instrumented-test, test | Apache-2.0 |
| io.mockk:mockk-core-jvm:1.14.12 | instrumented-test, test | Apache-2.0 |
| io.mockk:mockk-core:1.14.12 | instrumented-test, test | Apache-2.0 |
| io.mockk:mockk-dsl-jvm:1.14.12 | instrumented-test, test | Apache-2.0 |
| io.mockk:mockk-dsl:1.14.12 | instrumented-test, test | Apache-2.0 |
| io.mockk:mockk-jvm:1.14.12 | instrumented-test, test | Apache-2.0 |
| io.mockk:mockk:1.14.12 | instrumented-test, test | Apache-2.0 |
| jakarta.activation:jakarta.activation-api:1.2.1 | build | BSD-3-Clause |
| jakarta.inject:jakarta.inject-api:2.0.1 | runtime, test | Apache-2.0 |
| jakarta.xml.bind:jakarta.xml.bind-api:2.3.2 | build | BSD-3-Clause |
| javax.annotation:javax.annotation-api:1.3.2 | test | LicenseRef-CDDL-GPL-Classpath |
| javax.inject:javax.inject:1 | build, instrumented-test, runtime, test | Apache-2.0 |
| junit:junit:4.13.2 | instrumented-test, runtime, test | EPL-1.0 |
| net.bytebuddy:byte-buddy-agent:1.18.2 | instrumented-test, test | Apache-2.0 |
| net.bytebuddy:byte-buddy:1.18.2 | instrumented-test, test | Apache-2.0 |
| net.java.dev.jna:jna-platform:5.6.0 | build | Apache-2.0, LGPL-2.1-only |
| net.java.dev.jna:jna:5.6.0 | build | Apache-2.0, LGPL-2.1-only |
| net.jthink:jaudiotagger:3.0.1 | runtime, test | LGPL-2.1-or-later |
| net.sf.jopt-simple:jopt-simple:4.9 | build | MIT |
| net.sf.kxml:kxml2:2.3.0 | build | MIT |
| org.apache.commons:commons-compress:1.27.1 | build | Apache-2.0 |
| org.apache.commons:commons-lang3:3.16.0 | build | Apache-2.0 |
| org.apache.httpcomponents:httpclient:4.5.14 | build | Apache-2.0 |
| org.apache.httpcomponents:httpcore:4.4.16 | build | Apache-2.0 |
| org.apache.httpcomponents:httpmime:4.5.6 | build | Apache-2.0 |
| org.aspectj:aspectjrt:1.9.7 | runtime, test | EPL-2.0 |
| org.bitbucket.b_c:jose4j:0.9.5 | build | Apache-2.0 |
| org.bouncycastle:bc-jdk18on-bom:1.86.2 | test | MIT |
| org.bouncycastle:bcpkix-jdk18on:1.80.2 | build | MIT |
| org.bouncycastle:bcprov-jdk18on:1.80.2 | build | MIT |
| org.bouncycastle:bcprov-jdk18on:1.86 | test | MIT |
| org.bouncycastle:bcutil-jdk18on:1.80.2 | build | MIT |
| org.checkerframework:checker-qual:3.43.0 | build | MIT |
| org.conscrypt:conscrypt-openjdk-uber:2.8.0 | test | Apache-2.0 |
| org.glassfish.jaxb:jaxb-runtime:2.3.2 | build | BSD-3-Clause |
| org.glassfish.jaxb:txw2:2.3.2 | build | BSD-3-Clause |
| org.hamcrest:hamcrest-core:1.3 | instrumented-test, runtime, test | BSD-3-Clause |
| org.hamcrest:hamcrest-library:1.3 | instrumented-test | BSD-3-Clause |
| org.jacoco:org.jacoco.agent:0.8.14 | test | EPL-2.0 |
| org.jdom:jdom2:2.0.6 | build | LicenseRef-JDOM |
| org.jetbrains.kotlin.plugin.compose:org.jetbrains.kotlin.plugin.compose.gradle.plugin:2.4.21 | build | Apache-2.0 |
| org.jetbrains.kotlin:compose-compiler-gradle-plugin:2.4.21 | build | Apache-2.0 |
| org.jetbrains.kotlin:fus-statistics-gradle-plugin:2.4.21 | build | Apache-2.0 |
| org.jetbrains.kotlin:kotlin-build-statistics:2.4.21 | build | Apache-2.0 |
| org.jetbrains.kotlin:kotlin-build-tools-api:2.4.21 | build | Apache-2.0 |
| org.jetbrains.kotlin:kotlin-compiler-runner:2.4.21 | build | Apache-2.0 |
| org.jetbrains.kotlin:kotlin-daemon-client:2.4.21 | build | Apache-2.0 |
| org.jetbrains.kotlin:kotlin-gradle-plugin-annotations:2.4.21 | build | Apache-2.0 |
| org.jetbrains.kotlin:kotlin-gradle-plugin-api:2.4.21 | build | Apache-2.0 |
| org.jetbrains.kotlin:kotlin-gradle-plugin-idea-proto:2.4.21 | build | Apache-2.0 |
| org.jetbrains.kotlin:kotlin-gradle-plugin-idea:2.4.21 | build | Apache-2.0 |
| org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21 | build | Apache-2.0 |
| org.jetbrains.kotlin:kotlin-gradle-plugins-bom:2.4.21 | build | Apache-2.0 |
| org.jetbrains.kotlin:kotlin-klib-commonizer-api:2.4.21 | build | Apache-2.0 |
| org.jetbrains.kotlin:kotlin-native-utils:2.4.21 | build | Apache-2.0 |
| org.jetbrains.kotlin:kotlin-parcelize-runtime:2.4.21 | instrumented-test, runtime, test | Apache-2.0 |
| org.jetbrains.kotlin:kotlin-reflect:2.2.21 | instrumented-test, test | Apache-2.0 |
| org.jetbrains.kotlin:kotlin-reflect:2.4.21 | build | Apache-2.0 |
| org.jetbrains.kotlin:kotlin-stdlib-common:2.4.21 | runtime, test | Apache-2.0 |
| org.jetbrains.kotlin:kotlin-stdlib-jdk7:2.2.10 | build | Apache-2.0 |
| org.jetbrains.kotlin:kotlin-stdlib-jdk8:2.2.10 | build | Apache-2.0 |
| org.jetbrains.kotlin:kotlin-stdlib:2.4.21 | build, instrumented-test, runtime, test | Apache-2.0 |
| org.jetbrains.kotlin:kotlin-tooling-core:2.4.21 | build | Apache-2.0 |
| org.jetbrains.kotlin:kotlin-util-io:2.4.21 | build | Apache-2.0 |
| org.jetbrains.kotlin:kotlin-util-klib-metadata:2.4.21 | build | Apache-2.0 |
| org.jetbrains.kotlin:kotlin-util-klib:2.4.21 | build | Apache-2.0 |
| org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0 | instrumented-test, runtime, test | Apache-2.0 |
| org.jetbrains.kotlinx:kotlinx-coroutines-bom:1.11.0 | instrumented-test, runtime, test | Apache-2.0 |
| org.jetbrains.kotlinx:kotlinx-coroutines-bom:1.9.0 | build | Apache-2.0 |
| org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.11.0 | instrumented-test, runtime, test | Apache-2.0 |
| org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.9.0 | build | Apache-2.0 |
| org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0 | instrumented-test, runtime, test | Apache-2.0 |
| org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0 | build | Apache-2.0 |
| org.jetbrains.kotlinx:kotlinx-coroutines-test-jvm:1.11.0 | instrumented-test, test | Apache-2.0 |
| org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0 | instrumented-test, test | Apache-2.0 |
| org.jetbrains.kotlinx:kotlinx-serialization-bom:1.7.3 | instrumented-test, runtime, test | Apache-2.0 |
| org.jetbrains.kotlinx:kotlinx-serialization-core-jvm:1.7.3 | instrumented-test, runtime, test | Apache-2.0 |
| org.jetbrains.kotlinx:kotlinx-serialization-core:1.7.3 | instrumented-test, runtime, test | Apache-2.0 |
| org.jetbrains:annotations:13.0 | build | Apache-2.0 |
| org.jetbrains:annotations:23.0.0 | instrumented-test, runtime, test | Apache-2.0 |
| org.jspecify:jspecify:1.0.0 | instrumented-test, runtime | Apache-2.0 |
| org.jspecify:jspecify:1.0.1 | test | Apache-2.0 |
| org.jvnet.staxex:stax-ex:1.8.1 | build | BSD-3-Clause |
| org.mp4parser:isoparser:1.9.56 | runtime, test | Apache-2.0 |
| org.mp4parser:muxer:1.9.56 | runtime, test | Apache-2.0 |
| org.objenesis:objenesis:3.4 | instrumented-test, test | Apache-2.0 |
| org.ow2.asm:asm-analysis:9.9 | build | BSD-3-Clause |
| org.ow2.asm:asm-commons:9.11.1 | test | BSD-3-Clause |
| org.ow2.asm:asm-commons:9.9 | build | BSD-3-Clause |
| org.ow2.asm:asm-tree:9.11.1 | test | BSD-3-Clause |
| org.ow2.asm:asm-tree:9.9 | build | BSD-3-Clause |
| org.ow2.asm:asm-util:9.9 | build | BSD-3-Clause |
| org.ow2.asm:asm:9.11.1 | test | BSD-3-Clause |
| org.ow2.asm:asm:9.9 | build | BSD-3-Clause |
| org.robolectric:annotations:4.18.1 | test | MIT |
| org.robolectric:junit:4.18.1 | test | MIT |
| org.robolectric:nativeruntime-dist-compat:1.0.20 | test | Apache-2.0 |
| org.robolectric:nativeruntime:4.18.1 | test | MIT |
| org.robolectric:pluginapi:4.18.1 | test | MIT |
| org.robolectric:plugins-maven-dependency-resolver:4.18.1 | test | MIT |
| org.robolectric:resources:4.18.1 | test | MIT |
| org.robolectric:robolectric:4.18.1 | test | MIT |
| org.robolectric:sandbox:4.18.1 | test | MIT |
| org.robolectric:shadowapi:4.18.1 | test | MIT |
| org.robolectric:shadows-framework:4.18.1 | test | MIT |
| org.robolectric:utils-reflector:4.18.1 | test | MIT |
| org.robolectric:utils:4.18.1 | test | MIT |
| org.slf4j:slf4j-api:1.7.30 | build | MIT |
| org.slf4j:slf4j-api:1.8.0-beta4 | runtime, test | MIT |
| org.tensorflow:tensorflow-lite-metadata:0.2.0 | build | Apache-2.0 |
| org.yaml:snakeyaml:2.7 | test | Apache-2.0 |

See [the manifest](licenses/manifest.json) for source links, versions and SHA-256 values.

jaudiotagger 3.0.1 is LGPL-2.1-or-later; its exact corresponding sources are available as
[the Maven source archive](https://repo.maven.apache.org/maven2/net/jthink/jaudiotagger/3.0.1/jaudiotagger-3.0.1-sources.jar).
The application retains its source changes publicly; third-party sources and original notices keep their own terms.
