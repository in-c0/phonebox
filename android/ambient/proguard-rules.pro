# Ambient release shrinking. Everything looked up by name at runtime stays whole.
-keep class ambient.** { *; }
-keep class net.oxog.phonebox.ambient.** { *; }
-keep class org.vosk.** { *; }
-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.** { public *; }
-dontwarn java.awt.**
-dontwarn com.sun.jna.**
