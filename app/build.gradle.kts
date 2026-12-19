import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Optional release keystore: keystore.properties (storeFile, storePassword, keyAlias, keyPassword) next to
// settings.gradle.kts, or the CINELITE_KEYSTORE_* environment variables in CI. Without either, release is
// signed with the debug key so the universal APK sideloads directly (phone, tablet, Android TV / projector).
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) keystorePropsFile.inputStream().use { load(it) }
}
val envKeystore = System.getenv("CINELITE_KEYSTORE_FILE")?.takeIf { file(it).exists() }
val appVersion = providers.gradleProperty("cinelite.version").getOrElse("1.0.0")
val appVersionCode = providers.gradleProperty("cinelite.versionCode").getOrElse("3").toInt()

android {
    namespace = "de.cinelite.tv"
    compileSdk = 36

    defaultConfig {
        applicationId = "de.cinelite.tv"
        minSdk = 24
        targetSdk = 34
        versionCode = appVersionCode
        versionName = appVersion
        // 32-bit + 64-bit ARM: projector userspaces are frequently armeabi-v7a only.
        ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a") }
        androidResources.localeFilters += listOf("de")
    }

    signingConfigs {
        when {
            keystorePropsFile.exists() -> create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
            envKeystore != null -> create("release") {
                storeFile = file(envKeystore)
                storePassword = System.getenv("CINELITE_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("CINELITE_KEY_ALIAS")
                keyPassword = System.getenv("CINELITE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
        debug { isMinifyEnabled = false }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; buildConfig = true }
    packaging { resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/INDEX.LIST", "/META-INF/*.version") }
    // targetSdk 34 is a deliberate device requirement (Android 14 projector, sideloaded, not Play).
    lint {
        checkReleaseBuilds = true
        abortOnError = true
        disable += setOf("ExpiredTargetSdkVersion", "OldTargetApi")
    }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":shared"))

    val composeBom = platform("androidx.compose:compose-bom:${libs.versions.composeBom.get()}")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation(libs.activity.compose)
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.work:work-runtime:2.12.0")          // new episodes, twice a day
    implementation("androidx.tvprovider:tvprovider:1.1.0")       // Android TV home screen rows
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.webkit:webkit:1.14.0")              // player start-up off the main thread
    implementation("androidx.profileinstaller:profileinstaller:1.4.1") // src/main/baseline-prof.txt for sideloaded APKs
}
