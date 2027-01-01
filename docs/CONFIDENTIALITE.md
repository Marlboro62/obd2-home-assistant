# Politique de confidentialité d'OBD2HA et OBD2HA Lite

Mise à jour : 31 décembre 2026

Cette politique de confidentialité concerne les applications Android **OBD2HA** et **OBD2HA Lite**, éditées par **M62 Apps**.
Contact : **m62apps@proton.me**

## En bref

- Pas de compte, pas de publicité, pas de statistiques, pas de revente de données.
- M62 Apps n'a aucun serveur et **ne reçoit aucune de vos données**.
- Les mesures de la voiture et la position vont à **votre propre Home Assistant**, à l'adresse que vous avez saisie.
- Quelques fonctions interrogent des services publics. Ils sont tous cités plus bas.

## Données utilisées et raisons

| Donnée | Pourquoi | Où elle va |
|---|---|---|
| **Position précise du téléphone** | Situer la voiture, signaler les zones de danger, détecter un accident et dire où il a eu lieu | Votre Home Assistant |
| **Mesures de la voiture** (vitesse, régime, températures…) | Les afficher et les transmettre | Votre Home Assistant |
| **Codes défaut et voyant moteur**, si la surveillance est activée | Vous prévenir | Votre Home Assistant |
| **Mouvements du téléphone** (accéléromètre) | Détecter un choc | Restent sur le téléphone. En cas d'alerte, seule la force du choc est envoyée |
| **Contact à appeler en cas d'accident** (nom et numéro) | Afficher un bouton d'appel | Reste sur le téléphone. Seul le contact que vous choisissez est lu, pas le répertoire |
| **Appareil photo** | Lire le QR code d'association | L'image est lue sur le téléphone, ni enregistrée ni envoyée |
| **Lieu d'un danger que vous signalez** | Prévenir vos autres téléphones pendant une heure | Votre Home Assistant |
| **Nom donné à la voiture** | La reconnaître dans Home Assistant | Votre Home Assistant |
| **Prénom du conducteur**, si vous l'indiquez | Établir le bilan par conducteur | Votre Home Assistant |
| **Carnet de la voiture** : heures, distances et durées des trajets, tension de la batterie, entretiens et kilométrage | Les afficher et les partager entre vos téléphones | Votre Home Assistant |
| **Numéro tiré au hasard** par l'application | Distinguer vos téléphones, pour ne pas compter deux fois un trajet. Il ne vient ni du téléphone ni de votre compte | Votre Home Assistant |

### Position, même quand l'application est fermée

La position est recueillie **entre Démarrer et Arrêter seulement**, y compris quand l'application est fermée, qu'elle n'est pas utilisée ou que l'écran est éteint. Une notification reste visible pendant tout ce temps. La position part même si aucun adaptateur n'est connecté.

Si vous choisissez un autoradio ou un kit mains libres pour le **démarrage automatique**, sa connexion remplace l'appui sur Démarrer. Dans la version Lite, la position n'est alors lue qu'une fois l'application ouverte. Dans la version complète, elle ne l'est application fermée que si vous l'avez réglée sur « Toujours autoriser ». Quand le Bluetooth de la voiture est coupé et que la voiture ne répond plus, la position n'est plus envoyée. Le nom de cet appareil et ceux des autres appareils Bluetooth associés au téléphone sont envoyés à votre Home Assistant, pour y faire ce choix à distance. Les versions de l'application et de l'adaptateur OBD2 y sont envoyées aussi, pour la fiche de la voiture. Leurs adresses restent sur le téléphone.

L'application explique cet usage avant de demander l'autorisation. Vous pouvez refuser, choisir « Sans position », ou désactiver l'envoi dans **Réglages > Position GPS**. Par défaut, la lecture commence à l'ouverture de l'application une fois les autorisations données ; ce réglage se désactive dans **Réglages > Général**.

### Accident et SOS

Si un choc est détecté et que vous ne répondez pas en 30 secondes, l'heure, la vitesse, la force du choc et la position sont envoyées à votre Home Assistant, qui prévient les personnes que vous y avez choisies. Le bouton SOS et le bouton de votre contact passent par le téléphone d'Android. Cette fonction se désactive dans **Réglages > Accident et SOS**.

## Services extérieurs

- **Zones de danger** : la position est comparée à une liste gardée sur le téléphone. Chaque semaine, si la fonction est activée, l'application demande à `data.gouv.fr` s'il existe une nouvelle liste, **sans envoyer de position**. Les lieux ajoutés dans OpenStreetMap sont demandés pour toute la France à `overpass-api.de`, au plus une fois par semaine, sans position non plus.
- **Accidents et travaux en direct** : un fichier national est lu sur `tipi.bison-fute.gouv.fr`, au plus toutes les dix minutes pendant le trajet ou quand la carte est ouverte. Aucune position n'est envoyée. Désactivable dans **Réglages > Vitesse et zones de danger**.
- **Carte**, si vous acceptez de l'afficher : les fonds sont demandés à `tiles.openfreemap.org` (OpenFreeMap). Ce service reçoit la zone affichée, donc à peu près votre position quand la carte vous suit. Aucun nom, danger ni identifiant n'est joint. Les endroits déjà affichés restent dans la mémoire de l'application. Ouverte hors trajet, la carte montre la dernière position connue d'Android, sans allumer le GPS. Désactivable au même endroit.
- **Thèmes à télécharger** : quand vous appuyez sur **Voir les thèmes à télécharger**, la liste et le thème choisi sont demandés à `raw.githubusercontent.com` (GitHub). Rien n'est envoyé sur vous ni sur votre voiture.

