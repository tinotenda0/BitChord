package com.music.bitchord.gateway

import android.content.Context
import android.util.Log
import android.widget.Toast
import com.music.bitchord.R
import com.music.bitchord.auth.GoogleAccountSession
import com.music.bitchord.auth.YouTubeProfile
import com.music.bitchord.data.Http
import com.music.bitchord.data.innertube.Innertube
import com.music.bitchord.data.listentogether.DeviceIdentity
import com.music.bitchord.data.model.PlaylistPrivacy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.MessageDigest

/**
 * Fork: one sign-in. Marble follows whoever YouTube Music is being used as.
 *
 * To show marble which Google account that is, without handing it a cookie or a password, this
 * makes an empty unlisted playlist titled with a one-time code from marble. Marble reads who owns
 * it and answers with a key for this person on this device; the playlist is deleted straight
 * after. An account nobody has linked is linked by a device where the marble password was typed.
 * The web player does the same (web/app/src/marble/googleLink.ts).
 */
object GoogleLink {

    /** What stands in the way of signing in with Google, for Settings. */
    enum class Problem(internal val code: String) {
        NOT_LINKED("not_linked"),
        CONFIRM("confirm_link"),
        ELSEWHERE("linked_elsewhere"),
        REMOVED("device_removed"),
        FAILED("failed"),
    }

    data class State(val busy: Boolean = false, val problem: Problem? = null)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private lateinit var appContext: Context

    @Volatile
    private var person: GatewayPerson? = null

    /**
     * What [Innertube.identity] reads while YouTube is asked as [person]. The app acts as a new
     * account for a moment before it is taken on, and a playlist made then would be theirs.
     */
    @Volatile
    private var actingAs: Set<String> = emptySet()

    private fun isActing(who: GatewayPerson) = person?.id == who.id && Innertube.identity in actingAs

    @Serializable
    private data class Tried(val at: Long, val with: String, val problem: Problem?)

    /** A sign-in playlist still to be deleted, by the person it was made for. */
    @Serializable
    private data class Leftover(val id: String, val by: String, val tries: Int = 0)

    private class Refused(val problem: Problem) : Exception(problem.code)

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    /** Brings marble in line with who the app is being used as. Cheap when it already is. */
    fun follow(accounts: List<GoogleAccountSession>, accountId: String?, profileId: String?) {
        val account = accounts.firstOrNull { it.accountId == accountId }
        val profile = account?.profiles?.let { all ->
            // A stand-in profile is replaced in the account before it is in [profileId].
            all.firstOrNull { it.profileId == profileId } ?: all.firstOrNull { it.profileId == account.activeProfileId }
        }
        // Mid-switch, or a profile not known yet: nothing to go by.
        if (accounts.isNotEmpty() && (account == null || profile == null)) return
        val next = if (account != null && profile != null) GatewayLogins.personOf(account, profile) else null
        val present = accounts.flatMap { a -> a.profiles.map { GatewayLogins.personOf(a, it) } }
        if (next?.id != person?.id) _state.value = State()
        person = next
        actingAs = if (account == null || profile == null) emptySet() else identitiesOf(account, profile)
        Gateway.follow(next, present)
        if (next != null) scope.launch { signIn(next, asked = false, confirmed = false) }
    }

    /** Settings' own button: tries now, whatever happened before. [confirmed] links another Google account too. */
    fun signInNow(confirmed: Boolean = false) {
        val who = person ?: return
        Gateway.allowGoogle()
        scope.launch { signIn(who, asked = true, confirmed = confirmed) }
    }

    /** A login was typed, or a key refused: worth another look. */
    internal fun again() {
        val who = person ?: return
        scope.launch { signIn(who, asked = false, confirmed = false) }
    }

    internal fun identitiesOf(account: GoogleAccountSession, profile: YouTubeProfile): Set<String> = buildSet {
        val known = profile.pageId != null || profile.dataSyncId != null
        if (known) add("${account.cookie}|${profile.pageId}|${profile.dataSyncId}")
        // No channel chosen is the account's own, which is only this one when there is no other.
        if (!known || account.profiles.size == 1) add(account.cookie)
    }

