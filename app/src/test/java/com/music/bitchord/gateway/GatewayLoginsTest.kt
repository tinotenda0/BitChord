package com.music.bitchord.gateway

import com.music.bitchord.auth.GoogleAccountSession
import com.music.bitchord.auth.YouTubeProfile
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayLoginsTest {
    private val ann = GatewayPerson("ann-id", "ann-account", "Ann")
    private val bob = GatewayPerson("bob-id", "bob-account", "Bob")
    private val annKey = GatewayLogin("ann", "dk_a", google = true)
    private val bobKey = GatewayLogin("bob", "dk_b", google = true)
    private val typed = GatewayLogin("ann", "typed")
    private val both = listOf(ann, bob)

    @Test fun `switching person switches login, and back again`() {
        val both = GatewayLogins().follow(ann, both).signedIn(annKey).follow(bob, both).signedIn(bobKey)
        assertEquals(bobKey, both.current)
        assertEquals(annKey, both.follow(ann, this.both).current)
    }

    @Test fun `somebody without a login doesn't get the last person's`() {
        val annIn = GatewayLogins().follow(ann, both).signedIn(typed)
        assertNull(annIn.follow(bob, both).current)
        assertEquals(typed, annIn.follow(bob, both).follow(ann, both).current)
    }

    @Test fun `the login from before belongs to who is here, and only links unasked when they're alone`() {
        val before = GatewayLogins().signedIn(typed)
        assertEquals(typed, before.follow(ann, listOf(ann)).current)
        assertEquals(typed.copy(unsure = true), before.follow(ann, both).current)
        assertNull(before.follow(ann, both).follow(bob, both).current)
    }

    @Test fun `two channels of one Google account are one person's device`() {
        val brand = GatewayPerson("ann-brand", ann.accountId, "Ann's band")
        assertFalse(GatewayLogins().signedIn(typed).follow(ann, listOf(ann, brand)).current!!.unsure)
    }

    @Test fun `taking an account off the device takes its login too`() {
        val left = GatewayLogins().follow(ann, both).signedIn(annKey).follow(bob, listOf(bob))
        assertTrue(left.logins.isEmpty())
    }

    @Test fun `signed out of Google a typed login stays and a key goes`() {
        val out = GatewayLogins().follow(ann, listOf(ann)).signedIn(typed).follow(null, emptyList())
        assertEquals(typed.copy(unsure = true), out.current)
        // It must not link whoever signs in to Google next without being asked.
        assertTrue(out.follow(bob, listOf(bob)).current!!.unsure)
        assertNull(GatewayLogins().follow(ann, listOf(ann)).signedIn(annKey).follow(null, emptyList()).current)
    }

    @Test fun `signing out by hand holds for that person until they sign in`() {
        val out = GatewayLogins().follow(ann, both).signedIn(annKey).signedOut()
        assertNull(out.current)
        assertTrue(ann.id in out.off)
        assertFalse(bob.id in out.follow(bob, both).off)
        assertTrue(ann.id in out.follow(bob, both).follow(ann, both).off)
        assertTrue(out.signedIn(typed).off.isEmpty())
    }

    @Test fun `a login survives YouTube saying who somebody is late`() {
        val early = GatewayLogins.personOf(GoogleAccountSession("acc", "c"), YouTubeProfile("profile:x", "Ann"))
        val known = GatewayLogins.personOf(GoogleAccountSession("acc", "c"), YouTubeProfile("d1", "Ann", dataSyncId = "d1"))
        assertEquals("d1", known.id)
        val held = GatewayLogins().follow(early, listOf(early)).signedIn(annKey)
        assertEquals(annKey, held.follow(known, listOf(known)).current)
        assertTrue("d1" in held.signedOut().follow(known, listOf(known)).off)
    }

    @Test fun `it only makes a playlist as the person it is for`() {
        val own = YouTubeProfile("d1", "Ann", dataSyncId = "d1")
        val brand = YouTubeProfile("p1", "Band", pageId = "p1")
        val one = GoogleAccountSession("acc", "cookie", profiles = listOf(own))
        assertEquals(setOf("cookie|null|d1", "cookie"), GoogleLink.identitiesOf(one, own))
        val two = one.copy(profiles = listOf(own, brand))
        assertEquals(setOf("cookie|null|d1"), GoogleLink.identitiesOf(two, own))
        assertEquals(setOf("cookie|p1|null"), GoogleLink.identitiesOf(two, brand))
    }

    @Test fun `a refused key goes and nothing else does`() {
        val all = GatewayLogins().follow(ann, both).signedIn(annKey).follow(bob, both).signedIn(bobKey)
        assertEquals(mapOf(ann.id to annKey), all.refused(bobKey).logins)
    }

    @Test fun `it reads back what it wrote`() {
        val all = GatewayLogins().follow(ann, both).signedIn(annKey).signedOut().signedIn(typed)
        assertEquals(all, Json.decodeFromString<GatewayLogins>(Json.encodeToString(all)))
    }

    @Test fun `it doesn't keep asking what only the person can settle`() {
        val hour = 60 * 60_000L
        fun may(problem: GoogleLink.Problem?, ago: Long, with: String = "") =
            GoogleLink.mayTry(Triple(1_000L, "", problem), with, 1_000L + ago)
        assertTrue(GoogleLink.mayTry(null, "", 0L))
        assertFalse(may(GoogleLink.Problem.FAILED, hour / 12))
        assertTrue(may(GoogleLink.Problem.FAILED, hour / 4))
        assertFalse(may(GoogleLink.Problem.NOT_LINKED, hour / 2))
        assertTrue(may(GoogleLink.Problem.NOT_LINKED, hour))
        assertFalse(may(GoogleLink.Problem.REMOVED, 1_000 * hour))
        assertTrue(may(GoogleLink.Problem.REMOVED, 0L, with = "ann"))
    }
}
