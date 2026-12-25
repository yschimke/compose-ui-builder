package ee.schimke.composeai.uibuilder

import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.capability.CapabilityCatalogParser
import ee.schimke.composeai.uibuilder.editor.EditorPropertyControl
import ee.schimke.composeai.uibuilder.editor.UiBuilderEditorEvent
import ee.schimke.composeai.uibuilder.editor.UiBuilderEditorReducer
import ee.schimke.composeai.uibuilder.export.UiBuilderReducer
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Layout is authored through catalog properties: numeric `…Dp` properties get ranges from their
 * unit, and `"object"` properties like `contentPadding` get typed editors.
 */
val EditorLayoutPropertyTest by testSuite {
  test("a dimension named in dp is a number field rather than unsupported") {
    // The unit in the name is enough for a range.
    val spacing = assertNotNull(field("discover-grid", "verticalSpacingDp"))

    assertEquals(EditorPropertyControl.Number, spacing.control)
    val bounds = assertNotNull(spacing.numberBounds)
    assertTrue(bounds.maximum >= 1024.0)
  }

  test("a search bar's corner is offered now that everything reads it") {
    // `m3/search-bar.shapeDp` is offered because both renderer and emitter now draw it.
    val shape = assertNotNull(field("search-bar", "shapeDp"))
    assertEquals(EditorPropertyControl.Number, shape.control)

    val tonal = assertNotNull(field("search-bar", "tonalElevationDp"))
    assertEquals(EditorPropertyControl.Number, tonal.control)
  }

  test("arrangement spacing may be negative, padding may not") {
    // Negative spacing (overlap) is allowed: `Arrangement.spacedBy` and the exporter take signed
    // values.
    val spacing = assertNotNull(field("discover-grid", "verticalSpacingDp"))
    assertTrue(assertNotNull(spacing.numberBounds).minimum < 0.0)

    val overlapped =
      reducer.reduce(
        reducer.initial(document, selectedNodeId = "discover-grid"),
        UiBuilderEditorEvent.CommitProperty("discover-grid", "verticalSpacingDp", "-8"),
      )
    assertIs<CommandOutcome.Accepted>(overlapped.lastOutcome)

    // A padding edge keeps its floor: there is no such thing as negative space around content.
    val edge = assertNotNull(field("discover-grid", "contentPadding.topDp"))
    assertEquals(0.0, assertNotNull(edge.numberBounds).minimum)
  }

  test("an explicit override still beats the rule") {
    // `m3/text.fontSizeSp` is registered at 1..512 and must not be widened by anything generic.
    val fontSize = assertNotNull(field("search-placeholder", "fontSizeSp"))
    val bounds = assertNotNull(fontSize.numberBounds)

    assertEquals(1.0, bounds.minimum)
    assertEquals(512.0, bounds.maximum)
  }

  test("content padding is four number fields, not one refusal") {
    val edges = fields("discover-grid").filter { it.name.startsWith("contentPadding.") }

    assertEquals(
      listOf(
        "contentPadding.startDp",
        "contentPadding.topDp",
        "contentPadding.endDp",
        "contentPadding.bottomDp",
      ),
      edges.map { it.name },
    )
    assertTrue(edges.all { it.control == EditorPropertyControl.Number })
    // The authored value on this node is 0/0/0/88, and each edge shows its own number.
    assertEquals("88", edges.last().value)
    assertEquals("0", edges.first().value)
  }

  test("editing one edge keeps the others") {
    // The wire carries one padding value, not four numbers, so a commit that dropped the edges it
    // was not asked about would silently reset three sides of the screen.
    val edited =
      reducer.reduce(
        reducer.initial(document, selectedNodeId = "discover-grid"),
        UiBuilderEditorEvent.CommitProperty("discover-grid", "contentPadding.topDp", "24"),
      )

    val padding =
      assertNotNull(edited.document.nodes.getValue("discover-grid").properties["contentPadding"])
        .jsonObject
    assertEquals("padding", padding.getValue("type").jsonPrimitive.content)
    // The edited edge is written as the number its type declares; the three it carries keep the
    // spelling the document already had, rather than being rewritten on the way past.
    assertEquals("24.0", padding.getValue("topDp").jsonPrimitive.content)
    assertEquals("88", padding.getValue("bottomDp").jsonPrimitive.content)
    assertEquals("0", padding.getValue("startDp").jsonPrimitive.content)
    assertEquals("0", padding.getValue("endDp").jsonPrimitive.content)
  }

  test("the adaptive grid's cell width is editable and keeps its own floor") {
    val columns = assertNotNull(field("discover-grid", "columns.minimumCellWidthDp"))
    assertEquals(EditorPropertyControl.Number, columns.control)
    assertEquals("362.0", columns.value)

    // A grid of zero-width cells is not a grid, and the edge carries its own minimum rather than
    // inheriting padding's zero.
    val rejected =
      reducer.reduce(
        reducer.initial(document, selectedNodeId = "discover-grid"),
        UiBuilderEditorEvent.CommitProperty("discover-grid", "columns.minimumCellWidthDp", "0"),
      )
    val outcome = assertIs<CommandOutcome.Rejected>(assertNotNull(rejected.lastOutcome))
    assertTrue(outcome.message.contains("1..4096"), outcome.message)
  }

  test("an object shape the editor does not author stays refused") {
    // `itemSpans` maps child ids to spans. There is no honest four-field control for it, and
    // guessing one would be worse than saying so.
    assertNull(field("discover-grid", "itemSpans.startDp"))
    val itemSpans = assertNotNull(field("discover-grid", "itemSpans"))
    assertEquals(EditorPropertyControl.Unsupported, itemSpans.control)
  }
}

private val catalog by lazy {
  CapabilityCatalogParser.parse(resource("/m3-catalog-capabilities-v1.json"))
}

private val reducer by lazy {
  UiBuilderEditorReducer(catalog)
}

private val document by lazy {
  UiBuilderReducer.replay(
      Json.parseToJsonElement(resource("/jetcaster-discover-operations-v1.json")).jsonObject,
    )
    .document
}

private fun fields(nodeId: String) =
  reducer.propertyFields(reducer.initial(document, selectedNodeId = nodeId))

private fun field(nodeId: String, name: String) = fields(nodeId).firstOrNull { it.name == name }

private fun resource(path: String): String =
  checkNotNull(object {}.javaClass.getResource(path)).readText()
