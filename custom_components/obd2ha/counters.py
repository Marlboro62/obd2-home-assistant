"""Compteurs partagés entre les téléphones d'une même voiture.

Chaque téléphone envoie ce qu'il a compté lui-même et reçoit la somme des autres : un envoi perdu ou répété ne fausse rien.
"""
from __future__ import annotations

import math

from homeassistant.core import HomeAssistant, callback
from homeassistant.helpers.storage import Store

from .const import DOMAIN, MAX_PHONES, VALID_PHONE

FIELDS = 4  # km, km avec consommation connue, litres, variation du niveau en %


def _parse(text: str) -> list[float] | None:
    try:
        values = [float(part) for part in text.split(";")]
    except ValueError:
        return None
    return values if len(values) == FIELDS and all(math.isfinite(v) and abs(v) < 1e9 for v in values) else None


class Counters:
    """voiture -> téléphone -> compteurs, gardés après un redémarrage."""

    def __init__(self, hass: HomeAssistant) -> None:
        self._store: Store[dict[str, dict[str, list[float]]]] = Store(hass, 1, f"{DOMAIN}.counters")
        self._data: dict[str, dict[str, list[float]]] = {}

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
        self._store.async_delay_save(lambda: self._data, 30)

    @callback
    def exchange(self, slug: str, phone: str, own: str) -> str:
        """Note les compteurs de ce téléphone ; rend la ligne à ajouter à la réponse, vide pour une ancienne application."""
        if not VALID_PHONE.match(phone) or (values := _parse(own)) is None:
            return ""
        phones = self._data.setdefault(slug, {})
        if phone not in phones and len(phones) >= MAX_PHONES:
            return ""
        if phones.get(phone) != values:
            phones[phone] = values
            self._save()
        others = [sum(v[i] for p, v in phones.items() if p != phone) for i in range(FIELDS)]
        return "\nothers:" + ";".join(f"{v:.7f}" for v in others)
