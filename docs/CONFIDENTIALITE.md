# Confidentialité

OBD2HA n'a ni compte, ni publicité, ni statistiques, ni serveur.

- **Données lues** : mesures de la voiture et, si vous l'activez, position du téléphone, uniquement entre **Démarrer** et **Arrêter**, écran éteint compris. La position part même si aucun adaptateur n'est connecté. Par défaut, le démarrage se fait à l'ouverture de l'application, une fois les autorisations données ; ce réglage se désactive.
- **Destination** : seulement l'adresse Home Assistant que vous avez saisie, sauf la recherche de stations, les limitations de vitesse et le fond de carte, décrits plus bas. En `http://`, ces données circulent en clair ; préférez `https://` ou un VPN.
- **Sur le téléphone** : les réglages, l'adresse privée et les PID restent dans l'espace privé de l'application et sont exclus des sauvegardes Android. Désinstaller l'application les efface.
- **Trajets** : si vous activez leur enregistrement, un fichier CSV par trajet (mesures et position) reste dans l'espace privé de l'application, jusqu'à ce que vous l'exportiez ou le supprimiez.
- **Journal** : échanges avec l'adaptateur, en mémoire seulement, sans l'adresse privée ni la position. Il n'est copié que si vous le demandez.
- **Prix des carburants** : seulement quand vous appuyez sur **Prix des stations proches**, la position arrondie à une centaine de mètres est envoyée à `data.economie.gouv.fr`, et les numéros des stations trouvées à `prix-carburants.gouv.fr` pour obtenir leur nom.
- **Limitations de vitesse** : seulement si vous activez la fonction, et pendant le trajet, les cinq derniers points GPS au plus sont envoyés toutes les 4 secondes environ à `valhalla1.openstreetmap.de` (association FOSSGIS, Allemagne) pour reconnaître la route. Si sa limitation est inconnue, un carré d'environ 80 m autour de la position est demandé à `data.geopf.fr` (IGN). Aucun nom, aucune voiture, aucun identifiant n'est joint.
- **Zones de danger** : la position est comparée à une liste gardée sur le téléphone. Chaque semaine, si la fonction est activée, l'application demande à `data.gouv.fr` s'il existe une nouvelle liste, sans envoyer de position.
- **Fond de carte des trajets** : seulement si vous l'avez accepté, et quand vous ouvrez un trajet, les carreaux de carte de sa zone sont demandés à `data.geopf.fr` (IGN), qui connaît donc cette zone. Ils sont gardés sur le téléphone. Le tracé et les mesures ne sont pas envoyés.
- **Codes défaut** : si la surveillance est activée, les codes du moteur et l'état du voyant partent vers votre Home Assistant.
- **Numéro de série de la voiture** : lu seulement à votre demande, affiché à l'écran, ni enregistré, ni envoyé, ni noté dans le journal.
- **Sauvegarde** : le fichier est créé à l'endroit que vous choisissez. Il contient vos voitures et réglages ; l'adresse privée de Home Assistant n'y figure que si vous le demandez.
- **Appareil photo** : utilisé seulement quand vous appuyez sur **Scanner le QR code**. L'image est lue sur le téléphone, ni enregistrée ni envoyée.
- **Signature** : chaque envoi est signé avec la clé d'association. La clé elle-même n'est jamais transmise, et aucun identifiant du téléphone n'est envoyé.
