"""OBD2HA : reçoit les mesures de l'application Android OBD2HA.

Une seule entrée, une seule adresse privée (webhook + clé). Un envoi sans signature valide est
refusé : seule une application associée avec la clé est écoutée. Chaque envoi porte le nom de la voiture ;
une voiture inconnue devient aussitôt un appareil, même sans aucune mesure.
"""
from __future__ import annotations

from collections.abc import Callable, Mapping
from dataclasses import dataclass, field
from datetime import datetime
import hashlib
import hmac
import logging
import secrets
import time
from typing import Any
from urllib.parse import parse_qsl

from aiohttp import web

from homeassistant.components import webhook
from homeassistant.config_entries import ConfigEntry
from homeassistant.const import CONF_WEBHOOK_ID, Platform
from homeassistant.core import HomeAssistant, callback
from homeassistant.helpers import device_registry as dr, entity_registry as er, issue_registry as ir
from homeassistant.helpers.device_registry import DeviceEntry, DeviceInfo
from homeassistant.helpers.dispatcher import async_dispatcher_send
from homeassistant.helpers.network import NoURLAvailableError, get_url
from homeassistant.loader import async_get_integration
from homeassistant.util import dt as dt_util, slugify

from .const import (
    BUILTIN,
    CAMERA_KEYS,
    CLOCK_SECONDS,
    CONF_KEY,
    DOMAIN,
    DTC,
    HEADER_NONCE,
    HEADER_SIGNATURE,
    HEADER_TIME,
    KEY_GPS_SPEED,
    MAX_DRIVER,
    MAX_NAME,
    MAX_VEHICLES,
    MODEL,
    MODEL_DEMO,
    O2_TRIMS,
    O2_UNUSED,
    POSITION_KEYS,
    READING_SECONDS,
    SHARED,
    SIGNAL_BOOK,
    SIGNAL_CAMERA,
    SIGNAL_DESCRIBE,
    SIGNAL_DRIVER,
    SIGNAL_LINK,
    SIGNAL_NEW_VEHICLE,
    SIGNAL_UPDATE,
    VALID_KEY,
    VALID_LINK,
)
from . import crash, danger
from .demo import CONF_DEMO, Demo
from .book import Books
from .counters import Counters
from .fills import pending
from .radio import Radios

_LOGGER = logging.getLogger(__name__)

PLATFORMS = [Platform.SENSOR, Platform.BINARY_SENSOR, Platform.DEVICE_TRACKER, Platform.GEO_LOCATION, Platform.SWITCH, Platform.SELECT]


@dataclass
class Vehicle:
    """Une voiture : l'identifiant vient de son nom dans l'application et ne change plus."""

    slug: str
    name: str
    demo: bool = False  # créée par la démonstration de l'application
    # clé -> (nom, unité), annoncés par l'application
    described: dict[str, tuple[str, str]] = field(default_factory=lambda: dict(BUILTIN))
    sensors: set[str] = field(default_factory=set)
    last_seen: datetime | None = None
    # Téléphone qui lit la voiture, et depuis quand
    reader: tuple[str, float] | None = None
    # Prénom réglé sur ce téléphone, vide s'il n'en a pas ; None tant qu'aucun n'a été reçu
    driver: str | None = None
    # Codes défaut et voyant, en attributs du capteur « Codes défaut »
    faults: dict[str, Any] | None = None
    # code -> signification, vide avec une application plus ancienne
    meanings: dict[str, str] | None = None
    add_sensors: Callable[[dict[str, str]], None] | None = None

    @property
    def device_info(self) -> DeviceInfo:
        return DeviceInfo(**self._device)

    @property
    def _device(self) -> dict[str, Any]:
        return dict(identifiers={(DOMAIN, self.slug)}, name=self.name, manufacturer="OBD2HA", model=MODEL_DEMO if self.demo else MODEL)

    @callback
    def register(self, hass: HomeAssistant, entry: ConfigEntry) -> None:
        """Crée l'appareil, ou met à jour son modèle."""
        dr.async_get(hass).async_get_or_create(config_entry_id=entry.entry_id, **self._device)


