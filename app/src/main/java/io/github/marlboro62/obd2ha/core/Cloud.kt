package io.github.marlboro62.obd2ha.core

import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

enum class CloudKind(val label: String) { NONE("Aucun"), DRIVE("Google Drive"), WEBDAV("Synology, OpenMediaVault… (WebDAV)"), S3("Amazon S3 et compatibles"), USB("Clé USB du téléphone") }

/** Où partent les vidéos, choisi par l'utilisateur. */
data class Cloud(
    val kind: CloudKind = CloudKind.NONE,
    /** Adresse du serveur, ou dossier choisi sur la clé USB. */
    val url: String = "",
    /** Identifiant, ou clé d'accès S3. */
    val user: String = "",
    /** Mot de passe, ou clé secrète S3. */
    val secret: String = "",
    val bucket: String = "",
    val region: String = "",
    val folder: String = "OBD2HA",
    val auto: Boolean = true,
    /** Aussi avec les données mobiles. */
    val mobile: Boolean = false,
    /** Seulement les séquences protégées. */
    val keptOnly: Boolean = false,
    /** Retire du téléphone ce qui est envoyé. */
    val delete: Boolean = false,
) {
    val folders: List<String> get() = folder.split('/').map { it.trim() }.filter { it.isNotEmpty() && it != "." && it != ".." }

    /** Ce qui manque ou ne va pas, ou null. */
    fun problem(): String? {
        if (kind == CloudKind.NONE) return "Choisis où envoyer les vidéos."
        if (kind == CloudKind.DRIVE) return null
        if (kind == CloudKind.USB) return if (url.isBlank()) "Choisis le dossier de la clé USB." else null
        val u = url.trim().toHttpUrlOrNull() ?: return "L'adresse doit commencer par https://"
        if (!u.isHttps && !local(u.host)) return "Hors de chez toi, l'adresse doit commencer par https://"
        if (user.isBlank() || secret.isEmpty()) return if (kind == CloudKind.S3) "Il manque la clé d'accès ou la clé secrète." else "Il manque l'identifiant ou le mot de passe."
        if (kind == CloudKind.S3 && (bucket.isBlank() || region.isBlank())) return "Il manque le compartiment ou la région."
        return null
    }

    /** Hébergeur en un mot, pour Home Assistant : ni adresse ni identifiant. */
    val host: String get() {
        if (kind == CloudKind.NONE || problem() != null) return "none"
        if (kind == CloudKind.DRIVE) return "drive"
        if (kind == CloudKind.USB) return "usb"
        val u = url.trim().toHttpUrlOrNull(); val name = u?.host.orEmpty()
        return if (kind == CloudKind.S3) if (name.endsWith(".amazonaws.com")) "amazon_s3" else "s3"
        // Ports par défaut du paquet WebDAV Server
        else if (name.endsWith(".synology.me") || u?.port == 5005 || u?.port == 5006) "synology" else "webdav"
    }

    /** Nom court, pour distinguer les destinations. */
    val short: String get() = when (kind) { CloudKind.NONE -> "Aucune"; CloudKind.DRIVE -> "Google Drive"; CloudKind.WEBDAV -> "NAS (WebDAV)"; CloudKind.S3 -> "S3"; CloudKind.USB -> "USB" }

    /** Autre service : l'adresse et le mot de passe du précédent ne le suivent pas. */
    fun to(k: CloudKind) = if (k == kind) this else copy(kind = k, url = "", user = "", secret = "", bucket = "", region = "")

    /** Sans mot de passe, pour une sauvegarde. */
    fun open() = copy(secret = "")

    private fun local(h: String) = '.' !in h && ':' !in h || h.endsWith(".local") || h.endsWith(".lan") || h == "::1" ||
        Regex("(10|127)\\.\\d+\\.\\d+\\.\\d+|192\\.168\\.\\d+\\.\\d+|172\\.(1[6-9]|2\\d|3[01])\\.\\d+\\.\\d+|100\\.(6[4-9]|[7-9]\\d|1[01]\\d|12[0-7])\\.\\d+\\.\\d+").matches(h)
}

/** Refus qui ne passera pas tout seul : inutile de réessayer sans l'utilisateur. */
class Refused(message: String) : IOException(message)

