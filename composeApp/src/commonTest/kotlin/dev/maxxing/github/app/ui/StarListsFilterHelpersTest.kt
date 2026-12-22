package dev.maxxing.github.app.ui

import dev.maxxing.github.model.ProviderType
import dev.maxxing.github.model.StarListSummary
import dev.maxxing.github.ui.i18n.EnglishStrings
import dev.maxxing.github.ui.i18n.JapaneseStrings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StarListsFilterHelpersTest {

    private val lists = listOf(
        StarListSummary(
            id = "UL_1",
            name = "📱 Mobile",
            slug = "mobile",
            description = "Mobile apps and libraries",
            isPrivate = false,
            itemCount = 17
        ),
        StarListSummary(
            id = "UL_2",
            name = "Private list",
            slug = "private-list",
            description = "   ",
            isPrivate = true,
            itemCount = 0
        )
    )

    @Test
    fun chipLabelIncludesListNameAndItemCount() {
        assertEquals("📱 Mobile (17)", starListChipLabel(lists[0]))
        assertEquals("Private list (0)", starListChipLabel(lists[1]))
    }

    @Test
    fun starListFiltersAreShownOnlyForGitHubWithLists() {
        assertTrue(shouldShowStarListFilters(ProviderType.GITHUB, lists))
        assertFalse(shouldShowStarListFilters(ProviderType.GITHUB, emptyList()))
        assertFalse(shouldShowStarListFilters(ProviderType.FORGEJO_GITEA, lists))
        assertFalse(shouldShowStarListFilters(ProviderType.LOCAL, lists))
    }

    @Test
    fun selectedStarListResolvesByIdAndFallsBackToAll() {
        assertEquals("UL_1", selectedStarList(lists, "UL_1")?.id)
        assertEquals("UL_2", selectedStarList(lists, "UL_2")?.id)
        assertNull(selectedStarList(lists, null))
        assertNull(selectedStarList(lists, "missing"))
    }

    @Test
    fun descriptionIsOnlyShownWhenNonBlank() {
        assertEquals("Mobile apps and libraries", starListDescription(lists[0]))
        assertNull(starListDescription(lists[1]))
        assertNull(starListDescription(null))
    }

    @Test
    fun emptyMessageDependsOnSelectedListAndLocale() {
        assertEquals(EnglishStrings.emptyStarList, starredEmptyMessage("UL_1", EnglishStrings))
        assertEquals(EnglishStrings.noStarredRepos, starredEmptyMessage(null, EnglishStrings))
        assertEquals(JapaneseStrings.emptyStarList, starredEmptyMessage("UL_1", JapaneseStrings))
        assertEquals(JapaneseStrings.noStarredRepos, starredEmptyMessage(null, JapaneseStrings))
    }
}
