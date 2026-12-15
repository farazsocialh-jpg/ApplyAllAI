-keepattributes *Annotation*,InnerClasses,Signature,EnclosingMethod

# Kotlinx Serialization -----------------------------------------------------
-keepclassmembers class kotlinx.serialization.json.** { *; }
-keep,includedescriptorclasses class com.jobradar.app.**$$serializer { *; }
-keepclassmembers class com.jobradar.app.** { *** Companion; }
-keepattributes RuntimeVisibleAnnotations

# Kotlinx Coroutines --------------------------------------------------------
-keepclassmembers class kotlinx.coroutines.** { volatile <fields>; }
-dontwarn kotlinx.coroutines.**

# Room ----------------------------------------------------------------------
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-dontwarn androidx.room.paging.**

# SQLCipher -----------------------------------------------------------------
-keep class net.zetetic.database.sqlcipher.** { *; }
-keep class net.zetetic.database.sqlcipher.SQLiteDatabase { *; }
-dontwarn net.zetetic.**

# AndroidX Credential Manager + Google ID -----------------------------------
-keep class androidx.credentials.** { *; }
-keep class com.google.android.libraries.identity.googleid.** { *; }
-keepclassmembers class * implements androidx.credentials.Credential { *; }
-dontwarn androidx.credentials.**
-dontwarn com.google.android.libraries.identity.googleid.**

# Ktor/OkHttp-style clients used by future connectors -----------------------
-dontwarn io.ktor.**
-dontwarn okhttp3.**
-dontwarn okio.**

# PdfBox-Android layout extraction ------------------------------------------
-keep class com.tom_roush.pdfbox.** { *; }
-dontwarn com.tom_roush.pdfbox.**

# ML Kit on-device text recognition (scanned-PDF fallback) -------------------
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_text** { *; }
-dontwarn com.google.mlkit.**

# ONNX Runtime (JNI symbols and native bindings) ---------------------------
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# Keep Kotlin metadata for reflective Compose/WorkManager wiring ------------
-keep class kotlin.Metadata { *; }
-dontwarn kotlinx.android.**

# Apache PDFBox-Android -----------------------------------------------------
-keep class com.tom_roush.pdfbox.** { *; }
-dontwarn com.tom_roush.pdfbox.**

# Google ML Kit Text Recognition -------------------------------------------
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.** { *; }
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.gms.**
