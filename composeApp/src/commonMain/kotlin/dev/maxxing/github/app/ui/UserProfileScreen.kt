package dev.maxxing.github.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.composables.icons.lucide.Activity
import com.composables.icons.lucide.ArrowLeft
import com.composables.icons.lucide.BadgeCheck
import com.composables.icons.lucide.Building2
import com.composables.icons.lucide.Code
import com.composables.icons.lucide.ExternalLink
import com.composables.icons.lucide.Facebook
import com.composables.icons.lucide.FileCode
import com.composables.icons.lucide.Folder
import com.composables.icons.lucide.Globe
import com.composables.icons.lucide.GraduationCap
import com.composables.icons.lucide.Link2
import com.composables.icons.lucide.Linkedin
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Mail
import com.composables.icons.lucide.MapPin
import com.composables.icons.lucide.RefreshCw
import com.composables.icons.lucide.Star
import com.composables.icons.lucide.Twitter
import com.composables.icons.lucide.UserCheck
import com.composables.icons.lucide.Users
import dev.maxxing.github.app.AppContainer
import dev.maxxing.github.app.IssuePullTarget
import dev.maxxing.github.auth.openUrlInBrowser
import dev.maxxing.github.model.Achievement
import dev.maxxing.github.model.ActivityEvent
import dev.maxxing.github.model.ActivityEventKind
import dev.maxxing.github.model.ContributionCalendar
import dev.maxxing.github.model.OrganizationSummary
import dev.maxxing.github.model.RepoSummary
import dev.maxxing.github.model.UserProfile
import dev.maxxing.github.model.UserSummary
import dev.maxxing.github.model.canonicalProfileHighlightId
import dev.maxxing.github.ui.components.MaxxingFilledIcons
import dev.maxxing.github.ui.components.ExpressiveStatusPill
import dev.maxxing.github.ui.components.FollowActionButton
import dev.maxxing.github.ui.components.MaxxingLoadingState
import dev.maxxing.github.ui.components.MaxxingWavyProgress
import dev.maxxing.github.ui.components.UserAvatar
import dev.maxxing.github.ui.i18n.AppStrings
import dev.maxxing.github.ui.i18n.appStrings
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

internal enum class ProfileTab {
    REPOS,
    STARRED,
    ACTIVITY,
    FOLLOWERS,
    FOLLOWING;

    fun localizedLabel(strings: AppStrings): String = when (this) {
        REPOS -> strings.profileTabRepos
        STARRED -> strings.profileTabStarred
        ACTIVITY -> strings.profileTabActivity
        FOLLOWERS -> strings.profileTabFollowers
        FOLLOWING -> strings.profileTabFollowing
    }
}

internal fun formatLocalizedProfileTabLabel(
    tab: ProfileTab,
    profile: UserProfile,
    strings: AppStrings
): String = when (tab) {
    ProfileTab.REPOS -> "${tab.localizedLabel(strings)} (${profile.publicReposCount})"
    ProfileTab.FOLLOWERS -> "${tab.localizedLabel(strings)} (${profile.followersCount})"
    ProfileTab.FOLLOWING -> "${tab.localizedLabel(strings)} (${profile.followingCount})"
    ProfileTab.STARRED, ProfileTab.ACTIVITY -> tab.localizedLabel(strings)
}

internal enum class ProfileHighlightKind {
    DEVELOPER_PROGRAM,
    CAMPUS_EXPERT,
    GITHUB_STAR,
    PRO,
    HIGHLIGHT
}

internal data class ProfileHighlight(
    val kind: ProfileHighlightKind,
    val label: String
)

internal data class ProfileSocialLink(
    val provider: String,
    val providerLabel: String,
    val label: String,
    val url: String,
    val accessibilityLabel: String
)

internal fun socialProviderLabel(provider: String): String {
    val normalized = provider.trim().uppercase()
    return when (normalized) {
        "TWITTER" -> "X"
        "FACEBOOK" -> "Facebook"
        "LINKEDIN" -> "LinkedIn"
        "BLUESKY" -> "Bluesky"
        "MASTODON" -> "Mastodon"
        "INSTAGRAM" -> "Instagram"
        "YOUTUBE" -> "YouTube"
        else -> normalized
            .split('_', '-', ' ')
            .filter { it.isNotBlank() }
            .joinToString(" ") { word ->
                word.lowercase().replaceFirstChar { ch -> ch.uppercase() }
            }
    }
}

private fun normalizedSocialUrl(url: String): String = url.trim().trimEnd('/').lowercase()

