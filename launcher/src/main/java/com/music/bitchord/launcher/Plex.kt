package com.music.bitchord.launcher

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

/*
 * Plex, for the "Up next" and "Recently added" shelves. Google TV keeps what
 * people are watching to its own launcher — the system's Watch Next table is
 * empty on these devices — so the household's server is asked directly.
 *
 * Signing in is Plex's own device link: the TV shows a four-letter code, the
 * user enters it at plex.tv/link, and the token comes back to the TV alone. It
 * is kept in this app's private preferences and nowhere else.
 */

/** Something on the server, as the shelves and the hero draw it. */
class PlexItem(
    val ratingKey: String,
    /** The show for an episode or season, the film otherwise. */
    val title: String,
    /** "S2 E7 · Chikhai Bardo", "Season 2", or a film's year. */
    val subtitle: String,
    /** A 16:9 picture: an episode's still, or the show's or film's backdrop. */
    val still: String?,
    /** The full-screen backdrop behind the hero. */
    val backdrop: String?,
    /** The 2:3 poster. */
    val poster: String?,
    /** How far through, 0..1, when it has been started. */
    val progress: Float?,
    val minutesLeft: Int?,
    val summary: String = "",
    /** As the server has it: "PG-13", "TV-MA", "gb/15"… */
    val contentRating: String = "",
) {
    /** R or stronger, in the US and UK systems Plex fills in; kept out of the hero. */
    val isAdult: Boolean
        get() = contentRating.substringAfterLast('/').uppercase() in ADULT_RATINGS
}

private val ADULT_RATINGS = setOf("R", "NC-17", "X", "TV-MA", "18", "R18", "18+")

class PlexServer(val uri: String, val token: String, val machineId: String, val name: String) {
    /** A server image resized by the server itself, so the TV never decodes a 4K poster for a 200dp card. */
    fun image(path: String?, width: Int, height: Int): String? = path?.let {
        "$uri/photo/:/transcode?width=$width&height=$height&minSize=1&upscale=1" +
            "&url=${enc(it)}&X-Plex-Token=${enc(token)}"
    }

