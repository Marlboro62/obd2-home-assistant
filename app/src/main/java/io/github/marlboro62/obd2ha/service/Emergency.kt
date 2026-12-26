package io.github.marlboro62.obd2ha.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import io.github.marlboro62.obd2ha.App
import io.github.marlboro62.obd2ha.R
import io.github.marlboro62.obd2ha.core.Crash
import io.github.marlboro62.obd2ha.core.HaSender
import io.github.marlboro62.obd2ha.ui.EmergencyActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

enum class Stage {
    /** Compte à rebours : « Je vais bien » arrête tout. */
    COUNT,
    /** Envoi à Home Assistant, répété jusqu'à ce qu'il passe. */
    SENDING,
    /** Quelqu'un a été prévenu. */
    TOLD,
    /** L'alerte n'a prévenu personne : la raison est affichée. */
    ALONE,
    /** « Je vais bien » après l'alerte. */
    FINE,
}

data class Alert(val crash: Crash, val until: Long, val stage: Stage = Stage.COUNT, val note: String = "")

/** Alerte accident : sirène, compte à rebours, puis message à Home Assistant. Vit dans l'appli, pas dans la lecture : l'arrêter n'interrompt pas l'alerte. */
class Emergency(private val app: App, private val scope: CoroutineScope) {
    /** Raccourci par les tests seulement. */
    @Volatile var countdown = COUNTDOWN
    val state = MutableStateFlow<Alert?>(null)
    private var job: Job? = null
    private var siren: Siren? = null
    private var wake: PowerManager.WakeLock? = null
    @Volatile private var tried = false
    @Volatile private var sent = false

