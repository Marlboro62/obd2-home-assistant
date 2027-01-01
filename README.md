<p>
  ☕ <strong>Si cette Application Android vous est utile, vous pouvez soutenir le projet :</strong>
</p>

<div style="white-space: nowrap; line-height: 0;">
  <a
    href="https://www.buymeacoffee.com/Marlboro62"
    target="_blank"
    rel="noopener noreferrer"
    style="display: inline-block; text-decoration: none; vertical-align: middle;"
  ><img
    src="https://img.buymeacoffee.com/button-api/?text=Offrir%20un%20caf%C3%A9&emoji=%E2%98%95&slug=Marlboro62&button_colour=FF5F5F&font_colour=ffffff&font_family=Cookie&outline_colour=000000&coffee_colour=FFDD00"
    alt="Offrir un café sur Buy Me a Coffee"
    height="45"
    style="display: block; border: 0;"
  ></a>&nbsp;&nbsp;<a
    href="https://ko-fi.com/M4M2QL45X"
    target="_blank"
    rel="noopener noreferrer"
    style="display: inline-block; text-decoration: none; vertical-align: middle;"
  ><img
    src="https://storage.ko-fi.com/cdn/kofi6.png?v=6"
    alt="Soutenir le projet sur Ko-fi"
    height="45"
    style="display: block; border: 0;"
  ></a>
</div>

# OBD2HA Lite

Application Android qui envoie les données OBD2 de votre voiture vers Home Assistant, en temps réel, et son intégration Home Assistant.

*Application non officielle, sans lien avec Home Assistant ni avec Torque.*

Ce dépôt contient :

- **OBD2HA Lite**, l'application : une voiture, mesures OBD2 standard (dossier `app`) ;
- l'intégration Home Assistant **OBD2HA** (dossier `custom_components/obd2ha`), commune à la Lite et à la version complète. Elle est indépendante de l'intégration Torque OBD-II : les deux peuvent être installées ensemble.

La version complète, **OBD2HA**, est une application à part, dont le code n'est pas ici. Dans la Lite, un cadenas 🔒 signale ce qui lui est réservé.

L'intégration n'écoute que l'application OBD2HA : chaque envoi est signé avec une clé créée à l'installation. Torque et les autres applications sont refusées.

## Ce qu'elle fait

