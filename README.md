# OBD2HA

Application Android qui envoie les données OBD2 de vos voitures vers Home Assistant, en temps réel.

*Application non officielle, sans lien avec Home Assistant ni avec Torque.*

Elle fonctionne avec sa propre intégration Home Assistant, **OBD2HA** (dossier `custom_components/obd2ha`), indépendante de l'intégration Torque OBD-II : les deux peuvent être installées ensemble.

L'intégration n'écoute que l'application OBD2HA : chaque envoi est signé avec une clé créée à l'installation. Torque et les autres applications sont refusées.

> Version 0.2.41, première version d'essai.

## Ce qu'elle fait

- Plusieurs voitures, chacune avec son adaptateur ELM327 (Bluetooth, Bluetooth basse consommation ou Wi-Fi) et ses PID.
- Choix de la voiture, ou mode automatique : le premier adaptateur qui répond.
- Mesures OBD2 standard détectées automatiquement ; PID constructeur importés d'un fichier CSV de Torque ou des listes fournies (Renault, Dacia, Nissan, Lada…). Les mesures marquées « à lire toutes les 5 s ou plus » dans le fichier passent en lecture lente, pour ne pas ralentir les autres.
- Envoi toutes les 1, 2, 5 ou 10 secondes, écran éteint compris, par le Wi-Fi ou les données mobiles.
- Position GPS (facultative), envoyée dès le démarrage, même sans adaptateur : présence à la maison et déplacement.
- Voiture créée automatiquement dans Home Assistant.
- Cinq tableaux de bord : clair et coloré, cockpit de nuit, cadrans à aiguilles, sport et sobre.
- Une tuile par voiture : un appui et la lecture démarre. Le logo de la marque est reconnu dans son nom ou choisi dans sa fiche.
- Alarmes sur seuil, avec notification et voix.
- Limitation de la route suivie, avec alerte et rappel de la sanction en cas d'excès.
- Zones de danger de la Sécurité routière pendant le trajet (France).
- Enregistrement des trajets sur le téléphone (facultatif), avec tracé sur la carte, courbe de chaque mesure et export CSV.
- Surveillance des codes défaut pendant la lecture, moteur froid et moteur à température.
- Affichage tête haute dans le reflet du pare-brise, et tableau de bord différent la nuit.
- Dashcam : la route filmée en boucle pendant le trajet, son facultatif, vidéos envoyées après le trajet vers le service de votre choix.
- Chronos de reprise et de freinage, à réserver au circuit.
- Sauvegarde de tous les réglages dans un fichier, pour changer de téléphone.
- Thème clair ou sombre, couleur, unités d'affichage.
- Reprise automatique après une coupure de la voiture ou du réseau.

Elle lit la voiture et n'y modifie rien, à une exception près : l'effacement des codes défaut du moteur, que vous confirmez à chaque fois. Pendant la lecture, la page **Codes** les affiche ; l'effacement est refusé si le moteur tourne.

## Captures d'écran

Toutes les valeurs sont inventées : voiture de démonstration dans Home Assistant, données d'exemple dans l'application (écrans produits par ses tests automatiques).

### Dans Home Assistant

<table>
<tr>
<td align="center" valign="top"><img src="docs/images/ha_integration.webp" width="420" alt="L'intégration et ses voitures"><br>L'intégration et ses voitures</td>
<td align="center" valign="top"><img src="docs/images/ha_voiture.webp" width="420" alt="Une voiture et ses capteurs"><br>Une voiture et ses capteurs</td>
</tr>
</table>

<details>
<summary><b>Diagnostic, historique, codes défaut et réglages</b></summary>

