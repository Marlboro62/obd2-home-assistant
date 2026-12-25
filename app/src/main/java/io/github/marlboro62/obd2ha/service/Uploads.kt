package io.github.marlboro62.obd2ha.service

import android.app.Activity
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import androidx.core.app.NotificationCompat
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import io.github.marlboro62.obd2ha.App
import io.github.marlboro62.obd2ha.R
import io.github.marlboro62.obd2ha.core.*
import io.github.marlboro62.obd2ha.data.Config
import io.github.marlboro62.obd2ha.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/** Accès aux seuls fichiers créés par l'appli. Google garde l'accord ; l'appli ne voit jamais le mot de passe. */
object GoogleDrive {
    private val request = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope("https://www.googleapis.com/auth/drive.file"))).build()

    fun ask(a: Activity): Task<AuthorizationResult> = Identity.getAuthorizationClient(a).authorize(request)
    fun answer(a: Activity, i: Intent?): AuthorizationResult = Identity.getAuthorizationClient(a).getAuthorizationResultFromIntent(i)

    fun token(c: Context): String {
        val r = try { Tasks.await(Identity.getAuthorizationClient(c).authorize(request), 30, TimeUnit.SECONDS) }
        catch (e: ExecutionException) { throw (e.cause as? ApiException)?.let { IOException(explain(it)) } ?: IOException("Google Drive ne répond pas") }
        catch (e: java.util.concurrent.TimeoutException) { throw IOException("Google Drive ne répond pas") }
        return r.accessToken.takeIf { !r.hasResolution() } ?: throw Refused("Connecte à nouveau Google Drive dans Réglages > Envoi des vidéos")
    }

    fun explain(e: Throwable) = when ((e as? ApiException)?.statusCode) {
        10 -> "OBD2HA n'est pas encore déclarée auprès de Google"
        16 -> "Connexion annulée"
        7 -> "Pas de réseau"
        else -> "Google a refusé la connexion"
    }
}

/** [percent] : avancement de tout l'envoi, vidéo [rank] sur [total] ; 100 une fois fini. */
data class UploadState(val busy: Boolean = false, val name: String = "", val percent: Int = 0, val rank: Int = 0, val total: Int = 0, val message: String = "", /** Destination, quand il y en a plusieurs. */ val to: String = "")

/** Une copie à faire : [clip] vers la destination [slot]. */
data class Todo(val slot: Int, val cloud: Cloud, val clip: Clip)

/** Envoi des vidéos, une à la fois, vers chaque destination. */
object Uploads {
    enum class End { DONE, RETRY, REFUSED }

    fun targets(c: Config): List<IndexedValue<Cloud>> = c.clouds.withIndex().filter { it.value.problem() == null }
    private fun Cloud.wants(clip: Clip) = clip.kept || !keptOnly

    /** Reçue partout où elle devait l'être : elle peut quitter le téléphone. */
    fun done(c: Config, clip: Clip) = clip.sent && targets(c).all { (i, t) -> i in clip.sentTo || !t.wants(clip) }

    /** Vidéos laissées de côté par le réglage « Seulement les séquences protégées » de cette destination. */
    fun skipped(app: App, slot: Int = 0): Int = if (app.store.config.value.clouds[slot].keptOnly) app.clips.list().count { slot !in it.sentTo && !it.kept } else 0

    /** Toutes les copies de la première destination passent avant celles de la suivante. */
    fun pending(app: App): List<Todo> { val clips = app.clips.list(); return targets(app.store.config.value).flatMap { (i, t) -> clips.filter { i !in it.sentTo && t.wants(it) }.map { Todo(i, t, it) } } }

    fun remote(app: App, c: Cloud, stop: () -> Boolean): Remote = when (c.kind) {
        CloudKind.WEBDAV -> WebDav(c, stop)
        CloudKind.S3 -> S3(c, stop)
        CloudKind.USB -> UsbRemote(app.contentResolver, c, stop)
        CloudKind.DRIVE -> { var got: Pair<Long, String>? = null
            // Un accès dure une heure : il est redemandé avant
            DriveRemote(c, { val now = System.currentTimeMillis(); got?.takeIf { now - it.first < 1_800_000 }?.second ?: GoogleDrive.token(app).also { t -> got = now to t } }, stop) }
        CloudKind.NONE -> throw Refused("Choisis où envoyer les vidéos.")
    }

