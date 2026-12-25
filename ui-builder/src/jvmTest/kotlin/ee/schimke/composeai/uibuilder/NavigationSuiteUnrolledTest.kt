@file:OptIn(ExperimentalTestApi::class)

package ee.schimke.composeai.uibuilder

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredHeightIn
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.canvas.CanvasExtentLayout
import ee.schimke.composeai.uibuilder.canvas.UiBuilderSurface
import ee.schimke.composeai.uibuilder.preview.designFixtureDocument

/**
 * The Google tablet samples open in the visual editor. Each is an `m3/navigation-suite-scaffold`,
 * drawn on the canvas as a rail in a `Row`; measured against unbounded height, the rail must not
 * request an infinite layout.
 */
val NavigationSuiteUnrolledTest by testSuite {
  test("play opens on the canvas") {
    opensUnrolled("google-play-tablet", "Games")
  }

  test("gmail opens on the canvas") {
    opensUnrolled("google-gmail-tablet", "Inbox")
  }

  test("photos opens on the canvas") {
    opensUnrolled("google-photos-tablet", "Photos")
  }

  test("calendar opens on the canvas") {
    opensUnrolled("google-calendar-tablet", "Week")
  }

  test("keep opens on the canvas") {
    opensUnrolled("google-keep-tablet", "Notes")
  }
}

private fun opensUnrolled(designId: String, label: String) =
  runDesktopComposeUiTest(width = 1280, height = 800) {
    setContent {
      MaterialTheme {
        // The editor's frame as `UiBuilderEditorCanvas` sizes it: the design's width and at least
        // its height, so the extent layout measures against `Constraints.Infinity`.
        Box(
          Modifier.wrapContentSize(Alignment.TopStart, unbounded = true)
            .requiredWidth(1280.dp)
            .requiredHeightIn(min = 800.dp),
        ) {
          CanvasExtentLayout(Modifier.fillMaxSize()) {
            UiBuilderSurface(designFixtureDocument(designId), unrolled = true)
          }
        }
      }
    }
    onAllNodesWithText(label).onFirst().assertIsDisplayed()
  }
