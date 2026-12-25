# Keep Concentus Opus codec classes intact
-keep class io.github.jaredmdobson.concentus.** { *; }
# Keep BouncyCastle lightweight crypto primitives used at runtime
-keep class org.bouncycastle.crypto.** { *; }
