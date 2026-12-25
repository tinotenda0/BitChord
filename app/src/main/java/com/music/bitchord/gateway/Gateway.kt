package com.music.bitchord.gateway

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.auth.EncryptedPrefs
import com.music.bitchord.data.Http
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.RequestBody
import java.security.MessageDigest
import java.util.UUID

/**
 * The family gateway (api.tinotenda.co): the server PixelPlayer was a client of.
 *
 * BitChord does its own YouTube Music work on the device, so the gateway is only
 * asked for what lives there and nowhere else — listening history, Surprise Me,
 * and the PixelPlayer-era playlists. Everything here speaks its Subsonic-shaped
 * API: `/rest/<endpoint>.view` with token auth (`t = md5(password + salt)`), the
 * same scheme PixelPlayer used, so the same account works unchanged.
 *
 * The password itself has to be kept, not a session: Subsonic token auth is
 * re-derived per request from a fresh salt. It lives in its own encrypted store
 * rather than in [com.music.bitchord.auth.AuthStore], so this fork's additions
 * stay out of upstream's files.
 */
object Gateway {

    const val BASE_URL = "https://api.tinotenda.co"

    private const val API_VERSION = "1.16.1"
    private const val CLIENT_ID = "BitChord"

    @PublishedApi internal lateinit var prefs: SharedPreferences

    private val _username = MutableStateFlow("")

    /** The gateway user signed in on this device, or empty when nobody is. */
    val username: StateFlow<String> = _username.asStateFlow()

    /** Fork: everybody's logins on this device; see [GatewayLogins]. */
    @Volatile
    private var logins = GatewayLogins()

    val signedIn: Boolean get() = logins.current != null

    private val _byGoogle = MutableStateFlow(false)

    /** Whether the login in use came from the Google account rather than a typed password. */
    val byGoogle: StateFlow<Boolean> = _byGoogle.asStateFlow()

    internal val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /**
     * Opened on the main thread during startup, after [com.music.bitchord.auth.AuthStore]:
     * every encrypted store shares one keystore master key, and a first launch
     * must not have two threads racing to create it.
     */
    fun init(context: Context) {
        prefs = EncryptedPrefs.open(context, "bitchord_gateway", "bitchord_gateway_plain")
        val saved = read<GatewayLogins>(KEY_LOGINS)
        val user = prefs.getString(KEY_USERNAME, null)
        val password = prefs.getString(KEY_PASSWORD, null)
        // From before there was a login per person: whoever is using the app takes it over.
        val before = if (!user.isNullOrEmpty() && password != null) GatewayLogin(user, password) else null
        update { saved ?: before?.let(GatewayLogins()::signedIn) ?: this }
        if (before != null) prefs.edit().remove(KEY_USERNAME).remove(KEY_PASSWORD).apply()
    }

    internal inline fun <reified T> read(key: String): T? =
        prefs.getString(key, null)?.let { runCatching { json.decodeFromString<T>(it) }.getOrNull() }

    internal inline fun <reified T> write(key: String, value: T) =
        prefs.edit().putString(key, json.encodeToString(value)).apply()

    @Synchronized
    private fun update(change: GatewayLogins.() -> GatewayLogins) {
        val next = logins.change()
        if (next != logins) {
            logins = next
            write(KEY_LOGINS, next)
        }
        _byGoogle.value = next.current?.google == true
        _username.value = next.current?.user.orEmpty()
    }

    internal fun login(): GatewayLogin? = logins.current

    /** Signed out of marble by hand, so not to be signed back in unasked. */
    internal val googleOff: Boolean get() = logins.run { person in off }

    internal fun allowGoogle() = update { copy(off = off - person) }

    /** Somebody else is using the app: marble switches with them, and the keys of people gone from it go too. */
    internal fun follow(next: GatewayPerson?, present: List<GatewayPerson>) {
        val before = logins
        update { follow(next, present) }
        val kept = logins.logins.values.toSet()
        before.logins.values.filter { it.google && it !in kept }.forEach(::giveBack)
    }

    /** Takes up [key] for [person], unless they signed in or out some other way while it was being had. */
    internal fun adopt(person: String, held: GatewayLogin?, key: GatewayLogin): Boolean {
        var taken = false
        update {
            taken = logins[person] == held && person !in off && (person == this.person || person in logins)
            if (taken) signedIn(key, person) else this
        }
        if (!taken) giveBack(key)
        return taken
    }

    /** Tells marble a key is finished with, so the device leaves the account's list. Best effort. */
    private fun giveBack(login: GatewayLogin) {
        scope.launch { call("removeDeviceKey", listOf("self" to "true"), credentials = login.user to login.secret) }
    }

    /**
     * Checks the credentials against the gateway and keeps them only if it
     * accepts them, so a typo never leaves the app half signed in.
     */
    suspend fun signIn(username: String, password: String): Result<Unit> {
        val user = username.trim()
        val by = logins.person
        return call("ping", credentials = user to password).map {
            update {
                // Google may have finished signing in while this was being checked.
                signedIn(GatewayLogin(user, password), if (by == GatewayLogins.NOBODY) person else by)
            }
            GoogleLink.again()
        }
    }

