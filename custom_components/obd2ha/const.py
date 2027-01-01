"""Constantes de l'intégration OBD2HA."""
from __future__ import annotations

import re
from typing import Final

DOMAIN: Final = "obd2ha"

SIGNAL_NEW_VEHICLE: Final = f"{DOMAIN}_new_vehicle"
SIGNAL_UPDATE: Final = DOMAIN + "_update_{}"
# État de la dashcam et de l'envoi des vidéos, joint aux mesures
CAMERA_KEYS: Final = ("cam", "mic", "cam_info", "cam_on", "backup", "host", "host2", "host3")
VIDEO_HOSTS: Final = ["none", "drive", "synology", "webdav", "amazon_s3", "s3", "usb"]
SIGNAL_CAMERA: Final = DOMAIN + "_camera_{}"
SIGNAL_LINK: Final = DOMAIN + "_link_{}"
SIGNAL_BOOK: Final = DOMAIN + "_book_{}"
# Bluetooth de la voiture : nouvel état, et premier message d'un téléphone
SIGNAL_RADIO: Final = DOMAIN + "_radio_{}"
SIGNAL_RADIO_NEW: Final = DOMAIN + "_radio_new_{}"
SIGNAL_DRIVER: Final = DOMAIN + "_driver_{}"
# Accident signalé (détails), ou None quand la personne va bien
SIGNAL_CRASH: Final = DOMAIN + "_crash_{}"
# Chemin suivi par les envois : « VPN maison », « HTTPS » ou « HTTP »
VALID_LINK: Final = re.compile(r"^(HTTPS?|VPN( [a-zA-Z0-9_=+.-]{1,15})?)$")
SIGNAL_DESCRIBE: Final = DOMAIN + "_describe_{}"

# Signature des envois : HMAC-SHA256 de « heure\nnuméro\ncorps » avec la clé d'association
CONF_KEY: Final = "key"
HEADER_TIME: Final = "X-OBD2HA-Time"
HEADER_NONCE: Final = "X-OBD2HA-Nonce"
HEADER_SIGNATURE: Final = "X-OBD2HA-Signature"
CLOCK_SECONDS: Final = 600  # écart d'horloge accepté entre le téléphone et Home Assistant

MODEL: Final = "Voiture (OBD2)"
MODEL_DEMO: Final = "Voiture de démonstration"
MAX_VEHICLES: Final = 20
MAX_SENSORS: Final = 500
MAX_NAME: Final = 60
MAX_DRIVER: Final = 20
NOBODY: Final = "Personne"  # état du capteur « Conducteur » quand la voiture n'est pas lue

TIMEOUT_SECONDS: Final = 120  # sans envoi : application déconnectée, véhicule à l'arrêt
MOVING_KMH: Final = 5  # le GPS d'un téléphone immobile dérive un peu

KEY_LATITUDE: Final = "kff1006"
KEY_LONGITUDE: Final = "kff1005"
KEY_ACCURACY: Final = "kff1239"
KEY_ALTITUDE: Final = "kff1010"
KEY_BEARING: Final = "kff1007"
KEY_GPS_SPEED: Final = "kff1001"
KEY_SPEED: Final = "kd"
KEY_CODES: Final = "kcalc_codes"  # nombre de codes défaut ; leur liste arrive dans « codes »
DTC: Final = re.compile(r"^[PCBU][0-9A-F]{4}$")

# Portés par la position, sans capteur séparé
POSITION_KEYS: Final = {KEY_LATITUDE, KEY_LONGITUDE, KEY_ACCURACY, KEY_ALTITUDE, KEY_BEARING}
# Connu d'avance : la position peut partir avant toute lecture de la voiture
BUILTIN: Final = {KEY_GPS_SPEED: ("Vitesse GPS", "km/h")}

VALID_PHONE: Final = re.compile(r"^[0-9a-f-]{8,40}$")
MAX_PHONES: Final = 50
# Octet 255 des sondes O2 : « ne sert pas à la correction », envoyé comme 99,2 % jusqu'à l'application 0.2.24
O2_TRIMS: Final = frozenset(f"k{n:x}" for n in range(0x14, 0x1C))
O2_UNUSED: Final = 99.21875
READING_SECONDS: Final = 300  # la position d'un autre téléphone est ignorée pendant qu'un premier lit la voiture

SIGNAL_DANGERS: Final = f"{DOMAIN}_dangers"
# Appareil commun « Dangers signalés » : aucun nom de voiture ne peut donner cet identifiant
SHARED: Final = "+dangers"
DANGER_SECONDS: Final = 3_600  # un danger signalé disparaît tout seul
MAX_DANGERS: Final = 30
SAME_METERS: Final = 150

VALID_KEY: Final = re.compile(r"^k[0-9a-z_]{1,60}$")
