package io.github.marlboro62.obd2ha

import io.github.marlboro62.obd2ha.data.Config

/** Édition Lite ou complète : un seul code, choisi à la compilation. */
object Edition {
    /** Modifiable pour les tests seulement. */
    @Volatile var lite: Boolean = BuildConfig.LITE

    val name: String get() = if (lite) "OBD2HA Lite" else "OBD2HA"

    /** Exigée par Google Play dans la fiche et dans l'appli. */
    const val PRIVACY = "https://github.com/Marlboro62/obd2-home-assistant/blob/main/docs/CONFIDENTIALITE.md"

    const val MORE = "La version complète ajoute : plusieurs voitures, PID constructeur, effacement des codes défaut, consommation, coûts et trajets, dashcam et envoi des vidéos, VPN WireGuard, tableaux de bord, tête haute, limitations de vitesse, et une même voiture partagée entre deux téléphones."

    /** Réglages permis par l'édition, d'où qu'ils viennent : écran, fichier ou sauvegarde de la version complète. */
    fun allowed(c: Config): Config = if (!lite) c else c.copy(
        vehicles = c.vehicles.take(1).map { if (it.pids.isEmpty()) it else it.copy(pids = emptyList()) },
        selected = c.selected.takeIf { it == c.vehicles.firstOrNull()?.id }.orEmpty(),
        look = Config().look, nightLook = "", limits = false, logTrips = false, cam = false,
        vpn = false, vpnTunnel = "", vpnTunnel2 = "", vpnWifi = false,
    )
}
