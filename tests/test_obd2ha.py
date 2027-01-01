"""Intégration OBD2HA : création des voitures, mesures, position, redémarrage."""
from __future__ import annotations

from datetime import timedelta
import hashlib
import hmac
import json
from pathlib import Path
import sys
import time
from types import SimpleNamespace
from unittest.mock import patch
import uuid
from urllib.parse import urlencode

import pytest
from homeassistant.data_entry_flow import FlowResultType
from homeassistant.helpers import device_registry as dr, entity_registry as er, issue_registry as ir
from homeassistant.setup import async_setup_component
from homeassistant.util import dt as dt_util
from pytest_homeassistant.common import MockConfigEntry, async_fire_time_changed, async_mock_service

from custom_components.obd2ha import async_remove_config_entry_device, pairing_url
from custom_components.obd2ha.const import DOMAIN

HOOK = "0123456789abcdef"
ENVOIS = Path(__file__).parent.parent / "app/build/envois.json"
KEY = "cle-de-test-0123456789-0123456789-abcdef"
FORM = {"Content-Type": "application/x-www-form-urlencoded"}


def signed(body: str, key: str = KEY, at: float | None = None) -> dict[str, str]:
    sent, nonce = str(int(at or time.time())), uuid.uuid4().hex
    mac = hmac.new(key.encode(), f"{sent}\n{nonce}\n{body}".encode(), hashlib.sha256).hexdigest()
    return {**FORM, "X-OBD2HA-Time": sent, "X-OBD2HA-Nonce": nonce, "X-OBD2HA-Signature": mac}


@pytest.fixture
async def entry(hass):
    hass.config.latitude, hass.config.longitude = 49.4, 2.2
    e = MockConfigEntry(domain=DOMAIN, unique_id=DOMAIN, title="OBD2HA", data={"webhook_id": HOOK, "key": KEY})
    e.add_to_hass(hass)
    assert await hass.config_entries.async_setup(e.entry_id)
    await hass.async_block_till_done()
    return e


@pytest.fixture
async def post(hass, entry, hass_client_no_auth):
    client = await hass_client_no_auth()

    async def _post(form=(), hook=HOOK, **data):
        r = await client.post(f"/api/webhook/{hook}", data=(body := urlencode([*map(tuple, form), *data.items()])), headers=signed(body))
        assert r.status == 200
        text = await r.text()
        await hass.async_block_till_done()
        return text

    return _post


def devices(hass, entry):
    return sorted(d.name for d in dr.async_entries_for_config_entry(dr.async_get(hass), entry.entry_id) if (DOMAIN, "+dangers") not in d.identifiers)


def qr(result) -> str:
    return result["data_schema"].schema["qr"].config["data"]


async def test_install_and_addresses(hass) -> None:
    await hass.config.async_update(external_url="https://ha.exemple.fr")
    r = await hass.config_entries.flow.async_init(DOMAIN, context={"source": "user"})
    assert r["type"] is FlowResultType.FORM
    r = await hass.config_entries.flow.async_configure(r["flow_id"], {})
    assert r["step_id"] == "pair"
    shown = r["description_placeholders"]["url"]
    assert qr(r) == shown
    r = await hass.config_entries.flow.async_configure(r["flow_id"], {})
    assert r["type"] is FlowResultType.CREATE_ENTRY
    await hass.async_block_till_done()
    e = r["result"]
    first = e.data["webhook_id"]
    assert shown == f"https://ha.exemple.fr/api/webhook/{first}#{e.data['key']}"
    old_key = e.data["key"]
    assert len(old_key) >= 40
    r = await hass.config_entries.flow.async_init(DOMAIN, context={"source": "user"})
    assert r["type"] is FlowResultType.ABORT
    o = await hass.config_entries.options.async_init(e.entry_id)
    o = await hass.config_entries.options.async_configure(o["flow_id"], {"next_step_id": "address"})
    assert qr(o) == o["description_placeholders"]["url"] == shown
    o = await hass.config_entries.options.async_configure(o["flow_id"], {})
    assert o["type"] is FlowResultType.CREATE_ENTRY and e.data["webhook_id"] == first
    o = await hass.config_entries.options.async_init(e.entry_id)
    o = await hass.config_entries.options.async_configure(o["flow_id"], {"next_step_id": "new_address"})
    o = await hass.config_entries.options.async_configure(o["flow_id"], {})
    second = e.data["webhook_id"]
    assert e.data["key"] != old_key
    assert second != first and second in qr(o)
    await hass.config_entries.options.async_configure(o["flow_id"], {})
    assert e.data["webhook_id"] == second
    assert set(hass.data["webhook"]) == {second}


async def test_address_away_from_home(hass, entry) -> None:
    """Adresse externe d'abord, puis Nabu Casa, et l'adresse locale en dernier."""
    tail = f"/api/webhook/{entry.data['webhook_id']}#{entry.data['key']}"
    await hass.config.async_update(internal_url="http://192.168.1.10:8123", external_url=None)
    assert pairing_url(hass, entry.data) == "http://192.168.1.10:8123" + tail
    hass.config.components.add("cloud")
    # Le vrai module demande des bibliothèques absentes des tests ; get_url n'y prend que ces deux noms
    cloud = SimpleNamespace(CloudNotAvailable=RuntimeError, async_remote_ui_urls=lambda _hass: ["https://abc.ui.nabu.casa"])
    with patch.dict(sys.modules, {"homeassistant.components.cloud": cloud}):
        assert pairing_url(hass, entry.data) == "https://abc.ui.nabu.casa" + tail
        await hass.config.async_update(external_url="https://ha.exemple.fr")
        assert pairing_url(hass, entry.data) == "https://ha.exemple.fr" + tail


async def test_vehicle_without_any_value(hass, entry, post) -> None:
    assert await post() == "OBD2HA ok"
    assert devices(hass, entry) == []
    assert await post(profileName="Citroën C3") == "OBD2HA created:Citroën C3"
    assert await post(profileName="Citroën C3") == "OBD2HA existing:Citroën C3"
    assert devices(hass, entry) == ["Citroën C3"]
    assert hass.states.get("device_tracker.obd2ha_citroen_c3").state == "unknown"
    assert hass.states.get("binary_sensor.obd2ha_citroen_c3_connectee").state == "off"
    assert await post(profileName="Fiat", hook="inconnu000000") == ""


async def test_only_the_paired_app(hass, entry, hass_client_no_auth) -> None:
    """Torque ou une autre application : refusé, rien n'est créé."""
    client = await hass_client_no_auth()
    torque = urlencode({"v": "8", "session": "1", "id": "x", "profileName": "Fiat", "kff1006": "49.4", "kff1005": "2.2", "kc": "800"})
    good = signed(torque)

    async def refused(body, headers, reason="signature"):
        r = await client.post(f"/api/webhook/{HOOK}", data=body, headers=headers)
        assert (r.status, await r.text()) == (403, f"OBD2HA {reason}")

    await refused(torque, FORM)  # Torque connaît l'adresse, pas la clé
    await refused(torque, signed(torque, key="autre-cle"))
    await refused(torque + "&kd=90", good)  # contenu modifié
    await refused(torque, {**good, "X-OBD2HA-Time": "1"})
    await refused(torque, {**good, "X-OBD2HA-Nonce": ""})
    await refused(torque, {**good, "X-OBD2HA-Signature": "é"})
    await refused(torque, signed(torque, at=time.time() - 700), "clock")
    r = await client.get(f"/api/webhook/{HOOK}?{torque}")  # Torque envoie en GET
    assert not (await r.text()).startswith("OBD2HA")
    await hass.async_block_till_done()
    assert devices(hass, entry) == []
    # Un envoi valable recopié n'est pas traité deux fois
    for answer in ("OBD2HA created+names:Fiat", "OBD2HA duplicate"):
        r = await client.post(f"/api/webhook/{HOOK}", data=torque, headers=good)
        assert await r.text() == answer


async def test_signature_made_by_the_app(hass, entry, hass_client_no_auth) -> None:
    """Signature calculée par le code Kotlin de l'application."""
    if not ENVOIS.exists():
        pytest.skip("lancer d'abord ./gradlew :app:testDebugUnitTest")
    s = json.loads(ENVOIS.read_text(encoding="utf-8"))["signed"]
    client = await hass_client_no_auth()
    with patch("custom_components.obd2ha.time.time", return_value=int(s["headers"]["X-OBD2HA-Time"]) + 5):
        r = await client.post(f"/api/webhook/{HOOK}", data=s["body"], headers={**FORM, **s["headers"]})
    assert await r.text() == "OBD2HA created:Citroën C3"


async def test_refused(hass, entry, post) -> None:
    for name in ("x" * 61, "???"):
        assert await post(profileName=name) == "OBD2HA invalid"
    for i in range(20):
        await post(profileName=f"V{i}")
    assert await post(profileName="Encore") == "OBD2HA limit"


