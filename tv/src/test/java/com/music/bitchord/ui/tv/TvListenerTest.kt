package com.music.bitchord.ui.tv

import com.music.bitchord.auth.GoogleAccountSession
import com.music.bitchord.auth.YouTubeProfile
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TvListenerTest {

    private val own = YouTubeProfile(profileId = "own", name = "Ann", handle = "")
    private val brand = YouTubeProfile(profileId = "brand", name = "Band", handle = "")
    private val account = GoogleAccountSession(
        accountId = "1", cookie = "", name = "Ann", email = "", profiles = listOf(own, brand), activeProfileId = "own",
    )

    @Test
    fun choosingYourselfAgainIsNotASwitch() = assertTrue(isCurrentListener(account, own, "1", "own"))

    @Test
    fun anotherProfileOrAccountIs() {
        assertFalse(isCurrentListener(account, brand, "1", "own"))
        assertFalse(isCurrentListener(account, own, "2", "own"))
    }

    @Test
    fun aReplacedStandInIsStillTheSamePerson() {
        assertTrue(isCurrentListener(account, own, "1", "profile:123"))
        assertFalse(isCurrentListener(account, brand, "1", "profile:123"))
    }
}
