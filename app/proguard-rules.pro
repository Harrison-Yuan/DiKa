# Room
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }

# Hilt
-keep class dagger.hilt.** { *; }
-keep class * extends dagger.hilt.android.internal.managers.* { *; }

# OkHttp
-dontwarn okhttp3.**
-keep class okhttp3.** { *; }

# osmdroid
-keep class org.osmdroid.** { *; }

# Strip debug/verbose logs in release
-assumenosideeffects class android.util.Log {
    public static *** d(...);
    public static *** v(...);
}

# Keep data classes for Room
-keepclassmembers class com.dika.app.data.local.entity.** { *; }
-keepclassmembers class com.dika.app.data.local.dao.** { *; }

# Guard the reflective app_process entry point for the binder daemon
-keep public class com.dika.app.helper.HelperDaemon { public static void main(java.lang.String[]); }

# --- П10 R8 keep-set: reflective / JNI entry points R8 must not strip or rename ---

# sherpa-onnx: JNI classes with native methods and a companion System.loadLibrary.
# Native code resolves these by exact fully-qualified name; renaming or removing
# any of them breaks offline ASR (GigaAM) and neural TTS at runtime.
-keep class com.k2fsa.sherpa.** { *; }
-dontwarn com.k2fsa.sherpa.**

# MultiTTS vcstts vendor SDK: libbl_vcs.so resolves com.autonavi.jni.* classes, fields and
# native methods by exact name (JNI_OnLoad / GetMethodID). Renaming breaks VCS synthesis.
-keep class com.autonavi.jni.** { *; }
-keepclasseswithmembernames class * { native <methods>; }

# Our TTS sample callback is instantiated in Kotlin and invoked from sherpa native code by
# class name + `invoke([F)Ljava/lang/Integer;` (see TtsSamplesCallback) -- keep name+members.
# The class lives in voice-tts, so this must name com.dika.voice.tts, not the retired
# com.dika.app.voice package: the stale package let R8 rename it in release builds, and the
# JNI lookup failed with SIGABRT on every read-aloud (field 2026-12-22, build 560).
-keep class com.dika.voice.tts.TtsSamplesCallback { *; }

# The helper package runs under app_process via reflection (the dika_helper
# binder daemon: HelperDaemon.main entry + HelperBinderProtocol transaction codes).
# This also covers com.dika.app.helper.push, whose listener subclasses the vendor
# framework instantiates and calls back by name.
-keep class com.dika.app.helper.** { *; }

# The push listeners extend hidden BYD framework classes that exist only on the head unit
# (see the compileOnly :bydauto-stubs module), so R8 never sees their supertypes.
-dontwarn android.hardware.**

# HiddenApiBypass reflects into hidden framework APIs (ServiceManager) at runtime.
-keep class org.lsposed.hiddenapibypass.** { *; }
-dontwarn org.lsposed.hiddenapibypass.**

# commons-suncalc references findbugs annotations at compile-time only; not on classpath.
-dontwarn edu.umd.cs.findbugs.annotations.**

# BouncyCastle builds the self-signed certificate for the ADB TLS handshake. The provider
# resolves its algorithm implementations reflectively from class-name strings, so R8 cannot
# see them as used; without these the release build fails at certificate generation only.
-keep class org.bouncycastle.jcajce.provider.** { *; }
-keep class org.bouncycastle.jce.provider.** { *; }
-dontwarn org.bouncycastle.**
-dontwarn javax.naming.**
