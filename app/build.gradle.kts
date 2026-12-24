import com.dika.docs.GenerateInAppDocsTask
import org.gradle.api.file.ArchiveOperations
import org.gradle.api.file.FileSystemOperations
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters
import java.io.File
import java.io.FileInputStream
import java.net.URI
import java.security.MessageDigest
import java.util.Properties
import javax.inject.Inject

// Fetches the wake-word (KWS) spotter files into the APK's assets at build time. Upstream ships them
// only inside a tar.bz2, the encoder/joiner quantized to int8 but the decoder only in fp32; the four
// names below are the exact ones KwsAssets (voice/WakeWordDetector.kt) opens. Files are cached under
// the git-ignored `.kws-cache/` (outside the task's @OutputDirectory, which Gradle wipes each run), so
// a warm build never touches the network; a cold build downloads from GitHub, and a developer may drop
// the archive at `.kws-cache/kws.tar.bz2` (or a whole `.kws-cache/kws/` tree) to build fully offline.
abstract class DownloadKwsTask @Inject constructor(
    private val fs: FileSystemOperations,
    private val archives: ArchiveOperations,
) : DefaultTask() {
    @get:org.gradle.api.tasks.Input
    abstract val archiveUrl: org.gradle.api.provider.Property<String>

    // Not an @InputDirectory: `.kws-cache/` is git-ignored scratch the task itself creates, and a
    // declared input must already exist when Gradle snapshots it. On a clean checkout (CI) that
    // validation failed the build before the task action ever ran ("property 'cacheDirProp'
    // specifies directory ... which doesn't exist"). The fetched files land in @OutputDirectory,
    // which is what the build consumes.
    @get:org.gradle.api.tasks.Internal
    abstract val cacheDirProp: org.gradle.api.file.DirectoryProperty

    @get:org.gradle.api.tasks.OutputDirectory
    abstract val assetsOut: org.gradle.api.file.DirectoryProperty

    // The four files KwsAssets opens, pinned to the upstream kws-models 2025-12-20 archive.
    // Every path into the build (warm cache, freshly extracted archive, pre-placed offline tree)
    // is verified against these digests, so a truncated download or a swapped mirror cannot ship.
    private val wanted = mapOf(
        "encoder-epoch-13-avg-2-chunk-16-left-64.int8.onnx" to
            "408bbd740838c42d5bf6d1c5b80b3c88b616c7860b92d980328b5b068c76ae48",
        "decoder-epoch-13-avg-2-chunk-16-left-64.onnx" to
            "63a22dd60f40fff082ac3e09afa507f6787da36df76ded2fbe145fa233e22c21",
        "joiner-epoch-13-avg-2-chunk-16-left-64.int8.onnx" to
            "190d4067b4cc20b72a42a1916e69d92052000fb7051a427ebb1bc72a69207dc1",
        "tokens.txt" to
            "2d3f32311f9b692b964da3c90e830258d3e78e013cb0c992dbfb15cd5a1a71b0",
    )

    @org.gradle.api.tasks.TaskAction
    fun run() {
        val outKws = File(assetsOut.asFile.get(), "kws").apply { mkdirs() }
        val cache = cacheDirProp.asFile.get()
        val cacheKws = File(cache, "kws")
        // Reuse an already-extracted cache tree only when every file still matches its digest.
        if (wanted.keys.all { File(cacheKws, it).isFile } && verify(cacheKws)) {
            copyToOut(cacheKws, outKws)
            verifyOut(outKws)
            logger.lifecycle("KWS assets copied from verified cache $cacheKws")
            return
        }
        // Missing or tampered cache: start over from the archive.
        cacheKws.deleteRecursively()
        // mkdirs must precede the download: on a clean checkout (CI) `.kws-cache/` does not exist yet,
        // and opening the archive for writing there would throw before a single byte is fetched.
        cache.mkdirs()
        val tar = File(cache, "kws.tar.bz2")
        if (!tar.isFile) {
            download(archiveUrl.get(), tar)
        }
        fs.copy {
            from(archives.tarTree(tar))
            into(cacheKws)
            includeEmptyDirs = false
            eachFile {
                if (file.name in wanted.keys) {
                    relativePath = RelativePath(true, file.name)
                } else {
                    exclude()
                }
            }
        }
        check(wanted.keys.all { File(cacheKws, it).isFile }) {
            "KWS archive did not contain all of ${wanted.keys}"
        }
        if (!verify(cacheKws)) {
            tar.delete()
            cacheKws.deleteRecursively()
            throw GradleException(
                "KWS assets failed SHA-256 verification; the downloaded archive is corrupt or was " +
                    "replaced upstream. Delete .kws-cache and retry, or pre-place verified files.",
            )
        }
        copyToOut(cacheKws, outKws)
        verifyOut(outKws)
        logger.lifecycle("KWS assets ready in $outKws")
    }

    private fun copyToOut(from: File, to: File) {
        wanted.keys.forEach { f -> File(from, f).copyTo(File(to, f), overwrite = true) }
    }

    private fun verify(dir: File): Boolean = wanted.all { (name, expected) ->
        val file = File(dir, name)
        val actual = if (file.isFile) sha256(file) else null
        if (actual != expected) {
            logger.warn("KWS asset $name failed verification: expected=$expected actual=${actual ?: "missing"}")
        }
        actual == expected
    }

    private fun verifyOut(dir: File) {
        check(verify(dir)) { "KWS assets in $dir do not match the pinned SHA-256 digests" }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun download(url: String, dest: File) {
        logger.lifecycle("downloading KWS archive from $url")
        val tmp = File(dest.parentFile, dest.name + ".part")
        val conn = URI(url).toURL().openConnection() as java.net.HttpURLConnection
        conn.instanceFollowRedirects = true
        conn.connectTimeout = 20_000
        conn.readTimeout = 60_000
        try {
            conn.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
        } catch (e: Exception) {
            tmp.delete()
            dest.delete()
            throw RuntimeException(
                "could not download the KWS archive; pre-place it at $dest to build offline " +
                    "(or set .kws-cache/kws/ with the four files)", e,
            )
        } finally {
            conn.disconnect()
        }
    }
}

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.test.retry)
    alias(libs.plugins.kover)
    alias(libs.plugins.detekt)
    alias(libs.plugins.roborazzi)
    alias(libs.plugins.androidx.baselineprofile)
}

