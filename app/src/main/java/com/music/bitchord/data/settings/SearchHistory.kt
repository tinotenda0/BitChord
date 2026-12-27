package com.music.bitchord.data.settings

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import com.music.bitchord.data.model.SearchHistoryEntity
import com.music.bitchord.data.model.withCorrectedType

/**
 * What's been searched for lately, kept on this device only.
 *
 * YouTube Music has an account-level search history, but reading it back needs
 * a separate signed-in call on every keystroke's worth of empty query — and it
 * would be wrong for a signed-out user. A local list is instant, works either
 * way, and is what Spotify and Apple Music show in the same spot.
 *
 * Fork: one list per person signed in to Google here, so people sharing a TV
 * don't see each other's searches. See [follow].
 *
 * Stored as JSON rather than a delimited string: a query can contain any
 * character, separators included.
 */
object SearchHistory {

    /** Deep enough to be useful, shallow enough that the list stays scannable. */
    private const val MAX_ENTRIES = 20

    private lateinit var prefs: SharedPreferences
    private val json = Json
    private val serializer = ListSerializer(SearchHistoryEntity.serializer())
    private val addonSerializer = ListSerializer(String.serializer())

    /** What the keys of the person using the app end in; empty while nobody is signed in. */
    @Volatile
    private var owner = ""

    private val _recent = MutableStateFlow<List<SearchHistoryEntity>>(emptyList())

    /** Most recent first. */
    val recent: StateFlow<List<SearchHistoryEntity>> = _recent.asStateFlow()

    private val _addonRecent = MutableStateFlow<List<String>>(emptyList())

    /**
     * What was typed into the Addons search, most recent first. Text only: an
     * addon search has no entity worth remembering, and re-running the words
     * is what a tap on it should do.
     */
    val addonRecent: StateFlow<List<String>> = _addonRecent.asStateFlow()

    fun recordAddonQuery(query: String) {
        val text = query.trim()
        if (text.isEmpty()) return
        saveAddon((listOf(text) + _addonRecent.value.filterNot { it.equals(text, ignoreCase = true) }).take(MAX_ENTRIES))
    }

    fun removeAddonQuery(query: String) = saveAddon(_addonRecent.value.filterNot { it == query })

    fun clearAddonQueries() = saveAddon(emptyList())

    private fun saveAddon(value: List<String>) {
        _addonRecent.value = value
        prefs.edit().putString(KEY_ADDON_HISTORY + owner, json.encodeToString(addonSerializer, value)).apply()
    }

    fun init(context: Context) {
        init(context.getSharedPreferences("bitchord_settings", Context.MODE_PRIVATE))
    }

    internal fun init(prefs: SharedPreferences) {
        this.prefs = prefs
        owner = ""
        reload()
    }

    /**
     * [person] is using the app now: their searches, and nobody else's. Null when nobody is
     * signed in. [standIn] is what they went by before YouTube said who they are.
     */
    @Synchronized
    fun follow(person: String?, standIn: String? = null) {
        val next = person?.let(::suffix).orEmpty()
        if (next.isNotEmpty() && standIn != null && standIn != person) adopt(suffix(standIn), next)
        if (next == owner) return
        owner = next
        reload()
    }

    /** Hashed: this file goes into backups, and the ids are Google's. */
    private fun suffix(person: String): String = ":" + java.security.MessageDigest.getInstance("SHA-256")
        .digest(person.toByteArray()).take(8).joinToString("") { "%02x".format(it) }

    /** Gives the lists kept under [from] to [to], unless they have their own already. */
    private fun adopt(from: String, to: String) {
        for (key in listOf(KEY_HISTORY, KEY_ADDON_HISTORY)) {
            val kept = prefs.getString(key + from, null) ?: continue
            if (prefs.contains(key + to)) continue
            prefs.edit().putString(key + to, kept).remove(key + from).apply()
        }
    }

    /**
     * Re-reads the list off disk.
     *
     * This shares its preference file with [AppSettings], so an import replaces
     * what is stored here without ever calling [record] — and the flow above
     * would otherwise go on serving the list the old device had.
     */
    fun reload() {
        if (!this::prefs.isInitialized) return
        // From before the lists were kept apart, or searched with nobody signed in: whoever
        // is using the app takes it over.
        if (owner.isNotEmpty()) adopt("", owner)
        _recent.value = runCatching {
            json.decodeFromString(serializer, prefs.getString(KEY_HISTORY + owner, null) ?: "[]")
                .map { it.withCorrectedType() }
        }.getOrDefault(emptyList())
        _addonRecent.value = runCatching {
            json.decodeFromString(addonSerializer, prefs.getString(KEY_ADDON_HISTORY + owner, null) ?: "[]")
        }.getOrDefault(emptyList())
    }

    /**
     * Records [entity], or moves it back to the top if it's already there.
     * Matching is by id so re-tapping an existing entity updates its timestamp.
     */
    fun record(entity: SearchHistoryEntity) {
        val deduped = _recent.value.filterNot { it.id.equals(entity.id, ignoreCase = true) }
        save((listOf(entity) + deduped).take(MAX_ENTRIES))
    }

    fun remove(id: String) {
        save(_recent.value.filterNot { it.id.equals(id, ignoreCase = true) })
    }

    fun clear() = save(emptyList())

    private fun save(value: List<SearchHistoryEntity>) {
        _recent.value = value
        prefs.edit().putString(KEY_HISTORY + owner, json.encodeToString(serializer, value)).apply()
    }

    private const val KEY_HISTORY = "search_history"
    private const val KEY_ADDON_HISTORY = "addon_search_history"
}
