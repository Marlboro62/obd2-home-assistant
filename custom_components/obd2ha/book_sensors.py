"""Capteurs du carnet : bilan du mois, dernier trajet, batterie et prochain entretien. Créés quand il y a de quoi les remplir."""
from __future__ import annotations

from datetime import datetime
from typing import Any

from homeassistant.components.sensor import SensorDeviceClass, SensorEntity, SensorStateClass
from homeassistant.core import CALLBACK_TYPE, HomeAssistant, callback
from homeassistant.helpers.dispatcher import async_dispatcher_connect
from homeassistant.helpers.entity import Entity
from homeassistant.helpers.entity_platform import AddEntitiesCallback
from homeassistant.helpers.event import async_track_time_change
from homeassistant.util import dt as dt_util, slugify

from . import Obd2haConfigEntry, Vehicle
from .book import LEVELS, Books
from .const import DOMAIN, SIGNAL_BOOK


def _date(ms: int) -> str:
    return dt_util.as_local(datetime.fromtimestamp(ms / 1000, dt_util.UTC)).isoformat(timespec="seconds")


class BookEntity(Entity):
    """Relit le carnet à chaque envoi, et chaque nuit : le mois et les échéances changent aussi voiture garée."""

    _attr_should_poll = False
    _attr_has_entity_name = True
    _kind = ""
    _title = ""

    def __init__(self, vehicle: Vehicle, books: Books) -> None:
        self._slug = vehicle.slug
        self._books = books
        self._attr_name = self._title
        self._attr_unique_id = f"{DOMAIN}_{vehicle.slug}_book_{self._kind}"
        self._attr_device_info = vehicle.device_info

    @staticmethod
    def ready(book: dict[str, Any]) -> bool:
        """Il y a de quoi montrer quelque chose."""
        return True

    async def async_added_to_hass(self) -> None:
        self.async_on_remove(async_dispatcher_connect(self.hass, SIGNAL_BOOK.format(self._slug), self.async_write_ha_state))
        self.async_on_remove(async_track_time_change(self.hass, self._night, hour=0, minute=0, second=5))

    @callback
    def _night(self, _now: datetime) -> None:
        self.async_write_ha_state()


class _Sensor(BookEntity, SensorEntity):
    def __init__(self, vehicle: Vehicle, books: Books) -> None:
        super().__init__(vehicle, books)
        self.entity_id = f"sensor.obd2ha_{vehicle.slug}_{slugify(self._title)}"


class MonthSensor(_Sensor):
    """Kilomètres du mois, avec le détail par conducteur."""

    _kind = "month"
    _title = "Bilan du mois"
    _attr_icon = "mdi:account-group"
    _attr_device_class = SensorDeviceClass.DISTANCE
    _attr_native_unit_of_measurement = "km"
    _attr_suggested_display_precision = 0
    _unrecorded_attributes = frozenset({"mois_precedents"})

    @staticmethod
    def ready(book: dict[str, Any]) -> bool:
        return any(p["months"] for p in book.get("phones", {}).values())

    @property
    def _month(self) -> str:
        return dt_util.now().strftime("%Y-%m")

    @property
    def native_value(self) -> float:
        return round(sum(d["km"] or 0 for d in self._books.months(self._slug).get(self._month, {}).values()), 1)

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        months = self._books.months(self._slug)
        return {"mois": self._month, "conducteurs": months.pop(self._month, {}), "mois_precedents": months}


class LastTripSensor(_Sensor):
    """Distance du dernier trajet terminé, et son résumé."""

    _kind = "trip"
    _title = "Dernier trajet"
    _attr_icon = "mdi:map-marker-path"
    _attr_device_class = SensorDeviceClass.DISTANCE
    _attr_native_unit_of_measurement = "km"
    _attr_suggested_display_precision = 1

    @staticmethod
    def ready(book: dict[str, Any]) -> bool:
        return "trip" in book

    @property
    def native_value(self) -> float | None:
        trip = self._books.get(self._slug).get("trip")
        return round(trip["km"], 1) if trip else None

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        if not (t := self._books.get(self._slug).get("trip")):
            return {}
        return {"depart": _date(t["id"]), "arrivee": _date(t["end"]), "minutes": round(t["min"]), "conducteur": t["driver"] or None,
                "litres": t["l"], "cout": t["cost"], "nouveaux_codes": t["codes"]}


