package ee.schimke.composeai.uibuilder

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import de.infix.testBalloon.framework.core.testSuite
import dev.snipme.highlights.model.SyntaxThemes
import ee.schimke.composeai.uibuilder.codegen.codeColor
import ee.schimke.composeai.uibuilder.codegen.highlightKotlin
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The Code pane's highlighter contract, not the tokenizer's spans (the library's concern): the text
 * is untouched, colours are opaque, and nothing the highlighter does can take the pane down.
 */
val UiBuilderCodeHighlightingTest by testSuite {
  test("the highlighted text is the source, unchanged") {
    // The pane shows generated Kotlin, and a highlighter that dropped or reordered a character
    // would be showing source the export does not write.
    assertEquals(kotlin, highlightKotlin(kotlin, theme).text)
  }

  test("something is styled") {
    val styles = highlightKotlin(kotlin, theme).spanStyles

    assertTrue(styles.isNotEmpty(), "no spans over a keyword, a string and a comment")
  }

  test("every colour is opaque") {
    // `Highlights` reports 0xRRGGBB and `Color(Int)` reads ARGB, so colours must get an alpha or
    // text renders invisible.
    val colors = highlightKotlin(kotlin, theme).spanStyles.mapNotNull { it.item.color }

    assertTrue(colors.isNotEmpty(), "no coloured spans to check")
    assertTrue(colors.all { it.alpha == 1f }, "transparent spans: $colors")
    assertEquals(Color(0xFFEDEDED), theme.codeColor())
  }

  test("empty source is not an error") {
    // The pane composes before a design has generated anything, and on a document whose export
    // emitted nothing.
    assertEquals(AnnotatedString(""), highlightKotlin("", theme))
  }

  test("text the tokenizer cannot make sense of still renders") {
    val broken = "fun ( { \"unterminated /* @@@"

    assertEquals(broken, highlightKotlin(broken, theme).text)
  }
}

private val theme = SyntaxThemes.darcula(darkMode = true)

private val kotlin =
  """
  package generated.uibuilder

  @Composable
  fun AgentScreen() {
    Column {
      // a comment
      Text("heading")
    }
  }
  """
    .trimIndent()
