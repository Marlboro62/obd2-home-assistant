"""« Connectée » (l'application envoie), « En déplacement » (la voiture roule), dashcam, micro et réglages des vidéos, accident."""
from __future__ import annotations

from datetime import timedelta
import time
from typing import Any

from homeassistant.components.binary_sensor import BinarySensorDeviceClass, BinarySensorEntity
from homeassistant.const import EntityCategory
from homeassistant.core import CALLBACK_TYPE, HomeAssistant, callback
from homeassistant.helpers.dispatcher import async_dispatcher_connect
from homeassistant.helpers.entity_platform import AddEntitiesCallback
from homeassistant.helpers.event import async_call_later
from homeassistant.helpers.restore_state import RestoreEntity
from homeassistant.util import dt as dt_util, slugify

from . import Obd2haConfigEntry, Vehicle
from . import book_sensors, radio
from .book import Books
from .const import DOMAIN, KEY_GPS_SPEED, KEY_SPEED, MOVING_KMH, READING_SECONDS, SIGNAL_CAMERA, SIGNAL_CRASH, SIGNAL_NEW_VEHICLE, SIGNAL_UPDATE, TIMEOUT_SECONDS


async def async_setup_entry(hass: HomeAssistant, entry: Obd2haConfigEntry, async_add_entities: AddEntitiesCallback) -> None:
    """Sept capteurs par voiture, dès sa création."""

    @callback
    def attach(vehicle: Vehicle) -> None:
        async_add_entities([Connected(vehicle), Moving(vehicle), Dashcam(vehicle), Microphone(vehicle), Recording(vehicle), Backup(vehicle), Accident(vehicle)])
        book_sensors.attach(hass, entry, vehicle, (CareDue,), async_add_entities)

    radio.attach(hass, entry, (RadioConnected, AdapterConnected), async_add_entities)
    for vehicle in entry.runtime_data.vehicles.values():
        attach(vehicle)
    entry.async_on_unload(async_dispatcher_connect(hass, SIGNAL_NEW_VEHICLE, attach))


class CareDue(book_sensors.BookEntity, BinarySensorEntity):
    """Au moins un entretien est à faire."""

    _kind = "care_due"
    _title = "Entretien à faire"
    _attr_device_class = BinarySensorDeviceClass.PROBLEM

    def __init__(self, vehicle: Vehicle, books: Books) -> None:
        super().__init__(vehicle, books)
        self.entity_id = f"binary_sensor.obd2ha_{vehicle.slug}_{slugify(self._title)}"

    @staticmethod
    def ready(book: dict[str, Any]) -> bool:
        return bool(book.get("cares"))

    @property
    def is_on(self) -> bool:
        return any(c["a_faire"] for c in self._books.cares(self._slug, dt_util.now().date()))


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
    def _restart(self) -> None:
        self._cancel()
        self._timer = async_call_later(self.hass, TIMEOUT_SECONDS, self._expired)

    @callback
    def _update(self, values: dict[str, str]) -> None:
        if not self._active(values):
            return
        self._restart()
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

    def __init__(self, vehicle: Vehicle) -> None:
        super().__init__(vehicle)
        self._stopped_at: float | None = None

    def _active(self, values: dict[str, str]) -> bool:
        def speed(key: str) -> float | None:
            try:
                return float(values[key])
            except (KeyError, ValueError):
                return None

        # La vitesse de la voiture l'emporte : le téléphone peut s'éloigner à pied
        if (car := speed(KEY_SPEED)) is not None:
            self._stopped_at = None if car >= MOVING_KMH else time.monotonic()
            return car >= MOVING_KMH
        if self._stopped_at is not None and time.monotonic() - self._stopped_at < READING_SECONDS:
            return False
        return (speed(KEY_GPS_SPEED) or 0) >= MOVING_KMH


class Dashcam(_Timed):
    """Le téléphone filme en ce moment ; la résolution, ou la raison de l'arrêt, est en attribut."""

    _kind = "dashcam"
    _attr_name = "Dashcam"
    _attr_entity_category = EntityCategory.DIAGNOSTIC
    _attr_extra_state_attributes: dict[str, str] | None = None

    @property
    def icon(self) -> str:
        return "mdi:video" if self._attr_is_on else "mdi:video-off"

    async def async_added_to_hass(self) -> None:
        self.async_on_remove(async_dispatcher_connect(self.hass, SIGNAL_CAMERA.format(self._slug), self._camera))
        self.async_on_remove(self._cancel)

    @callback
    def _camera(self, data: dict[str, str]) -> None:
        self._show(data["cam"] == "1", {"detail": info} if (info := data.get("cam_info")) else {})

    @callback
    def _show(self, on: bool, attributes: dict[str, str]) -> None:
        if on:
            self._restart()
        else:
            self._cancel()
        if on != self._attr_is_on or attributes != (self._attr_extra_state_attributes or {}):
            self._attr_is_on, self._attr_extra_state_attributes = on, attributes
            self.async_write_ha_state()

    @callback
    def _expired(self, _now: object) -> None:
        self._show(False, {"detail": "Plus de nouvelles du téléphone"} if self._attr_extra_state_attributes else {})