class BatteryHealthSensor(_Sensor):
    """Avis de l'application sur la batterie."""

    _kind = "battery"
    _title = "Santé de la batterie"
    _attr_translation_key = "battery_health"
    _attr_icon = "mdi:car-battery"
    _attr_device_class = SensorDeviceClass.ENUM
    _attr_options = list(LEVELS[1:])

    @staticmethod
    def ready(book: dict[str, Any]) -> bool:
        return "battery" in book

    @property
    def native_value(self) -> str | None:
        level = self._books.get(self._slug).get("battery", {}).get("level")
        return level if level in LEVELS[1:] else None

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        if not (b := self._books.get(self._slug).get("battery")):
            return {}
        return {"conseil": b["text"], "au_lancement": b["crank"], "moteur_tournant": b["charge"], "mesuree": _date(b["at"])}


class BatteryRestSensor(_Sensor):
    """Tension avant le démarrage, moteur arrêté depuis au moins une heure."""

    _kind = "battery_rest"
    _title = "Batterie au repos"
    _attr_device_class = SensorDeviceClass.VOLTAGE
    _attr_native_unit_of_measurement = "V"
    _attr_state_class = SensorStateClass.MEASUREMENT
    _attr_suggested_display_precision = 2

    @staticmethod
    def ready(book: dict[str, Any]) -> bool:
        return book.get("battery", {}).get("rest") is not None

    @property
    def native_value(self) -> float | None:
        return self._books.get(self._slug).get("battery", {}).get("rest")


class CareSensor(_Sensor):
    """Entretien le plus proche ; tous sont en attribut."""

    _kind = "care"
    _title = "Prochain entretien"
    _attr_icon = "mdi:wrench-clock"

    @staticmethod
    def ready(book: dict[str, Any]) -> bool:
        return bool(book.get("cares"))

    def _cares(self) -> list[dict[str, Any]]:
        return self._books.cares(self._slug, dt_util.now().date())

    @property
    def native_value(self) -> str:
        if not (cares := self._cares()):
            return "Aucun"
        c = cares[0]
        if c["a_faire"]:
            return f"{c['nom']} : à faire"
        left = [f"{c['reste_km']:,} km".replace(",", " ")] if c["reste_km"] is not None else []
        if c["reste_jours"] is not None:
            left.append(f"{c['reste_jours']} j")
        return f"{c['nom']} : dans {' ou '.join(left)}" if left else f"{c['nom']} : date ou kilométrage à indiquer"

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        odo = self._books.odometer(self._slug)
        return {"entretiens": self._cares(), "kilometrage": None if odo is None else round(odo)}


@callback
def attach(hass: HomeAssistant, entry: Obd2haConfigEntry, vehicle: Vehicle, kinds: tuple[type[BookEntity], ...], add: AddEntitiesCallback) -> None:
    """Ajoute chaque capteur la première fois que le carnet a de quoi le remplir."""
    books, left = entry.runtime_data.books, list(kinds)
    stop: list[CALLBACK_TYPE] = []

    @callback
    def look() -> None:
        if entry.runtime_data.vehicles.get(vehicle.slug) is not vehicle:
            return  # supprimée puis revenue : la nouvelle a ses propres capteurs
        ready = [k for k in left if k.ready(books.get(vehicle.slug))]
        for kind in ready:
            left.remove(kind)
        if ready:
            add([k(vehicle, books) for k in ready])
        if not left and stop:
            stop.pop()()

    stop.append(async_dispatcher_connect(hass, SIGNAL_BOOK.format(vehicle.slug), look))
    entry.async_on_unload(lambda: stop.pop()() if stop else None)
    look()


SENSORS = (MonthSensor, LastTripSensor, BatteryHealthSensor, BatteryRestSensor, CareSensor)
