package io.github.marlboro62.obd2ha.core

/** Dialogue avec l'adaptateur : initialisation, choix du calculateur, lectures. Un seul appel à la fois. */
class ElmClient(private val transport: Transport, private val settleMs: Long = 500, private val log: (String) -> Unit = {}) {
    var isCan = false; private set
    var protocol = ""; private set
    private var engineHeader = ""
    private var current: String? = null
    private var timeouts = 0
    /** Ce que l'adaptateur dit de lui-même, « ELM327 v1.5 » par exemple ; vide tant qu'il n'a pas répondu. */
    var version = ""; private set
    /** Une réponse manque : elle peut encore arriver et passer pour celle de la commande suivante. */
    private var unsure = false
    /** Mesures annoncées par la voiture à la connexion. */
    private var announced = emptyList<IntArray>()

    private fun send(command: String, timeoutMs: Long = 3000): List<String> {
        require(ALLOWED.matches(command)) { "Commande refusée : $command" }
        if (unsure && version.isNotEmpty()) realign()
        val lines = try {
            ElmReply.lines(transport.exchange(command, timeoutMs), command).also { timeouts = 0 }
        } catch (e: AdapterTimeout) {
            log("> $command : pas de réponse")
            unsure = true
            if (++timeouts >= 3) throw java.io.IOException("L'adaptateur ne répond plus")
            return emptyList()
        }
        log("> $command : ${if (command == VIN && lines.isNotEmpty()) "(numéro masqué)" else lines.joinToString(" | ").ifEmpty { "(vide)" }}")
        return lines
    }

    /** Remet chaque réponse en face de sa question, sinon la tension serait lue comme une mesure du moteur, et inversement. */
    private fun realign() {
        fun ask(command: String) = try { ElmReply.lines(transport.exchange(command, 1500), command).firstOrNull() } catch (e: AdapterTimeout) { null }
        repeat(6) {
            Thread.sleep(settleMs)
            // Deux questions différentes : une seule pourrait recevoir la réponse d'un essai précédent
            if (ask("ATI") == version) { val next = ask("ATRV"); if (next != null && next != version) { unsure = false; return } }
        }
        throw java.io.IOException("L'adaptateur ne répond plus")
    }

    /** @param wanted « 0 » automatique approfondi, « F » automatique rapide, sinon un protocole ELM (« 6 » = CAN 11 bits 500 kb/s). */
    fun start(wanted: String = "0", lastWorking: String = ""): String {
        current = null; version = ""; unsure = false; announced = emptyList()
        send("ATZ", 6000)
        for (c in listOf("ATE0", "ATL0", "ATS0", "ATH0", "ATAT1", "ATAL")) send(c) // ATAL : sans lui, une ligne K coupe les réponses à 7 octets
        version = send("ATI").firstOrNull() ?: throw java.io.IOException("Cet appareil ne répond pas comme un adaptateur OBD2")
        val attempts = if (wanted == "F") listOf(lastWorking, "0").filter { it.isNotEmpty() }.distinct()
        else if (wanted != "0") listOf(wanted)
        else (listOf(lastWorking) + "0" + listOf("6", "8", "7", "9", "5", "4", "3")).filter { it.isNotEmpty() }.distinct()
        val found = attempts.any { p ->
            send("ATSP$p")
            announced = ElmReply.allData(send("0100", if (p == "0") 15000 else 10000), "0100")
            val ok = announced.isNotEmpty()
            if (!ok) send("ATPC")
            ok
        }
        if (!found) throw CarSilent("La voiture ne répond pas. Mets le contact.")
        protocol = send("ATDPN").firstOrNull().orEmpty().let { if (it.length > 1) it.removePrefix("A") else it }
        isCan = protocol in setOf("6", "7", "8", "9")
        engineHeader = ""
        if (protocol == "6" || protocol == "8") {
            // Interroger directement le moteur évite les réponses mêlées de plusieurs calculateurs
            send("ATSH7E0")
            if (ElmReply.data(send("0100"), "0100") != null) engineHeader = "7E0" else send("ATSH7DF")
            current = engineHeader
        } else current = ""
        return version
    }

