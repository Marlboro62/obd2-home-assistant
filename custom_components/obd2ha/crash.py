"""Accident signalé par l'application : qui prévenir, le message et la question posée dans Paramètres."""
from __future__ import annotations

from collections.abc import Iterable, Mapping
import logging
import re
from typing import TYPE_CHECKING, Any, Final

import voluptuous as vol

from homeassistant.config_entries import ConfigEntry
from homeassistant.core import HomeAssistant, callback
from homeassistant.helpers import issue_registry as ir
from homeassistant.helpers.dispatcher import async_dispatcher_send
from homeassistant.helpers.selector import BooleanSelector, SelectOptionDict, SelectSelector, SelectSelectorConfig, SelectSelectorMode
from homeassistant.util import dt as dt_util, slugify

from .const import DOMAIN, SIGNAL_CRASH

if TYPE_CHECKING:
    from . import Hub

_LOGGER = logging.getLogger(__name__)

CONF_ALERT: Final = "alert"  # services de notification choisis
CONF_TEST: Final = "test"
ISSUE: Final = "who_to_alert"
PREFIX: Final = "mobile_app_"
VALID_ID: Final = re.compile(r"^[0-9a-f-]{8,40}$")
KEPT: Final = 50


def _apps(hass: HomeAssistant) -> dict[str, ConfigEntry]:
    """Applications Home Assistant reliées, par service de notification."""
    return {PREFIX + slugify(str(e.data.get("device_name", e.title))): e for e in hass.config_entries.async_entries("mobile_app")}


def phones(hass: HomeAssistant) -> dict[str, str]:
    """Téléphones et tablettes qui peuvent recevoir une notification : service -> nom."""
    apps = _apps(hass)
    found = [s for s in hass.services.async_services_for_domain("notify") if s.startswith(PREFIX)]
    return {s: apps[s].title if s in apps else s.removeprefix(PREFIX) for s in sorted(found)}


def schema(hass: HomeAssistant, chosen: Iterable[str]) -> vol.Schema:
    """Les téléphones à cocher. Un téléphone choisi mais disparu reste visible, pour pouvoir le décocher."""
    chosen = list(chosen)
    known = {s: s.removeprefix(PREFIX) for s in chosen} | phones(hass)
    options = [SelectOptionDict(value=service, label=name) for service, name in known.items()]
    return vol.Schema(
        {
            vol.Optional(CONF_ALERT, default=chosen): SelectSelector(SelectSelectorConfig(options=options, multiple=True, mode=SelectSelectorMode.LIST)),
            vol.Optional(CONF_TEST, default=False): BooleanSelector(),
        }
    )


@callback
def ask(hass: HomeAssistant, entry: ConfigEntry, hub: Hub) -> None:
    """Tant qu'il y a une vraie voiture et personne à prévenir, la question reste dans Paramètres."""
    if any(not v.demo for v in hub.vehicles.values()) and not entry.options.get(CONF_ALERT):
        ir.async_create_issue(
            hass, DOMAIN, ISSUE, data={"entry_id": entry.entry_id}, is_fixable=True, severity=ir.IssueSeverity.WARNING, translation_key=ISSUE
        )
    else:
        ir.async_delete_issue(hass, DOMAIN, ISSUE)


def _number(data: Mapping[str, str], key: str, low: float, high: float) -> float | None:
    try:
        value = float(data[key])
    except (KeyError, ValueError):
        return None
    return value if low <= value <= high else None


async def _notify(hass: HomeAssistant, service: str, payload: dict[str, Any]) -> None:
    try:
        await hass.services.async_call("notify", service, payload, blocking=True)
    except Exception as err:  # noqa: BLE001 - un téléphone injoignable ne doit pas empêcher de prévenir les autres
        _LOGGER.error("Accident : %s n'a pas pu être prévenu : %s", service, err)


