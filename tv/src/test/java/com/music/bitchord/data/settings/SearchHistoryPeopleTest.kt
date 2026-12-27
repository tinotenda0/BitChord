package com.music.bitchord.data.settings

import com.music.bitchord.data.model.EntityType
import com.music.bitchord.data.model.SearchHistoryEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Everybody sharing the TV sees their own searches only. */
class SearchHistoryPeopleTest {

    private val prefs = FakeSharedPreferences()

    @Before
    fun setUp() = SearchHistory.init(prefs)

    private fun search(id: String) =
        SearchHistory.record(SearchHistoryEntity(id = id, title = id, subtitle = "", artworkUrl = null, entityType = EntityType.TRACK))

    private fun shown() = SearchHistory.recent.value.map { it.id }

    @Test
    fun eachPersonHasTheirOwn() {
        SearchHistory.follow("ann")
        search("a")
        SearchHistory.recordAddonQuery("a words")
        SearchHistory.follow("ben")
        assertTrue(shown().isEmpty())
        assertTrue(SearchHistory.addonRecent.value.isEmpty())
        search("b")
        SearchHistory.follow("ann")
        assertEquals(listOf("a"), shown())
        assertEquals(listOf("a words"), SearchHistory.addonRecent.value)
    }

    @Test
    fun theOldSharedListGoesToOnePersonOnly() {
        search("old")
        SearchHistory.follow("ann")
        assertEquals(listOf("old"), shown())
        SearchHistory.follow("ben")
        assertTrue(shown().isEmpty())
        SearchHistory.init(prefs)
        assertTrue(shown().isEmpty())
        SearchHistory.follow("ann")
        assertEquals(listOf("old"), shown())
    }

    @Test
    fun searchesSurviveLearningWhoSomebodyIs() {
        SearchHistory.follow("weak:1", standIn = "weak:1")
        search("a")
        SearchHistory.follow("ann", standIn = "weak:1")
        assertEquals(listOf("a"), shown())
    }

    @Test
    fun idsAreNotWrittenDown() {
        SearchHistory.follow("ann")
        search("a")
        assertTrue(prefs.all.keys.none { "ann" in it })
    }
}
