package ee.schimke.composeai.uibuilder.host

import de.infix.testBalloon.framework.core.TestConfig
import de.infix.testBalloon.framework.core.testScope
import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.capability.CapabilityCatalogParser
import ee.schimke.composeai.uibuilder.editor.EditorExportFormat
import java.awt.Image
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

val DesktopExportHostTest by
  testSuite(testConfig = TestConfig.testScope(isEnabled = false)) {
    test("downloads a Figma-pasteable SVG and a PNG of the design's own size") {
      val directory = Files.createTempDirectory("ui-builder-export")
      val chosen = mutableListOf<String>()
      val host =
        DesktopExportHost(
          catalog = catalog,
          document = { document },
          files = { name, _ -> directory.resolve(name).also { chosen += name } },
          clipboard = RecordingClipboard(),
        )

      assertEquals("Saved export-test.svg", host.download(EditorExportFormat.Svg))
      assertEquals("Saved export-test.png", host.download(EditorExportFormat.Png))

      assertEquals(listOf("export-test.svg", "export-test.png"), chosen)
      assertTrue(Files.readString(directory.resolve("export-test.svg")).contains("<svg"))
      val png = assertNotNull(ImageIO.read(directory.resolve("export-test.png").toFile()))
      assertTrue(png.width > 0 && png.height > 0)
    }

    test("copies SVG as text and PNG as an image, and offers no link") {
      val clipboard = RecordingClipboard()
      val host =
        DesktopExportHost(catalog, { document }, files = { _, _ -> null }, clipboard = clipboard)

      assertEquals("SVG copied — paste it into Figma", host.copyPicture(EditorExportFormat.Svg))
      assertEquals("PNG copied", host.copyPicture(EditorExportFormat.Png))

      assertTrue(clipboard.text.orEmpty().contains("<svg"))
      assertNotNull(clipboard.image)
      assertFalse(host.supportsLinks)
    }

    test("a cancelled save writes nothing") {
      val host =
        DesktopExportHost(catalog, { document }, files = { _, _ -> null }, RecordingClipboard())

      assertEquals("Export cancelled", host.download(EditorExportFormat.Png))
    }
  }

private class RecordingClipboard : ExportClipboard {
  var text: String? = null
  var image: Image? = null

  override fun putText(text: String) {
    this.text = text
  }

  override fun putImage(image: Image) {
    this.image = image
  }
}

// The export mechanics, against the m3 golden this build still synthesises. A catalog read from
// where it publishes declares no per-component SVG capability, so the in-process SVG export
// refuses it — a gap to close before that golden is deleted (UI_BUILDER_CATALOG_CUTOVER.md).
private val catalog by lazy {
  CapabilityCatalogParser.parse(
    checkNotNull(object {}.javaClass.getResource("/m3-catalog-capabilities-v1.json")).readText(),
  )
}

private val document by lazy {
  OfflineCatalog.M3.seed(
    designId = "export-test",
    catalogRevision = catalog.benchmark.catalogRevision,
    nativeRuntimeId = catalog.benchmark.nativeRuntimeId,
  )
}
