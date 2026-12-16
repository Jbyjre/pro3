# Keep Flow dictation state and UI enums for R8 release builds.
-keepclassmembers enum me.kavishdevar.librepods.flow.dictation.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
