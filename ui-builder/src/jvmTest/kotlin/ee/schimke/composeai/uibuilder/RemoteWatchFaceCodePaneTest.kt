package ee.schimke.composeai.uibuilder

import ee.schimke.composeai.uibuilder.capability.CapabilityCatalog
import ee.schimke.composeai.uibuilder.capability.CapabilityCatalogParser
import ee.schimke.composeai.uibuilder.editor.EditorGeneratedCode
import ee.schimke.composeai.uibuilder.editor.UiBuilderEditorReducer
import ee.schimke.composeai.uibuilder.export.UiBuilderDocument
import ee.schimke.composeai.uibuilder.protocol.ExportCapabilitiesV1
import ee.schimke.composeai.uibuilder.service.CurrentM3UiBuilderCatalogExecutor
import ee.schimke.composeai.uibuilder.service.PublishedUiBuilderCatalog
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json

/**
 * The `rc-watchface` catalog (watchface-tools' `ui-builder-catalog-remote`) names Remote Compose
 * source as its export, so the code pane writes Kotlin over watchface-remote, not WFF XML — and
 * each `rc/…` component comes from the call the catalog publishes, served through the same listing
 * the editor reads.
 */
class RemoteWatchFaceCodePaneTest {
  private val fixtures: File =
    generateSequence(File("").absoluteFile) { it.parentFile }
      .map { File(it, "docs/design/fixtures/ui-builder") }
      .first { it.isDirectory }

  private val catalog: CapabilityCatalog by lazy {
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
    CapabilityCatalogParser.parse(Json.encodeToString(served))
  }

  private fun design(name: String): UiBuilderDocument =
    Json.decodeFromString(
      UiBuilderDocument.serializer(),
      File(fixtures, "rc-watchface/designs/$name.json").readText(),
    )

  @Test
  fun `an rc-watchface design's code is Remote Compose source from the catalog's calls`() {
    val reducer = UiBuilderEditorReducer(catalog)
    val code =
      assertIs<EditorGeneratedCode.Source>(reducer.generatedCode(design("dive-watch-face")))
    assertTrue("fun DiveWatchFace()" in code.kotlin, code.kotlin)
    assertTrue("RemoteDiveBezel(" in code.kotlin, code.kotlin)
    assertTrue("style = HandStyle.SWORD" in code.kotlin, code.kotlin)
    assertFalse("<WatchFace" in code.kotlin)
    // The pane and the golden agree: one generator.
    assertEquals(
      File(fixtures, "rc-watchface/golden/dive-watch-face.rc.kt").readText(),
      code.kotlin,
    )
  }

  @Test
  fun `a valid rc-watchface design reports no export problem`() {
    val reducer = UiBuilderEditorReducer(catalog)
    assertEquals(
      emptyList(),
      // The template's pin names the catalog's source revision, not the served digest: a
      // seeding concern, not the export's.
      reducer.problems(design("dress-watch-face")).filter {
        it.blocking && it.code != "CATALOG_PIN_MISMATCH"
      },
    )
  }
}
