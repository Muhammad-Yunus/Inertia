import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

val dotEnvProps = Properties().apply {
    val envFile = rootProject.file(".env")
    if (envFile.exists()) {
        envFile.readLines().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isNotEmpty() && !trimmed.startsWith("#") && trimmed.contains("=")) {
                val idx = trimmed.indexOf('=')
                val k = trimmed.substring(0, idx).trim()
                val v = trimmed.substring(idx + 1).trim().removeSurrounding("\"").removeSurrounding("'")
                if (k.isNotEmpty()) setProperty(k, v)
            }
        }
    }
}

fun resolveConfig(key: String, defaultValue: String = ""): String {
    return System.getenv(key)?.takeIf { it.isNotBlank() }
        ?: dotEnvProps.getProperty(key)?.takeIf { it.isNotBlank() }
        ?: localProps.getProperty(key)?.takeIf { it.isNotBlank() }
        ?: project.findProperty(key)?.toString()?.takeIf { it.isNotBlank() }
        ?: defaultValue
}

val gmapsApiKey = resolveConfig("GMAPS_API_KEY")
val ipsBackendUrl = resolveConfig("IPS_BACKEND_URL", "http://10.0.2.2:18080")
val ipsWsUrl = resolveConfig("IPS_WS_URL", "ws://10.0.2.2:18080/ws/telemetry")

android {
    namespace = "com.inertia.ips"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.inertia.ips"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"

        manifestPlaceholders["MAPS_API_KEY"] = gmapsApiKey

        buildConfigField("String", "MAPS_API_KEY", "\"${gmapsApiKey.replace("\"", "\\\"")}\"")
        buildConfigField("String", "API_BASE_URL", "\"${ipsBackendUrl.replace("\"", "\\\"")}\"")
        buildConfigField("String", "WS_TELEMETRY_URL", "\"${ipsWsUrl.replace("\"", "\\\"")}\"")
    }

    signingConfigs {
        val keystorePath = resolveConfig("KEYSTORE_PATH")
        val storePass = resolveConfig("STORE_PASSWORD")
        val keyPass = resolveConfig("KEY_PASSWORD")
        val keyAliasVal = resolveConfig("KEY_ALIAS", "upload")
        if (keystorePath.isNotBlank() && file(keystorePath).exists() && storePass.isNotBlank() && keyPass.isNotBlank()) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = storePass
                keyAlias = keyAliasVal
                keyPassword = keyPass
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            signingConfigs.findByName("release")?.let { signingConfig = it }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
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
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.03")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // CameraX, ARCore 3D & ML Kit QR Fiducial Scanner
    val cameraxVersion = "1.3.4"
    implementation("androidx.camera:camera-core:$cameraxVersion")
    implementation("androidx.camera:camera-camera2:$cameraxVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraxVersion")
    implementation("androidx.camera:camera-view:$cameraxVersion")
    implementation("com.google.ar:core:1.46.0")
    implementation("com.google.mlkit:barcode-scanning:17.3.0")

    // Google Maps SDK for Android & Fused Location
    implementation("com.google.android.gms:play-services-maps:19.0.0")
    implementation("com.google.android.gms:play-services-location:21.3.0")
    implementation("com.google.maps.android:maps-compose:6.1.2")

    // Networking, WebSocket 500ms Telemetry & Secure Token Storage
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // JVM Unit Tests
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
