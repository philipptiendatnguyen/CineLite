@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package de.cinelite.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.window.ComposeUIViewController
import de.cinelite.core.CineCore
import de.cinelite.core.KeychainStore
import de.cinelite.core.LinkClient
import de.cinelite.core.UpdateTarget
import de.cinelite.core.iosDataDir
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.launch
import platform.Foundation.NSBundle
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSString
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.stringWithContentsOfURL
import platform.Foundation.writeToURL
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIDevice
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIInterfaceOrientationMaskLandscape
import platform.UIKit.UIInterfaceOrientationMaskPortrait
import platform.UIKit.UIUserInterfaceIdiomPhone
import platform.UIKit.UIViewController
import platform.UIKit.UIWindowScene
import platform.UIKit.UIWindowSceneGeometryPreferencesIOS
import platform.UniformTypeIdentifiers.UTTypeItem
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNUserNotificationCenter
import platform.darwin.NSObject

private val version = (NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleShortVersionString") as? String) ?: "1.0.0"
private val core: CineCore by lazy { CineCore(iosDataDir(), KeychainStore(), UpdateTarget(version, "CineLite-ios-unsigned.ipa", null)) }
private val setupLink = mutableStateOf<Pair<String, String>?>(null)

private class PickerDelegate(private val onFiles: (List<NSURL>) -> Unit) : NSObject(), UIDocumentPickerDelegateProtocol {
    override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) = onFiles(didPickDocumentsAtURLs.filterIsInstance<NSURL>())
}

private class IosHost : PlatformHost {
    override val kind = HostKind.IOS
    override val versionName: String = version
    override fun updateHint() = "Installiert wird sie wie beim ersten Mal, zum Beispiel mit AltStore, SideStore oder Sideloadly."

    var controller: UIViewController? = null
    /** The picker only holds its delegate weakly. */
    private var picking: PickerDelegate? = null

    override val pickFiles: (((Map<String, String>) -> Unit) -> Unit) = { result ->
        val d = PickerDelegate { urls ->
            result(urls.mapNotNull { u -> NSString.stringWithContentsOfURL(u, NSUTF8StringEncoding, null)?.let { (u.lastPathComponent ?: "") to it } }.toMap())
        }
        picking = d
        val picker = UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeItem), asCopy = true)
        picker.allowsMultipleSelection = true
        picker.delegate = d
        controller?.presentViewController(picker, true, null)
    }

    override val saveFile: ((String, String) -> Unit) = { name, text ->
        NSURL.fileURLWithPath(NSTemporaryDirectory() + name).let { url ->
            if (NSString.create(string = text).writeToURL(url, true, NSUTF8StringEncoding, null))
                controller?.presentViewController(UIDocumentPickerViewController(forExportingURLs = listOf(url), asCopy = true), true, null)
        }
    }

    override fun askNotifications() = UNUserNotificationCenter.currentNotificationCenter()
        .requestAuthorizationWithOptions(UNAuthorizationOptionAlert or UNAuthorizationOptionSound) { _, _ -> }

    override fun setFullscreen(on: Boolean) = Unit
    override fun isFullscreen(): Boolean = false

    /** iPhone: rotate to landscape for playback and back to portrait afterwards (iPad keeps free rotation). */
    override fun setPlayerMode(on: Boolean) {
        UIApplication.sharedApplication.idleTimerDisabled = on
        if (UIDevice.currentDevice.userInterfaceIdiom != UIUserInterfaceIdiomPhone) return
        val scene = UIApplication.sharedApplication.connectedScenes.firstOrNull { it is UIWindowScene } as? UIWindowScene ?: return
        val mask = if (on) UIInterfaceOrientationMaskLandscape else UIInterfaceOrientationMaskPortrait
        scene.requestGeometryUpdateWithPreferences(UIWindowSceneGeometryPreferencesIOS(mask), errorHandler = null)
    }

    override fun openExternal(url: String) {
        NSURL.URLWithString(url)?.let { UIApplication.sharedApplication.openURL(it, emptyMap<Any?, Any>(), null) }
    }
}

/** Entry point used by the Swift app (`MainViewControllerKt.MainViewController()`). */
fun MainViewController(): UIViewController {
    val host = IosHost()
    val center = NSNotificationCenter.defaultCenter
    center.addObserverForName(UIApplicationWillEnterForegroundNotification, null, NSOperationQueue.mainQueue) { _ -> core.onAppResume() }
    center.addObserverForName(UIApplicationDidEnterBackgroundNotification, null, NSOperationQueue.mainQueue) { _ -> core.onAppPause() }
    core.onAppResume()
    return ComposeUIViewController { CineLiteApp(core, host, setupLink.value) }.also { host.controller = it }
}

/** `cinelite://setup?...` opened from another app or the camera. */
fun openLink(url: String) { LinkClient.parseDeepLink(url)?.let { setupLink.value = it } }

/** Background refresh: looks for new episodes and shows a local notification for each. */
fun refreshEpisodes(done: () -> Unit) {
    core.scope.launch {
        runCatching {
            if (core.settings.value.episodeAlerts) core.episodes.check(force = true).forEach { e ->
                val content = UNMutableNotificationContent()
                content.setTitle(e.media.title)
                content.setBody("Neue Folge verfügbar: S${e.season} E${e.episode}")
                UNUserNotificationCenter.currentNotificationCenter()
                    .addNotificationRequest(UNNotificationRequest.requestWithIdentifier("${e.media.key}-${e.season}-${e.episode}", content, null), null)
            }
        }
        done()
    }
}
