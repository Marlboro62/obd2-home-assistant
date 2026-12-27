package io.github.marlboro62.obd2ha.core

/** Mesures propres aux moteurs Peugeot et Citroën (Bosch EDC17), lues seulement si l'option de la voiture est cochée. */
object PeugeotPids {
    /** Adresse du calculateur moteur, et celle de sa réponse. */
    const val ASK = "6A8"
    const val ANSWER = "688"

    // 0 ou 65535 : la valeur n'est pas renseignée. La division par zéro l'écarte alors
    private const val KELVIN = "((A*256+B)-2731)/10/MIN(1;A*256+B)/MIN(1;65535-(A*256+B))"

    val ALL = listOf(
        Pid("k22d415", "Température du liquide de refroidissement (Peugeot)", "22D415", KELVIN, "°C", true),
        Pid("k22d47d", "Température d'huile moteur (Peugeot)", "22D47D", KELVIN, "°C", true),
        Pid("k22d49c", "Kilométrage (Peugeot)", "22D49C", "A*16777216+B*65536+C*256+D", "km", true),
    )
}
