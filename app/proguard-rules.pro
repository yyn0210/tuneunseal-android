# App-specific R8 rules (M0). Keep line numbers for readable crash reports,
# and hide the obfuscated source file name.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Chicory 1.7.5 (M4 plugin runtime): build-time only annotation classes are not
# shipped in the runtime artifacts, and java.lang.System.Logger is referenced
# only by Chicory's SystemLogger (the app always passes a no-op logger).
# Neither class is loaded on the execution paths used by PluginManager.
-dontwarn com.dylibso.chicory.annotations.Buffer
-dontwarn com.dylibso.chicory.annotations.HostModule
-dontwarn com.dylibso.chicory.annotations.WasmExport
-dontwarn java.lang.System$Logger$Level
-dontwarn java.lang.System$Logger
