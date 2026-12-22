@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)

package dev.maxxing.github.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.maxxing.github.model.AppLanguage
import dev.maxxing.github.model.StarListSummary
import dev.maxxing.github.ui.theme.MaxxingTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class StarListsFilterLayoutTest {

    private val lists = listOf(
        StarListSummary(
            id = "UL_1",
            name = "📱 Mobile",
            slug = "mobile",
            description = "Mobile apps",
            isPrivate = false,
            itemCount = 17
        ),
        StarListSummary(
            id = "UL_2",
            name = "Private list",
            slug = "private-list",
            description = null,
            isPrivate = true,
            itemCount = 0
        )
    )

    private fun SemanticsNode.texts(): List<String> =
        config.getOrNull(SemanticsProperties.Text)?.map(AnnotatedString::text).orEmpty()

    private fun collectNodes(root: SemanticsNode): List<SemanticsNode> =
        listOf(root) + root.children.flatMap(::collectNodes)

    @Test
    fun starListChipsRenderAllOptionLabelsCountsAndLockDescriptionAndSelectList() {
        var selectedId by mutableStateOf<String?>(null)
        val scene = ImageComposeScene(width = 412, height = 120, density = Density(1f)) {
            MaxxingTheme(
                useDynamicColor = false,
                darkThemeOverride = false,
                language = AppLanguage.DEFAULT
            ) {
                Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    StarListFilterRow(
                        starLists = lists,
                        selectedListId = selectedId,
                        onSelectList = { selectedId = it }
                    )
                }
            }
        }
        try {
            scene.render()
            val nodes = scene.semanticsOwners.flatMap { collectNodes(it.rootSemanticsNode) }
            val texts = nodes.flatMap { it.texts() }
            val descriptions = nodes.flatMap {
                it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            }
            assertTrue(texts.contains("All starred"), "All starred chip must be shown: $texts")
            assertTrue(texts.contains("📱 Mobile (17)"), "List chip must include name and count: $texts")
            assertTrue(texts.contains("Private list (0)"), "Private list chip must include count: $texts")
            assertTrue(descriptions.contains("Private"), "Private list must expose a lock description")
            val selectedLabels = nodes
                .filter { it.config.getOrNull(SemanticsProperties.Selected) == true }
                .flatMap { it.texts() }
            assertEquals(listOf("All starred"), selectedLabels, "Only the All chip is selected initially")

            val mobileChip = nodes.firstOrNull { it.texts().contains("📱 Mobile (17)") }
            assertNotNull(mobileChip, "Mobile chip semantics node not found")
            val onClick = mobileChip.config.getOrNull(SemanticsActions.OnClick)
            assertNotNull(onClick, "Mobile chip must be clickable")
            onClick.action?.invoke()

            scene.render()
            assertEquals("UL_1", selectedId)
            val updatedNodes = scene.semanticsOwners.flatMap { collectNodes(it.rootSemanticsNode) }
            val updatedSelectedLabels = updatedNodes
                .filter { it.config.getOrNull(SemanticsProperties.Selected) == true }
                .flatMap { it.texts() }
            assertEquals(listOf("📱 Mobile (17)"), updatedSelectedLabels, "Selecting a chip must move the selected state")
        } finally {
            scene.close()
        }
    }
}
