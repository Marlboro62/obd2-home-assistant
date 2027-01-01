"""Bluetooth de la voiture, par téléphone : ce que l'application en dit, et ce qu'on lui demande depuis Home Assistant.

L'application n'écoute pas en permanence : une demande attend son prochain envoi et y reste jointe jusqu'à ce qu'elle réponde l'avoir lue.
"""
from __future__ import annotations

from collections.abc import Callable, Iterable
import json
import time
from typing import Any

from homeassistant.core import CALLBACK_TYPE, HomeAssistant, callback
from homeassistant.helpers.device_registry import DeviceInfo
from homeassistant.helpers.dispatcher import async_dispatcher_connect, async_dispatcher_send
from homeassistant.helpers.entity import Entity
from homeassistant.helpers.entity_platform import AddEntitiesCallback
from homeassistant.helpers.event import async_call_later
from homeassistant.helpers.storage import Store
from homeassistant.util import slugify

from .const import DOMAIN, MAX_DRIVER, MAX_PHONES, SIGNAL_NEW_VEHICLE, SIGNAL_RADIO, SIGNAL_RADIO_NEW, TIMEOUT_SECONDS, VALID_PHONE

MAX_TEXT = 8_000
MAX_DEVICES = 50
NONE = "Aucun"


def _name(value: Any) -> str:
    return " ".join(value.split())[:60] if isinstance(value, str) else ""


class Radios:
    """voiture -> téléphone -> réglages, gardés après un redémarrage."""

    def __init__(self, hass: HomeAssistant) -> None:
        self._hass = hass
        self._store: Store[dict[str, dict[str, dict[str, Any]]]] = Store(hass, 1, f"{DOMAIN}.radios")
        self._data: dict[str, dict[str, dict[str, Any]]] = {}
        # Connexions du moment, jamais gardées : (voiture, téléphone) -> heure, autoradio, adaptateur
        self._live: dict[tuple[str, str], tuple[float, bool, bool]] = {}

    async def async_load(self) -> None:
        self._data = await self._store.async_load() or {}

    async def async_save(self) -> None:
        await self._store.async_save(self._data)

    async def async_remove(self) -> None:
        await self._store.async_remove()

    @callback
    def _save(self) -> None:
        self._store.async_delay_save(lambda: self._data, 30)

    @callback
    def forget(self, slug: str) -> None:
        if self._data.pop(slug, None) is not None:
            self._save()

    def phones(self, slug: str) -> Iterable[str]:
        return tuple(self._data.get(slug, {}))

    def label(self, slug: str, phone: str) -> str:
        return self._data[slug][phone]["label"] or f"téléphone {phone[:4]}"

    def versions(self, slug: str) -> tuple[str, str]:
        """Versions de l'application et de l'adaptateur ; le prénom n'est dit que si les téléphones diffèrent."""
        phones = self._data.get(slug, {})

        def text(key: str, missing: str = "") -> str:
            known = {phone: value for phone, state in phones.items() if (value := state.get(key) or missing)}
            if set(known.values()) == {missing}:
                return ""
            if len(set(known.values())) < 2:
                return next(iter(known.values()), "")
            return ", ".join(f"{value} ({self.label(slug, phone)})" for phone, value in known.items())

        # Un téléphone pas encore à jour ne dit pas sa version : il ne doit pas passer pour à jour
        return text("app", "inconnue"), text("obd_version")

    def get(self, slug: str, phone: str) -> dict[str, Any]:
        """Réglages voulus : ceux du téléphone, avec la demande en attente par-dessus."""
        known = self._data.get(slug, {}).get(phone)
        return {} if known is None else {**known, **known.get("want", {}), "waiting": "want" in known}

    def live(self, slug: str, phone: str) -> tuple[bool, bool]:
        at, radio, adapter = self._live.get((slug, phone), (0.0, False, False))
        return (radio, adapter) if at and time.monotonic() - at < TIMEOUT_SECONDS else (False, False)

    @callback
    def ask(self, slug: str, phone: str, **change: Any) -> None:
        """Demande au téléphone de changer un réglage."""
        known = self._data[slug][phone]
        want = known.get("want", {})
        # Un numéro toujours plus grand : une vieille réponse n'efface pas une demande plus récente
        number = max(int(time.time() * 1000), want.get("n", 0) + 1, known["done"] + 1)
        known["want"] = {"on": known["on"], "radio": known["radio"], **want, **change, "n": number}
        self._save()
        async_dispatcher_send(self._hass, SIGNAL_RADIO.format(slug))

    @callback
    def exchange(self, slug: str, phone: str, text: str, driver: str) -> str:
        """Note l'état de ce téléphone ; rend la ligne à ajouter à la réponse, vide s'il n'y a rien à lui demander."""
        if not VALID_PHONE.match(phone) or len(text) > MAX_TEXT:
            return ""
        try:
            raw = json.loads(text)
        except ValueError:
            return ""
        if not isinstance(raw, dict):
            return ""
        phones = self._data.get(slug, {})
        known = phones.get(phone)
        if known is None and len(phones) >= MAX_PHONES:
            return ""
        done = raw.get("done")
        fresh: dict[str, Any] = {
            "label": " ".join(driver.split())[:MAX_DRIVER],
            "on": raw.get("on") is True,
            "radio": _name(raw.get("radio")),
            "obd": _name(raw.get("obd")),
            "obd_version": _name(raw.get("obd_version")),
            "app": _name(raw.get("app")),
            "done": done if isinstance(done, int) and not isinstance(done, bool) and done >= 0 else 0,
            "list": known["list"] if known else [],
        }
        if isinstance(devices := raw.get("list"), list):
            fresh["list"] = list(dict.fromkeys(n for n in map(_name, devices[:MAX_DEVICES]) if n and n != NONE))
        want = known.get("want") if known else None
        if want and want["n"] > fresh["done"]:
            fresh["want"] = want
        self._live[slug, phone] = (time.monotonic(), raw.get("link") is True, raw.get("obd_link") is True)
        if fresh != known:
            self._data.setdefault(slug, {})[phone] = fresh
            self._save()
        if known is None:
            async_dispatcher_send(self._hass, SIGNAL_RADIO_NEW.format(slug), phone)
        async_dispatcher_send(self._hass, SIGNAL_RADIO.format(slug))
        return "\nbt:" + json.dumps(fresh["want"], ensure_ascii=False, separators=(",", ":")) if "want" in fresh else ""


