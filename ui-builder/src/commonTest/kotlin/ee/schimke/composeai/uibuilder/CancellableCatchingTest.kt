package ee.schimke.composeai.uibuilder

import de.infix.testBalloon.framework.core.testSuite
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

val CancellableCatchingTest by testSuite {
  test("a value and an ordinary failure are captured") {
    assertEquals(3, runCatchingCancellable { 3 }.getOrNull())
    assertTrue(runCatchingCancellable { error("boom") }.isFailure)
  }

  test("a cancellation is rethrown rather than reported as a failure") {
    assertFailsWith<CancellationException> {
      runCatchingCancellable { throw CancellationException("left the screen") }
    }
  }
}
