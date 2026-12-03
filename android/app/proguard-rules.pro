-keepattributes *Annotation*, InnerClasses, Signature
-dontnote kotlinx.serialization.**
-keep,includedescriptorclasses class ru.ponos.music.**$$serializer { *; }
-keepclassmembers class ru.ponos.music.** {
    *** Companion;
}
-keepclasseswithmembers class ru.ponos.music.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class org.schabi.newpipe.extractor.** { *; }
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.ClassFileWriter
-dontwarn org.mozilla.javascript.**
-dontwarn javax.script.**
-dontwarn java.beans.**
-dontwarn jdk.dynalink.**
-dontwarn org.jsoup.**
-dontwarn com.google.re2j.**
-keep class org.libtorrent4j.** { *; }
-keep class org.libtorrent4j.swig.** { *; }
