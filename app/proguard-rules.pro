# Keep line numbers so Play can deobfuscate crash reports with the bundled mapping file.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Go calls these gomobile classes through JNI by name. The Tailcat AAR ships the same rules;
# they are repeated here so a rebuilt AAR without them cannot break the tunnel.
-keep class go.** { *; }
-keep class tailcatkit.** { *; }

# sherpa-onnx reads its Kotlin config objects and creates results through JNI by name.
# The AAR ships no rules.
-keep class com.k2fsa.sherpa.onnx.** { *; }
