"""Question « qui prévenir en cas d'accident ? », posée dans Paramètres."""
from __future__ import annotations

from typing import Any

from homeassistant.components.repairs import RepairsFlow
from homeassistant.core import HomeAssistant

from .crash import CONF_ALERT, CONF_TEST, phones, schema, send_test


class WhoToAlertFlow(RepairsFlow):
    """Les téléphones à cocher, et un essai si on veut."""

    def __init__(self, entry_id: str) -> None:
        self._entry_id = entry_id

    async def async_step_init(self, user_input: dict[str, Any] | None = None) -> Any:
        return await self.async_step_phones()

    async def async_step_phones(self, user_input: dict[str, Any] | None = None) -> Any:
        if (entry := self.hass.config_entries.async_get_entry(self._entry_id)) is None:
            return self.async_abort(reason="no_entry")
        if not phones(self.hass):
            return self.async_abort(reason="no_phone")
        errors: dict[str, str] = {}
        if user_input is not None:
            if chosen := user_input.get(CONF_ALERT):
                self.hass.config_entries.async_update_entry(entry, options={**entry.options, CONF_ALERT: chosen})
                if user_input.get(CONF_TEST):
                    send_test(self.hass, chosen)
                return self.async_create_entry(data={})
            errors["base"] = "nobody"
        return self.async_show_form(step_id="phones", data_schema=schema(self.hass, entry.options.get(CONF_ALERT, [])), errors=errors)


async def async_create_fix_flow(hass: HomeAssistant, issue_id: str, data: dict[str, Any] | None) -> RepairsFlow:
    return WhoToAlertFlow(str((data or {}).get("entry_id", "")))