    fun signOut() {
        val leaving = logins.current
        update { signedOut() }
        if (leaving?.google == true) giveBack(leaving)
    }

    /** Asks marble whether the login still works; a key that doesn't is dropped by [call]. */
    fun recheck() {
        if (signedIn) scope.launch { call("ping") }
    }

    /**
     * One gateway call. Succeeds with the `subsonic-response` object when the
     * gateway says `ok`, and fails with its own error message otherwise.
     *
     * [params] is a list rather than a map because Subsonic repeats keys
     * (`songId=…&songId=…`). [body], when given, is POSTed; auth always stays in
     * the query string, which is where the gateway reads it.
     */
    internal suspend fun call(
        endpoint: String,
        params: List<Pair<String, String>> = emptyList(),
        body: RequestBody? = null,
        credentials: Pair<String, String>? = null,
        /** Fork: whose login to use, for work that must stay one person's if they switch meanwhile. */
        login: GatewayLogin? = null,
    ): Result<JsonObject> = withContext(Dispatchers.IO) {
        runCatching {
            val using = if (credentials == null) login ?: logins.current ?: error("Not signed in to the gateway") else null
            val (user, pass) = credentials ?: (using!!.user to using.secret)
            val request = Request.Builder()
                .url(url(endpoint, user, pass, params))
                .header("Accept", "application/json")
                .apply { if (body != null) post(body) }
                .build()
            Http.client.newCall(request).execute().use { response ->
                val text = response.body.string()
                if (!response.isSuccessful) error("Gateway answered HTTP ${response.code}")
                val root = json.parseToJsonElement(text).jsonObject["subsonic-response"]?.jsonObject
                    ?: error("Unexpected gateway response")
                if (root["status"]?.jsonPrimitive?.content != "ok") {
                    val failure = root["error"]?.jsonObject
                    if (using?.google == true && failure?.get("code")?.jsonPrimitive?.intOrNull == WRONG_LOGIN) {
                        // The device was removed, or the account unlinked, from somewhere else.
                        update { refused(using) }
                        GoogleLink.again()
                    }
                    val message = failure?.get("message")?.jsonPrimitive?.content
                    error(message ?: "Gateway request failed")
                }
                root
            }
        }
    }

    private fun url(
        endpoint: String,
        user: String,
        pass: String,
        params: List<Pair<String, String>>,
    ): HttpUrl {
        val salt = UUID.randomUUID().toString().take(6)
        return "$BASE_URL/rest/$endpoint.view".toHttpUrl().newBuilder()
            .addQueryParameter("u", user)
            .addQueryParameter("t", md5(pass + salt))
            .addQueryParameter("s", salt)
            .addQueryParameter("v", API_VERSION)
            .addQueryParameter("c", CLIENT_ID)
            .addQueryParameter("f", "json")
            .apply { params.forEach { (key, value) -> addQueryParameter(key, value) } }
            .build()
    }

    /**
     * A one-off Subsonic token login: the user, `md5(password + salt)` and the
     * salt. Lets another service ask the gateway whether this is really the
     * signed-in user without the password itself ever leaving the phone. Null
     * when nobody is signed in.
     */
    fun tokenLogin(): Triple<String, String, String>? = logins.current?.let(::tokenLogin)

    internal fun tokenLogin(login: GatewayLogin): Triple<String, String, String> {
        val salt = UUID.randomUUID().toString().replace("-", "").take(12)
        return Triple(login.user, md5(login.secret + salt), salt)
    }

    private fun md5(input: String): String =
        MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /**
     * When the signed-in gateway account was made (epoch ms), for "member since". Asked
     * once per account and kept, since it never changes; null when the gateway has no
     * date for it, or is too old to say.
     */
    suspend fun memberSince(): Long? {
        val login = login() ?: return null
        val user = login.user
        val key = KEY_MEMBER_SINCE + user.lowercase()
        prefs.getLong(key, 0L).takeIf { it > 0 }?.let { return it }
        val since = call("getAccount", login = login).getOrNull()
            ?.get("account")?.jsonObject?.get("memberSince")?.jsonPrimitive?.longOrNull
            ?.takeIf { it > 0 } ?: return null
        prefs.edit().putLong(key, since).apply()
        return since
    }

    /** Gateway song ids are `yt-<videoId>`; BitChord's are the bare video id. */
    const val SONG_PREFIX = "yt-"

    fun songId(videoId: String): String = SONG_PREFIX + videoId

    /**
     * The video id behind a gateway song id, or null for anything else — artist
     * and album ids share the `yt-` prefix (`yt-artist-…`), so the remainder has
     * to be a real 11-character video id, the same test the gateway applies.
     */
    fun videoId(songId: String): String? =
        songId.takeIf { it.startsWith(SONG_PREFIX) }?.removePrefix(SONG_PREFIX)?.takeIf { VIDEO_ID.matches(it) }

    private val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Subsonic's "wrong username or password". */
    private const val WRONG_LOGIN = 40

    private const val KEY_LOGINS = "logins"

    /** The one login there was before [KEY_LOGINS]. */
    private const val KEY_USERNAME = "username"
    private const val KEY_PASSWORD = "password"
    private const val KEY_MEMBER_SINCE = "member_since:"
}