async def test_presence_and_moving(hass, entry, post) -> None:
    await post(profileName="Volvo")
    await post(profileName="Fiat", kff1006="49.4", kff1005="2.2", kff1239="8", kff1001="1.2")
    t = hass.states.get("device_tracker.obd2ha_fiat")
    assert t.state == "home" and t.attributes["gps_accuracy"] == 8
    assert hass.states.get("binary_sensor.obd2ha_fiat_connectee").state == "on"
    assert hass.states.get("binary_sensor.obd2ha_fiat_en_deplacement").state == "off"
    await post(profileName="Fiat", kff1006="49.6", kff1005="2.2", kff1001="50")
    assert hass.states.get("device_tracker.obd2ha_fiat").state == "not_home"
    assert hass.states.get("binary_sensor.obd2ha_fiat_en_deplacement").state == "on"
    assert float(hass.states.get("sensor.obd2ha_fiat_vitesse_gps").state) == 50
    assert hass.states.get("device_tracker.obd2ha_volvo").state == "unknown"
    await post(profileName="Fiat", kff1006="0", kff1005="0", kff1001="0")
    assert hass.states.get("device_tracker.obd2ha_fiat").state == "not_home"
    async_fire_time_changed(hass, dt_util.utcnow() + timedelta(seconds=125))
    await hass.async_block_till_done()
    assert hass.states.get("binary_sensor.obd2ha_fiat_en_deplacement").state == "off"
    assert hass.states.get("binary_sensor.obd2ha_fiat_connectee").state == "off"


async def test_rename_and_remove(hass, entry, post) -> None:
    """PID renommé, changé d'unité ou supprimé dans l'application."""
    pid = {"name.k2176_pavg": "Pneu AVG", "unit.k2176_pavg": "bar", "name.k2176_pavd": "Pneu AVD", "unit.k2176_pavd": "bar"}
    for car in ("Fiat", "Volvo"):
        await post(profileName=car, **pid)
        await post(profileName=car, k2176_pavg="2.4", k2176_pavd="2.5")
    avg, avd = "sensor.obd2ha_fiat_pneu_avg", "sensor.obd2ha_fiat_pneu_avd"
    assert await post(profileName="Fiat", **{"name.k2176_pavg": "Avant gauche", "unit.k2176_pavg": "bar"}) == "OBD2HA existing:Fiat"
    s = hass.states.get(avg)
    assert s.attributes["friendly_name"] == "Fiat Avant gauche" and float(s.state) == 2.4
    assert await post(profileName="Fiat", **{"name.k2176_pavg": "Avant gauche", "unit.k2176_pavg": "psi"}) == "OBD2HA existing:Fiat"
    assert hass.states.get(avg).state == "unknown"
    await post(profileName="Fiat", k2176_pavg="35")
    assert float(hass.states.get(avg).state) == 35 and hass.states.get(avg).attributes["unit_of_measurement"] == "psi"

    assert await post(profileName="Fiat", **{"remove.k2176_pavd": "1", "remove.kff1001": "", "remove.x": "1"}) == "OBD2HA existing+removed:Fiat"
    assert hass.states.get(avd) is None and er.async_get(hass).async_get(avd) is None
    assert float(hass.states.get("sensor.obd2ha_volvo_pneu_avd").state) == 2.5
    # Une mesure encore en route sans son nom ne le recrée pas
    assert await post(profileName="Fiat", k2176_pavd="2.6") == "OBD2HA existing+names:Fiat"
    assert hass.states.get(avd) is None

    assert await hass.config_entries.async_reload(entry.entry_id)
    await hass.async_block_till_done()
    s = hass.states.get(avg)
    assert s.attributes["friendly_name"] == "Fiat Avant gauche" and s.attributes["unit_of_measurement"] == "psi"
    assert hass.states.get(avd) is None
    # Remis dans l'application : il revient
    await post(profileName="Fiat", k2176_pavd="2.6", **pid)
    assert float(hass.states.get(avd).state) == 2.6


async def test_real_payload_and_restart(hass, entry, post) -> None:
    """Envois produits par les tests de l'application (app/build/envois.json)."""
    if not ENVOIS.exists():
        pytest.skip("lancer d'abord ./gradlew :app:testDebugUnitTest")
    sent = json.loads(ENVOIS.read_text(encoding="utf-8"))
    names, values = sent["names"], sent["values"]
    assert await post(values) == "OBD2HA created+names:Fiat"
    assert await post(names) == "OBD2HA existing:Fiat"
    assert await post(values) == "OBD2HA existing:Fiat"

    # Le fichier de la version complète contient aussi des PID constructeur
    full = "name.k222006_odo" in dict(names)

    def check():
        s = hass.states.get("sensor.obd2ha_fiat_temperature_du_liquide_de_refroidissement")
        assert float(s.state) == 89 and s.attributes["unit_of_measurement"] == "°C"
        assert hass.states.get("sensor.obd2ha_fiat_regime_moteur").attributes["unit_of_measurement"] == "tr/min"
        assert hass.states.get("sensor.obd2ha_fiat_tension_adaptateur_obd").state == "14.1"
        if full:
            s = hass.states.get("sensor.obd2ha_fiat_kilometrage_total")
            assert float(s.state) == 182254 and s.attributes["unit_of_measurement"] == "km"
            assert float(hass.states.get("sensor.obd2ha_fiat_pression_pneu_avg").state) == pytest.approx(2.39025)
            assert float(hass.states.get("sensor.obd2ha_fiat_pression_pneu_ard").state) == pytest.approx(2.406)
            assert hass.states.get("sensor.obd2ha_fiat_jauge_l").attributes["unit_of_measurement"] == "L"

    check()
    sensors = [e.entity_id for e in er.async_entries_for_config_entry(er.async_get(hass), entry.entry_id)]
    assert not [e for e in sensors if e[-2:] in ("_2", "_3")]
    assert await hass.config_entries.async_reload(entry.entry_id)
    await hass.async_block_till_done()
    assert await post(values) == "OBD2HA existing:Fiat"
    check()
    # Voiture supprimée dans Home Assistant : elle revient avec le prochain envoi
    reg = dr.async_get(hass)
    [device] = [d for d in dr.async_entries_for_config_entry(reg, entry.entry_id) if (DOMAIN, "+dangers") not in d.identifiers]
    assert await async_remove_config_entry_device(hass, entry, device)
    reg.async_remove_device(device.id)
    await hass.async_block_till_done()
    assert await post(values) == "OBD2HA created+names:Fiat"


async def test_fills(hass, entry, post) -> None:
    """Un plein noté après la liaison est transmis une seule fois, à la bonne voiture."""
    async def options(step, answer=None):
        o = await hass.config_entries.options.async_init(entry.entry_id)
        o = await hass.config_entries.options.async_configure(o["flow_id"], {"next_step_id": step})
        return o if answer is None else await hass.config_entries.options.async_configure(o["flow_id"], answer)

    def note(car, at, **more):
        hass.states.async_set(f"input_text.{car}", json.dumps({"d": at.isoformat(timespec="minutes"), "f": "SP95", "l": 15.0, "p": 1.909, "km": 1, **more}))

    async def ask(car, known=""):
        first, _, fill = (await post(profileName=car, fill=known)).partition("\n")
        assert first == f"OBD2HA existing:{car}"
        return json.loads(fill) if fill else None

    assert (await options("fills"))["reason"] == "no_vehicle"
    await post(profileName="Fiat")
    await post(profileName="Volvo")
    now = dt_util.now()
    note("kangoo", now - timedelta(days=1))
    hass.states.async_set("input_text.autre", "bonjour")
    assert (await options("fills", {"Volvo": "input_text.autre"}))["errors"] == {"Volvo": "not_a_fill"}
    assert (await options("fills", {"Volvo": "input_text.kangoo"}))["type"] is FlowResultType.CREATE_ENTRY
    assert await ask("Volvo") is None  # plein d'avant la liaison

    note("kangoo", at := now + timedelta(minutes=5))
    fill = await ask("Volvo")
    assert fill == {"id": at.isoformat(timespec="minutes"), "fuel": "SP95", "litres": 15.0, "price": 1.909}
    assert await ask("Volvo", fill["id"]) is None
    assert await ask("Fiat") is None
    # Une ancienne application ne demande rien et ne reçoit rien de plus
    assert await post(profileName="Volvo") == "OBD2HA existing:Volvo"
    # Revoir le QR code ou valider à nouveau ne perd pas la liaison
    linked = dict(entry.options)
    await options("address", {})
    await options("fills", {"Volvo": "input_text.kangoo"})
    assert entry.options == linked
    for bad in ({"l": -1}, {"l": True}, {"f": ""}, {"d": "hier"}, {"d": "2026-13-45T10:00"}, {"d": 5}):
        note("kangoo", at, **bad)
        assert await ask("Volvo") is None
    note("kangoo", at, p=None)
    assert (await ask("Volvo"))["price"] is None
    await options("fills", {})
    assert await ask("Volvo") is None


