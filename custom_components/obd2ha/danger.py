"""Dangers signalés depuis les voitures, partagés entre les téléphones reliés. Gardés en mémoire seulement."""
from __future__ import annotations

from collections.abc import Mapping
from dataclasses import dataclass, field
from datetime import datetime
from math import cos, hypot, radians
from typing import TYPE_CHECKING

from homeassistant.core import CALLBACK_TYPE, HomeAssistant, callback
from homeassistant.helpers.dispatcher import async_dispatcher_send
from homeassistant.helpers.event import async_call_later
from homeassistant.util import dt as dt_util

from .const import DANGER_SECONDS, MAX_DANGERS, SAME_METERS, SIGNAL_DANGERS

if TYPE_CHECKING:
    from . import Hub


@dataclass
class Danger:
    lat: float
    lon: float
    car: str
    at: datetime


@dataclass
class Dangers:
    """Liste courante. Son numéro change à chaque ajout ou retrait : l'application sait quand la relire."""

    known: dict[str, Danger] = field(default_factory=dict)
    # Part de l'heure : après un redémarrage, le numéro ne retombe pas sur un ancien
    revision: int = field(default_factory=lambda: int(dt_util.utcnow().timestamp()))
    timer: CALLBACK_TYPE | None = None

    @callback
    def cancel(self) -> None:
        if self.timer is not None:
            self.timer()
            self.timer = None

    @callback
    def changed(self, hass: HomeAssistant) -> None:
        """Retire les dangers trop vieux, prévient le capteur et se réveille au prochain qui expire."""
        self.cancel()
        now = dt_util.utcnow()
        self.known = {i: d for i, d in self.known.items() if (now - d.at).total_seconds() < DANGER_SECONDS}
        self.revision += 1
        if self.known:
            left = DANGER_SECONDS - (now - min(d.at for d in self.known.values())).total_seconds()

            @callback
            def expired(_now: object) -> None:
                self.timer = None
                self.changed(hass)

            self.timer = async_call_later(hass, left + 1, expired)
        async_dispatcher_send(hass, SIGNAL_DANGERS)


def _meters(a: Danger, b: Danger) -> float:
    return 111_195 * hypot(a.lat - b.lat, (a.lon - b.lon) * cos(radians(a.lat)))


@callback
def receive(hass: HomeAssistant, hub: Hub, name: str, data: Mapping[str, str]) -> str:
    """Ajout, retrait ou lecture de la liste ; la réponse est toujours la liste à jour."""
    from .crash import VALID_ID, _number

    dangers, action, danger_id = hub.dangers, data["dangers"], data.get("id", "")
    if action not in ("list", "add", "clear") or (action != "list" and not VALID_ID.match(danger_id)):
        return "invalid"
    if action == "add" and danger_id not in dangers.known:
        lat, lon = _number(data, "lat", -90, 90), _number(data, "lon", -180, 180)
        if lat is None or lon is None:
            return "invalid"
        new = Danger(lat, lon, name, dt_util.utcnow())
        # Même endroit : le signalement est prolongé, pas doublé
        for old in [i for i, d in dangers.known.items() if _meters(d, new) < SAME_METERS]:
            del dangers.known[old]
        while len(dangers.known) >= MAX_DANGERS:
            del dangers.known[min(dangers.known, key=lambda i: dangers.known[i].at)]
        dangers.known[danger_id] = new
        dangers.changed(hass)
    elif action == "clear" and dangers.known.pop(danger_id, None) is not None:
        dangers.changed(hass)
    now = dt_util.utcnow()
    listed = ";".join(f"{i},{d.lat:.5f},{d.lon:.5f},{max(0, DANGER_SECONDS - int((now - d.at).total_seconds()))}" for i, d in dangers.known.items())
    return f"dangers+r{dangers.revision}:{listed}"
