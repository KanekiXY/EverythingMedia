# Keep metadata required by reflection/serialization.
-keepattributes *Annotation*,InnerClasses,Signature,Exceptions,EnclosingMethod,SourceFile,LineNumberTable

# Kotlin metadata / coroutines
-keep class kotlin.Metadata { *; }
-dontwarn kotlinx.coroutines.**

# kotlinx.serialization
-keep,includedescriptorclasses class kotlinx.serialization.** { *; }
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.everythingmedia.app.**$$serializer { *; }
-keepclassmembers class com.everythingmedia.app.** {
    *** Companion;
}
-keepclasseswithmembers class com.everythingmedia.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class com.everythingmedia.app.domain.model.** { *; }

# Room
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-keep class androidx.room.** { *; }
-dontwarn androidx.room.paging.**

# Hilt / Dagger
-keep class dagger.hilt.** { *; }
-keep class javax.inject.** { *; }
-keep class * extends dagger.hilt.android.internal.managers.ViewComponentManager { *; }
-keepclasseswithmembernames class * {
    @dagger.hilt.android.* <methods>;
}
-keep @dagger.hilt.android.lifecycle.HiltViewModel class * { *; }

# Media3 / ExoPlayer
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**

# OkHttp / Ktor
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn io.ktor.**
-keep class io.ktor.** { *; }
-keep class okhttp3.** { *; }
-keep class okio.** { *; }

# CloudStream dynamic plugin contract / classes loaded at runtime
-keep class com.everythingmedia.app.source.cloudstream.** { *; }
-keep interface com.everythingmedia.app.source.cloudstream.** { *; }
-keep class * implements com.everythingmedia.app.source.cloudstream.CloudStreamProviderAdapter { *; }
-keep class * extends com.everythingmedia.app.source.cloudstream.CloudStreamSourceProvider { *; }

# Timber / optional platform classes referenced by networking libraries
-dontwarn org.slf4j.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn java.lang.invoke.StringConcatFactory
