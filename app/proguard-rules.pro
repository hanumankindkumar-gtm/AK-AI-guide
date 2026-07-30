# AK Guide ProGuard Rules

# Keep data classes used for JSON serialization
-keep class com.akguide.app.GuideStep { *; }
-keep class com.akguide.app.ScreenNode { *; }

# Keep JavascriptInterface methods
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Gson
-keepattributes Signature
-keepattributes *Annotation*
