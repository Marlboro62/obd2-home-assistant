"""« Bluetooth de la voiture » : l'autoradio choisi parmi les appareils associés au téléphone."""
from __future__ import annotations

from typing import Any

from homeassistant.components.select import SelectEntity
from homeassistant.const import EntityCategory
from homeassistant.core import HomeAssistant
from homeassistant.helpers.entity_platform import AddEntitiesCallback

from . import Obd2haConfigEntry, radio


async def async_setup_entry(hass: HomeAssistant, entry: Obd2haConfigEntry, async_add_entities: AddEntitiesCallback) -> None:
    radio.attach(hass, entry, (RadioChoice,), async_add_entities)


class RadioChoice(radio.RadioEntity, SelectEntity):
    """Appareil dont la connexion démarre l'application."""

    _domain, _kind, _title = "select", "radio_choice", "Bluetooth de la voiture"
    _attr_entity_category = EntityCategory.CONFIG
    _attr_icon = "mdi:bluetooth-settings"

    @property
    def options(self) -> list[str]:
        chosen = self._state.get("radio")
        return list(dict.fromkeys([radio.NONE, *([chosen] if chosen else []), *self._state.get("list", [])]))

    @property
    def current_option(self) -> str:
        return self._state.get("radio") or radio.NONE

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        return {"en_attente_du_telephone": self._state.get("waiting", False)}

    async def async_select_option(self, option: str) -> None:
        self._radios.ask(self._slug, self._phone, radio="" if option == radio.NONE else option)
