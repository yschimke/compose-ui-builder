package ee.schimke.composeai.buildlogic

import de.infix.testBalloon.framework.core.testSuite
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

val PublishedVersionsTest by testSuite {
  val manifest = """{"modules":{"compose-preview-a":"1.0.0","compose-preview-b":"2.0.0"}}"""

  test("no plan publishes everything at the tag") {
    assertEquals("3.0.0", PublishedVersions.resolve("compose-preview-a", "3.0.0", null, ""))
  }

  test("a planned module takes the tag and a skipped one its recorded version") {
    val plan = setOf("compose-preview-a")
    assertEquals("3.0.0", PublishedVersions.resolve("compose-preview-a", "3.0.0", plan, manifest))
    assertEquals("2.0.0", PublishedVersions.resolve("compose-preview-b", "3.0.0", plan, manifest))
  }

  test("a skipped module with no recorded version is an error, not the tag") {
    assertFailsWith<IllegalStateException> {
      PublishedVersions.resolve("compose-preview-c", "3.0.0", emptySet(), manifest)
    }
  }

  test("absent and empty plans are different") {
    assertNull(PublishedVersions.parsePublishSet(null))
    assertEquals(emptySet(), PublishedVersions.parsePublishSet(""))
    assertEquals(setOf("x", "y"), PublishedVersions.parsePublishSet("x, y,"))
  }
}
