package io.github.marlboro62.obd2ha.data

import io.github.marlboro62.obd2ha.core.Vehicle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Modifications en attente : rien n'est appliqué avant [commit]. */
class Draft(private val store: Store) : ConfigStore {
    private var base = store.config.value
    private val state = MutableStateFlow(base)
    private val changed = MutableStateFlow(false)
    override val config: StateFlow<Config> = state
    val dirty: StateFlow<Boolean> = changed
    /** Change à chaque annulation, pour que les champs de saisie reprennent les valeurs enregistrées. */
    val revision = MutableStateFlow(0)
    override val trips: File get() = store.trips
    var onCommit: () -> Unit = {}
    var onDelete: () -> Unit = {}

    init { store.onChange = ::follow }

    // Même verrou que l'enregistrement : le service écrit aussi depuis un autre fil
    override fun update(change: (Config) -> Config) = synchronized(store) { set(change(state.value)) }

    /** Supprimer une voiture est déjà confirmé à l'écran : c'est immédiat. */
    override fun delete(id: String) { synchronized(store) { super.delete(id); store.delete(id) }; onDelete() }

    override fun commit() {
        synchronized(store) {
            val next = state.value
            store.update { next }
            base = store.config.value; set(base)
        }
        onCommit()
    }

    fun discard() = synchronized(store) { set(base); revision.value++ }

    private fun set(c: Config) { state.value = c; changed.value = c != base }

    /** Le service a enregistré quelque chose (compteurs, protocole trouvé…) : le brouillon le reprend sans perdre la saisie. */
    private fun follow(now: Config) {
        val mine = if (state.value == base) now else Merge.config(base, state.value, now)
        base = now; set(mine)
    }
}

/** Réunit deux modifications de la même configuration : ce qui a été modifié ici l'emporte, le reste suit l'autre. */
object Merge {
    fun config(base: Config, mine: Config, theirs: Config): Config =
        Json.read(objects(JSONObject(Json.write(base)), JSONObject(Json.write(mine)), JSONObject(Json.write(theirs))).toString())

    private fun same(a: Any?, b: Any?) = a?.toString() == b?.toString()

    private fun objects(base: JSONObject, mine: JSONObject, theirs: JSONObject): JSONObject {
        val out = JSONObject()
        for (k in (mine.keys().asSequence() + theirs.keys().asSequence()).toSet()) {
            val b = base.opt(k); val m = mine.opt(k); val t = theirs.opt(k)
            val v = when {
                same(m, b) -> t
                same(t, b) -> m
                b is JSONObject && m is JSONObject && t is JSONObject -> objects(b, m, t)
                b is JSONArray && m is JSONArray && t is JSONArray && listOf(b, m, t).all(::identified) -> lists(b, m, t)
                else -> m
            }
            if (v != null) out.put(k, v)
        }
        return out
    }

    private fun items(a: JSONArray) = (0 until a.length()).map { a.get(it) }
    private fun identified(a: JSONArray) = items(a).all { it is JSONObject && it.has("id") }

    private fun lists(base: JSONArray, mine: JSONArray, theirs: JSONArray): JSONArray {
        fun byId(a: JSONArray) = items(a).associate { (it as JSONObject).getString("id") to it }
        val b = byId(base); val m = byId(mine); val t = byId(theirs)
        val kept = m.mapNotNull { (id, v) -> val o = b[id]; val u = t[id]; if (u != null) objects(o ?: JSONObject(), v, u) else v.takeIf { o == null } }
        return JSONArray(kept + t.filterKeys { it !in b && it !in m }.values)
    }
}