async def test_digits(hass, entry, post) -> None:
    """Un rapport engagé s'affiche 3 et non 3,0, un régime sans virgule ; l'ancien réglage d'une décimale disparaît."""
    from homeassistant.helpers import entity_registry as er

    units = {"kgear": ("Rapport engage", ""), "kraw": ("Remplissage", ""), "krpm": ("Regime", "rpm"), "ktyre": ("Pneu", "bar"), "ktrip": ("Distance du trajet", "km"), "kodo": ("Kilometrage", "km")}
    names = {f"{k}.{key}": v[i] for key, v in units.items() for i, k in enumerate(("name", "unit"))}
    await post(profileName="Fiat", **names, kgear="3.0", kraw="0.2109", krpm="780.5", ktyre="2.29", ktrip="3.42", kodo="182257.0")
    await hass.async_block_till_done()
    registry = er.async_get(hass)
    def digits(name): return (registry.async_get(f"sensor.obd2ha_fiat_{name}").options.get("sensor") or {}).get("suggested_display_precision")
    assert hass.states.get("sensor.obd2ha_fiat_rapport_engage").state == "3"
    assert hass.states.get("sensor.obd2ha_fiat_remplissage").state == "0.2109"
    assert [digits(n) for n in ("rapport_engage", "regime", "pneu", "distance_du_trajet", "kilometrage")] == [None, 0, 2, 1, 0]
    registry.async_update_entity_options("sensor.obd2ha_fiat_rapport_engage", "sensor", {"suggested_display_precision": 1})
    assert await hass.config_entries.async_reload(entry.entry_id)
    await hass.async_block_till_done()
    assert digits("rapport_engage") is None and hass.states.get("sensor.obd2ha_fiat_rapport_engage").state == "3"
    await post(profileName="Fiat", kgear="4.0")
    assert hass.states.get("sensor.obd2ha_fiat_rapport_engage").state == "4"


async def test_cruise_not_set(hass, entry, post) -> None:
    """Régulateur sans vitesse : l'ancienne valeur s'efface ; une valeur invalide, elle, ne change rien."""
    cruise = "sensor.obd2ha_fiat_consigne_regulateur"
    await post(profileName="Fiat", **{"name.k222035": "Consigne regulateur", "unit.k222035": "km/h"}, k222035="90.0")
    await hass.async_block_till_done()
    assert float(hass.states.get(cruise).state) == 90
    await post(profileName="Fiat", kd="50", k222035="NaN")
    assert float(hass.states.get(cruise).state) == 90
    await post(profileName="Fiat", kd="50", k222035="unset")
    assert hass.states.get(cruise).state == "unknown"
    await post(profileName="Fiat", k222035="110.0")
    assert float(hass.states.get(cruise).state) == 110


async def test_sensors_before_any_value(hass, entry, post) -> None:
    """Capteurs créés au lancement, sans valeur, puis remplis ; ils survivent à un redémarrage."""
    names = {"name.k2176_p_avg": "Pneu AVG", "unit.k2176_p_avg": "bar", "name.k222006_km": "Km", "unit.k222006_km": "km"}
    create = {"create.k2176_p_avg": "1", "create.kinconnu": "1", "create.kff1006": "1"}
    assert await post(profileName="Fiat", **names, **create) == "OBD2HA created:Fiat"
    tyre = "sensor.obd2ha_fiat_pneu_avg"
    status = "sensor.obd2ha_fiat_etat"
    await post(profileName="Fiat", kff1006="49.4", kff1005="2.2", kff1001="0", k2176_p_avg="NaN")
    assert hass.states.get(status).state == "waiting"  # position seule
    state = hass.states.get(tyre)
    assert state.state == "unknown" and state.attributes["unit_of_measurement"] == "bar"
    assert hass.states.get("sensor.obd2ha_fiat_km") is None  # nommé mais désactivé
    count = len(hass.states.async_entity_ids("sensor"))
    await post(profileName="Fiat", **names, **create)
    assert len(hass.states.async_entity_ids("sensor")) == count
    assert await hass.config_entries.async_reload(entry.entry_id)
    await hass.async_block_till_done()
    assert hass.states.get(tyre).state == "unknown"
    assert await post(profileName="Fiat", k2176_p_avg="2.4") == "OBD2HA existing:Fiat"
    assert float(hass.states.get(tyre).state) == 2.4
    assert hass.states.get(status).state == "receiving"
    async_fire_time_changed(hass, dt_util.utcnow() + timedelta(seconds=125))
    await hass.async_block_till_done()
    assert hass.states.get(status).state == "waiting"
    await post(profileName="Fiat", **names, **create)
    assert float(hass.states.get(tyre).state) == 2.4
    await post(profileName="Fiat", **{"remove.k2176_p_avg": "1"})
    assert hass.states.get(tyre) is None


async def test_fault_codes(hass, entry, post) -> None:
    """Liste des codes en attributs, mise à jour à nombre égal, gardée après un redémarrage."""
    names = {"name.kcalc_codes": "Codes défaut", "unit.kcalc_codes": ""}
    await post(profileName="Fiat", **names, kcalc_codes="2", codes="P0133,P0420,<b>,p1", lamp="1")
    sensor = "sensor.obd2ha_fiat_codes_defaut"
    state = hass.states.get(sensor)
    assert float(state.state) == 2
    assert state.attributes["codes"] == ["P0133", "P0420"] and state.attributes["voyant_moteur"] is True
    await post(profileName="Fiat", kcalc_codes="2", codes="P0133,U0100")
    state = hass.states.get(sensor)
    assert state.attributes["codes"] == ["P0133", "U0100"] and state.attributes["voyant_moteur"] is None
    assert await hass.config_entries.async_reload(entry.entry_id)
    await hass.async_block_till_done()
    assert hass.states.get(sensor).attributes["codes"] == ["P0133", "U0100"]
    # Une mesure seule, comme avec une ancienne application, ne vide pas la liste
    await post(profileName="Fiat", kcalc_codes="2")
    assert hass.states.get(sensor).attributes["codes"] == ["P0133", "U0100"]
    await post(profileName="Fiat", kcalc_codes="0", codes="", lamp="0")
    state = hass.states.get(sensor)
    assert float(state.state) == 0 and state.attributes["codes"] == [] and state.attributes["voyant_moteur"] is False


async def test_fault_details(hass, entry, post) -> None:
    """Codes et significations lisibles sans ouvrir les attributs."""
    names = {"name.kcalc_codes": "Codes défaut", "unit.kcalc_codes": ""}
    sensor = "sensor.obd2ha_fiat_detail_des_codes_defaut"
    form = [("fault.P0420", "Catalyseur : efficacité insuffisante"), ("fault.P0171", "Mélange trop pauvre (en attente)"), ("fault.<b>", "x")]
    await post(form, profileName="Fiat", **names, kcalc_codes="2", codes="P0420,P0171,<b>")
    state = hass.states.get(sensor)
    assert state.state == "P0420 : Catalyseur : efficacité insuffisante ; P0171 : Mélange trop pauvre (en attente)"
    assert state.attributes["friendly_name"] == "Fiat Défauts"
    assert state.attributes["P0420"] == "Catalyseur : efficacité insuffisante" and "<b>" not in state.attributes
    # Gardé après un redémarrage, et par un envoi sans codes
    assert await hass.config_entries.async_reload(entry.entry_id)
    await hass.async_block_till_done()
    await post(profileName="Fiat", kcalc_codes="2")
    assert hass.states.get(sensor).state == state.state and hass.states.get(sensor).attributes["P0171"]
    # Ancienne application : les codes seuls
    await post(profileName="Fiat", kcalc_codes="1", codes="U0100")
    assert hass.states.get(sensor).state == "U0100"
    many = [f"P0{n}" for n in range(300, 312)]
    await post([(f"fault.{c}", "Ratés d'allumage sur un cylindre") for c in many], profileName="Fiat", kcalc_codes="12", codes=",".join(many))
    assert hass.states.get(sensor).state == ", ".join(many) and hass.states.get(sensor).attributes["P0311"]
    await post(profileName="Fiat", kcalc_codes="0", codes="", lamp="0")
    state = hass.states.get(sensor)
    assert state.state == "Aucun" and "P0311" not in state.attributes


