package io.github.marlboro62.obd2ha.core

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Envoi vers le webhook de l'intégration, en POST : l'adresse et la position n'apparaissent dans aucun journal d'URL. */
class HaSender(private val url: String, private val timeoutMs: Int = 10_000) {
    sealed interface Result {
        data object Ok : Result
        /** Home Assistant répond, mais aucune intégration n'écoute à cette adresse. */
        data object UnknownWebhook : Result
        data class Failed(val reason: String) : Result
    }

    /** Réponse à une demande de création : [name] est la voiture dans Home Assistant, ou null. */
    data class Registration(val name: String?, val message: String)

    /** Home Assistant ne connaît pas encore le nom de certaines mesures du dernier envoi. */
    var namesWanted = false; private set
    /** Carnet de la voiture : ce que savent les autres téléphones ; null si l'intégration est trop ancienne. */
    var book: String? = null; private set
    /** Réglage du Bluetooth de la voiture demandé depuis Home Assistant. */
    var radio: String? = null; private set
    /** Position laissée de côté : un autre téléphone lit la voiture en ce moment. */
    val readElsewhere: Boolean get() = "elsewhere" in status.split('+')
    /** Démo inconnue de Home Assistant : elle est à annoncer avant d'envoyer ses valeurs. */
    val missing: Boolean get() = status == "gone"
    private val said: List<String> get() = status.split('+')
    /** L'intégration connaît l'alerte accident ; [told] : quelqu'un a été prévenu. */
    val crash: Boolean get() = "crash" in said
    val told: Boolean get() = "told" in said
    /** Quelqu'un est choisi dans Home Assistant en cas d'accident ; null si l'intégration ne le dit pas. */
    val heard: Boolean? get() = if ("heard" in said) true else if ("nobody" in said) false else null
    /** Numéro de la liste des dangers signalés ; null si l'intégration est trop ancienne pour les partager. */
    val revision: Long? get() = said.firstNotNullOfOrNull { s -> s.takeIf { it.startsWith("r") }?.drop(1)?.toLongOrNull() }
    /** Ce qui suit l'état dans la réponse : nom de la voiture, ou liste des dangers. */
    val details: String get() = car
    private var status = ""
    private var car = ""

    /** Crée la voiture dans Home Assistant si elle n'y est pas, sans attendre de mesure. */
    fun register(v: Vehicle): Registration = when (val r = sendPatiently(Payload.sync(v))) {
        is Result.Failed -> Registration(null, r.reason)
        Result.UnknownWebhook -> Registration(null, UNKNOWN)
        Result.Ok -> {
            if (v.link == LinkType.DEMO && "demo" !in status.split('+')) return Registration(null, "Mets à jour l'intégration OBD2HA dans Home Assistant pour y voir la démo")
            Registration(car, when {
                status.startsWith("created") -> "Créée dans Home Assistant"
                else -> "À jour dans Home Assistant"
            })
        }
    }

    /** Retire de Home Assistant une démo supprimée ici ; une vraie voiture du même nom y reste. Renvoie false s'il faut réessayer. */
    fun forget(name: String): Boolean = sendPatiently(listOf("profileName" to name, "demo" to "delete")) == Result.Ok || status == "taken"

    /** Pour un envoi unique : une brève coupure du réseau ne le fait pas échouer. Les envois en boucle, eux, reprennent d'eux-mêmes. */
    fun sendPatiently(form: List<Pair<String, String>>): Result {
        var r = send(form)
        for (pause in listOf(500L, 1_500L, 3_000L)) {
            if ((r as? Result.Failed)?.reason != UNREACHABLE) break
            Thread.sleep(pause)
            r = send(form)
        }
        return r
    }

    fun send(form: List<Pair<String, String>>): Result {
        book = null; radio = null; status = ""; car = ""
        val r = request(form) { text ->
            val answer = text.removePrefix(PREFIX).substringBefore('\n')
            book = text.lines().drop(1).find { it.startsWith(BOOK) }?.removePrefix(BOOK)
            radio = text.lines().drop(1).find { it.startsWith(RADIO) }?.removePrefix(RADIO)
            status = answer.substringBefore(':'); car = answer.substringAfter(':', "")
            namesWanted = "names" in status.split('+')
        }
        if (r != Result.Ok) return r
        return when (status) {
            "invalid" -> Result.Failed("Nom de voiture refusé par Home Assistant : 60 caractères au plus, avec des lettres ou des chiffres")
            "taken" -> Result.Failed("Une vraie voiture porte déjà ce nom dans Home Assistant : renomme la démo")
            "gone" -> Result.Failed("Démo à créer dans Home Assistant")
            "limit" -> Result.Failed("Trop de voitures dans Home Assistant")
            else -> r
        }
    }

