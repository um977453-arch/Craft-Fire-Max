# R8 / ProGuard Obfuscation & Keep Rules for Craft Fire

-repackageclasses 'cf'
-allowaccessmodification
-renamesourcefileattribute CF
-keepattributes Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,*Annotation*

# WebView JS Bridges (Native Auth, Unity Ads, Security Guard)
-keepattributes JavascriptInterface
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keepclassmembers class com.example.ui.** {
    @android.webkit.JavascriptInterface <methods>;
}
-keepclassmembers class com.example.security.** {
    @android.webkit.JavascriptInterface <methods>;
}

# Firestore Serializable Data Classes
-keep @androidx.annotation.Keep class * { *; }
-keepclassmembers class * {
    @androidx.annotation.Keep <fields>;
    @androidx.annotation.Keep <methods>;
}
-keep class com.example.firebase.** { *; }

# Unity Ads SDK
-keepattributes SourceFile,LineNumberTable
-keep class com.unity3d.ads.** { *; }
-keep class com.unity3d.services.** { *; }
-dontwarn com.unity3d.ads.**
-dontwarn com.unity3d.services.**

# Firebase & Google Credential Manager
-keep class com.google.firebase.** { *; }
-keep class androidx.credentials.** { *; }
-dontwarn com.google.errorprone.annotations.**
