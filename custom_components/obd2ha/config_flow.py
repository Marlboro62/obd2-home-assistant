"""Installation en un clic : l'adresse privée est créée puis affichée, avec un QR code à scanner."""
from __future__ import annotations

from collections.abc import Mapping
from typing import Any

import voluptuous as vol

from homeassistant.config_entries import ConfigEntry, ConfigFlow, ConfigFlowResult, OptionsFlow
from homeassistant.core import HomeAssistant, callback
from homeassistant.helpers.selector import (
    EntitySelector,
    EntitySelectorConfig,
    QrCodeSelector,
    QrCodeSelectorConfig,
    QrErrorCorrectionLevel,
)
from homeassistant.util import dt as dt_util

from . import new_credentials, pairing_url
from .const import DOMAIN, MAX_VEHICLES
from .crash import CONF_ALERT, CONF_TEST, phones, schema, send_test
from .demo import CONF_DEMO, SLUG
from .fills import CONF_ENTITY, CONF_FILLS, CONF_SINCE, EMPTY, parse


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
        return self.async_show_menu(step_id="init", menu_options=["address", "alert", "fills", "demo", "new_address"])

    async def async_step_address(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        if user_input is None:
            return self.async_show_form(step_id="address", **pairing_form(self.hass, self.config_entry.data))
        return self.async_create_entry(data=dict(self.config_entry.options))

    async def async_step_alert(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        """Qui prévenir en cas d'accident."""
        chosen = self.config_entry.options.get(CONF_ALERT, [])
        if user_input is not None:
            wanted = user_input.get(CONF_ALERT, [])
            if user_input.get(CONF_TEST):
                send_test(self.hass, wanted)
            return self.async_create_entry(data={**self.config_entry.options, CONF_ALERT: wanted})
        if not chosen and not phones(self.hass):
            return self.async_abort(reason="no_phone")
        return self.async_show_form(step_id="alert", data_schema=schema(self.hass, chosen))

    async def async_step_fills(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        """Quelle entité garde le dernier plein de chaque voiture."""
        vehicles = self.config_entry.runtime_data.vehicles
        if not vehicles:
            return self.async_abort(reason="no_vehicle")
        links = self.config_entry.options.get(CONF_FILLS, {})
        errors: dict[str, str] = {}
        if user_input is not None:
            # Une voiture absente du formulaire garde son réglage
            chosen = {slug: link for slug, link in links.items() if slug not in vehicles}
            for slug, vehicle in vehicles.items():
                if not (entity_id := user_input.get(vehicle.name)):
                    continue
                state = self.hass.states.get(entity_id)
                if state is not None and state.state not in EMPTY and parse(state.state) is None:
                    errors[vehicle.name] = "not_a_fill"
                old = links.get(slug)
                same = old is not None and old[CONF_ENTITY] == entity_id
                chosen[slug] = old if same else {CONF_ENTITY: entity_id, CONF_SINCE: dt_util.utcnow().isoformat()}
            if not errors:
                return self.async_create_entry(data={**self.config_entry.options, CONF_FILLS: chosen})
        shown = user_input if user_input is not None else {v.name: links[slug][CONF_ENTITY] for slug, v in vehicles.items() if slug in links}
        entity = EntitySelector(EntitySelectorConfig(domain=["input_text", "sensor"]))
        schema = {vol.Optional(v.name, description={"suggested_value": shown.get(v.name)}): entity for v in vehicles.values()}
        return self.async_show_form(step_id="fills", data_schema=vol.Schema(schema), errors=errors)

    async def async_step_demo(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        """Une voiture inventée, pour essayer sans téléphone ni adaptateur."""
        active = self.config_entry.options.get(CONF_DEMO, False)
        errors: dict[str, str] = {}
        if user_input is not None:
            vehicles = self.config_entry.runtime_data.vehicles
            known = vehicles.get(SLUG)
            if user_input[CONF_DEMO] and not active and (len(vehicles) >= MAX_VEHICLES if known is None else not known.demo):
                errors["base"] = "demo_refused"
            else:
                return self.async_create_entry(data={**self.config_entry.options, CONF_DEMO: user_input[CONF_DEMO]})
        return self.async_show_form(step_id="demo", data_schema=vol.Schema({vol.Required(CONF_DEMO, default=active): bool}), errors=errors)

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