    private fun request(form: List<Pair<String, String>>, read: (String) -> Unit): Result {
        val body = body(form)
        var c: HttpURLConnection? = null
        return try {
            c = URL(url.trim().substringBefore('#')).openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            // Une redirection pourrait emmener la position vers un autre serveur
            c.instanceFollowRedirects = false
            c.doOutput = true
            c.setFixedLengthStreamingMode(body.size)
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            for ((k, v) in sign(url.trim().substringAfter('#', ""), body, System.currentTimeMillis() / 1000, java.util.UUID.randomUUID().toString())) c.setRequestProperty(k, v)
            c.outputStream.use { it.write(body) }
            val code = c.responseCode
            val text = (if (code < 400) c.inputStream else c.errorStream)?.use { s ->
                val buffer = ByteArray(32_768); var n = 0
                while (n < buffer.size) { val r = s.read(buffer, n, buffer.size - n); if (r < 0) break; n += r }
                String(buffer, 0, n)
            }.orEmpty()
            read(text)
            when {
                code == 200 && text.startsWith(PREFIX) -> Result.Ok
                code == 403 && text == PREFIX + "clock" -> Result.Failed("L'heure du téléphone ou de Home Assistant est fausse")
                code == 403 && text.startsWith(PREFIX) -> Result.Failed("Clé refusée : recopie l'adresse complète depuis l'intégration OBD2HA")
                code == 200 -> Result.UnknownWebhook
                code in 300..399 -> Result.Failed("Le serveur redirige ailleurs (HTTP $code) : vérifie http/https")
                else -> Result.Failed("Le serveur répond HTTP $code")
            }
        } catch (e: java.net.UnknownHostException) {
            Result.Failed(if (local(url)) AWAY else "Adresse introuvable ou pas de réseau")
        } catch (e: java.net.SocketTimeoutException) {
            Result.Failed(if (local(url)) AWAY else "Home Assistant ne répond pas à temps")
        } catch (e: javax.net.ssl.SSLException) {
            Result.Failed("Certificat HTTPS refusé")
        } catch (e: IOException) {
            Result.Failed(UNREACHABLE)
        } finally {
            c?.disconnect()
        }
    }

    companion object {
        private const val RADIO = "bt:"
        const val UNREACHABLE = "Connexion impossible"
        const val AWAY = "Home Assistant ne répond pas. Son adresse est locale : elle ne marche qu'avec le Wi-Fi de la maison ou un VPN"
        private val PRIVATE = Regex("""10\..+|192\.168\..+|172\.(1[6-9]|2\d|3[01])\..+|\[f[cde].+""")

        /** Adresse qui n'existe que dans le réseau de la maison. */
        fun local(url: String): Boolean {
            val host = try { URL(url.trim()).host.lowercase() } catch (e: Exception) { return false }
            return '.' !in host && ':' !in host || PRIVATE.matches(host) || listOf(".local", ".lan", ".home", ".internal", ".home.arpa").any(host::endsWith)
        }
        const val UNKNOWN = "Adresse inconnue de Home Assistant : recopie-la depuis l'intégration OBD2HA"
        private const val PREFIX = "OBD2HA "
        private const val BOOK = "book:"

        /** L'intégration n'accepte que les envois signés avec la clé d'association ; la clé elle-même ne circule jamais. */
        fun sign(key: String, body: ByteArray, seconds: Long, nonce: String): Map<String, String> {
            val mac = javax.crypto.Mac.getInstance("HmacSHA256").apply { init(javax.crypto.spec.SecretKeySpec(key.toByteArray(), "HmacSHA256")) }
            mac.update("$seconds\n$nonce\n".toByteArray())
            return mapOf("X-OBD2HA-Time" to "$seconds", "X-OBD2HA-Nonce" to nonce, "X-OBD2HA-Signature" to mac.doFinal(body).joinToString("") { "%02x".format(it) })
        }

        fun body(form: List<Pair<String, String>>): ByteArray = form.joinToString("&") { (k, v) -> enc(k) + "=" + enc(v) }.toByteArray()

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

        /** Ce qui ne va pas dans l'adresse saisie, ou null. */
        fun problem(url: String): String? {
            val u = try { URL(url.trim()) } catch (e: Exception) { return "Adresse invalide : elle commence par https:// ou http://" }
            return when {
                u.protocol !in setOf("http", "https") || u.host.isNullOrEmpty() -> "Adresse invalide : elle commence par https:// ou http://"
                !Regex("/api/webhook/[A-Za-z0-9_-]{8,}/?").matches(u.path) -> "Adresse incomplète : elle contient /api/webhook/ suivi de l'identifiant"
                u.ref == null -> "Adresse sans clé : colle celle de la nouvelle intégration OBD2HA (celle de Torque ne convient pas)"
                !Regex("[A-Za-z0-9_-]{32,}").matches(u.ref) -> "Clé incomplète : recopie toute l'adresse, y compris après #"
                else -> null
            }
        }
    }
}