private fun socialAccessibilityLabel(providerLabel: String, label: String): String =
    if (providerLabel.isBlank() || label.equals(providerLabel, ignoreCase = true)) {
        label
    } else {
        "$providerLabel: $label"
    }

/**
 * Maps API-backed social accounts to display rows, deduplicating by URL and synthesizing an X row from
 * the legacy `twitterUsername` field when the account list has no TWITTER entry.
 */
internal fun profileSocialLinks(profile: UserProfile): List<ProfileSocialLink> {
    val links = mutableListOf<ProfileSocialLink>()
    val seenUrls = mutableSetOf<String>()
    var hasTwitterAccount = false
    for (account in profile.socialAccounts) {
        val url = account.url.trim()
        if (url.isEmpty()) continue
        val provider = account.provider.trim().uppercase()
        if (provider == "TWITTER") hasTwitterAccount = true
        if (!seenUrls.add(normalizedSocialUrl(url))) continue
        val providerLabel = socialProviderLabel(account.provider).ifBlank { account.provider.trim() }
        val label = account.displayName?.trim()?.takeIf { it.isNotEmpty() }
            ?: providerLabel.takeIf { it.isNotBlank() }
            ?: url
        links += ProfileSocialLink(
            provider = provider,
            providerLabel = providerLabel,
            label = label,
            url = url,
            accessibilityLabel = socialAccessibilityLabel(providerLabel, label)
        )
    }
    val twitterHandle = profile.twitterUsername?.trim()?.removePrefix("@")?.takeIf { it.isNotBlank() }
    if (!hasTwitterAccount && twitterHandle != null) {
        val url = "https://x.com/$twitterHandle"
        if (seenUrls.add(normalizedSocialUrl(url))) {
            val providerLabel = socialProviderLabel("TWITTER")
            val label = "@$twitterHandle"
            links += ProfileSocialLink(
                provider = "TWITTER",
                providerLabel = providerLabel,
                label = label,
                url = url,
                accessibilityLabel = socialAccessibilityLabel(providerLabel, label)
            )
        }
    }
    return links
}

internal fun profileHighlightKey(id: String?, label: String): String =
    canonicalProfileHighlightId(id = id, label = label)

internal fun profileHighlightDisplayLabel(highlight: ProfileHighlight): String =
    if (highlight.kind == ProfileHighlightKind.PRO) "PRO" else highlight.label

internal fun profileHighlightAccessibilityLabel(highlight: ProfileHighlight): String =
    if (highlight.kind == ProfileHighlightKind.PRO) "Pro" else highlight.label

internal fun profileHighlights(profile: UserProfile, strings: AppStrings): List<ProfileHighlight> {
    val result = mutableListOf<ProfileHighlight>()
    val seenKeys = mutableSetOf<String>()
    fun add(kind: ProfileHighlightKind, key: String, label: String) {
        if (seenKeys.add(key)) result += ProfileHighlight(kind, label)
    }
    if (profile.isDeveloperProgramMember) {
        add(
            ProfileHighlightKind.DEVELOPER_PROGRAM,
            "developer_program_member",
            strings.profileHighlightDeveloperProgram
        )
    }
    if (profile.isCampusExpert) {
        add(ProfileHighlightKind.CAMPUS_EXPERT, "campus_expert", strings.profileHighlightCampusExpert)
    }
    if (profile.isGitHubStar) {
        add(ProfileHighlightKind.GITHUB_STAR, "github_star", strings.profileHighlightGitHubStar)
    }
    for (badge in profile.highlightBadges) {
        val label = badge.label.trim()
        if (label.isEmpty()) continue
        val key = profileHighlightKey(badge.id, label)
        val kind = when (key) {
            "developer_program_member" -> ProfileHighlightKind.DEVELOPER_PROGRAM
            "campus_expert" -> ProfileHighlightKind.CAMPUS_EXPERT
            "github_star" -> ProfileHighlightKind.GITHUB_STAR
            "pro" -> ProfileHighlightKind.PRO
            else -> ProfileHighlightKind.HIGHLIGHT
        }
        val displayLabel = when (kind) {
            ProfileHighlightKind.DEVELOPER_PROGRAM -> strings.profileHighlightDeveloperProgram
            ProfileHighlightKind.CAMPUS_EXPERT -> strings.profileHighlightCampusExpert
            ProfileHighlightKind.GITHUB_STAR -> strings.profileHighlightGitHubStar
            ProfileHighlightKind.PRO -> "Pro"
            ProfileHighlightKind.HIGHLIGHT -> label
        }
        add(kind, key, displayLabel)
    }
    return result
}

