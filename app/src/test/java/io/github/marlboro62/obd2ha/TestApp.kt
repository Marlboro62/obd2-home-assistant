package io.github.marlboro62.obd2ha

import io.github.marlboro62.obd2ha.core.EventSource
import io.github.marlboro62.obd2ha.core.ZoneSource

/** Prise d'office par Robolectric : les essais n'interrogent aucun service public. */
class TestApp : App() {
    override fun onCreate() {
        super.onCreate()
        val nowhere = "http://127.0.0.1:1/"
        zones = ZoneSource(filesDir, { resources.openRawResource(R.raw.zones) }, nowhere, nowhere, { resources.openRawResource(R.raw.zones_osm) }, nowhere)
        events = EventSource(nowhere)
    }
}