    /** Opens the item's page in the Plex app, where Play resumes from where it was left. */
    fun open(item: PlexItem): Intent =
        Intent(
            Intent.ACTION_VIEW,
            Uri.parse("plex://server://$machineId/com.plexapp.plugins.library/library/metadata/${item.ratingKey}"),
        ).setPackage(PLEX_PACKAGE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

const val PLEX_PACKAGE = "com.plexapp.android"

class PlexPin(val id: Long, val code: String)

/** The signed-in server, remembered between launches. */
class PlexAccount(context: Context) {
    private val prefs = context.getSharedPreferences("plex", Context.MODE_PRIVATE)

    /** Plex identifies each device by a stable id it chooses; this one is ours. */
    val clientId: String = prefs.getString("clientId", null)
        ?: UUID.randomUUID().toString().also { id -> prefs.edit { putString("clientId", id) } }

    fun server(): PlexServer? {
        val uri = prefs.getString("uri", null) ?: return null
        val token = prefs.getString("token", null) ?: return null
        return PlexServer(uri, token, prefs.getString("machineId", "").orEmpty(), prefs.getString("name", "").orEmpty())
    }

    fun save(server: PlexServer) = prefs.edit {
        putString("uri", server.uri)
        putString("token", server.token)
        putString("machineId", server.machineId)
        putString("name", server.name)
    }

    fun forget() = prefs.edit {
        remove("uri"); remove("token"); remove("machineId"); remove("name")
    }
}

class PlexApi(private val clientId: String) {

    suspend fun requestPin(): PlexPin {
        val json = JSONObject(http("https://plex.tv/api/v2/pins?strong=false", method = "POST"))
        return PlexPin(json.getLong("id"), json.getString("code"))
    }

    /** The account token once the code has been entered at plex.tv/link; null until then. */
    suspend fun checkPin(pin: PlexPin): String? {
        val json = JSONObject(http("https://plex.tv/api/v2/pins/${pin.id}"))
        return json.optString("authToken").takeIf { it.isNotBlank() && it != "null" }
    }

    /**
     * The account's own media server, reached the quickest way that answers:
     * its LAN address first, the internet one after. Relays are left out —
     * they are bandwidth-capped and a TV in the same house never needs one.
     */
    suspend fun findServer(accountToken: String): PlexServer? =
        fromAccount(accountToken) ?: onThisNetwork(accountToken)

    /**
     * Why the last [findServer] came back empty, in words for the link dialog:
     * whether a server was seen on the network at all, and if so whether this
     * account was let in.
     */
    var lastFailure: String? = null
        private set

    /** The servers Plex lists for the account, reached the quickest way that answers. */
    private suspend fun fromAccount(accountToken: String): PlexServer? {
        // clients.plex.tv is where Plex's own apps read the device list now.
        val resources = RESOURCE_HOSTS.firstNotNullOfOrNull { host ->
            runCatching { JSONArray(http("$host/api/v2/resources?includeHttps=1&includeRelay=0", token = accountToken)) }
                .onFailure { Log.w(TAG, "Plex devices from $host failed: $it") }
                .getOrNull()
                ?.also { Log.i(TAG, "Plex devices from $host: ${it.length()}") }
                ?.takeIf { it.length() > 0 }
        } ?: return null
        val servers = (0 until resources.length()).map { resources.getJSONObject(it) }
            .filter { it.optString("provides").contains("server") }
            .sortedByDescending { it.optBoolean("owned") }
        Log.i(TAG, "Plex account has ${servers.size} server(s) of ${resources.length()} device(s)")
        for (server in servers) {
            val token = server.optString("accessToken").ifBlank { accountToken }
            val connections = server.optJSONArray("connections") ?: continue
            val uris = (0 until connections.length()).map { connections.getJSONObject(it) }
                .filterNot { it.optBoolean("relay") }
                // Home-network addresses first: a server in Docker also lists its
                // bridge addresses (172.17…), which the TV can't reach and which
                // each cost a timeout to rule out.
                .sortedWith(
                    compareByDescending<JSONObject> { it.optBoolean("local") }
                        .thenByDescending { it.optString("address").let { a -> a.startsWith("192.168.") || a.startsWith("10.") } },
                )
                .flatMap { connection ->
                    // A LAN connection is listed as an https://….plex.direct name,
                    // which many home routers refuse to resolve (DNS-rebinding
                    // protection). Its bare address answers plain http on the same
                    // port, so that is tried straight after it.
                    val bare = "http://${connection.optString("address")}:${connection.optInt("port", 32400)}"
                    listOfNotNull(connection.getString("uri"), bare.takeIf { connection.optBoolean("local") })
                }
                .distinct()
            for (uri in uris) {
                val answer = runCatching { http("$uri/identity", token = token, timeoutMs = 3_000) }
                if (answer.isSuccess) {
                    Log.i(TAG, "Plex server ${server.optString("name")} at $uri")
                    return PlexServer(uri, token, server.optString("clientIdentifier"), server.optString("name"))
                }
                Log.w(TAG, "Plex server ${server.optString("name")} not at $uri: ${answer.exceptionOrNull()}")
            }
        }
        return null
    }

    /**
     * Plex servers answer a GDM search on the LAN (UDP 32414) with their name,
     * id and port, no account needed. Each one found is then asked for its
     * libraries with the account's token, which tells apart "no server here"
     * from "a server here that this account can't open".
     */
    private suspend fun onThisNetwork(accountToken: String): PlexServer? {
        val found = gdmSearch()
        Log.i(TAG, "GDM found ${found.size} Plex server(s) on the network")
        if (found.isEmpty()) {
            lastFailure = "No Plex server answered on this network."
            return null
        }
        for (server in found) {
            val access = runCatching { http("${server.uri}/library/sections", token = accountToken, timeoutMs = 4_000) }
            if (access.isSuccess) {
                Log.i(TAG, "Plex server ${server.name} at ${server.uri} via GDM")
                return PlexServer(server.uri, accountToken, server.machineId, server.name)
            }
            Log.w(TAG, "Plex server ${server.name} at ${server.uri} refused the account: ${access.exceptionOrNull()}")
        }
        lastFailure = "Found ${found.joinToString { it.name }} on this network, but this Plex account can't open it. " +
            "Sign in with the account that owns the server, or share it with this one."
        return null
    }

    private class Announced(val uri: String, val machineId: String, val name: String)

    private suspend fun gdmSearch(): List<Announced> = withContext(Dispatchers.IO) {
        val found = linkedMapOf<String, Announced>()
        runCatching {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                socket.soTimeout = 1_500
                val query = "M-SEARCH * HTTP/1.1\r\n\r\n".toByteArray()
                for (target in listOf("239.0.0.250", "255.255.255.255")) {
                    runCatching { socket.send(DatagramPacket(query, query.size, InetAddress.getByName(target), 32414)) }
                }
                val buffer = ByteArray(4096)
                while (true) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    try {
                        socket.receive(packet)
                    } catch (_: SocketTimeoutException) {
                        break
                    }
                    val headers = String(packet.data, 0, packet.length).lines()
                        .mapNotNull { line -> line.split(':', limit = 2).takeIf { it.size == 2 } }
                        .associate { (k, v) -> k.trim().lowercase() to v.trim() }
                    val id = headers["resource-identifier"] ?: continue
                    val port = headers["port"] ?: "32400"
                    found[id] = Announced("http://${packet.address.hostAddress}:$port", id, headers["name"] ?: "Plex")
                }
            }
        }.onFailure { Log.w(TAG, "GDM search failed: $it") }
        found.values.toList()
    }

    /** The Plex account's name, so a failed link can say which account it signed in as. */
    suspend fun accountName(accountToken: String): String? = runCatching {
        val user = JSONObject(http("https://plex.tv/api/v2/user", token = accountToken))
        user.optString("username").ifBlank { user.optString("title") }.ifBlank { null }
    }.getOrNull()

    /** What's part-watched or next in a show, most recent first. */
    suspend fun upNext(server: PlexServer): List<PlexItem> =
        items(server, "/library/onDeck")

