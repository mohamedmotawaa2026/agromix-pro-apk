# Keep JavascriptInterface methods for WebView bridge
-keepclassmembers class com.agromix.pro.MainActivity$AndroidBridge {
    @android.webkit.JavascriptInterface <methods>;
}
