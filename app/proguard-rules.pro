# The app's six JNI bridge classes use @Keep. AndroidX, QuickJS and
# kotlinx.serialization supply consumer rules for Room, native bindings and serializers.

# WorkManager stores class names in its database and constructs workers reflectively.
-keep,allowoptimization class com.example.** extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Android WebView invokes these methods by name from youtube_attestation.html.
-keepclassmembers class com.example.data.remote.YouTubeTokenWebView$Bridge {
    @android.webkit.JavascriptInterface <methods>;
}

# DisplayRefreshRatePolicy reflects this Compose flag before installing its own policy.
-keep class androidx.compose.ui.ComposeUiFlags {
    boolean isAdaptiveRefreshRateEnabled;
}
