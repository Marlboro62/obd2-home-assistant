package io.github.marlboro62.obd2ha.data

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Trace du dernier plantage, gardée sur le téléphone seulement : la personne choisit de l'envoyer ou non. */
class LastCrash(private val file: File, private val version: String) {
    constructor(dir: File) : this(File(dir, "plantage.txt"), io.github.marlboro62.obd2ha.BuildConfig.VERSION_NAME)

    /** L'arrêt suit son cours normal : Android ferme l'appli comme avant. */
    fun watch() {
        val before = Thread.getDefaultUncaughtExceptionHandler()
        if (before is Watcher) return
        Thread.setDefaultUncaughtExceptionHandler(Watcher(this, before))
    }

    private class Watcher(val keep: LastCrash, val next: Thread.UncaughtExceptionHandler?) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(t: Thread, e: Throwable) { keep.write(t.name, e); next?.uncaughtException(t, e) }
    }

    fun write(thread: String, e: Throwable) {
        runCatching { file.writeText("$version ${SimpleDateFormat("dd/MM HH:mm:ss", Locale.FRANCE).format(Date())} ($thread)\n" + short(e)) }
    }

    /** Lignes de la trace, ou rien si elle vient d'une autre version. */
    fun read(): List<String> = runCatching { file.readLines() }.getOrDefault(emptyList()).takeIf { it.firstOrNull()?.startsWith("$version ") == true }.orEmpty()
    fun forget() { file.delete() }

    companion object {
        /** Les premières lignes de chaque erreur, puis celles de l'appli : assez pour trouver l'endroit exact. */
        fun short(e: Throwable): String = generateSequence(e) { it.cause }.take(4).joinToString("\nCause : ") { c ->
            (listOf("${c.javaClass.name} : ${c.message.orEmpty().take(300)}") + c.stackTrace.filterIndexed { i, s -> i < 8 || "obd2ha" in s.className }.take(20).map { "  ${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }).joinToString("\n")
        }
    }
}
