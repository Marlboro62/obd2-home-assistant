"""Mesures de la voiture. Noms et unités viennent de l'application."""
from __future__ import annotations

import math

from homeassistant.components.sensor import RestoreSensor, SensorDeviceClass, SensorEntity, SensorStateClass
from homeassistant.const import EntityCategory
from homeassistant.core import CALLBACK_TYPE, HomeAssistant, callback
from homeassistant.helpers import entity_registry as er
from homeassistant.helpers.dispatcher import async_dispatcher_connect
from homeassistant.helpers.entity_platform import AddEntitiesCallback
from homeassistant.helpers.event import async_call_later
from homeassistant.helpers.restore_state import RestoreEntity
from homeassistant.util import slugify

from . import Obd2haConfigEntry, Vehicle, unused_trim
from .const import (
    DOMAIN,
    DTC,
    KEY_CODES,
    KEY_GPS_SPEED,
    MAX_SENSORS,
    POSITION_KEYS,
    SIGNAL_CAMERA,
    SIGNAL_DESCRIBE,
    SIGNAL_LINK,
    SIGNAL_NEW_VEHICLE,
    SIGNAL_UPDATE,
    TIMEOUT_SECONDS,
    VALID_LINK,
    VIDEO_HOSTS,
)

UNIT_CLASS = {
    "°C": SensorDeviceClass.TEMPERATURE,
    "bar": SensorDeviceClass.PRESSURE,
    "mbar": SensorDeviceClass.PRESSURE,
    "hPa": SensorDeviceClass.PRESSURE,
    "kPa": SensorDeviceClass.PRESSURE,
    "psi": SensorDeviceClass.PRESSURE,
    "V": SensorDeviceClass.VOLTAGE,
    "mV": SensorDeviceClass.VOLTAGE,
    "A": SensorDeviceClass.CURRENT,
    "W": SensorDeviceClass.POWER,
    "kW": SensorDeviceClass.POWER,
    "km/h": SensorDeviceClass.SPEED,
    "km": SensorDeviceClass.DISTANCE,
    "s": SensorDeviceClass.DURATION,
    "min": SensorDeviceClass.DURATION,
    "L": SensorDeviceClass.VOLUME_STORAGE,
}
PRECISION = {"tr/min": 0, "km": 0, "s": 0, "min": 0, "V": 2, "bar": 2}


async def async_setup_entry(hass: HomeAssistant, entry: Obd2haConfigEntry, async_add_entities: AddEntitiesCallback) -> None:
    """Capteurs déjà connus, puis ceux que l'application fait découvrir."""
    registry = er.async_get(hass)

    @callback
    def attach(vehicle: Vehicle) -> None:
        @callback
        def add(values: dict[str, str]) -> None:
            fresh = [k for k in values if k not in vehicle.sensors][: max(0, MAX_SENSORS - len(vehicle.sensors))]
            vehicle.sensors.update(fresh)
            async_add_entities([_kind(k)(vehicle, k, *vehicle.described[k], values[k]) for k in fresh])
            if KEY_CODES in fresh:
                async_add_entities([FaultDetailSensor(vehicle)])

        vehicle.add_sensors = add
        async_add_entities([StatusSensor(vehicle), LinkSensor(vehicle), *(VideoHostSensor(vehicle, rank) for rank in (1, 2, 3))])

    for vehicle in entry.runtime_data.vehicles.values():
        prefix = f"{DOMAIN}_{vehicle.slug}_k"
        restored = []
        for reg in er.async_entries_for_config_entry(registry, entry.entry_id):
            if reg.domain == "sensor" and reg.unique_id.startswith(prefix):
                key = reg.unique_id[len(prefix) - 1 :]
                unit = reg.unit_of_measurement or ""
                vehicle.described[key] = (reg.original_name or key, unit)
                vehicle.sensors.add(key)
                restored.append(_kind(key)(vehicle, key, *vehicle.described[key], None))
        if KEY_CODES in vehicle.sensors:
            restored.append(FaultDetailSensor(vehicle))
        async_add_entities(restored)
        attach(vehicle)
    entry.async_on_unload(async_dispatcher_connect(hass, SIGNAL_NEW_VEHICLE, attach))