    /** Une destination en panne n'empêche pas les autres de recevoir leur copie. */
    @Synchronized
    fun run(app: App, stop: () -> Boolean, slots: Set<Int> = setOf(0, 1, 2), quiet: Boolean = false, progress: (UploadState) -> Unit = {}): End {
        // Un autre envoi a pu occuper la place pendant l'attente
        if (stop()) return End.RETRY
        val before = Live.uploads.value.message; var count = 0; var gone = 0L; val failed = linkedMapOf<Int, Pair<String, IOException>>()
        val several = targets(app.store.config.value).size > 1
        fun tell(s: UploadState) { Live.uploads.value = s; progress(s) }
        while (true) {
            if (stop()) { val text = "envoi interrompu, reprise plus tard"; Live.log("Vidéos : $text"); tell(UploadState(message = text)); return End.RETRY }
            val list = pending(app).filter { it.slot in slots && it.slot !in failed }; val (slot, c, clip) = list.firstOrNull() ?: break
            val size = clip.bytes; val all = (gone + list.sumOf { it.clip.bytes }).coerceAtLeast(1); var shown = -1
            // 100 % seulement quand le service a confirmé la dernière vidéo
            fun step(done: Long) { val p = ((gone + done.coerceAtMost(size)) * 100 / all).toInt().coerceAtMost(99); if (p != shown) { shown = p; tell(UploadState(true, clip.file.name, p, count + 1, count + list.size, to = if (several) c.short else "")) } }
            step(0)
            try { remote(app, c, stop).send(clip.file, clip.file.name) { done -> step(done) } }
            catch (e: IOException) { if (!stop()) failed[slot] = c.short to e; continue }
            count++; gone += size
            app.clips.current(clip.file)?.let { f ->
                app.clips.sent(f, slot); val now = app.store.config.value
                app.clips.list().find { it.file == f }?.let { if (now.cloud.delete && !it.kept && done(now, it)) app.clips.delete(f) }
            }
        }
        // Une clé absente ne se signale que si l'envoi a été demandé
        if (count == 0 && (quiet || failed.isEmpty()) && failed.values.all { it.second is Absent }) { tell(UploadState(message = before)); return End.DONE }
        val what = when { count == 0 -> null; several -> if (count == 1) "1 copie envoyée" else "$count copies envoyées"; count == 1 -> "1 vidéo envoyée"; else -> "$count vidéos envoyées" }
        val why = failed.values.map { (name, e) -> (if (several) "$name : " else "") + e.message.orEmpty().removeSuffix(".") + if (e is Refused || e is Absent) "" else ". Nouvel essai plus tard" }
        val text = (listOfNotNull(what) + why).joinToString(". "); Live.log("Vidéos : $text")
        tell(UploadState(percent = if (failed.isEmpty()) 100 else 0, message = text))
        // Une clé débranchée n'est ni une panne, ni à réessayer sans cesse
        return if (failed.values.any { it.second !is Refused && it.second !is Absent }) End.RETRY else if (failed.values.any { it.second is Refused }) End.REFUSED else End.DONE
    }
}

/** Lancé par Android dès que le réseau choisi est là, même appli fermée. */
class UploadJob : JobService() {
    @Volatile private var stopped = false