/** Clé USB débranchée : rien d'anormal, la copie se fera quand elle reviendra. */
class Absent(message: String) : IOException(message)

/** Un service qui reçoit des fichiers. [stop] interrompt un envoi en cours. */
abstract class Remote(protected val stop: () -> Boolean) {
    /** Écrit puis efface un petit fichier. */
    abstract fun check()
    abstract fun send(file: File, name: String, progress: (Long) -> Unit = {})

    // Une redirection suivie transforme l'envoi en simple lecture : la page d'accueil d'un NAS passerait pour une réussite
    protected val client: OkHttpClient = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).connectTimeout(15, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()

    protected fun body(file: File, progress: (Long) -> Unit) = object : RequestBody() {
        override fun contentType() = "video/mp4".toMediaType()
        override fun contentLength() = file.length()
        override fun isOneShot() = false
        override fun writeTo(sink: BufferedSink) {
            var done = 0L; val b = ByteArray(65_536)
            file.inputStream().use { s -> while (true) { if (stop()) throw IOException("Envoi interrompu"); val n = s.read(b); if (n < 0) break; sink.write(b, 0, n); done += n; progress(done) } }
        }
    }

    protected fun <T> run(r: Request, use: (Response) -> T): T {
        val call: Call = client.newCall(r)
        try { return call.execute().use(use) }
        catch (e: javax.net.ssl.SSLException) { throw IOException("Connexion sécurisée refusée : le certificat du serveur n'est pas reconnu", e) }
        catch (e: java.net.UnknownHostException) { throw IOException("Serveur introuvable", e) }
        catch (e: java.net.ConnectException) { throw IOException("Serveur injoignable", e) }
        catch (e: java.net.SocketTimeoutException) { throw IOException("Le serveur ne répond pas", e) }
    }

    protected fun fail(code: Int): Nothing = throw when (code) {
        401 -> Refused("Identifiant ou mot de passe refusé")
        403 -> Refused("Accès refusé à ce dossier")
        404, 409 -> Refused("Dossier introuvable sur le serveur")
        405 -> Refused("Cette adresse n'accepte pas l'envoi de fichiers")
        in 300..399 -> Refused("Cette adresse renvoie ailleurs et ne reçoit pas de fichiers : vérifie-la jusqu'au bout")
        413 -> Refused("Vidéo trop lourde pour ce serveur : sa limite de taille est à augmenter")
        507 -> Refused("Plus de place sur le serveur")
        else -> IOException("Le serveur a répondu $code")
    }

    companion object { const val PROBE = "obd2ha-essai.txt"; val EMPTY = ByteArray(0).toRequestBody(null) }
}

/** Synology (paquet WebDAV Server), OpenMediaVault (module openmediavault-webdav), Nextcloud et beaucoup d'autres. */
class WebDav(private val c: Cloud, stop: () -> Boolean = { false }) : Remote(stop) {
    private val base = c.url.trim().toHttpUrlOrNull() ?: throw Refused("Adresse incorrecte")
    private val auth = okhttp3.Credentials.basic(c.user, c.secret, Charsets.UTF_8)
    private fun at(vararg more: String): HttpUrl = base.newBuilder().apply { if (base.pathSegments.last().isEmpty()) removePathSegment(base.pathSize - 1); more.forEach { addPathSegment(it) } }.build()
    private fun request(u: HttpUrl, method: String, body: RequestBody? = null) = Request.Builder().url(u).header("Authorization", auth).method(method, body).build()

    private fun folders() {
        for (n in 1..c.folders.size) run(request(at(*c.folders.take(n).toTypedArray()), "MKCOL")) { r ->
            // 405 : le dossier existe déjà
            if (!r.isSuccessful && r.code != 405) fail(r.code)
        }
    }

    private fun put(name: String, body: RequestBody) {
        val u = at(*c.folders.toTypedArray(), name)
        run(request(u, "PUT", body)) { r -> if (!r.isSuccessful) fail(r.code) }
        // Rien n'est tenu pour envoyé sans l'avoir retrouvé : la vidéo peut ensuite être effacée du téléphone
        val size = size(u) ?: throw Refused("Le serveur ne confirme pas avoir gardé le fichier : vérifie l'adresse")
        if (size != body.contentLength()) throw IOException("Fichier incomplet sur le serveur")
    }

