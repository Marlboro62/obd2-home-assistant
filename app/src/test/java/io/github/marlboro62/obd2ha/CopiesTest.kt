package io.github.marlboro62.obd2ha

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.test.core.app.ApplicationProvider
import io.github.marlboro62.obd2ha.core.*
import io.github.marlboro62.obd2ha.data.*
import io.github.marlboro62.obd2ha.service.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config as Android
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** Clé USB simulée : un dossier du PC, qu'on peut « débrancher ». Robolectric n'interroge pas un vrai DocumentsProvider : celui-ci répond aux mêmes appels. */
class FakeKey : ContentProvider() {
    companion object { lateinit var base: File; var plugged = true; var short = false }
    override fun onCreate() = true
    private fun file(u: Uri): File { if (!plugged) throw IllegalArgumentException("débranchée"); return File(base, DocumentsContract.getDocumentId(u).removePrefix("cle:")) }
    private fun id(f: File) = "cle:" + f.relativeTo(base).invariantSeparatorsPath
    override fun query(u: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor {
        val l = file(u).listFiles()!!; return MatrixCursor(p!!).apply {
            for (f in l) addRow(p.map { when (it) { Document.COLUMN_DOCUMENT_ID -> id(f); Document.COLUMN_DISPLAY_NAME -> f.name; Document.COLUMN_SIZE -> f.length() - if (short) 1 else 0; else -> if (f.isDirectory) Document.MIME_TYPE_DIR else "video/mp4" } })
        }
    }
    override fun call(method: String, arg: String?, x: Bundle?): Bundle {
        val u = x!!.getParcelable("uri", Uri::class.java)!!
        if (method == "android:deleteDocument") { file(u).delete(); return Bundle() }
        assertEquals("android:createDocument", method)
        val f = File(file(u), x.getString(Document.COLUMN_DISPLAY_NAME)!!); if (x.getString(Document.COLUMN_MIME_TYPE) == Document.MIME_TYPE_DIR) f.mkdir() else f.createNewFile()
        return Bundle().apply { putParcelable("uri", DocumentsContract.buildDocumentUriUsingTree(u, id(f))) }
    }
    override fun openFile(u: Uri, mode: String): ParcelFileDescriptor = ParcelFileDescriptor.open(file(u), ParcelFileDescriptor.parseMode(mode))
    override fun getType(u: Uri): String? = null
    override fun insert(u: Uri, v: ContentValues?): Uri? = null
    override fun delete(u: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}

/** Plusieurs copies d'une vidéo : maison, extérieur, clé USB. */
@RunWith(RobolectricTestRunner::class)
@Android(sdk = [35])
class CopiesTest {
    private val app: App = ApplicationProvider.getApplicationContext()
    private val got = CopyOnWriteArrayList<String>()
    @Volatile private var down = false
    private lateinit var server: com.sun.net.httpserver.HttpServer
    private val tree = DocumentsContract.buildTreeDocumentUri("essai.cle", "cle:")

    @Before fun begin() {
        FakeKey.base = kotlin.io.path.createTempDirectory("cle").toFile(); FakeKey.plugged = true; FakeKey.short = false
        Robolectric.buildContentProvider(FakeKey::class.java).create(ProviderInfo().apply { authority = "essai.cle" })
        app.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val sizes = java.util.concurrent.ConcurrentHashMap<String, Int>()
        server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { x ->
            val body = x.requestBody.readBytes().size; val path = x.requestURI.path
            when { down -> x.sendResponseHeaders(503, -1)
                x.requestMethod == "PUT" -> { sizes[path] = body; got += path; x.sendResponseHeaders(201, -1) }
                x.requestMethod == "HEAD" -> { sizes[path]?.let { x.responseHeaders.add("Content-Length", "$it") }; x.sendResponseHeaders(if (sizes.containsKey(path)) 200 else 404, -1) }
                else -> x.sendResponseHeaders(201, -1) }
            x.close()
        }
        server.start()
    }

    @After fun end() { server.stop(0); FakeKey.base.deleteRecursively(); Live.uploads.value = UploadState() }

    private fun nas(folder: String = "OBD2HA") = Cloud(CloudKind.WEBDAV, "http://127.0.0.1:${server.address.port}/v", "moi", "SECRET", folder = folder)
    private val usb = Cloud(CloudKind.USB, tree.toString())
    private fun clip(at: Long, kept: Boolean = false) = app.clips.finish(app.clips.begin("Mercedes", at).apply { writeBytes(ByteArray(300_000) { 7 }) }, kept)!!
    private fun set(a: Cloud, b: Cloud = Cloud(), c: Cloud = Cloud()) = app.store.update { it.copy(cloud = a, cloud2 = b, cloud3 = c) }
    private fun send(slots: Set<Int> = setOf(0, 1, 2), quiet: Boolean = false): Uploads.End { var r: Uploads.End? = null; thread { r = Uploads.run(app, { false }, slots, quiet) }.join(); return r!! }
    private fun onKey() = FakeKey.base.walk().filter { it.isFile }.map { it.name }.sorted().toList()

    @Test fun essaiCle() { UsbRemote(app.contentResolver, usb).run { try { app.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, "cle:"), arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_SIZE), null, null, null)!!.close(); check() } catch (e: Exception) { throw AssertionError(generateSequence<Throwable>(e) { it.cause }.joinToString(" < ") { "$it @ ${it.stackTrace.take(6)}" }) } } }

    @Test fun troisCopies() {
        set(nas("maison").copy(delete = true), nas("dehors").copy(keptOnly = true), usb)
        val a = clip(1_766_000_000_000); val b = clip(1_766_000_200_000, true)
        assertEquals(listOf(0, 0, 1, 2, 2), Uploads.pending(app).map { it.slot })
        // Clé absente : les autres copies se font, et la vidéo reste sur le téléphone
        FakeKey.plugged = false
        assertEquals(Uploads.End.DONE, send()); assertEquals("3 copies envoyées. USB : clé USB non branchée", Live.uploads.value.message)
        assertEquals(1, got.count { "/dehors/" in it }); assertEquals(2, got.count { "/maison/" in it })
        assertTrue(a.exists() && b.exists()); assertEquals(listOf(setOf(0), setOf(0, 1)), app.clips.list().map { it.sentTo })
        // Essai automatique sans clé : rien n'est affiché
        assertEquals(Uploads.End.DONE, send(setOf(2), true)); assertEquals("3 copies envoyées. USB : clé USB non branchée", Live.uploads.value.message)
        // Clé branchée : elle reçoit les deux, et seule la vidéo non protégée quitte le téléphone
        FakeKey.plugged = true
        assertEquals(Uploads.End.DONE, send()); assertEquals(listOf(a.name, b.name).sorted(), onKey()); assertEquals(300_000L, File(FakeKey.base, "OBD2HA/${a.name}").length())
        assertFalse(a.exists()); assertTrue(b.exists()); assertEquals(setOf(0, 1, 2), app.clips.list().single().sentTo)
    }

    @Test fun panneEtCleFautive() {
        set(nas(), usb); val a = clip(1_766_000_000_000)
        down = true; assertEquals(Uploads.End.RETRY, send()); assertEquals(setOf(1), app.clips.list().single().sentTo); assertTrue(Live.uploads.value.message.startsWith("1 copie envoyée. NAS (WebDAV) : "))
        down = false; assertEquals(Uploads.End.DONE, send(setOf(0))); assertEquals(setOf(0, 1), app.clips.list().single().sentTo)
        // Fichier incomplet sur la clé : pas de marque, pas de reste
        app.clips.forget(1); FakeKey.short = true
        assertEquals(Uploads.End.RETRY, send()); assertEquals(setOf(0), app.clips.list().single().sentTo); assertTrue(onKey().isEmpty()); assertTrue(a.exists())
        FakeKey.short = false; UsbRemote(app.contentResolver, usb).check(); assertTrue(onKey().isEmpty())
        // Accord perdu : dossier à choisir de nouveau
        app.contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        assertThrows(Refused::class.java) { UsbRemote(app.contentResolver, usb).check() }
    }

    @Test fun marquesEtPlace() {
        set(nas(), usb); val a = clip(1_766_000_000_000); val b = clip(1_766_000_200_000)
        app.clips.sent(a); app.clips.sent(b); app.clips.sent(b, 1)
        // Place pleine : part d'abord celle que toutes les destinations ont reçue
        val c = app.store.config.value; app.clips.trim(300_000) { Uploads.done(c, it) }; assertEquals(listOf(a), app.clips.list().map { it.file })
        // Les marques suivent le fichier protégé, puis disparaissent avec lui
        app.clips.sent(a, 2); val kept = app.clips.keep(a, true); assertEquals(setOf(0, 2), app.clips.list().single().sentTo)
        app.clips.forget(0); assertEquals(setOf(2), app.clips.list().single().sentTo); app.clips.list().forEach { app.clips.delete(it.file) }; assertTrue(app.clips.dir.listFiles()!!.isEmpty())
    }

    @Test fun reglagesEtTravaux() {
        val c = Config(cloud = nas(), cloud2 = Cloud(CloudKind.DRIVE, mobile = true), cloud3 = usb); assertEquals(c, Json.read(Json.write(c)))
        val text = Backup.write(c, false); assertFalse("SECRET" in text); assertEquals(c.clouds, Backup.restore(c, Backup.read(text)!!).clouds)
        app.store.update { c.copy(phone = it.phone) }; clip(1_766_000_000_000)
        val jobs = app.getSystemService(android.app.job.JobScheduler::class.java); UploadJob.plan(app); assertEquals(3, jobs.allPendingJobs.size)
        // La clé n'attend pas le réseau
        assertEquals(1, jobs.allPendingJobs.count { it.requiredNetwork == null })
        set(nas(), Cloud(), usb.copy(auto = false)); UploadJob.plan(app); assertEquals(1, jobs.allPendingJobs.size)
        jobs.cancelAll(); UploadJob.now(app); assertEquals(2, jobs.allPendingJobs.size)
        // Changer de service : il n'a encore rien reçu
        app.draft.discard(); app.draft.commit(); app.clips.list().forEach { app.clips.sent(it.file, 0); app.clips.sent(it.file, 2) }
        app.draft.update { it.copy(cloud3 = Cloud(CloudKind.DRIVE)) }; app.draft.commit(); assertEquals(setOf(0), app.clips.list().single().sentTo)
    }
}