    override fun onStartJob(p: JobParameters): Boolean {
        val app = application as App; val now = p.jobId == NOW || p.jobId == NOW_USB
        val slots = AUTO.indexOf(p.jobId).let { i -> if (i >= 0) setOf(i) else app.store.config.value.clouds.indices.filter { (app.store.config.value.clouds[it].kind == CloudKind.USB) == (p.jobId == NOW_USB) }.toSet() }
        val shade = getSystemService(NotificationManager::class.java)
        fun note(s: UploadState) {
            val n = notification(this, "Envoi des vidéos", if (s.busy) "${s.percent} %, vidéo ${s.rank} sur ${s.total}" + (if (s.to.isEmpty()) "" else ", vers ${s.to}") else "Préparation…") { setProgress(100, s.percent, !s.busy).setOngoing(true) }
            if (p.jobId == NOW && Build.VERSION.SDK_INT >= 34) setNotification(p, 8, n, JOB_END_NOTIFICATION_POLICY_REMOVE) else if (s.busy) shade.notify(8, n)
        }
        note(UploadState())
        // Pendant un trajet, la caméra et la batterie passent d'abord
        if (Live.cam.value.filming && !now) return false
        CoroutineScope(Dispatchers.IO).launch {
            // Un NAS peut n'être joignable que par le tunnel
            if (Uploads.pending(app).any { it.slot in slots && (it.cloud.kind == CloudKind.WEBDAV || it.cloud.kind == CloudKind.S3) }) { app.vpn.hold("vidéos"); app.vpn.await() }
            var shown = 0L
            val end = try { Uploads.run(app, { stopped }, slots, !now) { s -> if (System.currentTimeMillis() - shown > 1_000) { shown = System.currentTimeMillis(); note(s) } } } finally { app.vpn.release("vidéos") }
            shade.cancel(8)
            if (end == Uploads.End.REFUSED) shade.notify(9, notification(this@UploadJob, "Vidéos non envoyées", Live.uploads.value.message))
            if (!stopped) jobFinished(p, end == Uploads.End.RETRY)
        }
        return true
    }

    override fun onStopJob(p: JobParameters): Boolean { stopped = true; return true }

    companion object {
        /** Un travail par destination : chacune a ses conditions de réseau. */
        private val AUTO = listOf(20, 22, 23)
        private const val NOW = 21
        private const val NOW_USB = 24

        private fun notification(c: Context, title: String, text: String, more: NotificationCompat.Builder.() -> Unit = {}) = NotificationCompat.Builder(c, ObdService.channel(c)).setSmallIcon(R.drawable.ic_notif).setContentTitle(title).setContentText(text)
            .setOnlyAlertOnce(true).setAutoCancel(true).setContentIntent(PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).apply(more).build()

        private fun offline(c: Context, id: Int) = JobInfo.Builder(id, ComponentName(c, UploadJob::class.java))

        private fun info(c: Context, id: Int, mobile: Boolean) = JobInfo.Builder(id, ComponentName(c, UploadJob::class.java)).apply {
            if (Build.VERSION.SDK_INT >= 28) setRequiredNetwork(NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                // Un VPN toujours actif (WireGuard…) ne doit pas bloquer l'envoi
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).apply { if (!mobile) addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) }.build())
            else setRequiredNetworkType(if (mobile) JobInfo.NETWORK_TYPE_ANY else JobInfo.NETWORK_TYPE_UNMETERED)
        }

        /** Trajet fini : l'envoi partira au retour du réseau choisi. */
        fun plan(app: App) {
            val s = app.getSystemService(JobScheduler::class.java); val waiting = Uploads.pending(app).map { it.slot }.toSet()
            app.store.config.value.clouds.forEachIndexed { i, c ->
                if (!c.auto || i !in waiting) s.cancel(AUTO[i])
                else s.schedule((if (c.kind == CloudKind.USB) offline(app, AUTO[i]) else info(app, AUTO[i], c.mobile)).setRequiresBatteryNotLow(true).setBackoffCriteria(120_000, JobInfo.BACKOFF_POLICY_LINEAR).build())
            }
        }

        /** Demandé à l'écran. Depuis Android 14, un tel envoi n'est pas limité à quelques minutes. */
        fun now(app: App) {
            val s = app.getSystemService(JobScheduler::class.java); val (usb, net) = Uploads.pending(app).partition { it.cloud.kind == CloudKind.USB }
            // La clé n'attend pas le réseau
            if (usb.isNotEmpty()) s.schedule(offline(app, NOW_USB).setOverrideDeadline(0).build())
            if (net.isEmpty()) return
            val b = info(app, NOW, true)
            if (Build.VERSION.SDK_INT >= 34) b.setUserInitiated(true).setEstimatedNetworkBytes(0, net.sumOf { it.clip.bytes })
            s.schedule(b.build())
        }
    }
}
