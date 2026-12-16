package com.stremio.mobile.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Kullanicinin kendi listelerindeki bir film/dizi. */
data class UserListItem(
    val type: String,
    val id: String,
    val name: String,
    val poster: String?,
)

/** Kullanicinin olusturdugu liste ("Izlemek istediklerim" vb.). */
data class UserList(
    val id: String,
    val name: String,
    val items: List<UserListItem>,
)

/**
 * Kullanici listeleri: telefonda (SharedPreferences) saklanir, hesaba senkronize edilmez.
 * Ilk acilista "Izlemek istediklerim" listesi hazir gelir.
 */
object UserListsStore {
    private const val PREFS = "user_lists"
    private const val KEY = "lists"
    const val DEFAULT_LIST_NAME = "İzlemek istediklerim"

    private var appContext: Context? = null
    private val state = MutableStateFlow<List<UserList>>(emptyList())
    val lists: StateFlow<List<UserList>> = state.asStateFlow()

    fun init(context: Context) {
        if (appContext != null) return
        appContext = context.applicationContext
        val loaded = runCatching { load() }.getOrDefault(emptyList())
        state.value = loaded.ifEmpty {
            listOf(UserList(UUID.randomUUID().toString(), DEFAULT_LIST_NAME, emptyList()))
        }
        if (loaded.isEmpty()) save()
    }

    fun create(name: String): UserList? {
        val clean = name.trim().take(40)
        if (clean.isEmpty()) return null
        state.value.firstOrNull { it.name.equals(clean, ignoreCase = true) }?.let { return it }
        val list = UserList(UUID.randomUUID().toString(), clean, emptyList())
        state.value = state.value + list
        save()
        return list
    }

    fun delete(listId: String) {
        state.value = state.value.filterNot { it.id == listId }
        save()
    }

    fun contains(listId: String, type: String, id: String): Boolean =
        state.value.firstOrNull { it.id == listId }?.items?.any { it.type == type && it.id == id } == true

    /** Listede varsa cikarir, yoksa en basa ekler. Eklendiyse true. */
    fun toggle(listId: String, item: UserListItem): Boolean {
        var added = false
        state.value = state.value.map { list ->
            if (list.id != listId) return@map list
            val exists = list.items.any { it.type == item.type && it.id == item.id }
            added = !exists
            list.copy(
                items = if (exists) {
                    list.items.filterNot { it.type == item.type && it.id == item.id }
                } else {
                    listOf(item) + list.items
                },
            )
        }
        save()
        return added
    }

    private fun prefs() = appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun load(): List<UserList> {
        val raw = prefs()?.getString(KEY, null) ?: return emptyList()
        val array = JSONArray(raw)
        return (0 until array.length()).mapNotNull { index ->
            val obj = array.optJSONObject(index) ?: return@mapNotNull null
            val itemsJson = obj.optJSONArray("items") ?: JSONArray()
            UserList(
                id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
                name = obj.optString("name"),
                items = (0 until itemsJson.length()).mapNotNull { i ->
                    val it = itemsJson.optJSONObject(i) ?: return@mapNotNull null
                    UserListItem(
                        type = it.optString("type"),
                        id = it.optString("id"),
                        name = it.optString("name"),
                        poster = it.optString("poster").takeIf { p -> p.isNotBlank() },
                    )
                },
            )
        }
    }

    private fun save() {
        val array = JSONArray()
        state.value.forEach { list ->
            val items = JSONArray()
            list.items.forEach { item ->
                items.put(
                    JSONObject()
                        .put("type", item.type)
                        .put("id", item.id)
                        .put("name", item.name)
                        .put("poster", item.poster ?: ""),
                )
            }
            array.put(JSONObject().put("id", list.id).put("name", list.name).put("items", items))
        }
        prefs()?.edit()?.putString(KEY, array.toString())?.apply()
    }
}
