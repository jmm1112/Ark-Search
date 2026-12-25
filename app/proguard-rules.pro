-keep class org.mozilla.** { *; }
-dontwarn org.mozilla.**
-dontwarn javax.annotation.**

# Firefox Sync / Mozilla Application Services (UniFFI + JNA)
-keep class mozilla.appservices.** { *; }
-keep class mozilla.telemetry.** { *; }
-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.** { public *; }
-dontwarn mozilla.**
-dontwarn com.sun.jna.**

# Preserve no-arg constructors for Firebase/ML Kit ComponentRegistrars under R8 full mode
-keep class * implements com.google.firebase.components.ComponentRegistrar {
    <init>();
}

# Google Play services looks its FIDO answers up by class name, so those names have to stay. GeckoView's own rules
# have this from 163 on (Mozilla bug 2093295).
-keepnames class com.google.android.gms.fido.** implements android.os.Parcelable

# Universal Media Downloader (youtubedl-android 0.18.1 + FFmpeg + aria2c + Media3 Transformer)
# These AARs ship without consumer ProGuard rules; R8 full mode otherwise strips ExtraFieldUtils
# reflective no-arg constructors used when ZipUtils unzips libpython.zip.so during YoutubeDL.init().
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-keep class com.yausername.** { *; }
-keep class io.github.junkfood02.youtubedl_android.** { *; }
-dontwarn com.yausername.**
-dontwarn io.github.junkfood02.youtubedl_android.**
-keep class org.apache.commons.compress.** { *; }
-keep class org.apache.commons.io.** { *; }
-dontwarn org.apache.commons.compress.**
-dontwarn org.apache.commons.io.**
-keep class com.fasterxml.jackson.** { *; }
-dontwarn com.fasterxml.jackson.**
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**



