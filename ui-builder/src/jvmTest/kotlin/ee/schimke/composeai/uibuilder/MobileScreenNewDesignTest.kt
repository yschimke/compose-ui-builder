package ee.schimke.composeai.uibuilder

import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.export.UiBuilderNewDesignSeed
import ee.schimke.composeai.uibuilder.protocol.CatalogReferenceV1
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The frame a new Material 3 screen opens on: a phone (`pixel_6`, whose geometry four catalog
 * entries share), not the fixture's 1280x800 at density 1, which no handset has.
 */
val MobileScreenNewDesignTest by testSuite {
  test("a blank screen is created on the pixel 6 frame") {
    val environment = seed("blank").environment

    assertEquals("411", environment.getValue("widthDp").jsonPrimitive.content)
    assertEquals("914", environment.getValue("heightDp").jsonPrimitive.content)
    assertEquals("2.625", environment.getValue("density").jsonPrimitive.content)
  }

  /**
   * A device is a frame, not an environment: theme, locale, font scale and direction survive the
   * re-frame.
   */
  test("the rest of the environment survives the frame") {
    val environment = seed("blank").environment

    assertEquals("dark", environment.getValue("theme").jsonPrimitive.content)
    assertEquals("en-US", environment.getValue("locale").jsonPrimitive.content)
    assertEquals("1.0", environment.getValue("fontScale").jsonPrimitive.content)
    assertEquals("ltr", environment.getValue("layoutDirection").jsonPrimitive.content)
  }

  /**
   * The Jetcaster template keeps the fixture's own frame: it exists to show the expanded supporting
   * pane.
   */
  test("the worked template keeps its own canvas") {
    val environment =
      UiBuilderNewDesignSeed.fixtureDocument(
          "screen",
          CatalogReferenceV1("m3-catalog", "candidate", "candidate", "candidate"),
          fixture,
        )
        .environment

    assertEquals("1280", environment.getValue("widthDp").jsonPrimitive.content)
    assertEquals("800", environment.getValue("heightDp").jsonPrimitive.content)
  }
}

private val fixture by lazy {
  Json.parseToJsonElement(resource("/jetcaster-discover-operations-v1.json")).jsonObject
}

private fun seed(templateId: String) =
  publishedTestSeed(
    systemId = "m3-catalog",
    templateId = templateId,
    designId = "screen",
    catalogRevision = "candidate",
    nativeRuntimeId = "candidate",
  )

private fun resource(path: String): String =
  checkNotNull(object {}.javaClass.getResource(path)).readText()