async def test_two_phones(hass, entry, post) -> None:
    """Deux téléphones, une seule voiture : mêmes capteurs, compteurs additionnés, position de celui qui la lit."""
    me, her = "11111111-aaaa", "22222222-bbbb"

    async def send(phone, own, **data):
        first, *rest = (await post(profileName="Clio", phone=phone, own=own, **data)).split("\n")
        return first, [float(x) for x in rest[0].removeprefix("others:").split(";")]

    assert (await send(me, "100;80;6;-10", **{"name.kc": "Régime", "unit.kc": "tr/min", "kc": "900"}))[1] == [0, 0, 0, 0]
    assert await send(her, "20;10;1;-2", kc="1500", kff1006="49.0", kff1005="2.0") == ("OBD2HA existing:Clio", [100, 80, 6, -10])
    assert (await send(me, "100;80;6;-10"))[1] == [20, 10, 1, -2]
    # Répéter le même envoi n'ajoute rien
    await send(her, "20;10;1;-2")
    assert (await send(me, "100;80;6;-10"))[1] == [20, 10, 1, -2]
    assert devices(hass, entry) == ["Clio"]
    assert float(hass.states.get("sensor.obd2ha_clio_regime").state) == 1500
    assert len([s for s in hass.states.async_all("sensor") if s.entity_id.endswith("regime")]) == 1

    # Elle lit la voiture : ma position seule est laissée de côté, la sienne non
    tracker = hass.states.async_all("device_tracker")[0].entity_id
    assert (await send(me, "100;80;6;-10", kff1006="45.0", kff1005="1.0"))[0] == "OBD2HA existing+elsewhere:Clio"
    assert hass.states.get(tracker).attributes["latitude"] == 49.0
    assert (await send(her, "20;10;1;-2", kff1006="49.5", kff1005="2.0"))[0] == "OBD2HA existing:Clio"
    assert hass.states.get(tracker).attributes["latitude"] == 49.5
    entry.runtime_data.vehicles["clio"].reader = (her, time.monotonic() - 301)
    await send(me, "100;80;6;-10", kff1006="45.0", kff1005="1.0")
    assert hass.states.get(tracker).attributes["latitude"] == 45.0

    # Gardés après un rechargement ; un envoi douteux ou une ancienne application n'y touchent pas
    assert await hass.config_entries.async_reload(entry.entry_id)
    await hass.async_block_till_done()
    assert (await send(her, "20;10;1;-2"))[1] == [100, 80, 6, -10]
    for phone, own in ((me, "nan;0;0;0"), (me, "1;2"), ("../x", "1;1;1;1"), ("", "")):
        assert await post(profileName="Clio", phone=phone, own=own) == "OBD2HA existing:Clio"
    assert (await send(her, "20;10;1;-2"))[1] == [100, 80, 6, -10]


async def test_driver(hass, entry, post) -> None:
    """Le prénom du téléphone qui lit la voiture ; personne une fois garée ; chaque voiture a le sien."""
    me, her = "11111111-aaaa", "22222222-bbbb"

    def who(car="clio"):
        s = hass.states.get(f"sensor.obd2ha_{car}_conducteur")
        return s and (s.state, s.attributes["dernier_conducteur"])

    names = {"name.kc": "Régime", "unit.kc": "tr/min"}
    await post(profileName="Clio", phone=me, kc="800", **names)
    await post(profileName="Clio", phone=me, kc="800", driver="")
    assert who() is None  # aucun prénom réglé : pas de capteur
    await post(profileName="Clio", phone=me, kc="800", driver=" Paul ")
    assert who() == ("Paul", "Paul")
    # Un téléphone resté à la maison envoie sa position, il ne conduit pas
    await post(profileName="Clio", phone=her, kff1006="45", kff1005="1", driver="Camille")
    await post(profileName="Clio", phone=her, driver="Camille")
    assert who() == ("Paul", "Paul")
    # L'autre voiture, au même moment
    await post(profileName="Volvo", phone=her, kc="900", driver="Camille", **names)
    assert (who(), who("volvo")) == (("Paul", "Paul"), ("Camille", "Camille"))
    async_fire_time_changed(hass, dt_util.utcnow() + timedelta(seconds=125))
    await hass.async_block_till_done()
    assert (who(), who("volvo")) == (("Personne", "Paul"), ("Personne", "Camille"))
    # Elle prend la Clio, puis un téléphone sans prénom : jamais celui d'avant
    await post(profileName="Clio", phone=her, kc="900", driver="Camille")
    assert who() == ("Camille", "Camille")
    await post(profileName="Clio", phone="33333333-cccc", kc="900")
    assert who() == ("unknown", "Camille")
    # Rechargement : le dernier reste, et un seul capteur
    assert await hass.config_entries.async_reload(entry.entry_id)
    await hass.async_block_till_done()
    assert who() == ("Personne", "Camille")
    await post(profileName="Clio", phone=me, kc="900", driver="x" * 300)
    assert who()[0] == "x" * 20
    assert len([s for s in hass.states.async_all("sensor") if s.entity_id.endswith("conducteur")]) == 2


async def test_dashcam(hass, entry, post) -> None:
    """Dashcam et micro : allumés, éteints, sans nouvelles, et jamais depuis un autre téléphone."""
    me, her = "11111111-aaaa", "22222222-bbbb"

    def state():
        cam, mic = (hass.states.get(f"binary_sensor.obd2ha_volvo_{x}") for x in ("dashcam", "micro_dashcam"))
        return cam.state, mic.state, cam.attributes.get("detail")

    names = {"name.kc": "Régime", "unit.kc": "tr/min"}
    await post(profileName="Volvo", kc="800", **names)  # ancienne application
    assert state() == ("off", "off", None)
    await post(profileName="Volvo", phone=me, kc="800", cam="0", mic="0", cam_info="Désactivée dans l'appli")
    assert state() == ("off", "off", "Désactivée dans l'appli")
    await post(profileName="Volvo", phone=me, kc="800", cam="1", mic="0", cam_info="1920 × 1080, 60 i/s, sport")
    assert state() == ("on", "off", "1920 × 1080, 60 i/s, sport")
    await post(profileName="Volvo", phone=me, kc="800", cam="1", mic="1", cam_info="1920 × 1080, 60 i/s")
    assert state()[:2] == ("on", "on")
    # Un autre téléphone, resté ouvert ou arrêté ailleurs, n'y touche pas
    await post(profileName="Volvo", phone=her, cam="0", mic="0")
    await post(profileName="Volvo", phone=her, kff1006="45", kff1005="1", cam="0", mic="0")
    assert state()[:2] == ("on", "on")
    # Arrêt : éteints tout de suite
    await post(profileName="Volvo", phone=me, cam="0", mic="0", cam_info="Lecture arrêtée")
    assert state() == ("off", "off", "Lecture arrêtée")
    # Elle prend la voiture, puis son téléphone se tait
    await post(profileName="Volvo", phone=her, kc="900", cam="1", mic="1", cam_info="x")
    assert state()[:2] == ("on", "on")
    async_fire_time_changed(hass, dt_util.utcnow() + timedelta(seconds=125))
    await hass.async_block_till_done()
    assert state() == ("off", "off", "Plus de nouvelles du téléphone")
    assert hass.states.get("binary_sensor.obd2ha_volvo_connectee").state == "off"


async def test_video_settings(hass, entry, post) -> None:
    """Enregistrement, sauvegarde et hébergeur : inconnus, reçus, gardés après l'arrêt et le rechargement."""
    def state():
        ids = ("binary_sensor.{}_enregistrement_dashcam_active", "binary_sensor.{}_sauvegarde_videos_activee", "sensor.{}_hebergeur_videos")
        return tuple(hass.states.get(i.format("obd2ha_volvo")).state for i in ids)

    await post(profileName="Volvo")
    assert state() == ("unknown", "unknown", "unknown")
    await post(profileName="Volvo", phone="11111111-aaaa", cam="0", cam_on="1", backup="1", host="drive")
    assert state() == ("on", "on", "drive")
    # Fin de la lecture, puis valeur inconnue : rien ne change
    await post(profileName="Volvo", phone="11111111-aaaa", cam="0", mic="0")
    await post(profileName="Volvo", phone="11111111-aaaa", cam="0", host="https://x")
    async_fire_time_changed(hass, dt_util.utcnow() + timedelta(seconds=125))
    await hass.async_block_till_done()
    assert await hass.config_entries.async_reload(entry.entry_id)
    await hass.async_block_till_done()
    assert state() == ("on", "on", "drive")
    await post(profileName="Volvo", phone="11111111-aaaa", cam="0", cam_on="0", backup="0", host="none")
    assert state() == ("off", "off", "none")
    # Trois copies : maison, extérieur, clé USB
    more = lambda: [hass.states.get(f"sensor.obd2ha_volvo_{n}hebergeur_videos").state for n in ("", "deuxieme_", "troisieme_")]
    assert more() == ["none", "none", "none"]
    await post(profileName="Volvo", phone="11111111-aaaa", cam="0", backup="1", host="webdav", host2="drive", host3="usb")
    assert more() == ["webdav", "drive", "usb"]
    assert await hass.config_entries.async_reload(entry.entry_id)
    await hass.async_block_till_done()
    assert more() == ["webdav", "drive", "usb"]