// versionCode 自动递增：取 git 提交数，不再每次发版手动改。
// 基线 482：v1.3.0 是第 84 个提交，对应 versionCode 566；之后每多一个提交 +1。
// ValueSource 让配置缓存感知提交数变化；读不到提交数（浅克隆/无 git）时用最低值 566 兜底。
val VERSION_CODE_BASE = 482
val VERSION_CODE_FLOOR = 566
abstract class GitCommitCountValueSource : ValueSource<Int, GitCommitCountValueSource.Params> {
    interface Params : ValueSourceParameters {
        val projectDir: Property<String>
    }

    override fun obtain(): Int = runCatching {
        val proc = ProcessBuilder("git", "rev-list", "--count", "HEAD")
            .directory(File(parameters.projectDir.get()))
            .redirectErrorStream(true)
            .start()
        val out = proc.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
        if (proc.waitFor() == 0) out.toIntOrNull() ?: 0 else 0
    }.getOrDefault(0)
}
val gitCommitCount: Provider<Int> = providers.of(GitCommitCountValueSource::class) {
    parameters.projectDir.set(rootProject.projectDir.absolutePath)
}
val autoVersionCode: Int = maxOf(VERSION_CODE_FLOOR, VERSION_CODE_BASE + gitCommitCount.get())