class StatusSensor(SensorEntity):
    """Dit si des mesures de la voiture arrivent. La position seule ne compte pas."""

    _attr_should_poll = False
    _attr_has_entity_name = True
    _attr_name = "État"
    _attr_translation_key = "status"
    _attr_device_class = SensorDeviceClass.ENUM
    _attr_options = ["waiting", "receiving"]
    _attr_native_value = "waiting"
    _attr_icon = "mdi:car-connected"
    _attr_entity_category = EntityCategory.DIAGNOSTIC

    def __init__(self, vehicle: Vehicle) -> None:
        self._slug = vehicle.slug
        self._attr_unique_id = f"{DOMAIN}_{vehicle.slug}_status"
        self._attr_device_info = vehicle.device_info
        self.entity_id = f"sensor.obd2ha_{vehicle.slug}_etat"
        self._timer: CALLBACK_TYPE | None = None

    async def async_added_to_hass(self) -> None:
        self.async_on_remove(async_dispatcher_connect(self.hass, SIGNAL_UPDATE.format(self._slug), self._update))
        self.async_on_remove(self._cancel)

    @callback
    def _cancel(self) -> None:
        if self._timer is not None:
            self._timer()
            self._timer = None

    @callback
    def _update(self, values: dict[str, str]) -> None:
        if all(ObdSensor._parse(v) is None for k, v in values.items() if k not in POSITION_KEYS and k != KEY_GPS_SPEED):
            return
        self._cancel()
        self._timer = async_call_later(self.hass, TIMEOUT_SECONDS, self._expired)
        self._set("receiving")

    @callback
    def _expired(self, _now: object) -> None:
        self._timer = None
        self._set("waiting")

    @callback
    def _set(self, value: str) -> None:
        if value != self._attr_native_value:
            self._attr_native_value = value
            self.async_write_ha_state()


class VideoHostSensor(RestoreEntity, SensorEntity):
    """Hébergeur choisi dans l'application pour les vidéos de la dashcam ; jusqu'à trois copies."""

    _attr_should_poll = False
    _attr_has_entity_name = True
    _attr_translation_key = "video_host"
    _attr_device_class = SensorDeviceClass.ENUM
    _attr_options = VIDEO_HOSTS
    _attr_entity_category = EntityCategory.DIAGNOSTIC
    _attr_icon = "mdi:cloud-outline"

    def __init__(self, vehicle: Vehicle, rank: int) -> None:
        name = ("Hébergeur vidéos", "Deuxième hébergeur vidéos", "Troisième hébergeur vidéos")[rank - 1]
        self._slug = vehicle.slug
        self._key = "host" if rank == 1 else f"host{rank}"
        self._attr_name = name
        self._attr_native_value = None if rank == 1 else "none"
        self._attr_unique_id = f"{DOMAIN}_{vehicle.slug}_{self._key}"
        self._attr_device_info = vehicle.device_info
        self.entity_id = f"sensor.obd2ha_{vehicle.slug}_{slugify(name)}"

    async def async_added_to_hass(self) -> None:
        if (last := await self.async_get_last_state()) is not None and last.state in VIDEO_HOSTS:
            self._attr_native_value = last.state
        self.async_on_remove(async_dispatcher_connect(self.hass, SIGNAL_CAMERA.format(self._slug), self._camera))

    @callback
    def _camera(self, data: dict[str, str]) -> None:
        if (host := data.get(self._key)) in VIDEO_HOSTS and host != self._attr_native_value:
            self._attr_native_value = host
            self.async_write_ha_state()


