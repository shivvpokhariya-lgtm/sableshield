# Keep the Shruti JNI bridge (native methods R8 cannot see being called).
-keep class com.sableshield.app.CactusBridge { *; }
-keep class com.sableshield.app.ShrutiRecognizer { *; }
