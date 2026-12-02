# kotlinx.serialization: keep generated serializers for @Serializable classes.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers @kotlinx.serialization.Serializable class app.vaultchat.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class app.vaultchat.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# --- Added with R8 on the phone build (2026-12-02). Belt and braces on top of the libraries' own rules. ---

# WebRTC (LiveKit's build) is called from native code by class and method name.
-keep class livekit.org.webrtc.** { *; }
# LiveKit's signalling messages (protobuf lite reads fields by name).
-keep class livekit.** extends com.google.protobuf.GeneratedMessageLite { *; }

# Our own native noise filter: the JNI function names include the class and method names.
-keepclasseswithmembernames class app.vaultchat.** {
    native <methods>;
}

# Server status strings are turned into enums with valueOf (e.g. CallStatus, RequestStatus).
-keepclassmembers enum app.vaultchat.** {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Crash reports stay readable: keep file names and line numbers (no source is shipped).
-keepattributes SourceFile,LineNumberTable
