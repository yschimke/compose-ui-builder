package ee.schimke.composeai.uibuilder.capability

import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.SyntheticCatalogs
import ee.schimke.composeai.uibuilder.export.UiBuilderBuildFeatures
import ee.schimke.composeai.uibuilder.export.UiBuilderNode
import ee.schimke.composeai.uibuilder.export.WearWidgetScaffoldSize
import ee.schimke.composeai.uibuilder.export.wearWidgetUiBuilderDocument
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject

/**
 * A widget palette offers a repetition only in a build that can export one, and a design already
 * holding one still opens in every build. `RemoteContentEmitter` refuses `layout/for-each` unless
 * Remote Compose authoring is enabled (not in the default `:ui-builder-desktop:run` build), so the
 * insert panel hides it; the catalog keeps it so saved designs still validate.
 */
val RemoteComposeBuildGateTest by testSuite {
  test("a widget palette offers For each exactly when the build can export it") {
    assertEquals(
      !UiBuilderBuildFeatures.remoteCompose,
      "layout/for-each" in remote.paletteHiddenComponentIds,
    )
  }

  test("a widget that already holds For each is still one the catalog knows") {
    val blank =
      wearWidgetUiBuilderDocument(
        "loop",
        JsonObject(emptyMap()),
        JsonObject(emptyMap()),
        WearWidgetScaffoldSize.Small,
      )
    val root = blank.roots.single()
    val loop = UiBuilderNode(id = "loop", componentId = "layout/for-each")
    val document =
      blank.copy(
        nodes =
          blank.nodes +
            (root to blank.nodes.getValue(root).copy(slots = mapOf("content" to listOf("loop")))) +
            ("loop" to loop),
      )

    assertTrue("layout/for-each" in remote.componentsById)
    assertEquals(emptySet(), CapabilityValidator(remote).coverage(document).missingComponentIds)
  }

  test("a Compose screen keeps For each in its palette in every build") {
    val mobile = catalog("/m3-catalog-capabilities-v1.json")

    assertTrue("layout/for-each" in mobile.componentsById)
    assertTrue(mobile.paletteHiddenComponentIds.isEmpty())
  }

  test("the palette lists what the catalog declares, less only what it hides") {
    // A widget catalog that never declared a repetition: hiding one removes nothing.
    val withoutLoop =
      remote.copy(components = remote.components.filterNot { it.componentId == "layout/for-each" })

    assertEquals(withoutLoop.components, withoutLoop.paletteComponents)
    assertEquals(
      remote.components.size - if (UiBuilderBuildFeatures.remoteCompose) 0 else 1,
      remote.paletteComponents.size,
    )
  }
}

private val remote = SyntheticCatalogs.remote

private fun catalog(path: String): CapabilityCatalog =
  CapabilityCatalogParser.parse(checkNotNull(object {}.javaClass.getResource(path)).readText())