<table>
<tr>
<td align="center" valign="top"><img src="docs/images/ha_diagnostic.webp" width="400" alt="Diagnostic : connexion, dashcam, hébergeurs"><br>Diagnostic : connexion, dashcam, hébergeurs</td>
<td align="center" valign="top"><img src="docs/images/ha_historique.webp" width="400" alt="Historique des mesures"><br>Historique des mesures</td>
</tr>
<tr>
<td align="center" valign="top"><img src="docs/images/ha_regime.webp" width="400" alt="Une mesure en détail"><br>Une mesure en détail</td>
<td align="center" valign="top"><img src="docs/images/ha_codes.webp" width="400" alt="Nombre de codes défaut"><br>Nombre de codes défaut</td>
</tr>
<tr>
<td align="center" valign="top"><img src="docs/images/ha_capteur_accident.webp" width="400" alt="Capteur « Accident »"><br>Capteur « Accident »</td>
<td align="center" valign="top"><img src="docs/images/ha_configurer.webp" width="400" alt="Configurer"><br>Configurer</td>
</tr>
<tr>
<td align="center" valign="top"><img src="docs/images/ha_accident.webp" width="400" alt="Qui prévenir en cas d'accident"><br>Qui prévenir en cas d'accident</td>
<td align="center" valign="top"><img src="docs/images/ha_pleins.webp" width="400" alt="Recevoir les pleins"><br>Recevoir les pleins</td>
</tr>
</table>

</details>

### Dans l'application

<table>
<tr>
<td align="center" valign="top"><img src="docs/images/app_couleurs.webp" width="200" alt="Clair et coloré"><br>Clair et coloré</td>
<td align="center" valign="top"><img src="docs/images/app_nuit.webp" width="200" alt="Cockpit de nuit"><br>Cockpit de nuit</td>
<td align="center" valign="top"><img src="docs/images/app_cadrans.webp" width="200" alt="Cadrans à aiguilles"><br>Cadrans à aiguilles</td>
<td align="center" valign="top"><img src="docs/images/app_sport.webp" width="200" alt="Sport"><br>Sport</td>
</tr>
</table>

<details>
<summary><b>Conduite : voitures, mesures, pneus, alertes</b></summary>

<table>
<tr>
<td align="center" valign="top"><img src="docs/images/app_tuiles.webp" width="200" alt="Choix de la voiture"><br>Choix de la voiture</td>
<td align="center" valign="top"><img src="docs/images/app_sobre.webp" width="200" alt="Tableau de bord sobre"><br>Tableau de bord sobre</td>
<td align="center" valign="top"><img src="docs/images/app_detail.webp" width="200" alt="Mesures par famille"><br>Mesures par famille</td>
<td align="center" valign="top"><img src="docs/images/app_pneus.webp" width="200" alt="Pression des pneus"><br>Pression des pneus</td>
</tr>
<tr>
<td align="center" valign="top"><img src="docs/images/app_exces.webp" width="200" alt="Excès de vitesse"><br>Excès de vitesse</td>
<td align="center" valign="top"><img src="docs/images/app_zone.webp" width="200" alt="Zone de danger"><br>Zone de danger</td>
<td align="center" valign="top"><img src="docs/images/app_tete_haute.webp" width="200" alt="Tête haute (reflet)"><br>Tête haute (reflet)</td>
<td align="center" valign="top"><img src="docs/images/app_chronos.webp" width="200" alt="Chronos, sur circuit"><br>Chronos, sur circuit</td>
</tr>
</table>

</details>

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
<summary><b>Codes défaut et trajets</b></summary>

<table>
<tr>
<td align="center" valign="top"><img src="docs/images/app_codes.webp" width="200" alt="Codes et conditions"><br>Codes et conditions</td>
<td align="center" valign="top"><img src="docs/images/app_identite.webp" width="200" alt="Effacement des codes"><br>Effacement des codes</td>
<td align="center" valign="top"><img src="docs/images/app_courbe.webp" width="200" alt="Trajet : tracé et courbe"><br>Trajet : tracé et courbe</td>
</tr>
</table>

</details>

<details>
<summary><b>Dashcam, envois et réglages</b></summary>

<table>
<tr>
<td align="center" valign="top"><img src="docs/images/app_dashcam.webp" width="200" alt="Dashcam"><br>Dashcam</td>
<td align="center" valign="top"><img src="docs/images/app_destinations.webp" width="200" alt="Envoi des vidéos"><br>Envoi des vidéos</td>
<td align="center" valign="top"><img src="docs/images/app_progression_direct.webp" width="200" alt="Avancement de l'envoi"><br>Avancement de l'envoi</td>
<td align="center" valign="top"><img src="docs/images/app_vpn.webp" width="200" alt="VPN WireGuard"><br>VPN WireGuard</td>
</tr>
<tr>
<td align="center" valign="top"><img src="docs/images/app_pids.webp" width="200" alt="PID constructeur"><br>PID constructeur</td>
<td align="center" valign="top"><img src="docs/images/app_prix.webp" width="200" alt="Carburants et prix"><br>Carburants et prix</td>
<td align="center" valign="top"><img src="docs/images/app_upload.webp" width="200" alt="Lien avec Home Assistant"><br>Lien avec Home Assistant</td>
</tr>
</table>

