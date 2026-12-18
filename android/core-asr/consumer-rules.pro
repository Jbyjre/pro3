# Keep Flow persisted enum values so R8 never strips enum valueOf() used by JSON/SQLite/vault stores.
-keepclassmembers enum me.kavishdevar.librepods.flow.asr.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Keep ONNX Runtime JNI bridge classes for on-device Cohere Transcribe 2.0 Nano inference.
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**
