# Keep Mozilla UniFFI generated classes & JNA native interfaces
-keep class uniffi.** { *; }
-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.Structure {
    public <fields>;
    public <methods>;
}
-keepclassmembers interface * extends com.sun.jna.Library {
    public <methods>;
}
-dontwarn com.sun.jna.**
-dontwarn java.awt.**
