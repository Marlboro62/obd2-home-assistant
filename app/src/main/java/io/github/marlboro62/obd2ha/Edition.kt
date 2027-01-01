package io.github.marlboro62.obd2ha

import io.github.marlboro62.obd2ha.data.Config

/** Ce qui distingue la Lite de la version complète, publiée à part. */
object Edition {
    const val NAME = "OBD2HA Lite"

    /** Litres et coût dans le carnet. */
    const val COSTS = false

    /** Exigée par Google Play dans la fiche et dans l'appli. */
    const val PRIVACY = "https://github.com/Marlboro62/obd2-home-assistant/blob/main/docs/CONFIDENTIALITE.md"

    const val MORE = "La version complète ajoute : plusieurs voitures, PID constructeur, effacement des codes défaut, consommation, coûts et trajets, dashcam et envoi des vidéos, VPN WireGuard, affichage tête haute, limitations de vitesse, et une même voiture partagée entre deux téléphones."

    /** Une seule voiture, même en reprenant une sauvegarde de la version complète. */
    fun allowed(c: Config): Config = c.copy(vehicles = c.vehicles.take(1), parked = c.parked?.take(1), selected = c.selected.takeIf { it == c.vehicles.firstOrNull()?.id }.orEmpty())
}