@callback
def attach(hass: HomeAssistant, entry: Any, kinds: tuple[type["RadioEntity"], ...], add: AddEntitiesCallback) -> None:
    """Un jeu d'entités par téléphone relié à la voiture, créé à ses premières nouvelles."""
    radios: Radios = entry.runtime_data.radios

    @callback
    def vehicle_added(vehicle: Any) -> None:
        @callback
        def phone_added(phone: str) -> None:
            add([kind(vehicle, radios, phone) for kind in kinds])

        for phone in radios.phones(vehicle.slug):
            phone_added(phone)
        entry.async_on_unload(async_dispatcher_connect(hass, SIGNAL_RADIO_NEW.format(vehicle.slug), phone_added))

    for vehicle in entry.runtime_data.vehicles.values():
        vehicle_added(vehicle)
    entry.async_on_unload(async_dispatcher_connect(hass, SIGNAL_NEW_VEHICLE, vehicle_added))


class RadioEntity(Entity):
    """Partie commune : une voiture, un téléphone."""

    _attr_should_poll = False
    _attr_has_entity_name = True
    _domain = ""
    _kind = ""
    _title = ""

    def __init__(self, vehicle: Any, radios: Radios, phone: str) -> None:
        self._radios, self._slug, self._phone = radios, vehicle.slug, phone
        self._attr_unique_id = f"{DOMAIN}_{vehicle.slug}_{self._kind}_{phone}"
        self._attr_device_info: DeviceInfo = vehicle.device_info
        self.entity_id = f"{self._domain}.obd2ha_{vehicle.slug}_{slugify(self._title)}_{slugify(radios.label(vehicle.slug, phone))}"
        self._attr_name = f"{self._title} ({radios.label(vehicle.slug, phone)})"
        self._shown: Any = None

    @property
    def _state(self) -> dict[str, Any]:
        return self._radios.get(self._slug, self._phone)

    def _view(self) -> Any:
        """Ce qui est affiché : rien n'est réécrit s'il n'a pas changé."""
        return self._state

    async def async_added_to_hass(self) -> None:
        self.async_on_remove(async_dispatcher_connect(self.hass, SIGNAL_RADIO.format(self._slug), self._changed))

    @callback
    def _changed(self) -> None:
        if not self._state:
            return  # voiture en cours de suppression
        if (view := self._view()) != self._shown:
            self._shown = view
            self._attr_name = f"{self._title} ({self._radios.label(self._slug, self._phone)})"
            self.async_write_ha_state()


class RadioLink(RadioEntity):
    """Une connexion du moment : elle s'éteint d'elle-même sans nouvelles du téléphone."""

    _rank = 0
    _timer: Callable[[], None] | CALLBACK_TYPE | None = None

    def _on(self) -> bool:
        return self._radios.live(self._slug, self._phone)[self._rank]

    def _view(self) -> Any:
        return self._on(), self._state

    async def async_added_to_hass(self) -> None:
        await super().async_added_to_hass()
        self.async_on_remove(self._cancel)
        self._arm()

    @callback
    def _cancel(self) -> None:
        if self._timer is not None:
            self._timer()
            self._timer = None

    @callback
    def _arm(self) -> None:
        self._cancel()
        if self._on():
            self._timer = async_call_later(self.hass, TIMEOUT_SECONDS + 1, self._expired)

    @callback
    def _changed(self) -> None:
        self._arm()
        super()._changed()

    @callback
    def _expired(self, _now: object) -> None:
        self._timer = None
        self._changed()
