package ee.schimke.composeai.uibuilder.export

import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.remotecompose.json.RemoteComposeJson
import kotlin.test.*

/**
 * What the recipe engine writes compiles with the released authoring-JSON compiler, as the server
 * compiles it. Whether a recipe matches its component is the owning catalog's test.
 */
val RemoteJsonRecipeCompileTest by testSuite {
  test("recipe output compiles") {
    listOf(
        remoteM3CaptureCard(),
        remoteM3CaptureCard(density = 2),
        remoteM3CaptureCard(checked = false),
        remoteM3CaptureCard(bound = true),
        remoteM3SeededCard(),
      )
      .forEach { document ->
        val result = RemoteDocumentJsonExporter.export(document, remoteJsonRecipesFixture)
        assertIs<RemoteDocumentJsonExporter.Result.Emitted>(result, "$result")
        assertTrue(RemoteComposeJson.compile(result.source).isNotEmpty())
      }
  }

  test("ha-cards shaped recipe output compiles") {
    haCardsFixtures().forEach { document ->
      val result = RemoteDocumentJsonExporter.export(document, haCardsRecipeBook)
      assertIs<RemoteDocumentJsonExporter.Result.Emitted>(result, "${document.id}: $result")
      assertTrue(RemoteComposeJson.compile(result.source).isNotEmpty(), document.id)
    }
  }
}
