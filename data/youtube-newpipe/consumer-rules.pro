# NewPipeExtractor parses YouTube responses with nanojson and protobuf-lite, and runs player JS in Rhino, which
# loads its runtime classes reflectively. Keep them intact in app release (R8) builds.
-keep class org.schabi.newpipe.extractor.** { *; }
-keep class com.grack.nanojson.** { *; }
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.** { *; }
-keepclassmembers class * extends com.google.protobuf.GeneratedMessageLite { <fields>; }

# Optional/desktop-only APIs referenced by these libraries but absent on Android.
-dontwarn org.mozilla.javascript.**
-dontwarn org.mozilla.classfile.**
-dontwarn javax.script.**
-dontwarn java.beans.**
-dontwarn jdk.dynalink.**
-dontwarn org.jsoup.**
-dontwarn com.google.re2j.**
-dontwarn javax.annotation.**
-dontwarn edu.umd.cs.findbugs.annotations.**
