package com.music.bitchord.gateway

import com.music.bitchord.auth.GoogleAccountSession
import com.music.bitchord.auth.YouTubeProfile
import kotlinx.serialization.Serializable

/** One marble login: a typed password, or the key marble gave this device for a Google account. */
@Serializable
internal data class GatewayLogin(
    val user: String,
    val secret: String,
    /** [secret] is a device key, had by proving a Google account. */
    val google: Boolean = false,
    /**
     * Whose it is can't be said: typed before this device knew people apart and found with
     * several signed in, or typed by somebody who has since signed out of Google. So it never links a Google account without being asked to.
     */
    val unsure: Boolean = false,
)

/** Who YouTube Music is being used as on this device, as far as marble's logins go. */
internal data class GatewayPerson(val id: String, val accountId: String, val name: String)

/**
 * The marble logins on this device, one per person, and whose turn it is. Switching person in the
 * profile picker switches marble with it. [NOBODY] holds a login typed with nobody signed in to
 * Google; the first person to sign in takes it over.
 *
 * Plain data, so every rule here can be tested without a device.
 */
@Serializable
internal data class GatewayLogins(
    val person: String = NOBODY,
    val logins: Map<String, GatewayLogin> = emptyMap(),
    /** People who signed out of marble by hand: not signed back in until they ask. */
    val off: Set<String> = emptySet(),
) {
    val current: GatewayLogin? get() = logins[person]

    /** [next] is using the app now; [present] is everybody signed in to Google here. */
    fun follow(next: GatewayPerson?, present: List<GatewayPerson>): GatewayLogins {
        val id = next?.id ?: NOBODY
        val moved = logins.toMutableMap()
        val stillOff = off.toMutableSet()
        // YouTube often tells who somebody is only after they have signed in; what was kept
        // under the stand-in is theirs.
        (listOfNotNull(next) + present).filterNot { it.id.startsWith(WEAK) }.forEach { known ->
            val standIn = WEAK + known.accountId
            if (present.none { it.id == standIn }) {
                moved.remove(standIn)?.let { if (known.id !in moved) moved[known.id] = it }
                if (stillOff.remove(standIn)) stillOff += known.id
            }
        }
        if (next == null) {
            // Signed out of Google: a typed login was never Google's, so it stays. The next to sign
            // in to Google may be somebody else, though.
            moved[person]?.takeIf { !it.google }?.let { moved[NOBODY] = it.copy(unsure = person != NOBODY || it.unsure) }
        } else {
            moved.remove(NOBODY)?.let { typed ->
                if (id !in moved) moved[id] = typed.copy(unsure = typed.unsure || present.map { it.accountId }.distinct().size > 1)
            }
        }
        val here = present.mapTo(mutableSetOf(NOBODY)) { it.id }
        return copy(person = id, logins = moved.filterKeys { it in here }, off = stillOff.filterTo(mutableSetOf()) { it in here })
    }

    fun signedIn(login: GatewayLogin, by: String = person): GatewayLogins =
        copy(logins = logins + (by to login), off = off - by)

    fun signedOut(): GatewayLogins = copy(logins = logins - person, off = off + person)

    /** Marble turned [login] down: it's no use any more. */
    fun refused(login: GatewayLogin): GatewayLogins = copy(logins = logins.filterValues { it != login })

    companion object {
        const val NOBODY = ""
        private const val WEAK = "weak:"

        /** What somebody on [account] goes by until YouTube says who they are. */
        fun standInOf(account: GoogleAccountSession): String = WEAK + account.accountId

        /** By an id only YouTube hands out; a stand-in for the account until it is known. */
        fun personOf(account: GoogleAccountSession, profile: YouTubeProfile): GatewayPerson = GatewayPerson(
            id = profile.pageId ?: profile.dataSyncId ?: standInOf(account),
            accountId = account.accountId,
            name = profile.name.ifBlank { account.name },
        )
    }
}
