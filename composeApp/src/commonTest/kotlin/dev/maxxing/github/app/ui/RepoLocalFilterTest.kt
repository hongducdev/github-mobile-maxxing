package dev.maxxing.github.app.ui

import dev.maxxing.github.model.RepoSummary
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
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
            RepoLocalFilterEmptyMode.RETRY_MORE_STARRED,
            repoLocalFilterEmptyMode(
                pageTab = RepoListTab.STARRED,
                isPageActive = true,
                filterActive = true,
                hasLoadedRepos = true,
                filteredReposEmpty = true,
                hasMoreStarred = true,
                starredPageLoadFailed = true
            ),
            "a failed page load must not be reported as no matches"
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

    private class StarredPaginationHarness(
        repos: List<RepoSummary>,
        hasMore: Boolean,
        var activeTab: RepoListTab = RepoListTab.STARRED
    ) {
        var repos: List<RepoSummary> = repos
        var repositoryHasMore: Boolean = hasMore
        var state = RepoStarredPaginationState(hasMore = hasMore)

        suspend fun loadPage(load: suspend () -> Result<List<RepoSummary>>) {
            executeStarredPageLoad(
                currentState = { state },
                applyState = { state = it },
                isActive = { activeTab == RepoListTab.STARRED },
                loadPage = load,
                readHasMore = { repositoryHasMore },
                applyRepos = { repos = it }
            )
        }

        fun emptyMode(filteredReposEmpty: Boolean): RepoLocalFilterEmptyMode =
            repoLocalFilterEmptyMode(
                pageTab = RepoListTab.STARRED,
                isPageActive = activeTab == RepoListTab.STARRED,
                filterActive = true,
                hasLoadedRepos = repos.isNotEmpty(),
                filteredReposEmpty = filteredReposEmpty,
                hasMoreStarred = state.hasMore,
                starredPageLoadFailed = state.loadFailed
            )
    }

    @Test
    fun failedStarredPageDoesNotReportNoMatchesAndRecoversAfterRetry() = runTest {
        val initial = listOf(repo("1", "alpha"))
        val match = repo("2", "CrossPaper")
        val harness = StarredPaginationHarness(initial, hasMore = true)

        harness.loadPage { Result.failure(IllegalStateException("offline")) }

        assertTrue(harness.state.loadFailed)
        assertTrue(harness.state.hasMore)
        assertFalse(harness.state.isLoadingMore)
        assertEquals(initial, harness.repos)
        assertEquals(RepoLocalFilterEmptyMode.RETRY_MORE_STARRED, harness.emptyMode(filteredReposEmpty = true))

        // Clearing and retyping the filter retries the failed page.
        harness.state = harness.state.clearFailureForRetry()
        assertFalse(harness.state.loadFailed)
        assertEquals(RepoLocalFilterEmptyMode.LOADING_MORE_STARRED, harness.emptyMode(filteredReposEmpty = true))

        harness.repositoryHasMore = false
        harness.loadPage { Result.success(initial + match) }

        assertFalse(harness.state.loadFailed)
        assertFalse(harness.state.hasMore)
        assertEquals(listOf("1", "2"), harness.repos.map { it.id })
        assertEquals(RepoLocalFilterEmptyMode.NONE, harness.emptyMode(filteredReposEmpty = false))

        // An explicit Retry affordance also clears a failed page and resumes scanning.
        val retryHarness = StarredPaginationHarness(initial, hasMore = true)
        retryHarness.loadPage { Result.failure(IllegalStateException("offline")) }
        assertTrue(retryHarness.state.loadFailed)
        retryHarness.state = retryHarness.state.clearFailureForRetry()
        retryHarness.repositoryHasMore = false
        retryHarness.loadPage { Result.success(initial + match) }
        assertFalse(retryHarness.state.loadFailed)
        assertFalse(retryHarness.state.hasMore)
        assertEquals(listOf("1", "2"), retryHarness.repos.map { it.id })
    }

    @Test
    fun starredFilterReportsNoMatchesOnlyAfterAllPagesSucceed() = runTest {
        val pageOne = listOf(repo("1", "alpha"))
        val harness = StarredPaginationHarness(pageOne, hasMore = true)
        assertEquals(RepoLocalFilterEmptyMode.LOADING_MORE_STARRED, harness.emptyMode(filteredReposEmpty = true))

        harness.repositoryHasMore = true
        harness.loadPage { Result.success(listOf(repo("2", "beta"))) }
        assertTrue(harness.state.hasMore)
        assertEquals(RepoLocalFilterEmptyMode.LOADING_MORE_STARRED, harness.emptyMode(filteredReposEmpty = true))

        harness.loadPage { Result.failure(IllegalStateException("offline")) }
        assertTrue(harness.state.loadFailed)
        assertEquals(RepoLocalFilterEmptyMode.RETRY_MORE_STARRED, harness.emptyMode(filteredReposEmpty = true))

        harness.state = harness.state.clearFailureForRetry()
        harness.repositoryHasMore = false
        harness.loadPage { Result.success(listOf(repo("3", "gamma"))) }

        assertFalse(harness.state.loadFailed)
        assertFalse(harness.state.hasMore)
        assertEquals(RepoLocalFilterEmptyMode.NO_MATCHES, harness.emptyMode(filteredReposEmpty = true))
    }

    @Test
    fun queryChangeDuringInFlightStarredScanKeepsScanResult() = runTest {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Result<List<RepoSummary>>>()
        val initial = listOf(repo("1", "alpha"))
        val match = repo("2", "CrossPaper")
        val harness = StarredPaginationHarness(initial, hasMore = true)

        val job = launch {
            harness.loadPage {
                started.complete(Unit)
                gate.await()
            }
        }
        started.await()
        assertTrue(harness.state.isLoadingMore)

        // A query change while the scan is in flight is not a failure and keeps scanning.
        harness.state = harness.state.clearFailureForRetry()
        assertFalse(harness.state.loadFailed)
        assertEquals(RepoLocalFilterEmptyMode.LOADING_MORE_STARRED, harness.emptyMode(filteredReposEmpty = true))
        // If the new query already matches loaded pages, no further scan is needed.
        assertEquals(RepoLocalFilterEmptyMode.NONE, harness.emptyMode(filteredReposEmpty = false))

        gate.complete(Result.success(initial + match))
        job.join()

        assertFalse(harness.state.isLoadingMore)
        assertFalse(harness.state.loadFailed)
        assertEquals(listOf("1", "2"), harness.repos.map { it.id })
        assertEquals(RepoLocalFilterEmptyMode.NONE, harness.emptyMode(filteredReposEmpty = false))
    }

    @Test
    fun refreshDuringInFlightStarredScanDropsStaleAppend() = runTest {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Result<List<RepoSummary>>>()
        val harness = StarredPaginationHarness(listOf(repo("1", "alpha")), hasMore = true)

        val job = launch {
            harness.loadPage {
                started.complete(Unit)
                gate.await()
            }
        }
        started.await()

        val reloadGeneration = harness.state.startReload().also { harness.state = it }.dataGeneration
        assertTrue(harness.state.isReloading)
        harness.repos = listOf(repo("fresh", "Fresh"))
        harness.repositoryHasMore = false
        harness.state = harness.state.finishReload(reloadGeneration, hasMore = false)
        assertFalse(harness.state.isReloading)

        gate.complete(Result.success(listOf(repo("stale", "Stale"))))
        job.join()

        assertFalse(harness.state.isLoadingMore)
        assertFalse(harness.state.loadFailed)
        assertEquals(listOf("fresh"), harness.repos.map { it.id })
        assertEquals(1, harness.state.loadGeneration)
    }

    @Test
    fun cancelledStarredScanIsNotFailureAndCanResume() = runTest {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Result<List<RepoSummary>>>()
        val initial = listOf(repo("1", "alpha"))
        val harness = StarredPaginationHarness(initial, hasMore = true)

        val job = launch {
            harness.loadPage {
                started.complete(Unit)
                gate.await()
            }
        }
        started.await()
        assertTrue(harness.state.isLoadingMore)

        job.cancel()
        job.join()

        assertTrue(job.isCancelled)
        assertFalse(harness.state.isLoadingMore)
        assertFalse(harness.state.loadFailed)
        assertTrue(harness.state.hasMore)
        assertEquals(initial, harness.repos)
        assertEquals(RepoLocalFilterEmptyMode.LOADING_MORE_STARRED, harness.emptyMode(filteredReposEmpty = true))
        assertEquals(1, harness.state.loadGeneration)

        harness.repositoryHasMore = false
        harness.loadPage { Result.success(initial + repo("2", "CrossPaper")) }
        assertEquals(listOf("1", "2"), harness.repos.map { it.id })
        assertFalse(harness.state.hasMore)
    }
}
