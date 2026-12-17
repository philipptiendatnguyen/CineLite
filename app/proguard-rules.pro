-keepattributes *Annotation*, InnerClasses, Signature, Exceptions, EnclosingMethod

# kotlinx.serialization (shared data layer + sync documents)
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class de.cinelite.**$$serializer { *; }
-keepclassmembers class de.cinelite.** { *** Companion; }
-keepclasseswithmembers class de.cinelite.** { kotlinx.serialization.KSerializer serializer(...); }

# Ktor / OkHttp
-dontwarn io.ktor.**
-dontwarn java.lang.management.**
-dontwarn org.slf4j.**
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Readable exception names in on-screen diagnostics (CATALOG/DETAILS/SEARCH boxes).
-keepnames class * extends java.lang.Throwable

# WebView JS bridge
-keepclassmembers class * { @android.webkit.JavascriptInterface <methods>; }

# Tink (security-crypto)
-dontwarn com.google.crypto.tink.**
-dontwarn javax.annotation.**
-dontwarn com.google.errorprone.annotations.**