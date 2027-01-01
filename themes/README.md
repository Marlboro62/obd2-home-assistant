# Thèmes pour OBD2HA

Ces thèmes marchent avec l'application Lite et avec la version complète.

## Installer un thème

**Depuis l'application** : **Réglages > Thème et cadrans > Mes thèmes**, puis **Voir les thèmes à télécharger**. Le thème est montré avant d'être ajouté.

**Depuis cette page** : téléchargez le fichier `.json` du thème sur le téléphone, puis appuyez sur **Importer un thème** au même endroit.

Un thème ne change que l'apparence. L'apparence que vous aviez est gardée dans votre liste.

| Thème | Fichier | Application |
|---|---|---|
| **Nitro** : cadrans lumineux reliés, arcs chromés, chiffres penchés | [nitro.json](nitro.json) | 0.3.4 ou plus récente |

## Proposer un thème

1. Dans **Mes thèmes**, gardez votre apparence sous un nom, puis appuyez sur **Créer un fichier**.
2. Ajoutez ce fichier dans ce dossier par une « pull request », avec un nom en minuscules sans accent ni espace, par exemple `mon-theme.json`.
3. Ajoutez une ligne dans `index.json` : `name`, `file`, `by` (le nom à afficher) et `about` (une phrase).

Le fichier contient le tableau de bord, les couleurs et les cadrans des mesures communes. Il ne contient ni voiture, ni position, ni adresse de Home Assistant.