    private fun size(u: HttpUrl): Long? =
        // Compressée, la réponse n'aurait pas de taille
        run(Request.Builder().url(u).header("Authorization", auth).header("Accept-Encoding", "identity").head().build()) { r -> if (r.code == 200) r.header("Content-Length")?.toLongOrNull() else null }
            ?: run(request(u, "PROPFIND").newBuilder().header("Depth", "0").build()) { r -> if (r.code == 207) Regex("getcontentlength[^>]*>\\s*(\\d+)").find(r.peekBody(100_000).string())?.groupValues?.get(1)?.toLongOrNull() else null }

    override fun check() {
        val u = at(*c.folders.toTypedArray(), PROBE)
        folders(); put(PROBE, "OBD2HA".toByteArray().toRequestBody(null))
        val back = run(request(u, "GET")) { r -> if (r.isSuccessful) r.peekBody(100).string() else "" }
        run(request(u, "DELETE")) {}
        if (back != "OBD2HA") throw Refused("Le serveur ne rend pas le fichier d'essai : vérifie l'adresse")
    }
    override fun send(file: File, name: String, progress: (Long) -> Unit) { folders(); put(name, body(file, progress)) }
}

/** Amazon S3 et les services qui parlent la même langue. */
class S3(private val c: Cloud, stop: () -> Boolean = { false }) : Remote(stop) {
    private val base = c.url.trim().toHttpUrlOrNull() ?: throw Refused("Adresse incorrecte")
    private fun url(name: String) = base.newBuilder().encodedPath("/" + (listOf(c.bucket.trim()) + c.folders + name).joinToString("/", transform = ::escape)).build()

    private fun request(method: String, name: String, body: RequestBody? = null): Request {
        val u = url(name); val date = SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())
        val host = if (u.port == HttpUrl.defaultPort(u.scheme)) u.host else "${u.host}:${u.port}"
        val h = sortedMapOf("host" to host, "x-amz-content-sha256" to "UNSIGNED-PAYLOAD", "x-amz-date" to date)
        return Request.Builder().url(u).method(method, body).apply { h.forEach { (k, v) -> if (k != "host") header(k, v) } }
            .header("Authorization", sign(method, u.encodedPath, h, "UNSIGNED-PAYLOAD", c.region.trim(), c.user.trim(), c.secret.trim())).build()
    }

    /** Tous les services S3 donnent l'empreinte du fichier reçu : sans elle, ce n'en est pas un. */
    private fun stored(r: Response) { answer(r); if (r.header("ETag") == null) throw Refused("Le serveur ne confirme pas avoir gardé le fichier : vérifie l'adresse") }

    private fun answer(r: Response) {
        if (r.isSuccessful) return
        val code = Regex("<Code>(\\w+)</Code>").find(r.peekBody(20_000).string())?.groupValues?.get(1).orEmpty()
        when (code) {
            "InvalidAccessKeyId", "SignatureDoesNotMatch" -> throw Refused("Clé d'accès ou clé secrète refusée")
            "AccessDenied" -> throw Refused("Ces clés n'ont pas le droit d'écrire ici")
            "NoSuchBucket" -> throw Refused("Compartiment introuvable")
            "AuthorizationHeaderMalformed", "PermanentRedirect" -> throw Refused("La région ne correspond pas au compartiment")
            "RequestTimeTooSkewed" -> throw Refused("L'heure du téléphone est fausse")
        }
        fail(r.code)
    }

    override fun check() { run(request("PUT", PROBE, "OBD2HA".toByteArray().toRequestBody(null)), ::stored); run(request("DELETE", PROBE)) {} }
    override fun send(file: File, name: String, progress: (Long) -> Unit) = run(request("PUT", name, body(file, progress)), ::stored)

    companion object {
        private fun escape(s: String) = s.toByteArray().joinToString("") { b -> val ch = (b.toInt() and 0xFF).toChar(); if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch in "-._~") "$ch" else "%%%02X".format(b.toInt() and 0xFF) }
        private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
        private fun sha(s: String) = hex(MessageDigest.getInstance("SHA-256").digest(s.toByteArray()))
        private fun mac(k: ByteArray, s: String) = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(k, algorithm)); doFinal(s.toByteArray()) }

        /** Signature « AWS4 » de la requête. */
        fun sign(method: String, path: String, headers: java.util.SortedMap<String, String>, payload: String, region: String, key: String, secret: String): String {
            val at = headers.getValue("x-amz-date"); val scope = "${at.take(8)}/$region/s3/aws4_request"; val names = headers.keys.joinToString(";")
            val request = "$method\n$path\n\n" + headers.entries.joinToString("") { "${it.key}:${it.value.trim()}\n" } + "\n$names\n$payload"
            val k = listOf(region, "s3", "aws4_request").fold(mac("AWS4$secret".toByteArray(), at.take(8)), ::mac)
            return "AWS4-HMAC-SHA256 Credential=$key/$scope,SignedHeaders=$names,Signature=" + hex(mac(k, "AWS4-HMAC-SHA256\n$at\n$scope\n${sha(request)}"))
        }
    }
}

