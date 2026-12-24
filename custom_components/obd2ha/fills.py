"""Pleins de carburant notés dans Home Assistant, transmis une fois à l'application.

Une entité par voiture (input_text ou sensor) garde le dernier plein en JSON :
`d` date, `f` carburant, `l` litres et, si possible, `p` prix au litre.
"""
from __future__ import annotations

from collections.abc import Mapping
from datetime import datetime
import json
import math
from typing import Any

from homeassistant.const import STATE_UNAVAILABLE, STATE_UNKNOWN
from homeassistant.core import HomeAssistant
from homeassistant.util import dt as dt_util

CONF_FILLS = "fills"
CONF_ENTITY = "entity"
CONF_SINCE = "since"
EMPTY = ("", STATE_UNKNOWN, STATE_UNAVAILABLE)


def _number(value: Any, top: float) -> float | None:
    if isinstance(value, bool) or not isinstance(value, int | float) or not math.isfinite(value):
        return None
    return float(value) if 0 < value <= top else None


def _date(value: Any) -> datetime | None:
    try:
        parsed = dt_util.parse_datetime(value) if isinstance(value, str) else None
    except ValueError:
        return None
    return parsed if parsed is None or parsed.tzinfo else parsed.replace(tzinfo=dt_util.get_default_time_zone())


def parse(state: str) -> dict[str, Any] | None:
    """Le plein écrit dans cet état, ou None."""
    try:
        data = json.loads(state)
    except ValueError:
        return None
    if not isinstance(data, dict) or _date(data.get("d")) is None or len(data["d"]) > 40:
        return None
    fuel, litres = data.get("f"), _number(data.get("l"), 300)
    if not isinstance(fuel, str) or not 0 < len(fuel) <= 20 or litres is None:
        return None
    return {"id": data["d"], "fuel": fuel, "litres": litres, "price": _number(data.get("p"), 20)}


def pending(hass: HomeAssistant, options: Mapping[str, Any], slug: str, known: str) -> str:
    """Ligne à ajouter à la réponse : le dernier plein, s'il est nouveau pour l'application."""
    link = options.get(CONF_FILLS, {}).get(slug)
    state = hass.states.get(link[CONF_ENTITY]) if link else None
    fill = parse(state.state) if state else None
    # Un plein d'avant la liaison est déjà dans le niveau indiqué
    if fill is None or fill["id"] == known or _date(fill["id"]) < dt_util.parse_datetime(link[CONF_SINCE]):
        return ""
    return "\n" + json.dumps(fill, ensure_ascii=False)
