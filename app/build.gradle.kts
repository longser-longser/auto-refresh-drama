import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun escapeBuildConfig(value: String): String =
    value.replace("\\", "\\\\").replace("\"", "\\\"")

val telemetryServerUrl = (localProps.getProperty("telemetry.server.url")
    ?: System.getenv("TELEMETRY_SERVER_URL")
    ?: "").trim()
val telemetryApiKey = (localProps.getProperty("telemetry.api.key")
    ?: System.getenv("TELEMETRY_API_KEY")
    ?: "").trim()
val updateManifestUrl = (localProps.getProperty("update.manifest.url")
    ?: System.getenv("UPDATE_MANIFEST_URL")
    ?: "").trim()
val updateGiteeRepo = (localProps.getProperty("update.gitee.repo")
    ?: System.getenv("UPDATE_GITEE_REPO")
    ?: "").trim()
val updateGithubRepo = (localProps.getProperty("update.github.repo")
    ?: System.getenv("UPDATE_GITHUB_REPO")
    ?: "").trim()

android {
    namespace = "com.autorefresh.drama"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.autorefresh.drama"
        minSdk = 28
        targetSdk = 34
        versionCode = 2
        versionName = "1.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "TELEMETRY_SERVER_URL", "\"${escapeBuildConfig(telemetryServerUrl)}\"")
        buildConfigField("String", "TELEMETRY_API_KEY", "\"${escapeBuildConfig(telemetryApiKey)}\"")
        buildConfigField("String", "UPDATE_MANIFEST_URL", "\"${escapeBuildConfig(updateManifestUrl)}\"")
        buildConfigField("String", "UPDATE_GITEE_REPO", "\"${escapeBuildConfig(updateGiteeRepo)}\"")
        buildConfigField("String", "UPDATE_GITHUB_REPO", "\"${escapeBuildConfig(updateGithubRepo)}\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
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
        aidl = true
        viewBinding = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*"
            )
        }
    }
}

dependencies {
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    // Bundled offline Chinese OCR (no Google Play Services required)
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.8.1")

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.lifecycle:lifecycle-service:2.8.4")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
    testImplementation("org.json:json:20240303")
}