internal fun profileFollowerSummaryParts(profile: UserProfile, strings: AppStrings): Pair<String, String> =
    strings.profileFollowersCount(profile.followersCount) to strings.profileFollowingCount(profile.followingCount)

internal fun profileMailtoUri(email: String?): String? {
    val trimmed = email?.trim().orEmpty()
    if (trimmed.isEmpty() || trimmed.length > 320) return null
    if (trimmed.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7f }) return null
    if (trimmed.count { it == '@' } != 1 || trimmed.startsWith("@") || trimmed.endsWith("@")) return null
    if (trimmed.any { it in "?&#,;/\\\"<>" }) return null
    return "mailto:$trimmed"
}

internal fun openEmailUri(uriHandler: UriHandler, mailto: String): Boolean =
    runCatching { uriHandler.openUri(mailto) }.isSuccess

internal fun profileWebsiteUrl(blogUrl: String): String {
    val trimmed = blogUrl.trim()
    val schemeEnd = trimmed.indexOf("://")
    if (schemeEnd > 0) {
        val scheme = trimmed.substring(0, schemeEnd).lowercase()
        if (scheme == "http" || scheme == "https") {
            return "$scheme://${trimmed.substring(schemeEnd + 3)}"
        }
    }
    return "https://$trimmed"
}

internal fun achievementAccessibilityLabel(achievement: Achievement): String {
    val title = achievement.title.trim()
    val tier = achievement.tier?.trim()?.lowercase().orEmpty()
    return when {
        title.isEmpty() -> tier
        tier.isEmpty() -> title
        else -> "$title $tier"
    }
}

internal fun visibleProfileAchievements(profile: UserProfile): List<Achievement> {
    if (profile.isOrganization) return emptyList()
    return profile.achievements.filter { it.title.isNotBlank() && it.imageUrl.isNotBlank() }
}

internal fun shouldShowProfileFollowButton(profile: UserProfile, isSelf: Boolean): Boolean =
    !isSelf && !profile.isOrganization

private fun socialProviderIcon(provider: String): androidx.compose.ui.graphics.vector.ImageVector =
    when (provider.trim().uppercase()) {
        "TWITTER" -> Lucide.Twitter
        "FACEBOOK" -> Lucide.Facebook
        "LINKEDIN" -> Lucide.Linkedin
        "BLUESKY", "MASTODON" -> Lucide.Globe
        else -> Lucide.Link2
    }

