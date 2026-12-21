@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package dev.maxxing.github.app.ui

import dev.maxxing.github.model.RepoSummary
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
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
        var activeTab: RepoListTab = RepoListTab.STARRED,
        var scanEnabled: Boolean = true
    ) {
        var repos: List<RepoSummary> = repos
        var repositoryHasMore: Boolean = hasMore
        var state = RepoStarredPaginationState(hasMore = hasMore)

        suspend fun loadPage(
            enforceScanCap: Boolean = true,
            load: suspend () -> Result<List<RepoSummary>>
        ) {
            executeStarredPageLoad(
                currentState = { state },
                applyState = { state = it },
                isActive = { activeTab == RepoListTab.STARRED && scanEnabled },
                enforceScanCap = enforceScanCap,
                loadPage = load,
                readHasMore = { repositoryHasMore },
                readRepoCount = { repos.size },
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
                starredPageLoadFailed = state.loadFailed,
                starredScanLimitReached = state.scanLimitReached,
                starredRefreshFailed = state.refreshFailed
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
        harness.loadPage { Result.success(harness.repos + repo("2", "beta")) }
        assertTrue(harness.state.hasMore)
        assertEquals(RepoLocalFilterEmptyMode.LOADING_MORE_STARRED, harness.emptyMode(filteredReposEmpty = true))

        harness.loadPage { Result.failure(IllegalStateException("offline")) }
        assertTrue(harness.state.loadFailed)
        assertEquals(RepoLocalFilterEmptyMode.RETRY_MORE_STARRED, harness.emptyMode(filteredReposEmpty = true))

        harness.state = harness.state.clearFailureForRetry()
        harness.repositoryHasMore = false
        harness.loadPage { Result.success(harness.repos + repo("3", "gamma")) }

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
    fun focusRequestRequiresAttachedFieldAndMatchingTab() {
        assertTrue(
            shouldRequestRepoLocalFilterFocus(
                activeTab = RepoListTab.MINE,
                pendingFocusTab = RepoListTab.MINE,
                isFilterVisible = true,
                isFieldAttached = true
            )
        )
        assertFalse(
            shouldRequestRepoLocalFilterFocus(
                activeTab = RepoListTab.MINE,
                pendingFocusTab = RepoListTab.MINE,
                isFilterVisible = true,
                isFieldAttached = false
            ),
            "requestFocus must wait until RepoLocalFilterField is attached"
        )
        assertFalse(
            shouldRequestRepoLocalFilterFocus(
                activeTab = RepoListTab.MINE,
                pendingFocusTab = RepoListTab.MINE,
                isFilterVisible = false,
                isFieldAttached = true
            )
        )
        assertFalse(
            shouldRequestRepoLocalFilterFocus(
                activeTab = RepoListTab.MINE,
                pendingFocusTab = null,
                isFilterVisible = true,
                isFieldAttached = true
            )
        )
        assertFalse(
            shouldRequestRepoLocalFilterFocus(
                activeTab = RepoListTab.STARRED,
                pendingFocusTab = RepoListTab.MINE,
                isFilterVisible = true,
                isFieldAttached = true
            ),
            "switching tabs must not consume a stale pending focus request"
        )
        assertFalse(
            shouldRequestRepoLocalFilterFocus(
                activeTab = RepoListTab.SEARCH,
                pendingFocusTab = RepoListTab.SEARCH,
                isFilterVisible = true,
                isFieldAttached = true
            )
        )
    }

    @Test
    fun dockFilterStateReflectsOpenOrNonEmptyQueryAndTapClearsIt() {
        assertFalse(isRepoLocalFilterOpenForTab(RepoListTab.MINE, isLocalFilterActive = false, query = ""))
        assertTrue(isRepoLocalFilterOpenForTab(RepoListTab.MINE, isLocalFilterActive = true, query = ""))
        assertTrue(
            isRepoLocalFilterOpenForTab(RepoListTab.STARRED, isLocalFilterActive = false, query = "maxx"),
            "returning to a tab with a non-empty query must still count as an open filter"
        )
        assertFalse(isRepoLocalFilterOpenForTab(RepoListTab.SEARCH, isLocalFilterActive = true, query = "maxx"))

        val result = onRepoListSearchAffordanceClick(
            activeTab = RepoListTab.STARRED,
            isLocalFilterActive = isRepoLocalFilterOpenForTab(
                RepoListTab.STARRED,
                isLocalFilterActive = false,
                query = "maxx"
            )
        )
        assertTrue(result.clearLocalFilter)
        assertFalse(result.isLocalFilterActive)
        assertEquals(RepoListTab.STARRED, result.activeTab)
    }

    @Test
    fun backActionPriorityDismissesFilterBeforeLeavingTab() {
        assertEquals(
            RepoListBackAction.COLLAPSE_DOCK_TRAY,
            repoListBackAction(listFilterExpanded = true, localFilterOpen = true, activeTab = RepoListTab.STARRED)
        )
        assertEquals(
            RepoListBackAction.DISMISS_LOCAL_FILTER,
            repoListBackAction(listFilterExpanded = false, localFilterOpen = true, activeTab = RepoListTab.STARRED)
        )
        assertEquals(
            RepoListBackAction.DISMISS_LOCAL_FILTER,
            repoListBackAction(listFilterExpanded = false, localFilterOpen = true, activeTab = RepoListTab.SEARCH)
        )
        assertEquals(
            RepoListBackAction.RETURN_TO_MINE,
            repoListBackAction(listFilterExpanded = false, localFilterOpen = false, activeTab = RepoListTab.SEARCH)
        )
        assertEquals(
            RepoListBackAction.EXIT_TAB,
            repoListBackAction(listFilterExpanded = false, localFilterOpen = false, activeTab = RepoListTab.MINE)
        )
    }

    @Test
    fun countLabelMarksUnloadedStarredPages() {
        assertEquals("1/100+", repoLocalFilterCountLabel(1, 100, hasUnloadedPages = true))
        assertEquals("1/279", repoLocalFilterCountLabel(1, 279, hasUnloadedPages = false))
        assertEquals("0/0", repoLocalFilterCountLabel(0, 0, hasUnloadedPages = false))
    }

    @Test
    fun settledQueryChangeResetsFailureAndScanBudgetButKeepsRefreshFailure() {
        val state = RepoStarredPaginationState(
            hasMore = true,
            loadFailed = true,
            refreshFailed = true,
            scanPages = STARRED_FILTER_SCAN_MAX_PAGES,
            scanRepos = STARRED_FILTER_SCAN_MAX_REPOS,
            scanLimitReached = true
        )
        val next = state.onFilterQueryChanged()
        assertFalse(next.loadFailed)
        assertFalse(next.scanLimitReached)
        assertEquals(0, next.scanPages)
        assertEquals(0, next.scanRepos)
        assertTrue(next.refreshFailed, "refresh failure stays until explicit refresh retry")
        assertTrue(state.retryScanLimit().let { !it.scanLimitReached && it.loadFailed })
    }

    @Test
    fun rapidQueryEditsSettleOnceAfterDebounce() = runTest {
        var settledQuery = ""
        var settledCount = 0
        var pendingJob: Job? = null

        fun editQuery(value: String) {
            pendingJob?.cancel()
            pendingJob = launch {
                if (awaitRepoLocalFilterQuerySettle(value, settledQuery)) {
                    settledQuery = value
                    settledCount++
                }
            }
        }

        editQuery("m")
        testScheduler.advanceTimeBy(100)
        testScheduler.runCurrent()
        editQuery("ma")
        testScheduler.advanceTimeBy(100)
        testScheduler.runCurrent()
        editQuery("max")
        testScheduler.advanceTimeBy(100)
        testScheduler.runCurrent()
        assertEquals(0, settledCount)
        assertEquals("", settledQuery)

        testScheduler.advanceTimeBy(REPO_LOCAL_FILTER_DEBOUNCE_MILLIS)
        pendingJob?.join()
        assertEquals(1, settledCount)
        assertEquals("max", settledQuery)

        editQuery("max")
        testScheduler.advanceTimeBy(REPO_LOCAL_FILTER_DEBOUNCE_MILLIS)
        pendingJob?.join()
        assertEquals(1, settledCount, "an unchanged query must not settle again")
    }

    @Test
    fun typingAndBackspacingOfflinePreservesFailureUntilDebouncedChangeOrRetry() = runTest {
        val harness = StarredPaginationHarness(listOf(repo("1", "alpha")), hasMore = true)
        var pageRequests = 0
        harness.loadPage {
            pageRequests++
            Result.failure(IllegalStateException("offline"))
        }
        assertTrue(harness.state.loadFailed)
        assertEquals(1, pageRequests)

        var settledQuery = ""
        var pendingJob: Job? = null
        fun editQuery(value: String) {
            pendingJob?.cancel()
            pendingJob = launch {
                if (awaitRepoLocalFilterQuerySettle(value, settledQuery)) {
                    settledQuery = value
                    harness.state = harness.state.onFilterQueryChanged()
                }
            }
        }

        fun currentAutoScan(rawQuery: String): Boolean = shouldAutoScanStarredFilter(
            scanEnabled = true,
            rawQuery = rawQuery,
            settledQuery = settledQuery,
            filteredReposEmpty = true,
            state = harness.state
        )

        for (query in listOf("x", "xy", "xyz", "xy", "x", "")) {
            editQuery(query)
            testScheduler.advanceTimeBy(100)
            testScheduler.runCurrent()
            assertTrue(harness.state.loadFailed, "editing text must preserve the failure until debounce settles")
            assertFalse(currentAutoScan(query), "unsettled/offline filter must not auto-start another request")
        }
        assertEquals(1, pageRequests)
        assertTrue(harness.state.loadFailed, "returning to the same query must preserve failure")

        // A deliberate settled query change clears the failure once, after debounce.
        editQuery("zy")
        testScheduler.advanceTimeBy(REPO_LOCAL_FILTER_DEBOUNCE_MILLIS)
        pendingJob?.join()
        testScheduler.runCurrent()
        assertEquals("zy", settledQuery)
        assertFalse(harness.state.loadFailed)
        assertTrue(currentAutoScan("zy"))

        // One deliberate settled query change may retry once; a failure is preserved again.
        harness.loadPage {
            pageRequests++
            Result.failure(IllegalStateException("offline"))
        }
        assertEquals(2, pageRequests)
        assertTrue(harness.state.loadFailed)
        assertFalse(currentAutoScan("zy"), "failed page still blocks auto-scan until Retry or next settled query")

        // Rapid backspacing while failed does not trigger requests just by editing.
        editQuery("z")
        testScheduler.advanceTimeBy(100)
        editQuery("")
        testScheduler.advanceTimeBy(100)
        testScheduler.runCurrent()
        assertEquals(2, pageRequests)
        assertTrue(harness.state.loadFailed)
        pendingJob?.cancel()

        // Explicit Retry clears failure and allows resume once.
        harness.state = harness.state.clearFailureForRetry()
        assertFalse(harness.state.loadFailed)
        assertTrue(currentAutoScan("zy"))
        harness.repositoryHasMore = false
        harness.loadPage {
            pageRequests++
            Result.success(harness.repos + repo("2", "CrossPaper"))
        }
        assertEquals(3, pageRequests)
        assertFalse(harness.state.loadFailed)
        assertEquals(listOf("1", "2"), harness.repos.map { it.id })
    }

    @Test
    fun refreshFailureOnCachedStarredDoesNotAutoScanAndSurfacesRetry() = runTest {
        val harness = StarredPaginationHarness(listOf(repo("1", "alpha")), hasMore = true)
        val reloadGeneration = harness.state.startReload().also { harness.state = it }.dataGeneration
        assertTrue(harness.state.isReloading)
        assertFalse(
            shouldAutoScanStarredFilter(
                scanEnabled = true,
                rawQuery = "zz",
                settledQuery = "zz",
                filteredReposEmpty = true,
                state = harness.state
            )
        )

        harness.state = harness.state.finishReload(
            generation = reloadGeneration,
            hasMore = true,
            refreshFailed = true
        )
        assertTrue(harness.state.refreshFailed)
        assertEquals(RepoLocalFilterEmptyMode.RETRY_STARRED_REFRESH, harness.emptyMode(filteredReposEmpty = true))
        assertFalse(
            shouldAutoScanStarredFilter(
                scanEnabled = true,
                rawQuery = "zz",
                settledQuery = "zz",
                filteredReposEmpty = true,
                state = harness.state
            ),
            "a failed pull-to-refresh must not immediately trigger a page scan"
        )

        var requests = 0
        harness.loadPage {
            requests++
            Result.success(harness.repos + repo("2", "beta"))
        }
        assertEquals(0, requests, "page scan must stay idle while refresh failure is unresolved")

        val retryGeneration = harness.state.startReload().also { harness.state = it }.dataGeneration
        assertFalse(harness.state.refreshFailed)
        harness.state = harness.state.finishReload(retryGeneration, hasMore = true)
        assertTrue(
            shouldAutoScanStarredFilter(
                scanEnabled = true,
                rawQuery = "zz",
                settledQuery = "zz",
                filteredReposEmpty = true,
                state = harness.state
            )
        )
    }

    @Test
    fun starredScanStopsAtPageCapAndRetryContinues() = runTest {
        val harness = StarredPaginationHarness(listOf(repo("0", "seed")), hasMore = true)
        var requests = 0
        repeat(STARRED_FILTER_SCAN_MAX_PAGES) { index ->
            assertFalse(harness.state.scanLimitReached)
            harness.loadPage {
                requests++
                Result.success(harness.repos + repo("p$index", "repo$index"))
            }
        }
        assertEquals(STARRED_FILTER_SCAN_MAX_PAGES, requests)
        assertEquals(STARRED_FILTER_SCAN_MAX_PAGES, harness.state.scanPages)
        assertTrue(harness.state.scanLimitReached)
        assertTrue(harness.state.hasMore)
        assertEquals(RepoLocalFilterEmptyMode.SCAN_LIMIT_REACHED, harness.emptyMode(filteredReposEmpty = true))
        assertFalse(
            shouldAutoScanStarredFilter(
                scanEnabled = true,
                rawQuery = "zz",
                settledQuery = "zz",
                filteredReposEmpty = true,
                state = harness.state
            )
        )

        harness.loadPage {
            requests++
            Result.success(harness.repos + repo("ignored", "Ignored"))
        }
        assertEquals(STARRED_FILTER_SCAN_MAX_PAGES, requests, "cap must reject further auto-scan loads")

        harness.state = harness.state.retryScanLimit()
        assertFalse(harness.state.scanLimitReached)
        assertEquals(0, harness.state.scanPages)
        harness.repositoryHasMore = false
        harness.loadPage {
            requests++
            Result.success(harness.repos + repo("match", "CrossPaper"))
        }
        assertEquals(STARRED_FILTER_SCAN_MAX_PAGES + 1, requests)
        assertEquals(RepoLocalFilterEmptyMode.NONE, harness.emptyMode(filteredReposEmpty = false))
    }

    @Test
    fun starredScanStopsAtRepoCapAndZeroProgressPage() = runTest {
        val harness = StarredPaginationHarness(listOf(repo("0", "seed")), hasMore = true)
        var nextId = 1
        while (!harness.state.scanLimitReached) {
            harness.loadPage {
                val page = List(100) { offset ->
                    repo("r${nextId + offset}", "repo-${nextId + offset}")
                }
                nextId += 100
                Result.success(harness.repos + page)
            }
        }
        assertEquals(STARRED_FILTER_SCAN_MAX_REPOS / 100, harness.state.scanPages)
        assertEquals(STARRED_FILTER_SCAN_MAX_REPOS, harness.state.scanRepos)
        assertTrue(harness.state.scanLimitReached)
        assertEquals(RepoLocalFilterEmptyMode.SCAN_LIMIT_REACHED, harness.emptyMode(filteredReposEmpty = true))
        assertFalse(
            shouldAutoScanStarredFilter(
                scanEnabled = true,
                rawQuery = "zz",
                settledQuery = "zz",
                filteredReposEmpty = true,
                state = harness.state
            )
        )

        // A success page that adds no new repos (empty/duplicate/cyclic response) stops the scan too.
        val stalled = StarredPaginationHarness(listOf(repo("1", "alpha")), hasMore = true)
        var requests = 0
        stalled.loadPage {
            requests++
            Result.success(stalled.repos)
        }
        assertEquals(1, requests)
        assertTrue(stalled.state.scanLimitReached)
        assertTrue(stalled.state.hasMore)
        assertEquals(RepoLocalFilterEmptyMode.SCAN_LIMIT_REACHED, stalled.emptyMode(filteredReposEmpty = true))

        // Retry resumes from the advanced repository cursor.
        stalled.state = stalled.state.retryScanLimit()
        assertFalse(stalled.state.scanLimitReached)
        stalled.repositoryHasMore = false
        stalled.loadPage {
            requests++
            Result.success(stalled.repos + repo("2", "CrossPaper"))
        }
        assertEquals(2, requests)
        assertEquals(listOf("1", "2"), stalled.repos.map { it.id })
    }

    @Test
    fun starredScanHandlesCrossPaperPathOf279ReposUnderCap() = runTest {
        val initial = List(50) { repo("r$it", "repo-$it") }
        val harness = StarredPaginationHarness(initial, hasMore = true)
        val allRepos = initial.toMutableList()
        var pagesLoaded = 1
        while (harness.state.hasMore) {
            val remaining = 279 - allRepos.size
            val chunkSize = minOf(50, remaining)
            val chunk = List(chunkSize) { offset ->
                val index = allRepos.size + offset
                if (index == 278) repo("match", "CrossPaper") else repo("r$index", "repo-$index")
            }
            allRepos += chunk
            pagesLoaded++
            harness.repositoryHasMore = allRepos.size < 279
            harness.loadPage {
                assertFalse(harness.state.scanLimitReached, "279-repo path must stay under scan cap")
                Result.success(allRepos.toList())
            }
        }
        assertEquals(279, harness.repos.size)
        assertEquals(6, pagesLoaded)
        assertFalse(harness.state.scanLimitReached)
        assertFalse(harness.state.hasMore)
        assertEquals(1, filterRepoSummaries(harness.repos, "crosspaper").size)
    }

    @Test
    fun starredAutoScanPausesWhenInactiveOrCoveredAndResumes() = runTest {
        val state = RepoStarredPaginationState(hasMore = true)
        assertFalse(
            shouldAutoScanStarredFilter(
                scanEnabled = false,
                rawQuery = "zz",
                settledQuery = "zz",
                filteredReposEmpty = true,
                state = state
            ),
            "inactive/covered screen must not auto-scan"
        )
        assertTrue(
            shouldAutoScanStarredFilter(
                scanEnabled = true,
                rawQuery = "zz",
                settledQuery = "zz",
                filteredReposEmpty = true,
                state = state
            )
        )
        assertFalse(
            shouldAutoScanStarredFilter(
                scanEnabled = true,
                rawQuery = "zzz",
                settledQuery = "zz",
                filteredReposEmpty = true,
                state = state
            ),
            "unsettled query must not auto-scan"
        )
        assertFalse(shouldAutoLoadNextStarredPage(scanEnabled = false, state = state))
        assertTrue(shouldAutoLoadNextStarredPage(scanEnabled = true, state = state))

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
        // Screen covered by detail: in-flight result is ignored, no background state mutation.
        harness.scanEnabled = false
        gate.complete(Result.success(initial + repo("2", "CrossPaper")))
        job.join()
        assertTrue(harness.state.isLoadingMore.not())
        assertEquals(initial, harness.repos)
        assertTrue(harness.state.hasMore)
        assertFalse(harness.state.loadFailed)
        assertFalse(
            shouldAutoScanStarredFilter(
                scanEnabled = harness.scanEnabled,
                rawQuery = "zz",
                settledQuery = "zz",
                filteredReposEmpty = true,
                state = harness.state
            )
        )

        // Returning to the screen resumes scanning.
        harness.scanEnabled = true
        assertTrue(
            shouldAutoScanStarredFilter(
                scanEnabled = harness.scanEnabled,
                rawQuery = "zz",
                settledQuery = "zz",
                filteredReposEmpty = true,
                state = harness.state
            )
        )
        harness.repositoryHasMore = false
        harness.loadPage { Result.success(initial + repo("2", "CrossPaper")) }
        assertEquals(listOf("1", "2"), harness.repos.map { it.id })
        assertFalse(harness.state.hasMore)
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
