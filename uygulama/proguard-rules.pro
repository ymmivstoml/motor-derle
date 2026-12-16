# Server/native integration rules
-keepclasseswithmembernames class * {
    native <methods>;
}

# Keep the JNI entry point classes
-keep class com.stremio.core.** { *; }
-keep, includedescriptorclasses class org.rustls.platformverifier.** { *; }

# Keep protobuf runtime classes used by pbandk
-keep class pbandk.** { *; }
-dontwarn pbandk.**

# Keep Android components registered in Manifest
-keep class com.stremio.mobile.MainApplication { *; }
-keep class com.stremio.mobile.MainActivity { *; }
-keep class com.stremio.mobile.server.ServerService { *; }
-keep class com.stremio.mobile.server.BootReceiver { *; }

# FFmpeg ses cozucu (androidx.media3.decoder.ffmpeg): yerel kod bu metodu adiyla cagiriyor.
-keep, includedescriptorclasses class androidx.media3.decoder.ffmpeg.FfmpegAudioDecoder {
  private java.nio.ByteBuffer growOutputBuffer(androidx.media3.decoder.SimpleDecoderOutputBuffer, int);
}
-keep class androidx.media3.decoder.ffmpeg.FfmpegLibrary { *; }
-keep class androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer { <init>(...); }
