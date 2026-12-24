# Extensions are separate APKs that link against these at runtime, so they must survive shrinking.
-keep class app.litereader.api.** { *; }
-keep class kotlin.** { *; }
-keep class kotlinx.coroutines.** { *; }
-dontwarn kotlin.**