@dataclass
class Hub:
    """Voitures connues."""

    counters: Counters
    books: Books
    radios: Radios
    vehicles: dict[str, Vehicle] = field(default_factory=dict)
    # Envois déjà acceptés : un envoi recopié ne passe pas deux fois
    nonces: dict[str, float] = field(default_factory=dict)
    warned: bool = False
    # Accidents déjà signalés : numéro -> « alert » ou « fine »
    crashes: dict[str, str] = field(default_factory=dict)
    dangers: danger.Dangers = field(default_factory=danger.Dangers)
    version: str = ""
    demo: Demo | None = None

    @callback
    def show_versions(self, hass: HomeAssistant, entry: ConfigEntry, slug: str) -> None:
        """Application et intégration, puis adaptateur, sur la fiche de la voiture."""
        registry = dr.async_get(hass)
        devices = dr.async_entries_for_config_entry(registry, entry.entry_id)
        if (device := next((d for d in devices if (DOMAIN, slug) in d.identifiers), None)) is None:
            return
        app, adapter = self.radios.versions(slug)
        software = " · ".join([f"Appli {app}"] * bool(app) + [f"Intégration {self.version}"])
        if (device.sw_version, device.hw_version) != (software, adapter or None):
            registry.async_update_device(device.id, sw_version=software, hw_version=adapter or None)


type Obd2haConfigEntry = ConfigEntry[Hub]


def new_credentials() -> dict[str, str]:
    """Nouvelle adresse et nouvelle clé."""
    return {CONF_WEBHOOK_ID: webhook.async_generate_id(), CONF_KEY: secrets.token_urlsafe(32)}


def pairing_url(hass: HomeAssistant, data: Mapping[str, Any]) -> str:
    """Adresse à coller dans l'application. La clé, après « # », n'est jamais transmise sur le réseau."""
    hook = data[CONF_WEBHOOK_ID]
    try:
        # Adresse externe, sinon Nabu Casa : async_generate_url ignore Nabu Casa et donnerait l'adresse locale
        url = get_url(hass, allow_internal=False) + webhook.async_generate_path(hook)
    except NoURLAvailableError:
        url = webhook.async_generate_url(hass, hook)
    return f"{url}#{data[CONF_KEY]}"


def _check(hub: Hub, key: str, headers: Mapping[str, str], body: str) -> str | None:
    """None si l'envoi vient d'une application associée, sinon la raison du refus."""
    sent, nonce = headers.get(HEADER_TIME, ""), headers.get(HEADER_NONCE, "")
    expected = hmac.new(key.encode(), f"{sent}\n{nonce}\n{body}".encode(), hashlib.sha256).hexdigest()
    signature = headers.get(HEADER_SIGNATURE, "")
    if not nonce or not hmac.compare_digest(expected.encode(), signature.encode()):
        return "signature"
    now = time.time()
    if not sent.isdecimal() or abs(now - int(sent)) > CLOCK_SECONDS:
        return "clock"
    for old in [n for n, at in hub.nonces.items() if now - at > 2 * CLOCK_SECONDS]:
        del hub.nonces[old]
    if nonce in hub.nonces:
        return "duplicate"
    hub.nonces[nonce] = now
    return None


async def async_setup_entry(hass: HomeAssistant, entry: Obd2haConfigEntry) -> bool:
    """Reprend les voitures connues puis écoute l'adresse privée."""
    hub = entry.runtime_data = Hub(Counters(hass), Books(hass), Radios(hass))
    hub.version = str((await async_get_integration(hass, DOMAIN)).version)
    await hub.counters.async_load()
    await hub.books.async_load()
    await hub.radios.async_load()
    for device in dr.async_entries_for_config_entry(dr.async_get(hass), entry.entry_id):
        for domain, slug in device.identifiers:
            if domain == DOMAIN and slug != SHARED:
                hub.vehicles[slug] = Vehicle(slug, device.name or slug, device.model == MODEL_DEMO)

    await hass.config_entries.async_forward_entry_setups(entry, PLATFORMS)
    for slug in hub.vehicles:
        hub.show_versions(hass, entry, slug)

    entry.async_on_unload(entry.add_update_listener(_options_changed))
    crash.ask(hass, entry, hub)

    @callback
    def demo_ended() -> None:
        hass.config_entries.async_update_entry(entry, options={**entry.options, CONF_DEMO: False})

    hub.demo = Demo(hass, lambda data: _receive(hass, entry, data), demo_ended)
    entry.async_on_unload(hub.demo.pause)
    if entry.options.get(CONF_DEMO):
        hub.demo.start()

    async def handle(hass: HomeAssistant, _hook: str, request: web.Request) -> web.Response:
        body = await request.text()
        refused = _check(hub, entry.data[CONF_KEY], request.headers, body)
        if refused == "duplicate":
            return web.Response(text="OBD2HA duplicate")
        if refused is not None:
            if not hub.warned:
                hub.warned = True
                _LOGGER.warning("Envoi refusé (%s) : il ne vient pas d'une application associée", refused)
            return web.Response(status=403, text="OBD2HA " + refused)
        data = {key: value.strip() for key, value in parse_qsl(body, keep_blank_values=True)}
        return web.Response(text="OBD2HA " + _receive(hass, entry, data))

    webhook.async_register(hass, DOMAIN, "OBD2HA", entry.data[CONF_WEBHOOK_ID], handle, allowed_methods=["POST"])
    entry.async_on_unload(lambda: webhook.async_unregister(hass, entry.data[CONF_WEBHOOK_ID]))
    return True


