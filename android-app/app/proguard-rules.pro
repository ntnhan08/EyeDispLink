# ============================================================
# EyeDispLink ProGuard / R8 Rules
# ============================================================

# ─── Kotlin ──────────────────────────────────────────────────
-keep class kotlin.** { *; }
-keep class kotlinx.coroutines.** { *; }
-dontwarn kotlin.**
-dontwarn kotlinx.**

# ─── gRPC + Protobuf ─────────────────────────────────────────
-keep class io.grpc.** { *; }
-keep class com.google.protobuf.** { *; }
-keep class com.eyelink.grpc.proto.** { *; }
-dontwarn io.grpc.**
-dontwarn com.google.protobuf.**

# Keep gRPC generated service classes
-keep class * extends io.grpc.BindableService { *; }
-keep class * extends io.grpc.stub.AbstractStub { *; }

# ─── WebRTC ──────────────────────────────────────────────────
-keep class org.webrtc.** { *; }
-dontwarn org.webrtc.**

# ─── Hilt / Dagger ───────────────────────────────────────────
-keep class dagger.hilt.** { *; }
-keep class javax.inject.** { *; }
-keep class * extends dagger.hilt.android.internal.managers.ViewComponentManager$FragmentContextWrapper { *; }
-dontwarn dagger.**

# ─── Room ────────────────────────────────────────────────────
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao class * { *; }
-dontwarn androidx.room.**

# ─── BouncyCastle ────────────────────────────────────────────
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**

# ─── OkHttp ──────────────────────────────────────────────────
-dontwarn okhttp3.**
-dontwarn okio.**

# ─── ZXing (QR) ──────────────────────────────────────────────
-keep class com.google.zxing.** { *; }
-keep class com.journeyapps.** { *; }

# ─── App domain models — never obfuscate ─────────────────────
-keep class com.eyelink.domain.model.** { *; }
-keep class com.eyelink.data.local.** { *; }
-keep class com.eyelink.services.** { *; }
-keep class com.eyelink.features.remotecontrol.** { *; }

# ─── DataStore ───────────────────────────────────────────────
-dontwarn androidx.datastore.**

# ─── Compose ─────────────────────────────────────────────────
-dontwarn androidx.compose.**

# ─── General Android ─────────────────────────────────────────
-keepattributes *Annotation*
-keepattributes SourceFile,LineNumberTable
-keepattributes Signature
-keepattributes Exceptions
-keepattributes InnerClasses,EnclosingMethod

# Keep enums
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Keep Parcelable
-keep class * implements android.os.Parcelable {
    public static final android.os.Parcelable$Creator *;
}

# ─── Remove logging in release ────────────────────────────────
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}
