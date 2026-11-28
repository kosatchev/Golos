import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    alias(libs.plugins.compose.compiler)
    id("kotlin-parcelize")
    id("jacoco")
}

jacoco {
    toolVersion = "0.8.12"
}

val selectedSpeechModel = providers.gradleProperty("speechModel").orElse("gigaam").get()
require(selectedSpeechModel in setOf("gigaam", "parakeet")) {
    "speechModel must be gigaam or parakeet"
}

// Keep private signing material outside version control; CI may supply the same keys via env.
val releaseSigningProperties = providers.gradleProperty("releaseSigningProperties")
    .orElse(providers.environmentVariable("GOLOS_RELEASE_PROPERTIES"))
    .orElse(".signing/release.properties")
val releaseSigning = Properties().apply {
    val propertiesFile = rootProject.file(releaseSigningProperties.get())
    if (propertiesFile.isFile) propertiesFile.inputStream().use { load(it) }
}
fun releaseSigningValue(name: String, environment: String): String? =
    providers.environmentVariable(environment).orNull ?: releaseSigning.getProperty(name)
val releaseStore = releaseSigningValue("storeFile", "GOLOS_RELEASE_STORE_FILE")?.let { rootProject.file(it) }
val releaseStorePassword = releaseSigningValue("storePassword", "GOLOS_RELEASE_STORE_PASSWORD")
val releaseAlias = releaseSigningValue("keyAlias", "GOLOS_RELEASE_KEY_ALIAS")
val releaseKeyPassword = releaseSigningValue("keyPassword", "GOLOS_RELEASE_KEY_PASSWORD")
val validateGolosReleaseSigning by tasks.registering {
    doLast {
        check(releaseStore?.isFile == true && !releaseStorePassword.isNullOrEmpty() &&
            !releaseAlias.isNullOrEmpty() && !releaseKeyPassword.isNullOrEmpty()) {
            "Configure GOLOS_RELEASE_PROPERTIES, .signing/release.properties or GOLOS_RELEASE_* before building a release."
        }
        val keys = KeyStore.getInstance(releaseSigning.getProperty("storeType", "PKCS12"))
        requireNotNull(releaseStore).inputStream().use { keys.load(it, releaseStorePassword!!.toCharArray()) }
        check(keys.isKeyEntry(releaseAlias)) { "Release signing alias has no private key." }
        val certificate = requireNotNull(keys.getCertificate(releaseAlias))
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
            .joinToString("") { "%02x".format(it) }
        check(fingerprint != "ea300a8d232f264bb73c54a85dab4a98fde3a3484b8d4d44ad9f67bffad65584" &&
            (certificate !is X509Certificate || !certificate.subjectX500Principal.name.contains("CN=Android Debug"))) {
            "The public debug key must not sign Golos releases."
        }
    }
}

