package ee.schimke.composeai.uibuilder

import androidx.compose.material3.Text
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runComposeUiTest
import de.infix.testBalloon.framework.core.testSuite

/**
 * The harness itself: a scene composes and a node can be found. If this fails, nothing else in the
 * UI suite means anything.
 */
@OptIn(ExperimentalTestApi::class)
val ComposeUiTestHarnessTest by testSuite {
  test("the compose test scene composes and can be queried") {
    runComposeUiTest {
      setContent { Text("harness is up") }
      onNodeWithText("harness is up").assertIsDisplayed()
    }
  }
}
