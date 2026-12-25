package ee.schimke.composeai.uibuilder

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runDesktopComposeUiTest
import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.editor.CANVAS_ZOOM_CONTROLS_TAG
import ee.schimke.composeai.uibuilder.editor.CanvasZoomControls
import kotlin.test.assertEquals

/**
 * The zoom bar keeps one width at every scale. Whether a canvas lane fits beside it decides the
 * room Fit leaves, so a bar that narrowed with its label (100% to 99%) could flip the lane between
 * rows, and the scale with it, on every frame.
 */
@OptIn(ExperimentalTestApi::class)
val CanvasZoomControlsWidthTest by testSuite {
  test("the zoom bar is as wide at every scale") {
    runDesktopComposeUiTest {
      var scale by mutableFloatStateOf(1f)
      setContent { CanvasZoomControls(scale = scale, fitting = true, onZoomChanged = {}) }
      fun width() =
        onNodeWithTag(CANVAS_ZOOM_CONTROLS_TAG).getUnclippedBoundsInRoot().let {
          it.right - it.left
        }
      val widths =
        listOf(1f, 0.99f, 0.1f, 4f).map {
          scale = it
          waitForIdle()
          width()
        }
      assertEquals(1, widths.distinct().size, "widths at 100%, 99%, 10% and 400%: $widths")
    }
  }
}