    @Synchronized fun raise(crash: Crash) {
        val now = state.value
        // Un vrai accident remplace un essai, jamais l'inverse
        if (now != null && !(now.crash.test && !crash.test) && now.stage != Stage.FINE) return
        end()
        tried = false; sent = false
        state.value = Alert(crash, System.currentTimeMillis() + countdown)
        Live.log(if (crash.test) "Essai de l'alerte accident" else "Accident possible détecté")
        wake = runCatching { app.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OBD2HA:accident").apply { acquire(3_600_000) } }.getOrNull()
        show(crash)
        siren = Siren(app)
        job = scope.launch {
            while (isActive && System.currentTimeMillis() < (state.value?.until ?: 0)) delay(100)
            quiet()
            deliver(crash)
        }
    }

    /** La sirène se tait, pour s'entendre au téléphone ; le compte à rebours continue. */
    @Synchronized fun quiet() { siren?.stop(); siren = null }

    /** « Je vais bien » : rien ne part, ou les personnes prévenues sont rassurées. */
    @Synchronized fun fine() {
        val a = state.value ?: return
        if (a.stage == Stage.FINE) return
        end()
        Live.log("Alerte accident arrêtée : « Je vais bien »")
        if (!tried) { state.value = null; return }
        val known = sent
        state.value = a.copy(stage = Stage.FINE, note = "Envoi du message rassurant…")
        job = scope.launch {
            val note = send(a.crash.fine(known), 600_000) { ha -> if (ha.told) "Les personnes prévenues savent que tu vas bien." else "Personne n'avait été prévenu." }
            state.update { if (it?.crash?.id == a.crash.id) it.copy(note = note) else it }
        }
    }

    /** Ferme l'écran une fois l'alerte finie, ou un essai à tout moment. */
    @Synchronized fun close() {
        val a = state.value ?: return
        if (!a.crash.test && a.stage != Stage.FINE) return
        // Le message rassurant finit de partir derrière l'écran fermé
        if (a.stage != Stage.FINE) end()
        state.value = null
    }

    private fun end() {
        job?.cancel(); job = null; quiet()
        wake?.takeIf { it.isHeld }?.release(); wake = null
        app.getSystemService(NotificationManager::class.java).cancel(ID)
    }

    private fun stage(crash: Crash, stage: Stage, note: String) = state.update { if (it?.crash?.id == crash.id && it.stage != Stage.FINE) it.copy(stage = stage, note = note) else it }

    private suspend fun deliver(crash: Crash) {
        stage(crash, Stage.SENDING, "Envoi de l'alerte à Home Assistant…")
        tried = true
        var alone = 0
        while (true) {
            var told = false
            val note = send(crash.alert(), if (crash.test) 20_000 else 3_600_000) { ha -> told = ha.told; if (ha.told) "" else NOBODY }
            if (told) { sent = true; stage(crash, Stage.TOLD, "Home Assistant a prévenu les personnes choisies."); return }
            stage(crash, Stage.ALONE, note)
            // Home Assistant redémarre peut-être : ses téléphones se relient un peu après
            if (crash.test || note != NOBODY || ++alone > 20) return
            delay(15_000)
        }
    }

    /** Envoie jusqu'à ce que Home Assistant réponde, et dit ce qu'il en est. */
    private suspend fun send(form: List<Pair<String, String>>, forMs: Long, answered: (HaSender) -> String): String {
        val end = System.currentTimeMillis() + forMs
        app.vpn.hold("accident")
        try {
            while (true) {
                val url = app.store.config.value.url
                if (HaSender.problem(url) != null) return "Home Assistant n'est pas relié : personne n'a été prévenu. Appelle toi-même."
                app.vpn.await()
                val ha = HaSender(url)
                when (val r = ha.send(form)) {
                    HaSender.Result.Ok -> { if (ha.crash) app.alertReady.value = ha.told; return if (ha.crash) answered(ha) else OLD }
                    HaSender.Result.UnknownWebhook -> return HaSender.UNKNOWN
                    is HaSender.Result.Failed -> {
                        if (System.currentTimeMillis() > end) return "Alerte non envoyée : ${r.reason}"
                        state.update { it?.copy(note = "${r.reason}. Nouvel essai…") }
                    }
                }
                delay(3_000)
            }
        } finally { app.vpn.release("accident") }
    }

    /** Écran d'alerte, même verrouillé. Si Android le refuse, la notification reste. */
    private fun show(crash: Crash) {
        val open = Intent(app, EmergencyActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pending = PendingIntent.getActivity(app, 2, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Accident", NotificationManager.IMPORTANCE_HIGH).apply { setSound(null, null); lockscreenVisibility = NotificationCompat.VISIBILITY_PUBLIC })
        runCatching {
            manager.notify(ID, NotificationCompat.Builder(app, CHANNEL).setSmallIcon(R.drawable.ic_notif).setContentTitle(if (crash.test) "ESSAI : accident détecté ?" else "Accident détecté ?")
                .setContentText("Appuie ici pour répondre ou appeler les secours").setPriority(NotificationCompat.PRIORITY_MAX).setCategory(NotificationCompat.CATEGORY_ALARM)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC).setOngoing(true).setContentIntent(pending).setFullScreenIntent(pending, true).build())
        }
        // Permis seulement quand l'appli est à l'écran ; sinon la notification s'en charge
        runCatching { app.startActivity(open) }
    }

    companion object {
        const val COUNTDOWN = 30_000L
        private const val CHANNEL = "accident"
        private const val ID = 20
        const val NOBODY = "Home Assistant a reçu l'alerte, mais n'a personne à prévenir : choisis les téléphones dans OBD2HA > Configurer > Prévenir en cas d'accident."
        private const val OLD = "Mets à jour l'intégration OBD2HA dans Home Assistant : elle ne connaît pas encore l'alerte accident."
    }
}

/** Sonnerie d'alarme, vibreur et voix. Un téléphone qui en refuse un garde les autres. */
private class Siren(context: Context) {
    private val sound = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    private val player = runCatching {
        MediaPlayer().apply {
            setAudioAttributes(sound); setDataSource(context, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)); isLooping = true
            setOnPreparedListener { runCatching { it.start() } }; prepareAsync()
        }
    }.getOrNull()
    private val vibrator = context.getSystemService(Vibrator::class.java)
    private var voice: TextToSpeech? = null

    init {
        runCatching { vibrator?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 700, 400), 0), sound) }
        voice = runCatching {
            TextToSpeech(context) { ok ->
                if (ok == TextToSpeech.SUCCESS) voice?.run { language = Locale.FRENCH; setAudioAttributes(sound); speak("Choc détecté. Si tout va bien, appuie sur : je vais bien.", TextToSpeech.QUEUE_FLUSH, null, "accident") }
            }
        }.getOrNull()
    }

    fun stop() {
        runCatching { player?.release() }; runCatching { vibrator?.cancel() }; runCatching { voice?.shutdown() }
    }
}
