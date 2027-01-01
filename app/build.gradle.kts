import com.android.build.api.artifact.SingleArtifact
import groovy.json.JsonOutput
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

// The isolated prototype has no release variant and never loads production credentials.
val tinyAsrPrototype = providers.gradleProperty("tinyAsrPrototype").getOrElse("false").toBooleanStrict()
val unsignedRelease = tinyAsrPrototype || providers.gradleProperty("unsignedRelease").getOrElse("false").toBooleanStrict()
val fdroidBuild = providers.gradleProperty("fdroid").getOrElse("false").toBooleanStrict()
require(!fdroidBuild || !tinyAsrPrototype) { "TinyASR is a standalone debug experiment." }
require(!fdroidBuild || unsignedRelease) { "F-Droid builds require -PunsignedRelease=true." }
val releaseApplicationId = providers.gradleProperty(
    if (fdroidBuild) "app.fdroidApplicationId" else "app.applicationId"
).get()

// Keep private signing material outside version control; CI may supply the same keys via env.
val releaseSigningProperties = providers.gradleProperty("releaseSigningProperties")
    .orElse(providers.environmentVariable("GOLOS_RELEASE_PROPERTIES"))
    .orElse(".signing/release.properties")
val releaseSigning = Properties().apply {
    val propertiesFile = rootProject.file(releaseSigningProperties.get())
    if (!unsignedRelease && propertiesFile.isFile) propertiesFile.inputStream().use { load(it) }
}
fun releaseSigningValue(name: String, environment: String): String? =
    if (unsignedRelease) null else providers.environmentVariable(environment).orNull ?: releaseSigning.getProperty(name)