@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalMaterial3ExpressiveApi::class,
    ExperimentalLayoutApi::class
)
@Composable
fun UserProfileScreen(
    login: String,
    container: AppContainer,
    onBack: () -> Unit,
    onOpenRepo: (RepoSummary) -> Unit,
    onOpenIssueOrPull: (IssuePullTarget) -> Unit,
    onOpenUser: (String) -> Unit,
    onOpenGists: (String) -> Unit = {},
    onMessage: (String) -> Unit
) {
    val viewerProfile by container.viewerProfile.collectAsState()
    val session by container.sessionManager.session.collectAsState()
    val selfLogin = viewerProfile?.login ?: session?.userLogin

    var profile by remember(login) { mutableStateOf(container.repository.peekUserProfile(login)) }
    var isFollowing by remember(login) { mutableStateOf(profile?.viewerIsFollowing ?: false) }
    var orgs by remember(login) {
        mutableStateOf(container.repository.peekUserOrganizations(login).orEmpty())
    }
    var calendar by remember(login) { mutableStateOf(container.repository.peekContributionCalendar(login)) }
    var activeTab by remember(login) { mutableStateOf(ProfileTab.REPOS) }

    var repos by remember(login) { mutableStateOf(container.repository.peekUserRepositories(login).orEmpty()) }
    var starred by remember(login) {
        mutableStateOf(container.repository.peekUserStarredRepositories(login).orEmpty())
    }
    var events by remember(login) {
        mutableStateOf(container.repository.peekUserEvents(login).orEmpty())
    }
    var followers by remember(login) {
        mutableStateOf(container.repository.peekUserFollowers(login).orEmpty())
    }
    var following by remember(login) {
        mutableStateOf(container.repository.peekUserFollowing(login).orEmpty())
    }

    var isLoading by remember(login) { mutableStateOf(profile == null) }
    var tabLoading by remember(login) { mutableStateOf(false) }
    var isLoadingMoreStarred by remember(login) { mutableStateOf(false) }
    var hasMoreStarred by remember(login) { mutableStateOf(container.repository.hasMoreUserStarredRepositories(login)) }
    // Non-Compose counters so stale responses are dropped without extra recompositions.
    val profileRequestGuard = remember(login) { LatestRequestGuard() }
    val tabRequestGuard = remember(login) { LatestRequestGuard() }
    var isRefreshing by remember(login) { mutableStateOf(false) }
    var errorMsg by remember(login) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val strings = appStrings()
    val uriHandler = LocalUriHandler.current

    fun loadProfile(forceRefresh: Boolean = false) {
        val reqSeq = profileRequestGuard.next()
        scope.launch {
            if (!profileRequestGuard.isLatest(reqSeq)) return@launch
            if (profile == null) isLoading = true
            if (forceRefresh) isRefreshing = true
            errorMsg = null
            coroutineScope {
                val profJob = async { container.repository.getUserProfile(login, forceRefresh = forceRefresh) }
                val orgsJob = async { container.repository.getUserOrganizations(login, forceRefresh = forceRefresh) }
                val calJob = async { container.repository.getContributionCalendar(login, forceRefresh = forceRefresh) }

                profJob.await()
                    .onSuccess { p ->
                        if (profileRequestGuard.isLatest(reqSeq)) {
                            profile = p
                            isFollowing = p.viewerIsFollowing
                            container.repository.getUserRepositories(login, isOrganization = p.isOrganization, forceRefresh = forceRefresh)
                                .onSuccess { if (profileRequestGuard.isLatest(reqSeq)) repos = it }
                        }
                    }
                    .onFailure {
                        if (profileRequestGuard.isLatest(reqSeq)) {
                            errorMsg = strings.errorMessage(it, strings.failedLoadProfile)
                        }
                    }

                orgsJob.await().onSuccess { if (profileRequestGuard.isLatest(reqSeq)) orgs = it }
                calJob.await().onSuccess { if (profileRequestGuard.isLatest(reqSeq)) calendar = it }
            }
            if (profileRequestGuard.isLatest(reqSeq)) {
                isLoading = false
                isRefreshing = false
            }
        }
    }

    fun loadActiveTab(tab: ProfileTab, forceRefresh: Boolean = false) {
        val currentProfile = profile ?: return
        val reqSeq = tabRequestGuard.next()
        val cached = when (tab) {
            ProfileTab.REPOS -> container.repository.peekUserRepositories(login)?.also { repos = it }
            ProfileTab.STARRED -> container.repository.peekUserStarredRepositories(login)?.also { starred = it }
            ProfileTab.ACTIVITY -> container.repository.peekUserEvents(login)?.also { events = it }
            ProfileTab.FOLLOWERS -> container.repository.peekUserFollowers(login)?.also { followers = it }
            ProfileTab.FOLLOWING -> container.repository.peekUserFollowing(login)?.also { following = it }
        }
        scope.launch {
            if (!tabRequestGuard.isLatest(reqSeq)) return@launch
            tabLoading = cached == null
            when (tab) {
                ProfileTab.REPOS -> container.repository.getUserRepositories(login, currentProfile.isOrganization, forceRefresh)
                    .onSuccess { if (tabRequestGuard.isLatest(reqSeq)) repos = it }
                ProfileTab.STARRED -> container.repository.getUserStarredRepositories(login, forceRefresh)
                    .onSuccess {
                        if (tabRequestGuard.isLatest(reqSeq)) {
                            starred = it
                            hasMoreStarred = container.repository.hasMoreUserStarredRepositories(login)
                        }
                    }
                ProfileTab.ACTIVITY -> container.repository.getUserEvents(login, forceRefresh)
                    .onSuccess { if (tabRequestGuard.isLatest(reqSeq)) events = it }
                ProfileTab.FOLLOWERS -> container.repository.getUserFollowers(login, forceRefresh)
                    .onSuccess { if (tabRequestGuard.isLatest(reqSeq)) followers = it }
                ProfileTab.FOLLOWING -> container.repository.getUserFollowing(login, forceRefresh)
                    .onSuccess { if (tabRequestGuard.isLatest(reqSeq)) following = it }
            }
            if (tabRequestGuard.isLatest(reqSeq)) tabLoading = false
        }
    }

    LaunchedEffect(login) {
        loadProfile(forceRefresh = false)
    }

    LaunchedEffect(activeTab, profile?.login) {
        if (profile != null) {
            loadActiveTab(activeTab, forceRefresh = false)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, tonalElevation = 0.dp) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) {
                        Icon(Lucide.ArrowLeft, contentDescription = strings.back)
                    }
                    Text(
                        text = "@$login",
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (container.repository.activeCapabilities().supportsGists) {
                        IconButton(onClick = { onOpenGists(if (selfLogin.equals(login, ignoreCase = true)) "" else login) }) {
                            Icon(Lucide.FileCode, contentDescription = strings.gistsAction, modifier = Modifier.size(18.dp))
                        }
                    }
                    IconButton(onClick = { loadProfile(forceRefresh = true) }) {
                        Icon(Lucide.RefreshCw, contentDescription = strings.refresh, modifier = Modifier.size(18.dp))
                    }
                    if (!profile?.htmlUrl.isNullOrBlank()) {
                        IconButton(onClick = { openUrlInBrowser(profile!!.htmlUrl) }) {
                            Icon(Lucide.ExternalLink, contentDescription = strings.openInBrowser, modifier = Modifier.size(18.dp))
                        }
                    }
                }
                if (isLoading || isRefreshing || tabLoading) {
                    MaxxingWavyProgress(modifier = Modifier.padding(top = 4.dp))
                }
            }
        }

        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = {
                loadProfile(forceRefresh = true)
                loadActiveTab(activeTab, forceRefresh = true)
            },
            modifier = Modifier.fillMaxSize()
        ) {
            when {
                isLoading && profile == null -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        MaxxingLoadingState(message = strings.loadingUser(login))
                    }
                }

                errorMsg != null && profile == null -> {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(errorMsg!!, color = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = { loadProfile(forceRefresh = true) }) {
                            Text(strings.retry)
                        }
                    }
                }

                profile != null -> {
                    val p = profile!!
                    val isSelf = selfLogin.equals(p.login, ignoreCase = true)
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        item(key = "profile_header", contentType = "header") {
                            ElevatedCard(
                                shape = MaterialTheme.shapes.large,
                                colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        UserAvatar(p.avatarUrl, p.login, sizeDp = 64)
                                        Spacer(Modifier.width(14.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                Text(
                                                    text = p.name ?: "@${p.login}",
                                                    style = MaterialTheme.typography.titleLarge,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false)
                                                )
                                                if (p.isOrganization) {
                                                    ExpressiveStatusPill(
                                                        label = strings.orgBadge,
                                                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                                                    )
                                                }
                                            }
                                            Text(
                                                text = "@${p.login}",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }

                                    if (!p.bio.isNullOrBlank()) {
                                        Text(p.bio!!, style = MaterialTheme.typography.bodyMedium)
                                    }

                                    if (!p.isOrganization) {
                                        val followerParts = profileFollowerSummaryParts(p, strings)
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = followerParts.first,
                                                style = MaterialTheme.typography.labelLarge,
                                                color = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier
                                                    .clickable(onClickLabel = strings.profileTabFollowers) {
                                                        activeTab = ProfileTab.FOLLOWERS
                                                    }
                                                    .padding(vertical = 2.dp)
                                            )
                                            Text(
                                                text = "·",
                                                style = MaterialTheme.typography.labelLarge,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            Text(
                                                text = followerParts.second,
                                                style = MaterialTheme.typography.labelLarge,
                                                color = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier
                                                    .clickable(onClickLabel = strings.profileTabFollowing) {
                                                        activeTab = ProfileTab.FOLLOWING
                                                    }
                                                    .padding(vertical = 2.dp)
                                            )
                                        }
                                    }

                                    val hasMetadata = !p.company.isNullOrBlank() ||
                                        !p.location.isNullOrBlank() ||
                                        !p.blogUrl.isNullOrBlank() ||
                                        !p.email.isNullOrBlank()
                                    if (hasMetadata) {
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            p.company?.takeIf { it.isNotBlank() }?.let { c ->
                                                MetaRow(Lucide.Building2, c)
                                            }
                                            p.location?.takeIf { it.isNotBlank() }?.let { loc ->
                                                MetaRow(Lucide.MapPin, loc)
                                            }
                                            p.blogUrl?.takeIf { it.isNotBlank() }?.let { blog ->
                                                val url = profileWebsiteUrl(blog)
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                    modifier = Modifier
                                                        .clickable(onClickLabel = strings.openInBrowser) {
                                                            openUrlInBrowser(url)
                                                        }
                                                        .clearAndSetSemantics {
                                                            contentDescription = "${strings.profileWebsiteLabel}: $blog"
                                                            onClick(label = strings.openInBrowser) {
                                                                openUrlInBrowser(url)
                                                                true
                                                            }
                                                        }
                                                ) {
                                                    Icon(Lucide.Link2, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                                                    Text(
                                                        blog,
                                                        style = MaterialTheme.typography.labelMedium,
                                                        color = MaterialTheme.colorScheme.primary,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                            p.email?.takeIf { it.isNotBlank() }?.let { email ->
                                                val mailto = profileMailtoUri(email)
                                                val emailColor = if (mailto != null) {
                                                    MaterialTheme.colorScheme.primary
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                }
                                                val rowModifier = if (mailto != null) {
                                                    Modifier
                                                        .clickable(onClickLabel = strings.profileSendEmail) {
                                                            openEmailUri(uriHandler, mailto)
                                                        }
                                                        .clearAndSetSemantics {
                                                            contentDescription = "${strings.profileEmailLabel}: $email"
                                                            onClick(label = strings.profileSendEmail) {
                                                                openEmailUri(uriHandler, mailto)
                                                                true
                                                            }
                                                        }
                                                } else {
                                                    Modifier
                                                }
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                    modifier = rowModifier
                                                ) {
                                                    Icon(Lucide.Mail, contentDescription = null, modifier = Modifier.size(14.dp), tint = emailColor)
                                                    Text(
                                                        email,
                                                        style = MaterialTheme.typography.labelMedium,
                                                        color = emailColor,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    if (!p.isOrganization) {
                                        val socialLinks = remember(p) { profileSocialLinks(p) }
                                        if (socialLinks.isNotEmpty()) {
                                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                socialLinks.forEach { link ->
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .clickable(onClickLabel = strings.openInBrowser) {
                                                                openUrlInBrowser(link.url)
                                                            }
                                                            .clearAndSetSemantics {
                                                                contentDescription = link.accessibilityLabel
                                                                onClick(label = strings.openInBrowser) {
                                                                    openUrlInBrowser(link.url)
                                                                    true
                                                                }
                                                            }
                                                            .padding(vertical = 2.dp)
                                                    ) {
                                                        Icon(
                                                            socialProviderIcon(link.provider),
                                                            contentDescription = null,
                                                            modifier = Modifier.size(14.dp),
                                                            tint = MaterialTheme.colorScheme.primary
                                                        )
                                                        Text(
                                                            text = link.label,
                                                            style = MaterialTheme.typography.labelLarge,
                                                            color = MaterialTheme.colorScheme.primary,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                    }
                                                }
                                            }
                                        }

                                        val highlights = remember(p, strings) { profileHighlights(p, strings) }
                                        if (highlights.isNotEmpty()) {
                                            FlowRow(
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                verticalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                highlights.forEach { highlight ->
                                                    val (containerColor, contentColor, icon) = when (highlight.kind) {
                                                        ProfileHighlightKind.DEVELOPER_PROGRAM -> Triple(
                                                            MaterialTheme.colorScheme.secondaryContainer,
                                                            MaterialTheme.colorScheme.onSecondaryContainer,
                                                            Lucide.Code
                                                        )
                                                        ProfileHighlightKind.CAMPUS_EXPERT -> Triple(
                                                            MaterialTheme.colorScheme.tertiaryContainer,
                                                            MaterialTheme.colorScheme.onTertiaryContainer,
                                                            Lucide.GraduationCap
                                                        )
                                                        ProfileHighlightKind.GITHUB_STAR -> Triple(
                                                            MaterialTheme.colorScheme.primaryContainer,
                                                            MaterialTheme.colorScheme.onPrimaryContainer,
                                                            Lucide.Star
                                                        )
                                                        ProfileHighlightKind.PRO -> Triple(
                                                            Color(0xFF8250DF),
                                                            Color.White,
                                                            MaxxingFilledIcons.Star
                                                        )
                                                        ProfileHighlightKind.HIGHLIGHT -> Triple(
                                                            MaterialTheme.colorScheme.secondaryContainer,
                                                            MaterialTheme.colorScheme.onSecondaryContainer,
                                                            Lucide.BadgeCheck
                                                        )
                                                    }
                                                    ExpressiveStatusPill(
                                                        label = profileHighlightDisplayLabel(highlight),
                                                        containerColor = containerColor,
                                                        contentColor = contentColor,
                                                        icon = icon,
                                                        modifier = Modifier.clearAndSetSemantics {
                                                            contentDescription = profileHighlightAccessibilityLabel(highlight)
                                                        }
                                                    )
                                                }
                                            }
                                        }

                                        val achievements = remember(p) { visibleProfileAchievements(p) }
                                        var failedAchievementUrls by remember(p) { mutableStateOf(emptySet<String>()) }
                                        val visibleAchievements = achievements.filterNot { it.imageUrl in failedAchievementUrls }
                                        if (visibleAchievements.isNotEmpty()) {
                                            FlowRow(
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                verticalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                visibleAchievements.forEach { achievement ->
                                                    key(achievement.imageUrl, achievement.title) {
                                                        AchievementBadge(
                                                            achievement = achievement,
                                                            onError = {
                                                                failedAchievementUrls = failedAchievementUrls + achievement.imageUrl
                                                            }
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    if (shouldShowProfileFollowButton(p, isSelf)) {
                                        FollowActionButton(
                                            isFollowing = isFollowing,
                                            onClick = {
                                                val next = !isFollowing
                                                isFollowing = next
                                                scope.launch {
                                                    container.repository.setFollowingUser(p.login, next)
                                                        .onSuccess {
                                                            onMessage(if (next) strings.followedUser(p.login) else strings.unfollowedUser(p.login))
                                                        }
                                                        .onFailure {
                                                            isFollowing = !next
                                                            onMessage(strings.errorMessage(it, strings.followUpdateFailed, strings.followScopeErrorHint))
                                                        }
                                                }
                                            },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                }
                            }
                        }

                        if (orgs.isNotEmpty()) {
                            item(key = "orgs", contentType = "orgs") {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(strings.organizationsTitle, style = MaterialTheme.typography.titleSmall)
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        items(orgs, key = { it.login }) { org ->
                                            ElevatedCard(
                                                shape = MaterialTheme.shapes.medium,
                                                modifier = Modifier.clickable { onOpenUser(org.login) }
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                ) {
                                                    UserAvatar(org.avatarUrl, org.login, sizeDp = 24)
                                                    Text(org.login, style = MaterialTheme.typography.labelLarge)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (!p.isOrganization && calendar != null) {
                            item(key = "profile_calendar", contentType = "calendar") {
                                ContributionHeatmapCard(calendar = calendar!!)
                            }
                        }

                        item(key = "profile_tabs", contentType = "tabs") {
                            val visibleTabs = if (p.isOrganization) {
                                listOf(ProfileTab.REPOS, ProfileTab.ACTIVITY)
                            } else {
                                ProfileTab.entries
                            }
                            val currentTab = if (activeTab in visibleTabs) activeTab else ProfileTab.REPOS
                            PrimaryScrollableTabRow(
                                selectedTabIndex = visibleTabs.indexOf(currentTab).coerceAtLeast(0),
                                containerColor = Color.Transparent,
                                edgePadding = 0.dp
                            ) {
                                visibleTabs.forEach { tab ->
                                    val icon = when (tab) {
                                        ProfileTab.REPOS -> Lucide.Folder
                                        ProfileTab.STARRED -> MaxxingFilledIcons.Star
                                        ProfileTab.ACTIVITY -> Lucide.Activity
                                        ProfileTab.FOLLOWERS -> Lucide.Users
                                        ProfileTab.FOLLOWING -> Lucide.UserCheck
                                    }
                                    Tab(
                                        selected = currentTab == tab,
                                        onClick = { activeTab = tab },
                                        text = {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Icon(icon, contentDescription = null, modifier = Modifier.size(15.dp))
                                                Text(formatLocalizedProfileTabLabel(tab, p, strings), maxLines = 1, softWrap = false)
                                            }
                                        }
                                    )
                                }
                            }
                        }

                        when (activeTab) {
                            ProfileTab.REPOS -> {
                                if (repos.isEmpty()) {
                                    item(key = "empty_repos") { ProfileEmptyNotice(strings.noPublicRepos) }
                                } else {
                                    items(repos, key = { "pr_${it.fullName}" }, contentType = { "repo" }) { repo ->
                                        RepoSummaryCard(repo = repo, onClick = { onOpenRepo(repo) })
                                    }
                                }
                            }
                            ProfileTab.STARRED -> {
                                if (starred.isEmpty()) {
                                    item(key = "empty_starred") { ProfileEmptyNotice(strings.noStarredReposProfile) }
                                } else {
                                    items(starred, key = { "ps_${it.fullName}" }, contentType = { "repo" }) { repo ->
                                        RepoSummaryCard(repo = repo, onClick = { onOpenRepo(repo) })
                                    }
                                    if (hasMoreStarred) {
                                        item(key = "profile_starred_load_more", contentType = "load_more") {
                                            LaunchedEffect(starred.size, hasMoreStarred) {
                                                if (!isLoadingMoreStarred && hasMoreStarred) {
                                                    isLoadingMoreStarred = true
                                                    container.repository.loadMoreUserStarredRepositories(login)
                                                        .onSuccess { updated ->
                                                            starred = updated
                                                            hasMoreStarred = container.repository.hasMoreUserStarredRepositories(login)
                                                        }
                                                        .onFailure {
                                                            hasMoreStarred = false
                                                        }
                                                    isLoadingMoreStarred = false
                                                }
                                            }
                                            Box(
                                                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                MaxxingWavyProgress()
                                            }
                                        }
                                    }
                                }
                            }
                            ProfileTab.ACTIVITY -> {
                                if (events.isEmpty()) {
                                    item(key = "empty_activity") { ProfileEmptyNotice(strings.noRecentPublicActivity) }
                                } else {
                                    items(events, key = { "pe_${it.id}" }, contentType = { "event" }) { ev ->
                                        ActivityEventCard(
                                            event = ev,
                                            onClick = {
                                                val num = ev.targetIssueNumber
                                                if (num != null && ev.repoOwner.isNotBlank()) {
                                                    onOpenIssueOrPull(IssuePullTarget(ev.repoOwner, ev.repoName, num, ev.detailTitle))
                                                } else if (ev.kind == ActivityEventKind.FORK && !ev.detailTitle.isNullOrBlank() && '/' in ev.detailTitle!!) {
                                                    val forkFull = ev.detailTitle!!.trim()
                                                    onOpenRepo(
                                                        RepoSummary(
                                                            id = forkFull,
                                                            name = forkFull.substringAfter('/'),
                                                            owner = forkFull.substringBefore('/'),
                                                            fullName = forkFull,
                                                            isFork = true
                                                        )
                                                    )
                                                } else if (ev.repoOwner.isNotBlank()) {
                                                    onOpenRepo(
                                                        RepoSummary(
                                                            id = ev.repoFullName,
                                                            name = ev.repoName,
                                                            owner = ev.repoOwner,
                                                            fullName = ev.repoFullName
                                                        )
                                                    )
                                                }
                                            }
                                        )
                                    }
                                }
                            }
                            ProfileTab.FOLLOWERS -> {
                                if (followers.isEmpty()) {
                                    item(key = "empty_followers") { ProfileEmptyNotice(strings.noFollowersYet) }
                                } else {
                                    items(followers, key = { "fl_${it.login}" }, contentType = { "user" }) { user ->
                                        UserSummaryCard(user = user, onClick = { onOpenUser(user.login) })
                                    }
                                }
                            }
                            ProfileTab.FOLLOWING -> {
                                if (following.isEmpty()) {
                                    item(key = "empty_following") { ProfileEmptyNotice(strings.notFollowingAnyoneYet) }
                                } else {
                                    items(following, key = { "fg_${it.login}" }, contentType = { "user" }) { user ->
                                        UserSummaryCard(user = user, onClick = { onOpenUser(user.login) })
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun UserSummaryCard(
    user: UserSummary,
    onClick: () -> Unit
) {
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            UserAvatar(user.avatarUrl, user.login, sizeDp = 40)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "@${user.login}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                if (user.htmlUrl.isNotBlank()) {
                    Text(
                        text = user.htmlUrl,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun AchievementBadge(
    achievement: Achievement,
    onError: () -> Unit
) {
    val context = LocalPlatformContext.current
    val request = remember(achievement.imageUrl, context) {
        ImageRequest.Builder(context)
            .data(achievement.imageUrl)
            .crossfade(false)
            .build()
    }
    Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
        AsyncImage(
            model = request,
            contentDescription = achievementAccessibilityLabel(achievement),
            contentScale = ContentScale.Fit,
            onError = { onError() },
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
        )
        val tier = achievement.tier?.trim()?.takeIf { it.isNotEmpty() }
        if (tier != null) {
            Text(
                text = tier,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer)
                    .padding(horizontal = 4.dp, vertical = 1.dp)
                    .clearAndSetSemantics {}
            )
        }
    }
}

@Composable
private fun MetaRow(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ProfileEmptyNotice(message: String) {
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(20.dp)
        )
    }
}
