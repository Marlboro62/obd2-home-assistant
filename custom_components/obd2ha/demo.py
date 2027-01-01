"""Mode démonstration : une voiture inventée, sans téléphone ni adaptateur.

Elle passe par le même chemin que les envois de l'application : rien n'est simulé dans les entités.
La boucle suit la route autour du lac d'Annecy (© contributeurs OpenStreetMap, ODbL).
"""
from __future__ import annotations

from collections.abc import Callable
from datetime import datetime, timedelta
import json
import logging
import math
import time
from typing import Any

from homeassistant.core import HomeAssistant, callback
from homeassistant.helpers.event import async_track_time_interval
from homeassistant.util import dt as dt_util, slugify

_LOGGER = logging.getLogger(__name__)

CONF_DEMO = "demo"
NAME = "Voiture de démonstration"
SLUG = slugify(NAME)
PHONE = "de300000-0000-4000-8000-000000000001"
DRIVERS = ("Camille", "Alex")
SECONDS = 10
ROUTE = (
    r"spcwGgald@jB[tA_JjDgC`AyBtLyN~F_K~J_T`AsEj@aIv@_BxAaAjICnNrEtLxAty@|AnTdDt^rD~NuDzAZj@aAzAm@fOsDc@iEkDfAaCM|Bz@B_@v@LVK@"
    r"w@xA_@b@hEjOqDnt@}SzEkCdFqEjAWf@aClRcYz`@_j@nCcCP}@rFyHdDiH`Gwj@j@aEp@yAMeBz@{HxFw`@?{BfPsxAz@oE|@aB{@cGs@k\mDkJ_HiJNqAr"
    r"RkD~CwDjAi@bMeBrC`AjFpGzBfA|B?~NyFfL{@rIgGtT}D`q@}I|w@{ElC{Ahx@ja@dAxCp@zE@lCTRzCwBvAqDnMmIxAeBvG{ZL{Pj@cHr@eAd@yBdByBd@"
    r"eDcCyAu@qDoJuD{CaCeCm@gMSiJsDCa@zPwUcIyJeBcAmBOwIj@aWsFiLr@qEoC}ASg^bEwBnA_GlImFr@qKyF_H_G}GoCoBf@wGByBnA{D?qSlEmEQyK~Hc"
    r"KY{GlBaEhCiBpCqClBqCgAyC^_B`BoMhXgEdEgPtBaLpDoC~BqDvHmBvA{Gx@gSOgFr@iCpAuHdGsAlBuAzFsBdEWlHyCgI@}GaEnGaGuHkAKeQz^aFxHe@o"
    r"@iCwLkCbDqElByFvKwA~AqAFiBwAaIrBlAnE@nBk@zBsCjEO`F{@bEqC`BMzG}AbE@hDx@bCkDhDw@bBQvGu@`DqAtBuEvCc]n^m`@xSyQpDaYbKWMyH~H_H"
    r"fBwTnTeCt@q@UOd@kCl@mGfEiIfL{BtGsLlGq\hc@eCzA_HzA_E`C{MfEaGvFqB~Mf@z@hGjx@OhG{AnJBzDtWx{Ar@VjNuH"
)

# clé -> nom, unité, valeur selon les secondes écoulées
MEASURES: dict[str, tuple[str, str, Callable[[float], float]]] = {
    "kc": ("Régime moteur", "tr/min", lambda t: 1800 + 700 * math.sin(t / 60)),
    "kd": ("Vitesse du véhicule", "km/h", lambda t: speed(t)),
    "k4": ("Charge moteur", "%", lambda t: 38 + 16 * math.sin(t / 45)),
    "k11": ("Position des gaz", "%", lambda t: 22 + 10 * math.sin(t / 45)),
    "kb": ("Pression du collecteur d'admission", "kPa", lambda t: 62 + 20 * math.sin(t / 45)),
    "k10": ("Débit massique d'air", "g/s", lambda t: 16 + 7 * math.sin(t / 45)),
    "k5": ("Température du liquide de refroidissement", "°C", lambda t: 90 - 68 * math.exp(-t / 300) + math.sin(t / 80)),
    "kf": ("Température d'air d'admission", "°C", lambda t: 24 + 2 * math.sin(t / 200)),
    "k5c": ("Température d'huile moteur", "°C", lambda t: 94 - 73 * math.exp(-t / 500)),
    "k46": ("Température de l'air ambiant", "°C", lambda t: 17 + math.sin(t / 900)),
    "k7": ("Correction carburant banc 1 long terme", "%", lambda t: 1.6),
    "k2f": ("Niveau de carburant", "%", lambda t: 68 - (t / 300) % 50),
    "k42": ("Tension du module de contrôle", "V", lambda t: 14.1 + 0.1 * math.sin(t / 30)),
    "kcalc_codes": ("Codes défaut", "", lambda t: 1),
}


def speed(t: float) -> float:
    """km/h ; metres() en est l'intégrale, la position avance donc à la vitesse affichée."""
    return 60 + 28 * math.sin(t / 50)


def metres(t: float) -> float:
    return (60 * t + 28 * 50 * (1 - math.cos(t / 50))) / 3.6


def _decode(text: str) -> list[tuple[float, float]]:
    """Tracé au format « polyline »."""
    out, place, index = [], [0, 0], 0
    while index < len(text):
        for axis in (0, 1):
            shift = value = 0
            while True:
                byte = ord(text[index]) - 63
                index += 1
                value |= (byte & 31) << shift
                shift += 5
                if byte < 32:
                    break
            place[axis] += ~(value >> 1) if value & 1 else value >> 1
        out.append((place[0] / 1e5, place[1] / 1e5))
    return out