Comme pour toute connexion à Internet, ces services voient l'adresse IP du téléphone. Ce sont les seuls services extérieurs interrogés par OBD2HA Lite.

### Édition complète seulement

- **Prix des carburants** : quand vous appuyez sur **Prix des stations proches**, la position arrondie à une centaine de mètres est envoyée à `data.economie.gouv.fr`, et les numéros des stations trouvées à `prix-carburants.gouv.fr`.
- **Limitations de vitesse** : si vous activez la fonction, et pendant le trajet, les cinq derniers points GPS au plus sont envoyés toutes les 4 secondes environ à `valhalla1.openstreetmap.de` (association FOSSGIS, Allemagne) pour reconnaître la route. Si sa limitation est inconnue, un carré d'environ 80 m autour de la position est demandé à `data.geopf.fr` (IGN). Aucun nom, aucune voiture, aucun identifiant n'est joint.
- **Fond de carte des trajets** : si vous l'avez accepté, et quand vous ouvrez un trajet, les carreaux de carte de sa zone sont demandés à `data.geopf.fr` (IGN), qui connaît donc cette zone. Le tracé et les mesures ne sont pas envoyés.
- **Trajets** : si vous activez leur enregistrement, un fichier CSV par trajet (mesures et position) reste dans l'espace privé de l'application, jusqu'à ce que vous l'exportiez ou le supprimiez.
- **Dashcam** : désactivée d'office. Les vidéos restent dans l'espace de l'application, hors de la galerie, et disparaissent avec elle. Le micro n'est ouvert que si vous activez le son.
- **Envoi des vidéos** : seulement si vous le configurez, et directement vers le serveur ou le service que vous avez choisi. Avec Google Drive, l'application n'accède qu'aux fichiers qu'elle a créés et ne voit pas votre mot de passe ; la connexion passe par les services Google Play du téléphone.
- **Plusieurs téléphones** : les compteurs de consommation, les litres et le coût des trajets sont aussi envoyés à votre Home Assistant, avec le même numéro tiré au hasard, pour additionner ceux d'une même voiture.
- **Flèches de Google Maps**, si vous les choisissez pour le combiné numérique et donnez vous-même l'accès aux notifications dans Android : l'application lit la prochaine manœuvre, la distance, la rue et l'heure d'arrivée dans la notification de Google Maps. Elle ignore les notifications des autres applications. Rien n'est enregistré ni envoyé.
- **VPN** : si vous activez l'option, l'application demande à l'appli WireGuard d'allumer ou de couper le tunnel dont vous avez donné le nom. Elle n'a accès ni à ses clés, ni à sa configuration.

## Partage

Aucune donnée n'est vendue, ni transmise à des annonceurs ou à M62 Apps. Hormis les services cités ci-dessus, le seul destinataire est le Home Assistant dont vous avez saisi l'adresse.

## Sécurité

- Avec une adresse `https://`, les données sont chiffrées pendant l'envoi. En `http://`, elles circulent en clair : l'application vous en avertit, réservez ce choix à votre réseau local ou à un VPN.
- Chaque envoi est signé avec la clé d'association, qui n'est jamais transmise.
- Les réglages et l'adresse privée restent dans l'espace privé de l'application et sont exclus des sauvegardes Android.
- Le journal de dépannage reste en mémoire, sans l'adresse privée ni la position. Il n'est copié que si vous le demandez.
- Si l'application se ferme à cause d'une erreur, elle en garde la trace technique dans son espace privé pour l'afficher à la réouverture. Rien n'est envoyé automatiquement.
- **Signaler un bug** ou **Proposer une idée** ouvre une page GitHub déjà remplie : votre texte, la version de l'application et celle d'Android et, pour un bug, le type d'adaptateur et le journal si vous le joignez. Les noms, adresses et positions reconnus en sont retirés. Ouvrir cette page transmet ce contenu à GitHub, et le ticket devient public seulement si vous l'envoyez avec votre compte.
- Le numéro de série de la voiture est lu seulement à votre demande et affiché à l'écran. Il n'est ni enregistré, ni envoyé.
- Le fichier de sauvegarde est créé à l'endroit que vous choisissez. L'adresse privée de Home Assistant et les mots de passe n'y figurent que si vous le demandez.
- Un thème partagé contient son nom, le tableau de bord, les couleurs et les réglages des cadrans. Il ne contient rien sur la voiture, la position, le conducteur ou Home Assistant, et ne part que vers l'application que vous choisissez. Un thème reçu est montré avant d'être ajouté.

## Conservation et suppression

- **Sur le téléphone** : les données restent jusqu'à ce que vous les supprimiez. Désinstaller l'application, ou effacer ses données dans Android, supprime tout.
- **Dans votre Home Assistant** : vous seul décidez de la durée de conservation. Supprimer la voiture dans l'intégration OBD2HA retire ses capteurs.
- **Chez M62 Apps** : rien n'est conservé, puisque rien n'est reçu. Si vous écrivez à l'adresse de contact, votre message sert seulement à vous répondre ; vous pouvez demander sa suppression.

## Enfants

L'application s'adresse aux conducteurs et n'est pas destinée aux enfants.

## Vos droits et modifications

Pour toute question ou pour exercer vos droits sur vos données personnelles, écrivez à **m62apps@proton.me**. Si cette politique change, la nouvelle version est publiée sur cette page avec sa date.
