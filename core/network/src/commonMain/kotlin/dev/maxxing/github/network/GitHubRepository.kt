package dev.maxxing.github.network

import dev.maxxing.github.auth.SessionManager
import dev.maxxing.github.model.ActivityEvent
import dev.maxxing.github.model.AuthSession
import dev.maxxing.github.model.BranchCompareResult
import dev.maxxing.github.model.BranchRef
import dev.maxxing.github.model.CheckRunSummary
import dev.maxxing.github.model.CodeSearchHit
import dev.maxxing.github.model.CommitDetail
import dev.maxxing.github.model.CommitSummary
import dev.maxxing.github.model.ContributionCalendar
import dev.maxxing.github.model.ContributorStat
import dev.maxxing.github.model.DependabotAlertSummary
import dev.maxxing.github.model.DiscussionComment
import dev.maxxing.github.model.DiscussionDetail
import dev.maxxing.github.model.DiscussionListData
import dev.maxxing.github.model.DiscussionSummary
import dev.maxxing.github.model.FileContent
import dev.maxxing.github.model.FileViewedState
import dev.maxxing.github.model.GistDetail
import dev.maxxing.github.model.GistSummary
import dev.maxxing.github.model.IssueFilterPreset
import dev.maxxing.github.model.IssueOrPullDetail
import dev.maxxing.github.model.IssueOrPullKind
import dev.maxxing.github.model.IssueOrPullState
import dev.maxxing.github.model.IssueOrPullSummary
import dev.maxxing.github.model.IssueStateFilter
import dev.maxxing.github.model.LabelTag
import dev.maxxing.github.model.MergeMethod
import dev.maxxing.github.model.MilestoneSummary
import dev.maxxing.github.model.NotificationThread
import dev.maxxing.github.model.OrganizationSummary
import dev.maxxing.github.model.PendingPullReview
import dev.maxxing.github.model.ProviderCapabilities
import dev.maxxing.github.model.ProviderType
import dev.maxxing.github.model.PullFileChange
import dev.maxxing.github.model.PullReviewComment
import dev.maxxing.github.model.PullReviewSyncState
import dev.maxxing.github.model.PullReviewThreadResolution
import dev.maxxing.github.model.RateLimitInfo
import dev.maxxing.github.model.ReleaseSummary
import dev.maxxing.github.model.RepoDetail
import dev.maxxing.github.model.RepoInsightsData
import dev.maxxing.github.model.RepoSecurityOverview
import dev.maxxing.github.model.RepoPage
import dev.maxxing.github.model.RepoSummary
import dev.maxxing.github.model.ReviewEvent
import dev.maxxing.github.model.SecurityAdvisorySummary
import dev.maxxing.github.model.StarListSummary
import dev.maxxing.github.model.TagRef
import dev.maxxing.github.model.TreeEntry
import dev.maxxing.github.model.UserProfile
import dev.maxxing.github.model.UserSummary
import dev.maxxing.github.model.ViewerProfile
import dev.maxxing.github.model.WeeklyCommitActivity
import dev.maxxing.github.model.WorkflowJobSummary
import dev.maxxing.github.model.WorkflowRunSummary
import dev.maxxing.github.model.WorkflowSummary
import dev.maxxing.github.model.capabilities
import dev.maxxing.github.model.computeLanguageShares
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile
import kotlin.coroutines.coroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private data class CacheEntry<V>(
    val value: V,
    val recordedAt: TimeMark = TimeSource.Monotonic.markNow(),
    val isStale: Boolean = false
)

private data class ViewerStarredPagination(
    val nextCursor: String? = null,
    val hasNextPage: Boolean = false,
    val usedRest: Boolean = false
) {
    val hasMore: Boolean get() = hasNextPage && !nextCursor.isNullOrBlank()
}

private data class ViewerStarredRefreshTicket(
    val token: Long,
    val epoch: Long
)

private data class ViewerStarredAppendTicket(
    val token: Long,
    val epoch: Long,
    val refreshToken: Long,
    val cursor: String,
    val usedRest: Boolean
)

internal class LruMemoryCache<K, V>(
    private val ttl: Duration,
    private val maxEntries: Int = 64
) {
    private val mutex = Mutex()

    @Volatile
    private var snapshot: Map<K, CacheEntry<V>> = emptyMap()
    private var clearEpoch: Long = 0L
    private val keyEpochs = HashMap<K, Long>()

    data class Version(val clearEpoch: Long, val keyEpoch: Long)

    fun peek(key: K): V? = snapshot[key]?.value

    fun entriesSnapshot(): Map<K, V> = snapshot.mapValues { it.value.value }

    suspend fun updateEntries(transform: (K, V) -> V) {
        mutex.withLock {
            if (snapshot.isEmpty()) return
            val next = LinkedHashMap<K, CacheEntry<V>>(snapshot.size)
            for ((k, entry) in snapshot) {
                next[k] = CacheEntry(transform(k, entry.value), entry.recordedAt, entry.isStale)
            }
            snapshot = next
        }
    }

    fun peekIfFresh(key: K): V? {
        val entry = snapshot[key] ?: return null
        if (entry.isStale) return null
        return if (entry.recordedAt.elapsedNow() < ttl) entry.value else null
    }

    suspend fun version(key: K): Version = mutex.withLock {
        Version(clearEpoch, keyEpochs[key] ?: 0L)
    }

    private fun putLocked(key: K, value: V, isStale: Boolean) {
        val next = LinkedHashMap<K, CacheEntry<V>>(snapshot.size + 1)
        for ((k, v) in snapshot) {
            if (k != key) next[k] = v
        }
        next[key] = CacheEntry(value, isStale = isStale)
        while (next.size > maxEntries) {
            val eldest = next.keys.firstOrNull() ?: break
            next.remove(eldest)
        }
        snapshot = next
    }

    suspend fun put(key: K, value: V, isStale: Boolean = false) {
        mutex.withLock { putLocked(key, value, isStale) }
    }

    /**
     * Stores [value] only when no invalidation touched this key (or cleared the cache) since
     * [expected] was captured. Prevents an older in-flight fetch from poisoning the cache after a
     * mutation refreshed and cached newer data.
     */
    suspend fun putIfVersion(key: K, value: V, expected: Version, isStale: Boolean = false): Boolean =
        mutex.withLock {
            if (expected.clearEpoch != clearEpoch || expected.keyEpoch != (keyEpochs[key] ?: 0L)) {
                false
            } else {
                putLocked(key, value, isStale)
                true
            }
        }

    suspend fun putStaleIfAbsent(key: K, value: V) {
        mutex.withLock {
            if (key in snapshot) return
            val next = LinkedHashMap<K, CacheEntry<V>>(snapshot.size + 1)
            for ((k, v) in snapshot) {
                next[k] = v
            }
            next[key] = CacheEntry(value, isStale = true)
            while (next.size > maxEntries) {
                val eldest = next.keys.firstOrNull() ?: break
                next.remove(eldest)
            }
            snapshot = next
        }
    }

    suspend fun invalidate(key: K) {
        mutex.withLock {
            bumpKeyEpochLocked(key)
            if (key in snapshot) {
                val next = LinkedHashMap(snapshot)
                next.remove(key)
                snapshot = next
            }
        }
    }

    private fun bumpKeyEpochLocked(key: K) {
        if (key !in keyEpochs && keyEpochs.size >= maxEntries) {
            // Bound map growth while keeping stale in-flight puts rejected via clearEpoch.
            clearEpoch += 1L
            keyEpochs.clear()
        }
        keyEpochs[key] = (keyEpochs[key] ?: 0L) + 1L
    }

    /**
     * Atomically invalidates [key] (bumping its version so older in-flight fetches cannot write)
     * and updates the cached value when present. Prevents a peek/invalidate/put race.
     */
    suspend fun invalidateAndUpdate(key: K, transform: (V) -> V): Boolean = mutex.withLock {
        bumpKeyEpochLocked(key)
        val existing = snapshot[key] ?: return@withLock false
        putLocked(key, transform(existing.value), isStale = false)
        true
    }

    suspend fun invalidateWhere(predicate: (K) -> Boolean) {
        mutex.withLock {
            // A selective invalidation cannot enumerate in-flight keys that are not cached yet;
            // bump the clear epoch so any older fetch skips caching instead of poisoning the cache.
            clearEpoch += 1L
            if (snapshot.keys.any(predicate)) {
                val next = LinkedHashMap<K, CacheEntry<V>>()
                for ((k, v) in snapshot) {
                    if (!predicate(k)) next[k] = v
                }
                snapshot = next
            }
        }
    }

    suspend fun clear() {
        mutex.withLock {
            clearEpoch += 1L
            keyEpochs.clear()
            snapshot = emptyMap()
        }
    }
}

private data class FlightKey(val namespace: String, val key: Any)

/**
 * Deduplicates concurrent identical non-forced reads while preserving cancellation semantics:
 * - Each caller awaits the shared execution on its own coroutine context.
 * - If a single caller is cancelled, the underlying work is cancelled immediately.
 * - If multiple callers share an in-flight call and one is cancelled, the others keep waiting.
 */
private class SingleFlightGroup {
    private class Flight<V>(
        val job: CompletableJob,
        val deferred: Deferred<Result<V>>,
        var waiters: Int = 0
    )

    private val mutex = Mutex()
    private val flights = HashMap<FlightKey, Flight<*>>()

    @Suppress("UNCHECKED_CAST")
    suspend fun <V> run(key: FlightKey, block: suspend () -> Result<V>): Result<V> {
        val flight: Flight<V>
        val isOwner: Boolean
        mutex.withLock {
            val existing = flights[key] as? Flight<V>
            if (existing != null && existing.deferred.isActive) {
                existing.waiters += 1
                flight = existing
                isOwner = false
            } else {
                val job = Job()
                val scope = CoroutineScope(currentCoroutineContext().minusKey(Job) + job)
                val deferred = scope.async(start = CoroutineStart.LAZY) {
                    try {
                        block()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        Result.failure(e)
                    } finally {
                        job.complete()
                    }
                }
                val created = Flight(job = job, deferred = deferred, waiters = 1)
                flights[key] = created
                flight = created
                isOwner = true
            }
        }
        return try {
            if (isOwner) {
                flight.deferred.start()
            }
            flight.deferred.await()
        } finally {
            withContext(NonCancellable) {
                var cancelFlight = false
                mutex.withLock {
                    flight.waiters -= 1
                    if (flight.waiters <= 0) {
                        if (flights[key] === flight) {
                            flights.remove(key)
                        }
                        if (flight.deferred.isActive) {
                            cancelFlight = true
                        }
                    }
                }
                if (cancelFlight) {
                    flight.job.cancel()
                }
            }
        }
    }
}

private data class NotificationsKey(val all: Boolean, val participating: Boolean, val page: Int)
private data class MyIssuesKey(val preset: IssueFilterPreset, val viewerLogin: String, val stateFilter: IssueStateFilter)
private data class RepoKey(val owner: String, val repo: String)
private data class RepoMilestonesKey(val owner: String, val repo: String, val state: String)
private data class IssuePullKey(val owner: String, val repo: String, val number: Int)
private data class RepoIssuesKey(val owner: String, val repo: String, val pullRequests: Boolean, val stateFilter: IssueStateFilter)
private data class RepoPathKey(val owner: String, val repo: String, val path: String, val ref: String?)
private data class RepoCommitKey(val owner: String, val repo: String, val sha: String)
private data class RepoCompareKey(val owner: String, val repo: String, val base: String, val head: String)
private data class WorkflowRunsKey(val owner: String, val repo: String, val workflowId: Long?)
private data class WorkflowRunIdKey(val owner: String, val repo: String, val runId: Long)
private data class DiscussionsKey(val owner: String, val repo: String, val categoryId: String?)

private const val VIEWER_STAR_LISTS_CACHE_KEY = "VIEWER"

private fun normalizeRepoPair(owner: String, repo: String): Pair<String, String> {
    val cleanOwner = owner.trim().lowercase()
    val cleanRepo = repo.trim().lowercase()
    return if (cleanOwner.isBlank() && '/' in cleanRepo) {
        cleanRepo.substringBefore('/').trim() to cleanRepo.substringAfter('/').trim()
    } else {
        cleanOwner to cleanRepo.substringAfterLast('/')
    }
}

private fun repoKey(owner: String, repo: String): RepoKey {
    val (o, r) = normalizeRepoPair(owner, repo)
    return RepoKey(o, r)
}

private fun repoIssuesKey(
    owner: String,
    repo: String,
    pullRequests: Boolean,
    stateFilter: IssueStateFilter
): RepoIssuesKey {
    val (o, r) = normalizeRepoPair(owner, repo)
    return RepoIssuesKey(o, r, pullRequests, stateFilter)
}

private fun workflowRunsKey(owner: String, repo: String, workflowId: Long?): WorkflowRunsKey {
    val (o, r) = normalizeRepoPair(owner, repo)
    return WorkflowRunsKey(o, r, workflowId)
}

private fun workflowRunIdKey(owner: String, repo: String, runId: Long): WorkflowRunIdKey {
    val (o, r) = normalizeRepoPair(owner, repo)
    return WorkflowRunIdKey(o, r, runId)
}

private fun discussionsKey(owner: String, repo: String, categoryId: String?): DiscussionsKey {
    val (o, r) = normalizeRepoPair(owner, repo)
    return DiscussionsKey(o, r, categoryId)
}

private fun repoMilestonesKey(owner: String, repo: String, state: String): RepoMilestonesKey {
    val (o, r) = normalizeRepoPair(owner, repo)
    return RepoMilestonesKey(o, r, state.trim().lowercase())
}

private fun repoPathKey(owner: String, repo: String, path: String, ref: String?): RepoPathKey {
    val (o, r) = normalizeRepoPair(owner, repo)
    return RepoPathKey(o, r, path.trimStart('/'), ref?.trim()?.takeIf { it.isNotEmpty() })
}

private fun repoCommitKey(owner: String, repo: String, sha: String): RepoCommitKey {
    val (o, r) = normalizeRepoPair(owner, repo)
    return RepoCommitKey(o, r, sha.trim())
}

private fun repoCompareKey(owner: String, repo: String, base: String, head: String): RepoCompareKey {
    val (o, r) = normalizeRepoPair(owner, repo)
    return RepoCompareKey(o, r, base.trim(), head.trim())
}

private fun issuePullKey(owner: String, repo: String, number: Int): IssuePullKey {
    val (o, r) = normalizeRepoPair(owner, repo)
    return IssuePullKey(o, r, number)
}

/**
 * Runs [block] and wraps non-cancellation failures in [Result.failure], while rethrowing
 * [CancellationException] (and verifying the caller coroutine is still active) so leaving
 * composition never surfaces as a network error.
 */
private suspend inline fun <T> runCatchingCancellable(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        coroutineContext.ensureActive()
        Result.failure(e)
    }

/**
 * Executes a write operation and its cache updates inside [NonCancellable] so navigating away
 * mid-flight does not abort the mutation.
 *
 * If the caller was cancelled meanwhile, a success is dropped (callers navigate on success, which must
 * not happen after the screen is gone), but a failure is still returned so the caller can report it.
 */
