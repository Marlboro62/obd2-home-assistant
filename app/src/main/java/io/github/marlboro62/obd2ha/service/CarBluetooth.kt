package io.github.marlboro62.obd2ha.service

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import io.github.marlboro62.obd2ha.App
import io.github.marlboro62.obd2ha.BuildConfig
import io.github.marlboro62.obd2ha.core.HaSender
import io.github.marlboro62.obd2ha.core.LinkType
import io.github.marlboro62.obd2ha.core.Payload
import io.github.marlboro62.obd2ha.core.Vehicle
import io.github.marlboro62.obd2ha.core.obdName
import io.github.marlboro62.obd2ha.ui.paired
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Bluetooth de la voiture vu de Home Assistant : ce qui est connecté, et l'autoradio qui démarre la lecture.
 * Home Assistant ne peut pas appeler le téléphone : ce qui y est changé revient avec la réponse à un envoi.
 * Seuls des noms d'appareils partent, jamais leurs adresses.
 */
class CarBluetooth(private val app: App) {
    private val told = ConcurrentHashMap<String, Pair<Long, String>>()
    /** Autoradios dont Android a annoncé la connexion. */
    private val linked = ConcurrentHashMap.newKeySet<String>()

    fun linked(address: String, on: Boolean) { if (on) linked += address.uppercase() else linked -= address.uppercase() }

    /** L'autoradio a pu se connecter avant le lancement de l'appli : Android le sait, par une fonction qu'il ne documente pas. */
    @SuppressLint("MissingPermission")
    private fun connected(address: String): Boolean {
        if (address.isEmpty()) return false
        if (address.uppercase() in linked) return true
        return runCatching {
            val device = app.getSystemService(BluetoothManager::class.java).adapter.getRemoteDevice(address.uppercase())
            BluetoothDevice::class.java.getMethod("isConnected").invoke(device) as Boolean
        }.getOrDefault(false)
    }

    private fun devices() = paired(app).filter { !obdName(it.name) }

    /** À joindre à un envoi ; rien si Home Assistant le sait déjà depuis moins de 20 secondes, sauf avec [force]. */
    fun news(v: Vehicle, force: Boolean = false): List<Pair<String, String>> {
        if (v.link == LinkType.DEMO) return emptyList()
        val s = Live.status.value
        val text = JSONObject().put("on", v.radioAuto).put("radio", v.radioName.ifEmpty { if (v.radio.isEmpty()) "" else "Autoradio" }).put("obd", v.adapterName).put("obd_version", v.adapterVersion).put("app", BuildConfig.VERSION_NAME + " Lite")
            .put("link", connected(v.radio)).put("obd_link", s.running && s.vehicle == v.name && s.adapter.light == Light.OK)
            .put("done", v.radioDone).put("list", JSONArray(devices().map { it.name }.distinct().take(50))).toString()
        val now = System.currentTimeMillis()
        if (!force && told[v.id]?.let { it.second == text && now - it.first in 0 until 20_000 } == true) return emptyList()
        told[v.id] = now to text
        return listOf("bt" to text)
    }

    /** Applique ce qui a été changé dans Home Assistant. Renvoie true s'il reste à lui dire que c'est lu. */
    fun hear(id: String, ha: HaSender): Boolean {
        val wish = runCatching { JSONObject(ha.radio ?: return false) }.getOrNull() ?: return false
        val n = wish.optLong("n"); val name = wish.optString("radio"); var fresh = false
        val found = devices().find { it.name == name }
        try {
            app.store.update { c -> c.copy(vehicles = c.vehicles.map { v ->
                if (v.id != id || n <= v.radioDone) return@map v
                fresh = true
                val next = when {
                    name.isEmpty() -> v.copy(radio = "", radioName = "")
                    name == v.radioName || found == null -> v // dissocié entre-temps : le choix d'avant reste
                    else -> v.copy(radio = found.address, radioName = found.name)
                }
                next.copy(radioAuto = wish.optBoolean("on", v.radioAuto), radioDone = n)
            }) }
        } catch (e: IOException) { Live.log("Bluetooth non enregistré : plus de place ?"); return false }
        if (fresh) { told.remove(id); Live.log("Démarrage automatique changé depuis Home Assistant") }
        return fresh
    }

    /** Un envoi à part, hors lecture : l'état part, et une demande en attente est appliquée puis confirmée. */
    fun exchange(id: String) {
        repeat(2) {
            val c = app.store.config.value; val v = c.vehicles.find { it.id == id && it.named && it.haName.isNotEmpty() } ?: return
            if (HaSender.problem(c.url) != null) return
            val form = news(v, force = true).ifEmpty { return }
            val ha = HaSender(c.url)
            if (ha.sendPatiently(listOf("profileName" to v.name, "phone" to c.phone, "driver" to c.driver.trim()) + form + Payload.mark(v)) != HaSender.Result.Ok || !hear(id, ha)) return
        }
    }
}