- Une voiture et son adaptateur ELM327 (Bluetooth, Bluetooth basse consommation ou Wi-Fi), ou le [mode démo](#mode-démo).
- Mesures OBD2 standard détectées automatiquement.
- À l'essai : huile, eau et kilométrage des Peugeot et Citroën 1.6 HDi à calculateur Bosch EDC17, à cocher dans la voiture.
- Envoi toutes les 1, 2, 5 ou 10 secondes, écran éteint compris, par le Wi-Fi ou les données mobiles.
- Position GPS (facultative), envoyée dès le démarrage, même sans adaptateur : présence à la maison et déplacement.
- Voiture créée automatiquement dans Home Assistant.
- Distance du trajet en cours.
- Carnet de la voiture : bilan par conducteur, santé de la batterie, entretien et résumé de fin de trajet.
- Alarmes sur seuil, avec notification et voix.
- Zones de danger de la Sécurité routière pendant le trajet (France), complétées chaque semaine par OpenStreetMap.
- Accidents, obstacles et travaux en direct sur les routes nationales sans péage (Bison Futé), annoncés s'ils sont devant la voiture.
- Carte du monde qui suit la voiture et montre ces dangers. Elle ne calcule pas d'itinéraire.
- Signalement d'un danger à ses autres téléphones, par son propre Home Assistant.
- Lecture et surveillance des codes défaut, moteur froid et moteur à température.
- Détection d'accident et SOS.
- Chronos de reprise et de freinage, à réserver au circuit.
- Sauvegarde de tous les réglages dans un fichier, pour changer de téléphone.
- Huit tableaux de bord : clair et coloré, cockpit de nuit, cadrans à aiguilles, sport, sobre, « Combiné numérique » (la carte entre deux compteurs, des voyants en cas de souci), « Nitro » (cadrans lumineux et arcs chromés) et « Mon thème », avec son fond, sa couleur et ses compteurs ; un autre tableau de bord possible la nuit.
- Un cadran réglable pour chaque mesure : aiguille, arc, barre, chiffres ou courbe, couleur, étendue, zone rouge et largeur.
- Mes thèmes : plusieurs apparences gardées sous un nom, à partager dans un petit fichier, à importer ou à télécharger depuis le [dossier des thèmes](themes/README.md).
- Thème clair ou sombre, couleur, unités d'affichage.
- Reprise automatique après une coupure de la voiture ou du réseau.

Elle lit la voiture et n'y modifie rien.

## Captures d'écran

Tout est inventé : la voiture, les prénoms, les valeurs et le trajet. Les écrans de Home Assistant viennent du [mode démo](#mode-démo), sur une installation vide ; ceux de l'application sont produits par ses tests automatiques.

### Dans l'application

**Combiné numérique**

<table>
<tr>
<td align="center" valign="top"><img src="docs/images/app_combine_largeur.webp" width="620" alt="Téléphone à l'horizontale"><br>Téléphone à l'horizontale</td>
</tr>
<tr>
<td align="center" valign="top"><img src="docs/images/app_combine_voyants.webp" width="620" alt="Un souci : les voyants s'allument"><br>Un souci : les voyants s'allument</td>
</tr>
</table>

**Autres tableaux de bord**

<table>
<tr>
<td align="center" valign="top"><img src="docs/images/app_combine_hauteur.webp" width="200" alt="Combiné numérique, à la verticale"><br>Combiné numérique, à la verticale</td>
<td align="center" valign="top"><img src="docs/images/app_cadrans.webp" width="200" alt="Cadrans à aiguilles"><br>Cadrans à aiguilles</td>
<td align="center" valign="top"><img src="docs/images/app_mon_theme.webp" width="200" alt="Mon thème : arc"><br>Mon thème : arc</td>
<td align="center" valign="top"><img src="docs/images/app_mon_theme_barres.webp" width="200" alt="Mon thème : barres"><br>Mon thème : barres</td>
</tr>
</table>

**PID reconnus et mode démo**

<table>
<tr>
<td align="center" valign="top"><img src="docs/images/app_pid.webp" width="200" alt="PID et capteurs"><br>PID et capteurs</td>
<td align="center" valign="top"><img src="docs/images/app_pid_reconnus.webp" width="200" alt="Ceux que la voiture reconnaît"><br>Ceux que la voiture reconnaît</td>
<td align="center" valign="top"><img src="docs/images/app_demo.webp" width="200" alt="Le mode démo"><br>Le mode démo</td>
<td align="center" valign="top"><img src="docs/images/app_demo_direct.webp" width="200" alt="Toujours signalé à l'écran"><br>Toujours signalé à l'écran</td>
</tr>
</table>

<details>
<summary><b>Accident et SOS</b></summary>

<table>
<tr>
<td align="center" valign="top"><img src="docs/images/app_alerte_sos.webp" width="200" alt="L'alerte"><br>L'alerte</td>
<td align="center" valign="top"><img src="docs/images/app_essai_sos.webp" width="200" alt="Un essai"><br>Un essai</td>
<td align="center" valign="top"><img src="docs/images/app_reglages_sos.webp" width="200" alt="Les réglages"><br>Les réglages</td>
</tr>
</table>

</details>

<details>
<summary><b>Ce que la Lite ne fait pas</b></summary>

<table>
<tr>
<td align="center" valign="top"><img src="docs/images/app_voitures_lite.webp" width="200" alt="Une seule voiture"><br>Une seule voiture</td>
<td align="center" valign="top"><img src="docs/images/app_reserve_lite.webp" width="200" alt="Réservé à la version complète"><br>Réservé à la version complète</td>
</tr>
</table>

</details>

### Dans Home Assistant

<table>
<tr>
<td align="center" valign="top"><img src="docs/images/ha_integration.webp" width="420" alt="L'intégration et ses voitures"><br>L'intégration et ses voitures</td>
<td align="center" valign="top"><img src="docs/images/ha_carte.webp" width="420" alt="La voiture sur la carte"><br>La voiture sur la carte</td>
</tr>
<tr>
<td align="center" valign="top"><img src="docs/images/ha_voiture.webp" width="420" alt="Une voiture : mesures, versions et démarrage automatique"><br>Une voiture : mesures, versions et démarrage automatique</td>
<td align="center" valign="top"><img src="docs/images/ha_historique.webp" width="420" alt="Historique des mesures"><br>Historique des mesures</td>
</tr>
</table>

<details>
<summary><b>Réglages, mode démonstration et accident</b></summary>

<table>
<tr>
<td align="center" valign="top"><img src="docs/images/ha_configurer.webp" width="400" alt="Configurer"><br>Configurer</td>
<td align="center" valign="top"><img src="docs/images/ha_demo.webp" width="400" alt="Mode démonstration"><br>Mode démonstration</td>
</tr>
<tr>
<td align="center" valign="top"><img src="docs/images/ha_accident.webp" width="400" alt="Qui prévenir en cas d'accident"><br>Qui prévenir en cas d'accident</td>
<td align="center" valign="top"><img src="docs/images/ha_capteur_accident.webp" width="400" alt="Capteur « Accident »"><br>Capteur « Accident »</td>
</tr>
</table>

</details>

## Mode démo

Pour découvrir OBD2HA, le montrer ou faire des captures d'écran sans rien dévoiler. Une voiture inventée roule autour du lac d'Annecy (tracé © contributeurs OpenStreetMap).

- **Dans Home Assistant**, sans téléphone ni adaptateur : Paramètres > Appareils et services > OBD2HA > Configurer > « Mode démonstration ». « Voiture de démonstration » apparaît avec ses capteurs, sa position et son carnet. En le coupant, elle est supprimée. Il faut l'intégration 0.3.3.
- **Dans l'application** : Réglages > « Mode démo ». La vraie voiture est mise de côté et revient telle quelle à la fin. Ni la vraie position ni le prénom ne sont envoyés, et aucun danger ne peut être signalé. Si Home Assistant est relié, « Voiture démo » y apparaît, puis en est retirée. Il faut l'application 0.3.3.

## Codes défaut

- **Surveillance** : les codes du moteur sont relus toutes les 3 minutes. Un nouveau code est annoncé une seule fois. Dans Home Assistant, `sensor.obd2ha_<voiture>_codes_defaut` donne leur nombre, avec la liste (`codes`) et l'état du voyant (`voyant_moteur`) en attributs. `sensor.obd2ha_<voiture>_detail_des_codes_defaut` les donne en clair, par exemple « P0420 : Catalyseur : efficacité insuffisante », ou « Aucun ».
- **Conditions** : si la voiture les a gardées, les mesures au moment du défaut (régime, vitesse, température…) sont affichées.
- **Avant le contrôle technique** : la page indique les contrôles antipollution que la voiture n'a pas encore refaits depuis le dernier effacement. C'est une indication, pas un résultat.
- **Numéro de série et calculateurs** : lus à la demande, et montrés seulement à l'écran.

## Carnet de la voiture

**Réglages > Carnet de la voiture** réunit :

- **Bilan par conducteur**, mois par mois : kilomètres, durée et nombre de trajets. Le prénom se choisit sur chaque téléphone dans **Réglages > Général**. Le bilan commence avec cette version : les trajets plus anciens n'y sont pas.
- **Batterie** : tension au repos, au plus bas pendant le lancement, puis moteur tournant. L'application prévient quand elle est faible deux démarrages de suite. Pour une mesure au repos, le moteur doit être arrêté depuis une heure et la lecture lancée quelques secondes avant de démarrer. L'adaptateur est peu précis et peut manquer le creux du lancement : c'est une indication, pas un test de batterie.
- **Entretien** : vidange, pneus, freins, contrôle technique ou ce que vous voulez, avec un rappel 1 000 km ou 30 jours avant, puis une fois par semaine au plus. Le rappel arrive sur le téléphone à un trajet. Les intervalles proposés sont à vérifier dans le carnet de la voiture.
- **Résumé de fin de trajet** : une notification deux minutes après la coupure du contact, ou dès **Arrêter**, avec distance, durée, conducteur et nouveaux codes défaut. Les déplacements de moins de 300 m sont ignorés.

Plusieurs téléphones reliés au même Home Assistant partagent le bilan et l'entretien d'une voiture qui porte le même nom.

Il faut l'intégration 0.2.52 au moins. Ces entités apparaissent quand il y a de quoi les remplir :

| Entité | Contenu |
|---|---|
| `sensor.obd2ha_<voiture>_bilan_du_mois` | Kilomètres du mois ; attributs `conducteurs` et `mois_precedents` |
| `sensor.obd2ha_<voiture>_dernier_trajet` | Distance ; durée, conducteur et nouveaux codes en attributs |
| `sensor.obd2ha_<voiture>_sante_de_la_batterie` | Bonne, à surveiller ou faible, avec un conseil |
| `sensor.obd2ha_<voiture>_batterie_au_repos` | Tension avant le démarrage |
| `sensor.obd2ha_<voiture>_prochain_entretien` | Le plus proche ; tous en attribut `entretiens` |
| `binary_sensor.obd2ha_<voiture>_entretien_a_faire` | Allumé quand une échéance est dépassée |

## Accident et SOS

Active d'office, et réglable dans **Réglages > Accident et SOS**.

Pendant la lecture, un choc fort alors que la voiture roulait à plus de 25 km/h, suivi de dix secondes sans mouvement, ouvre un écran d'alerte avec sonnerie, vibreur et voix :

- **SOS** ouvre le téléphone avec le 112 composé ; Android n'autorise aucune application ordinaire à l'appeler toute seule ;
- **Appeler** joint la personne choisie dans le répertoire ; son nom et son numéro restent sur le téléphone ;
- **Je vais bien** arrête tout.

Sans réponse en 30 secondes, Home Assistant prévient les téléphones choisis avec l'heure, la vitesse et la position, et le capteur `binary_sensor.obd2ha_<voiture>_accident` s'allume. Le choix des téléphones est demandé dans **Paramètres**, puis se modifie dans **OBD2HA > Configurer > Prévenir en cas d'accident**. Ils doivent avoir l'application Home Assistant.

Un essai complet se lance depuis cette page ou depuis la voiture de démonstration : les messages commencent par « ESSAI », et l'attribut `essai` du capteur vaut `true`.

**C'est une aide en plus, pas un système de secours** : un accident peut passer inaperçu (petit choc, téléphone cassé, pas de réseau), et un gros freinage avec un téléphone qui tombe peut déclencher une fausse alerte.

## Mise en route

1. Dans les réglages Bluetooth d'Android, associez l'adaptateur (code `1234` ou `0000`).
2. Dans Home Assistant, ajoutez ce dépôt à la Marketplace (dépôt personnalisé, type **Intégration**) et installez **OBD2HA**, ou copiez `custom_components/obd2ha` dans le dossier `custom_components` de votre configuration. Redémarrez, puis **Paramètres > Appareils et services > Ajouter une intégration > OBD2HA**. Un QR code s'affiche ; **Configurer** permet de le revoir ou de créer une autre adresse.
3. Dans l'application, **Réglages > Enregistrement et envoi**, appuyez sur **Scanner le QR code** (ou collez l'adresse en entier, avec la clé après `#`).
4. Dans **Voitures**, ajoutez la voiture : elle est créée aussitôt dans Home Assistant.
5. Choisissez l'adaptateur.
6. Dans **Direct**, appuyez sur la tuile de la voiture, ou sur **Démarrer**. À côté, **Quitter** ferme l'appli et **Journal** montre en direct les échanges avec la voiture. La position part tout de suite, les mesures une fois le contact mis.

**Démarrage automatique.** Dans la fiche de la voiture, **Choisir le Bluetooth de la voiture** désigne l'autoradio ou le kit mains libres. La lecture démarre alors quand le téléphone s'y connecte, même verrouillé, et s'arrête une demi-heure après la coupure si la voiture ne répond plus. La position est envoyée une fois l'application ouverte. Sur Xiaomi, Redmi et POCO, activez aussi « Démarrage automatique » et choisissez « Aucune restriction » pour la batterie dans les réglages Android de l'application.

Dans Home Assistant, chaque téléphone relié à la voiture a son interrupteur **Démarrage automatique**, sa liste **Bluetooth de la voiture**, l'état des connexions à l'autoradio et à l'adaptateur, et la version que celui-ci annonce (`ELM327 v1.5` par exemple, une copie pouvant en annoncer une qu'elle ne respecte pas). La fiche de la voiture indique aussi les versions de l'application et de l'intégration. Un changement y est appliqué au prochain contact avec l'application : pendant la lecture, à son ouverture, ou à la connexion de l'autoradio déjà choisi. Android ne permet pas d'allumer le Bluetooth ni de forcer une connexion à distance.

