package com.music.bitchord.launcher

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/*
 * BBC iPlayer's "Most Popular Today", for the hero on a TV without Plex. It's
 * the public catalogue feed iPlayer's own website reads (ibl), so it needs no
 * account. The iPlayer TV apps take no link to a single programme, so a hero
 * pick opens iPlayer itself.
 */

class IPlayerItem(
    val id: String,
    val title: String,
    /** "Drama · 19/11/2026". */
    val subtitle: String,
    val summary: String,
    /** A 16:9 picture, already sized for the hero. */
    val image: String,
)

/** iPlayer's package on Google TV, and on Fire TV. */
val IPLAYER_PACKAGES = listOf("bbc.iplayer.android", "uk.co.bbc.iplayer")

object IPlayer {
    private const val POPULAR =
        "https://ibl.api.bbc.co.uk/ibl/v1/groups/popular/episodes?rights=web&availability=available&lang=en&per_page=40"

    /**
     * One episode per programme, each with a picture — and nothing the BBC
     * marks with guidance (strong language, violence and the like), the
     * hero's equivalent of leaving out R-rated films.
     */
    suspend fun popular(): List<IPlayerItem> = withContext(Dispatchers.IO) {
        val connection = URL(POPULAR).openConnection() as HttpURLConnection
        val body = try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.setRequestProperty("Accept", "application/json")
            if (connection.responseCode !in 200..299) error("iPlayer answered ${connection.responseCode}")
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
        val elements = JSONObject(body).getJSONObject("group_episodes").optJSONArray("elements")
            ?: return@withContext emptyList()
        (0 until elements.length()).map { elements.getJSONObject(it) }
            .filter { it.optString("type") == "episode" && !it.optBoolean("guidance") && !it.optBoolean("live") }
            .distinctBy { it.optString("tleo_id").ifBlank { it.optString("id") } }
            .mapNotNull { episode ->
                val image = episode.optJSONObject("images")?.let { images ->
                    images.optString("promotional").ifBlank { images.optString("standard") }
                }?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val synopses = episode.optJSONObject("synopses")
                IPlayerItem(
                    id = episode.getString("id"),
                    title = episode.optString("title"),
                    subtitle = listOf(
                        episode.optJSONObject("labels")?.optString("category").orEmpty(),
                        episode.optString("subtitle"),
                    ).filter { it.isNotBlank() }.joinToString(" · "),
                    summary = synopses?.optString("medium")?.ifBlank { null } ?: synopses?.optString("small").orEmpty(),
                    image = image.replace("{recipe}", "1280x720"),
                )
            }
            .take(8)
    }
}
