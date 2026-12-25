package ee.schimke.composeai.uibuilder

import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.editor.UiBuilderAgentPreferences
import kotlin.test.assertEquals

val UiBuilderAgentPreferencesTest by testSuite {
  test("document instructions override general instructions and blank restores them") {
    val general = UiBuilderAgentPreferences(generalInstructions = "Use the brand colors")
    assertEquals("Use the brand colors", general.instructions())
    assertEquals(
      "Keep this screen monochrome",
      general.copy(documentInstructions = "Keep this screen monochrome").instructions(),
    )
    assertEquals("Use the brand colors", general.copy(documentInstructions = "  ").instructions())
  }
}
