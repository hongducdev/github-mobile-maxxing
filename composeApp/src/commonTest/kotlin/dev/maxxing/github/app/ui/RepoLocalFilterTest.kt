package dev.maxxing.github.app.ui

import dev.maxxing.github.model.RepoSummary
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class RepoLocalFilterTest {

    private fun repo(
        id: String,
        name: String,
        owner: String = "owner",
        description: String? = null,
        language: String? = null
    ) = RepoSummary(
        id = id,
        name = name,
        owner = owner,
        fullName = "$owner/$name",
        description = description,
        language = language
    )

    @Test
    fun blankQueryReturnsAllReposInOriginalOrder() {
        val repos = listOf(
            repo("1", "alpha", "octo", description = "Kotlin playground", language = "Kotlin"),
            repo("2", "beta", "maxx"),
            repo("3", "gamma", "team", description = "Rust tooling", language = "Rust")
        )

        assertSame(repos, filterRepoSummaries(repos, ""))
        assertEquals(listOf("1", "2", "3"), filterRepoSummaries(repos, "   ").map { it.id })
    }

    @Test
    fun matchesFieldsCaseInsensitivelyAndTrimsQuery() {
        val repos = listOf(
            repo("1", "alpha", "octo", description = "Kotlin playground", language = "Kotlin"),
            repo("2", "beta", "maxx"),
            repo("3", "gamma", "team", description = "Rust tooling", language = "Rust")
        )

        assertEquals(listOf("1"), filterRepoSummaries(repos, "ALPHA").map { it.id })
        assertEquals(listOf("1"), filterRepoSummaries(repos, "OcTo").map { it.id })
        assertEquals(listOf("2"), filterRepoSummaries(repos, "MAXX/BETA").map { it.id })
        assertEquals(listOf("1"), filterRepoSummaries(repos, "PLAYGROUND").map { it.id })
        assertEquals(listOf("1", "2", "3"), filterRepoSummaries(repos, "  a  ").map { it.id })
        assertEquals(listOf("2"), filterRepoSummaries(repos, "  BeTa  ").map { it.id })
    }

    @Test
    fun matchesLanguageAndKeepsOriginalOrder() {
        val repos = listOf(
            repo("1", "alpha", "octo", description = "Kotlin playground", language = "TypeScript"),
            repo("2", "beta", "maxx", description = "web client", language = "TypeScript"),
            repo("3", "gamma", "team", description = "Rust tooling", language = "Rust")
        )

        assertEquals(listOf("1", "2"), filterRepoSummaries(repos, "typescript").map { it.id })
        assertEquals(listOf("3"), filterRepoSummaries(repos, "rust").map { it.id })
    }

    @Test
    fun nullDescriptionAndLanguageAreSkipped() {
        val repoWithNulls = repo("1", "alpha", "octo")
        val repos = listOf(repoWithNulls)

        assertTrue(filterRepoSummaries(repos, "kotlin").isEmpty())
        assertTrue(filterRepoSummaries(repos, "null").isEmpty())
        assertEquals(listOf("1"), filterRepoSummaries(repos, "alpha").map { it.id })
    }

    @Test
    fun localFilterVisibilityFollowsActiveStateOrNonEmptyQuery() {
        assertFalse(shouldShowLocalRepoFilter(isLocalFilterActive = false, query = ""))
        assertTrue(shouldShowLocalRepoFilter(isLocalFilterActive = true, query = ""))
        assertTrue(shouldShowLocalRepoFilter(isLocalFilterActive = false, query = "maxx"))
        assertTrue(shouldShowLocalRepoFilter(isLocalFilterActive = true, query = "maxx"))
    }

    @Test
    fun searchAffordanceOnMineAndStarredTogglesLocalFilterWithoutSwitchingToExplore() {
        for (tab in listOf(RepoListTab.MINE, RepoListTab.STARRED)) {
            val open = onRepoListSearchAffordanceClick(tab, isLocalFilterActive = false)
            assertEquals(tab, open.activeTab, "search affordance must not leave $tab for Explore")
            assertTrue(open.isLocalFilterActive)
            assertFalse(open.clearLocalFilter)
            assertTrue(open.expandHeader)

            val close = onRepoListSearchAffordanceClick(tab, isLocalFilterActive = true)
            assertEquals(tab, close.activeTab, "toggling off on $tab must stay on $tab")
            assertFalse(close.isLocalFilterActive)
            assertTrue(close.clearLocalFilter)
            assertFalse(close.expandHeader)
        }
    }

    @Test
    fun searchAffordanceOnExploreKeepsGlobalSearchBehavior() {
        val result = onRepoListSearchAffordanceClick(RepoListTab.SEARCH, isLocalFilterActive = false)
        assertEquals(RepoListTab.SEARCH, result.activeTab)
        assertFalse(result.isLocalFilterActive)
        assertFalse(result.clearLocalFilter)
        assertTrue(result.expandHeader)
    }

    @Test
    fun starredFilteredEmptyStateLoadsMorePagesBeforeReportingNoMatches() {
        assertEquals(
            RepoLocalFilterEmptyMode.LOADING_MORE_STARRED,
            repoLocalFilterEmptyMode(
                pageTab = RepoListTab.STARRED,
                isPageActive = true,
                filterActive = true,
                hasLoadedRepos = true,
                filteredReposEmpty = true,
                hasMoreStarred = true
            )
        )
        assertEquals(
            RepoLocalFilterEmptyMode.NO_MATCHES,
            repoLocalFilterEmptyMode(
                pageTab = RepoListTab.STARRED,
                isPageActive = true,
                filterActive = true,
                hasLoadedRepos = true,
                filteredReposEmpty = true,
                hasMoreStarred = false
            )
        )
        assertEquals(
            RepoLocalFilterEmptyMode.NO_MATCHES,
            repoLocalFilterEmptyMode(
                pageTab = RepoListTab.STARRED,
                isPageActive = false,
                filterActive = true,
                hasLoadedRepos = true,
                filteredReposEmpty = true,
                hasMoreStarred = true
            ),
            "an inactive pager page must not trigger background pagination"
        )
    }

    @Test
    fun filteredEmptyStateIgnoresPaginationWhenMatchesOrFilterInactive() {
        assertEquals(
            RepoLocalFilterEmptyMode.NONE,
            repoLocalFilterEmptyMode(
                pageTab = RepoListTab.STARRED,
                isPageActive = true,
                filterActive = true,
                hasLoadedRepos = true,
                filteredReposEmpty = false,
                hasMoreStarred = true
            )
        )
        assertEquals(
            RepoLocalFilterEmptyMode.NONE,
            repoLocalFilterEmptyMode(
                pageTab = RepoListTab.STARRED,
                isPageActive = true,
                filterActive = true,
                hasLoadedRepos = false,
                filteredReposEmpty = true,
                hasMoreStarred = true
            )
        )
        assertEquals(
            RepoLocalFilterEmptyMode.NONE,
            repoLocalFilterEmptyMode(
                pageTab = RepoListTab.STARRED,
                isPageActive = true,
                filterActive = false,
                hasLoadedRepos = true,
                filteredReposEmpty = true,
                hasMoreStarred = true
            )
        )
    }

    @Test
    fun mineAndExploreFilteredEmptyStatesNeverTriggerStarredPagination() {
        assertEquals(
            RepoLocalFilterEmptyMode.NO_MATCHES,
            repoLocalFilterEmptyMode(
                pageTab = RepoListTab.MINE,
                isPageActive = true,
                filterActive = true,
                hasLoadedRepos = true,
                filteredReposEmpty = true,
                hasMoreStarred = true
            )
        )
        assertEquals(
            RepoLocalFilterEmptyMode.NONE,
            repoLocalFilterEmptyMode(
                pageTab = RepoListTab.SEARCH,
                isPageActive = true,
                filterActive = true,
                hasLoadedRepos = true,
                filteredReposEmpty = true,
                hasMoreStarred = true
            )
        )
    }
}
