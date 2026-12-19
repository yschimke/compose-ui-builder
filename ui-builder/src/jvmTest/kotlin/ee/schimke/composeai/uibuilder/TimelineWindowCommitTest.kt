package ee.schimke.composeai.uibuilder

import ee.schimke.composeai.uibuilder.capability.CapabilityCatalogParser
import ee.schimke.composeai.uibuilder.editor.UiBuilderEditorEvent
import ee.schimke.composeai.uibuilder.editor.UiBuilderEditorReducer
import ee.schimke.composeai.uibuilder.export.UiBuilderDocument
import ee.schimke.composeai.uibuilder.protocol.ExportCapabilitiesV1
import ee.schimke.composeai.uibuilder.service.CurrentM3UiBuilderCatalogExecutor
import ee.schimke.composeai.uibuilder.service.PublishedUiBuilderCatalog
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

/** A timeline drag's window, committed through the reducer with the real rc-watchface catalog. */
class TimelineWindowCommitTest {
  private val fixtures: File =
    generateSequence(File("").absoluteFile) { it.parentFile }
      .map { File(it, "docs/design/fixtures/ui-builder") }
      .first { it.isDirectory }

  private val reducer by lazy {
    val composed =
      assertIs<PublishedUiBuilderCatalog.Result.Composed>(
        PublishedUiBuilderCatalog.compose(
          File(fixtures, "rc-watchface/ui-builder.json").readText(),
          null,
          ExportCapabilitiesV1.Builder().apply { composeCode = true }.build(),
        ),
      )
    val served =
      CurrentM3UiBuilderCatalogExecutor.Builder()
        .also {
          it.catalogSystemIds = setOf("rc-watchface")
          it.published = mapOf("rc-watchface" to composed.catalog)
        }
        .build()
        .listCatalogs()
        .single { it.benchmark.catalogSystemId == "rc-watchface" }
    UiBuilderEditorReducer(CapabilityCatalogParser.parse(Json.encodeToString(served)))
  }

  private val template =
    Json.decodeFromString(
      UiBuilderDocument.serializer(),
      File(fixtures, "rc-watchface/designs/adaptive-watch-face.json").readText(),
    )

  private fun UiBuilderDocument.value(id: String, name: String) =
    ((nodes.getValue(id).properties[name] as JsonObject)["value"])!!.jsonPrimitive.content.toFloat()

  @Test
  fun `a dragged window is written to the pose`() {
    val state = reducer.initial(template, selectedNodeId = "title-group-inset")
    val edited =
      reducer.reduce(
        state,
        UiBuilderEditorEvent.CommitNodeProperties(
          "steps-inset",
          mapOf("windowStart" to "0.3", "windowEnd" to "0.9"),
        ),
      )
    assertIs<CommandOutcome.Accepted>(edited.lastOutcome, edited.lastOutcome.toString())
    assertEquals(0.3f, edited.document.value("steps-inset", "windowStart"))
    assertEquals(0.9f, edited.document.value("steps-inset", "windowEnd"))
    assertEquals(0.7f, edited.document.value("title-group-inset", "windowEnd"), "the selection")
  }
}
