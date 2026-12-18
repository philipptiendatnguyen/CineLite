package de.cinelite.core

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.darwin.Darwin
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFTypeRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSDate
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.Foundation.NSUserDomainMask
import platform.Foundation.timeIntervalSince1970
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.SecRandomCopyBytes
import platform.Security.errSecSuccess
import platform.Security.kSecRandomDefault
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlock
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnData
import platform.Security.kSecValueData

actual fun nowMillis(): Long = (NSDate().timeIntervalSince1970 * 1000.0).toLong()

actual fun secureRandom(size: Int): ByteArray = ByteArray(size).also { b ->
    b.usePinned { check(SecRandomCopyBytes(kSecRandomDefault, size.convert(), it.addressOf(0)) == errSecSuccess) }
}

/** Only needed to host the setup page or to look for the sync server; both start from a TV or computer. */
actual fun localIpv4(): List<String> = emptyList()

actual fun startSetupHost(onSubmit: suspend (SetupForm) -> String?): SetupHost? = null

/** NSURLSession keeps its own shared URL cache; [cacheDir] is not needed here. */
actual fun createHttpClient(cacheDir: String?, config: HttpClientConfig<*>.() -> Unit): HttpClient =
    HttpClient(Darwin) { config() }

/** ~/Library/Application Support/CineLite inside the app sandbox. */
fun iosDataDir(): String {
    val urls = NSFileManager.defaultManager.URLsForDirectory(NSApplicationSupportDirectory, NSUserDomainMask)
    val base = (urls.firstOrNull() as? NSURL)?.path ?: error("No Application Support directory")
    return "$base/CineLite"
}

/** Apple Keychain (generic passwords, available after first unlock, this device only). */
@OptIn(ExperimentalForeignApi::class)
class KeychainStore(private val service: String = "de.cinelite.app") : SecureStore {

    private inline fun <T> withQuery(name: String, block: (CFMutableDictionaryRef?) -> T): T {
        val dict = CFDictionaryCreateMutable(null, 0, null, null)
        val svc = CFStringCreateWithCString(null, service, kCFStringEncodingUTF8)
        val acc = CFStringCreateWithCString(null, name, kCFStringEncodingUTF8)
        CFDictionaryAddValue(dict, kSecClass, kSecClassGenericPassword)
        CFDictionaryAddValue(dict, kSecAttrService, svc)
        CFDictionaryAddValue(dict, kSecAttrAccount, acc)
        try {
            return block(dict)
        } finally {
            CFRelease(svc); CFRelease(acc); CFRelease(dict)
        }
    }

    override fun get(name: String): String? = withQuery(name) { q ->
        CFDictionaryAddValue(q, kSecReturnData, kCFBooleanTrue)
        CFDictionaryAddValue(q, kSecMatchLimit, kSecMatchLimitOne)
        memScoped {
            val out = alloc<CFTypeRefVar>()
            if (SecItemCopyMatching(q, out.ptr) != errSecSuccess) return@memScoped null
            val ref: CFTypeRef = out.value ?: return@memScoped null
            val data: CFDataRef = ref.reinterpret()
            val len = CFDataGetLength(data).toInt()
            val bytes = CFDataGetBytePtr(data)?.reinterpret<ByteVar>()?.readBytes(len)
            CFRelease(ref)
            bytes?.decodeToString()?.takeIf { it.isNotBlank() }
        }
    }

    override fun set(name: String, value: String?) {
        withQuery(name) { q -> SecItemDelete(q) }
        val v = value?.trim()
        if (v.isNullOrEmpty()) return
        val bytes = v.encodeToByteArray()
        withQuery(name) { q ->
            val data = bytes.usePinned { CFDataCreate(null, it.addressOf(0).reinterpret(), bytes.size.convert()) }
            CFDictionaryAddValue(q, kSecValueData, data)
            CFDictionaryAddValue(q, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlock)
            SecItemAdd(q, null)
            CFRelease(data)
        }
    }
}
