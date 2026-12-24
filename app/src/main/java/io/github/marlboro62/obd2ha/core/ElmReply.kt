package io.github.marlboro62.obd2ha.core

/** Décodage des réponses d'un adaptateur ELM327 (écho, espaces et en-têtes coupés). */
object ElmReply {
    private val ERRORS = listOf(
        "NO DATA", "UNABLE TO CONNECT", "CAN ERROR", "BUS ERROR", "BUS BUSY", "DATA ERROR",
        "STOPPED", "BUFFER FULL", "FB ERROR", "LV RESET", "ACT ALERT", "ERROR",
    )
    private val FRAME = Regex("^[0-9A-F]:[0-9A-F]*$")
    private val LENGTH = Regex("^[0-9A-F]{3}$")
    private val HEX = Regex("^([0-9A-F]{2})+$")

    fun lines(raw: String, command: String): List<String> = raw.replace(">", "").split('\r', '\n')
        .map { it.trim().uppercase() }
        .filter { it.isNotEmpty() && it.replace(" ", "") != command.uppercase() }
        .filterNot { it.startsWith("SEARCHING") || it.startsWith("BUS INIT: OK") || it == "BUS INIT: ...OK" }

    fun error(lines: List<String>): String? = lines.firstOrNull { l -> l == "?" || ERRORS.any { it in l } }

    /** Réponses complètes en hexadécimal ; les trames numérotées d'une longue réponse sont réassemblées. */
    fun messages(lines: List<String>): List<String> {
        val out = mutableListOf<String>()
        var length: Int? = null
        var long: StringBuilder? = null
        var next = 0
        fun close() {
            long?.let { b ->
                val wanted = (length ?: (b.length / 2)) * 2
                // Trame perdue : une réponse incomplète donnerait de fausses valeurs
                if (b.length >= wanted) out += b.substring(0, wanted)
            }
            long = null; length = null
        }
        for (l in lines.map { it.replace(" ", "") }) {
            when {
                FRAME.matches(l) -> {
                    val n = l[0].digitToInt(16)
                    val data = l.substring(2)
                    val b = long
                    when {
                        b == null && n == 0 -> { long = StringBuilder(data); next = 1 }
                        b != null && n == next % 16 -> { b.append(data); next++ }
                        else -> { long = null; length = null } // trames mélangées : on préfère ne rien lire
                    }
                }
                LENGTH.matches(l) -> { close(); length = l.toInt(16) }
                HEX.matches(l) -> { close(); out += l }
            }
        }
        close()
        return out
    }

    /** Octets de données qui suivent l'écho de [request] (« 222006 » → « 622006… »), ou null. */
    fun data(lines: List<String>, request: String): IntArray? = allData(lines, request).firstOrNull()

    fun allData(lines: List<String>, request: String): List<IntArray> {
        val head = "%02X".format(request.substring(0, 2).toInt(16) + 0x40) + request.substring(2)
        return messages(lines).filter { it.startsWith(head) }.map { bytes(it.substring(head.length)) }
    }

    fun bytes(hex: String): IntArray = hex.chunked(2).filter { it.length == 2 }.map { it.toInt(16) }.toIntArray()

    /** PID annoncés par le masque de 4 octets (réponse à 0100, 0120…). */
    fun supported(mask: IntArray, base: Int): Set<Int> = (0 until minOf(32, mask.size * 8))
        .filter { (mask[it / 8] shr (7 - it % 8)) and 1 == 1 }.map { base + it + 1 }.toSet()
}