async def test_walking_away(hass, entry, post) -> None:
    """Voiture arrêtée, téléphone à pied : elle ne roule pas. Le GPS reprend la main cinq minutes plus tard."""
    moving = "binary_sensor.obd2ha_volvo_en_deplacement"
    names = {"name.kd": "Vitesse du véhicule", "unit.kd": "km/h"}
    await post(profileName="Volvo", kd="0", kff1006="49.4", kff1005="2.2", kff1001="5.2", **names)
    assert hass.states.get(moving).state == "off"
    await post(profileName="Volvo", kff1006="49.4", kff1005="2.2", kff1001="6")
    assert hass.states.get(moving).state == "off"
    with patch("custom_components.obd2ha.binary_sensor.READING_SECONDS", 0):
        await post(profileName="Volvo", kff1006="49.4", kff1005="2.2", kff1001="50")
    assert hass.states.get(moving).state == "on"
    async_fire_time_changed(hass, dt_util.utcnow() + timedelta(seconds=125))
    await hass.async_block_till_done()
    assert hass.states.get(moving).state == "off"
    # La voiture roule, puis la liaison se coupe : le GPS suffit
    await post(profileName="Volvo", kd="50", kff1001="0")
    assert hass.states.get(moving).state == "on"


async def test_unused_o2_trim(hass, entry, post) -> None:
    """99,2 % d'une sonde qui ne corrige rien : ni reçu, ni gardé d'une ancienne version."""
    names = {f"{k}.{p}": v for p in ("k14", "k15") for k, v in (("name", f"Correction {p}"), ("unit", "%"))}
    await post(profileName="Volvo", k14="-3.90625", k15="99.21875", **names)
    assert float(hass.states.get("sensor.obd2ha_volvo_correction_k14").state) == -3.90625
    assert hass.states.get("sensor.obd2ha_volvo_correction_k15") is None
    with patch("custom_components.obd2ha.unused_trim", return_value=False):
        await post(profileName="Volvo", k15="99.21875")
    assert float(hass.states.get("sensor.obd2ha_volvo_correction_k15").state) == 99.21875
    assert await hass.config_entries.async_reload(entry.entry_id)
    await hass.async_block_till_done()
    assert hass.states.get("sensor.obd2ha_volvo_correction_k15") is None
    assert er.async_get(hass).async_get("sensor.obd2ha_volvo_correction_k15") is None
    assert float(hass.states.get("sensor.obd2ha_volvo_correction_k14").state) == -3.90625
    await post(profileName="Volvo", k15="1.5", **names)
    assert float(hass.states.get("sensor.obd2ha_volvo_correction_k15").state) == 1.5


async def test_link_and_diagnostics(hass, entry, post) -> None:
    """Le chemin des envois, et le rangement des capteurs dans « Diagnostic »."""
    link = "sensor.obd2ha_volvo_connexion"
    await post(profileName="Volvo", phone="11111111-aaaa", via="VPN maison")
    assert hass.states.get(link).state == "VPN maison"
    assert hass.states.get(link).attributes["icon"] == "mdi:vpn"
    await post(profileName="Volvo", phone="11111111-aaaa", via="n'importe quoi")
    assert hass.states.get(link).state == "VPN maison"
    await post(profileName="Volvo", phone="11111111-aaaa", via="HTTPS")
    assert hass.states.get(link).state == "HTTPS"
    assert await hass.config_entries.async_reload(entry.entry_id)
    await hass.async_block_till_done()
    assert hass.states.get(link).state == "HTTPS"
    registry = er.async_get(hass)
    for entity in (link, "sensor.obd2ha_volvo_etat", "binary_sensor.obd2ha_volvo_dashcam", "binary_sensor.obd2ha_volvo_micro_dashcam"):
        assert registry.async_get(entity).entity_category == "diagnostic"


async def test_demo_comes_and_goes(hass, entry, post) -> None:
    """La démo de la Lite crée ses capteurs et les retire, sans jamais toucher à une vraie voiture."""
    names = {"name.kc": "Régime moteur", "unit.kc": "tr/min"}
    rpm = "sensor.obd2ha_demo_regime_moteur"
    # Pas annoncée : ses valeurs ne créent rien
    assert await post(profileName="Démo", demo="1", kc="800", **names) == "OBD2HA gone"
    assert devices(hass, entry) == []
    assert await post(profileName="Démo", demo="new") == "OBD2HA created+demo:Démo"
    assert await post(profileName="Démo", demo="1", kc="800", **names) == "OBD2HA existing+demo:Démo"
    assert float(hass.states.get(rpm).state) == 800
    # Toujours reconnue comme démo après un redémarrage
    assert await hass.config_entries.async_reload(entry.entry_id)
    await hass.async_block_till_done()
    assert await post(profileName="Démo", demo="delete") == "OBD2HA deleted:Démo"
    assert devices(hass, entry) == []
    assert hass.states.get(rpm) is None
    assert [e.unique_id for e in er.async_entries_for_config_entry(er.async_get(hass), entry.entry_id)] == ["obd2ha_dangers"]
    # Un envoi en retard ne la recrée pas, une seconde suppression ne gêne pas
    assert await post(profileName="Démo", demo="1", kc="800", **names) == "OBD2HA gone"
    assert await post(profileName="Démo", demo="delete") == "OBD2HA deleted:Démo"
    assert devices(hass, entry) == []
    # Recréée ensuite sous le même nom, elle fonctionne
    await post(profileName="Démo", demo="new")
    await post(profileName="Démo", demo="1", kc="900", **names)
    assert float(hass.states.get(rpm).state) == 900


async def test_demo_never_touches_a_real_car(hass, entry, post) -> None:
    names = {"name.kc": "Régime moteur", "unit.kc": "tr/min"}
    await post(profileName="Volvo", kc="800", **names)
    for demo in ("new", "1", "delete"):
        assert await post(profileName="Volvo", demo=demo, kc="5000") == "OBD2HA taken"
    assert devices(hass, entry) == ["Volvo"]
    assert float(hass.states.get("sensor.obd2ha_volvo_regime_moteur").state) == 800
    # Une démo devenue vraie voiture n'est plus supprimable par l'application, même après un redémarrage
    await post(profileName="Démo", demo="new")
    await post(profileName="Démo", kc="700", **names)
    assert await hass.config_entries.async_reload(entry.entry_id)
    await hass.async_block_till_done()
    assert await post(profileName="Démo", demo="delete") == "OBD2HA taken"
    assert devices(hass, entry) == ["Démo", "Volvo"]


ALERT = {"crash": "alert", "crash_id": "0123456789ab", "crash_speed": "78", "crash_g": "9.5", "crash_lat": "48.85", "crash_lon": "2.35"}


@pytest.fixture
def two_phones(hass):
    """Un Android et un iPhone reliés ; renvoie ce qu'ils reçoivent."""
    for name, maker in (("Tel A", "Google"), ("Tel B", "Apple")):
        MockConfigEntry(domain="mobile_app", title=name, data={"device_name": name, "manufacturer": maker}).add_to_hass(hass)
    return async_mock_service(hass, "notify", "mobile_app_tel_a"), async_mock_service(hass, "notify", "mobile_app_tel_b")


def issue(hass):
    return ir.async_get(hass).async_get_issue(DOMAIN, "who_to_alert")


async def test_crash_asks_who_to_alert(hass, entry, post, two_phones, hass_client) -> None:
    assert issue(hass) is None  # sans voiture, rien à demander
    assert await post(profileName="Fiat", alert="1") == "OBD2HA created+nobody:Fiat"
    assert issue(hass).is_fixable
    assert await async_setup_component(hass, "repairs", {})
    client = await hass_client()
    r = await (await client.post("/api/repairs/issues/fix", json={"handler": DOMAIN, "issue_id": "who_to_alert"})).json()
    assert r["step_id"] == "phones"
    options = r["data_schema"][0]["selector"]["select"]["options"]
    assert [(o["value"], o["label"]) for o in options] == [("mobile_app_tel_a", "Tel A"), ("mobile_app_tel_b", "Tel B")]
    url = f"/api/repairs/issues/fix/{r['flow_id']}"
    r = await (await client.post(url, json={"alert": []})).json()
    assert r["errors"] == {"base": "nobody"}
    r = await (await client.post(url, json={"alert": ["mobile_app_tel_a"], "test": True})).json()
    assert r["type"] == "create_entry"
    await hass.async_block_till_done()
    a, b = two_phones
    assert len(a) == 1 and a[0].data["title"].startswith("ESSAI") and not b
    assert issue(hass) is None and entry.options["alert"] == ["mobile_app_tel_a"]
    assert await post(profileName="Fiat", alert="1") == "OBD2HA existing+heard:Fiat"
    # Modifiable ensuite, sans perdre les autres réglages ; plus personne : la question revient
    hass.config_entries.async_update_entry(entry, options={**entry.options, "fills": {}})
    o = await hass.config_entries.options.async_init(entry.entry_id)
    o = await hass.config_entries.options.async_configure(o["flow_id"], {"next_step_id": "alert"})
    await hass.config_entries.options.async_configure(o["flow_id"], {"alert": []})
    await hass.async_block_till_done()
    assert entry.options == {"alert": [], "fills": {}} and issue(hass) is not None


