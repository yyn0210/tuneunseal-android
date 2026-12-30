# App-specific R8 rules (M0). Keep line numbers for readable crash reports,
# and hide the obfuscated source file name.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
