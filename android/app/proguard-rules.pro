-keepattributes *Annotation*, InnerClasses, Signature
-dontnote kotlinx.serialization.**
-keep,includedescriptorclasses class ru.ponos.music.**$$serializer { *; }
-keepclassmembers class ru.ponos.music.** {
    *** Companion;
}
-keepclasseswithmembers class ru.ponos.music.** {
    kotlinx.serialization.KSerializer serializer(...);
}
