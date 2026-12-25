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
data class UploadState(val busy: Boolean = false, val name: String = "", val percent: Int = 0, val rank: Int = 0, val total: Int = 0, val message: String = "")

/** Envoi des vidéos, une à la fois. */
object Uploads {
    enum class End { DONE, RETRY, REFUSED }

    /** Vidéos laissées de côté par le réglage « Seulement les séquences protégées ». */
    fun skipped(app: App): Int = if (app.store.config.value.cloud.keptOnly) app.clips.list().count { !it.sent && !it.kept } else 0

    fun pending(app: App): List<Clip> = app.store.config.value.cloud.let { c -> if (c.problem() != null) emptyList() else app.clips.list().filter { !it.sent && (it.kept || !c.keptOnly) } }

    fun remote(app: App, c: Cloud, stop: () -> Boolean): Remote = when (c.kind) {
        CloudKind.WEBDAV -> WebDav(c, stop)
        CloudKind.S3 -> S3(c, stop)
        CloudKind.DRIVE -> { var got: Pair<Long, String>? = null
            // Un accès dure une heure : il est redemandé avant
            DriveRemote(c, { val now = System.currentTimeMillis(); got?.takeIf { now - it.first < 1_800_000 }?.second ?: GoogleDrive.token(app).also { t -> got = now to t } }, stop) }
        CloudKind.NONE -> throw Refused("Choisis où envoyer les vidéos.")
    }

    @Synchronized
    fun run(app: App, stop: () -> Boolean, progress: (UploadState) -> Unit = {}): End {
        var count = 0; var gone = 0L
        fun tell(s: UploadState) { Live.uploads.value = s; progress(s) }
        fun end(text: String, e: End) = e.also { Live.log("Vidéos : $text"); tell(UploadState(message = text)) }
        try {
            while (true) {
                if (stop()) return end("envoi interrompu, reprise plus tard", End.RETRY)
                val list = pending(app); val c = app.store.config.value.cloud
                val clip = list.firstOrNull() ?: return if (count == 0) End.DONE.also { tell(UploadState(message = Live.uploads.value.message)) } else (if (count == 1) "1 vidéo envoyée" else "$count vidéos envoyées").let { Live.log("Vidéos : $it"); tell(UploadState(percent = 100, message = it)); End.DONE }
                val size = clip.bytes; val all = (gone + list.sumOf { it.bytes }).coerceAtLeast(1); var shown = -1
                // 100 % seulement quand le service a confirmé la dernière vidéo
                fun step(done: Long) { val p = ((gone + done.coerceAtMost(size)) * 100 / all).toInt().coerceAtMost(99); if (p != shown) { shown = p; tell(UploadState(true, clip.file.name, p, count + 1, count + list.size)) } }
                step(0)
                remote(app, c, stop).send(clip.file, clip.file.name) { done -> step(done) }
                count++; gone += size
                app.clips.current(clip.file)?.let { f -> if (c.delete && !f.name.endsWith("_gardee.mp4")) app.clips.delete(f) else app.clips.sent(f) }
            }
        } catch (e: Refused) { return end(e.message.orEmpty(), End.REFUSED) }
        catch (e: IOException) { return end("${e.message}. Nouvel essai plus tard", End.RETRY) }
    }
}

/** Lancé par Android dès que le réseau choisi est là, même appli fermée. */
class UploadJob : JobService() {
    @Volatile private var stopped = false

    override fun onStartJob(p: JobParameters): Boolean {
        val app = application as App; val now = p.jobId == NOW
        val shade = getSystemService(NotificationManager::class.java)
        fun note(s: UploadState) {
            val n = notification(this, "Envoi des vidéos", if (s.busy) "${s.percent} %, vidéo ${s.rank} sur ${s.total}" else "Préparation…") { setProgress(100, s.percent, !s.busy).setOngoing(true) }
            if (now && Build.VERSION.SDK_INT >= 34) setNotification(p, 8, n, JOB_END_NOTIFICATION_POLICY_REMOVE) else if (s.busy) shade.notify(8, n)
        }
        note(UploadState())
        // Pendant un trajet, la caméra et la batterie passent d'abord
        if (Live.cam.value.filming && !now) return false
        CoroutineScope(Dispatchers.IO).launch {
            var shown = 0L
            val end = Uploads.run(app, { stopped }) { s -> if (System.currentTimeMillis() - shown > 1_000) { shown = System.currentTimeMillis(); note(s) } }
            shade.cancel(8)
            if (end == Uploads.End.REFUSED) shade.notify(9, notification(this@UploadJob, "Vidéos non envoyées", Live.uploads.value.message))
            if (!stopped) jobFinished(p, end == Uploads.End.RETRY)
        }
        return true
    }

    override fun onStopJob(p: JobParameters): Boolean { stopped = true; return true }

    companion object {
        private const val AUTO = 20
        private const val NOW = 21

        private fun notification(c: Context, title: String, text: String, more: NotificationCompat.Builder.() -> Unit = {}) = NotificationCompat.Builder(c, ObdService.channel(c)).setSmallIcon(R.drawable.ic_notif).setContentTitle(title).setContentText(text)
            .setOnlyAlertOnce(true).setAutoCancel(true).setContentIntent(PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).apply(more).build()

        private fun info(c: Context, id: Int, mobile: Boolean) = JobInfo.Builder(id, ComponentName(c, UploadJob::class.java)).apply {
            if (Build.VERSION.SDK_INT >= 28) setRequiredNetwork(NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                // Un VPN toujours actif (WireGuard…) ne doit pas bloquer l'envoi
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).apply { if (!mobile) addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) }.build())
            else setRequiredNetworkType(if (mobile) JobInfo.NETWORK_TYPE_ANY else JobInfo.NETWORK_TYPE_UNMETERED)
        }

        /** Trajet fini : l'envoi partira au retour du réseau choisi. */
        fun plan(app: App) {
            val c = app.store.config.value.cloud; val s = app.getSystemService(JobScheduler::class.java)
            if (!c.auto || Uploads.pending(app).isEmpty()) { s.cancel(AUTO); return }
            s.schedule(info(app, AUTO, c.mobile).setRequiresBatteryNotLow(true).setBackoffCriteria(120_000, JobInfo.BACKOFF_POLICY_LINEAR).build())
        }

        /** Demandé à l'écran. Depuis Android 14, un tel envoi n'est pas limité à quelques minutes. */
        fun now(app: App) {
            val b = info(app, NOW, true)
            if (Build.VERSION.SDK_INT >= 34) b.setUserInitiated(true).setEstimatedNetworkBytes(0, Uploads.pending(app).sumOf { it.bytes })
            app.getSystemService(JobScheduler::class.java).schedule(b.build())
        }
    }
}
