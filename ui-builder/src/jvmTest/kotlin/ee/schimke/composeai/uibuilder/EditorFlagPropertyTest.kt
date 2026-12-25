package ee.schimke.composeai.uibuilder

import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.capability.CapabilityCatalogParser
import ee.schimke.composeai.uibuilder.editor.EditorPropertyControl
import ee.schimke.composeai.uibuilder.editor.UiBuilderEditorEvent
import ee.schimke.composeai.uibuilder.editor.UiBuilderEditorReducer
import ee.schimke.composeai.uibuilder.export.UiBuilderReducer
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * `["boolean", "string"]` means "a flag, or the name of a state variable". The inspector must read
 * it by membership, like `literalDefault`, so an unbound flag stays editable.
 */
val EditorFlagPropertyTest by testSuite {
  test("a flag that may also name a state variable is still a flag") {
    val field =
      assertNotNull(
        reducer
          .propertyFields(reducer.initial(document, selectedNodeId = "chip-crime"))
          .firstOrNull { it.name == "selected" },
      )

    assertEquals(EditorPropertyControl.Boolean, field.control)
  }

  test("unbinding then toggling is a round trip rather than a one-way door") {
    val bound = reducer.initial(document, selectedNodeId = "chip-crime")
    // The fixture binds this to `stateEquals`, which is what makes the declaration a union.
    assertEquals(
      "stateEquals",
      bound.document.nodes
        .getValue("chip-crime")
        .properties
        .getValue("selected")
        .jsonObject
        .getValue("type")
        .jsonPrimitive
        .content,
    )

    val unbound =
      reducer.reduce(bound, UiBuilderEditorEvent.UnbindProperty("chip-crime", "selected"))
    val literal =
      unbound.document.nodes.getValue("chip-crime").properties.getValue("selected").jsonObject
    assertEquals("bool", literal.getValue("type").jsonPrimitive.content)

    // And the panel can now turn it back on, which before this it could not.
    val toggled =
      reducer.reduce(
        unbound,
        UiBuilderEditorEvent.CommitProperty("chip-crime", "selected", "true"),
      )
    assertEquals(
      "true",
      toggled.document.nodes
        .getValue("chip-crime")
        .properties
        .getValue("selected")
        .jsonObject
        .getValue("value")
        .jsonPrimitive
        .content,
    )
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

private fun resource(path: String): String =
  checkNotNull(object {}.javaClass.getResource(path)).readText()