Fermez Torque avant : un adaptateur ne parle qu'à une application à la fois.

## Présence de la voiture

- `device_tracker.obd2ha_<voiture>` : à la maison, dans une zone ou absente.
- `binary_sensor.obd2ha_<voiture>_en_deplacement` : allumé dès 5 km/h, éteint deux minutes après.

La position est celle du téléphone, envoyée entre **Démarrer** et **Arrêter** : si le téléphone n'est pas dans la voiture, elle est fausse. À l'arrêt, la dernière position est conservée.

## Zones de danger (France)

Pendant un trajet, avec ou sans adaptateur, l'application prévient à l'entrée d'une zone de danger : bandeau, notification et voix. **Réglages > Vitesse et zones de danger** permet de la faire taire ou de tout désactiver.

- Une zone mesure au moins 500 m en ville, 2 km sur route et 4 km sur voie rapide. L'application n'indique ni l'emplacement, ni la distance, ni le type d'un radar, ce que la loi française interdit. Le centre de chaque zone est décalé au hasard.
- Les contrôles mobiles et les radars de chantier n'y figurent pas, et une zone peut manquer. Les limitations s'appliquent partout.

## Dangers signalés et carte

**Signaler un danger**, dans Direct ou sur la carte, prévient pendant une heure les téléphones reliés au même Home Assistant. Sur la carte, un appui long place un danger ailleurs. L'intégration doit être en 0.2.44 ou plus. Le signalement ne quitte pas ton Home Assistant : il n'est partagé avec aucune communauté.

