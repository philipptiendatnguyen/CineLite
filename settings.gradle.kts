pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.PREFER_SETTINGS)
    repositories {
        google()
        mavenCentral()
        // JOGL natives required by KCEF (embedded Chromium on desktop).
        maven("https://jogamp.org/deployment/maven")
    }
}
rootProject.name = "CineLite"
include(":shared", ":app", ":desktopApp")
