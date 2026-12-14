# Media3's DefaultRenderersFactory loads the FFmpeg extension renderer by class name
# (Class.forName("androidx.media3.decoder.ffmpeg.…")), and JNI methods are bound by name.
-keep class androidx.media3.decoder.ffmpeg.** { *; }

# sshj's SecurityUtils instantiates the Bouncy Castle provider by class name.
-keep class org.bouncycastle.jce.provider.BouncyCastleProvider { *; }

# Bouncy Castle is a JCA provider: the framework looks up algorithm classes by name.
-keep class org.bouncycastle.jcajce.provider.** { *; }
-keep class org.bouncycastle.jce.provider.** { *; }
-dontwarn org.bouncycastle.**

# sshj / smbj logging through slf4j (no-op binding accepted).
-dontwarn org.slf4j.**

# smbj + sshj use a few optional JDK classes that Android lacks.
-dontwarn javax.naming.**
-dontwarn javax.security.**
-dontwarn com.hierynomus.**
-dontwarn net.schmizz.**

# Optional dependencies the libraries reference but we do not bundle:
# commons-compress → zstd-jni (we use zip/tar/gz only); smbj → mbassy's javax.el expressions.
-dontwarn com.github.luben.zstd.**
-dontwarn javax.el.**

# WorkManager's Room database: Room looks up <Database>_Impl by name and reflectively calls its
# no-arg constructor. Without this R8 renames it and the app crashes on startup
# ("NoSuchMethodException: androidx.work.impl.WorkDatabase_Impl.<init>").
-keep class androidx.work.impl.WorkDatabase_Impl { *; }
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-keepclassmembers class * extends androidx.room.RoomDatabase { <init>(); }
