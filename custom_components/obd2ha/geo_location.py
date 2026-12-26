"""Dangers signalés sur la carte : un point par danger, retiré dès qu'il expire ou qu'il n'y a plus rien."""
from __future__ import annotations

from homeassistant.components.geo_location import GeolocationEvent
from homeassistant.const import ATTR_LATITUDE, ATTR_LONGITUDE, UnitOfLength
from homeassistant.core import HomeAssistant, callback
from homeassistant.helpers.dispatcher import async_dispatcher_connect
from homeassistant.helpers.entity_platform import AddEntitiesCallback
from homeassistant.util import slugify
from homeassistant.util.location import distance

from . import Obd2haConfigEntry
from .const import DOMAIN, SIGNAL_DANGERS
from .danger import Danger


async def async_setup_entry(hass: HomeAssistant, entry: Obd2haConfigEntry, async_add_entities: AddEntitiesCallback) -> None:
    """Suit la liste des dangers."""
    dangers = entry.runtime_data.dangers
    shown: dict[str, DangerPoint] = {}

    @callback
    def follow() -> None:
        for gone in shown.keys() - dangers.known.keys():
            hass.async_create_task(shown.pop(gone).async_remove(force_remove=True))
        if new := {i: DangerPoint(i, d) for i, d in dangers.known.items() if i not in shown}:
            shown.update(new)
            async_add_entities(new.values())

    follow()
    entry.async_on_unload(async_dispatcher_connect(hass, SIGNAL_DANGERS, follow))


class DangerPoint(GeolocationEvent):
    """Un danger. Son état est la distance à la maison ; sans identifiant unique, il ne laisse aucune trace."""

    _attr_should_poll = False
    _attr_icon = "mdi:alert-octagon"
    _attr_source = DOMAIN
    _attr_unit_of_measurement = UnitOfLength.KILOMETERS
    # L'historique ne garde pas les positions
    _unrecorded_attributes = frozenset({ATTR_LATITUDE, ATTR_LONGITUDE})

    def __init__(self, danger_id: str, danger: Danger) -> None:
        self._danger = danger
        self._attr_name = f"Danger signalé par {danger.car}"
        self._attr_latitude, self._attr_longitude = danger.lat, danger.lon
        self._attr_extra_state_attributes = {"heure": danger.at.isoformat()}
        self.entity_id = f"geo_location.{DOMAIN}_danger_{slugify(danger_id)}"

    async def async_added_to_hass(self) -> None:
        home = self.hass.config
        if (meters := distance(home.latitude, home.longitude, self._danger.lat, self._danger.lon)) is not None:
            self._attr_distance = round(meters / 1000, 1)
