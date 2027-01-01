package io.github.marlboro62.obd2ha.service

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.IntentCompat
import io.github.marlboro62.obd2ha.App

/**
 * Démarrage sans ouvrir l'appli : l'autoradio ou le kit mains libres choisi pour une voiture vient de se connecter au téléphone.
 * Android réveille l'appli pour ce message, même téléphone verrouillé.
 */
class CarRadio : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val address = IntentCompat.getParcelableExtra(i, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)?.address ?: return
        val app = c.applicationContext as App
        val car = app.store.config.value.vehicles.find { it.radio.equals(address, ignoreCase = true) } ?: return
        when (i.action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> {
                app.bluetooth.linked(address, true)
                if (car.radioAuto) start(app, car.id, car.name)
                // Peut-être réactivé depuis Home Assistant : la réponse le dit
                val wait = goAsync()
                app.tellBluetooth(car.id, { runCatching { wait?.finish() } }) {
                    if (!car.radioAuto && app.store.config.value.vehicles.find { it.id == car.id }?.radioAuto == true) start(app, car.id, car.name)
                }
            }
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                app.bluetooth.linked(address, false)
                ObdService.radioLost(car.id)
                val wait = goAsync()
                app.tellBluetooth(car.id, { runCatching { wait?.finish() } }) { }
            }
        }
    }

    private fun start(app: App, id: String, name: String) {
        Live.log("Bluetooth de $name connecté : démarrage")
        try { ObdService.radio(app, id) } catch (e: Exception) {
            Live.log("Démarrage automatique refusé par Android : ${e.javaClass.simpleName}")
            ObdService.offer(app, name)
        }
    }
}
