# Preserve source file and line numbers so FreezeReport and release crash traces remain readable.
-keepattributes SourceFile,LineNumberTable

-keep class me.kavishdevar.librepods.utils.KotlinModule { *; }

# Keep enums whose names are serialized to SharedPreferences or resolved via valueOf().
-keepclassmembers enum me.kavishdevar.librepods.data.StemAction {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers enum me.kavishdevar.librepods.bluetooth.AACPManager$Companion$StemPressType {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers enum me.kavishdevar.librepods.services.DeviceKind {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers enum me.kavishdevar.librepods.services.HeartRate$Status {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers enum me.kavishdevar.librepods.services.IslandTimer$Mode {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