async def test_crash_alert_and_fine(hass, entry, post, two_phones) -> None:
    a, b = two_phones
    await post(profileName="Fiat")
    sensor = "binary_sensor.obd2ha_fiat_accident"
    assert hass.states.get(sensor).state == "off"
    # Personne à prévenir : l'application le sait, et un nouvel essai prévient dès que quelqu'un est choisi
    assert await post(profileName="Fiat", **ALERT) == "OBD2HA crash:Fiat"
    assert hass.states.get(sensor).state == "on" and not a
    hass.config_entries.async_update_entry(entry, options={"alert": ["mobile_app_tel_a", "mobile_app_tel_b", "mobile_app_disparu"]})
    for _ in range(2):  # réponse perdue puis renvoi : une seule alerte
        assert await post(profileName="Fiat", **ALERT) == "OBD2HA crash+told:Fiat"
    assert len(a) == len(b) == 1
    sent = a[0].data
    assert sent["title"] == "🚨 Accident possible : Fiat" and "78 km/h" in sent["message"]
    assert sent["data"]["channel"] == "alarm_stream" and sent["data"]["ttl"] == 0 and sent["data"]["priority"] == "high"
    assert [x["uri"] for x in sent["data"]["actions"]] == ["https://www.google.com/maps/search/?api=1&query=48.85,2.35", "deep-link://tel:112"]
    assert b[0].data["data"]["actions"][1]["uri"] == "tel:112" and b[0].data["data"]["push"]["sound"]["critical"] == 1
    state = hass.states.get(sensor)
    assert state.attributes["vitesse"] == 78 and state.attributes["latitude"] == 48.85 and state.attributes["essai"] is False
    assert await post(profileName="Fiat", crash="fine", crash_id=ALERT["crash_id"]) == "OBD2HA crash+told:Fiat"
    assert len(a) == 2 and "tout va bien" in a[1].data["title"] and a[1].data["data"]["tag"] == sent["data"]["tag"]
    assert "channel" not in a[1].data["data"] and hass.states.get(sensor).state == "off"
    # L'alerte n'était jamais partie : personne à rassurer. Après un redémarrage, l'application s'en souvient
    assert await post(profileName="Fiat", crash="fine", crash_id="aaaaaaaaaaaa") == "OBD2HA crash:Fiat"
    assert await post(profileName="Fiat", crash="fine", crash_id="bbbbbbbbbbbb", crash_sent="1") == "OBD2HA crash+told:Fiat"
    assert len(a) == 3
    for bad in ({"crash": "x", "crash_id": "0123456789ab"}, {"crash": "alert", "crash_id": "?"}, {"crash": "alert"}):
        assert await post(profileName="Fiat", **bad) == "OBD2HA invalid"


async def test_crash_test_demo_and_odd_values(hass, entry, post, two_phones) -> None:
    a, _ = two_phones
    hass.config_entries.async_update_entry(entry, options={"alert": ["mobile_app_tel_a"]})
    # Démo inconnue de Home Assistant : prévenir sans rien créer
    assert await post(profileName="Démo", demo="1", crash_test="1", **ALERT) == "OBD2HA crash+told:Démo"
    assert devices(hass, entry) == []
    sent = a[0].data
    assert sent["title"].startswith("ESSAI") and "essai" in sent["message"] and "channel" not in sent["data"]
    assert [x["title"] for x in sent["data"]["actions"]] == ["Voir sur la carte"]
    # Une démo du même nom ne touche pas au capteur d'une vraie voiture
    await post(profileName="Fiat")
    sensor = "binary_sensor.obd2ha_fiat_accident"
    await post(profileName="Fiat", demo="1", crash_test="1", **{**ALERT, "crash_id": "cccccccccccc"})
    assert hass.states.get(sensor).state == "off"
    await post(profileName="Fiat", crash="alert", crash_id="dddddddddddd", crash_test="1", crash_lat="999", crash_lon="nan", crash_speed="x", crash_at="5")
    assert "Position inconnue" in a[2].data["message"] and "km/h" not in a[2].data["message"]
    state = hass.states.get(sensor)
    assert state.state == "on" and state.attributes["essai"] is True and "latitude" not in state.attributes
    async_fire_time_changed(hass, dt_util.utcnow() + timedelta(seconds=130))
    await hass.async_block_till_done()
    assert hass.states.get(sensor).state == "off"


async def test_crash_kept_after_restart(hass, entry, post) -> None:
    await post(profileName="Fiat", **ALERT)  # voiture inconnue : pas créée par un accident
    assert devices(hass, entry) == []
    await post(profileName="Fiat")
    await post(profileName="Fiat", **ALERT)
    sensor = "binary_sensor.obd2ha_fiat_accident"
    assert await hass.config_entries.async_reload(entry.entry_id)
    await hass.async_block_till_done()
    state = hass.states.get(sensor)
    assert state.state == "on" and state.attributes["force_g"] == 9.5
    async_fire_time_changed(hass, dt_util.utcnow() + timedelta(hours=25))
    await hass.async_block_till_done()
    assert hass.states.get(sensor).state == "off"


def state(hass, entity):
    return hass.states.get(entity).state


def listed(answer):
    head, _, body = answer.partition(":")
    return int(head.split("+r")[1]), [d.split(",") for d in body.split(";") if d]


async def test_shared_dangers(hass, entry, post) -> None:
    sensor = "sensor.obd2ha_dangers_signales"
    first, none = listed(await post(profileName="Ma voiture", dangers="list"))
    assert none == [] and state(hass, sensor) == "0"
    a = {"profileName": "Ma voiture", "dangers": "add", "id": "0123456789ab", "lat": "48.85", "lon": "2.35"}
    revision, found = listed(await post(**a))
    assert revision > first and found[0][:3] == ["0123456789ab", "48.85000", "2.35000"] and 3590 < int(found[0][3]) <= 3600
    assert listed(await post(**a))[0] == revision  # renvoi : rien de neuf
    assert devices(hass, entry) == []  # signaler ne crée pas de voiture
    # L'autre téléphone voit que la liste a changé
    assert await post(profileName="Autre voiture", kff1001="50", dangers="rev") == f"OBD2HA created+r{revision}:Autre voiture"
    assert "+r" not in await post(profileName="Autre voiture", kff1001="51")  # une ancienne application ne demande rien
    # À 50 m : même danger, signalé de nouveau. Plus loin : un second
    _, found = listed(await post(**{**a, "id": "bbbbbbbbbbbb", "lat": "48.85045"}))
    assert [d[0] for d in found] == ["bbbbbbbbbbbb"]
    await post(**{**a, "id": "cccccccccccc", "lat": "48.9"})
    assert state(hass, sensor) == "2" and hass.states.get(sensor).attributes["dangers"][1]["voiture"] == "Ma voiture"
    revision, found = listed(await post(profileName="Autre voiture", dangers="clear", id="cccccccccccc"))
    assert len(found) == 1 and state(hass, sensor) == "1"
    for bad in ({"dangers": "x"}, {"id": "?"}, {"lat": "999", "id": "dddddddddddd"}):
        assert await post(**{**a, **bad}) == "OBD2HA invalid"
    for n in range(40):
        await post(**{**a, "id": f"{n:012x}", "lat": str(10 + n)})
    assert state(hass, sensor) == "30"
    later = dt_util.utcnow() + timedelta(seconds=3700)
    with patch("custom_components.obd2ha.danger.dt_util.utcnow", return_value=later):
        async_fire_time_changed(hass, later)
        await hass.async_block_till_done()
    assert state(hass, sensor) == "0"


def points(hass):
    return [s for s in hass.states.async_all("geo_location") if s.attributes["source"] == DOMAIN]


