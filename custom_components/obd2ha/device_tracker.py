"""Position de la voiture : celle du téléphone pendant que l'application est démarrée."""
from __future__ import annotations

import math
from typing import Any

from homeassistant.components.device_tracker import SourceType, TrackerEntity
from homeassistant.core import HomeAssistant, callback
from homeassistant.helpers.dispatcher import async_dispatcher_connect
from homeassistant.helpers.entity_platform import AddEntitiesCallback
from homeassistant.helpers.restore_state import RestoreEntity

from . import Obd2haConfigEntry, Vehicle
from .const import (
    DOMAIN,
    KEY_ACCURACY,
    KEY_ALTITUDE,
    KEY_BEARING,
    KEY_LATITUDE,
    KEY_LONGITUDE,
    SIGNAL_NEW_VEHICLE,
    SIGNAL_UPDATE,
)


def _number(value: Any) -> float | None:
    try:
        number = float(value)
    except (TypeError, ValueError):
        return None
    return number if math.isfinite(number) else None


async def async_setup_entry(hass: HomeAssistant, entry: Obd2haConfigEntry, async_add_entities: AddEntitiesCallback) -> None:
    """Une position par voiture, dès sa création."""

    @callback
    def attach(vehicle: Vehicle) -> None:
        async_add_entities([VehicleTracker(vehicle)])

    for vehicle in entry.runtime_data.vehicles.values():
        attach(vehicle)
    entry.async_on_unload(async_dispatcher_connect(hass, SIGNAL_NEW_VEHICLE, attach))


class VehicleTracker(TrackerEntity, RestoreEntity):
    """Domicile, zone ou absent ; garde la dernière position (voiture garée)."""

    _attr_should_poll = False
    _attr_has_entity_name = True
    _attr_name = "Position"
    _attr_icon = "mdi:car"
    _attr_source_type = SourceType.GPS

    def __init__(self, vehicle: Vehicle) -> None:
        self._slug = vehicle.slug
        self._attr_unique_id = f"{DOMAIN}_{vehicle.slug}_tracker"
        self._attr_device_info = vehicle.device_info
        self.entity_id = f"device_tracker.obd2ha_{vehicle.slug}"
        self._place: tuple[float, float] | None = None
        self._accuracy = 0.0
        self._extra: dict[str, float] = {}

    @property
    def latitude(self) -> float | None:
        return self._place[0] if self._place else None

    @property
    def longitude(self) -> float | None:
        return self._place[1] if self._place else None

    @property
    def location_accuracy(self) -> float:
        return round(self._accuracy)

    @property
    def extra_state_attributes(self) -> dict[str, float]:
        return self._extra

    async def async_added_to_hass(self) -> None:
        await super().async_added_to_hass()
        if (state := await self.async_get_last_state()) is not None:
            self._set(state.attributes.get("latitude"), state.attributes.get("longitude"), state.attributes.get("gps_accuracy"))
        self.async_on_remove(async_dispatcher_connect(self.hass, SIGNAL_UPDATE.format(self._slug), self._update))

    def _set(self, lat: Any, lon: Any, accuracy: Any) -> bool:
        lat, lon = _number(lat), _number(lon)
        if lat is None or lon is None or (lat, lon) == (0, 0) or not (-90 <= lat <= 90 and -180 <= lon <= 180):
            return False
        self._place = (lat, lon)
        self._accuracy = max(0.0, _number(accuracy) or 0.0)
        return True

    @callback
    def _update(self, values: dict[str, str]) -> None:
        if not self._set(values.get(KEY_LATITUDE), values.get(KEY_LONGITUDE), values.get(KEY_ACCURACY)):
            return
        extra = {"altitude": _number(values.get(KEY_ALTITUDE)), "cap": _number(values.get(KEY_BEARING))}
        self._extra = {k: round(v) for k, v in extra.items() if v is not None}
        self.async_write_ha_state()
