# MiniRead does not use reflection on app classes; AGP keeps manifest-referenced
# components (MainActivity) automatically during R8 shrinking and obfuscation.
-renamesourcefileattribute SourceFile
-keepattributes SourceFile,LineNumberTable
