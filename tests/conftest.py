import pytest


@pytest.fixture(autouse=True)
def auto_enable_custom_integrations(enable_custom_integrations):
    yield


@pytest.fixture(autouse=True)
def no_deprecated_call(caplog):
    """Home Assistant ne doit signaler aucun appel bientôt retiré."""
    yield
    for when in ("setup", "call"):
        assert not [r.getMessage() for r in caplog.get_records(when) if "custom integration 'obd2ha'" in r.getMessage()]