    private suspend fun signIn(who: GatewayPerson, asked: Boolean, confirmed: Boolean) = lock.withLock {
        // Not settled yet; the next look will do.
        if (!isActing(who)) return@withLock
        clearLeftovers(who)
        val held = Gateway.login()
        if (held?.google == true || Gateway.googleOff) return@withLock
        val with = held?.user?.lowercase().orEmpty()
        if (!asked && !mayTry(tried()[who.id]?.let { Triple(it.at, it.with, it.problem) }, with, System.currentTimeMillis())) {
            _state.value = State(problem = tried()[who.id]?.problem)
            return@withLock
        }
        _state.value = State(busy = true)
        val outcome = try {
            val key = prove(who, held, confirmed)
            // Null: somebody else is using the app now, so this was nobody's failure.
            if (key != null && Gateway.adopt(who.id, held, key)) {
                note(who, with, null)
                if (held != null) announce(who.name, key.user)
            }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "google sign-in to marble: ${(e as? Refused)?.problem ?: e.javaClass.simpleName}")
            ((e as? Refused)?.problem ?: Problem.FAILED).also { note(who, with, it) }
        }
        if (person?.id == who.id) _state.value = State(problem = outcome)
    }

    private suspend fun prove(who: GatewayPerson, held: GatewayLogin?, confirmed: Boolean): GatewayLogin? {
        // Whose this login is isn't known, so it may only be used to link when asked.
        val sending = held?.takeIf { confirmed || !it.unsure }
        val code = post("google-link/code") {}.text("code") ?: throw Refused(Problem.FAILED)
        if (!isActing(who)) return null
        // Once asked for, the playlist has to be written down even if this is cancelled.
        return withContext(NonCancellable) {
            val playlist = Innertube.createPlaylist(code, PlaylistPrivacy.UNLISTED, "Made by BitChord to sign in. Safe to delete.")
            val same = isActing(who)
            saveLeftovers(leftovers() + Leftover(playlist, who.id))
            if (!same) return@withContext null
            try {
                val answer = post("google-link") {
                    put("code", code)
                    put("playlistId", playlist)
                    put("deviceId", deviceId(who.id))
                    put("deviceName", DeviceIdentity.name(appContext))
                    put("channelName", who.name)
                    put("confirmed", confirmed)
                    if (sending != null) putJsonObject("login") {
                        val (user, token, salt) = Gateway.tokenLogin(sending)
                        put("user", user)
                        put("token", token)
                        put("salt", salt)
                    }
                }
                GatewayLogin(
                    user = answer.text("username") ?: throw Refused(Problem.FAILED),
                    secret = answer.text("password") ?: throw Refused(Problem.FAILED),
                    google = true,
                )
            } catch (e: Refused) {
                throw if (e.problem == Problem.NOT_LINKED && held != null) Refused(Problem.CONFIRM) else e
            } finally {
                clearLeftovers(who)
            }
        }
    }

    /**
     * Its own id for each person and each build of the app: marble keeps one key per device and
     * account, and a second would put the first out of use.
     */
    private fun deviceId(personId: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest("${DeviceIdentity.key(appContext)}:${DeviceIdentity.app}:$personId".toByteArray())
            .joinToString("") { "%02x".format(it) }.take(32)

    private suspend fun clearLeftovers(who: GatewayPerson) {
        for (left in leftovers().filter { it.by == who.id }) {
            if (!isActing(who)) return
            val gone = runCatching { Innertube.deletePlaylist(left.id) }.isSuccess
            saveLeftovers(leftovers().mapNotNull {
                if (it.id != left.id) it else it.copy(tries = it.tries + 1).takeIf { next -> !gone && next.tries < MAX_DELETES }
            })
        }
    }

    private suspend fun post(path: String, body: JsonObjectBuilder.() -> Unit): JsonObject = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("${Gateway.BASE_URL}/api/v1/music/$path")
            .post(buildJsonObject(body).toString().toRequestBody("application/json".toMediaType()))
            .build()
        Http.client.newCall(request).execute().use { response ->
            val answer = runCatching { Gateway.json.parseToJsonElement(response.body.string()).jsonObject }.getOrNull()
            if (response.isSuccessful && answer != null) return@withContext answer
            throw Refused(Problem.entries.firstOrNull { it.code == answer?.text("error") } ?: Problem.FAILED)
        }
    }

    private fun JsonObject.text(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }

    private suspend fun announce(name: String, user: String) = withContext(Dispatchers.Main) {
        Toast.makeText(appContext, appContext.getString(R.string.gateway_google_linked, name.ifBlank { "Google" }, user), Toast.LENGTH_LONG).show()
    }

    /**
     * Whether to try without being asked: each try makes a playlist on somebody's account. A
     * different marble login is a different question, so it is asked again.
     */
    internal fun mayTry(last: Triple<Long, String, Problem?>?, with: String, now: Long): Boolean {
        val (at, lastWith, problem) = last ?: return true
        if (lastWith != with) return true
        val wait = when (problem) {
            null, Problem.FAILED -> 10 * 60_000L
            Problem.NOT_LINKED -> 60 * 60_000L
            // Only the person can settle these.
            Problem.CONFIRM, Problem.ELSEWHERE, Problem.REMOVED -> return false
        }
        return now - at !in 0 until wait
    }

    private fun tried(): Map<String, Tried> = Gateway.read<Map<String, Tried>>(KEY_TRIED).orEmpty()

    private fun note(who: GatewayPerson, with: String, problem: Problem?) =
        Gateway.write(KEY_TRIED, tried() + (who.id to Tried(System.currentTimeMillis(), with, problem)))

    private fun leftovers(): List<Leftover> = Gateway.read<List<Leftover>>(KEY_LEFTOVERS).orEmpty()

    private fun saveLeftovers(all: List<Leftover>) = Gateway.write(KEY_LEFTOVERS, all)

    private const val TAG = "GoogleLink"
    private const val KEY_TRIED = "google_tried"
    private const val KEY_LEFTOVERS = "google_playlists"

    /** Past this it is gone already, or never will be. */
    private const val MAX_DELETES = 5
}