    suspend fun recentlyAdded(server: PlexServer): List<PlexItem> =
        items(server, "/library/recentlyAdded?X-Plex-Container-Start=0&X-Plex-Container-Size=30")
            .take(20)

    /**
     * A handful of films and shows from the server's own libraries for the hero
     * to show off — picked at random by the server, each with a backdrop, and
     * nothing rated R or stronger.
     */
    suspend fun featured(server: PlexServer): List<PlexItem> {
        val sections = JSONObject(http("${server.uri}/library/sections", token = server.token))
            .getJSONObject("MediaContainer").optJSONArray("Directory") ?: return emptyList()
        val keys = (0 until sections.length()).map { sections.getJSONObject(it) }
            .filter { it.optString("type") in setOf("movie", "show") }
            .map { it.getString("key") }
        return keys.flatMap { key ->
            runCatching {
                items(server, "/library/sections/$key/all?sort=random&X-Plex-Container-Start=0&X-Plex-Container-Size=16")
            }.getOrDefault(emptyList())
        }
            .filter { it.backdrop != null && !it.isAdult }
            .shuffled()
            .take(8)
    }

    private suspend fun items(server: PlexServer, path: String): List<PlexItem> {
        val container = JSONObject(http(server.uri + path, token = server.token)).getJSONObject("MediaContainer")
        val metadata = container.optJSONArray("Metadata") ?: return emptyList()
        return (0 until metadata.length()).mapNotNull { metadata.getJSONObject(it).toItem() }
    }

    private fun JSONObject.toItem(): PlexItem? {
        val type = optString("type")
        val duration = optLong("duration")
        val offset = optLong("viewOffset")
        val progress = if (duration > 0 && offset > 0) (offset.toFloat() / duration).coerceIn(0f, 1f) else null
        val minutesLeft = if (progress != null) ((duration - offset) / 60_000).toInt().coerceAtLeast(1) else null
        val showArt = optString("grandparentArt").ifBlank { optString("art") }.ifBlank { null }
        val summary = optString("summary").ifBlank { optString("parentSummary") }
        // An episode often carries no rating of its own; its show's is the one that counts.
        val rating = optString("contentRating").ifBlank { optString("grandparentContentRating") }
        return when (type) {
            "episode" -> PlexItem(
                ratingKey = getString("ratingKey"),
                title = optString("grandparentTitle").ifBlank { optString("title") },
                subtitle = "S${optInt("parentIndex")} E${optInt("index")} · ${optString("title")}",
                still = optString("thumb").ifBlank { null } ?: showArt,
                backdrop = showArt,
                poster = optString("grandparentThumb").ifBlank { null },
                progress = progress,
                minutesLeft = minutesLeft,
                summary = summary,
                contentRating = rating,
            )
            "movie" -> PlexItem(
                ratingKey = getString("ratingKey"),
                title = optString("title"),
                subtitle = listOf(optString("year"), optString("contentRating")).filter { it.isNotBlank() && it != "0" }.joinToString(" · "),
                still = optString("art").ifBlank { null },
                backdrop = optString("art").ifBlank { null },
                poster = optString("thumb").ifBlank { null },
                progress = progress,
                minutesLeft = minutesLeft,
                summary = summary,
                contentRating = rating,
            )
            "season" -> PlexItem(
                ratingKey = getString("ratingKey"),
                title = optString("parentTitle").ifBlank { optString("title") },
                subtitle = optString("title"),
                still = optString("art").ifBlank { null },
                backdrop = optString("art").ifBlank { null },
                poster = optString("thumb").ifBlank { null } ?: optString("parentThumb").ifBlank { null },
                progress = null,
                minutesLeft = null,
                summary = summary,
                contentRating = rating,
            )
            "show" -> PlexItem(
                ratingKey = getString("ratingKey"),
                title = optString("title"),
                subtitle = optString("year").takeIf { it.isNotBlank() && it != "0" }.orEmpty(),
                still = optString("art").ifBlank { null },
                backdrop = optString("art").ifBlank { null },
                poster = optString("thumb").ifBlank { null },
                progress = null,
                minutesLeft = null,
                summary = summary,
                contentRating = rating,
            )
            // Albums, photos and the rest don't belong on a TV's watch shelves.
            else -> null
        }
    }

    private suspend fun http(
        url: String,
        method: String = "GET",
        token: String? = null,
        timeoutMs: Int = 10_000,
    ): String = withContext(Dispatchers.IO) {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("X-Plex-Client-Identifier", clientId)
            connection.setRequestProperty("X-Plex-Product", "Marble Home")
            connection.setRequestProperty("X-Plex-Version", "1.0")
            connection.setRequestProperty("X-Plex-Platform", "Android")
            connection.setRequestProperty("X-Plex-Device-Name", "Marble Home")
            if (token != null) connection.setRequestProperty("X-Plex-Token", token)
            val code = connection.responseCode
            if (code !in 200..299) error("Plex answered $code for ${url.substringBefore('?')}")
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }
}

private fun enc(value: String) = URLEncoder.encode(value, "UTF-8")

private const val TAG = "MarbleHome"
private val RESOURCE_HOSTS = listOf("https://clients.plex.tv", "https://plex.tv")
