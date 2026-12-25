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
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/** Réseaux du téléphone : [wifi] seulement s'il mène à Internet, celui d'un adaptateur OBD2 ne compte pas. */
data class Net(val online: Boolean, val wifi: Boolean, val vpn: Boolean)

/**
 * Allume et coupe un tunnel de l'appli WireGuard officielle, le temps d'un trajet ou d'un envoi, et passe au tunnel de secours si le premier tombe.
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
    /** Home Assistant se laisse-t-il joindre par le réseau du moment ? null si on ne peut pas le dire. */
    var probe: () -> Boolean? = { reach(config().url) }
    var clock: () -> Long = System::currentTimeMillis

    val state = MutableStateFlow(Line())
    /** [force] : même en Wi-Fi. [only] : ce tunnel et aucun autre, pour un essai. */
    private class Need(val force: Boolean, val only: String?)
    private val holders = ConcurrentHashMap<String, Need>()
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
    /** Chemin suivi : premier tunnel, secours, puis connexion directe. */
    private var route = 0
    private var fails = 0
    private var probed = 0L
    private var good = false
    /** Tout a été essayé : on ne change plus de chemin avant cette heure. */
    private var hush = 0L

    /** [who] a besoin du tunnel. */
    fun hold(who: String, force: Boolean = false, only: String? = null) {
        synchronized(this) { if (holders.isEmpty()) restart(); holders[who] = Need(force, only) }
        watch()
    }

    fun release(who: String) { if (holders.remove(who) != null && holders.isEmpty()) until = clock() + GRACE }

    private fun restart() { route = 0; hush = 0; asked = 0; tries = 0; fails = 0; good = false; probed = 0 }

    /** Attend un chemin qui marche, si un tunnel est nécessaire. Renvoie faux s'il n'est pas venu à temps. */
    suspend fun await(ms: Long = if (config().vpnTunnel2.isBlank()) 15_000 else 40_000): Boolean {
        val end = clock() + ms
        while (true) {
            val n = net()
            if (!needed(n) || n.vpn && mine.isEmpty() || good || routes().getOrNull(route) == "") return true
            if (!ready() || clock() > end) return false
            delay(200)
        }
    }

    /** Fin d'un essai : coupe tout de suite, et attend que ce soit fait. */
    suspend fun cut(who: String) {
        release(who); until = 0; step()
        repeat(40) { if (holders.isNotEmpty() || !net().vpn) return; delay(200) }
    }

    /** Ce que Home Assistant affiche : « VPN maison », « HTTPS » ou « HTTP ». */
    fun via(): String = when {
        net().vpn -> "VPN $mine".trim()
        config().url.startsWith("https://", true) -> "HTTPS"
        else -> "HTTP"
    }

    /** Sans tunnel, seulement en https : la position ne part jamais en clair faute de VPN. */
    private fun routes(): List<String> {
        val c = config()
        holders.values.firstNotNullOfOrNull { it.only }?.let { return listOf(it) }
        val names = listOf(c.vpnTunnel, c.vpnTunnel2).filter { it.isNotBlank() }.distinct()
        return if (names.isNotEmpty() && c.url.startsWith("https://", true)) names + "" else names
    }

    private fun needed(n: Net): Boolean {
        val c = config()
        if (!c.vpn || holders.isEmpty() && clock() >= until) return false
        return c.vpnWifi || !n.wifi || holders.values.any { it.force }
    }

    /** Suit le réseau tant que quelqu'un a besoin du tunnel, puis le coupe. Sert aussi à couper un tunnel oublié. */
    @Synchronized fun watch() {
        if (looping || holders.isEmpty() && mine.isEmpty()) return
        looping = true
        scope.launch { while (true) { step(); check(); if (over()) break; delay(1_000) } }
    }

    @Synchronized private fun over(): Boolean = (holders.isEmpty() && mine.isEmpty() && clock() >= until).also { if (it) { looping = false; state.value = Line() } }

    @Synchronized fun step() {
        val c = config(); val n = net(); val now = clock()
        if (n.vpn) seen = true
        // Coupé, par nous ou par quelqu'un d'autre. Pendant un démarrage, c'est seulement le passage d'un tunnel à l'autre
        else if (seen) { seen = false; good = false; if (asked == 0L) mine = "" }
        if (!needed(n)) {
            if (mine.isNotEmpty()) { Live.log("VPN : tunnel $mine coupé"); runCatching { order(false, mine) }; mine = "" }
            restart()
            state.value = if (c.vpn && n.wifi) Line(Light.OK, "Pas nécessaire en Wi-Fi") else Line()
            return
        }
        val all = routes(); val name = all.getOrNull(route.coerceIn(0, (all.size - 1).coerceAtLeast(0)))
        if (name == "") {
            if (mine.isNotEmpty()) { runCatching { order(false, mine) }; mine = "" }
            state.value = Line(Light.WAIT, "Tunnels injoignables, connexion directe")
            if (now >= hush) { restart() }
            return
        }
        // Allumé par quelqu'un d'autre : on s'en sert, sans y toucher
        if (n.vpn && mine.isEmpty()) { state.value = Line(Light.OK, "Tunnel actif"); return }
        if (!ready()) { state.value = Line(Light.ERROR, "WireGuard absent ou non autorisé, voir Réglages > VPN"); return }
        if (name == null) { state.value = Line(Light.ERROR, "Nom du tunnel à indiquer dans Réglages > VPN"); return }
        if (!n.online) { asked = 0; state.value = Line(Light.WAIT, "En attente du réseau"); return }
        val change = mine != name
        // Juste après un changement, le VPN visible peut encore être l'ancien
        if (n.vpn && !change && (asked == 0L || now - asked >= SWITCH)) {
            if (asked != 0L) { Live.log("VPN : tunnel $name actif"); asked = 0; probed = 0; fails = 0 }
            tries = 0
            state.value = if (fails >= FAILS) Line(Light.ERROR, "Tunnel $name actif, mais Home Assistant ne répond pas")
                else Line(Light.OK, if (name == c.vpnTunnel2) "Tunnel de secours actif ($name)" else "Tunnel $name actif")
            return
        }
        if (change || asked == 0L || now - asked >= RETRY) {
            asked = now; if (change) { tries = 0; good = false }; tries++; mine = name
            if (tries <= 3) Live.log("VPN : démarrage de $name demandé à WireGuard")
            // Allumer un tunnel coupe de lui-même le précédent dans WireGuard
            try { order(true, name) } catch (e: SecurityException) { state.value = Line(Light.ERROR, "WireGuard refuse l'ordre, voir Réglages > VPN"); return }
        } else if (now - asked >= START && next("ne démarre pas")) return
        state.value = if (tries > 1) Line(Light.ERROR, "Le tunnel $name ne démarre pas, voir Réglages > VPN") else Line(Light.WAIT, "Démarrage du tunnel $name…")
    }

    /** Un tunnel peut rester allumé alors que son serveur ne répond plus : seul un essai le dit. */
    fun check() {
        val tunnel = synchronized(this) {
            val now = clock()
            if (!net().let { needed(it) && it.vpn && it.online } || mine.isEmpty() || asked != 0L || now - probed < if (fails > 0 || !good) 3_000 else 30_000) return
            probed = now; mine
        }
        val ok = probe()
        synchronized(this) {
            if (tunnel != mine || asked != 0L) return
            if (ok != false) { fails = 0; good = true } else { good = false; if (++fails >= FAILS) next("ne mène plus à Home Assistant") }
        }
    }

    /** Passe au chemin suivant. Après un tour complet, Home Assistant est sans doute arrêté : on attend avant de recommencer. */
    private fun next(why: String): Boolean {
        val all = routes(); val now = clock()
        if (all.size < 2 || now < hush) return false
        Live.log("VPN : le tunnel ${all.getOrNull(route)} $why")
        route++; asked = 0; tries = 0; fails = 0; good = false; probed = 0
        if (route >= all.size) route = 0
        if (route == 0 || all[route] == "") hush = now + HUSH
        return true
    }

    companion object {
        const val APP = "com.wireguard.android"
        const val PERMISSION = "$APP.permission.CONTROL_TUNNELS"
        /** Nom accepté par WireGuard. */
        val NAME = Regex("[a-zA-Z0-9_=+.-]{1,15}")
        private const val RETRY = 30_000L
        /** Sans tunnel au bout de ce temps, on passe au suivant. */
        private const val START = 10_000L
        private const val SWITCH = 3_000L
        private const val FAILS = 3
        private const val HUSH = 300_000L
        /** Le temps des derniers envois, avant qu'Android n'endorme l'appli. */
        private const val GRACE = 5_000L

        fun installed(c: Context) = try { c.packageManager.getPackageInfo(APP, 0); true } catch (e: PackageManager.NameNotFoundException) { false }
        fun allowed(c: Context) = c.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

        /** Une simple ouverture de connexion, sans rien envoyer. */
        fun reach(address: String): Boolean? {
            val u = try { URL(address.substringBefore('#')) } catch (e: Exception) { return null }
            return try { Socket().use { it.connect(InetSocketAddress(u.host, if (u.port > 0) u.port else u.defaultPort), 4_000) }; true } catch (e: IOException) { false }
        }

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
