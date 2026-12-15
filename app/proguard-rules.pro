# Keep JNI callback classes and methods invoked from native C++
-keep class com.mcai.local.nativebridge.LlamaBridge { *; }
-keep interface com.mcai.local.nativebridge.LlamaCallback { *; }
-keepclassmembers class * implements com.mcai.local.nativebridge.LlamaCallback {
    public void onToken(java.lang.String);
    public void onTelemetry(double, double, double, int, int, int, int);
    public void onCompleted(java.lang.String);
    public void onError(java.lang.String);
}
-keep class com.mcai.local.nativebridge.NativeModelMetadata { *; }
-keep class com.mcai.local.nativebridge.NativeChatMessage { *; }