async def test_dangers_device_and_map(hass, entry, post) -> None:
    [shared] = [d for d in dr.async_entries_for_config_entry(dr.async_get(hass), entry.entry_id) if (DOMAIN, "+dangers") in d.identifiers]
    assert hass.states.get("sensor.obd2ha_dangers_signales").name == shared.name
    assert points(hass) == []
    a = {"profileName": "Ma voiture", "dangers": "add", "id": "0123-4567-89ab", "lat": "48.85", "lon": "2.35"}
    await post(**a)
    await post(**{**a, "id": "cccccccccccc", "lat": "48.9"})
    await hass.async_block_till_done()
    assert sorted(s.attributes["latitude"] for s in points(hass)) == [48.85, 48.9]
    assert points(hass)[0].name == "Danger signalé par Ma voiture" and float(points(hass)[0].state) > 0
    await post(profileName="Autre voiture", dangers="clear", id="cccccccccccc")
    await hass.async_block_till_done()
    assert [s.attributes["latitude"] for s in points(hass)] == [48.85]
    # Rien dans le registre : les points passés ne s'accumulent pas
    assert not [e for e in er.async_entries_for_config_entry(er.async_get(hass), entry.entry_id) if e.domain == "geo_location"]
    # Au rechargement, l'appareil commun n'est pas pris pour une voiture, et la carte est vide
    assert await hass.config_entries.async_reload(entry.entry_id)
    await hass.async_block_till_done()
    assert entry.runtime_data.vehicles == {} and points(hass) == []
    assert not await async_remove_config_entry_device(hass, entry, shared)


def book_of(answer):
    return json.loads(answer.split("\nbook:")[1])


async def test_book(hass, entry, post, hass_storage) -> None:
    """Bilan de deux téléphones, entretien partagé, batterie, dernier trajet ; rien n'est compté deux fois."""
    me, her = "11111111-aaaa", "22222222-bbbb"
    now = dt_util.now()
    month, stamp = now.strftime("%Y-%m"), int(time.time() * 1000)
    mine = {"km": 100, "months": {month: {"Paul": [100, 90, 7.2, 12.5, 130, 3]}, "2020-13": {"x": [1] * 6}, "2020-01": {"Paul": [1, 2]}}}
    await post(profileName="Clio")
    assert hass.states.get("sensor.obd2ha_clio_bilan_du_mois") is None
    assert "book:" not in await post(profileName="Clio", phone=me)
    a = book_of(await post(profileName="Clio", phone=me, book=json.dumps(mine)))
    assert (a["km"], a["months"], a["cares"]) == (0, {}, [])
    a = book_of(await post(profileName="Clio", phone=her, book=json.dumps({"km": 50, "months": {month: {"Camille": [50, 0, 0, 0, 60, 2], "Paul": [10, 10, 1, 2, 5, 1]}}})))
    assert a["km"] == 100 and a["months"] == {month: {"Paul": [100, 90, 7.2, 12.5, 130, 3]}}
    # Répété : toujours le même total
    a = book_of(await post(profileName="Clio", phone=me, book=json.dumps(mine)))
    assert a["km"] == 50
    s = hass.states.get("sensor.obd2ha_clio_bilan_du_mois")
    assert float(s.state) == 160 and s.attributes["mois"] == month
    assert s.attributes["conducteurs"]["Paul"] == {"km": 110, "trajets": 4, "minutes": 135, "litres": 8.2, "consommation": 8.2, "cout": 14.5}
    assert s.attributes["conducteurs"]["Camille"]["litres"] is None

    # Entretien : la modification la plus récente l'emporte, d'où qu'elle vienne
    old = (now.date() - timedelta(days=400)).isoformat()
    oil = {"id": "aaaaaaaa-1", "name": "Vidange", "everyKm": 15000, "everyMonths": 12, "lastKm": 170000, "lastDay": old, "at": 5}
    await post(profileName="Clio", phone=me, book=json.dumps({**mine, "cares": [oil, {"id": "x"}, 3], "odo": {"at": stamp, "value": 180000, "base": 0}}))
    care = hass.states.get("sensor.obd2ha_clio_prochain_entretien")
    assert care.state == "Vidange : à faire" and care.attributes["kilometrage"] == 180000
    assert care.attributes["entretiens"][0]["reste_km"] == 5000 and care.attributes["entretiens"][0]["reste_jours"] < 0
    assert hass.states.get("binary_sensor.obd2ha_clio_entretien_a_faire").state == "on"
    done = {**oil, "lastKm": 180000, "lastDay": now.date().isoformat(), "at": 9}
    await post(profileName="Clio", phone=her, book=json.dumps({"km": 80, "cares": [done]}))
    a = book_of(await post(profileName="Clio", phone=me, book=json.dumps({**mine, "cares": [oil]})))
    assert a["cares"][0]["lastKm"] == 180000 and a["km"] == 80
    # Les 30 km de l'autre téléphone comptent au compteur, et ses mois restent même s'il ne les envoie plus
    care = hass.states.get("sensor.obd2ha_clio_prochain_entretien")
    assert care.attributes["kilometrage"] == 180030 and care.state.startswith("Vidange : dans 14 970 km ou ")
    assert hass.states.get("binary_sensor.obd2ha_clio_entretien_a_faire").state == "off"
    assert "Camille" in hass.states.get("sensor.obd2ha_clio_bilan_du_mois").attributes["conducteurs"]

    trip = {"id": stamp - 900000, "end": stamp, "km": 13.14, "min": 24, "driver": "Paul", "l": 1.1, "codes": "P0420,oups"}
    battery = {"at": stamp, "rest": 12.06, "crank": 9.9, "level": "watch", "text": "Recharge-la"}
    await post(profileName="Clio", phone=me, book=json.dumps({**mine, "trip": trip, "battery": battery}))
    await post(profileName="Clio", phone=her, book=json.dumps({"km": 80, "trip": {**trip, "end": stamp - 5000, "km": 1}, "battery": {**battery, "at": 1, "rest": 11}}))
    last = hass.states.get("sensor.obd2ha_clio_dernier_trajet")
    assert last.state == "13.1" and last.attributes["conducteur"] == "Paul" and last.attributes["nouveaux_codes"] == ["P0420"]
    assert hass.states.get("sensor.obd2ha_clio_sante_de_la_batterie").state == "watch"
    assert hass.states.get("sensor.obd2ha_clio_batterie_au_repos").state == "12.06"

    # Illisible : refusé sans rien casser
    for bad in ("", "[]", "{", '{"km":-1}', '{"km":1e999}', '{"km":"a"}', "x" * 40000):
        assert "book:" not in await post(profileName="Clio", phone=me, book=bad)
    assert "book:" not in await post(profileName="Clio", phone="", book=json.dumps(mine))

    # Rechargement : tout est là, sans doublon
    assert await hass.config_entries.async_reload(entry.entry_id)
    await hass.async_block_till_done()
    assert float(hass.states.get("sensor.obd2ha_clio_bilan_du_mois").state) == 160
    assert len([s for s in hass.states.async_all() if s.entity_id.endswith(("bilan_du_mois", "entretien_a_faire"))]) == 2
    # Le mois suivant, le bilan repart de zéro et garde l'ancien
    with patch("homeassistant.util.dt.now", return_value=now + timedelta(days=32)):
        async_fire_time_changed(hass, dt_util.utcnow() + timedelta(days=32), fire_all=True)
        await hass.async_block_till_done()
        s = hass.states.get("sensor.obd2ha_clio_bilan_du_mois")
        assert float(s.state) == 0 and month in s.attributes["mois_precedents"]


PAUL, CAMILLE = "11111111-aaaa", "22222222-bbbb"