// Release signing is loaded from keystore.properties (gitignored, never in VCS).
// When the file is absent (CI, fresh clone), the release build is left unsigned.
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) load(FileInputStream(keystorePropsFile))
}

android {
    namespace = "com.dika.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.dika.app"
        minSdk = 29
        // targetSdk 34: Android 10 (API 29) keeps legacy shared-storage File access through
        // requestLegacyExternalStorage in the manifest; Android 11+ unlocks the same File paths
        // (Download exports, /storage/emulated/0/energydata, USB volumes) with All files access,
        // self-granted by the helper daemon and requestable from Settings.
        targetSdk = 34
        // versionName 从 DiKa 独立品牌起重新计数（上游 BYDMate 沿用的 3.x–5.x 到此为止），
        // versionCode 随 git 提交数自动递增，保证已装旧版的车机能覆盖升级。
        versionCode = autoVersionCode
        versionName = "1.4.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk { abiFilters += listOf("arm64-v8a") }  // DiLink is arm64-only; single ABI keeps sherpa-onnx native libs small
    }

    signingConfigs {
        if (keystorePropsFile.exists()) {
            create("release") {
                storeFile = file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    applicationVariants.all {
        val variant = this
        variant.outputs.all {
            val output = this as com.android.build.gradle.internal.api.BaseVariantOutputImpl
            output.outputFileName = "DiKa-v${variant.versionName}.apk"
        }
    }

    lint {
        // This fork maintains two interface translations: values-zh (Chinese, the fork's default
        // language) and values-en. The other locale folders -- values-be/es/pl/pt and the Russian
        // texts inherited in the default values/ -- are frozen upstream legacy, so a new string is
        // legitimately absent from them; the check would fail every feature commit. New keys still
        // go into the default values/ folder (in English) so nothing depends on a qualified-only
        // resource: that rule is kept by MissingDefaultResource, which stays enabled.
        disable += "MissingTranslation"
        // Pre-existing issues frozen at CI introduction; new issues still fail.
        baseline = file("lint-baseline.xml")
    }

    sourceSets {
        // MigrationTestHelper (Robolectric) resolves schemas via merged variant
        // assets — not the "test" sourceSet. Both debug and release need them
        // so testDebugUnitTest AND testReleaseUnitTest can find Migration*Test
        // schemas. ~50KB extra in release APK is acceptable (sideload only).
        getByName("debug") {
            assets.srcDirs("$projectDir/schemas")
        }
        getByName("release") {
            assets.srcDirs("$projectDir/schemas")
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            // android.util.Log is unavailable in pure JVM unit tests without Robolectric.
            // returnDefaultValues = true makes all unmocked Android API methods return 0/null/false
            // instead of throwing RuntimeException — this keeps AutoserviceChargingDetector
            // testable without requiring Robolectric for every test class.
            isReturnDefaultValues = true
            all { test ->
                // The default 512m test-worker heap OOMs near the end of the 3.5k-test
                // Robolectric suite on RAM-constrained CI runners (TtsModelManagerTest OOM,
                // CI runs 2026-08-19/24); dev machines pass on GC luck. One worker → 2g is safe.
                test.maxHeapSize = "2g"
                // CI only: a failed test is rerun, but the run stays red even when the rerun
                // passes. The rerun is there to tell in the log a test that fails at random
                // (failed, then passed) from a real break (failed all 3 attempts); it no
                // longer hides the random one behind a green run.
                test.extensions.configure(org.gradle.testretry.TestRetryTaskExtension::class.java) {
                    if (System.getenv("CI") == "true") {
                        maxRetries.set(2)
                        maxFailures.set(10)
                        failOnPassedAfterRetry.set(true)
                    }
                }
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    androidResources {
        // sherpa-onnx loads the KWS model/tokens through AssetManager + AAsset_getBuffer, which
        // only works for uncompressed APK entries. Compressed assets make the native spotter
        // fail and abort the process right after "listening beside it" (the field crash loop).
        noCompress += listOf("onnx", "txt")
    }

    packaging {
        resources {
            // The BouncyCastle jars (and their transitive jspecify) each ship their own copy
            // of these entries; the packager refuses to merge duplicates and none of them are
            // of any use inside the APK. Everything under META-INF/versions is JPMS/OSGi
            // metadata that Android ignores outright.
            excludes += setOf(
                "META-INF/LICENSE.md",
                "META-INF/NOTICE.md",
                "META-INF/versions/**",
            )
        }
    }
}

androidComponents {
    onVariants { variant ->
        val variantSlug = variant.name.replaceFirstChar { it.uppercase() }
        val taskProvider = tasks.register<GenerateInAppDocsTask>("generate${variantSlug}InAppDocs") {
            changelogRu.set(rootProject.layout.projectDirectory.file("CHANGELOG.md"))
            changelogEn.set(rootProject.layout.projectDirectory.file("CHANGELOG.en.md"))
            changelogZh.set(rootProject.layout.projectDirectory.file("CHANGELOG.zh.md"))
            // README.md is the Chinese landing document of this fork, so it feeds the Chinese guide;
            // the Russian guide keeps its own file.
            guideRu.set(rootProject.layout.projectDirectory.file("README.ru.md"))
            guideEn.set(rootProject.layout.projectDirectory.file("README.en.md"))
            guideZh.set(rootProject.layout.projectDirectory.file("README.md"))
            failOnPrivateTerms.set(variant.buildType == "release")
            outputDir.set(layout.buildDirectory.dir("generated/assets/docs/${variant.name}"))
        }
        variant.sources.assets?.addGeneratedSourceDirectory(
            taskProvider,
            GenerateInAppDocsTask::outputDir,
        )
        // Wake-word (KWS) spotter files, fetched at build time into assets/kws/ so the APK can wake
        // offline (see DownloadKwsTask). Cached by output up-to-date; pre-place the files to skip it.
        val kwsProvider = tasks.register<DownloadKwsTask>("download${variantSlug}KwsAssets") {
            archiveUrl.set(
                "https://github.com/k2-fsa/sherpa-onnx/releases/download/kws-models/" +
                    "sherpa-onnx-kws-zipformer-zh-en-3M-2025-12-20.tar.bz2",
            )
            cacheDirProp.set(rootProject.layout.projectDirectory.dir(".kws-cache"))
            assetsOut.set(layout.buildDirectory.dir("generated/assets/kws/${variant.name}"))
        }
        variant.sources.assets?.addGeneratedSourceDirectory(
            kwsProvider,
            DownloadKwsTask::assetsOut,
        )
    }
}

// AC-12: a publishable release APK must be signed. Debug and CI builds are
// unaffected; explicit escape hatch for exotic cases.
gradle.taskGraph.whenReady {
    val wantsRelease = allTasks.any { it.name == "assembleRelease" || it.name == "bundleRelease" }
    if (wantsRelease && !keystorePropsFile.exists() && !project.hasProperty("allowUnsignedRelease")) {
        throw GradleException(
            "keystore.properties not found - release build would be UNSIGNED. " +
            "Add keystore.properties or pass -PallowUnsignedRelease."
        )
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(project(":car-core"))
    implementation(project(":voice-core"))
    implementation(project(":voice-models"))
    implementation(project(":voice-input"))
    implementation(project(":voice-asr"))
    implementation(project(":voice-nlu"))
    implementation(project(":voice-tts"))
    implementation(project(":agent"))
    implementation(project(":voice-session"))

    // Hidden BYD framework classes the push listeners subclass. compileOnly: the head unit
    // provides the real ones, and nothing from the stubs module may land in the APK.
    compileOnly(project(":bydauto-stubs"))

    // The push listener classes must load in unit tests; on the head unit the framework provides
    // them, so this is a test-runtime substitute, not a packaged dependency.
    testImplementation(project(":bydauto-stubs"))

    // Compose
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    // Room
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // Hilt
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.navigation.compose)

    // OkHttp
    implementation(libs.okhttp)

    // osmdroid (maps)
    implementation(libs.osmdroid.android)

    // Coroutines
    implementation(libs.kotlinx.coroutines.android)

    // WorkManager
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)

    // Lifecycle
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.service)

    // JSON parsing
    implementation(libs.org.json)

    // Sun/moon position calculation for time_of_day trigger
    implementation(libs.commons.suncalc)

    // AppCompat (required for AppCompatDelegate.setApplicationLocales per-app language support)
    implementation(libs.androidx.appcompat)

    // Installs the generated baseline profile on Android 10/11 (Android 12+ reads APK profiles natively)
    implementation(libs.androidx.profileinstaller)
    baselineProfile(project(":baselineprofile"))

    // X.509 self-signed certificate for the ADB TLS (STLS) handshake — the platform's
    // stripped com.android.org.bouncycastle has no certificate builder. The provider is
    // passed explicitly to the builders, never registered globally.
    implementation(libs.bouncycastle.bcpkix.jdk18on)

    // Hidden-API bypass: allows in-process ServiceManager.getService() on Android 9+
    // to reach the helper binder without UnsatisfiedLinkError / NoSuchMethodError.
    implementation(libs.hiddenapibypass)

    // Testing
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)
    testImplementation(libs.kotlin.reflect)
    // Architecture rules (app/src/test/.../architecture). Pure-JVM source scan, no Android runner.
    testImplementation(libs.konsist)
    testImplementation(libs.mockk)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.androidx.room.testing)
    testImplementation(libs.androidx.arch.core.testing)
    testImplementation(libs.turbine)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotest.property.jvm)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.room.testing)

    // ADB-on-device for autoservice access (path H, read-only)
    // com.cgutman:adblib does not exist on MavenCentral (only com.tananaev:adblib does).
    // Task 4 will use a hand-rolled ADB client fallback.
    // implementation("com.cgutman:adblib:1.0.0")

    // Offline TTS: sherpa-onnx piper VITS. No Maven artifact exists — prebuilt AAR from
    // GitHub releases, onnxruntime statically linked (single libsherpa-onnx-jni.so, arm64).
    // STRICTLY >= 1.13.3: 1.13.2 crashed on int8 re-generation (k2-fsa/sherpa-onnx#3675).
    implementation(libs.sherpa.onnx)
    // tar.bz2 unpack for downloaded piper voice archives
    implementation(libs.commons.compress)

    // Pure-Java QR code encoder for phone key-entry and setup links
    implementation(libs.qrcodegen)
}

// Coverage gate: the line coverage floor sits just below the current measured value so a
// regression fails CI while ordinary refactors keep their headroom.
// Reports: ./gradlew :app:koverHtmlReportDebug  Gate: ./gradlew :app:koverVerifyDebug
kover {
    reports {
        filters {
            excludes {
                classes(
                    // Hilt / Dagger generated
                    "*_Factory", "*_Factory\$*",
                    "*_HiltModules*",
                    "Hilt_*",
                    "*_MembersInjector",
                    "dagger.hilt.*",
                    "*_GeneratedInjector",
                    "*ComposableSingletons*",
                    // Room generated
                    "*_Impl",
                    "*BuildConfig*",
                )
                // Compose screens are not the coverage target
                packages("com.dika.app.ui")
            }
        }
        verify {
            rule {
                minBound(73)
            }
        }
    }
}

// Static analysis, report-only for existing code: everything currently flagged
// is frozen in config/detekt/baseline.xml, only NEW findings fail the build.
detekt {
    buildUponDefaultConfig = true
    config.setFrom("$rootDir/config/detekt/detekt.yml")
    baseline = file("$rootDir/config/detekt/baseline.xml")
    autoCorrect = false
}
