plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "rs.lostcity.client377.shell"
    compileSdk = 35

    defaultConfig {
        applicationId = "rs.lostcity.client377"
        minSdk = 26
        targetSdk = 35
        versionCode = 103
        versionName = "0.31.39"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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

    // Live JVM probes exercise main-src code that logs via android.util.Log;
    // return defaults instead of "not mocked" throws (device build unaffected).
    testOptions {
        unitTests {
            isReturnDefaultValues = true
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.apache.commons:commons-compress:1.26.2")
    implementation("androidx.window:window:1.3.0")
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    testImplementation("junit:junit:4.13.2")
}

// Pixel goldens render through process-global renderer statics (Pix3D/World/
// Model). Explicit pins are necessary but not sufficient: a live-boot suite
// in the same JVM leaks state past every pin and flips the golden hashes
// depending on class order (proved v0.28.12). One fresh JVM per test class
// keeps the suite order-independent; the per-class fork costs <1 s.
tasks.withType<Test>().configureEach {
    forkEvery = 1
    // Deterministic live-gate forwarding: the single-use daemon does not
    // always inherit the client environment (flaky probe skips v0.31.18).
    // Pass with -Plc377live=host:port (or the env var when it lands).
    val live = providers.gradleProperty("lc377live").orNull
        ?: providers.environmentVariable("LC377_LIVE").orNull
    if (live != null) environment("LC377_LIVE", live)
}
