"""Carnet de chaque voiture : bilan par conducteur, batterie, entretien et dernier trajet.

Chaque téléphone envoie ce qu'il a compté lui-même et reçoit la somme des autres : un envoi perdu ou répété ne fausse rien.
Pour l'entretien et le kilométrage, la modification la plus récente l'emporte.
"""
from __future__ import annotations

import calendar
from datetime import date
import json
import math
import re
from typing import Any

from homeassistant.core import HomeAssistant, callback
from homeassistant.helpers.storage import Store

from .const import DOMAIN, MAX_DRIVER, MAX_PHONES, VALID_PHONE

MONTH = re.compile(r"^\d{4}-(0[1-9]|1[0-2])$")
CODE = re.compile(r"^[PCBU][0-9A-F]{4}$")
FIELDS = 6  # km, km avec consommation connue, litres, coût, minutes, trajets
MAX_BOOK = 30_000
MAX_MONTHS = 13
MAX_DRIVERS = 10
MAX_CARES = 40
LEVELS = ("unknown", "good", "watch", "weak")
SOON_KM = 1_000
SOON_DAYS = 30

type Tally = list[float]
type Months = dict[str, dict[str, Tally]]


def _number(value: Any, low: float = 0, high: float = 1e8) -> float | None:
    if isinstance(value, bool) or not isinstance(value, int | float) or not math.isfinite(value) or not low <= value <= high:
        return None
    return float(value)


def _dict(value: Any) -> dict[str, Any]:
    return value if isinstance(value, dict) else {}


def _stamp(value: Any) -> int:
    return int(_number(value, 0, 1e14) or 0)


def _months(raw: Any) -> Months:
    out: Months = {}
    for month, drivers in sorted(_dict(raw).items())[-MAX_MONTHS:]:
        if not MONTH.match(month):
            continue
        for name, tally in list(_dict(drivers).items())[:MAX_DRIVERS]:
            values = [_number(v) for v in tally] if isinstance(tally, list) else []
            if len(values) == FIELDS and None not in values and len(name) <= MAX_DRIVER:
                out.setdefault(month, {})[name] = values
    return out


def _care(raw: Any) -> dict[str, Any] | None:
    raw = _dict(raw)
    ident, name = raw.get("id"), raw.get("name")
    if not isinstance(ident, str) or not VALID_PHONE.match(ident) or not isinstance(name, str) or not 0 < len(name) <= 60:
        return None
    day = raw.get("lastDay", "")
    care = {"id": ident, "name": name, "at": _stamp(raw.get("at")), "gone": raw.get("gone") is True, "lastDay": day if _day(day) else ""}
    for key, high in (("everyKm", 1e6), ("everyMonths", 240), ("lastKm", 1e7)):
        if (value := _number(raw.get(key), 0, high)) is not None:
            care[key] = value if key == "lastKm" else int(value)
    return care


def _day(value: Any) -> date | None:
    try:
        return date.fromisoformat(value) if isinstance(value, str) else None
    except ValueError:
        return None


def _trip(raw: Any) -> dict[str, Any] | None:
    raw = _dict(raw)
    km, minutes, driver = _number(raw.get("km")), _number(raw.get("min")), raw.get("driver", "")
    if km is None or minutes is None or not isinstance(driver, str) or not (end := _stamp(raw.get("end"))):
        return None
    codes = [c for c in str(raw.get("codes", "")).split(",") if CODE.match(c)][:50]
    return {"id": _stamp(raw.get("id")), "end": end, "km": km, "min": minutes, "driver": driver[:MAX_DRIVER], "codes": codes,
            "l": _number(raw.get("l")), "cost": _number(raw.get("cost"))}


def _battery(raw: Any) -> dict[str, Any] | None:
    raw = _dict(raw)
    if not (at := _stamp(raw.get("at"))) or raw.get("level") not in LEVELS:
        return None
    return {"at": at, "level": raw["level"], "text": str(raw.get("text", ""))[:200], **{k: _number(raw.get(k), 0, 30) for k in ("rest", "crank", "charge")}}


def _add_months(day: date, months: int) -> date:
    index = day.year * 12 + day.month - 1 + months
    year, month = divmod(index, 12)
    return date(year, month + 1, min(day.day, calendar.monthrange(year, month + 1)[1]))


def _plus(into: Months, months: Months) -> None:
    for month, drivers in months.items():
        for name, tally in drivers.items():
            old = into.setdefault(month, {}).get(name, [0.0] * FIELDS)
            into[month][name] = [a + b for a, b in zip(old, tally, strict=True)]