</details>

<details>
<summary><b>Édition Lite</b></summary>

<table>
<tr>
<td align="center" valign="top"><img src="docs/images/app_voitures_lite.webp" width="200" alt="Une seule voiture"><br>Une seule voiture</td>
<td align="center" valign="top"><img src="docs/images/app_demo_lite.webp" width="200" alt="Voiture de démonstration"><br>Voiture de démonstration</td>
</tr>
</table>

</details>

## Codes défaut

- **Surveillance** : les codes du moteur sont relus toutes les 3 minutes. Un nouveau code est annoncé une seule fois. Dans Home Assistant, `sensor.obd2ha_<voiture>_codes_defaut` donne leur nombre, avec la liste (`codes`) et l'état du voyant (`voyant_moteur`) en attributs. `sensor.obd2ha_<voiture>_detail_des_codes_defaut` les donne en clair, par exemple « P0420 : Catalyseur : efficacité insuffisante », ou « Aucun ».
- **Conditions** : si la voiture les a gardées, les mesures au moment du défaut (régime, vitesse, température…) sont affichées.
- **Avant le contrôle technique** : la page indique les contrôles antipollution que la voiture n'a pas encore refaits depuis le dernier effacement. C'est une indication, pas un résultat.
- **Numéro de série et calculateurs** : lus à la demande, et montrés seulement à l'écran.

## Accident et SOS

Active d'office, dans les deux éditions, et réglable dans **Réglages > Accident et SOS**.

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
- Les valeurs calculées par Torque (consommation moyenne, coût du trajet…) ne sont pas reprises : l'application fait ses propres calculs. La surveillance ne porte que sur le calculateur moteur ; airbag, ABS et autres codes propres au constructeur ne sont pas lus.
- Les formules qui utilisent d'autres PID (`VAL{…}`, `BARO()`) sont signalées à l'import et ne sont pas reprises.

## Trajets

Un arrêt de moins de 30 minutes, pour un plein par exemple, ne termine pas le trajet : distance, consommation, temps roulé et temps à l'arrêt continuent, même si l'application a été fermée. Le fond de carte (Plan IGN, France) s'affiche si vous l'acceptez.

## Une voiture, plusieurs téléphones

Chaque conducteur installe l'application et scanne le même QR code. Une voiture qui porte **le même nom** sur les deux téléphones reste une seule voiture dans Home Assistant, avec les mêmes capteurs, mis à jour par celui qui conduit.

Le plus simple est de copier les réglages : **Réglages > Sauvegarde** sur le premier téléphone, puis **Reprendre une sauvegarde** sur le second. Les PID, donc les capteurs, sont ainsi identiques. La distance cumulée, le carburant restant et l'autonomie s'additionnent entre les téléphones (application et intégration 0.2.21 au moins). Pendant qu'un téléphone lit la voiture, la position envoyée par un autre est ignorée. Supprimer un PID sur un téléphone retire son capteur pour tous.

## VPN WireGuard

Si Home Assistant ou le NAS ne sont joignables que depuis la maison, Réglages > VPN fait allumer un tunnel de l'appli WireGuard officielle pendant la lecture et l'envoi des vidéos vers un NAS, puis le fait couper. Les clés restent dans WireGuard. Un tunnel de secours peut prendre le relais si le premier ne démarre pas ou ne mène plus à Home Assistant ; si aucun ne marche et que l'adresse est en `https://`, l'application se connecte directement. Le capteur de diagnostic « Connexion » dit par où passent les envois : `VPN` et le nom du tunnel, `HTTPS` ou `HTTP`. À préparer une fois : activer « Autoriser les applications de contrôle à distance » dans ses paramètres, autoriser OBD2HA, et indiquer le nom exact du tunnel. En Wi-Fi, le tunnel n'est pas utilisé, sauf si l'option est cochée. Un tunnel allumé à la main n'est jamais coupé.

