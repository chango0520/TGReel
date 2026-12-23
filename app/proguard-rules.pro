# TDLib JNI callbacks
-keep class org.drinkless.tdlib.** { *; }
-keep class io.github.tdlibandroid.** { *; }
-dontwarn org.drinkless.tdlib.**
-keepclasseswithmembernames class * { native <methods>; }

# Coroutines
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-assumenosideeffects class kotlinx.coroutines.DebugProbesKt { *; }

# Silence debug/verbose logs in release
-assumenosideeffects class android.util.Log {
    public static int d(...);
    public static int v(...);
}
