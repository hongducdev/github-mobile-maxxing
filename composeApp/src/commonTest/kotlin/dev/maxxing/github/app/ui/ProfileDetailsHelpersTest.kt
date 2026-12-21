package dev.maxxing.github.app.ui

import dev.maxxing.github.model.SocialAccount
import dev.maxxing.github.model.UserProfile
import dev.maxxing.github.ui.i18n.EnglishStrings
import dev.maxxing.github.ui.i18n.JapaneseStrings
import dev.maxxing.github.ui.i18n.SimplifiedChineseStrings
import dev.maxxing.github.ui.i18n.TraditionalChineseStrings
import kotlin.test.Test
import kotlin.test.assertEquals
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
    fun followerSummaryMatchesWebStyleInAllFourLocales() {
        assertEquals(
            "71 followers · 63 following",
            profileFollowerSummary(baseProfile, EnglishStrings)
        )
        assertEquals(
            "フォロワー 71 · フォロー中 63",
            profileFollowerSummary(baseProfile, JapaneseStrings)
        )
        assertEquals(
            "71 关注者 · 63 关注中",
            profileFollowerSummary(baseProfile, SimplifiedChineseStrings)
        )
        assertEquals(
            "71 關注者 · 63 關注中",
            profileFollowerSummary(baseProfile, TraditionalChineseStrings)
        )
        assertEquals(
            "71 followers" to "63 following",
            profileFollowerSummaryParts(baseProfile, EnglishStrings)
        )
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
        assertEquals("Developer Program Member", EnglishStrings.profileHighlightDeveloperProgram)
        assertEquals("Campus Expert", EnglishStrings.profileHighlightCampusExpert)
        assertEquals("GitHub Star", EnglishStrings.profileHighlightGitHubStar)

        val nonEnglish = locales.drop(1)
        for (strings in nonEnglish) {
            assertTrue(strings.profileWebsiteLabel != EnglishStrings.profileWebsiteLabel)
            assertTrue(strings.profileEmailLabel != EnglishStrings.profileEmailLabel)
            assertTrue(strings.profileSendEmail != EnglishStrings.profileSendEmail)
            assertTrue(strings.profileHighlightDeveloperProgram != EnglishStrings.profileHighlightDeveloperProgram)
            assertTrue(strings.profileHighlightCampusExpert != EnglishStrings.profileHighlightCampusExpert)
            assertTrue(strings.profileHighlightGitHubStar != EnglishStrings.profileHighlightGitHubStar)
        }
    }

    @Test
    fun mailtoUriOnlyAcceptsPlausibleEmailAddresses() {
        assertEquals("mailto:octo@example.com", profileMailtoUri("  octo@example.com "))
        assertNull(profileMailtoUri(null))
        assertNull(profileMailtoUri(""))
        assertNull(profileMailtoUri("   "))
        assertNull(profileMailtoUri("not-an-email"))
        assertNull(profileMailtoUri("@example.com"))
        assertNull(profileMailtoUri("octo@"))
        assertNull(profileMailtoUri("octo @example.com"))
        assertNull(profileMailtoUri("octo@example.com\nBcc: evil@example.com"))
    }

    @Test
    fun websiteUrlAddsHttpsOnlyWhenSchemeMissing() {
        assertEquals("https://kernel.org", profileWebsiteUrl("kernel.org"))
        assertEquals("https://kernel.org", profileWebsiteUrl("  https://kernel.org "))
        assertEquals("http://kernel.org", profileWebsiteUrl("http://kernel.org"))
    }
}
