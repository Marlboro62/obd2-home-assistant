# OBD2HA

Application Android qui envoie les données OBD2 de vos voitures vers Home Assistant, en temps réel.

*Application non officielle, sans lien avec Home Assistant ni avec Torque.*

Elle fonctionne avec sa propre intégration Home Assistant, **OBD2HA** (dossier `custom_components/obd2ha`), indépendante de l'intégration Torque OBD-II : les deux peuvent être installées ensemble.

L'intégration n'écoute que l'application OBD2HA : chaque envoi est signé avec une clé créée à l'installation. Torque et les autres applications sont refusées.

> Version 0.2.17, première version d'essai.

## Ce qu'elle fait

- Plusieurs voitures, chacune avec son adaptateur ELM327 (Bluetooth, Bluetooth basse consommation ou Wi-Fi) et ses PID.
- Choix de la voiture, ou mode automatique : le premier adaptateur qui répond.
- Mesures OBD2 standard détectées automatiquement ; PID constructeur importés d'un fichier CSV de Torque ou des listes fournies (Renault, Dacia, Nissan, Lada…).
- Envoi toutes les 1, 2, 5 ou 10 secondes, écran éteint compris, par le Wi-Fi ou les données mobiles.
- Position GPS (facultative), envoyée dès le démarrage, même sans adaptateur : présence à la maison et déplacement.
- Voiture créée automatiquement dans Home Assistant.
- Quatre thèmes pour Direct (couleurs, cadrans, sport, sobre), en clair ou en sombre, avec cinq couleurs.
- Une tuile par voiture : un appui et la lecture démarre. Le logo de la marque est reconnu dans son nom ou choisi dans sa fiche.
- Alarmes sur seuil, avec notification et voix.
- Limitation de la route suivie, avec alerte et rappel de la sanction en cas d'excès.
- Zones de danger de la Sécurité routière pendant le trajet (France).
- Enregistrement des trajets en CSV sur le téléphone (facultatif).
- Thème clair ou sombre, couleur, unités d'affichage.
- Reprise automatique après une coupure de la voiture ou du réseau.

Elle lit la voiture et n'y modifie rien, à une exception près : l'effacement des codes défaut du moteur, que vous confirmez à chaque fois. Pendant la lecture, la page **Codes** les affiche ; l'effacement est refusé si le moteur tourne.

## Mise en route

1. Dans les réglages Bluetooth d'Android, associez l'adaptateur (code `1234` ou `0000`).
2. Dans Home Assistant, ajoutez ce dépôt à la Marketplace (dépôt personnalisé, type **Intégration**) et installez **OBD2HA**, ou copiez `custom_components/obd2ha` dans le dossier `custom_components` de votre configuration. Redémarrez, puis **Paramètres > Appareils et services > Ajouter une intégration > OBD2HA**. Un QR code s'affiche ; **Configurer** permet de le revoir ou de créer une autre adresse.
3. Dans l'application, **Réglages > Enregistrement et envoi**, appuyez sur **Scanner le QR code** (ou collez l'adresse en entier, avec la clé après `#`).
4. Dans **Voitures**, ajoutez la voiture : elle est créée aussitôt dans Home Assistant.
5. Choisissez l'adaptateur, puis importez vos PID constructeur si besoin.
6. Dans **Direct**, appuyez sur la tuile de la voiture, ou sur **Démarrer** pour reprendre la dernière choisie. La position part tout de suite, les mesures une fois le contact mis.

Fermez Torque avant : un adaptateur ne parle qu'à une application à la fois.

## Reprendre les PID constructeur de Torque

Exportez vos PID personnalisés depuis Torque et importez ce fichier dans la fiche de chaque voiture, en cochant seulement ses PID. Vous pouvez aussi les copier d'une voiture à l'autre.

- Les capteurs des PID activés sont créés dès **Enregistrer** ou **Démarrer**, sans attendre la voiture : ils restent « Inconnu » jusqu'à la première valeur. `sensor.obd2ha_<voiture>_etat` indique « En attente de réception des valeurs » ou « Réception des valeurs ».
- Un PID renommé ou dont l'unité change est mis à jour dans Home Assistant ; un PID supprimé y perd son capteur.
- Le nom court désigne le capteur : le changer en crée un nouveau à la place de l'ancien.
- Un minimum et un maximum peuvent être appliqués par PID, pour ignorer les fausses valeurs (255, 655,35…).

## Options du véhicule

Dans la fiche de chaque voiture : type, carburant, cylindrée, poids, réservoir, prix du carburant, distance cumulée, et des réglages avancés. L'application en déduit la consommation, le coût du trajet, l'autonomie, la pression de turbo, la puissance et le couple, selon ce que la voiture donne.

