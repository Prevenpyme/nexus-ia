# Reglas ProGuard / R8 para Nexus IA Mobile (Fase 11B - incluye gomobile/tsbridge)
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod
-keep class com.nexusia.mobile.data.model.** { *; }

# Clases nativas e interfaces JNI de gomobile / tsbridge.aar
-keep class go.** { *; }
-keep class tsbridge.** { *; }
-keep interface tsbridge.** { *; }
-keepclassmembers class * implements tsbridge.AndroidNetworkProvider { *; }
-keepclassmembers class * implements tsbridge.AndroidStateStore { *; }
-keepclassmembers class * implements tsbridge.WsEventListener { *; }
-dontwarn go.**
-dontwarn tsbridge.**
