package ee.schimke.composeai.uibuilder.export

import de.infix.testBalloon.framework.core.testSuite
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The container's `hostFrame` picks the document a widget returns: upstream's `WearWidgetDocument`
 * by default, which bakes the host frame, or `HostFramedWearWidgetDocument`, which leaves it to the
 * device.
 */
val WearWidgetHostFrameExportTest by testSuite {
  testSuite("unset or host returns upstream's document, as before") {
    for (size in WearWidgetScaffoldSize.entries) {
      test("$size") {
        val unset = source(size, null)
        assertEquals(unset, source(size, "host"), "$size")
        assertTrue("import androidx.glance.wear.WearWidgetDocument\n" in unset, unset)
        assertTrue("return WearWidgetDocument(background = " in unset, unset)
        assertTrue("HostFramedWearWidgetDocument" !in unset, unset)
      }
    }
  }

  testSuite("device returns the host-framed document instead") {
    for (size in WearWidgetScaffoldSize.entries) {
      test("$size") {
        val device = source(size, "device")
        assertTrue(
          "import ee.schimke.composeai.wear.preview.HostFramedWearWidgetDocument\n" in device,
          device,
        )
        assertTrue("return HostFramedWearWidgetDocument(background = " in device, device)
        assertTrue("import androidx.glance.wear.WearWidgetDocument\n" !in device, device)
        // Everything else is the widget the default export writes (imports stay sorted, so the
        // document's import line is compared by its absence).
        assertEquals(
          source(size, null)
            .replace("import androidx.glance.wear.WearWidgetDocument\n", "")
            .replace("return WearWidgetDocument(", "return HostFramedWearWidgetDocument("),
          device.replace(
            "import ee.schimke.composeai.wear.preview.HostFramedWearWidgetDocument\n",
            "",
          ),
          "$size",
        )
      }
    }
  }

  test("a device-framed source warns what it depends on") {
    val device =
      assertIs<WearWidgetCodeExporter.Result.Emitted>(
        WearWidgetCodeExporter.export(design(WearWidgetScaffoldSize.Large, "device"), "widget"),
      )
    val warning =
      device.diagnostics.single { it.code == ExportDiagnosticCodes.WEAR_PREVIEW_RUNTIME_REQUIRED }
    assertTrue(WearWidgetHostFrame.DEVICE_ARTIFACT in warning.message, warning.message)
    val host =
      assertIs<WearWidgetCodeExporter.Result.Emitted>(
        WearWidgetCodeExporter.export(design(WearWidgetScaffoldSize.Large, null), "widget"),
      )
    assertTrue(
      host.diagnostics.none { it.code == ExportDiagnosticCodes.WEAR_PREVIEW_RUNTIME_REQUIRED },
      host.diagnostics.toString(),
    )
  }

  test("a device-framed bundle says what it depends on") {
    val bundle =
      assertIs<WearWidgetCodeExporter.BundleResult.Emitted>(
          WearWidgetCodeExporter.exportBundle(
            design(WearWidgetScaffoldSize.Large, "device"),
            "widget",
            WidgetAssetContents { null },
          ),
        )
        .bundle
    assertTrue(WearWidgetHostFrame.DEVICE_ARTIFACT in bundle.readme, bundle.readme)
    val host =
      assertIs<WearWidgetCodeExporter.BundleResult.Emitted>(
          WearWidgetCodeExporter.exportBundle(
            design(WearWidgetScaffoldSize.Large, null),
            "widget",
            WidgetAssetContents { null },
          ),
        )
        .bundle
    assertTrue(WearWidgetHostFrame.DEVICE_ARTIFACT !in host.readme, host.readme)
  }

  test("an unknown host frame is refused by name") {
    val result =
      WearWidgetCodeExporter.export(design(WearWidgetScaffoldSize.Small, "squircle"), "widget")
    val refused = assertIs<WearWidgetCodeExporter.Result.Refused>(result)
    assertTrue(refused.reasons.single().contains("`squircle`"), refused.reasons.toString())
  }
}

private fun string(value: String) =
  JsonObject(mapOf("type" to JsonPrimitive("string"), "value" to JsonPrimitive(value)))

private fun design(size: WearWidgetScaffoldSize, hostFrame: String?): UiBuilderDocument {
  val document =
    wearWidgetUiBuilderDocument("framed", JsonObject(emptyMap()), JsonObject(emptyMap()), size)
  if (hostFrame == null) return document
  val rootId = document.roots.single()
  val root = document.nodes.getValue(rootId)
  val properties = root.properties + (WearWidgetHostFrame.PROPERTY to string(hostFrame))
  return document.copy(
    nodes = document.nodes + (rootId to root.copy(properties = JsonObject(properties))),
  )
}

private fun source(size: WearWidgetScaffoldSize, hostFrame: String?): String =
  assertIs<WearWidgetCodeExporter.Result.Emitted>(
      WearWidgetCodeExporter.export(design(size, hostFrame), "widget"),
    )
    .source
