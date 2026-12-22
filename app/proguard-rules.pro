# BR Easy Click ProGuard / R8 rules

# Modelos e serialização kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.breasyclick.model.**$$serializer { *; }
-keepclassmembers class com.breasyclick.model.** {
    *** Companion;
}
-keepclasseswithmembers class com.breasyclick.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class com.breasyclick.model.** { *; }
-keep class com.breasyclick.auth.AuthUser { *; }
-keep class com.breasyclick.auth.AuthSession { *; }
-keep class com.breasyclick.auth.EntitlementStore$CachedEntitlement { *; }
-keep class com.breasyclick.data.DraftSnapshot { *; }
-keep class com.breasyclick.data.MacroEnvelope { *; }
-keep class com.breasyclick.data.TemplateStore$StoredTemplate { *; }
-keep,includedescriptorclasses class com.breasyclick.**$$serializer { *; }

# Google Play Billing & AdMob
-keep class com.android.billingclient.api.** { *; }
-keep class com.google.android.gms.ads.** { *; }

# Timber
-dontwarn timber.log.**