class LinkSensor(RestoreEntity, SensorEntity):
    """Chemin du dernier envoi : par un VPN, avec le nom du tunnel si l'application l'a allumé, ou directement."""

    _attr_should_poll = False
    _attr_has_entity_name = True
    _attr_name = "Connexion"
    _attr_entity_category = EntityCategory.DIAGNOSTIC

    def __init__(self, vehicle: Vehicle) -> None:
        self._slug = vehicle.slug
        self._attr_unique_id = f"{DOMAIN}_{vehicle.slug}_link"
        self._attr_device_info = vehicle.device_info
        self.entity_id = f"sensor.obd2ha_{vehicle.slug}_connexion"

    @property
    def icon(self) -> str:
        value = str(self._attr_native_value or "")
        return "mdi:vpn" if value.startswith("VPN") else "mdi:lock-open-alert" if value == "HTTP" else "mdi:lock"

    async def async_added_to_hass(self) -> None:
        if (last := await self.async_get_last_state()) is not None and VALID_LINK.match(last.state):
            self._attr_native_value = last.state
        self.async_on_remove(async_dispatcher_connect(self.hass, SIGNAL_LINK.format(self._slug), self._link))

    @callback
    def _link(self, value: str) -> None:
        if value != self._attr_native_value:
            self._attr_native_value = value
            self.async_write_ha_state()


class ObdSensor(RestoreSensor):
    """Une mesure ; garde sa dernière valeur quand la voiture est garée."""

    _attr_should_poll = False
    _attr_has_entity_name = True

    def __init__(self, vehicle: Vehicle, key: str, name: str, unit: str, value: str | None) -> None:
        self._vehicle = vehicle
        self._key = key
        self._attr_unique_id = f"{DOMAIN}_{vehicle.slug}_{key}"
        self._attr_device_info = vehicle.device_info
        self._attr_name = name
        self.entity_id = f"sensor.obd2ha_{vehicle.slug}_{slugify(name)}"
        self._attr_state_class = SensorStateClass.MEASUREMENT
        self._set_unit(unit)
        self._attr_native_value = self._parse(value)

    def _set_unit(self, unit: str) -> None:
        self._attr_native_unit_of_measurement = unit or None
        self._attr_device_class = UNIT_CLASS.get(unit)
        self._attr_suggested_display_precision = PRECISION.get(unit, 1)
        self._attr_icon = None
        if self._attr_device_class is None:
            self._attr_icon = "mdi:engine" if unit == "tr/min" else "mdi:car-info"

    @staticmethod
    def _parse(value: str | None) -> float | None:
        try:
            number = float(value)  # type: ignore[arg-type]
        except (TypeError, ValueError):
            return None
        return number if math.isfinite(number) else None

    async def async_added_to_hass(self) -> None:
        await super().async_added_to_hass()
        if self._attr_native_value is None and (last := await self.async_get_last_sensor_data()) is not None:
            if unused_trim(self._key, str(last.native_value)):
                # Capteur créé par une fausse valeur : il reviendra si une vraie arrive
                self._vehicle.sensors.discard(self._key)
                self.hass.loop.call_soon(er.async_get(self.hass).async_remove, self.entity_id)
                return
            self._attr_native_value = last.native_value
            # Le registre peut contenir l'unité d'affichage choisie par l'utilisateur
            if last.native_unit_of_measurement:
                self._set_unit(last.native_unit_of_measurement)
        self.async_on_remove(
            async_dispatcher_connect(self.hass, SIGNAL_DESCRIBE.format(self._vehicle.slug), self._describe)
        )
        self.async_on_remove(
            async_dispatcher_connect(self.hass, SIGNAL_UPDATE.format(self._vehicle.slug), self._update)
        )

    @callback
    def _describe(self, described: dict[str, tuple[str, str]]) -> None:
        """Nom ou unité changés dans l'application ; l'identifiant et un nom choisi dans Home Assistant restent."""
        name, unit = described.get(self._key, (self._attr_name, self._attr_native_unit_of_measurement or ""))
        if name == self._attr_name and unit == (self._attr_native_unit_of_measurement or ""):
            return
        if unit != (self._attr_native_unit_of_measurement or ""):
            self._set_unit(unit)
            self._attr_native_value = None  # l'ancienne valeur était dans l'ancienne unité
        self._attr_name = name
        if self.registry_entry is not None:
            er.async_get(self.hass).async_update_entity(
                self.entity_id,
                original_name=name,
                original_device_class=self._attr_device_class,
                original_icon=self._attr_icon,
                unit_of_measurement=self._attr_native_unit_of_measurement,
            )
        self.async_write_ha_state()

    @callback
    def _update(self, values: dict[str, str]) -> None:
        value = self._parse(values.get(self._key))
        if value is not None and value != self._attr_native_value:
            self._attr_native_value = value
            self.async_write_ha_state()


