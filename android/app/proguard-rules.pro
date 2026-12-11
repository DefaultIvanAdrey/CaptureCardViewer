# UVCAndroid (JNI callbacks + reflection)
-keep class com.herohan.uvcapp.** { *; }
-keep class com.serenegiant.** { *; }
-keepclassmembers class * implements com.serenegiant.usb.IButtonCallback { *; }
-keepclassmembers class * implements com.serenegiant.usb.IFrameCallback { *; }
-keepclassmembers class * implements com.serenegiant.usb.IStatusCallback { *; }
-dontwarn com.serenegiant.**
-dontwarn com.herohan.**