async def _options_changed(hass: HomeAssistant, entry: Obd2haConfigEntry) -> None:
    crash.ask(hass, entry, entry.runtime_data)
    if (demo := entry.runtime_data.demo) is None:
        return
    if entry.options.get(CONF_DEMO):
        demo.start()
    elif demo.running:
        demo.remove()


def unused_trim(key: str, value: str) -> bool:
    """Fausse correction d'une sonde O2 qui ne sert pas à corriger le mélange."""
    try:
        return key in O2_TRIMS and float(value) == O2_UNUSED
    except ValueError:
        return False


@callback
def _forget(hub: Hub, slug: str) -> None:
    hub.vehicles.pop(slug, None)
    hub.counters.forget(slug)
    hub.books.forget(slug)
    hub.radios.forget(slug)


@callback
def _receive(hass: HomeAssistant, entry: Obd2haConfigEntry, data: dict[str, str]) -> str:
    """Traite un envoi et dit à l'application ce qui en a été fait."""
    name = data.get("profileName", "")
    if not name:
        return "ok"  # bouton « Tester la connexion »
    # slugify rend « unknown » pour un nom sans lettre ni chiffre utilisable
    slug = slugify(name)
    if len(name) > MAX_NAME or not slug or slug == "unknown":
        return "invalid"

    hub = entry.runtime_data
    if "crash" in data:
        return crash.receive(hass, entry, hub, slug, name, data)
    if data.get("dangers", "rev") != "rev":
        return danger.receive(hass, hub, name, data)
    # Démonstration : « new » la crée, « 1 » envoie ses valeurs, « delete » la retire
    demo = data.get("demo", "")
    if demo:
        known = hub.vehicles.get(slug)
        if known is not None and not known.demo:
            return "taken"  # jamais de valeurs inventées dans une vraie voiture, ni sa suppression
        if demo == "delete":
            if known is not None:
                _forget(hub, slug)
                devices = dr.async_get(hass)
                for device in dr.async_entries_for_config_entry(devices, entry.entry_id):
                    if (DOMAIN, slug) in device.identifiers:
                        devices.async_remove_device(device.id)
                crash.ask(hass, entry, hub)
            return f"deleted:{name}"
        if known is None and demo != "new":
            return "gone"  # un envoi en retard ne recrée pas une démo supprimée
    created = (vehicle := hub.vehicles.get(slug)) is None
    if vehicle is None:
        if len(hub.vehicles) >= MAX_VEHICLES:
            return "limit"
        vehicle = hub.vehicles[slug] = Vehicle(slug, name, bool(demo))
        vehicle.register(hass, entry)
        async_dispatcher_send(hass, SIGNAL_NEW_VEHICLE, vehicle)
        crash.ask(hass, entry, hub)
        _LOGGER.info("Nouvelle voiture : %s", name)
    elif vehicle.demo and not demo:
        # La démo est devenue une vraie voiture : l'application ne peut plus la retirer
        vehicle.demo = False
        vehicle.register(hass, entry)
        crash.ask(hass, entry, hub)

    described: dict[str, tuple[str, str]] = {}
    for key, value in data.items():
        if key.startswith("name.") and VALID_KEY.match(pid := key[5:]) and value:
            vehicle.described[pid] = described[pid] = (value[:100], data.get(f"unit.{pid}", "")[:20])
    if described:
        async_dispatcher_send(hass, SIGNAL_DESCRIBE.format(slug), described)

    # PID supprimés dans l'application : seulement ceux qu'elle nomme, jamais « tout ce qui manque »
    gone = [pid for key in data if key.startswith("remove.") and VALID_KEY.match(pid := key[7:])]
    registry = er.async_get(hass)
    for pid in gone:
        vehicle.described.pop(pid, None)
        vehicle.sensors.discard(pid)
        if entity_id := registry.async_get_entity_id("sensor", DOMAIN, f"{DOMAIN}_{slug}_{pid}"):
            registry.async_remove(entity_id)

    # Capteurs annoncés avant toute lecture : créés sans valeur
    wanted = {pid: "" for key in data if key.startswith("create.") and (pid := key[7:]) in vehicle.described}
    wanted = {pid: "" for pid in wanted if pid not in vehicle.sensors and pid not in POSITION_KEYS}
    if wanted and vehicle.add_sensors is not None:
        vehicle.add_sensors(wanted)

    if "codes" in data:
        codes = [code for code in data["codes"].split(",") if DTC.match(code)][:50]
        vehicle.faults = {"codes": codes, "voyant_moteur": {"1": True, "0": False}.get(data.get("lamp", ""))}
        vehicle.meanings = {code: data.get(f"fault.{code}", "")[:120] for code in codes}

    values = {key: value for key, value in data.items() if VALID_KEY.match(key) and not unused_trim(key, value)}
    missing = elsewhere = False
    phone = data.get("phone", "")
    other = vehicle.reader is not None and vehicle.reader[0] != phone and time.monotonic() - vehicle.reader[1] < READING_SECONDS
    if values:
        if any(k not in POSITION_KEYS and k != KEY_GPS_SPEED for k in values):
            vehicle.reader = (phone, time.monotonic())
            # Celui qui lit la voiture la conduit ; sans prénom, celui du téléphone précédent ne reste pas
            driver = " ".join(data.get("driver", "").split())[:MAX_DRIVER]
            if driver or vehicle.driver is not None:
                vehicle.driver = driver
                async_dispatcher_send(hass, SIGNAL_DRIVER.format(slug))
        elif other:
            # Un téléphone resté ouvert ailleurs ne déplace pas la voiture qu'un autre est en train de lire
            elsewhere, values = True, {}
    if values:
        vehicle.last_seen = dt_util.utcnow()
        new = {k: v for k, v in values.items() if k not in vehicle.sensors and k not in POSITION_KEYS}
        missing = any(k not in vehicle.described for k in new)
        ready = {k: v for k, v in new.items() if k in vehicle.described}
        if ready and vehicle.add_sensors is not None:
            vehicle.add_sensors(ready)
        async_dispatcher_send(hass, SIGNAL_UPDATE.format(slug), values)
    if "cam" in data and (vehicle.reader is None or vehicle.reader[0] == phone or not other):
        async_dispatcher_send(hass, SIGNAL_CAMERA.format(slug), {k: data[k][:100] for k in CAMERA_KEYS if k in data})
    if VALID_LINK.match(link := data.get("via", "")) and (vehicle.reader is None or vehicle.reader[0] == phone or not other):
        async_dispatcher_send(hass, SIGNAL_LINK.format(slug), link)
    # « names » : mesures reçues sans leur nom (capteur supprimé…), l'application les renvoie
    status = ["created" if created else "existing", *["demo"] * bool(demo), *["removed"] * bool(gone), *["names"] * missing, *["elsewhere"] * elsewhere]
    if "alert" in data:
        # L'application affiche s'il y a quelqu'un à prévenir en cas d'accident
        status.append("heard" if entry.options.get(crash.CONF_ALERT) else "nobody")
    if "dangers" in data:
        # L'application relit la liste des dangers quand ce numéro change
        status.append(f"r{hub.dangers.revision}")
    answer = f"{'+'.join(status)}:{vehicle.name}{hub.counters.exchange(slug, phone, data.get('own', ''))}"
    if "book" in data and (line := hub.books.exchange(slug, phone, data["book"])):
        answer += line
        async_dispatcher_send(hass, SIGNAL_BOOK.format(slug))
    if "bt" in data:
        answer += hub.radios.exchange(slug, phone, data["bt"], data.get("driver", ""))
    if created or "bt" in data:
        hub.show_versions(hass, entry, slug)
    # « fill » : dernier plein déjà reçu par l'application ; une ancienne version ne l'envoie pas
    return answer + pending(hass, entry.options, slug, data["fill"]) if "fill" in data else answer


