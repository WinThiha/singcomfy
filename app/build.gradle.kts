import java.security.MessageDigest
import java.util.HexFormat
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release signing: keystore.properties (not in git) points at a keystore kept outside the repo.
val signWithDebug = project.hasProperty("signWithDebug")
val signingProps = Properties().apply {
    if (signWithDebug) return@apply
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val hasReleaseKey = !signingProps.getProperty("storeFile").isNullOrBlank()

android {
    namespace = "com.singcomfy.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.singcomfy.app"
        minSdk = 29
        targetSdk = 36
        versionCode = 13
        versionName = "1.7.2"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "GITHUB_REPO", "\"WinThiha/singcomfy\"")
    }

    flavorDimensions += "distribution"
    productFlavors {
        create("play") { dimension = "distribution" }
        create("github") { dimension = "distribution" }
    }

    signingConfigs {
        if (hasReleaseKey) create("release") {
            storeFile = file(signingProps.getProperty("storeFile"))
            storePassword = signingProps.getProperty("storePassword")
            keyAlias = signingProps.getProperty("keyAlias")
            keyPassword = signingProps.getProperty("keyPassword")
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = when {
                hasReleaseKey -> signingConfigs.getByName("release")
                signWithDebug -> signingConfigs.getByName("debug")
                else -> null
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    applicationVariants.all {
        val isDebugSignedRelease = buildType.name == "release" && signWithDebug
        val flavor = flavorName.takeIf { it.isNotBlank() }?.let { "-$it" } ?: ""
        outputs.all {
            (this as com.android.build.gradle.internal.api.BaseVariantOutputImpl).outputFileName =
                if (isDebugSignedRelease) "SingComfy-${versionName}${flavor}-release-debugsigned.apk"
                else "SingComfy-${versionName}${flavor}-${buildType.name}.apk"
        }
    }
    packaging {
        resources.excludes += setOf("META-INF/*.md", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/DEPENDENCIES")
    }
}

// Local source builds only. The published Tasks Core factory sends usage reports.
// See guides/play/mediapipe.md for source pins, verification and license notices.
val mediaPipeAars = mapOf(
    file("libs/tasks-core-0.10.35-nolog.aar") to
        "d3238f06a889d621e215d5735622f8e84d237e2ab355840e12bf547149a9b043",
    file("libs/tasks-vision-0.10.35.aar") to
        "e2f0e0b63dea220d0424802fbbd4050dfb3b19c616b969c48f12d6c49cf94cde",
)

val verifyMediaPipe by tasks.registering {
    val archives = mediaPipeAars
    inputs.files(archives.keys)
    doLast {
        for ((archive, expected) in archives) {
            check(archive.isFile) { "Missing ${archive.name}. See guides/play/mediapipe.md" }
            val digest = MessageDigest.getInstance("SHA-256")
            archive.forEachBlock { block, size -> digest.update(block, 0, size) }
            check(HexFormat.of().formatHex(digest.digest()) == expected) {
                "Unexpected ${archive.name}. Verify the source build before changing its hash."
            }
        }
    }
}
tasks.named("preBuild") { dependsOn(verifyMediaPipe) }

configurations.configureEach {
    resolutionStrategy.eachDependency {
        if (requested.group == "com.google.mediapipe" || requested.group == "com.google.android.datatransport") {
            throw GradleException("Unexpected reporting dependency $requested. See guides/play/mediapipe.md")
        }
    }
}

dependencies {
    val media3 = "1.10.1"
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    androidTestImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-exoplayer-dash:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    implementation("androidx.media3:media3-session:$media3")
    implementation("androidx.webkit:webkit:1.13.0")
    implementation("androidx.media3:media3-datasource-okhttp:$media3")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    val camerax = "1.4.2"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
    implementation(files(mediaPipeAars.keys))
    // Local AARs have no Maven POM. Keep the Java support libraries explicit.
    implementation("com.google.flogger:flogger:0.6")
    implementation("com.google.flogger:flogger-system-backend:0.6")
    implementation("com.google.guava:guava:33.3.1-android")
    implementation("com.google.protobuf:protobuf-javalite:4.28.3")
    // 16 KB-aligned JNI. Recheck Android telemetry before adopting 1.29+.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.28.0")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.4")
}

val releaseTaskRegex = Regex("^(assemble|bundle|package).*Release(Bundle)?$", RegexOption.IGNORE_CASE)
gradle.taskGraph.whenReady {
    val releaseBuildRequested = allTasks.any { task ->
        task.project == project && releaseTaskRegex.matches(task.name)
    }
    if (releaseBuildRequested && !hasReleaseKey && !signWithDebug) {
        throw GradleException(
            "Release signing is not configured. Add keystore.properties for a publishable build, " +
                "or pass -PsignWithDebug for a debug-signed local test build."
        )
    }
}
