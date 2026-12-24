"""« Connectée » (l'application envoie) et « En déplacement » (la voiture roule)."""
from __future__ import annotations

from homeassistant.components.binary_sensor import BinarySensorDeviceClass, BinarySensorEntity
from homeassistant.const import EntityCategory
from homeassistant.core import CALLBACK_TYPE, HomeAssistant, callback
from homeassistant.helpers.dispatcher import async_dispatcher_connect
from homeassistant.helpers.entity_platform import AddEntitiesCallback
from homeassistant.helpers.event import async_call_later
from homeassistant.util import slugify

from . import Obd2haConfigEntry, Vehicle
from .const import DOMAIN, KEY_GPS_SPEED, KEY_SPEED, MOVING_KMH, SIGNAL_NEW_VEHICLE, SIGNAL_UPDATE, TIMEOUT_SECONDS


async def async_setup_entry(hass: HomeAssistant, entry: Obd2haConfigEntry, async_add_entities: AddEntitiesCallback) -> None:
    """Deux capteurs par voiture, dès sa création."""

    @callback
    def attach(vehicle: Vehicle) -> None:
        async_add_entities([Connected(vehicle), Moving(vehicle)])

    for vehicle in entry.runtime_data.vehicles.values():
        attach(vehicle)
    entry.async_on_unload(async_dispatcher_connect(hass, SIGNAL_NEW_VEHICLE, attach))


class _Timed(BinarySensorEntity):
    """Allumé par un envoi, éteint deux minutes après le dernier."""

    _attr_should_poll = False
    _attr_has_entity_name = True
    _attr_is_on = False
    _kind = ""

    def __init__(self, vehicle: Vehicle) -> None:
        self._slug = vehicle.slug
        self._attr_unique_id = f"{DOMAIN}_{vehicle.slug}_{self._kind}"
        self._attr_device_info = vehicle.device_info
        self.entity_id = f"binary_sensor.obd2ha_{vehicle.slug}_{slugify(str(self._attr_name))}"
        self._timer: CALLBACK_TYPE | None = None

    async def async_added_to_hass(self) -> None:
        self.async_on_remove(async_dispatcher_connect(self.hass, SIGNAL_UPDATE.format(self._slug), self._update))
        self.async_on_remove(self._cancel)

    def _active(self, values: dict[str, str]) -> bool:
        return True

    @callback
    def _cancel(self) -> None:
        if self._timer is not None:
            self._timer()
            self._timer = None

    @callback
    def _update(self, values: dict[str, str]) -> None:
        if not self._active(values):
            return
        self._cancel()
        self._timer = async_call_later(self.hass, TIMEOUT_SECONDS, self._expired)
        if not self._attr_is_on:
            self._attr_is_on = True
            self.async_write_ha_state()

    @callback
    def _expired(self, _now: object) -> None:
        self._timer = None
        self._attr_is_on = False
        self.async_write_ha_state()


class Connected(_Timed):
    """L'application envoie des données pour cette voiture."""

    _kind = "connected"
    _attr_name = "Connectée"
    _attr_device_class = BinarySensorDeviceClass.CONNECTIVITY
    _attr_entity_category = EntityCategory.DIAGNOSTIC


class Moving(_Timed):
    """La voiture roule ; un arrêt de moins de deux minutes (feu, bouchon) ne compte pas."""

    _kind = "moving"
    _attr_name = "En déplacement"
    _attr_device_class = BinarySensorDeviceClass.MOVING

    def _active(self, values: dict[str, str]) -> bool:
        for key in (KEY_GPS_SPEED, KEY_SPEED):
            try:
                if float(values[key]) >= MOVING_KMH:
                    return True
            except (KeyError, ValueError):
                continue
        return False
