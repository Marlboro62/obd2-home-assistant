package io.github.marlboro62.obd2ha.core

/** PID OBD2 normalisés (service 01), dans les unités du système métrique. */
object StandardPids {
    // Clé sans zéro de tête (« kc », « k5 »).
    private fun p(code: String, name: String, eq: String, unit: String, slow: Boolean = false, key: String = "k" + code.toInt(16).toString(16)) =
        Pid(key, name, "01$code", eq, unit, slow)

    val ALL: List<Pid> = buildList {
        add(p("0C", "Régime moteur", "(A*256+B)/4", "tr/min"))
        add(p("0D", "Vitesse du véhicule", "A", "km/h"))
        add(p("04", "Charge moteur", "A*100/255", "%"))
        add(p("11", "Position des gaz", "A*100/255", "%"))
        add(p("0B", "Pression du collecteur d'admission", "A", "kPa"))
        add(p("10", "Débit massique d'air", "(A*256+B)/100", "g/s"))
        add(p("0E", "Avance à l'allumage", "A/2-64", "°"))
        add(p("05", "Température du liquide de refroidissement", "A-40", "°C", true))
        add(p("0F", "Température d'air d'admission", "A-40", "°C", true))
        add(p("06", "Correction carburant banc 1 court terme", "A*100/128-100", "%"))
        add(p("07", "Correction carburant banc 1 long terme", "A*100/128-100", "%", true))
        add(p("08", "Correction carburant banc 2 court terme", "A*100/128-100", "%"))
        add(p("09", "Correction carburant banc 2 long terme", "A*100/128-100", "%", true))
        add(p("0A", "Pression carburant", "A*3", "kPa"))
        for (i in 0..7) {
            val code = "%02X".format(0x14 + i)
            val lieu = "banc ${i / 4 + 1} capteur ${i % 4 + 1}"
            add(p(code, "Tension O2 $lieu", "A/200", "V", key = "kff12" + code.lowercase()))
            // B = 255 : cette sonde ne sert pas à la correction. La division par zéro écarte alors la valeur
            add(p(code, "Correction carburant $lieu", "(B*100/128-100)/MIN(1;255-B)", "%"))
        }
        add(p("1F", "Durée depuis le démarrage", "A*256+B", "s", true))
        add(p("21", "Distance avec voyant moteur allumé", "A*256+B", "km", true))
        add(p("22", "Pression rampe carburant (relative)", "(A*256+B)*0.079", "kPa"))
        add(p("23", "Pression rampe carburant", "(A*256+B)*10", "kPa"))
        add(p("24", "Lambda sonde banc 1 capteur 1", "(A*256+B)/32768", ""))
        add(p("2C", "EGR commandée", "A*100/255", "%"))
        add(p("2D", "Erreur EGR", "A*100/128-100", "%"))
        add(p("2E", "Purge EVAP commandée", "A*100/255", "%", true))
        add(p("2F", "Niveau de carburant", "A*100/255", "%", true))
        add(p("30", "Démarrages à chaud depuis effacement des codes", "A", "", true))
        add(p("31", "Distance depuis effacement des codes", "A*256+B", "km", true))
        add(p("33", "Pression barométrique", "A", "kPa", true))
        for (i in 0..3) {
            val code = "%02X".format(0x3C + i)
            add(p(code, "Température catalyseur banc ${i % 2 + 1} capteur ${i / 2 + 1}", "(A*256+B)/10-40", "°C", true))
        }
        add(p("42", "Tension du module de contrôle", "(A*256+B)/1000", "V"))
        add(p("43", "Charge moteur absolue", "(A*256+B)*100/255", "%"))
        add(p("44", "Lambda commandé", "(A*256+B)/32768", ""))
        add(p("45", "Position relative des gaz", "A*100/255", "%"))
        add(p("46", "Température de l'air ambiant", "A-40", "°C", true))
        add(p("47", "Position absolue des gaz B", "A*100/255", "%"))
        add(p("49", "Position pédale d'accélérateur D", "A*100/255", "%"))
        add(p("4A", "Position pédale d'accélérateur E", "A*100/255", "%"))
        add(p("4C", "Commande actionneur papillon", "A*100/255", "%"))
        add(p("4D", "Durée avec voyant moteur allumé", "A*256+B", "min", true))
        add(p("4E", "Durée depuis effacement des codes", "A*256+B", "min", true))
        add(p("52", "Taux d'éthanol", "A*100/255", "%", true))
        add(p("59", "Pression rampe carburant absolue", "(A*256+B)*10", "kPa"))
        add(p("5A", "Position relative de la pédale", "A*100/255", "%"))
        add(p("5B", "Durée de vie batterie hybride", "A*100/255", "%", true))
        // 0 : des voitures annoncent cette mesure sans avoir la sonde (−40 °C). La division par zéro écarte alors la valeur
        add(p("5C", "Température d'huile moteur", "(A-40)/MIN(1;A)", "°C", true))
        add(p("5D", "Calage de l'injection", "(A*256+B)/128-210", "°"))
        add(p("5E", "Débit carburant", "(A*256+B)/20", "L/h"))
        add(p("61", "Couple demandé", "A-125", "%"))
        add(p("62", "Couple moteur réel", "A-125", "%"))
        add(p("63", "Couple moteur de référence", "A*256+B", "Nm", true))
        // Pression absolue lue par la première sonde ; zéro veut dire qu'elle n'est pas renseignée
        add(p("70", "Pression de suralimentation", "(D*256+E)/32/MIN(1;D*256+E)", "kPa"))
        add(p("A2", "Carburant injecté par cylindre", "(A*256+B)/32", "mg/coup"))
        add(p("A6", "Odomètre", "(A*16777216+B*65536+C*256+D)/10", "km", true))
    }

    const val KEY_VOLTAGE = "kff1238"
    const val KEY_GPS_SPEED = "kff1001"
    const val KEY_LON = "kff1005"
    const val KEY_LAT = "kff1006"
    const val KEY_BEARING = "kff1007"
    const val KEY_ALTITUDE = "kff1010"
    const val KEY_ACCURACY = "kff1239"

    /**
     * Mesures dont la valeur maximale est possible : 100 %, compteurs bloqués au bout, lambda à 2,
     * collecteur d'un moteur turbo au-delà de 255 kPa. Pour les autres, des octets tous à FF veulent dire « pas de donnée ».
     */
    private val FULL = setOf(
        "k4", "k11", "k2c", "k2e", "k2f", "k45", "k47", "k49", "k4a", "k4c", "k52", "k5a", "k5b",
        "k21", "k30", "k31", "k1f", "k4d", "k4e", "k24", "k44", "k2d", "kb", "ka",
    ) + (0x14..0x1B).map { "kff12%02x".format(it) }
    private val BLANK: Map<Pid, Double> by lazy {
        ALL.filter { it.key !in FULL }.mapNotNull { p -> p.formula?.eval(IntArray(8) { 0xFF })?.let { p to it } }.toMap()
    }

    /** Le calculateur n'a pas la donnée (255 km/h, 16 383 tr/min…) : une hybride à l'arrêt, un réveil de la voiture. */
    fun missing(pid: Pid, value: Double): Boolean = BLANK[pid] == value

    fun number(pid: Pid): Int = pid.request.substring(2).toInt(16)
}
