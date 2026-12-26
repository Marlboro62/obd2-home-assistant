# Signature et publication

L'APK est signé avec une clé décrite dans `keystore.properties` (jamais versionné) :

```
storeFile=C:/chemin/obd2ha.jks
storePassword=…
keyAlias=obd2ha
keyPassword=…
```

Sauvegardez la clé et ce fichier : sans eux, aucune mise à jour ne peut s'installer par-dessus la version en place.

- APK : `./gradlew :app:assembleRelease`
- Google Play, édition Lite : `./gradlew :app:bundleRelease -Plite`

Avant chaque version, augmentez `obd2haVersion` et `obd2haCode` dans `gradle.properties`.