/** Google Drive, limité aux fichiers créés par l'appli. [token] : accès de courte durée donné par Google. */
class DriveRemote(private val c: Cloud, private val token: () -> String, stop: () -> Boolean = { false }, private val api: String = "https://www.googleapis.com") : Remote(stop) {
    private fun request(u: HttpUrl) = Request.Builder().url(u).header("Authorization", "Bearer ${token()}")
    private fun url(path: String, vararg q: Pair<String, String>) = (api + path).toHttpUrlOrNull()!!.newBuilder().apply { q.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
    private fun json(o: JSONObject) = o.toString().toByteArray().toRequestBody("application/json; charset=UTF-8".toMediaType())

    private fun answer(r: Response): JSONObject {
        val text = r.body?.string().orEmpty()
        if (r.isSuccessful) return runCatching { JSONObject(text) }.getOrDefault(JSONObject())
        if (r.code == 401) throw Refused("Connecte à nouveau Google Drive")
        if ("storageQuotaExceeded" in text) throw Refused("Plus de place sur Google Drive")
        if ("accessNotConfigured" in text || "SERVICE_DISABLED" in text) throw Refused("Google Drive n'est pas activé pour OBD2HA")
        if (r.code == 403 && "rateLimit" !in text && "RateLimit" !in text) throw Refused("Google Drive refuse l'accès")
        throw IOException("Google Drive a répondu ${r.code}")
    }

    private fun folder(): String = c.folders.fold("root") { parent, name ->
        val q = "name = '${name.replace("\\", "\\\\").replace("'", "\\'")}' and mimeType = '$FOLDER' and '$parent' in parents and trashed = false"
        val found = run(request(url("/drive/v3/files", "q" to q, "fields" to "files(id)")).build(), ::answer).optJSONArray("files")
        found?.optJSONObject(0)?.optString("id")?.ifEmpty { null }
            ?: run(request(url("/drive/v3/files", "fields" to "id")).post(json(JSONObject().put("name", name).put("mimeType", FOLDER).put("parents", org.json.JSONArray().put(parent)))).build(), ::answer).getString("id")
    }

    override fun check() { folder() }

    override fun send(file: File, name: String, progress: (Long) -> Unit) {
        val meta = JSONObject().put("name", name).put("parents", org.json.JSONArray().put(folder()))
        val session = run(request(url("/upload/drive/v3/files", "uploadType" to "resumable", "fields" to "id,size")).header("X-Upload-Content-Length", "${file.length()}").header("X-Upload-Content-Type", "video/mp4").post(json(meta)).build()) { r ->
            val where = r.header("Location"); if (!r.isSuccessful) answer(r); where ?: throw IOException("Google Drive n'a pas ouvert l'envoi")
        }
        val done = run(Request.Builder().url(session).put(body(file, progress)).build(), ::answer)
        if (done.optString("size").let { it.isNotEmpty() && it != "${file.length()}" }) throw IOException("Fichier incomplet sur Google Drive")
    }

    private companion object { const val FOLDER = "application/vnd.google-apps.folder" }
}
