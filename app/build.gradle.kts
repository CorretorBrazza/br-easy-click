import java.io.FileInputStream
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
}

/**
 * Assinatura do release: o arquivo keystore.properties não entra no Git.
 * No CI ele é criado a partir dos secrets (KEYSTORE_*) antes do build.
 */
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) {
        FileInputStream(keystorePropertiesFile).use { load(it) }
    }
}

fun envOrProperty(name: String, default: String): String =
    (System.getenv(name) ?: project.findProperty(name)?.toString())
        ?.takeIf { it.isNotBlank() }
        ?: default

val admobAppId = envOrProperty(
    "ADMOB_APP_ID",
    "ca-app-pub-3940256099942544~3347511713" // App ID de teste do Google
)
val admobRewardedUnitId = envOrProperty(
    "ADMOB_REWARDED_UNIT_ID",
    "ca-app-pub-3940256099942544/5224354917" // Rewarded de teste do Google
)
val supabaseUrl = envOrProperty("SUPABASE_URL", "")
val supabaseAnonKey = envOrProperty("SUPABASE_ANON_KEY", "")
val authRedirectScheme = envOrProperty("AUTH_REDIRECT_SCHEME", "breasyclick")
val authRedirectHost = envOrProperty("AUTH_REDIRECT_HOST", "auth")

android {
    namespace = "com.breasyclick"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.breasyclick"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"

        manifestPlaceholders["admobAppId"] = admobAppId
        manifestPlaceholders["authRedirectScheme"] = authRedirectScheme
        manifestPlaceholders["authRedirectHost"] = authRedirectHost
        buildConfigField("String", "ADMOB_REWARDED_UNIT_ID", "\"$admobRewardedUnitId\"")
        buildConfigField("String", "SUPABASE_URL", "\"${supabaseUrl}\"")
        buildConfigField("String", "SUPABASE_ANON_KEY", "\"${supabaseAnonKey}\"")
        buildConfigField("String", "AUTH_REDIRECT_SCHEME", "\"${authRedirectScheme}\"")
        buildConfigField("String", "AUTH_REDIRECT_HOST", "\"${authRedirectHost}\"")
    }

    signingConfigs {
        if (keystorePropertiesFile.exists()) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile") ?: "release.keystore")
                storePassword = keystoreProperties.getProperty("storePassword") ?: ""
                keyAlias = keystoreProperties.getProperty("keyAlias") ?: ""
                keyPassword = keystoreProperties.getProperty("keyPassword") ?: ""
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (keystorePropertiesFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("com.android.billingclient:billing-ktx:7.1.1")
    implementation("com.google.android.gms:play-services-ads:24.9.0")
    implementation("com.jakewharton.timber:timber:5.0.1")
    implementation("androidx.preference:preference-ktx:1.2.1")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")

    testImplementation("junit:junit:4.13.2")
}
