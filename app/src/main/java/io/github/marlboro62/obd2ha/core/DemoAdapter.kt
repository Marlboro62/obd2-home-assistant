package io.github.marlboro62.obd2ha.core

import kotlin.math.sin

/**
 * Adaptateur ELM327 et voiture CAN simulés, pour essayer l'appli sans voiture et pour les tests.
 * Comme un vrai adaptateur, il n'entend un calculateur hors moteur que si l'adresse de réponse est
 * réglée, et ne reçoit ses réponses longues que si le contrôle de flux l'est aussi.
 */
class DemoAdapter(private val clock: () -> Long = System::currentTimeMillis) : Transport {
    @Volatile var ignition = true
    @Volatile var engineOn = true
    @Volatile private var faulty = true
    @Volatile private var open = false
    private var header = "7DF"
    private var receive = ""
    private var flowHeader = ""
    private var flowMode = "0"
    private val start = clock()

    override fun open() { open = true }
    override fun close() { open = false }
    override fun exchange(command: String, timeoutMs: Long): String {
        if (!open) throw java.io.IOException("Déconnecté")
        return answer(command)
    }

    @Synchronized
    fun answer(command: String): String {
        val c = command.trim().uppercase()
        if (c.startsWith("AT")) return adapter(c.substring(2)) + "\r\r"
        if (!ignition) return "NO DATA\r\r"
        val engine = header == "7DF" || header == "7E0"
        if (engine) when (c) {
            "03" -> return (if (faulty) "430201330420" else "4300") + "\r\r"
            "07" -> return (if (faulty) "47010171" else "4700") + "\r\r"
            "0101" -> return (if (faulty) "410182076500" else "410100076561") + "\r\r"
            "0902" -> return long("490201" + VIN.map { c -> "%02X".format(c.code) }.joinToString(""))
            "010C" -> if (!engineOn) return "410C0000\r\r"
            "04" -> { if (engineOn) return "7F0422\r\r"; faulty = false; return "44\r\r" }
        }
        if (engine && faulty && c.startsWith("02") && c.length == 6) {
            val n = c.substring(2, 4).toInt(16)
            val v = when (n) { 0 -> "58180000"; 2 -> "0420"; 0x0C -> "2EE0"; 0x0D -> "5A"; 0x04 -> "99"; 0x05 -> "7D"; else -> return "NO DATA\r\r" }
            return "42" + c.substring(2) + v + "\r\r"
        }
        val data = when {
            engine && receive.isEmpty() -> if (c.startsWith("01")) mode01(c) else ENGINE[c]?.invoke(t())
            header == "743" && receive == "763" -> CLUSTER[c]
            header == "745" && receive == "765" -> TYRES[c]
            else -> null
        } ?: return "NO DATA\r\r"
        val payload = "%02X".format(c.substring(0, 2).toInt(16) + 0x40) + c.substring(2) + data
        val size = payload.length / 2
        if (size <= 7) return payload + "\r\r"
        if (!engine && !(flowMode == "1" && flowHeader == header)) {
            return "%03X\r0:%s\r\r".format(size, payload.substring(0, 12)) // la voiture attend le feu vert
        }
        return long(payload)
    }

    private fun long(payload: String): String {
        val frames = listOf(payload.substring(0, 12)) + payload.substring(12).chunked(14).map { it.padEnd(14, 'A') }
        return "%03X\r".format(payload.length / 2) + frames.mapIndexed { i, f -> "%X:%s".format(i % 16, f) }.joinToString("\r") + "\r\r"
    }

    private fun t() = (clock() - start) / 1000.0

    private fun adapter(a: String): String {
        when {
            a == "Z" -> { header = "7DF"; receive = ""; flowHeader = ""; flowMode = "0"; return "ELM327 v1.5" }
            a == "I" -> return "ELM327 v1.5"
            a == "RV" -> return if (ignition) "14.1V" else "12.4V"
            a == "DPN" -> return "A6"
            a.startsWith("SH") -> header = a.substring(2)
            a.startsWith("CRA") -> receive = a.substring(3)
            a == "AR" -> receive = ""
            a.startsWith("FCSH") -> flowHeader = a.substring(4)
            a.startsWith("FCSM") -> flowMode = a.substring(4)
        }
        return "OK"
    }

    private fun mode01(c: String): String? {
        val pid = c.substring(2).toInt(16)
        if (pid % 0x20 == 0) {
            var mask = 0L
            for (n in MODE01.keys) if (n in pid + 1..pid + 32) mask = mask or (1L shl (32 - (n - pid)))
            if (MODE01.keys.any { it > pid + 32 }) mask = mask or 1L
            return if (mask == 0L) null else "%08X".format(mask)
        }
        return MODE01[pid]?.invoke(t())
    }

    private companion object {
        const val VIN = "VF1ABD2HADEM00001"
        fun b(v: Double) = "%02X".format(v.toInt().coerceIn(0, 255))
        fun w(v: Double) = "%04X".format(v.toInt().coerceIn(0, 65535))
        fun rpm(t: Double) = 1800 + 900 * sin(t / 6)
        fun speed(t: Double) = 60 + 30 * sin(t / 9)

        val MODE01: Map<Int, (Double) -> String> = mapOf(
            0x04 to { t -> b(90 + 40 * sin(t / 5)) }, 0x05 to { _ -> b(129.0) }, 0x06 to { _ -> b(126.0) }, 0x07 to { _ -> b(130.0) },
            0x0B to { t -> b(55 + 20 * sin(t / 5)) }, 0x0C to { t -> w(rpm(t) * 4) }, 0x0D to { t -> b(speed(t)) },
            0x0E to { _ -> b(148.0) }, 0x0F to { _ -> b(65.0) }, 0x10 to { t -> w(1500 + 600 * sin(t / 5)) },
            0x11 to { t -> b(50 + 25 * sin(t / 5)) }, 0x14 to { t -> b(90 + 60 * sin(t)) + "80" }, 0x1F to { t -> w(t) },
            0x2F to { _ -> b(150.0) }, 0x31 to { _ -> w(407.0) }, 0x33 to { _ -> b(101.0) }, 0x42 to { _ -> w(14100.0) }, 0x46 to { _ -> b(48.0) },
        )
        val ENGINE: Map<String, (Double) -> String> = mapOf(
            "222001" to { _ -> w(3520.0) }, "222002" to { t -> w(rpm(t) * 4) }, "222003" to { t -> w(speed(t) * 100) },
            "222005" to { _ -> w(1410.0) }, "222006" to { _ -> "02C7EE" }, "222009" to { _ -> w(1011.0) },
        )
        val CLUSTER = mapOf("222201" to "0FFF008D", "222102" to "03C5")
        val TYRES = mapOf("2176" to "18E6190219101910454648470102")
    }
}
