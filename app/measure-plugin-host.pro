# Measurement-only rules used with -PmeasurePluginHost=true to quantify the
# worst-case APK footprint of shipping the full Chicory plugin runtime in M4.
# Not part of the default release build.
-keep class com.dylibso.chicory.** { *; }
-keep class com.janeluo.tuneunseal.plugin.** { *; }
-dontwarn com.dylibso.chicory.**
-dontwarn org.slf4j.**
