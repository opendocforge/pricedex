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

# ML Kit crée ces classes par leur nom, d'après le manifeste. Depuis AGP 9, garder une classe ne garde
# plus son constructeur : sans cette règle, le scanner ne lit plus ni texte ni code-barres en release.
-keep class * implements com.google.firebase.components.ComponentRegistrar { <init>(); }
