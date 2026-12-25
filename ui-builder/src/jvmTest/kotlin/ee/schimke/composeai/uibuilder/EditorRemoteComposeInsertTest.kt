package ee.schimke.composeai.uibuilder

import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.rcplayer.protocol.RcDocument
import ee.schimke.composeai.rcplayer.protocol.RcDocumentCodec
import ee.schimke.composeai.rcplayer.protocol.RcHeader
import ee.schimke.composeai.rcplayer.protocol.RcRemark
import ee.schimke.composeai.rcplayer.protocol.RcVersion
import ee.schimke.composeai.uibuilder.canvas.decodeRemoteComposeDocument
import ee.schimke.composeai.uibuilder.capability.CapabilityCatalogParser
import ee.schimke.composeai.uibuilder.editor.UiBuilderEditorEvent
import ee.schimke.composeai.uibuilder.editor.UiBuilderEditorReducer
import ee.schimke.composeai.uibuilder.export.UiBuilderReducer
import kotlin.io.encoding.Base64
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Adding one of the serving catalog's published Remote Compose documents, so a
 * `remote-compose/document` arrives with real `documentBase64` content rather than empty.
 */
val EditorRemoteComposeInsertTest by testSuite {
  test("an added source lands as a document the renderer can play") {
    val initial = reducer.initial(document, selectedNodeId = "discover-grid")
    val target = assertNotNull(reducer.dropTarget(initial, REMOTE_COMPOSE_DOCUMENT_COMPONENT_ID))

    val inserted =
      reducer.reduce(
        initial,
        UiBuilderEditorEvent.InsertRemoteComposeDocument(source, encoded, target),
      )

    assertIs<CommandOutcome.Accepted>(inserted.lastOutcome)
    val nodeId = assertNotNull(inserted.selectedNodeId)
    val node = inserted.document.nodes.getValue(nodeId)
    assertEquals(REMOTE_COMPOSE_DOCUMENT_COMPONENT_ID, node.componentId)
    val stored =
      node.properties.getValue("documentBase64").jsonObject.getValue("value").jsonPrimitive.content
    assertEquals(encoded, stored)
    assertTrue(decodeRemoteComposeDocument(stored).isSuccess)
  }

  test("bytes that are not a document are refused rather than saved") {
    val initial = reducer.initial(document, selectedNodeId = "discover-grid")
    val target = assertNotNull(reducer.dropTarget(initial, REMOTE_COMPOSE_DOCUMENT_COMPONENT_ID))

    // What a catalog lane answering with an HTML error page looks like by the time it reaches here.
    val refused =
      reducer.reduce(
        initial,
        UiBuilderEditorEvent.InsertRemoteComposeDocument(
          source,
          "PGh0bWw+bm90aGVyZTwvaHRtbD4=",
          target,
        ),
      )

    val outcome = assertIs<CommandOutcome.Rejected>(refused.lastOutcome)
    assertEquals(RejectionCode.INVALID_PROPERTY, outcome.code)
    assertTrue(outcome.message.contains(source.id), outcome.message)
    assertEquals(document.nodes.size, refused.document.nodes.size)
  }

  test("a pointer target remains valid when selection moves during the fetch") {
    val initial = reducer.initial(document, selectedNodeId = "discover-grid")
    val target = assertNotNull(reducer.dropTarget(initial, REMOTE_COMPOSE_DOCUMENT_COMPONENT_ID))
    // The fetch is a round trip, so the selection can move under it. A pointer-resolved target is
    // still the place the author dropped onto and stays valid independently of that selection.
    val moved = reducer.initial(document, selectedNodeId = document.roots.first())
    assertTrue(reducer.dropTarget(moved, REMOTE_COMPOSE_DOCUMENT_COMPONENT_ID) != target)

    val inserted =
      reducer.reduce(
        moved,
        UiBuilderEditorEvent.InsertRemoteComposeDocument(source, encoded, target),
      )

    assertIs<CommandOutcome.Accepted>(inserted.lastOutcome)
    assertEquals(
      inserted.selectedNodeId,
      inserted.document.nodes.getValue(target.nodeId).slots.getValue(target.slot).last(),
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

private val source = RemoteComposeSource("appcard__ideal__default__compact", "App card", "appcard")

private val encoded =
  Base64.Default.encode(
    RcDocumentCodec.encode(
      RcDocument(
        header = RcHeader(RcVersion(0, 1, 0)),
        operations = listOf(RcRemark("published sticker")),
      ),
    ),
  )

private fun resource(path: String): String =
  checkNotNull(object {}.javaClass.getResource(path)).readText()