async def test_car_bluetooth(hass, entry, post) -> None:
    """Connexion de l'autoradio, et réglages demandés au téléphone depuis Home Assistant."""
    news = {"on": True, "radio": "Autoradio", "obd": "OBDII", "link": True, "obd_link": False, "done": 0, "list": ["Autoradio", "Casque", "Autoradio"]}

    async def tell(phone=PAUL, driver="Paul", **change):
        news.update(change)
        text = await post(profileName="Break", phone=phone, driver=driver, bt=json.dumps(news))
        return json.loads(text.split("\nbt:")[1]) if "\nbt:" in text else None

    def state(kind, who="paul"):
        return hass.states.get({"link": "binary_sensor.obd2ha_break_bluetooth_voiture_connecte_", "obd": "binary_sensor.obd2ha_break_adaptateur_obd2_connecte_",
                                "auto": "switch.obd2ha_break_demarrage_automatique_", "choice": "select.obd2ha_break_bluetooth_de_la_voiture_", "version": "sensor.obd2ha_break_version_de_l_adaptateur_obd2_"}[kind] + who)

    # Une application plus ancienne n'en parle pas : rien n'est créé
    await post(profileName="Break", phone=PAUL)
    assert state("auto") is None
    assert await tell() is None
    assert state("link").state == "on" and state("link").attributes["appareil"] == "Autoradio" and state("link").name == "Break Bluetooth voiture connecté (Paul)"
    assert state("obd").state == "off" and state("auto").state == "on"
    assert state("choice").state == "Autoradio" and state("choice").attributes["options"] == ["Aucun", "Autoradio", "Casque"]

    # La demande s'affiche aussitôt, et reste jointe jusqu'à ce que le téléphone l'ait lue
    await hass.services.async_call("switch", "turn_off", {"entity_id": state("auto").entity_id}, blocking=True)
    await hass.services.async_call("select", "select_option", {"entity_id": state("choice").entity_id, "option": "Casque"}, blocking=True)
    await hass.async_block_till_done()
    assert state("auto").state == "off" and state("auto").attributes["en_attente_du_telephone"]
    want = await tell()
    assert (want["on"], want["radio"]) == (False, "Casque") and state("choice").state == "Casque"
    assert await tell(done=want["n"] - 1) == want
    assert await tell(done=want["n"], on=False, radio="Casque") is None
    assert not state("auto").attributes["en_attente_du_telephone"] and state("choice").state == "Casque"
    # La version de l'adaptateur n'est connue qu'avec une application qui l'envoie
    assert state("version").state == "unknown"
    await tell(obd_version="ELM327 v1.5")
    assert state("version").state == "ELM327 v1.5" and state("version").attributes["appareil"] == "OBDII"
    # Changé ensuite dans l'application : Home Assistant suit, sans rien redemander
    assert await tell(on=True, radio="Autoradio") is None and state("auto").state == "on"

    # Chaque téléphone a ses réglages
    await tell(CAMILLE, "Camille", radio="", on=True, link=False)
    assert state("auto", "camille").state == "off" and state("choice", "camille").state == "Aucun" and state("auto").state == "on"
    with pytest.raises(Exception, match="Choisis d'abord"):
        await hass.services.async_call("switch", "turn_on", {"entity_id": state("auto", "camille").entity_id}, blocking=True)

    # Sans nouvelles, la connexion s'éteint ; les réglages restent, même après un redémarrage
    with patch("custom_components.obd2ha.radio.time.monotonic", return_value=time.monotonic() + 200):
        async_fire_time_changed(hass, dt_util.utcnow() + timedelta(seconds=200))
        await hass.async_block_till_done()
        assert state("link").state == "off"
    await hass.services.async_call("select", "select_option", {"entity_id": state("choice").entity_id, "option": "Aucun"}, blocking=True)
    assert await hass.config_entries.async_reload(entry.entry_id)
    await hass.async_block_till_done()
    assert state("choice").state == "Aucun" and state("choice").attributes["en_attente_du_telephone"] and state("link").state == "off"
    assert state("version").state == "ELM327 v1.5"
    assert (await tell(radio="Autoradio"))["radio"] == ""

    # Versions sur la fiche de la voiture, avec le prénom seulement si elles diffèrent
    def card():
        device = next(d for d in dr.async_entries_for_config_entry(dr.async_get(hass), entry.entry_id) if (DOMAIN, "break") in d.identifiers)
        return device.sw_version, device.hw_version

    mine = "Intégration " + json.loads((Path(__file__).parent.parent / "custom_components/obd2ha/manifest.json").read_text())["version"]
    assert card() == (mine, "ELM327 v1.5")
    await tell(app="0.3.1")
    assert card() == ("Appli 0.3.1 (Paul), inconnue (Camille) · " + mine, "ELM327 v1.5")
    await tell(CAMILLE, "Camille")
    assert card() == ("Appli 0.3.1 · " + mine, "ELM327 v1.5")
    await tell(CAMILLE, "Camille", app="0.3.0 Lite", obd_version="ELM327 v2.1")
    assert card() == ("Appli 0.3.1 (Paul), 0.3.0 Lite (Camille) · " + mine, "ELM327 v1.5 (Paul), ELM327 v2.1 (Camille)")

    # Un envoi illisible ne casse rien
    for bad in ("{", "[]", "x" * 9_000, json.dumps({"list": [1, None, {}], "done": True, "radio": 3})):
        assert "Break" in await post(profileName="Break", phone=CAMILLE, bt=bad)
    assert "\nbt:" not in await post(profileName="Break", phone="??", bt="{}")
    device = next(d for d in dr.async_entries_for_config_entry(dr.async_get(hass), entry.entry_id) if (DOMAIN, "break") in d.identifiers)
    assert await async_remove_config_entry_device(hass, entry, device)
    assert not entry.runtime_data.radios.phones("break")


async def test_demo_mode(hass, entry, post, hass_storage) -> None:
    """Une voiture inventée, sans téléphone : elle roule, obéit, reprend, puis disparaît sans toucher aux autres."""
    async def choose(on: bool):
        o = await hass.config_entries.options.async_init(entry.entry_id)
        assert "demo" in o["menu_options"]
        o = await hass.config_entries.options.async_configure(o["flow_id"], {"next_step_id": "demo"})
        o = await hass.config_entries.options.async_configure(o["flow_id"], {"demo": on})
        await hass.async_block_till_done()
        return o

    async def later(seconds: int):
        async_fire_time_changed(hass, dt_util.utcnow() + timedelta(seconds=seconds))
        await hass.async_block_till_done()

    car = "obd2ha_voiture_de_demonstration"
    hass.config_entries.async_update_entry(entry, options={"crash_alert": ["x"]})
    assert (await choose(True))["type"] is FlowResultType.CREATE_ENTRY
    assert entry.options["crash_alert"] == ["x"], "les autres réglages restent"
    assert devices(hass, entry) == ["Voiture de démonstration"]
    device = next(d for d in dr.async_entries_for_config_entry(dr.async_get(hass), entry.entry_id) if d.model == "Voiture de démonstration")
    assert "Appli de démonstration" in device.sw_version and device.hw_version == "ELM327 v1.5"
    found = {e.unique_id: e.entity_id for e in er.async_entries_for_device(er.async_get(hass), device.id)}
    assert 50 < float(hass.states.get(found["obd2ha_voiture_de_demonstration_kd"]).state) < 90
    place = hass.states.get(f"device_tracker.{car}")
    assert 45.7 < place.attributes["latitude"] < 45.95 and 6.1 < place.attributes["longitude"] < 6.3
    codes = hass.states.get(found["obd2ha_voiture_de_demonstration_kcalc_codes"])
    assert float(codes.state) == 1 and codes.attributes["codes"]
    assert not [s.entity_id for s in hass.states.async_all() if car in s.entity_id and s.state == "unavailable"]

    # Un réglage du téléphone inventé, changé depuis Home Assistant
    switch = next(e for e in found.values() if e.startswith("switch."))
    assert hass.states.get(switch).state == "on"
    await hass.services.async_call("switch", "turn_off", {"entity_id": switch}, blocking=True)
    await later(11)
    await later(22)
    assert hass.states.get(switch).state == "off"
    assert not entry.runtime_data.radios.get("voiture_de_demonstration", "de300000-0000-4000-8000-000000000001")["waiting"]

    # Une vraie voiture à côté, puis un redémarrage de l'intégration
    await post(profileName="Clio", phone="aaaaaaaa-1111", kd="42", **{"name.kd": "Vitesse", "unit.kd": "km/h"})
    assert await hass.config_entries.async_reload(entry.entry_id)
    await hass.async_block_till_done()
    assert entry.runtime_data.demo.running and devices(hass, entry) == ["Clio", "Voiture de démonstration"]

    await choose(False)
    assert devices(hass, entry) == ["Clio"] and not entry.runtime_data.demo.running
    assert not [s.entity_id for s in hass.states.async_all() if car in s.entity_id]
    assert "voiture_de_demonstration" not in entry.runtime_data.books._data | entry.runtime_data.radios._data

    # Supprimée depuis sa page : le mode se coupe tout seul
    await choose(True)
    device = next(d for d in dr.async_entries_for_config_entry(dr.async_get(hass), entry.entry_id) if d.model == "Voiture de démonstration")
    assert await async_remove_config_entry_device(hass, entry, device)
    dr.async_get(hass).async_remove_device(device.id)
    await later(11)
    assert entry.options["demo"] is False and devices(hass, entry) == ["Clio"]

    # Jamais de valeurs inventées dans une vraie voiture qui porte ce nom
    await post(profileName="Voiture de démonstration")
    o = await choose(True)
    assert o["type"] is FlowResultType.FORM and o["errors"] == {"base": "demo_refused"}
    assert not entry.runtime_data.demo.running


def test_demo_route() -> None:
    from custom_components.obd2ha.demo import Route, metres, speed
    route = Route()
    assert 38_000 < route.length < 43_000
    for t in range(0, 3000, 50):
        a, b = route.at(metres(t)), route.at(metres(t + 1))
        assert abs(a[0] - b[0]) < 0.0004 and abs(a[1] - b[1]) < 0.0005 and 0 <= a[2] <= 360
        assert abs((metres(t + 1) - metres(t)) * 3.6 - speed(t + 0.5)) < 0.1