android {
    namespace = "com.dimowner.audiorecorder"
    compileSdk = 37
    compileSdkMinor = 1
    ndkVersion = "28.2.13676358"
    val localNdk = rootProject.file(".toolchains/android-ndk-r28c")
    if (localNdk.exists()) ndkPath = localNdk.absolutePath

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    androidResources { noCompress += "gguf" }

    defaultConfig {
        applicationId = "com.dimowner.audiorecorder"
        minSdk = 26
        targetSdk = 37
        versionCode = 955
        versionName = "3.0.0-beta.1"
        buildConfigField("String", "SPEECH_MODEL", "\"$selectedSpeechModel\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables.useSupportLibrary = true
    }

    buildFeatures {
        viewBinding = true
    }

    signingConfigs {
        create("dev") {
            storeFile = file("key/debug/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        create("production") {
            storeFile = releaseStore
            storePassword = releaseStorePassword
            keyAlias = releaseAlias
            keyPassword = releaseKeyPassword
            storeType = releaseSigning.getProperty("storeType", "PKCS12")
        }
    }

    buildTypes {
        getByName("release") {
            signingConfig = signingConfigs.getByName("production")
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86") }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
//			firebaseCrashlytics {
//				mappingFileUploadEnabled true
//			}
        }
        // Debug runs on ARM64 devices; release retains all four ABIs, including ChromeOS.
        @Suppress("ChromeOsAbiSupport")
        getByName("debug") {
            // AGP's build-type default also signed the existing debug installations.
            signingConfig = signingConfigs.getByName("debug")
            ndk { abiFilters += "arm64-v8a" }
            isMinifyEnabled = false
            enableUnitTestCoverage = true
            enableAndroidTestCoverage = true
        }
    }

    flavorDimensions += listOf("default")
    productFlavors {
        create("debugConfig") {
            dimension = "default"
            applicationId = "com.dimowner.audiorecorder.debug"
        }
        create("releaseConfig") {
            dimension = "default"
            applicationId = "com.dimowner.audiorecorder"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    sourceSets.getByName("main").assets.srcDir("src/$selectedSpeechModel/assets")
    buildFeatures {
        viewBinding = true
        buildConfig = true
        compose = true
    }
    packaging {
        resources.excludes.addAll(
            listOf(
                "META-INF/LICENSE.md",
                "META-INF/LICENSE-notice.md",
                "META-INF/DEPENDENCIES",
                "META-INF/INDEX.LIST",
            )
        )
    }
    lint {
        warningsAsErrors = true
    }
    testOptions {
        unitTests {
            // Required for Robolectric to access Android resources
            isIncludeAndroidResources = true
        }
    }
}

val prepareParakeetModel by tasks.registering(Exec::class) {
    inputs.file(rootProject.file("scripts/fetch-parakeet-model.py"))
    outputs.file(file("src/parakeet/assets/models/parakeet-ultra-Q8_0.gguf"))
    commandLine("python3", rootProject.file("scripts/fetch-parakeet-model.py").absolutePath)
}
val prepareGigaamModel by tasks.registering(Exec::class) {
    inputs.file(rootProject.file("scripts/fetch-gigaam-model.py"))
    outputs.files(file("src/gigaam/assets/models/gigaam-v3-e2e-rnnt-Q8_0.gguf"),
        file("src/gigaam/assets/models/gigaam-v3-LICENSE.txt"), file("src/gigaam/assets/models/gigaam-v3-NOTICE.txt"))
    commandLine("python3", rootProject.file("scripts/fetch-gigaam-model.py").absolutePath)
}
tasks.named("preBuild").configure { dependsOn(prepareParakeetModel, prepareGigaamModel) }

// Recreate APKs when switching large model assets; incremental ZIPs can retain freed space.
tasks.configureEach {
    if (name.startsWith("pre") && name.endsWith("ReleaseBuild")) dependsOn(validateGolosReleaseSigning)
    if (name.startsWith("package") && (name.endsWith("Debug") || name.endsWith("Release"))) {
        inputs.property("speechModel", selectedSpeechModel)
    }
}

// ── JaCoCo coverage report & verification ──────────────────────────────────────

val jacocoExcludes = listOf(
    // ── Generated / DI ──
    "**/R.class",
    "**/R$*.class",
    "**/BuildConfig.class",
    "**/*_Factory.class",
    "**/*_MembersInjector.class",
    "**/*_Impl.class",
    "**/*_Impl$*.class",
    "**/Hilt_*.class",
    "**/*Module_*.class",
    "**/*_HiltModules*.class",
    "**/*Directions*.class",
    "**/*Args*.class",
    "**/databinding/**",
    "**/di/**",

    // ── UI: Activities, Fragments, Adapters ──
    "**/*Activity.class",
    "**/*Activity$*.class",
    "**/*Fragment.class",
    "**/*Fragment$*.class",
    "**/*Adapter.class",
    "**/*Adapter$*.class",

    // ── UI: custom Views & widgets (legacy) ──
    "**/app/widget/**",

    // ── UI: legacy v1 app screens (Activities, Presenters, Contracts, Views) ──
    "**/app/main/**",
    "**/app/browser/**",
    "**/app/info/**",
    "**/app/lostrecords/**",
    "**/app/records/**",
    "**/app/settings/**",
    "**/app/setup/**",
    "**/app/trash/**",
    "**/app/welcome/**",
    "**/app/moverecords/**",
    "**/app/UiExtensions*",

    // ── UI: Compose screens, components, theme, navigation ──
    "**/v2/app/*Screen*.class",
    "**/v2/app/*Screen*$*.class",
    "**/v2/app/**/*Screen*.class",
    "**/v2/app/**/*Screen*$*.class",
    "**/v2/app/**/*Components*.class",
    "**/v2/app/**/*Components*$*.class",
    "**/v2/app/**/*Widget*.class",
    "**/v2/app/**/*Widget*$*.class",
    "**/v2/app/**/*Dialog*.class",
    "**/v2/app/**/*Dialog*$*.class",
    "**/v2/app/components/**",
    "**/v2/app/ComposePlaygroundScreen*",
    "**/v2/app/ComposePreviewData*",
    "**/v2/app/AppComponents*",
    "**/v2/app/AppExtensions*",
    "**/v2/theme/**",
    "**/v2/navigation/**",

    // ── Compose compiler-generated ──
    "**/*ComposableSingletons*.class",
    "**/*ComposableSingletons*$*.class",
)

// Read compiler output providers so coverage follows AGP's built-in Kotlin layout.
val jacocoClassDirectories = objects.fileCollection()
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    if (name == "compileDebugConfigDebugKotlin") {
        jacocoClassDirectories.from(destinationDirectory.map { directory ->
            directory.asFileTree.matching { exclude(jacocoExcludes) }
        })
    }
}
tasks.withType<org.gradle.api.tasks.compile.JavaCompile>().configureEach {
    if (name == "compileDebugConfigDebugJavaWithJavac") {
        jacocoClassDirectories.from(destinationDirectory.map { directory ->
            directory.asFileTree.matching { exclude(jacocoExcludes) }
        })
    }
}

val jacocoSourceDirectories = files("src/main/java")

val jacocoUnitTestData = fileTree(layout.buildDirectory) {
    include("outputs/unit_test_code_coverage/debugConfigDebugUnitTest/**/*.exec")
}

val jacocoFullExecutionData = fileTree(layout.buildDirectory) {
    include("outputs/unit_test_code_coverage/debugConfigDebugUnitTest/**/*.exec")
    include("outputs/code_coverage/debugConfigDebugAndroidTest/connected/**/*.ec")
}

// Unit-test-only report (fast, no device needed)
tasks.register<JacocoReport>("jacocoTestReport") {
    dependsOn("testDebugConfigDebugUnitTest")

    reports {
        html.required.set(true)
        html.outputLocation.set(layout.buildDirectory.dir("reports/jacoco/html"))
        xml.required.set(true)
        xml.outputLocation.set(layout.buildDirectory.file("reports/jacoco/jacocoTestReport.xml"))
    }

    classDirectories.setFrom(jacocoClassDirectories)
    sourceDirectories.setFrom(jacocoSourceDirectories)
    executionData.setFrom(jacocoUnitTestData)
}

// Combined unit + androidTest report (requires a connected device/emulator)
tasks.register<JacocoReport>("jacocoFullReport") {
    dependsOn("testDebugConfigDebugUnitTest")
    dependsOn("connectedDebugConfigDebugAndroidTest")

    reports {
        html.required.set(true)
        html.outputLocation.set(layout.buildDirectory.dir("reports/jacoco/htmlFull"))
        xml.required.set(true)
        xml.outputLocation.set(layout.buildDirectory.file("reports/jacoco/jacocoFullReport.xml"))
    }

    classDirectories.setFrom(jacocoClassDirectories)
    sourceDirectories.setFrom(jacocoSourceDirectories)
    executionData.setFrom(jacocoFullExecutionData)
}

tasks.register<JacocoCoverageVerification>("jacocoTestCoverageVerification") {
    dependsOn("jacocoFullReport")

    classDirectories.setFrom(jacocoClassDirectories)
    sourceDirectories.setFrom(jacocoSourceDirectories)
    executionData.setFrom(jacocoFullExecutionData)

    violationRules {
        rule {
            limit {
                counter = "LINE"
                value = "COVEREDRATIO"
                minimum = "0.05".toBigDecimal()
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

// junit:junit:4.12 leaks into the main runtime classpath as a transitive dependency
// (e.g. via exoplayer-core). AGP's consistent-resolution then enforces {strictly 4.12}
// on the androidTest classpath, conflicting with the 4.13.2 required by assertThrows.
// Forcing 4.13.2 everywhere aligns both classpaths and removes the conflict.
configurations.all {
    resolutionStrategy {
        force("junit:junit:4.13.2")
        force("org.jetbrains.kotlin:kotlin-metadata-jvm:${libs.versions.kotlin.get()}")
    }
}

composeCompiler {
    reportsDestination = layout.buildDirectory.dir("compose_compiler")
}

dependencies {
    ksp(libs.androidx.room.compiler)
    ksp(libs.hilt.android.compiler)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.timber)
    implementation(libs.androidx.viewpager2)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.documentfile)
    implementation(libs.hilt.android)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.gson)
    implementation(libs.jaudiotagger)
    implementation(libs.mp4parser.muxer)
    implementation(libs.androidx.media)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.common)

    // Compose
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.constraintlayout.compose)
    implementation(libs.androidx.compose.runtime)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.foundation.layout)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material3.adaptive)
    implementation(libs.androidx.compose.ui.viewbinding)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.runtime.livedata)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.compose.ui.tooling)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.hilt.navigation.compose)
    implementation(libs.androidx.compose.material.icons.extended)

    testImplementation(libs.junit)
    testImplementation(libs.androidx.junit.ktx)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.mockk)
    testImplementation(libs.robolectric)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    androidTestImplementation(libs.mockk)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.junit)
}
