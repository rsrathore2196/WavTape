# Add project specific ProGuard rules here.
-keepattributes Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,RuntimeInvisibleAnnotations,AnnotationDefault
# Keep model constructors/properties used by Kotlin reflective JSON adapters.
-keep class com.example.data.model.** { *; }
-keep class com.example.data.local.** { *; }
-keep class com.example.assistant.** { *; }
-keep class com.example.connections.** { *; }
-keep class com.example.data.remote.YouTubeTokenWebView$** { *; }
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# QuickJS uses JNI FindClass.
-keep class com.dokar.quickjs.** { *; }

# InnerTubeX & kotlinx.serialization models used by Ktor JSON serialization.
-keep class com.metrolist.innertubex.** { *; }
-keepattributes *Annotation*, InnerClasses
-keep,includedescriptorclasses class com.example.**$$serializer { *; }
-keepclassmembers class * {
    *** Companion;
}
-keepclasseswithmembers class * {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep @kotlinx.serialization.Serializable class * { *; }
-keepclassmembers class * {
    @kotlinx.serialization.SerialName <fields>;
}

# Reflected Compose adaptive refresh-rate flag in DisplayRefreshRatePolicy.
-keep class androidx.compose.ui.ComposeUiFlags { *; }

# Suppress harmless warnings for optional JVM-only / compile-time dependencies in Ktor and OkHttp.
-dontwarn org.slf4j.**
-dontwarn org.brotli.**
-dontwarn javax.naming.**
-dontwarn java.lang.instrument.**
-dontwarn io.ktor.**
-dontwarn com.metrolist.innertubex.**
-dontwarn kotlin.reflect.**
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile
