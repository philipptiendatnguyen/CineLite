import java.util.zip.ZipFile
import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose)
}

val appVersion = providers.gradleProperty("cinelite.version").getOrElse("1.0.0")

// Java 21 everywhere: SWT (Windows WebView2 player) ships class files 65.0.
val desktopJdk = 21
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_21) } }
java { toolchain { languageVersion.set(JavaLanguageVersion.of(desktopJdk)) } }

dependencies {
    implementation(project(":shared"))
    implementation(compose.desktop.currentOs)
}

compose.desktop {
    application {
        mainClass = "de.cinelite.desktop.MainKt"
        // jpackage/jlink take the bundled runtime from here, not from whichever JDK happens to run Gradle.
        javaHome = javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(desktopJdk)) }
            .get().metadata.installationPath.asFile.absolutePath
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
                infoPlist {
                    extraKeysRawXml = "<key>CFBundleURLTypes</key><array><dict><key>CFBundleURLName</key><string>de.cinelite.desktop</string><key>CFBundleURLSchemes</key><array><string>cinelite</string></array></dict></array>"
                }
                iconFile.set(project.file("icons/cinelite.icns"))
            }
            linux { iconFile.set(project.file("icons/cinelite.png")) }
        }
        buildTypes.release.proguard { isEnabled.set(false) }
    }
}

/**
 * Fails when a packaged JAR contains classes newer than the bundled Java runtime (UnsupportedClassVersionError).
 * -Pcinelite.scanDir=<dir> checks another unpacked app, e.g. the contents of the finished MSI.
 */
val verifyBundledRuntime by tasks.registering {
    val scanDir = providers.gradleProperty("cinelite.scanDir").orNull
    if (scanDir == null) dependsOn("createDistributable")
    val root = scanDir?.let { file(it) } ?: layout.buildDirectory.dir("compose/binaries/main/app").get().asFile
    doLast {
        val release = root.walk().firstOrNull { it.name == "release" && it.isFile && it.path.contains("runtime") }
            ?: throw GradleException("No bundled runtime below $root")
        val java = Regex("JAVA_VERSION=\"(\\d+)").find(release.readText())!!.groupValues[1].toInt()
        val jars = root.walk().filter { it.extension == "jar" }.toList()
        if (jars.isEmpty()) throw GradleException("No JARs below $root")
        var classes = 0
        var highest = 0
        val tooNew = sortedMapOf<String, Int>()
        for (jar in jars) ZipFile(jar).use { zip ->
            for (entry in zip.entries()) {
                if (!entry.name.endsWith(".class")) continue
                // Multi-release classes for a newer Java are never loaded by an older runtime.
                val release = Regex("^META-INF/versions/(\\d+)/").find(entry.name)?.groupValues?.get(1)?.toInt()
                if (release != null && release > java) continue
                val major = zip.getInputStream(entry).use { s -> s.readNBytes(8).let { (it[6].toInt() and 0xff shl 8) or (it[7].toInt() and 0xff) } }
                classes++
                highest = maxOf(highest, major)
                if (major > java + 44) tooNew[jar.name] = maxOf(tooNew[jar.name] ?: 0, major)
            }
        }
        if (tooNew.isNotEmpty()) throw GradleException("Bundled Java $java (class file ${java + 44}) cannot load: $tooNew")
        logger.lifecycle("Bundled Java $java: ${jars.size} JARs, $classes classes, highest class file $highest (limit ${java + 44})")
    }
}
tasks.matching { it.name == "packageMsi" || it.name == "packageDmg" }.configureEach { dependsOn(verifyBundledRuntime) }
