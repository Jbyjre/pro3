# Keep Flow persisted enum values so R8 never strips enum valueOf() used by JSON/SQLite/vault stores.
-keepclassmembers enum me.kavishdevar.librepods.flow.asr.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