val releaseStore = releaseSigningValue("storeFile", "GOLOS_RELEASE_STORE_FILE")?.let { rootProject.file(it) }
val releaseStorePassword = releaseSigningValue("storePassword", "GOLOS_RELEASE_STORE_PASSWORD")
val releaseAlias = releaseSigningValue("keyAlias", "GOLOS_RELEASE_KEY_ALIAS")
val releaseKeyPassword = releaseSigningValue("keyPassword", "GOLOS_RELEASE_KEY_PASSWORD")
val validateGolosReleaseSigning by tasks.registering {
    onlyIf { !unsignedRelease }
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
    compileSdk = providers.gradleProperty("app.compileSdk").get().toInt()
    compileSdkMinor = providers.gradleProperty("app.compileSdkMinor").get().toInt()
    ndkVersion = "28.2.13676358"
    val localNdk = rootProject.file(".cache/toolchains/android-ndk-r28c")
    if (localNdk.exists()) ndkPath = localNdk.absolutePath

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    androidResources { noCompress += "gguf" }

    defaultConfig {
        applicationId = releaseApplicationId
        minSdk = providers.gradleProperty("app.minSdk").get().toInt()
        targetSdk = providers.gradleProperty("app.targetSdk").get().toInt()
        versionCode = providers.gradleProperty("app.versionCode").get().toInt()
        versionName = providers.gradleProperty("app.versionName").get()

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables.useSupportLibrary = true
    }

    buildFeatures {
        viewBinding = false
    }

    signingConfigs {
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
            resValue("string", "shortcut_target_package", releaseApplicationId)
            if (!unsignedRelease) {
                signingConfig = signingConfigs.getByName("production")
            }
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
            applicationIdSuffix = ".debug"
            if (!tinyAsrPrototype) resValue("string", "shortcut_target_package", "$releaseApplicationId.debug")
            // AGP's build-type default also signed the existing debug installations.
            signingConfig = signingConfigs.getByName("debug")
            ndk { abiFilters += "arm64-v8a" }
            isMinifyEnabled = false
            enableUnitTestCoverage = true
            enableAndroidTestCoverage = true
        }
    }

    // Models are ordinary Android variants, with independent APKs and caches.
    flavorDimensions += "speechModel"
    if (tinyAsrPrototype) flavorDimensions += "precision"
    productFlavors {
        if (!fdroidBuild) create("tinyasr") {
            dimension = "speechModel"
            externalNativeBuild.cmake.arguments += "-DGOLOS_TINYASR=ON"
            if (!tinyAsrPrototype) {
                buildConfigField("String", "SPEECH_MODEL", "\"tinyasr-medium\"")
            }
        }
        if (tinyAsrPrototype) {
            for ((size, precision) in mapOf("small" to "INT4", "medium" to "INT8", "large" to "FP32")) {
                create(size) {
                    dimension = "precision"
                    // Small upgrades the original prototype. Other precisions have independent data.
                    val suffix = if (size == "small") ".tinyasr" else ".tinyasr.$size"
                    applicationIdSuffix = suffix
                    buildConfigField("String", "SPEECH_MODEL", "\"tinyasr-$size\"")
                    resValue("string", "tinyasr_app_name", "Golos ${size.first().uppercaseChar()} · TinyASR $precision")
                    resValue("string", "shortcut_target_package", "$releaseApplicationId$suffix.debug")
                }
            }
        }
        if (!tinyAsrPrototype) create("gigaam") {
            dimension = "speechModel"
            buildConfigField("String", "SPEECH_MODEL", "\"gigaam\"")
        }
        if (!tinyAsrPrototype) create("parakeet") {
            dimension = "speechModel"
            buildConfigField("String", "SPEECH_MODEL", "\"parakeet\"")
        }
    }
    if (tinyAsrPrototype) {
        sourceSets.getByName("tinyasr").manifest.srcFile("src/tinyasrPrototype/AndroidManifest.xml")
    } else {
        for (model in listOf("gigaam", "parakeet")) {
            sourceSets.getByName(model).kotlin.srcDir("src/gguf/java")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        viewBinding = false
        buildConfig = true
        compose = true
    }
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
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

abstract class GenerateSpeechAssets : Exec() {
    @get:OutputDirectory abstract val assets: DirectoryProperty

    fun generate(script: String, variant: String) {
        workingDir(project.rootDir)
        commandLine("python3", "-B", script, variant)
        argumentProviders.add(CommandLineArgumentProvider { listOf(assets.get().asFile.absolutePath) })
    }
}

abstract class TinyAsrFixture : DefaultTask() {
    @get:InputFile abstract val sample: RegularFileProperty
    @get:InputFile abstract val englishSample: RegularFileProperty
    @get:OutputDirectory abstract val assets: DirectoryProperty

    @TaskAction fun copySample() {
        sample.get().asFile.copyTo(assets.file("fleurs-ru.wav").get().asFile, overwrite = true)
        englishSample.get().asFile.copyTo(assets.file("fleurs-en.wav").get().asFile, overwrite = true)
    }
}

val prepareParakeetModel by tasks.registering(Exec::class) {
    inputs.file(rootProject.file("tools/fetch-parakeet-model.py"))
    outputs.file(file("src/parakeet/assets/models/parakeet-ultra-Q8_0.gguf"))
    commandLine("python3", rootProject.file("tools/fetch-parakeet-model.py").absolutePath)
}
val prepareGigaamModel by tasks.registering(Exec::class) {
    inputs.file(rootProject.file("tools/fetch-gigaam-model.py"))
    outputs.files(file("src/gigaam/assets/models/gigaam-v3-e2e-rnnt-Q8_0.gguf"),
        file("src/gigaam/assets/models/gigaam-v3-LICENSE.txt"), file("src/gigaam/assets/models/gigaam-v3-NOTICE.txt"))
    commandLine("python3", rootProject.file("tools/fetch-gigaam-model.py").absolutePath)
}
// Asset merging and each flavor's Lint tasks consume the generated model files.
// Native tasks are shared between flavors and must not trigger unrelated downloads.
tasks.configureEach {
    val isLintTask = name.contains("lint", ignoreCase = true)
    if (name == "mergeGigaamDebugAssets" || name == "mergeGigaamReleaseAssets" ||
        (isLintTask && name.contains("Gigaam"))) {
        dependsOn(prepareGigaamModel)
    }
    if (name == "mergeParakeetDebugAssets" || name == "mergeParakeetReleaseAssets" ||
        (isLintTask && name.contains("Parakeet"))) {
        dependsOn(prepareParakeetModel)
    }
    // Lint and unit tests do not require the private signing key.
    if (!unsignedRelease && name.startsWith("validateSigning") && name.endsWith("Release")) {
        dependsOn(validateGolosReleaseSigning)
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
    "**/di/**",

    // ── UI: Activities, Fragments, Adapters ──
    "**/*Activity.class",
    "**/*Activity$*.class",
    "**/*Fragment.class",
    "**/*Fragment$*.class",
    "**/*Adapter.class",
    "**/*Adapter$*.class",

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
    if (name == "compileGigaamDebugKotlin") {
        jacocoClassDirectories.from(destinationDirectory.map { directory ->
            directory.asFileTree.matching { exclude(jacocoExcludes) }
        })
    }
}
tasks.withType<org.gradle.api.tasks.compile.JavaCompile>().configureEach {
    if (name == "compileGigaamDebugJavaWithJavac") {
        jacocoClassDirectories.from(destinationDirectory.map { directory ->
            directory.asFileTree.matching { exclude(jacocoExcludes) }
        })
    }
}

val jacocoSourceDirectories = files("src/main/java")

val jacocoUnitTestData = fileTree(layout.buildDirectory) {
    include("outputs/unit_test_code_coverage/gigaamDebugUnitTest/**/*.exec")
}

val jacocoFullExecutionData = fileTree(layout.buildDirectory) {
    include("outputs/unit_test_code_coverage/gigaamDebugUnitTest/**/*.exec")
    include("outputs/code_coverage/gigaamDebugAndroidTest/connected/**/*.ec")
}

// Unit-test-only report (fast, no device needed)
tasks.register<JacocoReport>("jacocoTestReport") {
    dependsOn("testGigaamDebugUnitTest")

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
    dependsOn("testGigaamDebugUnitTest")
    dependsOn("connectedGigaamDebugAndroidTest")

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
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.compose.ui.tooling)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.hilt.navigation.compose)
    implementation(libs.androidx.compose.material.icons.extended)

    // Keep version floors for transitive modules without adding them as direct dependencies.
    constraints {
        implementation(libs.androidx.annotation.jvm)
        implementation(libs.androidx.appcompat.resources)
        implementation(libs.androidx.fragment)
        implementation(libs.androidx.vectordrawable.animated)
        implementation(libs.guava)
    }

    testImplementation(libs.junit)
    testImplementation(libs.androidx.junit.ktx)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.mockk)
    testImplementation(libs.robolectric)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    androidTestImplementation(libs.mockk)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.junit)
}


