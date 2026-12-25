package io.github.marlboro62.obd2ha.core

/** Dialogue avec l'adaptateur : initialisation, choix du calculateur, lectures. Un seul appel à la fois. */
class ElmClient(private val transport: Transport, private val log: (String) -> Unit = {}) {
    var isCan = false; private set
    var protocol = ""; private set
    private var engineHeader = ""
    private var current: String? = null
    private val receivers = mutableMapOf<String, String>()
    private var timeouts = 0

    private fun send(command: String, timeoutMs: Long = 3000): List<String> {
        require(ALLOWED.matches(command) || ElmSetup.ALLOWED.matches(command)) { "Commande refusée : $command" }
        val lines = try {
            ElmReply.lines(transport.exchange(command, timeoutMs), command).also { timeouts = 0 }
        } catch (e: AdapterTimeout) {
            log("> $command : pas de réponse")
            if (++timeouts >= 3) throw java.io.IOException("L'adaptateur ne répond plus")
            return emptyList()
        }
        log("> $command : ${if (command == VIN && lines.isNotEmpty()) "(numéro masqué)" else lines.joinToString(" | ").ifEmpty { "(vide)" }}")
        return lines
    }

    /** @param wanted « 0 » automatique approfondi, « F » automatique rapide, sinon un protocole ELM (« 6 » = CAN 11 bits 500 kb/s). */
    fun start(wanted: String = "0", lastWorking: String = "", setup: List<String> = emptyList(), altHeader: Boolean = false): String {
        current = null
        send("ATZ", 6000)
        for (c in listOf("ATE0", "ATL0", "ATS0", "ATH0", "ATAT1", "ATAL")) send(c) // ATAL : sans lui, une ligne K coupe les réponses à 7 octets
        val version = send("ATI").firstOrNull() ?: throw java.io.IOException("Cet appareil ne répond pas comme un adaptateur OBD2")
        for (c in setup) send(c)
        val attempts = if (wanted == "F") listOf(lastWorking, "0").filter { it.isNotEmpty() }.distinct()
        else if (wanted != "0") listOf(wanted)
        else (listOf(lastWorking) + "0" + listOf("6", "8", "7", "9", "5", "4", "3")).filter { it.isNotEmpty() }.distinct()
        val found = attempts.any { p ->
            send("ATSP$p")
            val ok = ElmReply.data(send("0100", if (p == "0") 15000 else 10000), "0100") != null
            if (!ok) send("ATPC")
            ok
        }
        if (!found) throw CarSilent("La voiture ne répond pas. Mets le contact.")
        protocol = send("ATDPN").firstOrNull().orEmpty().let { if (it.length > 1) it.removePrefix("A") else it }
        isCan = protocol in setOf("6", "7", "8", "9")
        engineHeader = ""
        if (protocol == "6" || protocol == "8") {
            // Interroger directement le moteur évite les réponses mêlées de plusieurs calculateurs
            if (altHeader) send("ATSH7DF")
            else {
                send("ATSH7E0")
                if (ElmReply.data(send("0100"), "0100") != null) engineHeader = "7E0" else send("ATSH7DF")
            }
            current = engineHeader
        } else if (altHeader && isCan) {
            send("ATSHDA10F1")
            if (ElmReply.data(send("0100"), "0100") != null) engineHeader = "DA10F1" else send("ATSHDB33F1")
            current = engineHeader
        } else current = ""
        return version
    }

    fun supported(): Set<Int> {
        val out = mutableSetOf<Int>()
        for (base in 0..0xC0 step 0x20) {
            val request = "01%02X".format(base)
            val masks = ElmReply.allData(send(request, 5000), request).filter { it.size >= 4 }
            masks.forEach { out += ElmReply.supported(it, base) }
            if (base + 0x20 !in out) break
        }
        return out
    }

    fun alive(): Boolean { select(""); return ElmReply.data(send("0100", 5000), "0100") != null }

    fun voltage(): Double? = send("ATRV").firstOrNull()?.removeSuffix("V")?.trim()?.toDoubleOrNull()

    /** Codes défaut du moteur, et l'état du voyant. */
    fun faults(): FaultReport {
        select("")
        fun codes(k: Fault.Kind) = ElmReply.allData(send(k.mode, 5000), k.mode).takeIf { it.isNotEmpty() }?.let { Fault.decode(it, isCan).map { c -> Fault(c, k) } }
        val state = ElmReply.data(send("0101", 5000), "0101"); val status = state?.firstOrNull()
        return FaultReport(status?.let { it and 0x80 != 0 }, status?.let { it and 0x7F }, codes(Fault.Kind.STORED), codes(Fault.Kind.PENDING).orEmpty() + codes(Fault.Kind.PERMANENT).orEmpty(), state?.let(Readiness::decode).orEmpty())
    }

    /** Voyant, nombre de codes et codes en attente : assez pour savoir si quelque chose a changé. Null si la voiture ne le dit pas. */
    fun glance(): Pair<Int, List<String>>? {
        select("")
        val status = ElmReply.data(send("0101", 5000), "0101")?.firstOrNull() ?: return null
        return status to Fault.decode(ElmReply.allData(send(Fault.Kind.PENDING.mode, 5000), Fault.Kind.PENDING.mode), isCan)
    }

