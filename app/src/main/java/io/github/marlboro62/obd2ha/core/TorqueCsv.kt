package io.github.marlboro62.obd2ha.core

/** Listes de PID personnalisés au format de Torque (« Name,ShortName,ModeAndPID,Equation… »). */
object TorqueCsv {
    data class Result(val pids: List<Pid>, val rejected: List<String>)

    private val HEADER = listOf("name", "shortname", "modeandpid", "equation", "minvalue", "maxvalue", "units", "header")

    private const val SLOW_MS = 5000

    fun parse(text: String): Result {
        val rows = rows(text.removePrefix("\uFEFF"))
        if (rows.isEmpty()) return Result(emptyList(), listOf("Fichier vide"))
        val first = rows[0].map { c -> c.lowercase().filter { it.isLetterOrDigit() } }
        val hasHeader = "modeandpid" in first
        val columns = if (hasHeader) first else HEADER
        val pids = mutableListOf<Pid>()
        val rejected = mutableListOf<String>()
        rows.drop(if (hasHeader) 1 else 0).forEachIndexed { n, row ->
            fun col(vararg names: String) =
                names.firstNotNullOfOrNull { name -> columns.indexOf(name).takeIf { it >= 0 }?.let { row.getOrNull(it) } }?.trim().orEmpty()
            val name = col("name")
            val pid = Pid.custom(
                name = name, shortName = col("shortname"), request = col("modeandpid"), equation = col("equation"),
                unit = col("units", "unit"), min = number(col("minvalue")), max = number(col("maxvalue")),
                header = col("header", "obdheader"), startDiagnostic = col("startdiagnostic", "startdiagnosticcommand"),
            )
            // Torque sait espacer la lecture d'un PID : au-delà de quelques secondes, c'est notre « Lecture lente »
            val delay = number(col("minimumrefreshdelaymillis")) ?: 0.0
            when (val problem = pid.problem()) {
                null -> pids += if (delay >= SLOW_MS) pid.copy(slow = true) else pid
                else -> rejected += "${name.ifEmpty { "Ligne ${n + 1}" }} : $problem"
            }
        }
        return Result(pids, rejected)
    }

    fun write(pids: List<Pid>): String = buildString {
        append("Name,ShortName,ModeAndPID,Equation,Min Value,Max Value,Units,Header,startDiagnostic,minimumRefreshDelayMillis\r\n")
        for (p in pids) {
            val cells = listOf(p.name, p.shortName, p.request, p.equation, plain(p.min), plain(p.max), p.unit, p.header, p.startDiagnostic, if (p.slow) "10000" else "0")
            append(cells.joinToString(",") { quote(it) }).append("\r\n")
        }
    }

    /** Ajoute [incoming] à [current] : un PID de même code et même nom court est remplacé sur place, l'ordre est gardé. */
    fun merge(current: List<Pid>, incoming: List<Pid>): List<Pid> {
        val out = current.toMutableList()
        for (p in incoming) {
            val i = out.indexOfFirst { it.request == p.request && it.header == p.header && it.shortName.equals(p.shortName, true) }
            if (i >= 0) out[i] = p.copy(enabled = out[i].enabled) else out += p
        }
        return out
    }

    private fun plain(v: Double?) = when {
        v == null -> ""
        v % 1.0 == 0.0 && v in -1e15..1e15 -> v.toLong().toString()
        else -> v.toString()
    }

    private fun number(s: String) = s.replace(',', '.').toDoubleOrNull()

    internal fun quote(s: String) = if (s.any { it in ",\"\r\n" }) "\"" + s.replace("\"", "\"\"") + "\"" else s

    internal fun rows(text: String): List<List<String>> {
        val sep = text.lineSequence().firstOrNull().orEmpty().let { l -> if (l.count { it == ';' } > l.count { it == ',' }) ';' else ',' }
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        fun endRow() {
            row += cell.toString(); cell.clear()
            if (row.any { it.isNotBlank() }) rows += row
            row = mutableListOf()
        }
        while (i < text.length) {
            val c = text[i]
            when {
                quoted && c == '"' && text.getOrNull(i + 1) == '"' -> { cell.append('"'); i++ }
                c == '"' -> quoted = !quoted
                quoted -> cell.append(c)
                c == sep -> { row += cell.toString(); cell.clear() }
                c == '\n' -> endRow()
                c != '\r' -> cell.append(c)
            }
            i++
        }
        endRow()
        return rows
    }
}
