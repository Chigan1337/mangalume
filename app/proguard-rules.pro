# Native bridge
-keep class com.mangalume.reader.core.NativeCore { *; }
-keepclasseswithmembernames class * { native <methods>; }

# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class com.mangalume.reader.** {
    *** Companion;
}
-keepclasseswithmembers class com.mangalume.reader.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# OkHttp / Okio platform hints
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
