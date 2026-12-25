package uk.jj.grabpro

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** A collection the user made in the library: a name and the files in it, by address. */
data class LibCollection(val id: String, val name: String, val items: List<String>, val created: Long = System.currentTimeMillis()) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("items", JSONArray(items)).put("created", created)

    companion object {
        fun fromJson(o: JSONObject) = LibCollection(
            o.getString("id"), o.optString("name", "Collection"),
            o.optJSONArray("items")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList(),
            o.optLong("created"),
        )
    }
}

/** The library's collections, kept encrypted on the phone. A file can be in any number of them. */
object Shelves {
    val collections = MutableStateFlow<List<LibCollection>>(emptyList())
    private var file: File? = null
    private var app: Context? = null

    fun init(ctx: Context) {
        app = ctx.applicationContext
        val f = File(ctx.filesDir, "collections.json").also { file = it }
        collections.value = try {
            if (!f.exists()) emptyList()
            else JSONArray(uk.jj.grabpro.secure.SecureFiles.readText(ctx, f)).let { a -> (0 until a.length()).map { LibCollection.fromJson(a.getJSONObject(it)) } }
        } catch (e: Exception) { Log.w(App.TAG, "collections load failed", e); emptyList() }
    }

    @Synchronized private fun change(f: (List<LibCollection>) -> List<LibCollection>) {
        collections.value = f(collections.value)
        val c = app ?: return
        val dest = file ?: return
        try { uk.jj.grabpro.secure.SecureFiles.writeText(c, dest, JSONArray().apply { collections.value.forEach { put(it.toJson()) } }.toString()) }
        catch (e: Exception) { Log.w(App.TAG, "collections save failed", e) }
    }

    fun create(name: String, first: String? = null): LibCollection {
        val c = LibCollection(UUID.randomUUID().toString(), name.trim().take(60).ifBlank { "Collection" }, listOfNotNull(first))
        change { it + c }
        return c
    }

    fun rename(id: String, name: String) = change { l -> l.map { if (it.id == id) it.copy(name = name.trim().take(60).ifBlank { it.name }) else it } }
    fun delete(id: String) = change { l -> l.filterNot { it.id == id } }

    fun toggle(id: String, item: String) = change { l ->
        l.map { if (it.id != id) it else if (item in it.items) it.copy(items = it.items - item) else it.copy(items = listOf(item) + it.items) }
    }

    /** A file was renamed or moved: its address changed. */
    fun moved(from: String, to: String) = change { l -> l.map { c -> c.copy(items = c.items.map { if (it == from) to else it }) } }

    /** A file was deleted: drop it from every collection. */
    fun forget(item: String) = forget(setOf(item))

    fun forget(items: Set<String>) {
        if (collections.value.none { c -> c.items.any { it in items } }) return
        change { l -> l.map { c -> c.copy(items = c.items.filterNot { it in items }) } }
    }

    fun replaceAll(list: List<LibCollection>) = change { list }
}
