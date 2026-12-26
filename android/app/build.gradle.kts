import com.github.triplet.gradle.androidpublisher.ResolutionStrategy
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.github.triplet.play")
}

// Release signing and Play upload settings live OUTSIDE the repo. Never commit keys or passwords.
// Default file: ~/Embodent-Android-Keys/release.properties.
// Override: ./gradlew -Pembodent.releaseProperties=/path/to/release.properties ...
// (a relative override path is read from the android/ folder).
// Keys: storeFile, storePassword, keyAlias, keyPassword, playServiceAccountJson.
// File paths in it may be absolute or relative to the release.properties folder.
// Without the file, debug builds and tests work as before; only a signed release bundle needs it.
val releasePropertiesFile: File =
    providers.gradleProperty("embodent.releaseProperties").orNull?.let { rootProject.file(it) }
        ?: File(System.getProperty("user.home"), "Embodent-Android-Keys/release.properties")
val releaseProperties = Properties().apply {
    if (releasePropertiesFile.isFile) releasePropertiesFile.inputStream().use { load(it) }
}

fun releaseProperty(key: String): String? =
    releaseProperties.getProperty(key)?.trim()?.takeIf { it.isNotEmpty() }

fun releaseFile(path: String): File =
    File(path).let { if (it.isAbsolute) it else File(releasePropertiesFile.absoluteFile.parentFile, path) }

val missingSigningKeys =
    listOf("storeFile", "storePassword", "keyAlias", "keyPassword").filter { releaseProperty(it) == null }
val hasReleaseSigning = releasePropertiesFile.isFile && missingSigningKeys.isEmpty()
val releaseSigningProblem =
    if (!releasePropertiesFile.isFile) {
        "Release signing file not found: $releasePropertiesFile"
    } else {
        "Release signing file $releasePropertiesFile is missing: ${missingSigningKeys.joinToString()}"
    }

android {
    namespace = "io.openorcha.mobile"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.openorcha.mobile"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = releaseFile(releaseProperty("storeFile")!!)
                storePassword = releaseProperty("storePassword")
                keyAlias = releaseProperty("keyAlias")
                keyPassword = releaseProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // Code shrinking (R8) stays off for now: it can break the network and JSON code.
            isMinifyEnabled = false
            if (hasReleaseSigning) signingConfig = signingConfigs.getByName("release")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    // GH #378: Compose UI tests run on the JVM under Robolectric (test-only; nothing ships in the app).
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

// An unsigned bundle is useless for Play: stop with a clear message instead of writing one.
tasks.configureEach {
    if (name == "signReleaseBundle" && !hasReleaseSigning) {
        val problem = releaseSigningProblem
        doFirst {
            throw GradleException("$problem. See the Release section in android/README.md.")
        }
    }
}

// Gradle Play Publisher: `./gradlew publishReleaseBundle` (or scripts/play-upload.sh) uploads the
// signed bundle to the internal testing track. The service-account JSON path comes from
// release.properties (playServiceAccountJson), never from the repo.
// Only an upload talks to Play. Plain builds (bundleRelease, tests) stay offline and need no
// service-account key.
val playUploadRequested = gradle.startParameter.taskNames.any {
    it.substringAfterLast(':').startsWith("publish", ignoreCase = true)
}
play {
    track.set("internal")
    defaultToAppBundles.set(true)
    // Each upload gets the next free version code above the highest one on Play.
    // AUTO asks Play during the build, so it is set only for an upload.
    if (playUploadRequested) resolutionStrategy.set(ResolutionStrategy.AUTO)
    val credentials = releaseProperty("playServiceAccountJson")?.let { releaseFile(it) }
    if (credentials?.isFile == true) {
        serviceAccountCredentials.set(credentials)
    } else if (playUploadRequested && System.getenv("ANDROID_PUBLISHER_CREDENTIALS") == null) {
        throw GradleException(
            if (credentials == null) {
                "No Play credentials: playServiceAccountJson is not set in $releasePropertiesFile"
            } else {
                "No Play credentials: service-account JSON not found at $credentials"
            } + ". See the Release section in android/README.md.",
        )
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.9.3")
    // Device-token auth (cloud unification): Custom Tabs for the GitHub sign-in round-trip.
    implementation("androidx.browser:browser:1.8.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    // Needs-you alerts: the background check.
    implementation("androidx.work:work-runtime:2.10.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("io.ktor:ktor-client-core:3.0.3")
    implementation("io.ktor:ktor-client-okhttp:3.0.3")
    implementation("io.ktor:ktor-client-content-negotiation:3.0.3")
    implementation("io.ktor:ktor-serialization-kotlinx-json:3.0.3")

    // flow 03 QR pairing: CameraX preview + ML Kit barcode scanning
    implementation("androidx.camera:camera-core:1.4.1")
    implementation("androidx.camera:camera-camera2:1.4.1")
    implementation("androidx.camera:camera-lifecycle:1.4.1")
    implementation("androidx.camera:camera-view:1.4.1")
    implementation("com.google.mlkit:barcode-scanning:17.3.0")

    // Summaries made on this phone with Gemini Nano. 1.0.0 is the general release; its structured output is
    // experimental, so the app reads plain text (domain/PhoneBrief.kt).
    implementation("com.google.mlkit:genai-prompt:1.0.0")

    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlin:kotlin-test:2.0.21")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("org.robolectric:robolectric:4.14.1")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