async def async_unload_entry(hass: HomeAssistant, entry: Obd2haConfigEntry) -> bool:
    """Arrêt de l'intégration."""
    entry.runtime_data.dangers.cancel()
    await entry.runtime_data.counters.async_save()
    await entry.runtime_data.books.async_save()
    await entry.runtime_data.radios.async_save()
    return await hass.config_entries.async_unload_platforms(entry, PLATFORMS)


async def async_remove_config_entry_device(hass: HomeAssistant, entry: Obd2haConfigEntry, device: DeviceEntry) -> bool:
    """Une voiture se supprime depuis sa page ; elle reviendra si l'application l'envoie encore."""
    if (DOMAIN, SHARED) in device.identifiers:
        return False  # commun à toutes les voitures
    for domain, slug in device.identifiers:
        if domain == DOMAIN:
            _forget(entry.runtime_data, slug)
    crash.ask(hass, entry, entry.runtime_data)
    return True


async def async_remove_entry(hass: HomeAssistant, entry: Obd2haConfigEntry) -> None:
    """Intégration supprimée : les compteurs partagés aussi ; chaque téléphone garde les siens."""
    ir.async_delete_issue(hass, DOMAIN, crash.ISSUE)
    await Counters(hass).async_remove()
    await Books(hass).async_remove()
    await Radios(hass).async_remove()
