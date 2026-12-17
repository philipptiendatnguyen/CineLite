import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose)
}

val appVersion = providers.gradleProperty("cinelite.version").getOrElse("1.0.0")

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

dependencies {
    implementation(project(":shared"))
    implementation(compose.desktop.currentOs)
}

compose.desktop {
    application {
        mainClass = "de.cinelite.desktop.MainKt"
        // Embedded Chromium (KCEF/JCEF) needs access to AWT peers on every OS.
        jvmArgs += listOf(
            "-Dcinelite.version=$appVersion",
            "-Xss2m",
            "--add-opens=java.desktop/sun.awt=ALL-UNNAMED",
            "--add-opens=java.desktop/java.awt.peer=ALL-UNNAMED",
            "--add-opens=java.desktop/sun.lwawt=ALL-UNNAMED",
            "--add-opens=java.desktop/sun.lwawt.macosx=ALL-UNNAMED"
        )
        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Dmg)
            packageName = "CineLite"
            packageVersion = appVersion
            description = "CineLite – Filme, Serien und Anime"
            vendor = "CineLite"
            modules("java.instrument", "java.management", "java.naming", "java.net.http", "java.sql", "jdk.unsupported", "jdk.crypto.ec", "jdk.accessibility")
            windows {
                menu = true
                shortcut = true
                dirChooser = true
                perUserInstall = true
                menuGroup = "CineLite"
                upgradeUuid = "6F1C2B7E-3A54-4D0B-9E57-2C8F1D4A9B31"
                iconFile.set(project.file("icons/cinelite.ico"))
            }
            macOS {
                bundleID = "de.cinelite.desktop"
                dockName = "CineLite"
                minimumSystemVersion = "13.0"
                iconFile.set(project.file("icons/cinelite.icns"))
            }
            linux { iconFile.set(project.file("icons/cinelite.png")) }
        }
        buildTypes.release.proguard { isEnabled.set(false) }
    }
}
