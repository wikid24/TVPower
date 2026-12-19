# AAPT2 automatically generates keep rules for all Activities, BroadcastReceivers,
# AppWidgetProviders, FileProvider, and custom Views referenced in XML layouts.
# All JSON serialization uses org.json directly (no reflection-based model mapping),
# so R8 can safely shrink, inline, and optimize com.nic.lgpower.** classes.

-keepattributes SourceFile,LineNumberTable
