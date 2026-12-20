@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)

package dev.maxxing.github.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.maxxing.github.model.AppLanguage
import dev.maxxing.github.ui.theme.MaxxingTheme
import kotlin.test.Test
import kotlin.test.assertEquals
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
}
