package ee.schimke.composeai.uibuilder.export

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * A watch face design exports to Remote Compose source directly, without WFF XML: the two
 * `wff-watchface` templates, and the `rc-watchface` superset's template whose `rc/…` components
 * have no WFF form at all. The goldens are what `ee.schimke.watchface:watchface-remote` compiles.
 */
class WatchFaceRemoteComposeExporterTest {
  private val fixtures: File =
    generateSequence(File("").absoluteFile) { it.parentFile }
      .map { File(it, "docs/design/fixtures/ui-builder") }
      .first { it.isDirectory }

  private fun design(catalog: String, name: String): UiBuilderDocument =
    Json.decodeFromString(
      UiBuilderDocument.serializer(),
      File(fixtures, "$catalog/designs/$name.json").readText(),
    )

  private fun emitted(document: UiBuilderDocument) =
    WatchFaceRemoteComposeExporter.export(document).let {
      assertIs<WatchFaceRemoteComposeExporter.Result.Emitted>(
        it,
        (it as? WatchFaceRemoteComposeExporter.Result.Refused)?.reasons.toString(),
      )
    }

  private fun golden(catalog: String, name: String, actual: String) {
    val file = File(fixtures, "$catalog/golden/$name.rc.kt")
    if (System.getenv("WFF_UPDATE_GOLDENS") == "1") file.writeText(actual)
    assertEquals(file.readText(), actual, "golden $name; rerun with WFF_UPDATE_GOLDENS=1 to update")
  }

  @Test
  fun `the analog WFF template exports Remote Compose source`() {
    val result = emitted(design("wff-watchface", "analog-watch-face"))
    assertFalse(result.remoteOnly)
    assertEquals("AnalogWatchFace.kt", result.fileName)
    golden("wff-watchface", "analog-watch-face", result.source)
  }

  @Test
  fun `the digital WFF template exports Remote Compose source`() {
    val result = emitted(design("wff-watchface", "digital-watch-face"))
    assertFalse(result.remoteOnly)
    golden("wff-watchface", "digital-watch-face", result.source)
  }

  @Test
  fun `the remote template exports what WFF cannot`() {
    val document = design("rc-watchface", "remote-watch-face")
    val result = emitted(document)
    assertTrue(result.remoteOnly)
    golden("rc-watchface", "remote-watch-face", result.source)
    for (call in listOf("RemoteTickRing(", "RemoteProgressRing(", "RemoteCurvedText(")) {
      assertTrue(call in result.source, "no $call")
    }
    // The WFF exporter cannot carry the same design.
    assertIs<WatchFaceXmlExporter.Result.Refused>(WatchFaceXmlExporter.export(document))
  }

  @Test
  fun `no WFF XML is involved`() {
    val source = emitted(design("wff-watchface", "analog-watch-face")).source
    assertFalse("<WatchFace" in source || "<Scene" in source)
  }

  @Test
  fun `configuration colours take the default option's`() {
    val source = emitted(design("wff-watchface", "analog-watch-face")).source
    // theme defaults to `ice`: #ff4fc3f7 #ffff5252.
    assertTrue("0xFF4FC3F7" in source, source)
    assertTrue("0xFFFF5252" in source, source)
    assertFalse("CONFIGURATION" in source.substringAfter("fun "))
  }

  @Test
  fun `what plays differently from a watch is named, not dropped`() {
    val result = emitted(design("wff-watchface", "digital-watch-face"))
    assertTrue(result.notes.any { "watchface.complication.0" in it }, result.notes.toString())
  }

  @Test
  fun `a design from another catalog is refused`() {
    val document = design("wff-watchface", "analog-watch-face")
    val other =
      document.copy(
        catalogPin = JsonObject(document.catalogPin + ("systemId" to JsonPrimitive("m3-catalog"))),
      )
    assertIs<WatchFaceRemoteComposeExporter.Result.Refused>(
      WatchFaceRemoteComposeExporter.export(other),
    )
  }

  @Test
  fun `function names come from the title`() {
    assertEquals(
      "AnalogWatchFace",
      WatchFaceRemoteComposeExporter.functionName("Analog watch face"),
    )
    assertEquals("WatchFace24h", WatchFaceRemoteComposeExporter.functionName("24h"))
    assertEquals("WatchFace", WatchFaceRemoteComposeExporter.functionName("—"))
  }
}