class Microphone(Dashcam):
    """La dashcam enregistre aussi le son."""

    _kind = "dashcam_mic"
    _attr_name = "Micro dashcam"

    @property
    def icon(self) -> str:
        return "mdi:microphone" if self._attr_is_on else "mdi:microphone-off"

    @callback
    def _camera(self, data: dict[str, str]) -> None:
        self._show(data["cam"] == "1" and data.get("mic") == "1", {})


class _Setting(RestoreEntity, BinarySensorEntity):
    """Réglage de l'application : gardé entre deux trajets et après un redémarrage. Inconnu tant qu'elle ne l'a pas dit."""

    _attr_should_poll = False
    _attr_has_entity_name = True
    _attr_entity_category = EntityCategory.DIAGNOSTIC
    _key = ""

    def __init__(self, vehicle: Vehicle) -> None:
        self._slug = vehicle.slug
        self._attr_unique_id = f"{DOMAIN}_{vehicle.slug}_{self._key}"
        self._attr_device_info = vehicle.device_info
        self.entity_id = f"binary_sensor.obd2ha_{vehicle.slug}_{slugify(str(self._attr_name))}"

    async def async_added_to_hass(self) -> None:
        if (last := await self.async_get_last_state()) is not None and last.state in ("on", "off"):
            self._attr_is_on = last.state == "on"
        self.async_on_remove(async_dispatcher_connect(self.hass, SIGNAL_CAMERA.format(self._slug), self._camera))

    @callback
    def _camera(self, data: dict[str, str]) -> None:
        if self._key in data and (on := data[self._key] == "1") != self._attr_is_on:
            self._attr_is_on = on
            self.async_write_ha_state()


class Recording(_Setting):
    """La dashcam est activée dans l'application, qu'elle filme en ce moment ou non."""

    _key = "cam_on"
    _attr_name = "Enregistrement dashcam activé"
    _attr_icon = "mdi:record-rec"


class Backup(_Setting):
    """Les vidéos partent d'elles-mêmes après le trajet."""

    _key = "backup"
    _attr_name = "Sauvegarde vidéos activée"
    _attr_icon = "mdi:cloud-upload"


class RadioConnected(radio.RadioLink, BinarySensorEntity):
    """Le téléphone est relié à l'autoradio ou au kit mains libres de la voiture."""

    _domain, _kind, _title = "binary_sensor", "radio_link", "Bluetooth voiture connecté"
    _attr_device_class = BinarySensorDeviceClass.CONNECTIVITY
    _attr_entity_category = EntityCategory.DIAGNOSTIC
    _device = "radio"

    @property
    def is_on(self) -> bool:
        return self._on()

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        return {"appareil": self._state.get(self._device) or None}


class AdapterConnected(RadioConnected):
    """Le téléphone est relié à l'adaptateur OBD2."""

    _kind, _title, _device, _rank = "obd_link", "Adaptateur OBD2 connecté", "obd", 1


class Accident(RestoreEntity, BinarySensorEntity):
    """Accident signalé par l'application, sans réponse de la personne au volant. S'éteint sur « Je vais bien », sinon au bout d'un jour."""

    _attr_should_poll = False
    _attr_has_entity_name = True
    _attr_name = "Accident"
    _attr_device_class = BinarySensorDeviceClass.SAFETY
    _attr_is_on = False

    def __init__(self, vehicle: Vehicle) -> None:
        self._slug = vehicle.slug
        self._attr_unique_id = f"{DOMAIN}_{vehicle.slug}_accident"
        self._attr_device_info = vehicle.device_info
        self._attr_extra_state_attributes: dict[str, Any] = {}
        self.entity_id = f"binary_sensor.obd2ha_{vehicle.slug}_accident"
        self._timer: CALLBACK_TYPE | None = None

    @property
    def icon(self) -> str:
        return "mdi:car-emergency" if self._attr_is_on else "mdi:shield-car"

    async def async_added_to_hass(self) -> None:
        if (last := await self.async_get_last_state()) is not None and last.state == "on":
            self._show({k: last.attributes[k] for k in ("heure", "vitesse", "force_g", "latitude", "longitude", "essai") if k in last.attributes})
        self.async_on_remove(async_dispatcher_connect(self.hass, SIGNAL_CRASH.format(self._slug), self._crash))
        self.async_on_remove(self._cancel)

    @callback
    def _cancel(self) -> None:
        if self._timer is not None:
            self._timer()
            self._timer = None

    @callback
    def _show(self, details: dict[str, Any] | None) -> None:
        self._cancel()
        self._attr_is_on, self._attr_extra_state_attributes = False, details or {}
        if details is None or (at := dt_util.parse_datetime(str(details.get("heure", "")))) is None:
            return
        left = at + timedelta(seconds=TIMEOUT_SECONDS if details.get("essai") else 86_400) - dt_util.utcnow()
        if left.total_seconds() > 0:
            self._attr_is_on = True
            self._timer = async_call_later(self.hass, left.total_seconds(), self._expired)

    @callback
    def _crash(self, details: dict[str, Any] | None) -> None:
        self._show(details)
        self.async_write_ha_state()

    @callback
    def _expired(self, _now: object) -> None:
        self._timer = None
        self._attr_is_on = False
        self.async_write_ha_state()
