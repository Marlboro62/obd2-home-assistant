package io.github.marlboro62.obd2ha.service

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import io.github.marlboro62.obd2ha.core.Absent
import io.github.marlboro62.obd2ha.core.Cloud
import io.github.marlboro62.obd2ha.core.Refused
import io.github.marlboro62.obd2ha.core.Remote
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream

/** Dossier choisi par l'utilisateur sur une clé USB, ou ailleurs sur le téléphone. L'appli n'a accès qu'à lui. */
class UsbRemote(private val files: ContentResolver, private val c: Cloud, stop: () -> Boolean = { false }) : Remote(stop) {
    private val tree: Uri = Uri.parse(c.url)

    private class Entry(val uri: Uri, val name: String, val size: Long, val folder: Boolean)

    /** Android parle de la clé absente de plusieurs façons, toutes dues au fournisseur de fichiers. */
    private fun <T> onKey(what: String, use: () -> T): T = try { use() }
    catch (e: IOException) { throw if (e is Refused || e is Absent || e.message == STOPPED) e else if (generateSequence<Throwable>(e) { it.cause }.any { "ENOSPC" in it.message.orEmpty() }) Refused("Plus de place sur la clé USB") else if (here()) IOException(what, e) else Absent(GONE) }
    catch (e: RuntimeException) { throw if (here()) IOException(what, e) else Absent(GONE) }

    private fun here() = try { children(root()); true } catch (e: Exception) { false }
    private fun root() = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    private fun children(parent: Uri): List<Entry> {
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE, Document.COLUMN_MIME_TYPE)
        val found = files.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent)), columns, null, null, null) ?: throw Absent(GONE)
        return found.use { q -> buildList { while (q.moveToNext()) add(Entry(DocumentsContract.buildDocumentUriUsingTree(tree, q.getString(0)), q.getString(1).orEmpty(), if (q.isNull(2)) -1 else q.getLong(2), q.getString(3) == Document.MIME_TYPE_DIR)) } }
    }

    private fun folder(): Uri {
        if (files.persistedUriPermissions.none { it.uri == tree && it.isWritePermission }) throw Refused("Choisis à nouveau le dossier de la clé USB")
        if (!here()) throw Absent(GONE)
        return c.folders.fold(root()) { parent, name ->
            children(parent).find { it.folder && it.name.equals(name, true) }?.uri ?: DocumentsContract.createDocument(files, parent, Document.MIME_TYPE_DIR, name) ?: throw IOException("Dossier impossible à créer sur la clé USB")
        }
    }

    private fun put(folder: Uri, name: String, type: String, size: Long, from: InputStream, progress: (Long) -> Unit): Uri {
        // Reste d'une copie coupée
        children(folder).filter { !it.folder && it.name == name }.forEach { DocumentsContract.deleteDocument(files, it.uri) }
        val to = DocumentsContract.createDocument(files, folder, type, name) ?: throw IOException("Fichier impossible à créer sur la clé USB")
        try {
            (files.openFileDescriptor(to, "w") ?: throw IOException("Écriture impossible sur la clé USB")).use { d ->
                FileOutputStream(d.fileDescriptor).use { out ->
                    val b = ByteArray(262_144); var done = 0L
                    while (true) { if (stop()) throw IOException(STOPPED); val n = from.read(b); if (n < 0) break; out.write(b, 0, n); done += n; progress(done) }
                    // Tout est vraiment sur la clé avant de le dire : elle peut être retirée juste après
                    out.flush(); runCatching { d.fileDescriptor.sync() }
                }
            }
            if (children(folder).find { it.uri == to }?.size != size) throw IOException("Fichier incomplet sur la clé USB")
            return to
        } catch (e: Exception) { runCatching { DocumentsContract.deleteDocument(files, to) }; throw e }
    }

    override fun check() = onKey("Écriture impossible sur la clé USB") {
        val text = "OBD2HA".toByteArray(); val f = put(folder(), PROBE, "text/plain", text.size.toLong(), text.inputStream()) {}
        val back = files.openInputStream(f)?.use { it.readBytes() }; DocumentsContract.deleteDocument(files, f)
        if (back?.contentEquals(text) != true) throw IOException("La clé USB ne rend pas le fichier d'essai")
    }

    override fun send(file: File, name: String, progress: (Long) -> Unit) = onKey("Écriture impossible sur la clé USB") { file.inputStream().use { put(folder(), name, "video/mp4", file.length(), it, progress) }; Unit }

    private companion object { const val GONE = "clé USB non branchée"; const val STOPPED = "Envoi interrompu" }
}
