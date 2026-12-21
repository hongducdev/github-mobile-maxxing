@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)

package dev.maxxing.github.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import dev.maxxing.github.model.AppLanguage
import dev.maxxing.github.ui.components.MaxxingPredictiveBackContainer
import dev.maxxing.github.ui.theme.MaxxingTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class RepoLocalFilterLayoutTest {

    @Test
    fun localFilterFieldSpansFullWidthInAllLanguages() {
        for (language in AppLanguage.entries) {
            for (widthDp in listOf(360, 412)) {
                var fieldBounds: Rect? = null
                val focusRequester = FocusRequester()
                val scene = ImageComposeScene(
                    width = widthDp,
                    height = 120,
                    density = Density(1f)
                ) {
                    MaxxingTheme(
                        useDynamicColor = false,
                        darkThemeOverride = false,
                        language = language
                    ) {
                        Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                            RepoLocalFilterField(
                                value = "maxx",
                                onValueChange = {},
                                onClear = {},
                                onSearch = {},
                                visibleCount = 2,
                                totalCount = 5,
                                focusRequester = focusRequester,
                                modifier = Modifier.onGloballyPositioned { coords ->
                                    fieldBounds = coords.boundsInRoot()
                                }
                            )
                        }
                    }
                }
                try {
                    scene.render()
                } finally {
                    scene.close()
                }
                val bounds = assertNotNull(fieldBounds)
                assertEquals(
                    (widthDp - 32).toFloat(),
                    bounds.width,
                    "Filter field should fill its container at ${widthDp}dp ($language)"
                )
                assertTrue(bounds.height > 0f, "Filter field should have a visible height ($language)")
            }
        }
    }

    @Test
    fun localFilterFieldShowsUnloadedCountOnceAndKeepsAccessibleClearLabel() {
        var attached = false
        var detached = false
        val texts = mutableListOf<String>()
        val contentDescriptions = mutableListOf<String>()
        val scene = ImageComposeScene(width = 360, height = 120, density = Density(1f)) {
            MaxxingTheme(
                useDynamicColor = false,
                darkThemeOverride = false,
                language = AppLanguage.DEFAULT
            ) {
                Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    RepoLocalFilterField(
                        value = "maxx",
                        onValueChange = {},
                        onClear = {},
                        onSearch = {},
                        visibleCount = 2,
                        totalCount = 5,
                        focusRequester = FocusRequester(),
                        hasUnloadedPages = true,
                        onAttached = { attached = true },
                        onDetached = { detached = true }
                    )
                }
            }
        }
        try {
            scene.render()
            assertTrue(attached, "field attachment must be observable for composition-safe focus")
            assertFalse(detached)
            fun walk(node: SemanticsNode) {
                node.config.getOrNull(SemanticsProperties.Text)?.forEach { texts += it.text }
                node.config.getOrNull(SemanticsProperties.ContentDescription)?.let { contentDescriptions += it }
                node.children.forEach(::walk)
            }
            scene.semanticsOwners.forEach { walk(it.rootSemanticsNode) }
        } finally {
            scene.close()
        }
        assertTrue(detached, "field detachment must be observable")
        assertEquals(
            1,
            texts.count { it == "2/5+" },
            "unloaded Starred pages must be marked once in the suffix; got $texts"
        )
        assertFalse(texts.any { it == "2/5" }, "count must not be duplicated without the unloaded marker")
        assertTrue(contentDescriptions.any { it.isNotBlank() }, "clear button accessibility label must remain")
    }

    @Test
    fun localFilterFocusIsRequestedOnlyAfterFieldAttaches() {
        var requestCount = 0
        var focused = false
        var activeTab by mutableStateOf(RepoListTab.MINE)
        var pendingTab: RepoListTab? by mutableStateOf(RepoListTab.MINE)
        val focusRequester = FocusRequester()
        val scene = ImageComposeScene(width = 360, height = 120, density = Density(1f)) {
            MaxxingTheme(useDynamicColor = false, darkThemeOverride = false) {
                var fieldAttached by remember { mutableStateOf(false) }
                val filterVisible = isRepoLocalFilterOpenForTab(activeTab, isLocalFilterActive = true, query = "")
                LaunchedEffect(activeTab, pendingTab, filterVisible, fieldAttached) {
                    if (
                        shouldRequestRepoLocalFilterFocus(
                            activeTab = activeTab,
                            pendingFocusTab = pendingTab,
                            isFilterVisible = filterVisible,
                            isFieldAttached = fieldAttached
                        )
                    ) {
                        pendingTab = null
                        requestCount++
                        focusRequester.requestFocus()
                    }
                }
                Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    RepoLocalFilterField(
                        value = "",
                        onValueChange = {},
                        onClear = {},
                        onSearch = {},
                        visibleCount = 0,
                        totalCount = 0,
                        focusRequester = focusRequester,
                        modifier = Modifier.onFocusChanged { focused = it.isFocused },
                        onAttached = { fieldAttached = true },
                        onDetached = { fieldAttached = false }
                    )
                }
            }
        }
        try {
            var t = 0L
            repeat(4) {
                scene.render(t).close()
                t += 16_000_000L
            }
            assertEquals(1, requestCount)
            assertTrue(focused, "pending focus must focus the attached filter field")

            activeTab = RepoListTab.STARRED
            repeat(4) {
                scene.render(t).close()
                t += 16_000_000L
            }
            assertEquals(1, requestCount, "tab switch must not issue a spurious focus request")
        } finally {
            scene.close()
        }
    }

    @Test
    fun filterBackHandlerConsumesBeforeTabPredictiveBack() {
        val dispatcher = NavigationEventDispatcher()
        val input = DirectNavigationEventInput()
        dispatcher.addInput(input)
        val owner = object : NavigationEventDispatcherOwner {
            override val navigationEventDispatcher: NavigationEventDispatcher = dispatcher
        }
        var filterOpen by mutableStateOf(true)
        var filterDismissed = 0
        var outerBack = 0
        val scene = ImageComposeScene(width = 360, height = 640, density = Density(1f)) {
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner) {
                MaxxingTheme(useDynamicColor = false, darkThemeOverride = false) {
                    MaxxingPredictiveBackContainer(
                        enabled = true,
                        onBack = { outerBack++ }
                    ) {
                        Box(modifier = Modifier.fillMaxSize()) {
                            val backState = rememberNavigationEventState(NavigationEventInfo.None)
                            NavigationBackHandler(
                                state = backState,
                                isBackEnabled = filterOpen,
                                onBackCompleted = {
                                    filterDismissed++
                                    filterOpen = false
                                }
                            )
                        }
                    }
                }
            }
        }
        try {
            scene.render()
            input.backCompleted()
            scene.render()
            assertEquals(1, filterDismissed, "open local filter must consume system back")
            assertEquals(0, outerBack, "tab predictive back must not fire while filter is open")

            input.backCompleted()
            scene.render()
            assertEquals(1, outerBack, "back after dismissing filter must fall through to tab exit")
        } finally {
            scene.close()
        }
    }
}
