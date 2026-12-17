package de.cinelite.ui

import androidx.compose.ui.window.ComposeUIViewController
import de.cinelite.core.CineCore
import de.cinelite.core.KeychainStore
import de.cinelite.core.iosDataDir
import platform.Foundation.NSBundle
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIDevice
import platform.UIKit.UIInterfaceOrientationMaskLandscape
import platform.UIKit.UIInterfaceOrientationMaskPortrait
import platform.UIKit.UIUserInterfaceIdiomPhone
import platform.UIKit.UIWindowScene
import platform.UIKit.UIWindowSceneGeometryPreferencesIOS
import platform.UIKit.UIViewController

private val core: CineCore by lazy { CineCore(iosDataDir(), KeychainStore()) }

private class IosHost : PlatformHost {
    override val kind = HostKind.IOS
    override val versionName: String =
        (NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleShortVersionString") as? String) ?: "1.0.0"
    var controller: UIViewController? = null

    override fun setFullscreen(on: Boolean) = Unit
    override fun isFullscreen(): Boolean = false

    /** iPhone: rotate to landscape for playback and back to portrait afterwards (iPad keeps free rotation). */
    override fun setPlayerMode(on: Boolean) {
        if (UIDevice.currentDevice.userInterfaceIdiom != UIUserInterfaceIdiomPhone) return
        val scene = UIApplication.sharedApplication.connectedScenes.firstOrNull { it is UIWindowScene } as? UIWindowScene ?: return
        controller?.setNeedsUpdateOfSupportedInterfaceOrientations()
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
    center.addObserverForName(UIApplicationWillEnterForegroundNotification, null, NSOperationQueue.mainQueue) { _ ->
        core.sync.onAppResume()
    }
    center.addObserverForName(UIApplicationDidEnterBackgroundNotification, null, NSOperationQueue.mainQueue) { _ ->
        core.library.flush()
    }
    return ComposeUIViewController { CineLiteApp(core, host) }.also { host.controller = it }
}
