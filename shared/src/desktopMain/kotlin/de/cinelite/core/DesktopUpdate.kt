package de.cinelite.core

import java.io.File

/** The launcher of the installed app; null when started without one (Gradle). */
private val launcher: File? = System.getProperty("jpackage.app-path")?.let(::File)

/** Null where there is nothing to replace: started from Gradle, or on Linux. Not in %LOCALAPPDATA%\CineLite, the MSI empties that folder. */
fun desktopUpdateTarget(dataDir: String, version: String): UpdateTarget? {
    if (launcher == null) return null
    val file = when (desktopOs) {
        DesktopOs.WINDOWS -> "CineLite-windows-x64.msi"
        DesktopOs.MAC -> if (System.getProperty("os.arch") == "aarch64") "CineLite-macos-arm64.dmg" else "CineLite-macos-x64.dmg"
        DesktopOs.LINUX -> return null
    }
    return UpdateTarget(version, file, File(dataDir, "update").path)
}

// Both helpers first read their input to its end: that comes when CineLite is gone and its files are free. Then they
// install and start it again, the old version if something went wrong.

private const val WINDOWS_HELPER = """@echo off
findstr "^" >nul
msiexec /i "%CINELITE_MSI%" /passive /norestart INSTALLDIR="%CINELITE_DIR%"
start "" "%CINELITE_EXE%"
"""

/** $1 = DMG, $2 = CineLite.app. The new app is complete before the old one moves aside. */
internal const val MAC_HELPER = """cat >/dev/null
at=$(mktemp -d) ok=
if [ -w "$(dirname "$2")" ] && hdiutil attach "$1" -nobrowse -readonly -noautoopen -quiet -mountpoint "${'$'}at"; then
  rm -rf "$2.new" "$2.old"
  if ditto "${'$'}at/CineLite.app" "$2.new" && mv "$2" "$2.old"; then
    if mv "$2.new" "$2"; then ok=1; rm -rf "$2.old"; else mv "$2.old" "$2"; fi
  fi
  rm -rf "$2.new"
  hdiutil detach "${'$'}at" -quiet || hdiutil detach "${'$'}at" -force -quiet
fi
rmdir "${'$'}at"
if [ "${'$'}ok" ]; then open "$2"; else open "$1"; fi
"""

/** Keeps the pipe to the helper open for as long as this process lives. */
private var helper: Process? = null

/** Starts the helper that takes over as soon as CineLite has closed; fails if it cannot. */
internal fun startUpdateHelper(installer: String) {
    val exe = launcher ?: error("not installed")
    val p = if (desktopOs == DesktopOs.WINDOWS) {
        val dir = File(installer).parentFile
        File(dir, "update.cmd").writeText(WINDOWS_HELPER.replace("\n", "\r\n"))
        // Paths go through the environment: a script file has no reliable way to spell an umlaut.
        ProcessBuilder("cmd", "/c", ".\\update.cmd").directory(dir).apply {
            environment() += mapOf("CINELITE_MSI" to installer, "CINELITE_DIR" to exe.parent, "CINELITE_EXE" to exe.path)
        }
    } else ProcessBuilder("/bin/sh", "-c", MAC_HELPER, "sh", installer, exe.parentFile.parentFile.parentFile.path)
    helper = p.redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
}