// Public build information and APK exports. Keep this block local and editable.
val publicCatalog = extensions.getByType<org.gradle.api.artifacts.VersionCatalogsExtension>().named("libs")
val appSlug = providers.gradleProperty("app.slug").get()
val appVersion = providers.gradleProperty("app.versionName").get()
val artifactsDirectory = providers.gradleProperty("app.artifactsDir").getOrElse(
    if (tinyAsrPrototype) "artifacts/tinyasr" else if (fdroidBuild) "artifacts/fdroid"
    else if (unsignedRelease) "artifacts/unsigned" else "artifacts"
)
val modulePath = path
val buildInformation = mutableListOf<() -> Map<String, Any?>>()
val exportGroups = listOf("debug", "release").associateWith { mode ->
    tasks.register("export${mode.replaceFirstChar { it.uppercase() }}") {
        group = "distribution"
        description = "Build and export all $mode APK variants."
    }
}

// The F-Droid edition ships Parakeet under its own installation identity.
androidComponents.beforeVariants { variant ->
    if (tinyAsrPrototype) variant.enable = variant.buildType == "debug"
    if (fdroidBuild) {
        variant.enable = variant.buildType == "release" &&
            variant.productFlavors.any { it.second == "parakeet" }
    }
}

val tinyAsrFixture = tasks.register<TinyAsrFixture>("prepareTinyAsrFixture") {
    sample.set(rootProject.file("third_party/transcribe.cpp/samples/fleurs-ru.wav"))
    englishSample.set(rootProject.file("third_party/transcribe.cpp/samples/fleurs-en.wav"))
}

