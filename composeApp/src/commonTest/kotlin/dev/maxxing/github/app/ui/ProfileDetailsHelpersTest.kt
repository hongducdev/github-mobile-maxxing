package dev.maxxing.github.app.ui

import androidx.compose.ui.platform.UriHandler
import dev.maxxing.github.model.Achievement
import dev.maxxing.github.model.ProfileHighlightBadge
import dev.maxxing.github.model.SocialAccount
import dev.maxxing.github.model.UserProfile
import dev.maxxing.github.ui.i18n.EnglishStrings
import dev.maxxing.github.ui.i18n.JapaneseStrings
import dev.maxxing.github.ui.i18n.SimplifiedChineseStrings
import dev.maxxing.github.ui.i18n.TraditionalChineseStrings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProfileDetailsHelpersTest {

    private val baseProfile = UserProfile(
        login = "octocat",
        followersCount = 71,
        followingCount = 63
    )

    @Test
    fun socialProviderLabelsCoverKnownBrandsAndUnknownProviders() {
        assertEquals("X", socialProviderLabel("TWITTER"))
        assertEquals("X", socialProviderLabel("twitter"))
        assertEquals("Facebook", socialProviderLabel("FACEBOOK"))
        assertEquals("LinkedIn", socialProviderLabel("LINKEDIN"))
        assertEquals("Bluesky", socialProviderLabel("BLUESKY"))
        assertEquals("Mastodon", socialProviderLabel("MASTODON"))
        assertEquals("Threads", socialProviderLabel("THREADS"))
        assertEquals("Custom Provider", socialProviderLabel("CUSTOM_PROVIDER"))
        assertEquals("Custom Provider", socialProviderLabel("custom-provider"))
        assertEquals("", socialProviderLabel("  "))
    }

    @Test
    fun socialLinksUseDisplayNameThenProviderLabelThenUrl() {
        val profile = baseProfile.copy(
            socialAccounts = listOf(
                SocialAccount("TWITTER", "https://x.com/octocat", "@octocat"),
                SocialAccount("FACEBOOK", "https://facebook.com/octocat", "The Octocat"),
                SocialAccount("LINKEDIN", "https://linkedin.com/in/octocat", null),
                SocialAccount("BLUESKY", "https://bsky.app/profile/octocat", ""),
                SocialAccount("THREADS", "https://threads.net/@octocat", null),
                SocialAccount("", "https://octocat.example", null)
            )
        )

        val links = profileSocialLinks(profile)

        assertEquals(6, links.size)
        assertEquals("@octocat", links[0].label)
        assertEquals("X", links[0].providerLabel)
        assertEquals("X: @octocat", links[0].accessibilityLabel)
        assertEquals("https://x.com/octocat", links[0].url)

        assertEquals("The Octocat", links[1].label)
        assertEquals("Facebook: The Octocat", links[1].accessibilityLabel)

        assertEquals("LinkedIn", links[2].label)
        assertEquals("https://linkedin.com/in/octocat", links[2].url)

        assertEquals("Bluesky", links[3].label)
        assertEquals("Threads", links[4].label)
        assertEquals("Threads", links[4].accessibilityLabel)

        assertEquals("https://octocat.example", links[5].label)
        assertEquals("https://octocat.example", links[5].accessibilityLabel)
    }

    @Test
    fun socialLinksDeduplicateByUrlAndSkipTwitterFallbackWhenAccountExists() {
        val profile = baseProfile.copy(
            twitterUsername = "legacy-handle",
            socialAccounts = listOf(
                SocialAccount("TWITTER", "https://x.com/octocat", "@octocat"),
                SocialAccount("FACEBOOK", "https://octocat.example/", "Site"),
                SocialAccount("LINKEDIN", "https://octocat.example", "Duplicate")
            )
        )

        val links = profileSocialLinks(profile)

        assertEquals(2, links.size)
        assertEquals(listOf("https://x.com/octocat", "https://octocat.example/"), links.map { it.url })
        assertTrue(links.none { it.label == "@legacy-handle" })
    }

    @Test
    fun socialLinksSynthesizeTwitterRowWhenOnlyTwitterUsernameExists() {
        val profile = baseProfile.copy(
            twitterUsername = "  @Octocat ",
            socialAccounts = listOf(
                SocialAccount("BLUESKY", "https://bsky.app/profile/octocat", "Bluesky")
            )
        )

        val links = profileSocialLinks(profile)

        assertEquals(2, links.size)
        assertEquals("BLUESKY", links[0].provider)
        assertEquals("https://bsky.app/profile/octocat", links[0].url)

        assertEquals("TWITTER", links[1].provider)
        assertEquals("X", links[1].providerLabel)
        assertEquals("@Octocat", links[1].label)
        assertEquals("https://x.com/Octocat", links[1].url)
        assertEquals("X: @Octocat", links[1].accessibilityLabel)
    }

    @Test
    fun socialLinksHandleMissingOrBlankTwitterAndEmptyAccounts() {
        assertTrue(profileSocialLinks(baseProfile).isEmpty())
        assertTrue(profileSocialLinks(baseProfile.copy(twitterUsername = "   ")).isEmpty())
        assertTrue(profileSocialLinks(baseProfile.copy(twitterUsername = "@")).isEmpty())

        val blankUrl = baseProfile.copy(
            socialAccounts = listOf(SocialAccount("BLUESKY", "   ", "Blank"))
        )
        assertTrue(profileSocialLinks(blankUrl).isEmpty())
    }

    @Test
    fun socialLinksRenderOnlyHttpUrlsAndRejectNonHttpSchemes() {
        val profile = baseProfile.copy(
            socialAccounts = listOf(
                SocialAccount("TWITTER", "javascript:alert(1)", "Script"),
                SocialAccount("FACEBOOK", "mailto:octo@example.com", "Mail"),
                SocialAccount("LINKEDIN", "//evil.example/in", "Protocol Relative"),
                SocialAccount("BLUESKY", "data:text/html,<script>", "Data"),
                SocialAccount("MASTODON", "https://mastodon.social/@octo", "Mastodon"),
                SocialAccount("THREADS", "http://threads.net/@octo", "Threads")
            )
        )

        val links = profileSocialLinks(profile)

        assertEquals(listOf("https://mastodon.social/@octo", "http://threads.net/@octo"), links.map { it.url })
        assertEquals(listOf("Mastodon", "Threads"), links.map { it.label })
    }

    @Test
    fun twitterFallbackValidatesHandleCharactersAndLength() {
        val invalidHandles = listOf(
            "bad handle",
            "evil/../x",
            "javascript:alert(1)",
            "octo?tab=x",
            "toolonghandle1234567"
        )
        for (handle in invalidHandles) {
            assertTrue(
                profileSocialLinks(baseProfile.copy(twitterUsername = handle)).isEmpty(),
                "expected invalid handle to be skipped: $handle"
            )
        }
        val valid = profileSocialLinks(baseProfile.copy(twitterUsername = " @octo_cat "))
        assertEquals("https://x.com/octo_cat", valid.single().url)
        assertEquals("@octo_cat", valid.single().label)
    }

    @Test
    fun twitterFallbackIsNotUsedWhenAValidTwitterAccountExists() {
        val profile = baseProfile.copy(
            twitterUsername = "legacy",
            socialAccounts = listOf(SocialAccount("TWITTER", "javascript:alert(1)", "Bad"))
        )
        assertEquals("https://x.com/legacy", profileSocialLinks(profile).single().url)
    }

    @Test
    fun highlightsReflectOnlyTrueApiFlags() {
        assertEquals(emptyList(), profileHighlights(baseProfile, EnglishStrings))

        val allFlags = baseProfile.copy(
            isDeveloperProgramMember = true,
            isCampusExpert = true,
            isGitHubStar = true
        )
        val highlights = profileHighlights(allFlags, EnglishStrings)
        assertEquals(
            listOf(
                ProfileHighlightKind.DEVELOPER_PROGRAM,
                ProfileHighlightKind.CAMPUS_EXPERT,
                ProfileHighlightKind.GITHUB_STAR
            ),
            highlights.map { it.kind }
        )
        assertEquals(
            listOf("Developer Program Member", "Campus Expert", "GitHub Star"),
            highlights.map { it.label }
        )

        val single = profileHighlights(baseProfile.copy(isGitHubStar = true), EnglishStrings)
        assertEquals(listOf(ProfileHighlight(ProfileHighlightKind.GITHUB_STAR, "GitHub Star")), single)
    }

    @Test
    fun htmlHighlightsMergeWithFlagsAndDeduplicateByCanonicalKey() {
        val profile = baseProfile.copy(
            isDeveloperProgramMember = true,
            isGitHubStar = true,
            highlightBadges = listOf(
                ProfileHighlightBadge("developer_program_member", "Developer Program Member"),
                ProfileHighlightBadge("github_star", "GitHub Star"),
                ProfileHighlightBadge("pro", "Pro"),
                ProfileHighlightBadge("security_bug_bounty_hunter", "Security Bug Bounty Hunter"),
                ProfileHighlightBadge("", "Pro"),
                ProfileHighlightBadge("security_bug_bounty_hunter", "Security Bug Bounty Hunter")
            )
        )

        val highlights = profileHighlights(profile, EnglishStrings)

        assertEquals(
            listOf(
                ProfileHighlight(ProfileHighlightKind.DEVELOPER_PROGRAM, "Developer Program Member"),
                ProfileHighlight(ProfileHighlightKind.GITHUB_STAR, "GitHub Star"),
                ProfileHighlight(ProfileHighlightKind.PRO, "Pro"),
                ProfileHighlight(ProfileHighlightKind.HIGHLIGHT, "Security Bug Bounty Hunter")
            ),
            highlights
        )
        assertEquals("PRO", profileHighlightDisplayLabel(highlights[2]))
        assertEquals("Pro", profileHighlightAccessibilityLabel(highlights[2]))
        assertEquals("Security Bug Bounty Hunter", profileHighlightDisplayLabel(highlights[3]))
        assertEquals("Security Bug Bounty Hunter", profileHighlightAccessibilityLabel(highlights[3]))
    }

    @Test
    fun htmlOnlyHighlightsRenderWithoutGraphqlFlags() {
        val profile = baseProfile.copy(
            highlightBadges = listOf(
                ProfileHighlightBadge("pro", "Pro"),
                ProfileHighlightBadge("campus_expert", "GitHub Campus Expert"),
                ProfileHighlightBadge("security_advisory_credit", "Security advisory credit")
            )
        )

        val highlights = profileHighlights(profile, EnglishStrings)

        assertEquals(
            listOf(
                ProfileHighlight(ProfileHighlightKind.PRO, "Pro"),
                ProfileHighlight(ProfileHighlightKind.CAMPUS_EXPERT, "Campus Expert"),
                ProfileHighlight(ProfileHighlightKind.HIGHLIGHT, "Security advisory credit")
            ),
            highlights
        )
    }

    @Test
    fun nonExactProLabelsAreNotTreatedAsProHighlight() {
        val profile = baseProfile.copy(
            highlightBadges = listOf(
                ProfileHighlightBadge("", "Pro Bono"),
                ProfileHighlightBadge("", "GitHub Pro Trial"),
                ProfileHighlightBadge("pro", "GitHub Pro"),
                ProfileHighlightBadge("", "github pro")
            )
        )

        val highlights = profileHighlights(profile, EnglishStrings)

        assertEquals(
            listOf(
                ProfileHighlight(ProfileHighlightKind.HIGHLIGHT, "Pro Bono"),
                ProfileHighlight(ProfileHighlightKind.HIGHLIGHT, "GitHub Pro Trial"),
                ProfileHighlight(ProfileHighlightKind.PRO, "Pro")
            ),
            highlights
        )
    }

    @Test
    fun followerSummaryMatchesWebStyleInAllFourLocales() {
        fun summary(strings: dev.maxxing.github.ui.i18n.AppStrings): String =
            profileFollowerSummaryParts(baseProfile, strings).let { (followers, following) ->
                "$followers · $following"
            }

        assertEquals("71 followers · 63 following", summary(EnglishStrings))
        assertEquals("フォロワー 71 · フォロー中 63", summary(JapaneseStrings))
        assertEquals("71 关注者 · 63 关注中", summary(SimplifiedChineseStrings))
        assertEquals("71 關注者 · 63 關注中", summary(TraditionalChineseStrings))
        assertEquals(
            "71 followers" to "63 following",
            profileFollowerSummaryParts(baseProfile, EnglishStrings)
        )
    }

    @Test
    fun englishFollowerCountUsesSingularOnlyForOne() {
        assertEquals("0 followers", EnglishStrings.profileFollowersCount(0))
        assertEquals("1 follower", EnglishStrings.profileFollowersCount(1))
        assertEquals("2 followers", EnglishStrings.profileFollowersCount(2))
        assertEquals(
            "1 follower" to "7 following",
            profileFollowerSummaryParts(baseProfile.copy(followersCount = 1, followingCount = 7), EnglishStrings)
        )
        assertEquals("フォロワー 1", JapaneseStrings.profileFollowersCount(1))
        assertEquals("1 关注者", SimplifiedChineseStrings.profileFollowersCount(1))
        assertEquals("1 關注者", TraditionalChineseStrings.profileFollowersCount(1))
    }

    @Test
    fun newProfileStringsArePresentInAllFourLocales() {
        val locales = listOf(
            EnglishStrings,
            JapaneseStrings,
            SimplifiedChineseStrings,
            TraditionalChineseStrings
        )
        for (strings in locales) {
            assertTrue(strings.profileWebsiteLabel.isNotBlank())
            assertTrue(strings.profileEmailLabel.isNotBlank())
            assertTrue(strings.profileSendEmail.isNotBlank())
            assertTrue(strings.profileHighlightDeveloperProgram.isNotBlank())
            assertTrue(strings.profileHighlightCampusExpert.isNotBlank())
            assertTrue(strings.profileHighlightGitHubStar.isNotBlank())
            assertTrue(strings.profileFollowersCount(0).contains("0"))
            assertTrue(strings.profileFollowingCount(0).contains("0"))
        }
        assertEquals("Website", EnglishStrings.profileWebsiteLabel)
        assertEquals("Email", EnglishStrings.profileEmailLabel)
        assertEquals("Send email", EnglishStrings.profileSendEmail)
        assertEquals("Couldn't open email app", EnglishStrings.profileEmailOpenFailed)
        assertEquals("Developer Program Member", EnglishStrings.profileHighlightDeveloperProgram)
        assertEquals("Campus Expert", EnglishStrings.profileHighlightCampusExpert)
        assertEquals("GitHub Star", EnglishStrings.profileHighlightGitHubStar)

        val nonEnglish = locales.drop(1)
        for (strings in nonEnglish) {
            assertTrue(strings.profileWebsiteLabel != EnglishStrings.profileWebsiteLabel)
            assertTrue(strings.profileEmailLabel != EnglishStrings.profileEmailLabel)
            assertTrue(strings.profileSendEmail != EnglishStrings.profileSendEmail)
            assertTrue(strings.profileEmailOpenFailed != EnglishStrings.profileEmailOpenFailed)
            assertTrue(strings.profileHighlightDeveloperProgram != EnglishStrings.profileHighlightDeveloperProgram)
            assertTrue(strings.profileHighlightCampusExpert != EnglishStrings.profileHighlightCampusExpert)
            assertTrue(strings.profileHighlightGitHubStar != EnglishStrings.profileHighlightGitHubStar)
        }
    }

    @Test
    fun mailtoUriOnlyAcceptsPlausibleEmailAddresses() {
        assertEquals("mailto:octo@example.com", profileMailtoUri("  octo@example.com "))
        assertEquals("mailto:octo+tag@example.com", profileMailtoUri("octo+tag@example.com"))
        assertNull(profileMailtoUri(null))
        assertNull(profileMailtoUri(""))
        assertNull(profileMailtoUri("   "))
        assertNull(profileMailtoUri("not-an-email"))
        assertNull(profileMailtoUri("@example.com"))
        assertNull(profileMailtoUri("octo@"))
        assertNull(profileMailtoUri("octo @example.com"))
        assertNull(profileMailtoUri("octo@example.com\nBcc: evil@example.com"))
        assertNull(profileMailtoUri("octo@example.com?bcc=evil@example.com&subject=Phishing"))
        assertNull(profileMailtoUri("octo@example.com&subject=x"))
        assertNull(profileMailtoUri("octo@example.com#fragment"))
        assertNull(profileMailtoUri("a@b,c@d"))
        assertNull(profileMailtoUri("a;b@example.com"))
        assertNull(profileMailtoUri("a/b@example.com"))
        assertNull(profileMailtoUri("a\\b@example.com"))
        assertNull(profileMailtoUri("a\"b@example.com"))
        assertNull(profileMailtoUri("a<b@example.com"))
        assertNull(profileMailtoUri("a>b@example.com"))
        assertNull(profileMailtoUri("a@b@c"))
    }

    @Test
    fun openEmailUriHandlesMissingMailHandlerWithoutThrowing() {
        val opened = mutableListOf<String>()
        val working = object : UriHandler {
            override fun openUri(uri: String) {
                opened += uri
            }
        }
        val failing = object : UriHandler {
            override fun openUri(uri: String) {
                throw IllegalArgumentException("No mail app")
            }
        }

        assertTrue(openEmailUri(working, "mailto:octo@example.com"))
        assertEquals(listOf("mailto:octo@example.com"), opened)
        assertFalse(openEmailUri(failing, "mailto:octo@example.com"))
    }

    @Test
    fun websiteUrlAcceptsOnlyHttpHttpsAndAddsHttpsToHosts() {
        assertEquals("https://kernel.org", profileWebsiteUrl("kernel.org"))
        assertEquals("https://kernel.org", profileWebsiteUrl("  https://kernel.org "))
        assertEquals("http://kernel.org", profileWebsiteUrl("http://kernel.org"))
        assertEquals("https://kernel.org", profileWebsiteUrl("HTTPS://kernel.org"))
        assertEquals("http://kernel.org", profileWebsiteUrl("HTTP://kernel.org"))
        assertEquals("https://Example.COM/Path", profileWebsiteUrl("hTtPs://Example.COM/Path"))
        assertEquals("http://example.com", profileWebsiteUrl("HtTp://example.com"))
        assertEquals("https://httpbin.org", profileWebsiteUrl("httpbin.org"))
        assertEquals("https://httpd.example", profileWebsiteUrl("httpd.example"))
        assertEquals("https://example.com:8443/path", profileWebsiteUrl("https://example.com:8443/path"))

        assertNull(profileWebsiteUrl(""))
        assertNull(profileWebsiteUrl("   "))
        assertNull(profileWebsiteUrl("javascript:alert(1)"))
        assertNull(profileWebsiteUrl("javascript://alert(1)"))
        assertNull(profileWebsiteUrl("mailto:octo@example.com"))
        assertNull(profileWebsiteUrl("data:text/html,<script>alert(1)</script>"))
        assertNull(profileWebsiteUrl("ftp://example.com/file"))
        assertNull(profileWebsiteUrl("//example.com"))
        assertNull(profileWebsiteUrl("https://"))
        assertNull(profileWebsiteUrl("https://user@example.com"))
        assertNull(profileWebsiteUrl("https://exa mple.com"))
        assertNull(profileWebsiteUrl("https://example.com\\@evil.com"))
        assertNull(profileWebsiteUrl("https://example.com:99999"))
        assertNull(profileWebsiteUrl("example.com:8080"))
        assertNull(profileWebsiteUrl("https://-bad.example"))
        assertNull(profileWebsiteUrl("https://example..com"))
    }

    @Test
    fun profileTabsItemIndexAccountsForOptionalLeadingItems() {
        assertEquals(1, profileTabsItemIndex(hasOrganizations = false, hasCalendar = false))
        assertEquals(2, profileTabsItemIndex(hasOrganizations = true, hasCalendar = false))
        assertEquals(2, profileTabsItemIndex(hasOrganizations = false, hasCalendar = true))
        assertEquals(3, profileTabsItemIndex(hasOrganizations = true, hasCalendar = true))
    }

    @Test
    fun achievementAccessibilityLabelsIncludeNormalizedTier() {
        val image = "https://github.githubassets.com/assets/quickdraw.png"
        assertEquals(
            "Quickdraw x3",
            achievementAccessibilityLabel(Achievement("Quickdraw", "x3", image))
        )
        assertEquals(
            "Quickdraw x2",
            achievementAccessibilityLabel(Achievement("  Quickdraw  ", " X2 ", image))
        )
        assertEquals(
            "Quickdraw",
            achievementAccessibilityLabel(Achievement("Quickdraw", null, image))
        )
        assertEquals(
            "Quickdraw",
            achievementAccessibilityLabel(Achievement("Quickdraw", "   ", image))
        )
        assertEquals(
            "x2",
            achievementAccessibilityLabel(Achievement("   ", "x2", image))
        )
    }

    @Test
    fun followButtonOnlyShowsForOtherUsers() {
        assertTrue(shouldShowProfileFollowButton(baseProfile, isSelf = false))
        assertFalse(shouldShowProfileFollowButton(baseProfile, isSelf = true))
        assertFalse(shouldShowProfileFollowButton(baseProfile.copy(isOrganization = true), isSelf = false))
        assertFalse(shouldShowProfileFollowButton(baseProfile.copy(isOrganization = true), isSelf = true))
    }

    @Test
    fun visibleProfileAchievementsHideOrganizationsAndInvalidEntries() {
        val valid = Achievement("Quickdraw", null, "https://github.githubassets.com/assets/quickdraw.png")
        val noImage = Achievement("Pull Shark", "x2", " ")
        val noTitle = Achievement("  ", "x3", "https://github.githubassets.com/assets/pull-shark.png")

        assertEquals(
            listOf(valid),
            visibleProfileAchievements(
                baseProfile.copy(achievements = listOf(valid, noImage, noTitle))
            )
        )
        assertTrue(
            visibleProfileAchievements(
                baseProfile.copy(isOrganization = true, achievements = listOf(valid))
            ).isEmpty()
        )
        assertTrue(visibleProfileAchievements(baseProfile).isEmpty())
    }
}
