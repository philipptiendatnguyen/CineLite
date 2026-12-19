import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose)
    alias(libs.plugins.android.library)
}

kotlin {
    androidTarget { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }
    jvm("desktop") { compilerOptions { jvmTarget.set(JvmTarget.JVM_21) } } // SWT (WebView2) needs Java 21
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.compilerOptions { optIn.addAll("kotlinx.cinterop.ExperimentalForeignApi", "kotlinx.cinterop.BetaInteropApi") }
        target.binaries.framework {
            baseName = "Shared"
            isStatic = true
        }
    }

    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
        optIn.addAll(
            "kotlinx.coroutines.FlowPreview",
            "kotlinx.coroutines.ExperimentalCoroutinesApi",
            "androidx.compose.material3.ExperimentalMaterial3Api",
        )
    }

    sourceSets {
        // JVM code used by both Android and desktop.
        getByName("androidMain").kotlin.srcDir("src/jvmCommon/kotlin")
        getByName("desktopMain").kotlin.srcDir("src/jvmCommon/kotlin")
        // Image sampling on top of Skia, used by desktop and iOS.
        getByName("desktopMain").kotlin.srcDir("src/skiaCommon/kotlin")
        iosMain.configure { kotlin.srcDir("src/skiaCommon/kotlin") }
        // src/serif/font holds the one bundled font (SIL Open Font License, see shared/licenses).
        getByName("desktopMain").resources.srcDir("src/serif")
        getByName("desktopTest").dependencies {
            implementation("com.google.zxing:core:3.5.4")
            implementation(compose.desktop.currentOs) // draws the page in the focus test
        }
        commonMain.dependencies {
            api(compose.runtime)
            api(compose.foundation)
            api(compose.ui)
            api(compose.material3)
            implementation(libs.icons.core)
            api(libs.coroutines.core)
            api(libs.serialization.json)
            api(libs.ktor.core)
            implementation(libs.kotlinx.io)
            api(libs.okio)
            api(libs.coil.compose)
            api(libs.coil.ktor)
        }
        androidMain.dependencies {
            api(libs.ktor.okhttp)
            api(libs.coroutines.android)
            implementation(libs.security.crypto)
            implementation("androidx.webkit:webkit:1.14.0")
            // Native path for direct HLS/MP4 streams (progressive + HLS only, keeps the APK small).
            api("androidx.media3:media3-exoplayer:1.8.0")
            api("androidx.media3:media3-exoplayer-hls:1.8.0")
            implementation(libs.activity.compose)
            implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
        }
        val desktopMain by getting {
            dependencies {
                implementation(compose.desktop.common)
                api(libs.ktor.okhttp)
                api(libs.coroutines.swing)
                api(libs.kcef)
                // Windows player: Edge WebView2 via SWT (bundles WebView2Loader.dll); the parent POM's per-OS artifact is not resolvable.
                implementation("org.eclipse.platform:org.eclipse.swt.win32.win32.x86_64:3.136.0") { exclude(group = "org.eclipse.platform", module = "org.eclipse.swt") }
                implementation(libs.jna.platform)
            }
        }
        iosMain.dependencies {
            api(libs.ktor.darwin)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.coroutines.test)
            implementation(libs.ktor.mock)
        }
    }
}

android {
    namespace = "de.cinelite.shared"
    compileSdk = 36
    defaultConfig { minSdk = 24 }
    sourceSets.getByName("main").res.srcDir("src/serif")
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
