# Keep Kotlinx Serialization generated serializers & domain models
-keepattributes *Annotation*, InnerClasses, Signature, RuntimeVisibleAnnotations
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.millibar.app.**$$serializer { *; }
-keepclassmembers class com.millibar.app.** {
    *** Companion;
}
-keepclasseswithmembers class com.millibar.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class com.millibar.app.domain.model.** { *; }
-keep class com.millibar.app.domain.i18n.** { *; }
-keep class com.millibar.app.data.local.MillibarBackupPayload { *; }
-keep class com.millibar.app.data.local.Backup* { *; }

# Silence harmless OkHttp / Conscrypt optional platform warnings
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