    fun supported(): Set<Int> {
        val out = mutableSetOf<Int>()
        for (base in 0..0xC0 step 0x20) {
            val request = "01%02X".format(base)
            // Une seule réponse perdue ferait disparaître ces mesures pour tout le trajet
            var masks = emptyList<IntArray>()
            for (i in 1..3) { masks = ElmReply.allData(send(request, 5000), request).filter { it.size >= 4 }; if (masks.isNotEmpty()) break }
            if (masks.isEmpty() && base == 0) masks = announced.filter { it.size >= 4 }
            masks.forEach { out += ElmReply.supported(it, base) }
            if (base + 0x20 !in out) break
        }
        return out
    }

    fun alive(): Boolean { select(""); return ElmReply.data(send("0100", 5000), "0100") != null }

    fun voltage(): Double? = send("ATRV").firstOrNull()?.let { VOLTS.matchEntire(it) }?.groupValues?.get(1)?.toDoubleOrNull()?.takeIf { it >= 5 }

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
            frame(n)?.let { p.formula?.eval(it) }?.takeIf { it.isFinite() && !StandardPids.missing(p, it) }?.let { p to it }
        })
    }

    /** Numéro de série et calculateurs qui répondent. Seules les adresses normalisées sont interrogées. */
    fun identify(): Identity {
        select("")
        val vin = Vin.decode(ElmReply.allData(send(VIN, 5000), VIN))
        val found = mutableListOf<Ecu>()
        if (protocol == "6" || protocol == "8") for (n in 0..7) {
            val address = "7E$n"; select(address)
            if (ElmReply.data(send("0100"), "0100") == null) continue
            val codes = Fault.decode(ElmReply.allData(send("03", 5000), "03"), isCan)
            found += Ecu(address, when (n) { 0 -> "Moteur"; 1 -> "Boîte de vitesses, en général"; else -> "Autre calculateur" }, codes)
        } else found += Ecu("", "Moteur")
        select("")
        return Identity(vin, found)
    }

    /** Octets de données de la réponse, ou null si la voiture ne donne pas cette mesure. */
    fun read(request: String): IntArray? {
        require(Pid.REQUEST.matches(request)) { "Lecture refusée : $request" }
        select(if (request.startsWith("22")) PeugeotPids.ASK else "")
        return ElmReply.data(send(request), request)
    }

    private fun select(tx: String) {
        val target = tx.ifEmpty { engineHeader }
        if (target == current) return
        // L'adaptateur n'écoute que les réponses normalisées : celle du calculateur Peugeot se demande à part
        if (current == PeugeotPids.ASK) for (c in listOf("ATCRA", "ATAR")) send(c)
        send("ATSH" + target.ifEmpty { "7DF" })
        if (target == PeugeotPids.ASK) send("ATCRA" + PeugeotPids.ANSWER)
        current = target
    }

    internal companion object {
        /** Tout ce que l'appli peut envoyer : réglages de l'adaptateur, lectures normalisées et celles de [PeugeotPids]. Rien n'est écrit dans la voiture. */
        const val VIN = "0902"
        /** Début coupé (« .8V ») : la vraie tension est inconnue. */
        val VOLTS = Regex("""^(\d{1,2}(?:\.\d+)?)\s*V?$""")
        val FROZEN = listOf(0x0C, 0x0D, 0x04, 0x05, 0x0F, 0x0B, 0x10, 0x11, 0x06, 0x07, 0x1F, 0x2F, 0x42)
        val ALLOWED = Regex(
            "^(AT(Z|I|E0|L0|S0|H0|AT1|AL|SP[0-9A-C]|PC|DPN|RV|AR|CRA(688)?|SH[0-9A-F]{3})" +
                "|03|07|0A|0902|02[0-9A-F]{2}00|01[0-9A-F]{2}|22D4(15|7D|9C))$"
        )
    }
}