- Deux carburants possibles, par exemple E85 et SP95 : le mélange du réservoir est pris en compte. **Prix des stations proches** relève les prix officiels autour du téléphone (France).
- Sans débit de carburant fourni par la voiture, la consommation est une estimation : comparez-la à un plein et corrigez-la avec l'ajustement. Sur un diesel, elle n'est calculée que si la voiture donne le débit ou une richesse mesurée.
- Sans couple fourni par la voiture, la puissance est estimée d'après l'accélération, sur route plate.

### Recevoir les pleins notés dans Home Assistant

Si une entité `input_text` ou `sensor` garde le dernier plein d'une voiture, l'application peut le reprendre : niveau, mélange et prix. Dans Home Assistant : **OBD2HA → Configurer → Recevoir les pleins**, puis choisissez l'entité de chaque voiture. Son état doit être un texte JSON :

```json
{"d": "2026-12-23T18:00+01:00", "f": "SP95", "l": 15.0, "p": 1.909}
```

`d` date, `f` carburant (SP95, SP98, E10, E85, Gazole, GPL), `l` litres, `p` prix au litre (facultatif). Seul le dernier plein est transmis, une fois, au prochain échange avec l'application.

## Présence de la voiture

- `device_tracker.obd2ha_<voiture>` : à la maison, dans une zone ou absente.
- `binary_sensor.obd2ha_<voiture>_en_deplacement` : allumé dès 5 km/h, éteint deux minutes après.

La position est celle du téléphone, envoyée entre **Démarrer** et **Arrêter** : si le téléphone n'est pas dans la voiture, elle est fausse. À l'arrêt, la dernière position est conservée.

## Limitations de vitesse

Une fois la fonction activée, le panneau de la route suivie s'affiche dans **Direct**. À partir de 3 km/h de trop pendant 2 secondes, un bandeau rouge couvre le haut de l'écran, avec une notification et la voix ; en France, il rappelle la sanction prévue.

- Les limitations viennent d'OpenStreetMap. Quand aucun panneau n'est connu, en France, l'application applique la règle générale (50 en ville, 80 hors agglomération, 130 sur autoroute) et l'affiche comme « probable ».
- La carte peut se tromper ou dater. Elle ne connaît ni les travaux, ni la pluie, ni le permis probatoire : seul le panneau au bord de la route compte.
- Il faut une connexion Internet. Sans elle, le panneau disparaît.

## Zones de danger (France)

Pendant un trajet, avec ou sans adaptateur, l'application prévient à l'entrée d'une zone de danger : bandeau, notification et voix. **Réglages > Vitesse et zones de danger** permet de la faire taire ou de tout désactiver.

- Une zone mesure au moins 500 m en ville, 2 km sur route et 4 km sur voie rapide. L'application n'indique ni l'emplacement, ni la distance, ni le type d'un radar, ce que la loi française interdit. Le centre de chaque zone est décalé au hasard.
- Les contrôles mobiles et les radars de chantier n'y figurent pas, et une zone peut manquer. Les limitations s'appliquent partout.
- Données : [liste des radars fixes en France](https://www.data.gouv.fr/datasets/liste-des-radars-fixes-en-france), ministère de l'Intérieur, Licence Ouverte 2.0. L'application cherche une nouvelle liste chaque semaine ; aucune position n'est envoyée.
- L'application n'est ni certifiée ni agréée. Hors de France, vérifiez la loi du pays.

## Limites connues

- La clé protège tant qu'elle reste secrète : qui la possède, avec ce code, peut imiter l'application. En cas de doute, **Configurer > Créer une nouvelle adresse**.
- Après une coupure du réseau, seules les dernières valeurs sont envoyées : l'intégration ne sait pas dater d'anciennes mesures.
- Les valeurs calculées par Torque (consommation moyenne, coût du trajet…) ne sont pas reprises : l'application fait ses propres calculs. Seuls les codes défaut du calculateur moteur sont lus.
- Les formules qui utilisent d'autres PID (`VAL{…}`, `BARO()`) sont signalées à l'import et ne sont pas reprises.

## Compiler

Android Studio, ou `./gradlew :app:assembleDebug`. Tests : `./gradlew :app:testDebugUnitTest`, puis `pytest` pour l'intégration (avec `pytest-homeassistant-custom-component`). Signature : [docs/PUBLICATION.md](docs/PUBLICATION.md). Confidentialité : [docs/CONFIDENTIALITE.md](docs/CONFIDENTIALITE.md). Code tiers : [LICENCES-TIERCES.md](LICENCES-TIERCES.md).
