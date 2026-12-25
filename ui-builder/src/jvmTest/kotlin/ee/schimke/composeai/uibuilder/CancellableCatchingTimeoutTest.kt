package ee.schimke.composeai.uibuilder

import de.infix.testBalloon.framework.core.TestConfig
import de.infix.testBalloon.framework.core.testScope
import de.infix.testBalloon.framework.core.testSuite
import kotlin.test.assertTrue
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withTimeout

val CancellableCatchingTimeoutTest by
  testSuite(testConfig = TestConfig.testScope(isEnabled = false)) {
    test("an inner timeout is captured as a failure") {
      val result = runCatchingCancellable { withTimeout(10) { awaitCancellation() } }
      assertTrue(result.exceptionOrNull() is TimeoutCancellationException)
    }
  }
