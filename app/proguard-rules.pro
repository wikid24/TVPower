# AAPT2 automatically generates keep rules for all Activities, BroadcastReceivers,
# AppWidgetProviders, FileProvider, and custom Views referenced in XML layouts.
# All JSON serialization uses org.json directly (no reflection-based model mapping),
# so R8 can safely shrink, inline, and optimize com.nic.lgpower.** classes.

-keepattributes SourceFile,LineNumberTable

# Strip debug/info logcat calls and their string-builder allocations in release builds
# (reduces DEX size and prevents local LAN IPs or session metadata from reaching logcat).
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}