    /** Mesures figées par la voiture quand le premier défaut est apparu. */
    fun freeze(): FreezeFrame? {
        select("")
        fun frame(pid: Int) = "02%02X00".format(pid).let { ElmReply.data(send(it), it) }
        val code = frame(2)?.takeIf { it.size >= 2 }?.let { Fault.decode(listOf(it.copyOf(2)), false).firstOrNull() } ?: return null
        val known = mutableSetOf<Int>()
        for (base in listOf(0, 0x20, 0x40)) {
            if (base > 0 && base !in known) break
            known += ElmReply.supported(frame(base)?.takeIf { it.size >= 4 } ?: break, base)
        }
        val wanted = FROZEN.filter { known.isEmpty() || it in known }
        return FreezeFrame(code, wanted.mapNotNull { n ->
            val p = StandardPids.ALL.first { StandardPids.number(it) == n }
            frame(n)?.let { p.formula?.eval(it) }?.takeIf { it.isFinite() }?.let { p to it }
        })
    }

    /** Numéro de série et calculateurs qui répondent. Hors du moteur, seules les adresses normalisées et celles des PID de la voiture sont interrogées. */
    fun identify(pids: List<Pid>): Identity {
        select("")
        val vin = Vin.decode(ElmReply.allData(send(VIN, 5000), VIN))
        val found = mutableListOf<Ecu>()
        if (protocol == "6" || protocol == "8") for (n in 0..7) {
            val address = "7E$n"; select(address)
            if (ElmReply.data(send("0100"), "0100") == null) continue
            val codes = Fault.decode(ElmReply.allData(send("03", 5000), "03"), isCan)
            found += Ecu(address, when (n) { 0 -> "Moteur"; 1 -> "Boîte de vitesses, en général"; else -> "Autre calculateur" }, codes)
        } else found += Ecu("", "Moteur")
        for ((header, list) in pids.filter { it.problem() == null && it.header.isNotEmpty() }.groupBy { it.header }) {
            if (found.any { it.address == header.substringBefore('/') }) continue
            if (list.take(3).any { read(it.request, header, it.startDiagnostic) != null }) found += Ecu(header.substringBefore('/'), "Donne « ${list[0].name} »")
        }
        select("")
        return Identity(vin, found)
    }

    /** Efface les codes défaut du moteur : la seule commande qui change quelque chose dans la voiture. Renvoie true si elle l'accepte. */
    fun clearFaults(): Boolean { select(""); return ElmReply.data(send(CLEAR, 8000), CLEAR) != null }

    /** Octets de données de la réponse, ou null si la voiture ne donne pas cette mesure. */
    fun read(request: String, header: String = "", startDiagnostic: String = ""): IntArray? {
        require(Pid.REQUEST.matches(request)) { "Lecture refusée : $request" }
        val tx = header.substringBefore('/')
        if (!needsReceiver(tx)) {
            select(tx)
            if (startDiagnostic.isNotEmpty()) send(startDiagnostic)
            return ElmReply.data(send(request), request)
        }
        val fixed = header.substringAfter('/', "").ifEmpty { receivers[tx].orEmpty() }
        val candidates = if (fixed.isNotEmpty()) listOf(fixed) else listOf(0x20, 0x08).map { "%03X".format(tx.toInt(16) + it) }
        for (rx in candidates) {
            select(tx, rx)
            if (startDiagnostic.isNotEmpty()) send(startDiagnostic)
            ElmReply.data(send(request), request)?.let { receivers[tx] = rx; return it }
        }
        return null
    }

    /** Hors 7E0-7E7, l'adaptateur ne sait pas seul quelle adresse écouter ni à qui répondre. */
    private fun needsReceiver(tx: String) = isCan && tx.length == 3 && !tx.startsWith("7E") && tx != "7DF"

    private fun select(tx: String, rx: String = "") {
        val target = tx.ifEmpty { engineHeader }
        val id = if (rx.isEmpty()) target else "$target/$rx"
        if (id == current) return
        if (current.orEmpty().contains('/') && rx.isEmpty()) {
            for (c in listOf("ATFCSM0", "ATCRA", "ATAR")) send(c)
        }
        when {
            // Une adresse CAN n'a pas de sens sur une ligne K, et inversement
            target.length == 3 && !isCan -> {}
            target.isEmpty() -> if (protocol == "6" || protocol == "8") send("ATSH7DF") else if (isCan) { send("ATCP18"); send("ATSHDB33F1") }
            target == engineHeader && target.length == 6 -> { send("ATCP18"); send("ATSH$target") }
            target.length == 8 -> { send("ATCP" + target.substring(0, 2)); send("ATSH" + target.substring(2)) }
            else -> send("ATSH$target")
        }
        if (rx.isNotEmpty()) for (c in listOf("ATCRA$rx", "ATFCSH$target", "ATFCSD300000", "ATFCSM1")) send(c)
        current = id
    }

    internal companion object {
        /** Tout ce que l'appli peut envoyer : réglages de l'adaptateur, lectures, et l'effacement des codes défaut, réservé à [clearFaults]. Aucune autre écriture. */
        const val CLEAR = "04"
        const val VIN = "0902"
        val FROZEN = listOf(0x0C, 0x0D, 0x04, 0x05, 0x0F, 0x0B, 0x10, 0x11, 0x06, 0x07, 0x1F, 0x2F, 0x42)
        val ALLOWED = Regex(
            "^(AT(Z|I|E0|L0|S0|H0|AT1|AL|SP[0-9A-C]|PC|DPN|RV|AR|SH([0-9A-F]{3}|[0-9A-F]{6})|CP[0-9A-F]{2}|CRA([0-9A-F]{3})?" +
                "|FCSH[0-9A-F]{3}|FCSD300000|FCSM[01])|03|04|07|0A|0902|02[0-9A-F]{2}00|01[0-9A-F]{2}|21[0-9A-F]{2}|22[0-9A-F]{4}|10[0-9A-F]{2})$"
        )
    }
}
