plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.torrentbox.personal"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.torrentbox.personal"
        minSdk = 26
        targetSdk = 34
        versionCode = 3
        versionName = "0.3.0"
        vectorDrawables { useSupportLibrary = true }

        // Telemetry endpoint (can be overridden with -PtelemetryUrl=...)
        val telemetryUrl = project.findProperty("telemetryUrl") as String?
            ?: "https://zipshare-hub.vercel.app/api/telemetry"
        buildConfigField("String", "TELEMETRY_URL", "\"$telemetryUrl\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }
    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/INDEX.LIST",
                "META-INF/io.netty.versions.properties"
            )
        }
        // cloudflared is shipped as libcloudflared.so inside jniLibs/ so the
        // PackageManager extracts it to /data/app/.../lib/<abi>/libcloudflared.so
        // at install time — only way to ship an executable binary in an APK.
        // Must disable legacy/compressed packaging so the binary stays executable.
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

dependencies {
    // Core
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.4")
    implementation("androidx.activity:activity-compose:1.9.1")

    // Compose
    implementation(platform("androidx.compose:compose-bom:2024.08.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.navigation:navigation-compose:2.8.0")

    // Ktor embedded server
    implementation("io.ktor:ktor-server-core:2.3.12")
    implementation("io.ktor:ktor-server-netty:2.3.12")
    implementation("io.ktor:ktor-server-cio:2.3.12")
    // Self-signed certificate generator for the optional HTTPS mode.
    implementation("io.ktor:ktor-network-tls-certificates:2.3.12")
    implementation("io.ktor:ktor-server-status-pages:2.3.12")
    implementation("io.ktor:ktor-server-default-headers:2.3.12")
    implementation("io.ktor:ktor-server-cors:2.3.12")
    implementation("io.ktor:ktor-server-partial-content:2.3.12")
    implementation("io.ktor:ktor-server-auto-head-response:2.3.12")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // Telemetry HTTP client
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // QR code
    implementation("com.google.zxing:core:3.5.3")

    // DataStore for prefs
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    // EncryptedSharedPreferences for TOTP secret (AES-256-GCM + Android Keystore)
    implementation("androidx.security:security-crypto:1.1.0-alpha06")

    // SAF DocumentFile for custom folder browsing
    implementation("androidx.documentfile:documentfile:1.0.1")

    // libtorrent4j — the actual torrent engine. Apache 2.0, proven in many
    // Android torrent clients (LibreTorrent, Flud, etc.). We pull the
    // main JAR plus the per-ABI native .so libraries for arm64, arm,
    // x86, x86_64 — covers every Android device.
    implementation("org.libtorrent4j:libtorrent4j:2.1.0-35")
    implementation("org.libtorrent4j:libtorrent4j-android-arm64:2.1.0-35")
    implementation("org.libtorrent4j:libtorrent4j-android-arm:2.1.0-35")
    implementation("org.libtorrent4j:libtorrent4j-android-x86:2.1.0-35")
    implementation("org.libtorrent4j:libtorrent4j-android-x86_64:2.1.0-35")

    // Debug / tooling
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