class FaultSensor(ObdSensor):
    """Nombre de codes défaut ; leur liste et l'état du voyant sont en attributs."""

    def _set_unit(self, unit: str) -> None:
        super()._set_unit(unit)
        self._attr_suggested_display_precision = 0
        self._attr_icon = "mdi:engine-outline"

    async def async_added_to_hass(self) -> None:
        if self._vehicle.faults is None and (last := await self.async_get_last_state()) is not None and "codes" in last.attributes:
            self._vehicle.faults = {k: last.attributes.get(k) for k in ("codes", "voyant_moteur")}
        self._attr_extra_state_attributes = dict(self._vehicle.faults or {})
        await super().async_added_to_hass()

    @callback
    def _update(self, values: dict[str, str]) -> None:
        # Un code peut en remplacer un autre sans que le nombre change
        if self._vehicle.faults is not None and self._vehicle.faults != self._attr_extra_state_attributes:
            self._attr_extra_state_attributes = dict(self._vehicle.faults)
            if (value := self._parse(values.get(self._key))) is not None:
                self._attr_native_value = value
            self.async_write_ha_state()
        super()._update(values)


class FaultDetailSensor(RestoreEntity, SensorEntity):
    """Les codes défaut en clair : « P0420 : Catalyseur… », ou « Aucun » ; un attribut par code."""

    _attr_should_poll = False
    _attr_has_entity_name = True
    _attr_name = "Détail des codes défaut"
    _attr_icon = "mdi:engine-outline"

    def __init__(self, vehicle: Vehicle) -> None:
        self._vehicle = vehicle
        self._attr_unique_id = f"{DOMAIN}_{vehicle.slug}_fault_detail"
        self._attr_device_info = vehicle.device_info
        self.entity_id = f"sensor.obd2ha_{vehicle.slug}_detail_des_codes_defaut"

    async def async_added_to_hass(self) -> None:
        if self._vehicle.meanings is None and (last := await self.async_get_last_state()) is not None and last.state not in ("unknown", "unavailable"):
            self._attr_native_value = last.state
            self._attr_extra_state_attributes = {k: v for k, v in last.attributes.items() if DTC.match(k)}
        self._read()
        self.async_on_remove(async_dispatcher_connect(self.hass, SIGNAL_UPDATE.format(self._vehicle.slug), self._update))

    def _read(self) -> bool:
        if (meanings := self._vehicle.meanings) is None:
            return False
        full = " ; ".join(f"{code} : {text}" if text else code for code, text in meanings.items())
        # Home Assistant refuse un état de plus de 255 caractères : les codes seuls, le reste est en attributs
        value = (full if len(full) <= 255 else ", ".join(meanings)[:255]) or "Aucun"
        if value == self._attr_native_value and meanings == getattr(self, "_attr_extra_state_attributes", None):
            return False
        self._attr_native_value = value
        self._attr_extra_state_attributes = dict(meanings)
        return True

    @callback
    def _update(self, _values: dict[str, str]) -> None:
        if self._read():
            self.async_write_ha_state()


def _kind(key: str) -> type[ObdSensor]:
    return FaultSensor if key == KEY_CODES else ObdSensor
