@file:OptIn(ExperimentalTestApi::class)

package ee.schimke.composeai.uibuilder

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.editor.UiBuilderEditor
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * The Properties panel for a text in a Wear widget closes when its close button says it will, on
 * both layouts: the wide one keys on whether the inspector is open, the compact one (under 840dp)
 * on which bottom sheet shows.
 */
val WearWidgetTextInspectorCloseTest by testSuite {
  test("the wide layout closes the text's properties") {
    closesAt(width = 1600)
  }

  test("the compact layout closes the text's properties") {
    closesAt(width = 800)
  }
}

private val document = decodeProductionRendererDocument(WIDGET_DOCUMENT)

private val catalog = assertNotNull(productionPreviewCatalog(document))

private fun closesAt(width: Int) =
  runDesktopComposeUiTest(width = width, height = 1000) {
    setContent {
      MaterialTheme {
        UiBuilderEditor(
          document,
          catalog,
          initialSelectedNodeId = "header",
          initialInspectorOpen = true,
        )
      }
    }

    onNodeWithContentDescription("Close Properties", substring = true).performClick()
    waitForIdle()

    assertEquals(
      0,
      onAllNodesWithContentDescription("Close Properties", substring = true)
        .fetchSemanticsNodes()
        .size,
      "the Properties panel is still open after its close button was pressed",
    )
  }