class Books:
    """voiture -> carnet, gardé après un redémarrage."""

    def __init__(self, hass: HomeAssistant) -> None:
        self._store: Store[dict[str, dict[str, Any]]] = Store(hass, 1, f"{DOMAIN}.books")
        self._data: dict[str, dict[str, Any]] = {}

    async def async_load(self) -> None:
        self._data = await self._store.async_load() or {}

    async def async_save(self) -> None:
        await self._store.async_save(self._data)

    async def async_remove(self) -> None:
        await self._store.async_remove()

    @callback
    def forget(self, slug: str) -> None:
        if self._data.pop(slug, None) is not None:
            self._save()

    @callback
    def _save(self) -> None:
        self._store.async_delay_save(lambda: self._data, 10)

    def get(self, slug: str) -> dict[str, Any]:
        return self._data.get(slug, {})

    @callback
    def exchange(self, slug: str, phone: str, text: str) -> str:
        """Note le carnet de ce téléphone ; rend la ligne à ajouter à la réponse, vide s'il est illisible."""
        if not VALID_PHONE.match(phone) or len(text) > MAX_BOOK:
            return ""
        try:
            raw = json.loads(text)
        except ValueError:
            return ""
        if not isinstance(raw, dict) or (km := _number(raw.get("km"))) is None:
            return ""
        phones = self.get(slug).get("phones", {})
        if phone not in phones and len(phones) >= MAX_PHONES:
            return ""
        book = self._data.setdefault(slug, {"phones": {}, "cares": {}})
        # Les mois que le téléphone n'envoie plus restent ici
        kept = {**book["phones"].get(phone, {}).get("months", {}), **_months(raw.get("months"))}
        book["phones"][phone] = {"km": km, "months": kept}

        cares = raw.get("cares")
        for care in map(_care, cares[:MAX_CARES] if isinstance(cares, list) else []):
            if care and (care["id"] in book["cares"] or len(book["cares"]) < MAX_CARES) and care["at"] >= book["cares"].get(care["id"], {"at": -1})["at"]:
                book["cares"][care["id"]] = care
        odo = _dict(raw.get("odo"))
        if (value := _number(odo.get("value"), 0, 1e7)) is not None and (at := _stamp(odo.get("at"))) > book.get("odo", {}).get("at", 0):
            # Ce qu'il faut ajouter aux kilomètres de tous les téléphones pour retrouver le compteur
            book["odo"] = {"at": at, "value": value, "base": value - self._km(slug)}
        if (trip := _trip(raw.get("trip"))) and trip["end"] >= book.get("trip", {}).get("end", 0):
            book["trip"] = trip
        if (battery := _battery(raw.get("battery"))) and battery["at"] >= book.get("battery", {}).get("at", 0):
            book["battery"] = battery
        self._save()

        others = {p: v for p, v in book["phones"].items() if p != phone}
        months: Months = {}
        for v in others.values():
            _plus(months, v["months"])
        answer = {"km": sum(v["km"] for v in others.values()), "months": {m: months[m] for m in sorted(months)[-MAX_MONTHS:]}, "cares": list(book["cares"].values())}
        if "odo" in book:
            answer["odo"] = book["odo"]
        return "\nbook:" + json.dumps(answer, ensure_ascii=False, separators=(",", ":"))

    def _km(self, slug: str) -> float:
        return sum(v["km"] for v in self.get(slug).get("phones", {}).values())

    def odometer(self, slug: str) -> float | None:
        odo = self.get(slug).get("odo")
        return odo["base"] + self._km(slug) if odo else None

    def months(self, slug: str) -> dict[str, dict[str, dict[str, float | int | None]]]:
        """mois -> conducteur -> bilan, du plus récent au plus ancien."""
        total: Months = {}
        for phone in self.get(slug).get("phones", {}).values():
            _plus(total, phone["months"])

        def shown(t: Tally) -> dict[str, float | int | None]:
            km, fuel_km, litres, cost, minutes, trips = t
            return {"km": round(km, 1), "trajets": int(trips), "minutes": round(minutes), "litres": round(litres, 2) or None,
                    "consommation": round(litres / fuel_km * 100, 1) if fuel_km >= 1 and litres > 0 else None, "cout": round(cost, 2) or None}

        return {m: {name or "Sans prénom": shown(t) for name, t in sorted(total[m].items(), key=lambda i: -i[1][0])} for m in sorted(total, reverse=True)[:MAX_MONTHS]}

    def cares(self, slug: str, today: date) -> list[dict[str, Any]]:
        """Entretiens suivis, le plus proche d'abord."""
        odo, out = self.odometer(slug), []
        for c in self.get(slug).get("cares", {}).values():
            if c["gone"]:
                continue
            km = c["lastKm"] + c["everyKm"] - odo if odo is not None and c.get("everyKm") and "lastKm" in c else None
            day = _day(c["lastDay"])
            days = (_add_months(day, c["everyMonths"]) - today).days if day and c.get("everyMonths") else None
            late = (km is not None and km <= 0) or (days is not None and days <= 0)
            soon = not late and ((km is not None and km <= SOON_KM) or (days is not None and days <= SOON_DAYS))
            out.append({"nom": c["name"], "reste_km": None if km is None else round(km), "reste_jours": days, "a_faire": late, "bientot": soon})
        return sorted(out, key=lambda c: min(c["reste_km"] / 40 if c["reste_km"] is not None else 1e9, c["reste_jours"] if c["reste_jours"] is not None else 1e9))
