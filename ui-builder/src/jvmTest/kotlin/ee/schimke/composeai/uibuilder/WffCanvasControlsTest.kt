package ee.schimke.composeai.uibuilder

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.canvas.WffPreviewClockState
import ee.schimke.composeai.uibuilder.editor.WffCanvasControls
import kotlin.test.assertTrue

/**
 * A watch face canvas's mode and clock chips sit above the canvas at a phone's width, not on it.
 */
@OptIn(ExperimentalTestApi::class)
val WffCanvasControlsTest by testSuite {
  test("the canvas starts below the controls, which fit one row on a phone") {
    runDesktopComposeUiTest(width = 412, height = 800) {
      setContent {
        var top by remember { mutableStateOf(0.dp) }
        Box(Modifier.fillMaxSize()) {
          Box(Modifier.fillMaxSize().padding(top = top).testTag("canvas"))
          WffCanvasControls(
            ambient = false,
            onAmbientChange = {},
            clock = remember { WffPreviewClockState() },
            onHeight = { top = it },
            modifier = Modifier.align(Alignment.TopStart),
          )
        }
      }
      waitForIdle()
      val canvas = onNodeWithTag("canvas").getUnclippedBoundsInRoot()
      for (chip in
        listOf(
          "Draw the face interactive",
          "Draw the face ambient",
          "Draw the face at the wall clock",
          "Scrub the preview time",
        )) {
        val bounds = onNodeWithContentDescription(chip).getUnclippedBoundsInRoot()
        assertTrue(bounds.bottom <= canvas.top, "$chip ($bounds) is above the canvas ($canvas)")
        assertTrue(bounds.right - bounds.left >= 48.dp, "$chip ($bounds) keeps its label")
      }
      // One row of chips at 412 dp: the canvas loses one chip's height, not two.
      assertTrue(canvas.top < 80.dp, "the controls take ${canvas.top}")
    }
  }
}
