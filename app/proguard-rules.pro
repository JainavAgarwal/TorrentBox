# Add project specific ProGuard rules here.
-keep class io.ktor.** { *; }
-keep class io.netty.** { *; }
-keep class kotlinx.coroutines.** { *; }
-dontwarn io.netty.**
-dontwarn org.slf4j.**
-dontwarn io.ktor.**
