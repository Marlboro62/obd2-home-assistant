"""Installation en un clic : l'adresse privée est créée puis affichée, avec un QR code à scanner."""
from __future__ import annotations

from collections.abc import Mapping
from typing import Any

import voluptuous as vol

from homeassistant.config_entries import ConfigEntry, ConfigFlow, ConfigFlowResult, OptionsFlow
from homeassistant.core import HomeAssistant, callback
from homeassistant.helpers.selector import QrCodeSelector, QrCodeSelectorConfig, QrErrorCorrectionLevel

from . import new_credentials, pairing_url
from .const import DOMAIN


def pairing_form(hass: HomeAssistant, data: Mapping[str, Any]) -> dict[str, Any]:
    """QR code et texte de l'adresse. L'image est dessinée par le navigateur, sans service extérieur."""
    url = pairing_url(hass, data)
    code = QrCodeSelectorConfig(data=url, scale=5, error_correction_level=QrErrorCorrectionLevel.MEDIUM)
    return {
        "data_schema": vol.Schema({vol.Optional("qr"): QrCodeSelector(code)}),
        "description_placeholders": {"url": url},
    }


class Obd2haConfigFlow(ConfigFlow, domain=DOMAIN):
    """Une seule entrée : les voitures sont créées par l'application."""

    VERSION = 1

    def __init__(self) -> None:
        self._data: dict[str, str] = {}

    async def async_step_user(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        await self.async_set_unique_id(DOMAIN)
        self._abort_if_unique_id_configured()
        if user_input is None:
            return self.async_show_form(step_id="user", data_schema=vol.Schema({}))
        self._data = new_credentials()
        return await self.async_step_pair()

    async def async_step_pair(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        """L'adresse n'est active qu'une fois cette étape validée."""
        if user_input is None:
            return self.async_show_form(step_id="pair", **pairing_form(self.hass, self._data))
        return self.async_create_entry(title="OBD2HA", data=self._data)

    @staticmethod
    @callback
    def async_get_options_flow(config_entry: ConfigEntry) -> OptionsFlow:
        return Obd2haOptionsFlow()


class Obd2haOptionsFlow(OptionsFlow):
    """Revoir l'adresse, ou en changer si elle a fuité."""

    async def async_step_init(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        return self.async_show_menu(step_id="init", menu_options=["address", "new_address"])

    async def async_step_address(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        if user_input is None:
            return self.async_show_form(step_id="address", **pairing_form(self.hass, self.config_entry.data))
        return self.async_create_entry(data={})

    async def async_step_new_address(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        if user_input is None:
            return self.async_show_form(step_id="new_address", data_schema=vol.Schema({}))
        data = new_credentials()
        entry = self.config_entry
        # L'ancienne adresse est retirée par le déchargement, avant d'enregistrer la nouvelle
        await self.hass.config_entries.async_unload(entry.entry_id)
        self.hass.config_entries.async_update_entry(entry, data=data)
        await self.hass.config_entries.async_setup(entry.entry_id)
        return await self.async_step_address()
