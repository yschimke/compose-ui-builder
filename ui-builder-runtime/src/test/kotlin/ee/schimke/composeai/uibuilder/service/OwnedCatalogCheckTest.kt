package ee.schimke.composeai.uibuilder.service

import de.infix.testBalloon.framework.core.testSuite
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject

/**
 * [OwnedCatalogCheck]; the per-catalog answers are the gap ledger in [CatalogCutoverReadinessTest].
 */
val OwnedCatalogCheckTest by testSuite {

  /**
   * Owning a catalog with no platform is refused, so the check reports that rather than throwing.
   */
  test("a published catalog that declares no platform is a finding, not a crash") {
    val wear = CatalogCutoverFixtures.catalog("wear-m3")
    val unplatformed =
      wear
        .newBuilder()
        .also {
          it.statusSemantics =
            JsonObject(wear.statusSemantics - CurrentM3UiBuilderCatalogExecutor.PLATFORM_KEY)
        }
        .build()
    val findings =
      OwnedCatalogCheck.findings(
        catalogId = "wear-m3",
        published = unplatformed,
        templates = CatalogCutoverFixtures.templates("wear-m3"),
      )
    assertTrue(findings.single().contains("declares no platform"), findings.toString())
  }
}
