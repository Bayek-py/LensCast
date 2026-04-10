# NanoHTTPD server
-keep class fi.iki.elonen.NanoHTTPD { *; }
-keep class fi.iki.elonen.NanoHTTPD$* { *; }

# ZXing — QR encode + decode
-keep class com.google.zxing.** { *; }
-dontwarn com.google.zxing.**
