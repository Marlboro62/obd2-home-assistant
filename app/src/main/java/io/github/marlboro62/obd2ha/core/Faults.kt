package io.github.marlboro62.obd2ha.core

data class Fault(val code: String, val kind: Kind) {
    enum class Kind(val mode: String, val label: String) { STORED("03", "Confirmé"), PENDING("07", "En attente"), PERMANENT("0A", "Permanent") }

    val text: String get() = TEXTS[code] ?: if (maker) "Code propre au constructeur" else "Description non disponible"
    /** Signification envoyée à Home Assistant ; un code qui n'est pas confirmé le dit. */
    val meaning: String get() = text + if (kind == Kind.STORED) "" else " (${kind.label.lowercase()})"
    private val maker: Boolean get() = when (code[0]) {
        'P' -> code[1] == '1' || code[1] == '3' && code[2] < '4'
        else -> code[1] == '1' || code[1] == '2'
    }

    companion object {
        /** Codes d'une réponse. En CAN, le premier octet donne leur nombre ; sur une ligne K, des zéros complètent la réponse. */
        fun decode(data: List<IntArray>, isCan: Boolean): List<String> = data.flatMap { bytes ->
            val pairs = (if (isCan) bytes.drop(1) else bytes.toList()).chunked(2).filter { it.size == 2 }
            (if (isCan) pairs.take(bytes.firstOrNull() ?: 0) else pairs).filter { (a, b) -> a != 0 || b != 0 }
                .map { (a, b) -> "PCBU"[a shr 6].toString() + "%d%X%02X".format((a shr 4) and 3, a and 15, b) }
        }.distinct()

        private val TEXTS = """
P0010 Commande de déphaseur d'admission : circuit
P0011 Calage d'arbre à cames d'admission trop avancé
P0016 Vilebrequin et arbre à cames mal synchronisés
P0030 Chauffage de sonde O2 amont : circuit
P0087 Pression de carburant trop basse
P0088 Pression de carburant trop haute
P0100 Débitmètre d'air : circuit
P0101 Débitmètre d'air : valeur incohérente
P0102 Débitmètre d'air : signal trop bas
P0103 Débitmètre d'air : signal trop haut
P0105 Capteur de pression d'admission : circuit
P0106 Capteur de pression d'admission : valeur incohérente
P0107 Capteur de pression d'admission : signal trop bas
P0108 Capteur de pression d'admission : signal trop haut
P0110 Température d'air d'admission : circuit
P0112 Température d'air d'admission : signal trop bas
P0113 Température d'air d'admission : signal trop haut
P0115 Température du liquide de refroidissement : circuit
P0116 Température du liquide de refroidissement : valeur incohérente
P0117 Température du liquide de refroidissement : signal trop bas
P0118 Température du liquide de refroidissement : signal trop haut
P0120 Position de papillon : circuit
P0121 Position de papillon : valeur incohérente
P0122 Position de papillon : signal trop bas
P0123 Position de papillon : signal trop haut
P0125 Moteur trop froid pour la régulation du mélange
P0128 Moteur trop long à chauffer (thermostat)
P0130 Sonde O2 amont : circuit
P0131 Sonde O2 amont : tension trop basse
P0132 Sonde O2 amont : tension trop haute
P0133 Sonde O2 amont : réponse trop lente
P0134 Sonde O2 amont : aucune activité
P0135 Sonde O2 amont : chauffage
P0136 Sonde O2 aval : circuit
P0137 Sonde O2 aval : tension trop basse
P0138 Sonde O2 aval : tension trop haute
P0139 Sonde O2 aval : réponse trop lente
P0140 Sonde O2 aval : aucune activité
P0141 Sonde O2 aval : chauffage
P0170 Correction du mélange anormale
P0171 Mélange trop pauvre
P0172 Mélange trop riche
P0174 Mélange trop pauvre (rangée 2)
P0175 Mélange trop riche (rangée 2)
P0200 Injecteurs : circuit
P0201 Injecteur 1 : circuit
P0202 Injecteur 2 : circuit
P0203 Injecteur 3 : circuit
P0204 Injecteur 4 : circuit
P0217 Moteur en surchauffe
P0219 Surrégime du moteur
P0230 Pompe à carburant : circuit de commande
P0234 Suralimentation trop forte
P0235 Capteur de pression de suralimentation : circuit
P0243 Électrovanne de décharge du turbo : circuit
P0299 Suralimentation insuffisante
P0300 Ratés d'allumage sur plusieurs cylindres
P0301 Ratés d'allumage, cylindre 1
P0302 Ratés d'allumage, cylindre 2
P0303 Ratés d'allumage, cylindre 3
P0304 Ratés d'allumage, cylindre 4
P0305 Ratés d'allumage, cylindre 5
P0306 Ratés d'allumage, cylindre 6
P0325 Capteur de cliquetis : circuit
P0327 Capteur de cliquetis : signal trop bas
P0328 Capteur de cliquetis : signal trop haut
P0335 Capteur de vilebrequin : circuit
P0336 Capteur de vilebrequin : signal incohérent
P0340 Capteur d'arbre à cames : circuit
P0341 Capteur d'arbre à cames : signal incohérent
P0350 Bobine d'allumage : circuit
P0351 Bobine d'allumage A : circuit
P0352 Bobine d'allumage B : circuit
P0353 Bobine d'allumage C : circuit
P0354 Bobine d'allumage D : circuit
P0380 Bougies de préchauffage : circuit
P0400 Recyclage des gaz (EGR) : débit anormal
P0401 Recyclage des gaz (EGR) : débit insuffisant
P0402 Recyclage des gaz (EGR) : débit excessif
P0403 Recyclage des gaz (EGR) : circuit de commande
P0410 Injection d'air secondaire
P0411 Injection d'air secondaire : débit incorrect
P0420 Catalyseur : efficacité insuffisante
P0430 Catalyseur : efficacité insuffisante (rangée 2)
P0440 Vapeurs de carburant : anomalie du circuit
P0441 Vapeurs de carburant : débit de purge incorrect
P0442 Vapeurs de carburant : petite fuite
P0443 Vapeurs de carburant : électrovanne de purge
P0446 Vapeurs de carburant : mise à l'air
P0455 Vapeurs de carburant : fuite importante
P0460 Jauge de carburant : circuit
P0480 Ventilateur de refroidissement 1 : circuit
P0500 Capteur de vitesse du véhicule
P0505 Régulation du ralenti
P0506 Ralenti trop bas
P0507 Ralenti trop haut
P0520 Capteur de pression d'huile : circuit
P0530 Capteur de pression de climatisation : circuit
P0560 Tension électrique anormale
P0562 Tension électrique trop basse
P0563 Tension électrique trop haute
P0600 Liaison de communication interne
P0601 Calculateur moteur : erreur de mémoire
P0605 Calculateur moteur : erreur de mémoire morte
P0606 Calculateur moteur : défaut du processeur
P0620 Alternateur : circuit de commande
P0700 Défaut signalé par la boîte de vitesses
P2002 Filtre à particules : efficacité insuffisante
P2263 Suralimentation : performance anormale
U0100 Communication perdue avec le calculateur moteur
U0101 Communication perdue avec la boîte de vitesses
U0121 Communication perdue avec l'ABS
U0140 Communication perdue avec le boîtier d'habitacle
""".trim().lines().associate { it.substringBefore(' ') to it.substringAfter(' ') }
    }
}

/** Ce que dit le calculateur moteur. */
data class FaultReport(
    /** Voyant moteur demandé allumé, ou null si la voiture ne le dit pas. */
    val lamp: Boolean?,
    /** Nombre de codes confirmés annoncé à part, pour repérer une lecture incomplète. */
    val announced: Int?,
    /** Null : la voiture n'a pas répondu à la demande des codes confirmés. */
    val stored: List<Fault>?,
    val others: List<Fault>,
    /** Contrôles antipollution que la voiture sait faire. */
    val checks: List<Check> = emptyList(),
) {
    /** La voiture a répondu : « aucun code » veut vraiment dire aucun code. */
    val known: Boolean get() = stored != null || announced == 0
    val all: List<Fault> get() = stored.orEmpty() + others
    val complete: Boolean get() = if (stored == null) announced == 0 else announced == null || announced <= stored.size
}
