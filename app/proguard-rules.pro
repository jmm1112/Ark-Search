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