Dans Home Assistant, les dangers signalés ont leur propre appareil, le capteur `sensor.obd2ha_dangers_signales` et un point chacun sur la carte. Pour ta propre carte de tableau de bord, ajoute `geo_location_sources: [obd2ha]`. Ils sont gardés en mémoire : un redémarrage de Home Assistant les efface.

L'onglet **Carte** demande ton accord avant de s'afficher : le fond vient d'OpenFreeMap, qui voit la zone affichée. Les zones de danger et Bison Futé ne couvrent que la France.
- Données : [liste des radars fixes en France](https://www.data.gouv.fr/datasets/liste-des-radars-fixes-en-france), ministère de l'Intérieur, Licence Ouverte 2.0. L'application cherche une nouvelle liste chaque semaine ; aucune position n'est envoyée.
- L'application n'est ni certifiée ni agréée. Hors de France, vérifiez la loi du pays.

## Avec la version complète

L'intégration gère aussi ce que seule la version complète envoie : PID constructeur, consommation, compteurs partagés entre téléphones, litres et coût du carnet, état de la dashcam. Elle peut lui transmettre les pleins notés dans Home Assistant.

### Recevoir les pleins notés dans Home Assistant

Si une entité `input_text` ou `sensor` garde le dernier plein d'une voiture, l'application peut le reprendre : niveau, mélange et prix. Dans Home Assistant : **OBD2HA → Configurer → Recevoir les pleins**, puis choisissez l'entité de chaque voiture. Son état doit être un texte JSON :

```json
{"d": "2026-12-23T18:00+01:00", "f": "SP95", "l": 15.0, "p": 1.909}
```

`d` date, `f` carburant (SP95, SP98, E10, E85, Gazole, GPL), `l` litres, `p` prix au litre (facultatif). Seul le dernier plein est transmis, une fois, au prochain échange avec l'application.

## Limites connues

- La clé protège tant qu'elle reste secrète : qui la possède, avec ce code, peut imiter l'application. En cas de doute, **Configurer > Créer une nouvelle adresse**.
- Après une coupure du réseau, seules les dernières valeurs sont envoyées : l'intégration ne sait pas dater d'anciennes mesures.
- La surveillance ne porte que sur le calculateur moteur ; airbag, ABS et autres codes propres au constructeur ne sont pas lus.
- Un arrêt de moins de 30 minutes, pour un plein par exemple, ne remet pas la distance du trajet à zéro, même si l'application a été fermée.

## Compiler

Android Studio, ou `./gradlew :app:assembleDebug`. Tests : `./gradlew :app:testDebugUnitTest`, puis `pytest` pour l'intégration (avec `pytest-homeassistant`, dans la version de Home Assistant visée). Signature : [docs/PUBLICATION.md](docs/PUBLICATION.md). Confidentialité : [docs/CONFIDENTIALITE.md](docs/CONFIDENTIALITE.md). Code tiers : [LICENCES-TIERCES.md](LICENCES-TIERCES.md).

## Licence

Copyright (C) 2026 M62 Apps

OBD2HA Lite et l'intégration Home Assistant OBD2HA sont des logiciels libres : vous pouvez les redistribuer et les modifier selon les termes de la licence publique générale GNU (GPL), publiée par la Free Software Foundation, version 3 ou, à votre choix, toute version ultérieure. Ils sont distribués sans aucune garantie. Texte complet : [LICENSE](LICENSE).

Le code et les données d'autres auteurs gardent leur propre licence : [LICENCES-TIERCES.md](LICENCES-TIERCES.md). La version complète d'OBD2HA n'est pas couverte par cette licence.
