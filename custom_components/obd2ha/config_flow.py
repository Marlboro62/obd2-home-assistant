"""Installation en un clic : l'adresse privée est créée puis affichée."""
from __future__ import annotations

from collections.abc import Mapping
from typing import Any

import voluptuous as vol

from homeassistant.config_entries import ConfigEntry, ConfigFlow, ConfigFlowResult, OptionsFlow
from homeassistant.core import callback

from . import new_credentials, pairing_url
from .const import DOMAIN


class Obd2haConfigFlow(ConfigFlow, domain=DOMAIN):
    """Une seule entrée : les voitures sont créées par l'application."""

    VERSION = 1

    async def async_step_user(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        await self.async_set_unique_id(DOMAIN)
        self._abort_if_unique_id_configured()
        if user_input is None:
            return self.async_show_form(step_id="user", data_schema=vol.Schema({}))
        data = new_credentials()
        return self.async_create_entry(
            title="OBD2HA", data=data, description_placeholders={"url": pairing_url(self.hass, data)}
        )

    @staticmethod
    @callback
    def async_get_options_flow(config_entry: ConfigEntry) -> OptionsFlow:
        return Obd2haOptionsFlow()


class Obd2haOptionsFlow(OptionsFlow):
    """Revoir l'adresse, ou en changer si elle a fuité."""

    async def async_step_init(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        return self.async_show_menu(step_id="init", menu_options=["address", "new_address"])

    def _show(self, data: Mapping[str, Any]) -> ConfigFlowResult:
        return self.async_abort(reason="address", description_placeholders={"url": pairing_url(self.hass, data)})

    async def async_step_address(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        return self._show(self.config_entry.data)

    async def async_step_new_address(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        if user_input is None:
            return self.async_show_form(step_id="new_address", data_schema=vol.Schema({}))
        data = new_credentials()
        entry = self.config_entry
        # L'ancienne adresse est retirée par le déchargement, avant d'enregistrer la nouvelle
        await self.hass.config_entries.async_unload(entry.entry_id)
        self.hass.config_entries.async_update_entry(entry, data=data)
        await self.hass.config_entries.async_setup(entry.entry_id)
        return self._show(data)