@callback
def send(
    hass: HomeAssistant, services: Iterable[str], tag: str, title: str, message: str, *, loud: bool, place: tuple[float, float] | None = None, call: bool = False
) -> int:
    """Prévient chaque téléphone joignable et dit combien."""
    apps, told = _apps(hass), 0
    for service in services:
        if not hass.services.has_service("notify", service):
            _LOGGER.warning("Accident : %s n'est plus relié à Home Assistant", service)
            continue
        apple = service in apps and apps[service].data.get("manufacturer") == "Apple"
        actions = []
        if place:
            actions.append({"action": "URI", "title": "Voir sur la carte", "uri": f"https://www.google.com/maps/search/?api=1&query={place[0]},{place[1]}"})
        if call:
            actions.append({"action": "URI", "title": "Appeler le 112", "uri": "tel:112" if apple else "deep-link://tel:112"})
        data: dict[str, Any] = {"tag": tag, "ttl": 0, "priority": "high"}
        if actions:
            data["actions"] = actions
        if loud:
            # Android : son d'alarme, même en silencieux ; iPhone : notification critique
            data |= {"channel": "alarm_stream", "sticky": "true"}
            data["push"] = {"interruption-level": "critical", "sound": {"name": "default", "critical": 1, "volume": 1.0}}
        hass.async_create_task(_notify(hass, service, {"title": title, "message": message, "data": data}))
        told += 1
    return told


@callback
def send_test(hass: HomeAssistant, services: Iterable[str]) -> int:
    """Essai demandé depuis Home Assistant."""
    return send(hass, services, "obd2ha_accident_essai", "ESSAI : accident possible", "Ceci est un essai, tout va bien. OBD2HA te préviendra ainsi en cas d'accident.", loud=False)


@callback
def receive(hass: HomeAssistant, entry: ConfigEntry, hub: Hub, slug: str, name: str, data: Mapping[str, str]) -> str:
    """Accident, ou « Je vais bien ». La voiture n'a pas besoin d'être connue : prévenir passe avant tout."""
    crash_id, test = data.get("crash_id", ""), data.get("crash_test") == "1"
    if not VALID_ID.match(crash_id) or data["crash"] not in ("alert", "fine"):
        return "invalid"
    vehicle = hub.vehicles.get(slug)
    known = vehicle is not None and vehicle.demo == bool(data.get("demo"))
    services, tag, prefix = entry.options.get(CONF_ALERT, []), f"obd2ha_accident_{slug}", "ESSAI : " if test else ""

    if data["crash"] == "fine":
        # Seulement si quelqu'un a pu s'inquiéter ; après un redémarrage, l'application s'en souvient
        worried = hub.crashes.get(crash_id) == "alert" or (crash_id not in hub.crashes and data.get("crash_sent") == "1")
        hub.crashes[crash_id] = "fine"
        if known:
            async_dispatcher_send(hass, SIGNAL_CRASH.format(slug), None)
        told = send(hass, services, tag, f"{prefix}{name} : tout va bien", "Fausse alerte : la personne au volant a répondu qu'elle va bien.", loud=False) if worried else 0
        return f"{'crash+told' if told else 'crash'}:{name}"

    if (state := hub.crashes.get(crash_id)) is not None:
        return f"{'crash+told' if state == 'alert' else 'crash'}:{name}"  # déjà traité : la réponse s'était perdue

    now = dt_util.utcnow()
    at = _number(data, "crash_at", now.timestamp() - 86_400, now.timestamp())
    when = dt_util.utc_from_timestamp(at) if at is not None else now
    speed, force = _number(data, "crash_speed", 0, 400), _number(data, "crash_g", 0, 1000)
    lat, lon = _number(data, "crash_lat", -90, 90), _number(data, "crash_lon", -180, 180)
    place = (lat, lon) if lat is not None and lon is not None else None

    if known:
        details = {"heure": when.isoformat(), "vitesse": speed, "force_g": force, "latitude": lat, "longitude": lon, "essai": test}
        async_dispatcher_send(hass, SIGNAL_CRASH.format(slug), {k: v for k, v in details.items() if v is not None})
    text = f"Choc détecté à {dt_util.as_local(when):%H:%M}" + (f", à environ {speed:.0f} km/h" if speed else "") + ". La personne au volant n'a pas répondu."
    if place is None:
        text += " Position inconnue."
    if test:
        text = "Ceci est un essai, tout va bien. " + text
    told = send(hass, services, tag, f"{prefix}🚨 Accident possible : {name}", text, loud=not test, place=place, call=not test)
    if not told:
        return f"crash:{name}"  # personne : l'application réessaie, un téléphone peut être en train de se relier
    hub.crashes[crash_id] = "alert"
    while len(hub.crashes) > KEPT:
        del hub.crashes[next(iter(hub.crashes))]
    return f"crash+told:{name}"
