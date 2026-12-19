package de.cinelite.tv

import android.Manifest
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.text.format.DateFormat
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import de.cinelite.ui.HostKind
import de.cinelite.ui.PlatformHost
import java.util.Date

/** Window, files and system services for the Android app. Create it in `onCreate`, before the content is set. */
class AndroidHost(private val activity: ComponentActivity) : PlatformHost {
    override val kind = HostKind.ANDROID
    override val versionName: String = BuildConfig.VERSION_NAME
    private var fullscreen = false
    private var onPicked: ((Map<String, String>) -> Unit)? = null
    private var toSave = ""

    private val open = activity.registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        onPicked?.invoke(uris.mapNotNull { u -> runCatching { fileName(u) to activity.contentResolver.openInputStream(u)!!.use { it.readBytes().decodeToString() } }.getOrNull() }.toMap())
        onPicked = null
    }
    private val create = activity.registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) runCatching { activity.contentResolver.openOutputStream(uri)?.use { it.write(toSave.encodeToByteArray()) } }
        toSave = ""
    }
    private val notify = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private fun fileName(u: Uri): String = activity.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: u.lastPathSegment.orEmpty()

    // TVs have no usable file chooser; they get files from the phone instead.
    private val files = !MainActivity.isTelevision(activity)
    override val pickFiles: (((Map<String, String>) -> Unit) -> Unit)? =
        if (files) { result -> onPicked = result; runCatching { open.launch(arrayOf("*/*")) } } else null
    override val saveFile: ((String, String) -> Unit)? =
        if (files) { name, text -> toSave = text; runCatching { create.launch(name) } } else null

    override fun askNotifications() { if (Build.VERSION.SDK_INT >= 33) notify.launch(Manifest.permission.POST_NOTIFICATIONS) }

    override fun setFullscreen(on: Boolean) {
        fullscreen = on
        val c = WindowInsetsControllerCompat(activity.window, activity.window.decorView)
        if (on) {
            c.hide(WindowInsetsCompat.Type.systemBars())
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else c.show(WindowInsetsCompat.Type.systemBars())
    }

    override fun isFullscreen(): Boolean = fullscreen

    override fun setPlayerMode(on: Boolean) {
        activity.requestedOrientation = if (on) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        if (on) activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(activity.window, false)
        setFullscreen(on)
    }

    override fun openExternal(url: String) { runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }

    override fun canOpen(url: String): Boolean = Intent(Intent.ACTION_VIEW, Uri.parse(url)).resolveActivity(activity.packageManager) != null

    override fun clock(): String = DateFormat.getTimeFormat(activity).format(Date())

    /** What the connected screen reports, not what a film claims. */
    @Suppress("DEPRECATION")
    override val displayFormat: String? by lazy {
        runCatching {
            val d = activity.windowManager.defaultDisplay
            val lines = d.supportedModes.maxOf { minOf(it.physicalWidth, it.physicalHeight) }
            val size = if (lines >= 2160) "4K" else if (lines >= 1080) "1080p" else return@runCatching null
            if (d.hdrCapabilities?.supportedHdrTypes?.isNotEmpty() == true) "$size HDR" else size
        }.getOrNull()
    }

    override val uiModeSwitch: ((String) -> Unit) = { _ -> activity.recreate() }
}