androidComponents.onVariants { variant ->
    val title = variant.name.replaceFirstChar { it.uppercase() }
    val mode = requireNotNull(variant.buildType)
    val flavor = variant.productFlavors.joinToString("-") { it.second }
    val tinyasr = variant.productFlavors.any { it.second == "tinyasr" }
    val assetSources = requireNotNull(variant.sources.assets)
    val licenses = tasks.register<GenerateSpeechAssets>("generate${title}Licenses") {
        inputs.property("flavor", flavor)
        inputs.files(rootProject.file("LICENCE"), rootProject.file("licenses"),
            rootProject.file("tools/lib/runtime_licenses.py"), rootProject.file("tools/lib/build_info.py"))
        if (tinyasr) {
            inputs.file(rootProject.file("tools/tinyasr/prepare.py"))
        } else {
            inputs.files(rootProject.fileTree("third_party") {
                include("**/LICENSE", "**/LICENSE.*", "**/LICENSES/**", "**/THIRD-PARTY-LICENSES.md")
            })
        }
        generate("tools/lib/runtime_licenses.py", flavor)
    }
    assetSources.addGeneratedSourceDirectory(licenses, GenerateSpeechAssets::assets)
    if (tinyasr) {
        val size = variant.productFlavors.singleOrNull { it.first == "precision" }?.second ?: "bilingual"
        val prepare = tasks.register<GenerateSpeechAssets>("prepare${title}Model") {
            inputs.property("precision", size)
            inputs.files(rootProject.file("tools/tinyasr/prepare.py"), rootProject.file("tools/tinyasr/export_model.py"),
                rootProject.file("third_party/transcribe.cpp/src/third_party/silero_vad/LICENSE"))
            generate("tools/tinyasr/prepare.py", size)
        }
        assetSources.addGeneratedSourceDirectory(prepare, GenerateSpeechAssets::assets)
        variant.androidTest?.sources?.assets?.addGeneratedSourceDirectory(tinyAsrFixture, TinyAsrFixture::assets)
    } else {
        variant.androidTest?.sources?.kotlin?.addStaticSourceDirectory("src/androidTestGguf/java")
    }
    val suffix = providers.gradleProperty("app.${mode}FileSuffix").getOrElse("")
    val edition = if (fdroidBuild) "fdroid-unsigned" else if (unsignedRelease && mode == "release") "unsigned" else ""
    val stem = listOf(appSlug, appVersion, flavor, edition, if (mode == "debug") "debug" else "", suffix)
        .filter { it.isNotEmpty() }.joinToString("-")
    val apkDirectory = variant.artifacts.get(SingleArtifact.APK)
    val minified = android.buildTypes.getByName(mode).isMinifyEnabled
    val mapping = if (minified) variant.artifacts.get(SingleArtifact.OBFUSCATION_MAPPING_FILE) else null
    val assembleTask = "$modulePath:assemble$title"
    val exportName = if (variant.name == mode) "export${title}Apk" else "export$title"
    val category = providers.provider {
        if (mode == "release") "" else if (variant.applicationId.get().endsWith(".qa")) "qa/" else "debug/"
    }
    val exportDirectory = category.map { "$artifactsDirectory/$it$appVersion" }
    val export = tasks.register<Copy>(exportName) {
        group = "distribution"
        description = "Build and export ${variant.name}."
        dependsOn(assembleTask)
        from(apkDirectory) { include("*.apk"); rename { "$stem.apk" } }
        if (mapping != null) from(mapping) { rename { "$stem-mapping.txt" } }
        into(exportDirectory.map { rootProject.file(it) })
    }
    exportGroups.getValue(mode).configure { dependsOn(export) }
    buildInformation += {
        fun relative(file: java.io.File) = file.relativeTo(rootProject.projectDir).invariantSeparatorsPath
        mapOf(
            "name" to variant.name,
            "buildType" to mode,
            "flavors" to variant.productFlavors.toMap(),
            "applicationId" to variant.applicationId.get(),
            "versionName" to variant.outputs.single().versionName.get(),
            "versionCode" to variant.outputs.single().versionCode.get(),
            "minSdk" to variant.minSdk.apiLevel,
            "assembleTask" to assembleTask,
            "exportTask" to "$modulePath:export$title",
            "compileTasks" to listOf("compile${title}Kotlin", "compile${title}JavaWithJavac")
                .filter { tasks.findByName(it) != null }.map { "$modulePath:$it" },
            "unitTestTask" to "test${title}UnitTest".takeIf { tasks.findByName(it) != null }?.let { "$modulePath:$it" },
            "androidTestTask" to "assemble${title}AndroidTest".takeIf { tasks.findByName(it) != null }?.let { "$modulePath:$it" },
            "lintTask" to "$modulePath:lint$title",
            "minifyTask" to "minify${title}WithR8".takeIf { minified }?.let { "$modulePath:$it" },
            "apkDirectory" to relative(apkDirectory.get().asFile),
            "mappingFile" to mapping?.let { relative(it.get().asFile) },
            "artifactStem" to stem,
            "artifactDirectory" to exportDirectory.get()
        )
    }
}

tasks.register("writeBuildInfo") {
    group = "help"
    description = "Write public identity, SDK and actual Android variants to build-info.json."
    val destination = layout.buildDirectory.file("reports/build-info.json")
    outputs.file(destination)
    outputs.upToDateWhen { false }
    doLast {
        val payload = mapOf(
            "schema" to 1,
            "slug" to appSlug,
            "versionName" to android.defaultConfig.versionName,
            "versionCode" to android.defaultConfig.versionCode,
            "applicationId" to android.defaultConfig.applicationId,
            "namespace" to android.namespace,
            "sdk" to mapOf(
                "compile" to "${android.compileSdk}.${android.compileSdkMinor ?: 0}",
                "min" to android.defaultConfig.minSdk,
                "target" to android.defaultConfig.targetSdk,
                "buildTools" to android.buildToolsVersion,
                "ndk" to android.ndkVersion,
                "cmake" to android.externalNativeBuild.cmake.version,
                "jvmTarget" to android.compileOptions.targetCompatibility.toString()
            ),
            "tools" to mapOf("gradle" to gradle.gradleVersion,
                "agp" to publicCatalog.findVersion("androidGradlePlugin").get().requiredVersion,
                "kotlin" to publicCatalog.findVersion("kotlin").get().requiredVersion),
            "runtimeDependenciesTask" to "writeRuntimeDependencies".takeIf { tasks.findByName(it) != null }?.let { "$modulePath:$it" },
            "variants" to buildInformation.map { it() }.sortedBy { it["name"].toString() }
        )
        val file = destination.get().asFile
        file.parentFile.mkdirs()
        file.writeText(JsonOutput.prettyPrint(JsonOutput.toJson(payload)) + "\n")
        println("Build information: ${file.relativeTo(rootProject.projectDir)}")
    }
}