private suspend inline fun <T> runMutationCancellable(
    crossinline block: suspend () -> T
): Result<T> {
    val result = withContext(NonCancellable) {
        try {
            Result.success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }
    if (result.isSuccess) coroutineContext.ensureActive()
    return result
}

/**
 * Background prefetch (e.g. from notification polling) skips the changed-files list for pull requests
 * larger than this, so a huge PR does not trigger up to [MAX_PULL_FILES_PAGES] requests nobody asked for.
 * Such files are still fetched when the PR is actually opened. 300 = 3 pages of [PULL_FILES_PER_PAGE].
 */
internal const val PREFETCH_PULL_FILES_MAX_COUNT = 300

class GitHubRepository(
    private val sessionManager: SessionManager,
    private val networkConfig: GitHubNetworkConfig = GitHubNetworkConfig(sessionManager),
    private val httpClient: HttpClient = networkConfig.createHttpClient(),
    private val restService: GitHubRestService = GitHubRestService(httpClient, networkConfig.baseUrl),
    private val graphQlService: GitHubGraphQlService = GitHubGraphQlService(httpClient, networkConfig.baseUrl),
    private val forgejoService: ForgejoGiteaService = ForgejoGiteaService(httpClient),
    private val diskCache: PersistentCacheStore = NoOpPersistentCacheStore,
    private val diskPersistScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val profileAchievementsTimeoutMs: Long = PROFILE_ACHIEVEMENTS_TIMEOUT_MS
) {
    val rateLimit: StateFlow<RateLimitInfo> = networkConfig.rateLimit

    fun activeProviderType(): ProviderType =
        sessionManager.session.value?.providerType ?: ProviderType.GITHUB

    fun activeCapabilities(): ProviderCapabilities =
        activeProviderType().capabilities()

    fun activeWebBaseUrl(): String =
        sessionManager.session.value?.resolvedWebBaseUrl() ?: AuthSession.GITHUB_WEB_BASE_URL

    private fun activeForgejoApiBaseUrl(): String =
        sessionManager.session.value?.resolvedApiBaseUrl()
            ?.takeIf { it.isNotBlank() }
            ?: error("No Forgejo/Gitea instance base URL configured for active account")

    /** Releases the underlying HttpClient. Only for short-lived instances that own their client. */
    fun close() {
        httpClient.close()
    }

    private val singleFlight = SingleFlightGroup()
    @Volatile
    private var cacheGeneration: Long = 0L

    private fun currentAccountScope(): String {
        val active = sessionManager.session.value ?: return "_viewer"
        val raw = active.resolvedAccountId()
        return raw.replace(Regex("[^a-zA-Z0-9._-]"), "_")
    }

    private fun diskKey(namespace: String, id: String = "default"): String =
        "${currentAccountScope()}__${namespace}__$id"

    private inline fun <reified T> persistToDiskAsync(namespace: String, id: String = "default", value: T) {
        if (diskCache === NoOpPersistentCacheStore) return
        val key = diskKey(namespace, id)
        val generation = cacheGeneration
        diskPersistScope.launch {
            if (generation != cacheGeneration) return@launch
            val payload = encodeSwrPayload(value) ?: return@launch
            if (generation == cacheGeneration) {
                diskCache.write(key, payload)
            }
        }
    }

    private suspend fun <K : Any, V> cachedFetch(
        cache: LruMemoryCache<K, V>,
        cacheKey: K,
        flightNamespace: String,
        forceRefresh: Boolean,
        shouldCache: (V) -> Boolean = { true },
        onCached: suspend (V) -> Unit = {},
        loader: suspend () -> V
    ): Result<V> {
        if (!forceRefresh) {
            cache.peekIfFresh(cacheKey)?.let { return Result.success(it) }
        }
        val fetchBlock: suspend () -> Result<V> = {
            val generation = cacheGeneration
            val version = cache.version(cacheKey)
            runCatchingCancellable { loader() }.onSuccess { value ->
                if (
                    generation == cacheGeneration &&
                    shouldCache(value) &&
                    cache.putIfVersion(cacheKey, value, version)
                ) {
                    onCached(value)
                }
            }
        }
        return if (forceRefresh) {
            fetchBlock()
        } else {
            singleFlight.run(FlightKey(flightNamespace, cacheKey), fetchBlock)
        }
    }

    /**
     * Hydrates the most latency-sensitive cold-start caches from [diskCache] as stale entries so
     * UI screens render immediately at startup while fresh network responses load in the background.
     */
    suspend fun hydrateDiskCache(loginHint: String? = null) {
        if (diskCache === NoOpPersistentCacheStore) return
        val generation = cacheGeneration
        val resolvedLogin = loginHint?.trim()?.takeIf { it.isNotEmpty() }
            ?: sessionManager.session.value?.userLogin?.trim()?.takeIf { it.isNotEmpty() }

        coroutineScope {
            val profileJob = async {
                diskCache.read(diskKey("viewer_profile"))?.let { decodeSwrPayload<ViewerProfile>(it) }
            }
            val unreadNotifsJob = async {
                diskCache.read(diskKey("notifications", "unread"))?.let { decodeSwrPayload<List<NotificationThread>>(it) }
            }
            val myReposJob = async {
                diskCache.read(diskKey("viewer_repos", "MY"))?.let { decodeSwrPayload<List<RepoSummary>>(it) }
            }
            val starredReposJob = async {
                diskCache.read(diskKey("viewer_repos", "STARRED"))?.let { decodeSwrPayload<List<RepoSummary>>(it) }
            }
            val trendingJob = async {
                diskCache.read(diskKey("trending_repos", "all"))?.let { decodeSwrPayload<List<RepoSummary>>(it) }
            }
            val calJob = async {
                resolvedLogin?.let { l ->
                    diskCache.read(diskKey("calendar", l.lowercase()))?.let { decodeSwrPayload<ContributionCalendar>(it) }
                }
            }
            val receivedJob = async {
                resolvedLogin?.let { l ->
                    diskCache.read(diskKey("received_events", l.lowercase()))?.let { decodeSwrPayload<List<ActivityEvent>>(it) }
                }
            }
            val userEventsJob = async {
                resolvedLogin?.let { l ->
                    diskCache.read(diskKey("user_events", l.lowercase()))?.let { decodeSwrPayload<List<ActivityEvent>>(it) }
                }
            }
            val createdIssuesJob = async {
                resolvedLogin?.let { l ->
                    diskCache.read(diskKey("my_issues", "${IssueFilterPreset.CREATED.name}:${l.lowercase()}:${IssueStateFilter.OPEN.name}"))
                        ?.let { decodeSwrPayload<List<IssueOrPullSummary>>(it) }
                }
            }

            if (generation != cacheGeneration) return@coroutineScope
            profileJob.await()?.let { profileCache.putStaleIfAbsent("viewer", it) }
            unreadNotifsJob.await()?.let { notificationsCache.putStaleIfAbsent(NotificationsKey(all = false, participating = false, page = 1), it) }
            myReposJob.await()?.let { viewerReposCache.putStaleIfAbsent("MY", it) }
            starredReposJob.await()?.let { viewerReposCache.putStaleIfAbsent("STARRED", it) }
            trendingJob.await()?.let { trendingReposCache.putStaleIfAbsent("", it) }
            if (resolvedLogin != null) {
                calJob.await()?.let { contributionCache.putStaleIfAbsent(resolvedLogin, it) }
                receivedJob.await()?.let { receivedEventsCache.putStaleIfAbsent(resolvedLogin, it) }
                userEventsJob.await()?.let { userEventsCache.putStaleIfAbsent(resolvedLogin, it) }
                createdIssuesJob.await()?.let {
                    myIssuesCache.putStaleIfAbsent(MyIssuesKey(IssueFilterPreset.CREATED, resolvedLogin, IssueStateFilter.OPEN), it)
                }
            }
        }
    }

    private val issueOverridesMutex = Mutex()
    @Volatile
    private var recentIssueStateOverrides: Map<NormalizedIssueKey, RecentIssueStateEntry> = emptyMap()
    @Volatile
    private var presetIssueHints: Map<Pair<IssueFilterPreset, String>, Map<NormalizedIssueKey, IssueOrPullSummary>> = emptyMap()
    private val _issueStateRevision = MutableStateFlow(0L)
    val issueStateRevision: StateFlow<Long> = _issueStateRevision.asStateFlow()

    private val profileCache = LruMemoryCache<String, ViewerProfile>(ttl = 300.seconds, maxEntries = 2)
    private val notificationsCache = LruMemoryCache<NotificationsKey, List<NotificationThread>>(ttl = 30.seconds, maxEntries = 12)
    private val myIssuesCache = LruMemoryCache<MyIssuesKey, List<IssueOrPullSummary>>(ttl = 60.seconds, maxEntries = 24)
    private val issueDetailCache = LruMemoryCache<IssuePullKey, IssueOrPullDetail>(ttl = 45.seconds, maxEntries = 64)
    private val pullFilesCache = LruMemoryCache<IssuePullKey, List<PullFileChange>>(ttl = 60.seconds, maxEntries = 48)
    private val pullReviewSyncCache = LruMemoryCache<IssuePullKey, PullReviewSyncState>(ttl = 60.seconds, maxEntries = 48)
    private val viewerReposCache = LruMemoryCache<String, List<RepoSummary>>(ttl = 300.seconds, maxEntries = 4)
    private val viewerStarListsCache = LruMemoryCache<String, List<StarListSummary>>(ttl = 300.seconds, maxEntries = 2)
    private val starListReposCache = LruMemoryCache<String, List<RepoSummary>>(ttl = 300.seconds, maxEntries = 32)

    // Guards viewer starred pagination state; internal so lock-contention cleanup tests can hold it.
    internal val viewerStarredMutex = Mutex()
    @Volatile
    private var viewerStarredPagination = ViewerStarredPagination()
    private var viewerStarredEpoch: Long = 0L
    private var viewerStarredRefreshToken: Long = 0L
    private var viewerStarredRefreshInFlight: Boolean = false
    private var viewerStarredAppendToken: Long = 0L
    private var viewerStarredAppendInFlight: Boolean = false
    private val userStarredNextCursors = mutableMapOf<String, String?>()
    private val userStarredHasNextPages = mutableMapOf<String, Boolean>()
    private val searchReposCache = LruMemoryCache<String, List<RepoSummary>>(ttl = 90.seconds, maxEntries = 16)
    private val repoDetailCache = LruMemoryCache<RepoKey, RepoDetail>(ttl = 120.seconds, maxEntries = 32)
    private val repoIssuesCache = LruMemoryCache<RepoIssuesKey, List<IssueOrPullSummary>>(ttl = 60.seconds, maxEntries = 48)
    private val dirCache = LruMemoryCache<RepoPathKey, List<TreeEntry>>(ttl = 180.seconds, maxEntries = 96)
    private val fileCache = LruMemoryCache<RepoPathKey, FileContent>(ttl = 180.seconds, maxEntries = 64)
    private val readmeCache = LruMemoryCache<RepoPathKey, String?>(ttl = 180.seconds, maxEntries = 32)
    private val contributionCache = LruMemoryCache<String, ContributionCalendar>(ttl = 300.seconds, maxEntries = 12)
    private val receivedEventsCache = LruMemoryCache<String, List<ActivityEvent>>(ttl = 60.seconds, maxEntries = 8)
    private val userEventsCache = LruMemoryCache<String, List<ActivityEvent>>(ttl = 60.seconds, maxEntries = 12)
    private val userProfileCache = LruMemoryCache<String, UserProfile>(ttl = 300.seconds, maxEntries = 24)
    private val profileAchievementsCache = LruMemoryCache<String, ParsedProfileHtml>(ttl = 300.seconds, maxEntries = 24)

    private fun normalizeUserLogin(login: String): String =
        login.trim().removePrefix("@").lowercase()
    private val userReposCache = LruMemoryCache<String, List<RepoSummary>>(ttl = 300.seconds, maxEntries = 24)
    private val userStarredCache = LruMemoryCache<String, List<RepoSummary>>(ttl = 300.seconds, maxEntries = 24)
    private val userOrgsCache = LruMemoryCache<String, List<OrganizationSummary>>(ttl = 300.seconds, maxEntries = 24)
    private val userFollowersCache = LruMemoryCache<String, List<UserSummary>>(ttl = 300.seconds, maxEntries = 24)
    private val userFollowingCache = LruMemoryCache<String, List<UserSummary>>(ttl = 300.seconds, maxEntries = 24)
    private val searchIssuesCache = LruMemoryCache<String, List<IssueOrPullSummary>>(ttl = 90.seconds, maxEntries = 16)
    private val searchCodeCache = LruMemoryCache<String, List<CodeSearchHit>>(ttl = 90.seconds, maxEntries = 16)
    private val searchUsersCache = LruMemoryCache<String, List<UserSummary>>(ttl = 90.seconds, maxEntries = 16)
    private val trendingReposCache = LruMemoryCache<String, List<RepoSummary>>(ttl = 180.seconds, maxEntries = 12)
    private val repoSubscriptionCache = LruMemoryCache<RepoKey, Boolean>(ttl = 120.seconds, maxEntries = 32)
    private val repoLabelsCache = LruMemoryCache<RepoKey, List<LabelTag>>(ttl = 180.seconds, maxEntries = 32)
    private val repoMilestonesCache = LruMemoryCache<RepoMilestonesKey, List<MilestoneSummary>>(ttl = 180.seconds, maxEntries = 32)
    private val repoAssigneesCache = LruMemoryCache<RepoKey, List<UserSummary>>(ttl = 180.seconds, maxEntries = 32)
    private val commitsCache = LruMemoryCache<RepoPathKey, List<CommitSummary>>(ttl = 60.seconds, maxEntries = 48)
    private val commitDetailCache = LruMemoryCache<RepoCommitKey, CommitDetail>(ttl = 1800.seconds, maxEntries = 48)
    private val tagsCache = LruMemoryCache<RepoKey, List<TagRef>>(ttl = 180.seconds, maxEntries = 32)
    private val compareCache = LruMemoryCache<RepoCompareKey, BranchCompareResult>(ttl = 60.seconds, maxEntries = 32)
    private val workflowsCache = LruMemoryCache<RepoKey, List<WorkflowSummary>>(ttl = 180.seconds, maxEntries = 32)
    private val workflowRunsCache = LruMemoryCache<WorkflowRunsKey, List<WorkflowRunSummary>>(ttl = 30.seconds, maxEntries = 48)
    private val workflowJobsCache = LruMemoryCache<WorkflowRunIdKey, List<WorkflowJobSummary>>(ttl = 30.seconds, maxEntries = 48)
    private val jobLogsCache = LruMemoryCache<WorkflowRunIdKey, String>(ttl = 600.seconds, maxEntries = 24)
    private val checkRunsCache = LruMemoryCache<RepoPathKey, List<CheckRunSummary>>(ttl = 30.seconds, maxEntries = 48)
    private val releasesCache = LruMemoryCache<RepoKey, List<ReleaseSummary>>(ttl = 120.seconds, maxEntries = 32)
    private val discussionsCache = LruMemoryCache<DiscussionsKey, DiscussionListData>(ttl = 60.seconds, maxEntries = 32)
    private val discussionDetailCache = LruMemoryCache<IssuePullKey, DiscussionDetail>(ttl = 45.seconds, maxEntries = 32)
    private val securityOverviewCache = LruMemoryCache<RepoKey, RepoSecurityOverview>(ttl = 90.seconds, maxEntries = 32)
    private val insightsCache = LruMemoryCache<RepoKey, RepoInsightsData>(ttl = 120.seconds, maxEntries = 32)
    private val gistsCache = LruMemoryCache<String, List<GistSummary>>(ttl = 60.seconds, maxEntries = 16)
    private val gistDetailCache = LruMemoryCache<String, GistDetail>(ttl = 60.seconds, maxEntries = 32)

    suspend fun clearCache() {
        clearMemoryCaches()
        diskCache.clearAll()
    }

    /** Clears only in-memory caches and conditional ETags (used on account switch without wiping other accounts' disk SWR). */
    suspend fun clearMemoryCaches() {
        cacheGeneration += 1L
        restService.clearConditionalCache()
        profileCache.clear()
        notificationsCache.clear()
        myIssuesCache.clear()
        issueDetailCache.clear()
        pullFilesCache.clear()
        pullReviewSyncCache.clear()
        viewerReposCache.clear()
        viewerStarListsCache.clear()
        starListReposCache.clear()
        viewerStarredMutex.withLock { resetViewerStarredPaginationLocked() }
        userStarredNextCursors.clear()
        userStarredHasNextPages.clear()
        searchReposCache.clear()
        repoDetailCache.clear()
        repoIssuesCache.clear()
        dirCache.clear()
        fileCache.clear()
        readmeCache.clear()
        contributionCache.clear()
        receivedEventsCache.clear()
        userEventsCache.clear()
        userProfileCache.clear()
        profileAchievementsCache.clear()
        userReposCache.clear()
        userStarredCache.clear()
        userOrgsCache.clear()
        userFollowersCache.clear()
        userFollowingCache.clear()
        searchIssuesCache.clear()
        searchCodeCache.clear()
        searchUsersCache.clear()
        trendingReposCache.clear()
        repoSubscriptionCache.clear()
        repoLabelsCache.clear()
        repoMilestonesCache.clear()
        repoAssigneesCache.clear()
        commitsCache.clear()
        commitDetailCache.clear()
        tagsCache.clear()
        compareCache.clear()
        workflowsCache.clear()
        workflowRunsCache.clear()
        workflowJobsCache.clear()
        jobLogsCache.clear()
        checkRunsCache.clear()
        releasesCache.clear()
        discussionsCache.clear()
        discussionDetailCache.clear()
        securityOverviewCache.clear()
        insightsCache.clear()
        gistsCache.clear()
        gistDetailCache.clear()
        recentIssueStateOverrides = emptyMap()
        presetIssueHints = emptyMap()
    }

    // ---- Synchronous lock-free cache peeks for instant UI rendering ----

    fun peekViewerProfile(): ViewerProfile? =
        profileCache.peek("viewer")

    fun peekNotifications(all: Boolean = false, participating: Boolean = false, page: Int = 1): List<NotificationThread>? =
        notificationsCache.peek(NotificationsKey(all, participating, page))

    fun peekMyIssuesAndPulls(
        preset: IssueFilterPreset,
        viewerLogin: String,
        stateFilter: IssueStateFilter = IssueStateFilter.OPEN
    ): List<IssueOrPullSummary>? = myIssuesCache.peek(MyIssuesKey(preset, viewerLogin, stateFilter))

    fun peekIssueOrPullDetail(owner: String, repo: String, number: Int): IssueOrPullDetail? =
        issueDetailCache.peek(issuePullKey(owner, repo, number))

    fun peekPullFiles(owner: String, repo: String, number: Int): List<PullFileChange>? =
        pullFilesCache.peek(issuePullKey(owner, repo, number))

    fun peekPullReviewSyncState(owner: String, repo: String, number: Int): PullReviewSyncState? =
        pullReviewSyncCache.peek(issuePullKey(owner, repo, number))

    fun peekViewerRepositories(): List<RepoSummary>? = viewerReposCache.peek("MY")

    fun peekStarredRepositories(): List<RepoSummary>? = viewerReposCache.peek("STARRED")

    fun peekViewerStarLists(): List<StarListSummary>? =
        viewerStarListsCache.peek(VIEWER_STAR_LISTS_CACHE_KEY)

    fun peekStarListRepositories(listId: String): List<RepoSummary>? {
        val normalizedListId = listId.trim()
        if (normalizedListId.isEmpty()) return null
        return starListReposCache.peek(normalizedListId)
    }

    fun peekSearchRepositories(query: String): List<RepoSummary>? = searchReposCache.peek(query.trim())

    fun peekRepoDetail(owner: String, repo: String): RepoDetail? = repoDetailCache.peek(repoKey(owner, repo))

    fun peekRepoIssuesOrPulls(
        owner: String,
        repo: String,
        pullRequests: Boolean,
        stateFilter: IssueStateFilter = IssueStateFilter.OPEN
    ): List<IssueOrPullSummary>? = repoIssuesCache.peek(repoIssuesKey(owner, repo, pullRequests, stateFilter))

    fun peekDirectoryContents(owner: String, repo: String, path: String = "", ref: String? = null): List<TreeEntry>? =
        dirCache.peek(repoPathKey(owner, repo, path, ref))

    fun peekFileContent(owner: String, repo: String, path: String, ref: String? = null): FileContent? =
        fileCache.peek(repoPathKey(owner, repo, path, ref))

    fun peekReadme(owner: String, repo: String, ref: String? = null): String? =
        readmeCache.peek(repoPathKey(owner, repo, "", ref))

    fun peekContributionCalendar(login: String): ContributionCalendar? =
        contributionCache.peek(login)

    fun peekReceivedEvents(login: String): List<ActivityEvent>? =
        receivedEventsCache.peek(login)

    fun peekUserEvents(login: String): List<ActivityEvent>? =
        userEventsCache.peek(login)

    fun peekUserProfile(login: String): UserProfile? {
        val cacheKey = normalizeUserLogin(login)
        val profile = userProfileCache.peek(cacheKey) ?: return null
        return mergeProfileAchievements(profile, cacheKey)
    }

    private fun mergeProfileAchievements(profile: UserProfile, cacheKey: String): UserProfile {
        if (profile.isOrganization) return profile
        val extras = profileAchievementsCache.peekIfFresh(cacheKey) ?: return profile
        return profile.copy(achievements = extras.achievements, highlightBadges = extras.highlights)
    }

    fun peekUserRepositories(login: String): List<RepoSummary>? =
        userReposCache.peek(login)

    fun peekUserStarredRepositories(login: String): List<RepoSummary>? =
        userStarredCache.peek(login)

    fun peekUserOrganizations(login: String): List<OrganizationSummary>? =
        userOrgsCache.peek(login)

    fun peekUserFollowers(login: String): List<UserSummary>? =
        userFollowersCache.peek(login)

    fun peekUserFollowing(login: String): List<UserSummary>? =
        userFollowingCache.peek(login)

    // ---- Cached / Parallel Network Operations ----

    suspend fun getViewerProfile(forceRefresh: Boolean = false): Result<ViewerProfile> =
        cachedFetch(
            cache = profileCache,
            cacheKey = "viewer",
            flightNamespace = "viewerProfile",
            forceRefresh = forceRefresh,
            onCached = { persistToDiskAsync("viewer_profile", value = it) }
        ) {
            when (activeProviderType()) {
                ProviderType.GITHUB -> graphQlService.fetchViewerProfile()
                ProviderType.FORGEJO_GITEA -> forgejoService.fetchViewerProfile(activeForgejoApiBaseUrl())
                ProviderType.LOCAL -> ViewerProfile(login = sessionManager.session.value?.userLogin ?: "local")
            }
        }

    suspend fun getNotifications(
        all: Boolean = false,
        participating: Boolean = false,
        page: Int = 1,
        forceRefresh: Boolean = true
    ): Result<List<NotificationThread>> = cachedFetch(
        cache = notificationsCache,
        cacheKey = NotificationsKey(all, participating, page),
        flightNamespace = "notifications",
        forceRefresh = forceRefresh,
        onCached = {
            if (!all && !participating && page == 1) {
                persistToDiskAsync("notifications", "unread", it)
            }
        }
    ) {
        when (activeProviderType()) {
            ProviderType.GITHUB -> restService.fetchNotifications(all = all, participating = participating, page = page)
            ProviderType.FORGEJO_GITEA -> forgejoService.fetchNotifications(
                apiBaseUrl = activeForgejoApiBaseUrl(),
                all = all,
                participating = participating,
                page = page
            )
            ProviderType.LOCAL -> emptyList()
        }
    }

    suspend fun markNotificationRead(threadId: String): Result<Unit> = runMutationCancellable {
        when (activeProviderType()) {
            ProviderType.GITHUB -> restService.markNotificationRead(threadId)
            ProviderType.FORGEJO_GITEA -> forgejoService.markNotificationRead(activeForgejoApiBaseUrl(), threadId)
            ProviderType.LOCAL -> Unit
        }
        notificationsCache.clear()
    }

    suspend fun markNotificationDone(threadId: String): Result<Unit> = runMutationCancellable {
        when (activeProviderType()) {
            ProviderType.GITHUB -> restService.markNotificationDone(threadId)
            ProviderType.FORGEJO_GITEA -> forgejoService.markNotificationRead(activeForgejoApiBaseUrl(), threadId)
            ProviderType.LOCAL -> Unit
        }
        notificationsCache.clear()
    }

    suspend fun markAllNotificationsRead(): Result<Unit> = runMutationCancellable {
        when (activeProviderType()) {
            ProviderType.GITHUB -> restService.markAllNotificationsRead()
            ProviderType.FORGEJO_GITEA -> forgejoService.markAllNotificationsRead(activeForgejoApiBaseUrl())
            ProviderType.LOCAL -> Unit
        }
        notificationsCache.clear()
    }

    private fun activeIssueOverrides(): Map<Pair<String, Int>, IssueOrPullState> {
        val result = LinkedHashMap<Pair<String, Int>, IssueOrPullState>()
        for ((key, entry) in recentIssueStateOverrides) {
            if (entry.isActive()) {
                result["${key.ownerLower}/${key.repoLower}" to key.number] = entry.targetState
            }
        }
        return result
    }

    private fun reconcileMyIssues(
        preset: IssueFilterPreset,
        viewerLogin: String,
        stateFilter: IssueStateFilter,
        items: List<IssueOrPullSummary>
    ): List<IssueOrPullSummary> {
        val overrides = activeIssueOverrides()
        val hints = presetIssueHints[preset to viewerLogin]?.values?.toList().orEmpty()
        return reconcileIssueListWithStateOverrides(
            items = items,
            stateFilter = stateFilter,
            overrides = overrides,
            hintCandidates = hints
        )
    }

    private fun reconcileRepoIssues(
        owner: String,
        repo: String,
        pullRequests: Boolean,
        stateFilter: IssueStateFilter,
        items: List<IssueOrPullSummary>
    ): List<IssueOrPullSummary> {
        val overrides = activeIssueOverrides()
        val targetKind = if (pullRequests) IssueOrPullKind.PULL_REQUEST else IssueOrPullKind.ISSUE
        val hints = recentIssueStateOverrides.values.mapNotNull { entry ->
            entry.summaryHint?.takeIf {
                entry.isActive() &&
                    it.repoOwner.equals(owner, ignoreCase = true) &&
                    it.repoName.equals(repo, ignoreCase = true) &&
                    it.kind == targetKind
            }
        }
        return reconcileIssueListWithStateOverrides(
            items = items,
            stateFilter = stateFilter,
            overrides = overrides,
            hintCandidates = hints
        )
    }

    private suspend fun recordIssueStateTransition(
        owner: String,
        repo: String,
        number: Int,
        newState: IssueOrPullState
    ) {
        val normalizedKey = NormalizedIssueKey.of(owner, repo, number)
        val mySnapshot = myIssuesCache.entriesSnapshot()
        val repoSnapshot = repoIssuesCache.entriesSnapshot()

        val affectedBuckets = LinkedHashMap<Pair<IssueFilterPreset, String>, IssueOrPullSummary>()
        var bestSummary: IssueOrPullSummary? = null

        for ((cacheKey, list) in mySnapshot) {
            val found = list.firstOrNull { NormalizedIssueKey.of(it) == normalizedKey }
            if (found != null) {
                affectedBuckets[cacheKey.preset to cacheKey.viewerLogin] = found
                if (bestSummary == null) bestSummary = found
            }
        }
        if (bestSummary == null) {
            for ((cacheKey, list) in repoSnapshot) {
                if (cacheKey.owner.equals(owner, ignoreCase = true) && cacheKey.repo.equals(repo, ignoreCase = true)) {
                    val found = list.firstOrNull { NormalizedIssueKey.of(it) == normalizedKey }
                    if (found != null) {
                        bestSummary = found
                        break
                    }
                }
            }
        }
        if (bestSummary == null) {
            bestSummary = issueDetailCache.peek(issuePullKey(owner, repo, number))?.toSummary()
        }

        issueOverridesMutex.withLock {
            val nextOverrides = LinkedHashMap<NormalizedIssueKey, RecentIssueStateEntry>()
            for ((k, v) in recentIssueStateOverrides) {
                if (v.isActive() && k != normalizedKey) nextOverrides[k] = v
            }
            nextOverrides[normalizedKey] = RecentIssueStateEntry(targetState = newState, summaryHint = bestSummary)
            recentIssueStateOverrides = nextOverrides

            if (affectedBuckets.isNotEmpty() || presetIssueHints.isNotEmpty()) {
                val nextHints = LinkedHashMap<Pair<IssueFilterPreset, String>, Map<NormalizedIssueKey, IssueOrPullSummary>>(presetIssueHints)
                for ((bucket, summary) in affectedBuckets) {
                    val existing = LinkedHashMap(nextHints[bucket].orEmpty())
                    existing[normalizedKey] = summary.copy(state = newState)
                    nextHints[bucket] = existing
                }
                for ((bucket, existingMap) in presetIssueHints) {
                    if (normalizedKey in existingMap && bucket !in affectedBuckets) {
                        val updated = LinkedHashMap(existingMap)
                        updated[normalizedKey] = updated.getValue(normalizedKey).copy(state = newState)
                        nextHints[bucket] = updated
                    }
                }
                presetIssueHints = nextHints
            }
        }

        myIssuesCache.updateEntries { k, list ->
            val bucket = k.preset to k.viewerLogin
            val hint = affectedBuckets[bucket] ?: presetIssueHints[bucket]?.get(normalizedKey)
            if (hint != null || list.any { NormalizedIssueKey.of(it) == normalizedKey }) {
                patchIssueListForSingleMutation(list, k.stateFilter, normalizedKey, newState, hint ?: bestSummary)
            } else {
                list
            }
        }
        repoIssuesCache.updateEntries { k, list ->
            if (k.owner.equals(owner, ignoreCase = true) && k.repo.equals(repo, ignoreCase = true)) {
                val kindFilteredHint = bestSummary?.takeIf { (it.kind == IssueOrPullKind.PULL_REQUEST) == k.pullRequests }
                patchIssueListForSingleMutation(list, k.stateFilter, normalizedKey, newState, kindFilteredHint)
            } else {
                list
            }
        }
        _issueStateRevision.value += 1L
        repoDetailCache.invalidate(repoKey(owner, repo))
    }

    suspend fun getMyIssuesAndPulls(
        preset: IssueFilterPreset,
        viewerLogin: String,
        stateFilter: IssueStateFilter = IssueStateFilter.OPEN,
        forceRefresh: Boolean = false
    ): Result<List<IssueOrPullSummary>> = cachedFetch(
        cache = myIssuesCache,
        cacheKey = MyIssuesKey(preset, viewerLogin, stateFilter),
        flightNamespace = "myIssues",
        forceRefresh = forceRefresh,
        onCached = {
            if (stateFilter == IssueStateFilter.OPEN && preset == IssueFilterPreset.CREATED) {
                persistToDiskAsync("my_issues", "${preset.name}:${viewerLogin.lowercase()}:${stateFilter.name}", it)
            }
        }
    ) {
        val fetched = when (activeProviderType()) {
            ProviderType.GITHUB -> graphQlService.fetchIssuesAndPulls(preset, viewerLogin, stateFilter)
            ProviderType.FORGEJO_GITEA -> forgejoService.fetchMyIssuesAndPulls(activeForgejoApiBaseUrl(), preset, stateFilter)
            ProviderType.LOCAL -> emptyList()
        }
        reconcileMyIssues(preset, viewerLogin, stateFilter, fetched)
    }

    suspend fun getIssueOrPullDetail(
        owner: String,
        repo: String,
        number: Int,
        forceRefresh: Boolean = false
    ): Result<IssueOrPullDetail> = cachedFetch(
        cache = issueDetailCache,
        cacheKey = issuePullKey(owner, repo, number),
        flightNamespace = "issueDetail",
        forceRefresh = forceRefresh
    ) {
        when (activeProviderType()) {
            ProviderType.GITHUB -> graphQlService.fetchIssueOrPullDetail(owner, repo, number)
            ProviderType.FORGEJO_GITEA -> forgejoService.fetchIssueOrPullDetail(activeForgejoApiBaseUrl(), owner, repo, number)
            ProviderType.LOCAL -> throw GitHubApiException(501, "Not supported in local mode", isSyntheticStatus = true)
        }
    }

    suspend fun getPullFiles(
        owner: String,
        repo: String,
        number: Int,
        forceRefresh: Boolean = false
    ): Result<List<PullFileChange>> = cachedFetch(
        cache = pullFilesCache,
        cacheKey = issuePullKey(owner, repo, number),
        flightNamespace = "pullFiles",
        forceRefresh = forceRefresh
    ) {
        when (activeProviderType()) {
            ProviderType.GITHUB -> restService.fetchPullFiles(owner, repo, number)
            ProviderType.FORGEJO_GITEA -> forgejoService.fetchPullFiles(activeForgejoApiBaseUrl(), owner, repo, number)
            ProviderType.LOCAL -> emptyList()
        }
    }

    suspend fun getPullReviewSyncState(
        owner: String,
        repo: String,
        number: Int,
        forceRefresh: Boolean = false
    ): Result<PullReviewSyncState> = cachedFetch(
        cache = pullReviewSyncCache,
        cacheKey = issuePullKey(owner, repo, number),
        flightNamespace = "pullReviewSync",
        forceRefresh = forceRefresh
    ) {
        when (activeProviderType()) {
            ProviderType.GITHUB -> graphQlService.fetchPullReviewSyncState(owner, repo, number)
            ProviderType.FORGEJO_GITEA, ProviderType.LOCAL -> PullReviewSyncState()
        }
    }

    suspend fun setPullFileViewed(
        owner: String,
        repo: String,
        number: Int,
        pullRequestId: String,
        path: String,
        viewed: Boolean
    ): Result<Unit> = runMutationCancellable {
        if (viewed) {
            graphQlService.markFileAsViewed(pullRequestId, path)
        } else {
            graphQlService.unmarkFileAsViewed(pullRequestId, path)
        }
        val key = issuePullKey(owner, repo, number)
        // Atomically bump the cache version and store the optimistic viewed state so an older
        // in-flight sync fetch cannot overwrite it with a pre-mutation snapshot.
        pullReviewSyncCache.invalidateAndUpdate(key) { cached ->
            val updatedStates = cached.viewedStates.toMutableMap().apply {
                put(path, if (viewed) FileViewedState.VIEWED else FileViewedState.UNVIEWED)
            }
            cached.copy(viewedStates = updatedStates)
        }
    }

    suspend fun addPendingReviewComment(
        owner: String,
        repo: String,
        number: Int,
        pullRequestId: String,
        commitOid: String?,
        existingPendingReviewId: String?,
        path: String,
        body: String,
        line: Int? = null,
        side: String = "RIGHT",
        startLine: Int? = null,
        startSide: String? = null
    ): Result<PullReviewComment> = runMutationCancellable {
        val reviewId = if (!existingPendingReviewId.isNullOrBlank()) {
            existingPendingReviewId
        } else {
            try {
                graphQlService.createPendingPullReview(pullRequestId, commitOid).id
            } catch (e: GitHubApiException) {
                // If a pending review already exists on the server (created on web), pick it up.
                val fresh = graphQlService.fetchPullReviewSyncState(owner, repo, number)
                fresh.pendingReview?.id ?: throw e
            }
        }
        val added = graphQlService.addPendingReviewThread(
            pullRequestReviewId = reviewId,
            path = path,
            body = body,
            line = line,
            side = side,
            startLine = startLine,
            startSide = startSide
        )
        pullReviewSyncCache.invalidate(issuePullKey(owner, repo, number))
        added
    }

    suspend fun updatePendingReviewComment(
        owner: String,
        repo: String,
        number: Int,
        commentId: String,
        body: String
    ): Result<Unit> = runMutationCancellable {
        graphQlService.updatePullRequestReviewComment(commentId, body)
        pullReviewSyncCache.invalidate(issuePullKey(owner, repo, number))
    }

    suspend fun deletePendingReviewComment(
        owner: String,
        repo: String,
        number: Int,
        commentId: String
    ): Result<Unit> = runMutationCancellable {
        graphQlService.deletePullRequestReviewComment(commentId)
        pullReviewSyncCache.invalidate(issuePullKey(owner, repo, number))
    }

    suspend fun discardPendingPullReview(
        owner: String,
        repo: String,
        number: Int,
        pendingReviewId: String
    ): Result<Unit> = runMutationCancellable {
        graphQlService.deletePullRequestReview(pendingReviewId)
        pullReviewSyncCache.invalidate(issuePullKey(owner, repo, number))
    }

    suspend fun replyToPullReviewThread(
        owner: String,
        repo: String,
        number: Int,
        threadId: String,
        body: String
    ): Result<PullReviewComment> = runMutationCancellable {
        val comment = when (activeProviderType()) {
            ProviderType.GITHUB -> graphQlService.addPullRequestReviewThreadReply(threadId, body)
            ProviderType.FORGEJO_GITEA, ProviderType.LOCAL ->
                throw GitHubApiException(501, "Review thread replies are not supported for this provider", isSyntheticStatus = true)
        }
        pullReviewSyncCache.invalidate(issuePullKey(owner, repo, number))
        comment
    }

    suspend fun resolvePullReviewThread(
        owner: String,
        repo: String,
        number: Int,
        threadId: String
    ): Result<PullReviewThreadResolution> = runMutationCancellable {
        val resolution = when (activeProviderType()) {
            ProviderType.GITHUB -> graphQlService.resolveReviewThread(threadId)
            ProviderType.FORGEJO_GITEA, ProviderType.LOCAL ->
                throw GitHubApiException(501, "Review thread resolution is not supported for this provider", isSyntheticStatus = true)
        }
        pullReviewSyncCache.invalidate(issuePullKey(owner, repo, number))
        resolution
    }

    suspend fun unresolvePullReviewThread(
        owner: String,
        repo: String,
        number: Int,
        threadId: String
    ): Result<PullReviewThreadResolution> = runMutationCancellable {
        val resolution = when (activeProviderType()) {
            ProviderType.GITHUB -> graphQlService.unresolveReviewThread(threadId)
            ProviderType.FORGEJO_GITEA, ProviderType.LOCAL ->
                throw GitHubApiException(501, "Review thread resolution is not supported for this provider", isSyntheticStatus = true)
        }
        pullReviewSyncCache.invalidate(issuePullKey(owner, repo, number))
        resolution
    }

    suspend fun prefetchIssueOrPull(owner: String, repo: String, number: Int) {
        val detail = getIssueOrPullDetail(owner, repo, number, forceRefresh = false).getOrNull() ?: return
        if (
            detail.kind == IssueOrPullKind.PULL_REQUEST &&
            detail.changedFilesCount <= PREFETCH_PULL_FILES_MAX_COUNT &&
            peekPullFiles(owner, repo, number) == null
        ) {
            getPullFiles(owner, repo, number, forceRefresh = false)
        }
    }

    suspend fun postComment(
        owner: String,
        repo: String,
        number: Int,
        body: String
    ): Result<Unit> = runMutationCancellable {
        when (activeProviderType()) {
            ProviderType.GITHUB -> restService.postComment(owner, repo, number, body)
            ProviderType.FORGEJO_GITEA -> forgejoService.postComment(activeForgejoApiBaseUrl(), owner, repo, number, body)
            ProviderType.LOCAL -> Unit
        }
        issueDetailCache.invalidate(issuePullKey(owner, repo, number))
    }

    suspend fun setIssueOrPullState(
        owner: String,
        repo: String,
        number: Int,
        open: Boolean
    ): Result<Unit> = runMutationCancellable {
        when (activeProviderType()) {
            ProviderType.GITHUB -> restService.setIssueOrPullState(owner, repo, number, open)
            ProviderType.FORGEJO_GITEA -> forgejoService.setIssueOrPullState(activeForgejoApiBaseUrl(), owner, repo, number, open)
            ProviderType.LOCAL -> Unit
        }
        val nextState = if (open) IssueOrPullState.OPEN else IssueOrPullState.CLOSED
        recordIssueStateTransition(owner, repo, number, nextState)
        issueDetailCache.invalidate(issuePullKey(owner, repo, number))
    }

    suspend fun createIssue(
        owner: String,
        repo: String,
        title: String,
        body: String,
        labels: List<String> = emptyList()
    ): Result<Int> = runMutationCancellable {
        val number = when (activeProviderType()) {
            ProviderType.GITHUB -> restService.createIssue(owner, repo, title, body, labels)
            ProviderType.FORGEJO_GITEA -> forgejoService.createIssue(activeForgejoApiBaseUrl(), owner, repo, title, body)
            ProviderType.LOCAL -> throw GitHubApiException(501, "Not supported in local mode", isSyntheticStatus = true)
        }
        number.also {
            val key = repoKey(owner, repo)
            myIssuesCache.clear()
            repoIssuesCache.invalidateWhere { it.owner == key.owner && it.repo == key.repo && !it.pullRequests }
            repoDetailCache.invalidate(key)
            _issueStateRevision.value += 1L
        }
    }

    suspend fun submitPullReview(
        owner: String,
        repo: String,
        number: Int,
        event: ReviewEvent,
        body: String,
        pendingReviewId: String? = null
    ): Result<Unit> = runMutationCancellable {
        when (activeProviderType()) {
            ProviderType.GITHUB -> {
                if (!pendingReviewId.isNullOrBlank()) {
                    graphQlService.submitPullRequestReview(pendingReviewId, event, body)
                } else {
                    restService.submitPullReview(owner, repo, number, event, body)
                }
            }
            ProviderType.FORGEJO_GITEA -> forgejoService.submitPullReview(activeForgejoApiBaseUrl(), owner, repo, number, event, body)
            ProviderType.LOCAL -> Unit
        }
        pullReviewSyncCache.invalidate(issuePullKey(owner, repo, number))
        issueDetailCache.invalidate(issuePullKey(owner, repo, number))
        myIssuesCache.clear()
    }

    suspend fun mergePullRequest(
        owner: String,
        repo: String,
        number: Int,
        method: MergeMethod,
        commitTitle: String? = null
    ): Result<Unit> = runMutationCancellable {
        when (activeProviderType()) {
            ProviderType.GITHUB -> restService.mergePullRequest(owner, repo, number, method, commitTitle)
            ProviderType.FORGEJO_GITEA -> forgejoService.mergePullRequest(activeForgejoApiBaseUrl(), owner, repo, number, method, commitTitle)
            ProviderType.LOCAL -> Unit
        }
        recordIssueStateTransition(owner, repo, number, IssueOrPullState.MERGED)
        issueDetailCache.invalidate(issuePullKey(owner, repo, number))
    }

    suspend fun getViewerRepositories(forceRefresh: Boolean = false): Result<List<RepoSummary>> =
        cachedFetch(
            cache = viewerReposCache,
            cacheKey = "MY",
            flightNamespace = "viewerRepos",
            forceRefresh = forceRefresh,
            onCached = { persistToDiskAsync("viewer_repos", "MY", it) }
        ) {
            when (activeProviderType()) {
                ProviderType.GITHUB -> try {
                    graphQlService.fetchViewerRepositories()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    restService.fetchViewerRepositoriesRest()
                }
                ProviderType.FORGEJO_GITEA -> forgejoService.fetchViewerRepositories(activeForgejoApiBaseUrl())
                ProviderType.LOCAL -> emptyList()
            }
        }

    fun hasMoreStarredRepositories(): Boolean = viewerStarredPagination.hasMore

    fun hasMoreUserStarredRepositories(login: String): Boolean =
        userStarredHasNextPages[login] == true && !userStarredNextCursors[login].isNullOrBlank()

    private suspend fun resetViewerStarredPaginationLocked() {
        viewerStarredEpoch += 1L
        viewerStarredRefreshToken += 1L
        viewerStarredRefreshInFlight = false
        viewerStarredAppendToken += 1L
        viewerStarredAppendInFlight = false
        viewerStarredPagination = ViewerStarredPagination()
    }

    private suspend fun beginViewerStarredRefresh(): ViewerStarredRefreshTicket =
        viewerStarredMutex.withLock {
            viewerStarredRefreshToken += 1L
            viewerStarredRefreshInFlight = true
            viewerStarredEpoch += 1L
            // Any in-flight append is stale for the new epoch; don't block new appends after this refresh.
            viewerStarredAppendToken += 1L
            viewerStarredAppendInFlight = false
            ViewerStarredRefreshTicket(viewerStarredRefreshToken, viewerStarredEpoch)
        }

    private suspend fun applyViewerStarredFirstPage(
        ticket: ViewerStarredRefreshTicket,
        page: RepoPage,
        usedRest: Boolean,
        generation: Long
    ): Boolean = viewerStarredMutex.withLock {
        if (
            ticket.token != viewerStarredRefreshToken ||
            ticket.epoch != viewerStarredEpoch ||
            generation != cacheGeneration
        ) {
            return@withLock false
        }
        viewerStarredEpoch += 1L
        viewerStarredPagination = ViewerStarredPagination(
            nextCursor = page.nextCursor,
            hasNextPage = page.hasNextPage,
            usedRest = usedRest
        )
        viewerStarredRefreshInFlight = false
        viewerReposCache.put("STARRED", page.items)
        true
    }

    private suspend fun failViewerStarredRefresh(ticket: ViewerStarredRefreshTicket) {
        // Must complete even when the coroutine is already cancelled and the mutex is contended.
        withContext(NonCancellable) {
            viewerStarredMutex.withLock {
                if (ticket.token == viewerStarredRefreshToken) {
                    viewerStarredRefreshInFlight = false
                }
            }
        }
    }

    suspend fun getStarredRepositories(forceRefresh: Boolean = false): Result<List<RepoSummary>> {
        if (!forceRefresh) {
            viewerReposCache.peekIfFresh("STARRED")?.let { return Result.success(it) }
        }
        val load: suspend () -> Result<List<RepoSummary>> = load@{
            val generation = cacheGeneration
            val ticket = beginViewerStarredRefresh()
            try {
                val (page, usedRest) = when (activeProviderType()) {
                    ProviderType.GITHUB -> try {
                        graphQlService.fetchStarredRepositoriesPage(after = null) to false
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        restService.fetchStarredRepositoriesRestPage(pageUrl = null) to true
                    }
                    ProviderType.FORGEJO_GITEA -> {
                        forgejoService.fetchStarredRepositoriesPage(activeForgejoApiBaseUrl(), page = 1) to false
                    }
                    ProviderType.LOCAL -> RepoPage(emptyList()) to false
                }
                if (!applyViewerStarredFirstPage(ticket, page, usedRest, generation)) {
                    return@load Result.success(viewerReposCache.peek("STARRED").orEmpty())
                }
                persistToDiskAsync("viewer_repos", "STARRED", page.items)
                Result.success(page.items)
            } catch (e: CancellationException) {
                failViewerStarredRefresh(ticket)
                throw e
            } catch (e: Throwable) {
                failViewerStarredRefresh(ticket)
                coroutineContext.ensureActive()
                Result.failure(e)
            }
        }
        return if (forceRefresh) {
            load()
        } else {
            singleFlight.run(FlightKey("viewerRepos", "STARRED"), load)
        }
    }

    suspend fun loadMoreStarredRepositories(): Result<List<RepoSummary>> {
        val ticket = viewerStarredMutex.withLock {
            if (viewerStarredRefreshInFlight || viewerStarredAppendInFlight) return@withLock null
            val pagination = viewerStarredPagination
            val cursor = pagination.nextCursor
            if (!pagination.hasNextPage || cursor.isNullOrBlank()) return@withLock null
            viewerStarredAppendToken += 1L
            viewerStarredAppendInFlight = true
            ViewerStarredAppendTicket(
                token = viewerStarredAppendToken,
                epoch = viewerStarredEpoch,
                refreshToken = viewerStarredRefreshToken,
                cursor = cursor,
                usedRest = pagination.usedRest
            )
        } ?: return Result.success(viewerReposCache.peek("STARRED").orEmpty())
        val generation = cacheGeneration
        return try {
            val page = when (activeProviderType()) {
                ProviderType.GITHUB -> if (ticket.usedRest) {
                    restService.fetchStarredRepositoriesRestPage(pageUrl = ticket.cursor)
                } else {
                    graphQlService.fetchStarredRepositoriesPage(after = ticket.cursor)
                }
                ProviderType.FORGEJO_GITEA -> {
                    val pageNum = ticket.cursor.toIntOrNull()
                        ?: return Result.success(viewerReposCache.peek("STARRED").orEmpty())
                    forgejoService.fetchStarredRepositoriesPage(activeForgejoApiBaseUrl(), page = pageNum)
                }
                ProviderType.LOCAL -> RepoPage(emptyList())
            }
            val merged = viewerStarredMutex.withLock {
                if (
                    ticket.token != viewerStarredAppendToken ||
                    ticket.epoch != viewerStarredEpoch ||
                    ticket.refreshToken != viewerStarredRefreshToken ||
                    viewerStarredRefreshInFlight ||
                    generation != cacheGeneration
                ) {
                    null
                } else {
                    val existing = viewerReposCache.peek("STARRED").orEmpty()
                    val merged = mergeUniqueRepos(existing, page.items)
                    val nextCursor = if (page.nextCursor == ticket.cursor) null else page.nextCursor
                    viewerStarredPagination = ViewerStarredPagination(
                        nextCursor = nextCursor,
                        hasNextPage = page.hasNextPage && nextCursor != null,
                        usedRest = ticket.usedRest
                    )
                    viewerReposCache.put("STARRED", merged)
                    merged
                }
            } ?: return Result.success(viewerReposCache.peek("STARRED").orEmpty())
            persistToDiskAsync("viewer_repos", "STARRED", merged)
            Result.success(merged)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            coroutineContext.ensureActive()
            Result.failure(e)
        } finally {
            withContext(NonCancellable) {
                viewerStarredMutex.withLock {
                    if (ticket.token == viewerStarredAppendToken) {
                        viewerStarredAppendInFlight = false
                    }
                }
            }
        }
    }

    suspend fun getViewerStarLists(forceRefresh: Boolean = false): Result<List<StarListSummary>> =
        cachedFetch(
            cache = viewerStarListsCache,
            cacheKey = VIEWER_STAR_LISTS_CACHE_KEY,
            flightNamespace = "viewerStarLists",
            forceRefresh = forceRefresh
        ) {
            when (activeProviderType()) {
                ProviderType.GITHUB -> graphQlService.fetchViewerStarLists()
                ProviderType.FORGEJO_GITEA, ProviderType.LOCAL -> emptyList()
            }
        }

    suspend fun getStarListRepositories(
        listId: String,
        forceRefresh: Boolean = false
    ): Result<List<RepoSummary>> {
        val normalizedListId = listId.trim()
        if (normalizedListId.isEmpty()) return Result.success(emptyList())
        return cachedFetch(
            cache = starListReposCache,
            cacheKey = normalizedListId,
            flightNamespace = "starListRepos",
            forceRefresh = forceRefresh
        ) {
            when (activeProviderType()) {
                ProviderType.GITHUB -> graphQlService.fetchStarListRepositories(normalizedListId)
                ProviderType.FORGEJO_GITEA, ProviderType.LOCAL -> emptyList()
            }
        }
    }

    suspend fun searchRepositories(query: String, forceRefresh: Boolean = false): Result<List<RepoSummary>> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return Result.success(emptyList())
        return cachedFetch(
            cache = searchReposCache,
            cacheKey = trimmed,
            flightNamespace = "searchRepos",
            forceRefresh = forceRefresh
        ) {
            when (activeProviderType()) {
                ProviderType.GITHUB -> try {
                    graphQlService.searchRepositories(trimmed)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    restService.searchRepositoriesRest(trimmed)
                }
                ProviderType.FORGEJO_GITEA -> forgejoService.searchRepositories(activeForgejoApiBaseUrl(), trimmed)
                ProviderType.LOCAL -> emptyList()
            }
        }
    }

    suspend fun getRepoDetail(
        owner: String,
        repo: String,
        forceRefresh: Boolean = false
    ): Result<RepoDetail> = cachedFetch(
        cache = repoDetailCache,
        cacheKey = repoKey(owner, repo),
        flightNamespace = "repoDetail",
        forceRefresh = forceRefresh
    ) {
        when (activeProviderType()) {
            ProviderType.GITHUB -> coroutineScope {
                val detailDeferred = async { graphQlService.fetchRepoDetail(owner, repo) }
                val branchesDeferred = async { runCatchingCancellable { restService.fetchBranches(owner, repo) }.getOrDefault(emptyList()) }
                detailDeferred.await().copy(branches = branchesDeferred.await())
            }
            ProviderType.FORGEJO_GITEA -> forgejoService.fetchRepoDetail(activeForgejoApiBaseUrl(), owner, repo)
            ProviderType.LOCAL -> throw GitHubApiException(501, "Not supported in local mode", isSyntheticStatus = true)
        }
    }

    suspend fun getRepoIssuesOrPulls(
        owner: String,
        repo: String,
        pullRequests: Boolean,
        stateFilter: IssueStateFilter = IssueStateFilter.OPEN,
        forceRefresh: Boolean = false
    ): Result<List<IssueOrPullSummary>> = cachedFetch(
        cache = repoIssuesCache,
        cacheKey = repoIssuesKey(owner, repo, pullRequests, stateFilter),
        flightNamespace = "repoIssues",
        forceRefresh = forceRefresh
    ) {
        val fetched = when (activeProviderType()) {
            ProviderType.GITHUB -> graphQlService.fetchRepoIssuesAndPulls(owner, repo, pullRequests, stateFilter)
            ProviderType.FORGEJO_GITEA -> forgejoService.fetchRepoIssuesOrPulls(
                activeForgejoApiBaseUrl(),
                owner,
                repo,
                pullRequests,
                stateFilter
            )
            ProviderType.LOCAL -> emptyList()
        }
        reconcileRepoIssues(owner, repo, pullRequests, stateFilter, fetched)
    }

    suspend fun getBranches(owner: String, repo: String): Result<List<BranchRef>> = runCatchingCancellable {
        when (activeProviderType()) {
            ProviderType.GITHUB -> restService.fetchBranches(owner, repo)
            ProviderType.FORGEJO_GITEA -> forgejoService.fetchBranches(activeForgejoApiBaseUrl(), owner, repo)
            ProviderType.LOCAL -> emptyList()
        }
    }

    suspend fun getDirectoryContents(
        owner: String,
        repo: String,
        path: String = "",
        ref: String? = null,
        forceRefresh: Boolean = false
    ): Result<List<TreeEntry>> = cachedFetch(
        cache = dirCache,
        cacheKey = repoPathKey(owner, repo, path, ref),
        flightNamespace = "dir",
        forceRefresh = forceRefresh
    ) {
        when (activeProviderType()) {
            ProviderType.GITHUB -> restService.fetchDirectoryContents(owner, repo, path, ref)
            ProviderType.FORGEJO_GITEA -> forgejoService.fetchDirectoryContents(activeForgejoApiBaseUrl(), owner, repo, path, ref)
            ProviderType.LOCAL -> emptyList()
        }
    }

    suspend fun getFileContent(
        owner: String,
        repo: String,
        path: String,
        ref: String? = null,
        forceRefresh: Boolean = false
    ): Result<FileContent> = cachedFetch(
        cache = fileCache,
        cacheKey = repoPathKey(owner, repo, path, ref),
        flightNamespace = "file",
        forceRefresh = forceRefresh
    ) {
        when (activeProviderType()) {
            ProviderType.GITHUB -> restService.fetchFileContent(owner, repo, path, ref)
            ProviderType.FORGEJO_GITEA -> forgejoService.fetchFileContent(activeForgejoApiBaseUrl(), owner, repo, path, ref)
            ProviderType.LOCAL -> throw GitHubApiException(501, "Not supported in local mode", isSyntheticStatus = true)
        }
    }

    suspend fun getReadme(
        owner: String,
        repo: String,
        ref: String? = null,
        forceRefresh: Boolean = false
    ): Result<String?> = cachedFetch(
        cache = readmeCache,
        cacheKey = repoPathKey(owner, repo, "", ref),
        flightNamespace = "readme",
        forceRefresh = forceRefresh
    ) {
        when (activeProviderType()) {
            ProviderType.GITHUB -> restService.fetchReadme(owner, repo, ref)
            ProviderType.FORGEJO_GITEA -> forgejoService.fetchReadme(activeForgejoApiBaseUrl(), owner, repo, ref)
            ProviderType.LOCAL -> null
        }
    }

    suspend fun upsertRepoFile(
        owner: String,
        repo: String,
        path: String,
        content: String,
        message: String,
        branch: String? = null,
        existingSha: String? = null
    ): Result<String> = runMutationCancellable {
        val sha = when (activeProviderType()) {
            ProviderType.GITHUB -> restService.upsertRepoFile(owner, repo, path, content, message, branch, existingSha)
            ProviderType.FORGEJO_GITEA -> forgejoService.upsertRepoFile(activeForgejoApiBaseUrl(), owner, repo, path, content, message, branch, existingSha)
            ProviderType.LOCAL -> ""
        }
        sha.also { invalidateRepoTreeCaches(owner, repo) }
    }

    /**
     * Uploads an image or video through GitHub's native user-attachments storage.
     *
     * Runs as a non-cancellable mutation so a completed upload is not lost when the editor closes,
     * but a success is never delivered to a caller that has already navigated away.
     */
    suspend fun uploadAttachment(
        targetOwner: String,
        targetRepo: String,
        fileName: String,
        bytes: ByteArray
    ): Result<UploadedAttachment> = runMutationCancellable {
        restService.uploadAttachment(
            targetOwner = targetOwner,
            targetRepo = targetRepo,
            fileName = fileName,
            bytes = bytes
        )
    }

    suspend fun deleteRepoFile(
        owner: String,
        repo: String,
        path: String,
        sha: String,
        message: String,
        branch: String? = null
    ): Result<String> = runMutationCancellable {
        val resultSha = when (activeProviderType()) {
            ProviderType.GITHUB -> restService.deleteRepoFile(owner, repo, path, sha, message, branch)
            ProviderType.FORGEJO_GITEA -> forgejoService.deleteRepoFile(activeForgejoApiBaseUrl(), owner, repo, path, sha, message, branch)
            ProviderType.LOCAL -> ""
        }
        resultSha.also { invalidateRepoTreeCaches(owner, repo) }
    }

    private suspend fun invalidateRepoTreeCaches(owner: String, repo: String) {
        val key = repoKey(owner, repo)
        dirCache.invalidateWhere { it.owner == key.owner && it.repo == key.repo }
        fileCache.invalidateWhere { it.owner == key.owner && it.repo == key.repo }
        readmeCache.invalidateWhere { it.owner == key.owner && it.repo == key.repo }
        commitsCache.invalidateWhere { it.owner == key.owner && it.repo == key.repo }
        compareCache.invalidateWhere { it.owner == key.owner && it.repo == key.repo }
        repoDetailCache.invalidate(key)
    }

    suspend fun setStarred(owner: String, repo: String, starred: Boolean): Result<Unit> = runMutationCancellable {
        when (activeProviderType()) {
            ProviderType.GITHUB -> restService.setStarred(owner, repo, starred)
            ProviderType.FORGEJO_GITEA -> forgejoService.setStarred(activeForgejoApiBaseUrl(), owner, repo, starred)
            ProviderType.LOCAL -> Unit
        }
        repoDetailCache.invalidate(repoKey(owner, repo))
        viewerStarredMutex.withLock {
            viewerReposCache.invalidate("STARRED")
            resetViewerStarredPaginationLocked()
        }
        viewerReposCache.invalidate("MY")
        viewerStarListsCache.clear()
        starListReposCache.clear()
        searchReposCache.clear()
        trendingReposCache.clear()
    }

    suspend fun getContributionCalendar(
        login: String,
        forceRefresh: Boolean = false
    ): Result<ContributionCalendar> = cachedFetch(
        cache = contributionCache,
        cacheKey = login,
        flightNamespace = "calendar",
        forceRefresh = forceRefresh,
        onCached = { persistToDiskAsync("calendar", login.lowercase(), it) }
    ) {
        when (activeProviderType()) {
            ProviderType.GITHUB -> graphQlService.fetchContributionCalendar(login)
            ProviderType.FORGEJO_GITEA -> forgejoService.fetchContributionCalendar(activeForgejoApiBaseUrl(), login)
            ProviderType.LOCAL -> ContributionCalendar(0, emptyList())
        }
    }

    suspend fun getReceivedEvents(
        login: String,
        forceRefresh: Boolean = false
    ): Result<List<ActivityEvent>> = cachedFetch(
        cache = receivedEventsCache,
        cacheKey = login,
        flightNamespace = "receivedEvents",
        forceRefresh = forceRefresh,
        onCached = { persistToDiskAsync("received_events", login.lowercase(), it) }
    ) {
        when (activeProviderType()) {
            ProviderType.GITHUB -> restService.fetchReceivedEvents(login)
            ProviderType.FORGEJO_GITEA -> forgejoService.fetchUserActivityEvents(activeForgejoApiBaseUrl(), login)
            ProviderType.LOCAL -> emptyList()
        }
    }

    suspend fun getUserEvents(
        login: String,
        forceRefresh: Boolean = false
    ): Result<List<ActivityEvent>> = cachedFetch(
        cache = userEventsCache,
        cacheKey = login,
        flightNamespace = "userEvents",
        forceRefresh = forceRefresh,
        onCached = { persistToDiskAsync("user_events", login.lowercase(), it) }
    ) {
        when (activeProviderType()) {
            ProviderType.GITHUB -> restService.fetchUserEvents(login)
            ProviderType.FORGEJO_GITEA -> forgejoService.fetchUserActivityEvents(activeForgejoApiBaseUrl(), login)
            ProviderType.LOCAL -> emptyList()
        }
    }

    /**
     * Loads the API profile only. Public profile HTML (achievements and Highlights badges) is loaded
     * separately by [loadUserProfileAchievements] so rendering, repo loading and warm-up never wait on
     * github.com HTML when it is slow or unreachable.
     */
    suspend fun getUserProfile(
        login: String,
        forceRefresh: Boolean = false
    ): Result<UserProfile> {
        val cleanLogin = login.trim().removePrefix("@")
        val cacheKey = normalizeUserLogin(login)
        val result = cachedFetch(
            cache = userProfileCache,
            cacheKey = cacheKey,
            flightNamespace = "userProfile",
            forceRefresh = forceRefresh
        ) {
            when (activeProviderType()) {
                ProviderType.GITHUB -> fetchGitHubProfile(cleanLogin)
                ProviderType.FORGEJO_GITEA -> forgejoService.fetchUserProfile(activeForgejoApiBaseUrl(), cleanLogin)
                ProviderType.LOCAL -> UserProfile(login = cleanLogin)
            }
        }
        return result.map { mergeProfileAchievements(it, cacheKey) }
    }

    private suspend fun fetchGitHubProfile(cleanLogin: String): UserProfile = try {
        graphQlService.fetchUserProfile(cleanLogin)
    } catch (e: CancellationException) {
        throw e
    } catch (e: GitHubApiException) {
        // GraphQL already resolved the login as neither a user nor an organization; REST would 404 too.
        if (e.isSyntheticStatus && e.statusCode == 404) throw e
        restService.fetchUserProfileRest(cleanLogin)
    } catch (_: Exception) {
        restService.fetchUserProfileRest(cleanLogin)
    }

    /**
     * Loads the public profile HTML extras (sidebar achievements and Highlights badges) for [login].
     * Decoupled from [getUserProfile]: only a successful HTML response is cached (transient failures are
     * retried on the next call), concurrent callers share one request, and organization profiles never
     * trigger an HTML request.
     */
    suspend fun loadUserProfileAchievements(
        login: String,
        forceRefresh: Boolean = false
    ): Result<UserProfile> {
        val cleanLogin = login.trim().removePrefix("@")
        val cacheKey = normalizeUserLogin(login)
        return runCatchingCancellable {
            when (activeProviderType()) {
                ProviderType.GITHUB -> {
                    val base = userProfileCache.peek(cacheKey)
                        ?: getUserProfile(cleanLogin).getOrThrow()
                    if (base.isOrganization) {
                        base
                    } else {
                        val fresh = if (forceRefresh) null else profileAchievementsCache.peekIfFresh(cacheKey)
                        val extras = fresh
                            ?: fetchProfileAchievementsCached(cleanLogin, cacheKey)
                            ?: profileAchievementsCache.peek(cacheKey)
                            ?: throw IllegalStateException("Failed to load profile achievements for @$cleanLogin")
                        base.copy(achievements = extras.achievements, highlightBadges = extras.highlights)
                    }
                }
                else -> getUserProfile(cleanLogin, forceRefresh = forceRefresh).getOrThrow()
            }
        }
    }

    private suspend fun fetchProfileAchievementsCached(cleanLogin: String, cacheKey: String): ParsedProfileHtml? {
        val generation = cacheGeneration
        val result = singleFlight.run(FlightKey("profileAchievements", cacheKey)) {
            runCatchingCancellable {
                val html = fetchProfileAchievementsHtml(httpClient, cleanLogin, profileAchievementsTimeoutMs)
                    ?: return@runCatchingCancellable null
                parseProfileHtmlOffMain(html)
            }
        }
        val parsed = result.getOrNull() ?: return null
        if (generation == cacheGeneration) {
            profileAchievementsCache.put(cacheKey, parsed)
        }
        return parsed
    }

    suspend fun setFollowingUser(login: String, follow: Boolean): Result<Unit> = runMutationCancellable {
        val cleanLogin = login.trim().removePrefix("@")
        when (activeProviderType()) {
            ProviderType.GITHUB -> restService.setFollowingUser(cleanLogin, follow)
            ProviderType.FORGEJO_GITEA -> forgejoService.setFollowingUser(activeForgejoApiBaseUrl(), cleanLogin, follow)
            ProviderType.LOCAL -> Unit
        }
        userProfileCache.invalidate(normalizeUserLogin(login))
        profileCache.clear()
    }

    suspend fun getUserRepositories(
        login: String,
        isOrganization: Boolean = false,
        forceRefresh: Boolean = false
    ): Result<List<RepoSummary>> = cachedFetch(
        cache = userReposCache,
        cacheKey = login,
        flightNamespace = "userRepos",
        forceRefresh = forceRefresh
    ) {
        when (activeProviderType()) {
            ProviderType.GITHUB -> restService.fetchUserRepositories(login, isOrganization = isOrganization)
            ProviderType.FORGEJO_GITEA -> forgejoService.fetchUserRepositories(activeForgejoApiBaseUrl(), login, isOrganization)
            ProviderType.LOCAL -> emptyList()
        }
    }

    suspend fun getUserStarredRepositories(
        login: String,
        forceRefresh: Boolean = false
    ): Result<List<RepoSummary>> = cachedFetch(
        cache = userStarredCache,
        cacheKey = login,
        flightNamespace = "userStarred",
        forceRefresh = forceRefresh
    ) {
        when (activeProviderType()) {
            ProviderType.GITHUB -> {
                val page = restService.fetchUserStarredRepositoriesPage(login, pageUrl = null)
                userStarredNextCursors[login] = page.nextCursor
                userStarredHasNextPages[login] = page.hasNextPage
                page.items
            }
            ProviderType.FORGEJO_GITEA -> {
                val page = forgejoService.fetchUserStarredRepositoriesPage(activeForgejoApiBaseUrl(), login, page = 1)
                userStarredNextCursors[login] = page.nextCursor
                userStarredHasNextPages[login] = page.hasNextPage
                page.items
            }
            ProviderType.LOCAL -> {
                userStarredNextCursors.remove(login)
                userStarredHasNextPages.remove(login)
                emptyList()
            }
        }
    }

    suspend fun loadMoreUserStarredRepositories(login: String): Result<List<RepoSummary>> {
        val cursor = userStarredNextCursors[login]
        if (userStarredHasNextPages[login] != true || cursor.isNullOrBlank()) {
            return Result.success(userStarredCache.peek(login).orEmpty())
        }
        val generation = cacheGeneration
        return try {
            val page = when (activeProviderType()) {
                ProviderType.GITHUB -> restService.fetchUserStarredRepositoriesPage(login, pageUrl = cursor)
                ProviderType.FORGEJO_GITEA -> {
                    val pageNum = cursor.toIntOrNull() ?: return Result.success(userStarredCache.peek(login).orEmpty())
                    forgejoService.fetchUserStarredRepositoriesPage(activeForgejoApiBaseUrl(), login, page = pageNum)
                }
                ProviderType.LOCAL -> RepoPage(emptyList())
            }
            if (generation != cacheGeneration) {
                return Result.success(userStarredCache.peek(login).orEmpty())
            }
            val existing = userStarredCache.peek(login).orEmpty()
            val merged = mergeUniqueRepos(existing, page.items)
            val nextCursor = if (page.nextCursor == cursor) null else page.nextCursor
            userStarredNextCursors[login] = nextCursor
            userStarredHasNextPages[login] = page.hasNextPage && nextCursor != null
            userStarredCache.put(login, merged)
            Result.success(merged)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun mergeUniqueRepos(existing: List<RepoSummary>, incoming: List<RepoSummary>): List<RepoSummary> {
        if (incoming.isEmpty()) return existing
        val seen = existing.mapTo(HashSet(existing.size + incoming.size)) {
            it.fullName.lowercase().ifBlank { it.id }
        }
        val out = ArrayList<RepoSummary>(existing.size + incoming.size)
        out.addAll(existing)
        for (repo in incoming) {
            val key = repo.fullName.lowercase().ifBlank { repo.id }
            if (seen.add(key)) out.add(repo)
        }
        return out
    }

    suspend fun getUserOrganizations(
        login: String,
        forceRefresh: Boolean = false
    ): Result<List<OrganizationSummary>> = cachedFetch(
        cache = userOrgsCache,
        cacheKey = login,
        flightNamespace = "userOrgs",
        forceRefresh = forceRefresh
    ) {
        when (activeProviderType()) {
            ProviderType.GITHUB -> graphQlService.fetchUserOrganizations(login)
            ProviderType.FORGEJO_GITEA -> forgejoService.fetchUserOrganizations(activeForgejoApiBaseUrl(), login)
            ProviderType.LOCAL -> emptyList()
        }
    }

    suspend fun getUserFollowers(
        login: String,
        forceRefresh: Boolean = false
    ): Result<List<UserSummary>> = cachedFetch(
        cache = userFollowersCache,
        cacheKey = login,
        flightNamespace = "userFollowers",
        forceRefresh = forceRefresh
    ) {
        when (activeProviderType()) {
            ProviderType.GITHUB -> restService.fetchUserFollowers(login)
            ProviderType.FORGEJO_GITEA -> forgejoService.fetchUserFollowers(activeForgejoApiBaseUrl(), login)
            ProviderType.LOCAL -> emptyList()
        }
    }

    suspend fun getUserFollowing(
        login: String,
        forceRefresh: Boolean = false
    ): Result<List<UserSummary>> = cachedFetch(
        cache = userFollowingCache,
        cacheKey = login,
        flightNamespace = "userFollowing",
        forceRefresh = forceRefresh
    ) {
        when (activeProviderType()) {
            ProviderType.GITHUB -> restService.fetchUserFollowing(login)
            ProviderType.FORGEJO_GITEA -> forgejoService.fetchUserFollowing(activeForgejoApiBaseUrl(), login)
            ProviderType.LOCAL -> emptyList()
        }
    }

    suspend fun searchIssuesAndPullsGlobal(
        query: String,
        forceRefresh: Boolean = false
    ): Result<List<IssueOrPullSummary>> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return Result.success(emptyList())
        return cachedFetch(
            cache = searchIssuesCache,
            cacheKey = trimmed,
            flightNamespace = "searchIssues",
            forceRefresh = forceRefresh
        ) {
            when (activeProviderType()) {
                ProviderType.GITHUB -> restService.searchIssuesAndPullsRest(trimmed)
                ProviderType.FORGEJO_GITEA -> forgejoService.searchIssuesAndPulls(activeForgejoApiBaseUrl(), trimmed)
                ProviderType.LOCAL -> emptyList()
            }
        }
    }

    suspend fun searchCode(
        query: String,
        forceRefresh: Boolean = false
    ): Result<List<CodeSearchHit>> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return Result.success(emptyList())
        return cachedFetch(
            cache = searchCodeCache,
            cacheKey = trimmed,
            flightNamespace = "searchCode",
            forceRefresh = forceRefresh
        ) {
            when (activeProviderType()) {
                ProviderType.GITHUB -> restService.searchCodeRest(trimmed)
                ProviderType.FORGEJO_GITEA, ProviderType.LOCAL -> emptyList()
            }
        }
    }

    suspend fun searchUsers(
        query: String,
        forceRefresh: Boolean = false
    ): Result<List<UserSummary>> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return Result.success(emptyList())
        return cachedFetch(
            cache = searchUsersCache,
            cacheKey = trimmed,
            flightNamespace = "searchUsers",
            forceRefresh = forceRefresh
        ) {
            when (activeProviderType()) {
                ProviderType.GITHUB -> restService.searchUsersRest(trimmed)
                ProviderType.FORGEJO_GITEA -> forgejoService.searchUsers(activeForgejoApiBaseUrl(), trimmed)
                ProviderType.LOCAL -> emptyList()
            }
        }
    }

    fun peekSearchIssuesAndPullsGlobal(query: String): List<IssueOrPullSummary>? =
        searchIssuesCache.peek(query.trim())

    fun peekSearchCode(query: String): List<CodeSearchHit>? =
        searchCodeCache.peek(query.trim())

    fun peekSearchUsers(query: String): List<UserSummary>? =
        searchUsersCache.peek(query.trim())

    fun peekTrendingRepositories(language: String? = null): List<RepoSummary>? =
        trendingReposCache.peek(language?.trim().orEmpty())

    suspend fun getTrendingRepositories(
        language: String? = null,
        forceRefresh: Boolean = false
    ): Result<List<RepoSummary>> {
        val key = language?.trim().orEmpty()
        return cachedFetch(
            cache = trendingReposCache,
            cacheKey = key,
            flightNamespace = "trendingRepos",
            forceRefresh = forceRefresh,
            onCached = {
                if (key.isEmpty()) persistToDiskAsync("trending_repos", "all", it)
            }
        ) {
            when (activeProviderType()) {
                ProviderType.GITHUB -> restService.fetchTrendingRepositories(key.takeIf(String::isNotEmpty))
                ProviderType.FORGEJO_GITEA -> forgejoService.fetchTrendingRepositories(activeForgejoApiBaseUrl(), key.takeIf(String::isNotEmpty))
                ProviderType.LOCAL -> emptyList()
            }
        }
    }

    suspend fun createRepository(
        name: String,
        description: String = "",
        isPrivate: Boolean = false,
        autoInit: Boolean = true
    ): Result<RepoSummary> = runMutationCancellable {
        val created = when (activeProviderType()) {
            ProviderType.GITHUB -> restService.createRepositoryRest(name, description, isPrivate, autoInit)
            ProviderType.FORGEJO_GITEA -> forgejoService.createRepository(activeForgejoApiBaseUrl(), name, description, isPrivate, autoInit)
            ProviderType.LOCAL -> throw GitHubApiException(501, "Not supported in local mode", isSyntheticStatus = true)
        }
        created.also {
            viewerReposCache.invalidate("MY")
            userReposCache.clear()
        }
    }

    suspend fun forkRepository(owner: String, repo: String): Result<RepoSummary> = runMutationCancellable {
        val forked = when (activeProviderType()) {
            ProviderType.GITHUB -> restService.forkRepositoryRest(owner, repo)
            ProviderType.FORGEJO_GITEA -> forgejoService.forkRepository(activeForgejoApiBaseUrl(), owner, repo)
            ProviderType.LOCAL -> throw GitHubApiException(501, "Not supported in local mode", isSyntheticStatus = true)
        }
        forked.also {
            viewerReposCache.invalidate("MY")
            userReposCache.clear()
            repoDetailCache.invalidate(repoKey(owner, repo))
            invalidateRepoTreeCaches(forked.owner, forked.name)
        }
    }

    fun peekRepoSubscription(owner: String, repo: String): Boolean? =
        repoSubscriptionCache.peek(repoKey(owner, repo))

    suspend fun getRepoSubscription(
        owner: String,
        repo: String,
        forceRefresh: Boolean = false
    ): Result<Boolean> {
        val key = repoKey(owner, repo)
        if (!forceRefresh) {
            repoSubscriptionCache.peekIfFresh(key)?.let { return Result.success(it) }
        }
        return runCatchingCancellable {
            when (activeProviderType()) {
                ProviderType.GITHUB -> restService.fetchRepoSubscription(owner, repo)
                ProviderType.FORGEJO_GITEA -> forgejoService.fetchRepoSubscription(activeForgejoApiBaseUrl(), owner, repo)
                ProviderType.LOCAL -> false
            }
        }.onSuccess {
            repoSubscriptionCache.put(key, it)
        }
    }

    suspend fun setRepoSubscription(
        owner: String,
        repo: String,
        subscribed: Boolean
    ): Result<Unit> = runMutationCancellable {
        when (activeProviderType()) {
            ProviderType.GITHUB -> restService.setRepoSubscription(owner, repo, subscribed)
            ProviderType.FORGEJO_GITEA -> forgejoService.setRepoSubscription(activeForgejoApiBaseUrl(), owner, repo, subscribed)
            ProviderType.LOCAL -> Unit
        }
        val key = repoKey(owner, repo)
        repoSubscriptionCache.put(key, subscribed)
        repoDetailCache.invalidate(key)
    }

    suspend fun getRepoStargazers(owner: String, repo: String): Result<List<UserSummary>> = runCatchingCancellable {
        val cleanOwner = owner.trim().ifBlank { repo.substringBefore('/', "").trim() }
        val cleanRepo = repo.substringAfterLast('/').trim()
        try {
            restService.fetchRepoStargazers(cleanOwner, cleanRepo)
        } catch (e: CancellationException) {
            throw e
        } catch (restErr: Throwable) {
            try {
                graphQlService.fetchRepoStargazers(cleanOwner, cleanRepo)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                throw restErr
            }
        }
    }

    suspend fun getRepoForks(
        owner: String,
        repo: String,
        sort: String = "stargazers"
    ): Result<List<RepoSummary>> = runCatchingCancellable {
        val cleanOwner = owner.trim().ifBlank { repo.substringBefore('/', "").trim() }
        val cleanRepo = repo.substringAfterLast('/').trim()
        restService.fetchRepoForks(cleanOwner, cleanRepo, sort = sort)
    }

    suspend fun getRepoContributors(owner: String, repo: String): Result<List<UserSummary>> = runCatchingCancellable {
        val cleanOwner = owner.trim().ifBlank { repo.substringBefore('/', "").trim() }
        val cleanRepo = repo.substringAfterLast('/').trim()
        restService.fetchRepoContributors(cleanOwner, cleanRepo)
    }

    fun peekRepoLabels(owner: String, repo: String): List<LabelTag>? =
        repoLabelsCache.peek(repoKey(owner, repo))

    suspend fun getRepoLabels(
        owner: String,
        repo: String,
        forceRefresh: Boolean = false
    ): Result<List<LabelTag>> = cachedFetch(
        cache = repoLabelsCache,
        cacheKey = repoKey(owner, repo),
        flightNamespace = "repoLabels",
        forceRefresh = forceRefresh
    ) {
        when (activeProviderType()) {
            ProviderType.GITHUB -> restService.fetchRepoLabels(owner, repo)
            ProviderType.FORGEJO_GITEA -> forgejoService.fetchRepoLabels(activeForgejoApiBaseUrl(), owner, repo)
            ProviderType.LOCAL -> emptyList()
        }
    }

    suspend fun createRepoLabel(
        owner: String,
        repo: String,
        name: String,
        colorHex: String,
        description: String = ""
    ): Result<LabelTag> = runMutationCancellable {
        restService.createRepoLabel(owner, repo, name, colorHex, description).also {
            repoLabelsCache.invalidate(repoKey(owner, repo))
        }
    }

    suspend fun updateRepoLabel(
        owner: String,
        repo: String,
        currentName: String,
        newName: String,
        colorHex: String,
        description: String = ""
    ): Result<LabelTag> = runMutationCancellable {
        restService.updateRepoLabel(owner, repo, currentName, newName, colorHex, description).also {
            val key = repoKey(owner, repo)
            repoLabelsCache.invalidate(key)
            issueDetailCache.invalidateWhere { it.owner.equals(key.owner, ignoreCase = true) && it.repo.equals(key.repo, ignoreCase = true) }
            repoIssuesCache.invalidateWhere { it.owner.equals(key.owner, ignoreCase = true) && it.repo.equals(key.repo, ignoreCase = true) }
        }
    }

    suspend fun deleteRepoLabel(
        owner: String,
        repo: String,
        name: String
    ): Result<Unit> = runMutationCancellable {
        restService.deleteRepoLabel(owner, repo, name).also {
            val key = repoKey(owner, repo)
            repoLabelsCache.invalidate(key)
            issueDetailCache.invalidateWhere { it.owner.equals(key.owner, ignoreCase = true) && it.repo.equals(key.repo, ignoreCase = true) }
            repoIssuesCache.invalidateWhere { it.owner.equals(key.owner, ignoreCase = true) && it.repo.equals(key.repo, ignoreCase = true) }
        }
    }

    fun peekRepoMilestones(owner: String, repo: String, state: String = "open"): List<MilestoneSummary>? =
        repoMilestonesCache.peek(repoMilestonesKey(owner, repo, state))

    suspend fun getRepoMilestones(
        owner: String,
        repo: String,
        state: String = "open",
        forceRefresh: Boolean = false
    ): Result<List<MilestoneSummary>> = cachedFetch(
        cache = repoMilestonesCache,
        cacheKey = repoMilestonesKey(owner, repo, state),
        flightNamespace = "repoMilestones",
        forceRefresh = forceRefresh
    ) {
        when (activeProviderType()) {
            ProviderType.GITHUB -> restService.fetchRepoMilestones(owner, repo, state = state)
            ProviderType.FORGEJO_GITEA -> forgejoService.fetchRepoMilestones(activeForgejoApiBaseUrl(), owner, repo, state)
            ProviderType.LOCAL -> emptyList()
        }
    }

    suspend fun createRepoMilestone(
        owner: String,
        repo: String,
        title: String,
        state: String = "open",
        description: String? = null,
        dueOn: String? = null
    ): Result<MilestoneSummary> = runMutationCancellable {
        restService.createRepoMilestone(owner, repo, title, state, description, dueOn).also {
            val key = repoKey(owner, repo)
            repoMilestonesCache.invalidateWhere { it.owner == key.owner && it.repo == key.repo }
        }
    }

    suspend fun updateRepoMilestone(
        owner: String,
        repo: String,
        number: Int,
        title: String? = null,
        state: String? = null,
        description: String? = null,
        dueOn: String? = null,
        clearDueOn: Boolean = false
    ): Result<MilestoneSummary> = runMutationCancellable {
        restService.updateRepoMilestone(owner, repo, number, title, state, description, dueOn, clearDueOn).also {
            val key = repoKey(owner, repo)
            repoMilestonesCache.invalidateWhere { it.owner == key.owner && it.repo == key.repo }
            issueDetailCache.invalidateWhere { it.owner.equals(key.owner, ignoreCase = true) && it.repo.equals(key.repo, ignoreCase = true) }
            repoIssuesCache.invalidateWhere { it.owner.equals(key.owner, ignoreCase = true) && it.repo.equals(key.repo, ignoreCase = true) }
        }
    }

    suspend fun deleteRepoMilestone(
        owner: String,
        repo: String,
        number: Int
    ): Result<Unit> = runMutationCancellable {
        restService.deleteRepoMilestone(owner, repo, number).also {
            val key = repoKey(owner, repo)
            repoMilestonesCache.invalidateWhere { it.owner == key.owner && it.repo == key.repo }
            issueDetailCache.invalidateWhere { it.owner.equals(key.owner, ignoreCase = true) && it.repo.equals(key.repo, ignoreCase = true) }
            repoIssuesCache.invalidateWhere { it.owner.equals(key.owner, ignoreCase = true) && it.repo.equals(key.repo, ignoreCase = true) }
        }
    }

    suspend fun getRepoAssignees(
        owner: String,
        repo: String,
        forceRefresh: Boolean = false
    ): Result<List<UserSummary>> = cachedFetch(
        cache = repoAssigneesCache,
        cacheKey = repoKey(owner, repo),
        flightNamespace = "repoAssignees",
        forceRefresh = forceRefresh
    ) {
        restService.fetchRepoAssignees(owner, repo)
    }

    suspend fun updateIssueOrPullMetadata(
        owner: String,
        repo: String,
        number: Int,
        labels: List<String>? = null,
        assignees: List<String>? = null,
        milestoneNumber: Int? = null,
        clearMilestone: Boolean = false
    ): Result<Unit> = runMutationCancellable {
        restService.updateIssueMetadata(owner, repo, number, labels, assignees, milestoneNumber, clearMilestone)
        val key = repoKey(owner, repo)
        issueDetailCache.invalidate(issuePullKey(owner, repo, number))
        myIssuesCache.clear()
        repoIssuesCache.invalidateWhere { it.owner == key.owner && it.repo == key.repo }
        if (milestoneNumber != null || clearMilestone) {
            repoMilestonesCache.invalidateWhere { it.owner == key.owner && it.repo == key.repo }
        }
    }

    suspend fun updateIssueOrPullContent(
        owner: String,
        repo: String,
        number: Int,
        nodeId: String,
        kind: IssueOrPullKind,
        title: String,
        body: String
    ): Result<Unit> = runMutationCancellable {
        when (activeProviderType()) {
            ProviderType.GITHUB -> graphQlService.updateIssueOrPullContent(nodeId, kind, title, body)
            ProviderType.FORGEJO_GITEA, ProviderType.LOCAL ->
                throw GitHubApiException(501, "Issue and pull request content edit is not supported for this provider", isSyntheticStatus = true)
        }
        val key = repoKey(owner, repo)
        issueDetailCache.invalidate(issuePullKey(owner, repo, number))
        myIssuesCache.clear()
        repoIssuesCache.invalidateWhere { it.owner == key.owner && it.repo == key.repo }
    }

    fun peekRepoCommits(owner: String, repo: String, ref: String? = null, path: String = ""): List<CommitSummary>? =
        commitsCache.peek(repoPathKey(owner, repo, path, ref))

    fun peekCommitDetail(owner: String, repo: String, sha: String): CommitDetail? =
        commitDetailCache.peek(repoCommitKey(owner, repo, sha))

    fun peekCompareRefs(owner: String, repo: String, base: String, head: String): BranchCompareResult? =
        compareCache.peek(repoCompareKey(owner, repo, base, head))

    suspend fun getRepoCommits(
        owner: String,
        repo: String,
        ref: String? = null,
        path: String = "",
        forceRefresh: Boolean = false
    ): Result<List<CommitSummary>> = cachedFetch(
        cache = commitsCache,
        cacheKey = repoPathKey(owner, repo, path, ref),
        flightNamespace = "commits",
        forceRefresh = forceRefresh
    ) {
        when (activeProviderType()) {
            ProviderType.GITHUB -> restService.fetchRepoCommits(owner, repo, ref, path.takeIf(String::isNotBlank))
            ProviderType.FORGEJO_GITEA -> forgejoService.fetchRepoCommits(activeForgejoApiBaseUrl(), owner, repo, ref, path.takeIf(String::isNotBlank))
            ProviderType.LOCAL -> emptyList()
        }
    }

    suspend fun getCommitDetail(
        owner: String,
        repo: String,
        sha: String,
        forceRefresh: Boolean = false
    ): Result<CommitDetail> = cachedFetch(
        cache = commitDetailCache,
        cacheKey = repoCommitKey(owner, repo, sha),
        flightNamespace = "commitDetail",
        forceRefresh = forceRefresh
    ) {
        when (activeProviderType()) {
            ProviderType.GITHUB -> restService.fetchCommitDetail(owner, repo, sha)
            ProviderType.FORGEJO_GITEA -> forgejoService.fetchCommitDetail(activeForgejoApiBaseUrl(), owner, repo, sha)
            ProviderType.LOCAL -> throw GitHubApiException(501, "Not supported in local mode", isSyntheticStatus = true)
        }
    }

    suspend fun getRepoTags(
        owner: String,
        repo: String,
        forceRefresh: Boolean = false
    ): Result<List<TagRef>> = cachedFetch(
        cache = tagsCache,
        cacheKey = repoKey(owner, repo),
        flightNamespace = "tags",
        forceRefresh = forceRefresh
    ) {
        when (activeProviderType()) {
            ProviderType.GITHUB -> restService.fetchRepoTags(owner, repo)
            ProviderType.FORGEJO_GITEA -> forgejoService.fetchRepoTags(activeForgejoApiBaseUrl(), owner, repo)
            ProviderType.LOCAL -> emptyList()
        }
    }

    suspend fun compareRefs(
        owner: String,
        repo: String,
        base: String,
        head: String,
        forceRefresh: Boolean = false
    ): Result<BranchCompareResult> = cachedFetch(
        cache = compareCache,
        cacheKey = repoCompareKey(owner, repo, base, head),
        flightNamespace = "compare",
        forceRefresh = forceRefresh
    ) {
        restService.compareRefs(owner, repo, base, head)
    }

    fun peekWorkflowRuns(owner: String, repo: String, workflowId: Long? = null): List<WorkflowRunSummary>? =
        workflowRunsCache.peek(workflowRunsKey(owner, repo, workflowId))

    suspend fun getWorkflows(
        owner: String,
        repo: String,
        forceRefresh: Boolean = false
    ): Result<List<WorkflowSummary>> = cachedFetch(
        cache = workflowsCache,
        cacheKey = repoKey(owner, repo),
        flightNamespace = "workflows",
        forceRefresh = forceRefresh
    ) {
        when (activeProviderType()) {
            ProviderType.GITHUB -> restService.fetchWorkflows(owner, repo)
            ProviderType.FORGEJO_GITEA, ProviderType.LOCAL -> emptyList()
        }
    }

    suspend fun getWorkflowRuns(
        owner: String,
        repo: String,
        workflowId: Long? = null,
        forceRefresh: Boolean = false
    ): Result<List<WorkflowRunSummary>> = cachedFetch(
        cache = workflowRunsCache,
        cacheKey = workflowRunsKey(owner, repo, workflowId),
        flightNamespace = "workflowRuns",
        forceRefresh = forceRefresh
    ) {
        when (activeProviderType()) {
            ProviderType.GITHUB -> restService.fetchWorkflowRuns(owner, repo, workflowId)
            ProviderType.FORGEJO_GITEA, ProviderType.LOCAL -> emptyList()
        }
    }

    suspend fun getWorkflowRun(
        owner: String,
        repo: String,
        runId: Long,
        forceRefresh: Boolean = false
    ): Result<WorkflowRunSummary> {
        val repoKeyVal = repoKey(owner, repo)
        if (!forceRefresh) {
            workflowRunsCache.entriesSnapshot()
                .filterKeys { it.owner == repoKeyVal.owner && it.repo == repoKeyVal.repo }
                .values
                .asSequence()
                .flatten()
                .firstOrNull { it.id == runId }
                ?.let { return Result.success(it) }
        }
        return runCatchingCancellable {
            restService.fetchWorkflowRun(owner, repo, runId)
        }
    }

    suspend fun getWorkflowRunJobs(
        owner: String,
        repo: String,
        runId: Long,
        forceRefresh: Boolean = false
    ): Result<List<WorkflowJobSummary>> = cachedFetch(
        cache = workflowJobsCache,
        cacheKey = workflowRunIdKey(owner, repo, runId),
        flightNamespace = "workflowJobs",
        forceRefresh = forceRefresh
    ) {
        restService.fetchWorkflowRunJobs(owner, repo, runId)
    }

    fun peekJobLogs(owner: String, repo: String, jobId: Long): String? =
        jobLogsCache.peek(workflowRunIdKey(owner, repo, jobId))

    suspend fun getJobLogs(
        owner: String,
        repo: String,
        jobId: Long,
        forceRefresh: Boolean = false
    ): Result<String> = cachedFetch(
        cache = jobLogsCache,
        cacheKey = workflowRunIdKey(owner, repo, jobId),
        flightNamespace = "jobLogs",
        forceRefresh = forceRefresh
    ) {
        restService.fetchJobLogs(owner, repo, jobId)
    }

    suspend fun preloadJobLogs(
        owner: String,
        repo: String,
        jobs: List<WorkflowJobSummary>,
        maxJobs: Int = 6
    ) {
        val candidates = jobs
            .filter { it.status == "completed" && peekJobLogs(owner, repo, it.id) == null }
            .sortedBy { if (it.conclusion == "failure" || it.conclusion == "timed_out") 0 else 1 }
            .take(maxJobs)
        if (candidates.isEmpty()) return
        coroutineScope {
            candidates.forEach { job ->
                launch {
                    runCatchingCancellable { getJobLogs(owner, repo, job.id, forceRefresh = false) }
                }
            }
        }
    }

    suspend fun rerunWorkflow(
        owner: String,
        repo: String,
        runId: Long,
        failedOnly: Boolean = false
    ): Result<Unit> = runMutationCancellable {
        restService.rerunWorkflow(owner, repo, runId, failedOnly)
        val key = repoKey(owner, repo)
        workflowRunsCache.invalidateWhere { it.owner == key.owner && it.repo == key.repo }
        workflowJobsCache.invalidate(workflowRunIdKey(owner, repo, runId))
    }

    suspend fun cancelWorkflowRun(owner: String, repo: String, runId: Long): Result<Unit> = runMutationCancellable {
        restService.cancelWorkflowRun(owner, repo, runId)
        val key = repoKey(owner, repo)
        workflowRunsCache.invalidateWhere { it.owner == key.owner && it.repo == key.repo }
        workflowJobsCache.invalidate(workflowRunIdKey(owner, repo, runId))
    }

    suspend fun dispatchWorkflow(
        owner: String,
        repo: String,
        workflowId: Long,
        ref: String,
        inputs: Map<String, String> = emptyMap()
    ): Result<Unit> = runMutationCancellable {
        restService.dispatchWorkflow(owner, repo, workflowId, ref, inputs)
        val key = repoKey(owner, repo)
        workflowRunsCache.invalidateWhere { it.owner == key.owner && it.repo == key.repo }
    }

    suspend fun getCheckRunsForRef(
        owner: String,
        repo: String,
        ref: String,
        forceRefresh: Boolean = false
    ): Result<List<CheckRunSummary>> = cachedFetch(
        cache = checkRunsCache,
        cacheKey = repoPathKey(owner, repo, "", ref),
        flightNamespace = "checkRuns",
        forceRefresh = forceRefresh
    ) {
        when (activeProviderType()) {
            ProviderType.GITHUB -> restService.fetchCheckRunsForRef(owner, repo, ref)
            ProviderType.FORGEJO_GITEA, ProviderType.LOCAL -> emptyList()
        }
    }

    suspend fun getCheckRunsForCheckSuite(
        owner: String,
        repo: String,
        checkSuiteId: Long,
        forceRefresh: Boolean = false
    ): Result<List<CheckRunSummary>> = cachedFetch(
        cache = checkRunsCache,
        cacheKey = repoPathKey(owner, repo, "", "check-suite:$checkSuiteId"),
        flightNamespace = "checkRuns",
        forceRefresh = forceRefresh
    ) {
        when (activeProviderType()) {
            ProviderType.GITHUB -> restService.fetchCheckRunsForCheckSuite(owner, repo, checkSuiteId)
            ProviderType.FORGEJO_GITEA, ProviderType.LOCAL -> emptyList()
        }
    }

    fun peekReleases(owner: String, repo: String): List<ReleaseSummary>? =
        releasesCache.peek(repoKey(owner, repo))

    suspend fun getReleases(
        owner: String,
        repo: String,
        forceRefresh: Boolean = false
    ): Result<List<ReleaseSummary>> = cachedFetch(
        cache = releasesCache,
        cacheKey = repoKey(owner, repo),
        flightNamespace = "releases",
        forceRefresh = forceRefresh
    ) {
        when (activeProviderType()) {
            ProviderType.GITHUB -> restService.fetchReleases(owner, repo)
            ProviderType.FORGEJO_GITEA -> forgejoService.fetchReleases(activeForgejoApiBaseUrl(), owner, repo)
            ProviderType.LOCAL -> emptyList()
        }
    }

    suspend fun createRelease(
        owner: String,
        repo: String,
        tagName: String,
        name: String,
        body: String = "",
        targetCommitish: String? = null,
        isDraft: Boolean = false,
        isPrerelease: Boolean = false,
        generateReleaseNotes: Boolean = true
    ): Result<ReleaseSummary> = runMutationCancellable {
        val created = when (activeProviderType()) {
            ProviderType.GITHUB -> restService.createRelease(
                owner = owner,
                repo = repo,
                tagName = tagName,
                name = name,
                body = body,
                targetCommitish = targetCommitish,
                isDraft = isDraft,
                isPrerelease = isPrerelease,
                generateReleaseNotes = generateReleaseNotes
            )
            ProviderType.FORGEJO_GITEA -> forgejoService.createRelease(
                apiBaseUrl = activeForgejoApiBaseUrl(),
                owner = owner,
                repo = repo,
                tagName = tagName,
                name = name,
                body = body,
                targetCommitish = targetCommitish,
                isDraft = isDraft,
                isPrerelease = isPrerelease
            )
            ProviderType.LOCAL -> throw GitHubApiException(501, "Not supported in local mode", isSyntheticStatus = true)
        }
        created.also {
            val key = repoKey(owner, repo)
            releasesCache.invalidate(key)
            tagsCache.invalidate(key)
        }
    }

    fun peekDiscussions(owner: String, repo: String, categoryId: String? = null): DiscussionListData? =
        discussionsCache.peek(discussionsKey(owner, repo, categoryId))

    suspend fun getDiscussions(
        owner: String,
        repo: String,
        categoryId: String? = null,
        forceRefresh: Boolean = false
    ): Result<DiscussionListData> = cachedFetch(
        cache = discussionsCache,
        cacheKey = discussionsKey(owner, repo, categoryId),
        flightNamespace = "discussions",
        forceRefresh = forceRefresh
    ) {
        graphQlService.fetchDiscussions(owner, repo, categoryId = categoryId)
    }

    fun peekDiscussionDetail(owner: String, repo: String, number: Int): DiscussionDetail? =
        discussionDetailCache.peek(issuePullKey(owner, repo, number))

    suspend fun getDiscussionDetail(
        owner: String,
        repo: String,
        number: Int,
        forceRefresh: Boolean = false
    ): Result<DiscussionDetail> = cachedFetch(
        cache = discussionDetailCache,
        cacheKey = issuePullKey(owner, repo, number),
        flightNamespace = "discussionDetail",
        forceRefresh = forceRefresh
    ) {
        graphQlService.fetchDiscussionDetail(owner, repo, number)
    }

    suspend fun createDiscussion(
        owner: String,
        repo: String,
        repositoryId: String,
        categoryId: String,
        title: String,
        body: String
    ): Result<DiscussionSummary> = runMutationCancellable {
        graphQlService.createDiscussion(repositoryId, categoryId, title, body).also {
            val key = repoKey(owner, repo)
            discussionsCache.invalidateWhere { it.owner == key.owner && it.repo == key.repo }
        }
    }

    suspend fun addDiscussionComment(
        owner: String,
        repo: String,
        discussionNumber: Int,
        discussionId: String,
        body: String,
        replyToId: String? = null
    ): Result<DiscussionComment> = runMutationCancellable {
        graphQlService.addDiscussionComment(discussionId, body, replyToId).also {
            val key = repoKey(owner, repo)
            discussionDetailCache.invalidate(issuePullKey(owner, repo, discussionNumber))
            discussionsCache.invalidateWhere { it.owner == key.owner && it.repo == key.repo }
        }
    }

    suspend fun toggleDiscussionUpvote(
        owner: String,
        repo: String,
        subjectId: String,
        currentlyUpvoted: Boolean,
        discussionNumber: Int? = null
    ): Result<Pair<Boolean, Int>> = runMutationCancellable {
        graphQlService.toggleDiscussionUpvote(subjectId, currentlyUpvoted).also {
            val key = repoKey(owner, repo)
            discussionsCache.invalidateWhere { it.owner == key.owner && it.repo == key.repo }
            if (discussionNumber != null) {
                discussionDetailCache.invalidate(issuePullKey(owner, repo, discussionNumber))
            }
        }
    }

    fun peekRepoSecurityOverview(owner: String, repo: String): RepoSecurityOverview? =
        securityOverviewCache.peek(repoKey(owner, repo))

    suspend fun getRepoSecurityOverview(
        owner: String,
        repo: String,
        forceRefresh: Boolean = false
    ): Result<RepoSecurityOverview> = cachedFetch(
        cache = securityOverviewCache,
        cacheKey = repoKey(owner, repo),
        flightNamespace = "securityOverview",
        forceRefresh = forceRefresh
    ) {
        coroutineScope {
            val alertsDeferred = async { runCatchingCancellable { restService.fetchDependabotAlerts(owner, repo) } }
            val advisoriesDeferred = async { runCatchingCancellable { restService.fetchSecurityAdvisories(owner, repo) } }

            val alertsRes = alertsDeferred.await()
            val advisoriesRes = advisoriesDeferred.await()

            var notice: String? = null
            val noticeStatus = (alertsRes.exceptionOrNull() as? GitHubApiException)
                ?.takeUnless { it.isSyntheticStatus }
                ?.statusCode
            val alerts: List<DependabotAlertSummary> = alertsRes.getOrElse { err ->
                val code = (err as? GitHubApiException)?.statusCode
                when (code) {
                    403, 404 -> {
                        notice = if (code == 403) {
                            "Dependabot alerts require repository admin or security_events permission."
                        } else {
                            "Dependabot vulnerability alerts are not enabled for this repository."
                        }
                        emptyList()
                    }
                    else -> {
                        notice = err.message ?: "Unable to fetch Dependabot alerts"
                        emptyList()
                    }
                }
            }
            val advisories: List<SecurityAdvisorySummary> = advisoriesRes.getOrElse { emptyList() }
            RepoSecurityOverview(
                alerts = alerts,
                advisories = advisories,
                alertsAccessNotice = notice,
                alertsAccessStatusCode = noticeStatus
            )
        }
    }

    suspend fun createPullRequest(
        owner: String,
        repo: String,
        title: String,
        body: String,
        head: String,
        base: String,
        draft: Boolean = false
    ): Result<Int> = runMutationCancellable {
        val number = when (activeProviderType()) {
            ProviderType.GITHUB -> restService.createPullRequest(owner, repo, title, body, head, base, draft)
            ProviderType.FORGEJO_GITEA -> forgejoService.createPullRequest(activeForgejoApiBaseUrl(), owner, repo, title, body, head, base)
            ProviderType.LOCAL -> throw GitHubApiException(501, "Not supported in local mode", isSyntheticStatus = true)
        }
        number.also {
            val key = repoKey(owner, repo)
            repoIssuesCache.invalidateWhere { it.owner == key.owner && it.repo == key.repo }
            myIssuesCache.clear()
            repoDetailCache.invalidate(key)
            _issueStateRevision.value += 1L
        }
    }

    suspend fun setPullRequestDraftState(
        owner: String,
        repo: String,
        number: Int,
        pullRequestId: String,
        draft: Boolean
    ): Result<Unit> = runMutationCancellable {
        graphQlService.setPullRequestDraftState(pullRequestId, draft)
        val key = repoKey(owner, repo)
        issueDetailCache.invalidate(issuePullKey(owner, repo, number))
        repoIssuesCache.invalidateWhere { it.owner == key.owner && it.repo == key.repo }
    }

    suspend fun requestPullReviewers(
        owner: String,
        repo: String,
        number: Int,
        reviewers: List<String>
    ): Result<Unit> = runMutationCancellable {
        restService.requestPullReviewers(owner, repo, number, reviewers)
        issueDetailCache.invalidate(issuePullKey(owner, repo, number))
    }

    suspend fun createPullDiffComment(
        owner: String,
        repo: String,
        number: Int,
        commitId: String,
        path: String,
        body: String,
        line: Int? = null,
        side: String = "RIGHT"
    ): Result<Unit> = runMutationCancellable {
        restService.createPullDiffComment(owner, repo, number, commitId, path, body, line, side)
        issueDetailCache.invalidate(issuePullKey(owner, repo, number))
    }

    suspend fun toggleReaction(
        owner: String,
        repo: String,
        issueOrPullNumber: Int,
        subjectId: String,
        content: String,
        currentlyReacted: Boolean
    ): Result<Boolean> = runMutationCancellable {
        graphQlService.toggleReaction(subjectId, content, currentlyReacted).also {
            issueDetailCache.invalidate(issuePullKey(owner, repo, issueOrPullNumber))
        }
    }

    suspend fun updateIssueComment(
        owner: String,
        repo: String,
        issueOrPullNumber: Int,
        commentId: String,
        body: String
    ): Result<Unit> = runMutationCancellable {
        graphQlService.updateIssueComment(commentId, body)
        issueDetailCache.invalidate(issuePullKey(owner, repo, issueOrPullNumber))
    }

    suspend fun deleteIssueComment(
        owner: String,
        repo: String,
        issueOrPullNumber: Int,
        commentId: String
    ): Result<Unit> = runMutationCancellable {
        graphQlService.deleteIssueComment(commentId)
        issueDetailCache.invalidate(issuePullKey(owner, repo, issueOrPullNumber))
    }

    private fun gistCacheKey(starred: Boolean, userLogin: String?): String = when {
        starred -> "STARRED"
        !userLogin.isNullOrBlank() -> "USER:${userLogin.trim()}"
        else -> "MINE"
    }

    fun peekGists(starred: Boolean = false, userLogin: String? = null): List<GistSummary>? =
        gistsCache.peek(gistCacheKey(starred, userLogin))

    suspend fun getGists(
        starred: Boolean = false,
        userLogin: String? = null,
        forceRefresh: Boolean = false
    ): Result<List<GistSummary>> = cachedFetch(
        cache = gistsCache,
        cacheKey = gistCacheKey(starred, userLogin),
        flightNamespace = "gists",
        forceRefresh = forceRefresh
    ) {
        restService.fetchGists(starred = starred, userLogin = userLogin)
    }

    fun peekGistDetail(gistId: String): GistDetail? = gistDetailCache.peek(gistId)

    suspend fun getGistDetail(gistId: String, forceRefresh: Boolean = false): Result<GistDetail> =
        cachedFetch(
            cache = gistDetailCache,
            cacheKey = gistId,
            flightNamespace = "gistDetail",
            forceRefresh = forceRefresh
        ) {
            restService.fetchGistDetail(gistId)
        }

    suspend fun createGist(
        description: String,
        isPublic: Boolean,
        files: Map<String, String>
    ): Result<GistDetail> = runMutationCancellable {
        restService.createGist(description = description, isPublic = isPublic, files = files).also { detail ->
            gistsCache.clear()
            gistDetailCache.put(detail.summary.id, detail)
        }
    }

    suspend fun updateGist(
        gistId: String,
        description: String? = null,
        updatedFiles: Map<String, String?>
    ): Result<GistDetail> = runMutationCancellable {
        restService.updateGist(gistId = gistId, description = description, updatedFiles = updatedFiles).also { detail ->
            gistsCache.clear()
            gistDetailCache.put(gistId, detail)
        }
    }

    suspend fun setGistStarred(gistId: String, starred: Boolean): Result<Unit> = runMutationCancellable {
        restService.setGistStarred(gistId, starred)
        gistsCache.invalidate("STARRED")
        gistDetailCache.peek(gistId)?.let { existing ->
            gistDetailCache.put(gistId, existing.copy(viewerHasStarred = starred))
        }
    }

    suspend fun deleteGist(gistId: String): Result<Unit> = runMutationCancellable {
        restService.deleteGist(gistId)
        gistsCache.clear()
        gistDetailCache.invalidate(gistId)
    }

    fun peekRepoInsights(owner: String, repo: String): RepoInsightsData? =
        insightsCache.peek(repoKey(owner, repo))

    suspend fun getRepoInsights(
        owner: String,
        repo: String,
        forceRefresh: Boolean = false
    ): Result<RepoInsightsData> {
        val cleanOwner = owner.trim().ifBlank { repo.substringBefore('/', "").trim() }
        val cleanRepo = repo.substringAfterLast('/').trim()
        return cachedFetch(
            cache = insightsCache,
            cacheKey = repoKey(cleanOwner, cleanRepo),
            flightNamespace = "repoInsights",
            forceRefresh = forceRefresh,
            shouldCache = { !it.statsComputing }
        ) {
            when (activeProviderType()) {
                ProviderType.FORGEJO_GITEA -> forgejoService.fetchRepoInsights(activeForgejoApiBaseUrl(), cleanOwner, cleanRepo)
                ProviderType.LOCAL -> RepoInsightsData(emptyList(), 0L, emptyList(), emptyList(), statsComputing = false)
                ProviderType.GITHUB -> coroutineScope {
                    val langJob = async { runCatchingCancellable { restService.fetchRepoLanguages(cleanOwner, cleanRepo) } }
                    val activityJob = async { runCatchingCancellable { restService.fetchRepoCommitActivity(cleanOwner, cleanRepo) } }
                    val contribJob = async { runCatchingCancellable { restService.fetchRepoContributorStats(cleanOwner, cleanRepo) } }

                    val langRes = langJob.await()
                    val actRes = activityJob.await()
                    val contribRes = contribJob.await()

                    val firstFatal = listOf(langRes, actRes, contribRes).firstOrNull { it.isFailure }?.exceptionOrNull()
                    if (langRes.isFailure && actRes.isFailure && contribRes.isFailure) {
                        throw firstFatal ?: IllegalStateException("Failed to load repository insights")
                    }

                    val langMap = langRes.getOrElse { emptyMap() }
                    val (weekly, actComputing) = actRes.getOrElse { emptyList<WeeklyCommitActivity>() to false }
                    val (contributors, contribComputing) = contribRes.getOrElse { emptyList<ContributorStat>() to false }
                    val finalContributors = if (contributors.isEmpty() && contribComputing) {
                        runCatchingCancellable {
                            restService.fetchRepoContributors(cleanOwner, cleanRepo, perPage = 10).map { user ->
                                ContributorStat(
                                    login = user.login,
                                    avatarUrl = user.avatarUrl,
                                    htmlUrl = user.htmlUrl,
                                    totalCommits = 0
                                )
                            }
                        }.getOrDefault(emptyList())
                    } else {
                        contributors
                    }

                    RepoInsightsData(
                        languages = computeLanguageShares(langMap),
                        totalLanguageBytes = langMap.values.filter { it > 0L }.sum(),
                        weeklyActivity = weekly,
                        contributors = finalContributors,
                        statsComputing = actComputing || contribComputing
                    )
                }
            }
        }
    }
}
