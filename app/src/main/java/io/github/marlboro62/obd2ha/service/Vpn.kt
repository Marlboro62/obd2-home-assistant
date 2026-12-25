package io.github.marlboro62.obd2ha.service

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import io.github.marlboro62.obd2ha.data.Config
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/** Réseaux du téléphone : [wifi] seulement s'il mène à Internet, celui d'un adaptateur OBD2 ne compte pas. */
data class Net(val online: Boolean, val wifi: Boolean, val vpn: Boolean)

/**
 * Allume et coupe un tunnel de l'appli WireGuard officielle, le temps d'un trajet ou d'un envoi.
 * Les clés restent dans WireGuard, et un tunnel allumé par quelqu'un d'autre n'est jamais coupé.
 */
class Vpn(private val context: Context, private val scope: CoroutineScope, private val config: () -> Config) {
    // Remplacés dans les tests
    var net: () -> Net = { read(context) }
    var ready: () -> Boolean = { installed(context) && allowed(context) }
    var order: (Boolean, String) -> Unit = { up, tunnel ->
        context.sendBroadcast(Intent(if (up) "$APP.action.SET_TUNNEL_UP" else "$APP.action.SET_TUNNEL_DOWN")
            .setComponent(ComponentName(APP, "$APP.model.TunnelManager\$IntentReceiver")).putExtra("tunnel", tunnel).addFlags(Intent.FLAG_RECEIVER_FOREGROUND))
    }
    var clock: () -> Long = System::currentTimeMillis

    val state = MutableStateFlow(Line())
    private val holders = ConcurrentHashMap<String, Boolean>()
    private val prefs = context.getSharedPreferences("vpn", Context.MODE_PRIVATE)
    /** Tunnel allumé par l'appli, retenu même si Android la ferme. */
    private var mine: String
        get() = prefs.getString("mine", "").orEmpty()
        set(v) { prefs.edit().putString("mine", v).apply() }
    private var seen = false
    private var asked = 0L
    private var tries = 0
    private var until = 0L
    private var looping = false

    /** [who] a besoin du tunnel. [force] : même en Wi-Fi, pour un essai. */
    fun hold(who: String, force: Boolean = false) { holders[who] = force; tries = 0; asked = 0; watch() }

    fun release(who: String) { if (holders.remove(who) != null && holders.isEmpty()) until = clock() + GRACE }

    /** Attend le tunnel s'il est nécessaire. Renvoie faux s'il n'est pas venu à temps. */
    suspend fun await(ms: Long = 12_000): Boolean {
        val end = clock() + ms
        while (needed(net()) && !net().vpn) { if (!ready() || clock() > end) return false; delay(200) }
        return true
    }

    private fun needed(n: Net): Boolean {
        val c = config()
        if (!c.vpn || holders.isEmpty() && clock() >= until) return false
        return c.vpnWifi || !n.wifi || holders.values.any { it }
    }

    /** Suit le réseau tant que quelqu'un a besoin du tunnel, puis le coupe. Sert aussi à couper un tunnel oublié. */
    @Synchronized fun watch() {
        if (looping || holders.isEmpty() && mine.isEmpty()) return
        looping = true
        scope.launch { while (true) { step(); if (over()) break; delay(1_000) } }
    }

    @Synchronized private fun over(): Boolean = (holders.isEmpty() && mine.isEmpty() && clock() >= until).also { if (it) { looping = false; state.value = Line() } }

    @Synchronized fun step() {
        val c = config(); val n = net(); val now = clock()
        if (n.vpn) seen = true
        else if (seen) { seen = false; mine = "" } // Coupé, par nous ou par quelqu'un d'autre
        if (!needed(n)) {
            if (mine.isNotEmpty()) { Live.log("VPN : tunnel coupé"); runCatching { order(false, mine) }; mine = "" }
            asked = 0; tries = 0
            state.value = if (c.vpn && n.wifi) Line(Light.OK, "Pas nécessaire en Wi-Fi") else Line()
            return
        }
        if (n.vpn) { if (tries > 0) Live.log("VPN : tunnel actif"); tries = 0; asked = 0; state.value = Line(Light.OK, "Tunnel actif"); return }
        if (!ready()) { state.value = Line(Light.ERROR, "WireGuard absent ou non autorisé, voir Réglages > VPN"); return }
        if (c.vpnTunnel.isBlank()) { state.value = Line(Light.ERROR, "Nom du tunnel à indiquer dans Réglages > VPN"); return }
        if (!n.online) { state.value = Line(Light.WAIT, "En attente du réseau"); return }
        if (asked == 0L || now - asked >= RETRY) {
            asked = now; tries++; mine = c.vpnTunnel
            if (tries <= 3) Live.log("VPN : démarrage du tunnel demandé à WireGuard")
            try { order(true, c.vpnTunnel) } catch (e: SecurityException) { state.value = Line(Light.ERROR, "WireGuard refuse l'ordre, voir Réglages > VPN"); return }
        }
        state.value = if (tries > 1) Line(Light.ERROR, "Le tunnel ne démarre pas, voir Réglages > VPN") else Line(Light.WAIT, "Démarrage du tunnel…")
    }

    companion object {
        const val APP = "com.wireguard.android"
        const val PERMISSION = "$APP.permission.CONTROL_TUNNELS"
        /** Nom accepté par WireGuard. */
        val NAME = Regex("[a-zA-Z0-9_=+.-]{1,15}")
        private const val RETRY = 30_000L
        /** Le temps des derniers envois, avant qu'Android n'endorme l'appli. */
        private const val GRACE = 5_000L

        fun installed(c: Context) = try { c.packageManager.getPackageInfo(APP, 0); true } catch (e: PackageManager.NameNotFoundException) { false }
        fun allowed(c: Context) = c.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

        @Suppress("DEPRECATION") // Le seul moyen de voir le Wi-Fi quand le réseau par défaut est le VPN
        fun read(c: Context): Net {
            val m = c.getSystemService(ConnectivityManager::class.java)
            val all = m.allNetworks.mapNotNull { m.getNetworkCapabilities(it) }
            val (vpn, plain) = all.partition { it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) }
            val useful = plain.filter { it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) }
            return Net(useful.isNotEmpty(), useful.any { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) }, vpn.isNotEmpty())
        }
    }
}
