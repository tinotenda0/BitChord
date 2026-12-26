package com.music.bitchord.playback

import com.music.bitchord.data.listentogether.KIND_CONNECT
import com.music.bitchord.data.listentogether.KIND_JAM
import com.music.bitchord.data.listentogether.ListenTogether
import com.music.bitchord.data.listentogether.PartyMember
import com.music.bitchord.data.listentogether.PartyPlayback
import com.music.bitchord.data.listentogether.PartySnapshot
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What being in Connect means on this side of the wire.
 *
 * A signed-in device sits in its account's Connect party nearly all the time,
 * so every rule written for a jam that keys off "in a party" would otherwise
 * apply to ordinary listening too. These pin down the split.
 */
class ConnectStateTest {

    private val json = Json { ignoreUnknownKeys = true }

    private val phone = PartyMember(memberId = "phone", isHost = true, connected = true, deviceKey = "k1", app = "prod")
    private val laptop = PartyMember(
        memberId = "laptop", connected = true, deviceKey = "k2", app = "prod", role = PartyMember.ROLE_REMOTE,
    )

    private fun state(you: PartyMember, kind: String = KIND_CONNECT) = ListenTogether.State(
        code = "~abc",
        kind = kind,
        you = you,
        members = listOf(phone, laptop),
        playback = PartyPlayback(clockMemberId = "phone"),
    )

    @Test
    fun `connect is not a jam`() {
        val s = state(phone)
        assertTrue(s.isConnect)
        assertFalse(s.inJam)
        assertTrue(state(phone, kind = KIND_JAM).inJam)
        assertFalse(ListenTogether.State().inJam)
    }

    @Test
    fun `the output owns its queue and a remote does not`() {
        assertTrue(state(phone).ownsQueue)
        assertFalse(state(laptop).ownsQueue)
        assertFalse(state(phone, kind = KIND_JAM).ownsQueue)
        assertTrue(ListenTogether.State().ownsQueue)
    }

    @Test
    fun `the output is the playing device`() {
        assertEquals("phone", state(laptop).output?.memberId)
        assertNull(state(phone, kind = KIND_JAM).output)
    }

    @Test
    fun `the device playing tops up the queue in connect`() {
        assertEquals("phone", autoplaySupplierId(state(laptop)))
        // With the output away the laptop is its own player, and fills its own queue:
        // waiting on a device that is not there is what left a song ending in silence.
        val gone = state(laptop).copy(members = listOf(phone.copy(connected = false), laptop))
        assertEquals("laptop", autoplaySupplierId(gone))
    }

    @Test
    fun `a jam snapshot without a kind reads as a jam`() {
        val snapshot = json.decodeFromString(PartySnapshot.serializer(), """{"code":"ABC123"}""")
        assertEquals(KIND_JAM, snapshot.kind)
    }

    @Test
    fun `connect identity fields come through`() {
        val snapshot = json.decodeFromString(
            PartySnapshot.serializer(),
            """{"code":"~abc","kind":"connect","members":[
               {"memberId":"a","deviceKey":"k1","app":"prod","deviceName":"Pixel 9"},
               {"memberId":"b","deviceKey":"k1","app":"dev","deviceName":"Pixel 9"}]}""",
        )
        assertEquals(KIND_CONNECT, snapshot.kind)
        val (prod, dev) = snapshot.members
        assertEquals(prod.deviceKey, dev.deviceKey)
        assertEquals("dev", dev.app)
    }

    @Test
    fun `a remote is only a remote while the device playing is there`() {
        assertTrue(state(laptop).isRemote)
        val away = state(laptop).copy(members = listOf(phone.copy(connected = false), laptop))
        assertFalse(away.isRemote)
        val none = state(laptop).copy(members = listOf(laptop))
        assertFalse(none.isRemote)
    }

    @Test
    fun `the output acts on another device's command once, and never on its own`() {
        val fromLaptop = state(phone).copy(playback = PartyPlayback(updatedBy = "laptop", updatedAtMs = 100))
        assertTrue(outputShouldApply(fromLaptop, seen = null))
        assertFalse(outputShouldApply(fromLaptop, seen = fromLaptop.lastControl()))
        val own = state(phone).copy(playback = PartyPlayback(updatedBy = "phone", updatedAtMs = 200))
        assertFalse(outputShouldApply(own, seen = null))
        // A later command from the laptop is new again.
        val again = fromLaptop.copy(playback = PartyPlayback(updatedBy = "laptop", updatedAtMs = 300))
        assertTrue(outputShouldApply(again, seen = fromLaptop.lastControl()))
    }

    @Test
    fun `only a device that is playing may make itself the output`() {
        val alone = state(laptop).copy(members = listOf(phone.copy(connected = false), laptop))
        assertFalse(mayPublishConnect(alone, wantsPlaying = false))
        assertTrue(mayPublishConnect(alone, wantsPlaying = true))
        // The output's own pauses always count, and a jam has no such rule.
        assertTrue(mayPublishConnect(state(phone), wantsPlaying = false))
        assertTrue(mayPublishConnect(state(laptop, kind = KIND_JAM), wantsPlaying = false))
    }

    @Test
    fun `a refused start goes back to the device that asked`() {
        val asked = state(phone).copy(playback = PartyPlayback(isPlaying = true, updatedBy = "laptop"))
        assertEquals("laptop", refusedStartGoesTo(asked))
        assertNull(refusedStartGoesTo(asked.copy(playback = PartyPlayback(isPlaying = true, updatedBy = "phone"))))
        assertNull(refusedStartGoesTo(asked.copy(playback = PartyPlayback(isPlaying = false, updatedBy = "laptop"))))
        assertNull(refusedStartGoesTo(asked.copy(members = listOf(phone, laptop.copy(connected = false)))))
        assertNull(refusedStartGoesTo(asked.copy(you = laptop)))
    }
}
