@file:OptIn(ExperimentalTestApi::class)

package ee.schimke.composeai.uibuilder

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runDesktopComposeUiTest
import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.capability.CapabilityCatalogParser
import ee.schimke.composeai.uibuilder.editor.UiBuilderEditor
import ee.schimke.composeai.uibuilder.editor.UiBuilderEditorReducer
import ee.schimke.composeai.uibuilder.export.UiBuilderReducer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/**
 * The pin, driven through the real palette: the star pins, a Pinned shelf appears at the top (the
 * component listed twice), the star flips, and unpinning removes the shelf. The star is found in
 * the unmerged tree, since a row is one merged node and the star must still be reachable.
 */
val PalettePinUiTest by testSuite {
  test("the star pins a component into a shelf at the top") {
    runDesktopComposeUiTest(width = 1600, height = 1050) {
      setContent {
        MaterialTheme {
          UiBuilderEditor(
            document,
            catalog,
            chrome = PointerTestUiBuilderChrome,
            initialComponentsOpen = true,
          )
        }
      }
      waitForIdle()

      // Find the row by search rather than by scrolling for it: the catalog is a long lazy list.
      onNodeWithContentDescription("Component catalog search").performTextInput("Button")
      waitForIdle()
      onNodeWithContentDescription("Pin Button", useUnmergedTree = true).performClick()
      waitForIdle()

      // Clear the search: the shelf is at the top, and its star is now the way back off — which is
      // what says the press landed.
      onNodeWithContentDescription("Component catalog search").performTextClearance()
      waitForIdle()
      onNodeWithText("Pinned").assertExists()
      onNodeWithContentDescription("Unpin Button", useUnmergedTree = true).assertExists()

      // Taking the star off empties the shelf, so the shelf goes with it.
      onNodeWithContentDescription("Unpin Button", useUnmergedTree = true).performClick()
      waitForIdle()
      onNodeWithText("Pinned").assertDoesNotExist()
    }
  }
}

private val catalog by lazy {
  CapabilityCatalogParser.parse(resource("/m3-catalog-capabilities-v1.json"))
}

private val reducer by lazy {
  UiBuilderEditorReducer(catalog)
}

private val document by lazy {
  UiBuilderReducer.replay(
      Json.parseToJsonElement(resource("/jetcaster-discover-operations-v1.json")).jsonObject,
    )
    .document
}

private fun resource(path: String): String =
  checkNotNull(object {}.javaClass.getResource(path)).readText()
