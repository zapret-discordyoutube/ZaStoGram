# ZaStoGram: every edition of the APK.
# Class names stay readable in crash reports.
-dontobfuscate
# Looked up by native code (jni/tgnet, jni/zastogram).
-keep class org.telegram.tgnet.MtProxyOptions { *; }
-keep class org.telegram.zastogram.naive.NaiveWebProxy { *; }
-keep class org.telegram.zastogram.naive.WarpEntry { *; }
-keep class org.telegram.zastogram.pathtest.PathTestNative { *; }
# The Python bridge is not packed into the light edition, its callers stay.
-dontwarn com.chaquo.python.**
-dontwarn top.canyie.pine.**
-dontwarn de.robv.android.xposed.**
-dontwarn com.android.dx.**
