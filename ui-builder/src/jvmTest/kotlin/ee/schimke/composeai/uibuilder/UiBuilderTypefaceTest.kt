package ee.schimke.composeai.uibuilder

import androidx.compose.material3.Typography
import androidx.compose.ui.text.font.FontFamily
import de.infix.testBalloon.framework.core.testSuite
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

val UiBuilderTypefaceTest by testSuite {
  test("every role takes the family, not just the ones a design happens to use") {
    // Exported code references roles by name, so every one of the fifteen roles must change; a spot
    // check could miss one.
    val base = Typography()
    val applied = base.withFontFamily(FontFamily.Monospace)

    val roles =
      listOf<Pair<String, (Typography) -> androidx.compose.ui.text.TextStyle>>(
        "displayLarge" to { it.displayLarge },
        "displayMedium" to { it.displayMedium },
        "displaySmall" to { it.displaySmall },
        "headlineLarge" to { it.headlineLarge },
        "headlineMedium" to { it.headlineMedium },
        "headlineSmall" to { it.headlineSmall },
        "titleLarge" to { it.titleLarge },
        "titleMedium" to { it.titleMedium },
        "titleSmall" to { it.titleSmall },
        "bodyLarge" to { it.bodyLarge },
        "bodyMedium" to { it.bodyMedium },
        "bodySmall" to { it.bodySmall },
        "labelLarge" to { it.labelLarge },
        "labelMedium" to { it.labelMedium },
        "labelSmall" to { it.labelSmall },
      )

    assertEquals(15, roles.size, "Material 3 publishes fifteen type roles")
    roles.forEach { (name, read) ->
      assertEquals(FontFamily.Monospace, read(applied).fontFamily, "$name kept the default face")
    }
  }

  test("applying a family changes nothing else about the scale") {
    // Size, weight and line height are the type scale; the family is the only thing this replaces.
    val base = Typography()
    val applied = base.withFontFamily(FontFamily.Monospace)

    assertEquals(base.bodyMedium.fontSize, applied.bodyMedium.fontSize)
    assertEquals(base.bodyMedium.lineHeight, applied.bodyMedium.lineHeight)
    assertEquals(base.bodyMedium.fontWeight, applied.bodyMedium.fontWeight)
    assertEquals(base.displayLarge.letterSpacing, applied.displayLarge.letterSpacing)
    assertNotEquals(base.bodyMedium.fontFamily, applied.bodyMedium.fontFamily)
  }
}
