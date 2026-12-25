package ee.schimke.composeai.uibuilder.service

import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.export.ScreenExportGate
import ee.schimke.composeai.uibuilder.export.toDesignDocumentV1
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Glimmer's published seeds export as Glimmer Kotlin through the record-driven gate. Every seed
 * draws `glimmer/icon`, whose `iconKey` must be recognised like `m3/icon`'s.
 */
val GlimmerRecordExportTest by testSuite {
  test("every glimmer seed exports through its records, as Glimmer and not Material 3") {
    val catalog = CatalogCutoverFixtures.catalog(id)
    val templates = CatalogCutoverFixtures.templates(id)
    val record = CatalogCutoverFixtures.exportRecord(id)
    val ids = templates.ids
    assertTrue(ids.isNotEmpty(), "glimmer publishes seed templates")
    for (templateId in ids) {
      val document =
        publishedTestSeed(
            systemId = id,
            templateId = templateId,
            designId = "glimmer-export",
            catalogRevision = catalog.benchmark.catalogRevision,
            nativeRuntimeId = catalog.benchmark.nativeRuntimeId,
          )
          .toDesignDocumentV1()
      val source =
        when (val outcome = ScreenExportGate.export(document, record)) {
          is ScreenExportGate.Outcome.Emitted -> outcome.source
          is ScreenExportGate.Outcome.Refused -> fail("$templateId refused: ${outcome.reasons}")
        }
      assertTrue("import androidx.xr.glimmer.Icon" in source, "$templateId: $source")
      assertTrue("Icon(imageVector = Icons.Filled." in source, "$templateId: $source")
      assertFalse(
        "androidx.compose.material3" in source,
        "$templateId draws no Material 3: $source",
      )
    }
  }
}

private val id = "glimmer-catalog"
