package de.cinelite.tv

import android.Manifest
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.provider.Settings
import android.speech.RecognizerIntent
import android.text.format.DateFormat
import android.view.FrameMetrics
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import de.cinelite.ui.HostKind
import de.cinelite.ui.PlatformHost
import java.io.File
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
    private var onHeard: ((String) -> Unit)? = null
    private val speech = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { onHeard?.invoke(it) }
        onHeard = null
    }

    /** Waits while the user allows CineLite to install apps. */
    private var update: File? = null
    private val allow = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (mayInstall()) update?.let(::openInstaller)
        update = null
    }

    /** Before Android 8 there is one switch for all apps, and the installer asks for it itself. */
    private fun mayInstall() = Build.VERSION.SDK_INT < 26 || activity.packageManager.canRequestPackageInstalls()

    override fun updateHint(): String? = if (mayInstall()) null else "Android öffnet dafür zuerst eine Einstellung: Erlaube dort CineLite, Apps zu installieren, und geh zurück."

    override fun installUpdate(file: String): Boolean {
        val apk = File(file)
        if (!mayInstall()) {
            update = apk
            if (runCatching { allow.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + activity.packageName))) }.isSuccess) return false
            // A TV without that page: the installer says what is missing.
            update = null
        }
        return openInstaller(apk)
    }

    private fun openInstaller(apk: File): Boolean = runCatching {
        val uri = FileProvider.getUriForFile(activity, activity.packageName + ".files", apk)
        activity.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }.isSuccess

    private fun fileName(u: Uri): String = activity.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: u.lastPathSegment.orEmpty()

    // TVs have no usable file chooser; they get files from the phone instead.
    private val files = !MainActivity.isTelevision(activity)
    override val pickFiles: (((Map<String, String>) -> Unit) -> Unit)? =
        if (files) { result -> onPicked = result; runCatching { open.launch(arrayOf("*/*")) } } else null
    override val saveFile: ((String, String) -> Unit)? =
        if (files) { name, text -> toSave = text; runCatching { create.launch(name) } } else null

    override val listen: (((String) -> Unit) -> Unit)? by lazy {
        val ask = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        if (ask.resolveActivity(activity.packageManager) == null) null
        else { result -> onHeard = result; runCatching { speech.launch(ask) } }
    }

    override val lowRam: Boolean get() = (activity.application as App).lowRam

    /** Times from the system's own frame statistics: nothing has to run for them, so watching does not change them. */
    override fun watchFrames(onFrame: (Float) -> Unit): () -> Unit {
        val l = Window.OnFrameMetricsAvailableListener { _, m, _ -> onFrame(m.getMetric(FrameMetrics.TOTAL_DURATION) / 1e6f) }
        activity.window.addOnFrameMetricsAvailableListener(l, Handler(Looper.getMainLooper()))
        return { activity.window.removeOnFrameMetricsAvailableListener(l) }
    }

    override fun usedMemoryMb(): Int = (Debug.getPss() shr 10).toInt()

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
