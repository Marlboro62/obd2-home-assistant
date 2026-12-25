# Retire seulement le code inutilisé des bibliothèques : rien n'est renommé ni réécrit.
-dontobfuscate
-dontoptimize
-keep class io.github.marlboro62.obd2ha.** { *; }
-keep class androidx.camera.** { *; }
-keep class com.google.android.gms.auth.** { *; }
-keep class com.journeyapps.** { *; }
