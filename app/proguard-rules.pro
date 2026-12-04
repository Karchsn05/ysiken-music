# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.ysiken.music.**$$serializer { *; }
-keepclassmembers class com.ysiken.music.** { *** Companion; }
-keepclasseswithmembers class com.ysiken.music.** { kotlinx.serialization.KSerializer serializer(...); }

# jaudiotagger
-keep class org.jaudiotagger.** { *; }
-dontwarn org.jaudiotagger.**

# OkHttp
-dontwarn okhttp3.**
-dontwarn org.conscrypt.**

# Media3 / ExoPlayer
# Media3 / ExoPlayer — daraltılmış ses ve oturum kuralları
-keep class androidx.media3.common.** { *; }
-keep class androidx.media3.exoplayer.** { *; }
-keep class androidx.media3.session.** { *; }
-keep class androidx.media3.datasource.** { *; }
-dontwarn androidx.media3.**

# Rust JNI Core & Native Bridge
-keepclasseswithmembernames class * {
    native <methods>;
}
-keep class com.ysiken.music.core.native.** { *; }

# Jam MQTT Sync
-keep class org.eclipse.paho.client.mqttv3.** { *; }
-dontwarn org.eclipse.paho.client.mqttv3.**

# O6: release'te hassas debug/info log'larını tamamen sök.
-assumenosideeffects class android.util.Log {
    public static *** v(...);
    public static *** d(...);
    public static *** i(...);
}
