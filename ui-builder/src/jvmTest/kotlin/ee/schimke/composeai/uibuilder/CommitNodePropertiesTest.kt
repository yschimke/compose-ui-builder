package ee.schimke.composeai.uibuilder

import ee.schimke.composeai.uibuilder.capability.CapabilityCatalogParser
import ee.schimke.composeai.uibuilder.editor.UiBuilderEditorEvent
import ee.schimke.composeai.uibuilder.editor.UiBuilderEditorReducer
import ee.schimke.composeai.uibuilder.export.UiBuilderDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * An edit made on a node directly (a timeline bar's window) writes that node alone: the inspector's
 * commit also writes every selected node declaring the property, which a drag must not.
 */
class CommitNodePropertiesTest {
  private val catalog =
    CapabilityCatalogParser.parse(
      syntheticCatalogJson(
        "wff-watchface",
        buildJsonObject { put("platform", "watchface") },
        listOf(
          syntheticComponent(
            "wff/scene",
            "Watch face",
            "Scaffold",
            slots = listOf(syntheticSlot("content", max = null)),
          ),
          syntheticComponent("wff/part-draw", "PartDraw", "Leaf") {
            p("label", "string")
            p("note", "string")
          },
        ),
      ),
    )
  private val reducer = UiBuilderEditorReducer(catalog)

  private val document =
    Json.decodeFromString(
      UiBuilderDocument.serializer(),
      """{"schema":"compose-ui-builder-document/v1-candidate","id":"face","title":"Face",
        "revision":0,"catalogPin":{"systemId":"wff-watchface","catalogRevision":"synthetic","capabilityDigest":"synthetic","nativeRuntimeId":"candidate"},"environment":{"widthDp":227,"heightDp":227,"density":2.0,"theme":"dark","dynamicColor":false,"locale":"en-US","fontScale":1,"layoutDirection":"ltr","windowPosture":"flat","browserZoomPercent":100,"fixedTime":"2024-05-16T10:08:32Z","animations":"settled","networkAccess":false,"exportDevices":["id:wearos_large_round"]},
        "stateVariables":{},"roots":["scene"],"nodes":{
          "scene":{"id":"scene","componentId":"wff/scene","slots":{"content":["a","b"]}},
          "a":{"id":"a","componentId":"wff/part-draw","properties":{"label":{"type":"string","value":"ten"},"note":{"type":"string","value":"first"}}},
          "b":{"id":"b","componentId":"wff/part-draw","properties":{"label":{"type":"string","value":"twenty"}}}}}""",
    )

  private fun UiBuilderDocument.label(id: String) =
    ((nodes.getValue(id).properties["label"] as JsonObject)["value"])!!.jsonPrimitive.content

  @Test
  fun `the inspector's commit writes the selection too`() {
    val state = reducer.initial(document, selectedNodeId = "b")
    val edited = reducer.reduce(state, UiBuilderEditorEvent.CommitProperty("a", "label", "thirty"))
    assertEquals("thirty" to "thirty", edited.document.label("a") to edited.document.label("b"))
  }

  @Test
  fun `a node's own commit writes that node alone and keeps the selection`() {
    val state = reducer.initial(document, selectedNodeId = "b")
    val edited =
      reducer.reduce(
        state,
        UiBuilderEditorEvent.CommitNodeProperties("a", mapOf("label" to "thirty")),
      )
    assertEquals("thirty" to "twenty", edited.document.label("a") to edited.document.label("b"))
    assertEquals(listOf("b"), edited.selection)
  }

  @Test
  fun `a node's properties commit as one edit, undone together`() {
    val state = reducer.initial(document, selectedNodeId = "b")
    val edited =
      reducer.reduce(
        state,
        UiBuilderEditorEvent.CommitNodeProperties(
          "a",
          mapOf("label" to "thirty", "note" to "second"),
        ),
      )
    val note = { d: UiBuilderDocument ->
      ((d.nodes.getValue("a").properties["note"] as JsonObject)["value"])!!.jsonPrimitive.content
    }
    assertEquals("thirty" to "second", edited.document.label("a") to note(edited.document))
    val undone = reducer.reduce(edited, UiBuilderEditorEvent.Undo)
    assertEquals("ten" to "first", undone.document.label("a") to note(undone.document), "one undo")
  }

  @Test
  fun `a redone node edit keeps the viewer's selection`() {
    val state = reducer.initial(document, selectedNodeId = "b")
    val edited =
      reducer.reduce(
        state,
        UiBuilderEditorEvent.CommitNodeProperties("a", mapOf("label" to "thirty")),
      )
    val undone = reducer.reduce(edited, UiBuilderEditorEvent.Undo)
    val redone = reducer.reduce(undone, UiBuilderEditorEvent.Redo)
    assertEquals("thirty", redone.document.label("a"))
    assertEquals(listOf("b"), redone.selection)
  }
}
