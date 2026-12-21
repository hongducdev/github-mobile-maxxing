package dev.maxxing.github.model

import kotlinx.serialization.Serializable

@Serializable
data class UserSummary(
    val login: String,
    val avatarUrl: String = "",
    val htmlUrl: String = ""
)

@Serializable
data class ViewerProfile(
    val login: String,
    val name: String? = null,
    val avatarUrl: String = "",
    val bio: String? = null,
    val company: String? = null,
    val location: String? = null,
    val followersCount: Int = 0,
    val followingCount: Int = 0,
    val publicReposCount: Int = 0,
    val htmlUrl: String = ""
)

@Serializable
data class OrganizationSummary(
    val login: String,
    val avatarUrl: String = "",
    val description: String? = null
)

@Serializable
data class SocialAccount(
    val provider: String,
    val url: String,
    val displayName: String? = null
)

@Serializable
data class Achievement(
    val title: String,
    val tier: String? = null,
    val imageUrl: String = ""
)

@Serializable
data class ProfileHighlightBadge(
    val id: String,
    val label: String
)

@Serializable
data class UserProfile(
    val login: String,
    val name: String? = null,
    val avatarUrl: String = "",
    val bio: String? = null,
    val company: String? = null,
    val location: String? = null,
    val blogUrl: String? = null,
    val twitterUsername: String? = null,
    val email: String? = null,
    val followersCount: Int = 0,
    val followingCount: Int = 0,
    val publicReposCount: Int = 0,
    val publicGistsCount: Int = 0,
    val isOrganization: Boolean = false,
    val viewerIsFollowing: Boolean = false,
    val createdAt: String = "",
    val htmlUrl: String = "",
    val socialAccounts: List<SocialAccount> = emptyList(),
    val isDeveloperProgramMember: Boolean = false,
    val isCampusExpert: Boolean = false,
    val isGitHubStar: Boolean = false,
    val achievements: List<Achievement> = emptyList(),
    val highlightBadges: List<ProfileHighlightBadge> = emptyList()
)
