package ee.schimke.composeai.uibuilder

import de.infix.testBalloon.framework.core.TestConfig
import de.infix.testBalloon.framework.core.testScope
import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.editor.ServiceRefusals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking

val ServiceRefusalsTest by
  testSuite(testConfig = TestConfig.testScope(isEnabled = false)) {
    test("a refusal stops later calls, any other failure does not") {
      val refusals = ServiceRefusals()
      var calls = 0

      assertFailsWith<IllegalStateException> {
        refusals.call {
          calls++
          throw IllegalStateException("Error: HTTP 500: boom")
        }
      }
      assertNull(refusals.refusal)
      assertEquals(
        "ok",
        refusals.call {
          calls++
          "ok"
        },
      )

      assertFailsWith<IllegalStateException> {
        refusals.call<String> {
          calls++
          throw IllegalStateException("Error: HTTP 401: authentication is required")
        }
      }
      assertEquals(3, calls)
      // Refused for every document now: nothing more is sent.
      assertFailsWith<IllegalStateException> {
        refusals.call {
          calls++
          "never"
        }
      }
      assertEquals(3, calls)
    }

    test("a forbidden answer without the JavaScript prefix is a refusal too") {
      val refusals = ServiceRefusals()
      assertFailsWith<IllegalStateException> {
        refusals.call<Unit> {
          throw IllegalStateException("HTTP 403: UI-builder export access required")
        }
      }
      assertEquals("HTTP 403: UI-builder export access required", refusals.refusal)
    }

    test("calls sent together before the first answer cost one refused request") {
      runBlocking {
        val refusals = ServiceRefusals()
        var calls = 0
        val answers =
          (1..6)
            .map {
              async {
                runCatching {
                  refusals.call<Unit> {
                    calls++
                    delay(10)
                    throw IllegalStateException("Error: HTTP 401: authentication is required")
                  }
                }
              }
            }
            .awaitAll()
        assertEquals(1, calls)
        assertEquals(6, answers.count { it.isFailure })
      }
    }

    test("after the first success calls run side by side") {
      runBlocking {
        val refusals = ServiceRefusals()
        refusals.call { "first" }
        var inFlight = 0
        var most = 0
        (1..4)
          .map {
            async {
              refusals.call {
                inFlight++
                most = maxOf(most, inFlight)
                delay(10)
                inFlight--
              }
            }
          }
          .awaitAll()
        assertEquals(4, most)
      }
    }

    test("calls queued behind the first run side by side once it succeeds") {
      runBlocking {
        val refusals = ServiceRefusals()
        var inFlight = 0
        var most = 0
        (1..5)
          .map {
            async {
              refusals.call {
                inFlight++
                most = maxOf(most, inFlight)
                delay(10)
                inFlight--
              }
            }
          }
          .awaitAll()
        // The first ran alone; the four queued behind it then ran together.
        assertEquals(4, most)
      }
    }
  }