## Dashcam

**Réglages > Dashcam** active une caméra du téléphone pendant la lecture, écran éteint compris. L'enregistrement se fait en séquences de 3 minutes ; les plus anciennes sont effacées quand la place choisie est pleine. Un choc, un freinage d'urgence ou le bouton **Protéger** met une séquence à l'abri. La date, la vitesse, le régime, la voiture et, en haut, le **conducteur** peuvent être écrits sur l'image. Le conducteur se règle sur chaque téléphone ; il figure aussi dans le nom des vidéos.

- **Image** : caméra arrière ou avant, chacune avec sa résolution (jusqu'à la 4K) et ses images par seconde, lues sur le téléphone. Le **mode sport**, pour l'autoroute, prend la cadence la plus haute et, si la caméra le permet, un temps de pose court et une netteté réglée sur le lointain. Un réglage trop lourd est remplacé par un plus simple, affiché dans **Direct**.
- **Son** : coupé d'office, avec un interrupteur dans **Direct**. Prévenez vos passagers.
- **Dans Home Assistant** : chaque voiture indique si le téléphone filme en ce moment (**Dashcam**, avec la résolution ou la raison de l'arrêt dans l'attribut `detail`), si le son est enregistré (**Micro dashcam**), si l'enregistrement et la sauvegarde des vidéos sont activés dans l'application, et chez quels hébergeurs (jusqu'à trois capteurs). L'adresse et les identifiants de l'hébergeur ne sont jamais transmis.
- **Fin du trajet** : la caméra s'arrête deux minutes après le moteur, ou avec **Arrêter**.
- **Envoi** (**Réglages > Envoi des vidéos**) : Google Drive, un serveur WebDAV (Synology avec le paquet WebDAV Server, OpenMediaVault avec le module `openmediavault-webdav`, Nextcloud…), Amazon S3 et compatibles, ou une clé USB branchée au téléphone. **Jusqu'à trois destinations** reçoivent chacune leur copie, avec leurs propres réglages : par exemple une à la maison, une à l'extérieur et une de secours. Une panne de l'une n'empêche pas les autres, et une vidéo n'est effacée du téléphone qu'une fois reçue partout. Il part après le trajet, en Wi-Fi sauf réglage contraire. Une vidéo n'est marquée envoyée qu'une fois retrouvée entière sur le serveur ; **Tout renvoyer** remet en attente celles encore sur le téléphone. Sur OpenMediaVault, l'adresse se termine par `/webdav`, et l'option supplémentaire `client_max_body_size 0;` est nécessaire. Une barre indique l'avancement de 0 à 100 % dans **Direct**, dans la liste des vidéos, sur la page d'envoi et dans la notification. Une clé débranchée reçoit ses copies au prochain branchement, à l'ouverture de l'application moteur éteint. Amazon Photos n'accepte pas l'envoi par une autre application ; pour les autres services, **Partager** envoie une vidéo à la main.
- **Limites** : le téléphone chauffe et doit être branché ; l'enregistrement se met en pause s'il est trop chaud, ou à 15 % de batterie sans chargeur (la vidéo en cours est gardée), et reprend quand le téléphone est branché. Une fraction de seconde peut manquer entre deux séquences. Android limite la durée des envois automatiques : avec une connexion lente, utilisez **Envoyer maintenant**, sans limite depuis Android 14.
- **Images** : ne publiez pas de vidéo où l'on reconnaît des visages ou des plaques.

Google Drive demande que l'application soit déclarée auprès de Google par celui qui la compile (API Drive activée, client OAuth Android avec le nom du paquet et l'empreinte de signature).

## Compiler

Android Studio, ou `./gradlew :app:assembleDebug`. Édition Lite, réduite à une voiture et aux mesures standard, sans VPN piloté, installable à côté de la complète : ajouter `-Plite`. Tests : `./gradlew :app:testDebugUnitTest`, puis `pytest` pour l'intégration (avec `pytest-homeassistant`, dans la version de Home Assistant visée). Signature : [docs/PUBLICATION.md](docs/PUBLICATION.md). Confidentialité : [docs/CONFIDENTIALITE.md](docs/CONFIDENTIALITE.md). Code tiers : [LICENCES-TIERCES.md](LICENCES-TIERCES.md).
