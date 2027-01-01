"""« Démarrage automatique » : l'application démarre quand le téléphone se connecte au Bluetooth de la voiture."""
from __future__ import annotations

from typing import Any

from homeassistant.components.switch import SwitchEntity
from homeassistant.const import EntityCategory
from homeassistant.core import HomeAssistant
from homeassistant.exceptions import ServiceValidationError
from homeassistant.helpers.entity_platform import AddEntitiesCallback

from . import Obd2haConfigEntry, radio


async def async_setup_entry(hass: HomeAssistant, entry: Obd2haConfigEntry, async_add_entities: AddEntitiesCallback) -> None:
    radio.attach(hass, entry, (AutoStart,), async_add_entities)


class AutoStart(radio.RadioEntity, SwitchEntity):
    """Réglage de ce téléphone pour cette voiture."""

    _domain, _kind, _title = "switch", "radio_auto", "Démarrage automatique"
    _attr_entity_category = EntityCategory.CONFIG
    _attr_icon = "mdi:car-key"

    @property
    def is_on(self) -> bool:
        return bool(self._state.get("on") and self._state.get("radio"))

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        return {"en_attente_du_telephone": self._state.get("waiting", False)}

    async def async_turn_on(self, **kwargs: Any) -> None:
        if not self._state.get("radio"):
            raise ServiceValidationError("Choisis d'abord le Bluetooth de la voiture dans la liste")
        self._radios.ask(self._slug, self._phone, on=True)

    async def async_turn_off(self, **kwargs: Any) -> None:
        self._radios.ask(self._slug, self._phone, on=False)