class Route:
    """Position et cap après une distance, en boucle."""

    def __init__(self, text: str = ROUTE) -> None:
        points = _decode(text)
        self._legs: list[tuple[float, float, tuple[float, float], tuple[float, float], float]] = []
        done = 0.0
        for a, b in zip(points, points[1:]):
            north = (b[0] - a[0]) * 111_320
            east = (b[1] - a[1]) * 111_320 * math.cos(math.radians(a[0]))
            if length := math.hypot(north, east):
                self._legs.append((done, length, a, b, math.degrees(math.atan2(east, north)) % 360))
                done += length
        self.length = done

    def at(self, distance: float) -> tuple[float, float, float]:
        distance %= self.length
        start, length, a, b, bearing = next(leg for leg in reversed(self._legs) if leg[0] <= distance)
        part = (distance - start) / length
        return a[0] + (b[0] - a[0]) * part, a[1] + (b[1] - a[1]) * part, bearing


class Demo:
    """Envoie les valeurs inventées tant que le mode démonstration est actif."""

    def __init__(self, hass: HomeAssistant, receive: Callable[[dict[str, str]], str], ended: Callable[[], None]) -> None:
        self._hass, self._receive, self._ended = hass, receive, ended
        self._cancel: Callable[[], None] | None = None
        self._start = 0.0
        self._route: Route | None = None
        self._radio: dict[str, Any] = {"on": True, "radio": "Autoradio", "done": 0}

    @property
    def running(self) -> bool:
        return self._cancel is not None

    @callback
    def start(self) -> None:
        if self.running:
            return
        names = {f"{kind}.{key}": text for key, (name, unit, _) in MEASURES.items() for kind, text in (("name", name), ("unit", unit))}
        answer = self._send("new", {**names, "book": json.dumps(_book())})
        if not answer.startswith(("created", "existing")):
            _LOGGER.warning("Voiture de démonstration refusée : %s", answer)
            return
        self._route, self._start = Route(), time.monotonic()
        self._cancel = async_track_time_interval(self._hass, self._tick, timedelta(seconds=SECONDS), name="Démonstration OBD2HA", cancel_on_shutdown=True)
        self._tick()

    @callback
    def pause(self) -> None:
        """Arrêt de l'intégration : la voiture reste, elle reprendra."""
        if self._cancel is not None:
            self._cancel()
            self._cancel = None

    @callback
    def remove(self) -> None:
        """Fin de la démonstration : la voiture et ses capteurs disparaissent."""
        self.pause()
        self._send("delete", {})

    @callback
    def _send(self, demo: str, data: dict[str, str]) -> str:
        return self._receive({"profileName": NAME, "demo": demo, "phone": PHONE, "driver": DRIVERS[0], **data})

    @callback
    def _tick(self, _now: datetime | None = None) -> None:
        assert self._route is not None
        t = time.monotonic() - self._start
        lat, lon, bearing = self._route.at(metres(t))
        state = {
            **self._radio, "obd": "Adaptateur OBD2", "obd_version": "ELM327 v1.5", "app": "de démonstration",
            "link": True, "obd_link": True, "list": ["Autoradio", "Kit mains libres"],
        }
        answer = self._send("1", {
            **{key: f"{value(t):.2f}" for key, (_, _, value) in MEASURES.items()},
            "kff1006": f"{lat:.6f}", "kff1005": f"{lon:.6f}", "kff1239": "5", "kff1007": f"{bearing:.0f}", "kff1001": f"{speed(t):.1f}",
            "codes": "P0420", "lamp": "0", "fault.P0420": "Efficacité du catalyseur insuffisante (banc 1)", "via": "HTTPS", "bt": json.dumps(state),
        })
        if answer.startswith("gone"):
            # Supprimée depuis sa page : la démonstration est finie
            self.pause()
            self._ended()
            return
        # Les réglages demandés depuis Home Assistant sont appliqués, comme le ferait un téléphone
        for line in answer.split("\n")[1:]:
            if line.startswith("bt:"):
                want = json.loads(line[3:])
                self._radio = {"on": want["on"], "radio": want["radio"], "done": want["n"]}


def _book() -> dict[str, Any]:
    """Un carnet plausible : deux conducteurs, un entretien proche, une batterie en forme."""
    now = dt_util.now()
    stamp = int(now.timestamp() * 1000)
    last = now.replace(day=1) - timedelta(days=1)
    first, second = DRIVERS
    return {
        "km": 1_240,
        "months": {
            f"{last:%Y-%m}": {first: [612, 0, 0, 0, 715, 31], second: [418, 0, 0, 0, 502, 19]},
            f"{now:%Y-%m}": {first: [134, 0, 0, 0, 160, 6], second: [76, 0, 0, 0, 95, 4]},
        },
        "cares": [
            {"id": "de300000-01", "name": "Vidange", "at": stamp, "lastKm": 41_000, "everyKm": 15_000, "lastDay": f"{now - timedelta(days=200):%Y-%m-%d}", "everyMonths": 12},
            {"id": "de300000-02", "name": "Pneus", "at": stamp, "lastKm": 30_000, "everyKm": 40_000, "lastDay": ""},
        ],
        "odo": {"at": stamp, "value": 52_340},
        "trip": {"id": stamp - 90_000_000, "end": stamp - 86_400_000, "km": 23.6, "min": 31, "driver": second, "codes": ""},
        "battery": {"at": stamp, "level": "good", "text": "La batterie démarre bien et se recharge.", "rest": 12.6, "crank": 10.4, "charge": 14.1},
    }
