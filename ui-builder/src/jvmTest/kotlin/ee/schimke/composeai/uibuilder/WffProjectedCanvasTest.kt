package ee.schimke.composeai.uibuilder

import ee.schimke.composeai.uibuilder.canvas.WffAnimation
import ee.schimke.composeai.uibuilder.canvas.WffPreviewContext
import ee.schimke.composeai.uibuilder.canvas.float
import ee.schimke.composeai.uibuilder.canvas.wffAnimations
import ee.schimke.composeai.uibuilder.canvas.wffTransformed
import ee.schimke.composeai.uibuilder.export.UiBuilderDocument
import ee.schimke.composeai.uibuilder.export.WatchFaceXmlExporter
import ee.schimke.composeai.uibuilder.export.WatchFaceXmlImporter
import ee.schimke.composeai.uibuilder.export.XmlProjection
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.skia.Bitmap

/**
 * A face imported with the published catalog's XML projection holds its gradients and animations as
 * typed nodes the catalog declares, not raw XML; the canvas reads them through the projection and
 * draws and plays them exactly as it does the raw form.
 */
class WffProjectedCanvasTest {
  private val projection: XmlProjection =
    generateSequence(File("").absoluteFile) { it.parentFile }
      .map { File(it, "docs/design/fixtures/ui-builder/wff-watchface-published-v1.json") }
      .first { it.isFile }
      .readText()
      .let { (Json.parseToJsonElement(it) as JsonObject)["statusSemantics"] as JsonObject }
      .let { XmlProjection.from(it)!! }

  private fun import(xml: String, projection: XmlProjection?): UiBuilderDocument =
    (WatchFaceXmlImporter.import(
        xml,
        WatchFaceXmlImporter.Options(wffVersion = 4, projection = projection),
      ) as WatchFaceXmlImporter.Result.Imported)
      .document

  private fun UiBuilderDocument.count(component: String) =
    nodes.values.count { it.componentId == component }

  private val animated =
    """
    <WatchFace width="450" height="450" clipShape="NONE">
      <Scene backgroundColor="#ff000000">
        <Group name="pulse" x="0" y="0" width="450" height="450" alpha="0">
          <Transform target="alpha" value="255">
            <Animation duration="1" interpolation="LINEAR" fps="10"/>
          </Transform>
          <PartDraw x="0" y="0" width="450" height="450">
            <Rectangle x="0" y="0" width="450" height="450"><Fill color="#ffffffff"/></Rectangle>
          </PartDraw>
        </Group>
      </Scene>
    </WatchFace>
    """
      .trimIndent()

  @Test
  fun `a declared animation plays as its raw form does`() {
    val raw = import(animated, null)
    val typed = import(animated, projection)
    assertEquals(1, typed.count("wff/animation"))
    assertEquals(0, typed.count(WatchFaceXmlExporter.RAW))
    assertEquals(listOf(WffAnimation(1.0, fps = 10)), raw.wffAnimations())
    assertEquals(raw.wffAnimations(), typed.wffAnimations(projection))
    for (seconds in listOf(0.0, 0.25, 0.5, 1.0)) {
      fun alpha(document: UiBuilderDocument, preview: WffPreviewContext): Float {
        val group = document.nodes.values.single { it.componentId == WatchFaceXmlExporter.GROUP }
        return wffTransformed(document, group, preview).float("alpha")
      }
      val playing = WffPreviewContext().playingAt(seconds)
      assertEquals(
        alpha(raw, playing),
        alpha(typed, playing.withProjection(projection)),
        "at $seconds s",
      )
    }
    // Mid-way it is part faded in: the animation is played, not jumped to its end.
    val half = WffPreviewContext().playingAt(0.5).withProjection(projection)
    val group = typed.nodes.values.single { it.componentId == WatchFaceXmlExporter.GROUP }
    assertTrue(wffTransformed(typed, group, half).float("alpha") in 100f..160f)
  }

  private val gradient =
    """
    <WatchFace width="450" height="450" clipShape="NONE">
      <Scene backgroundColor="#ff000000">
        <PartDraw x="0" y="0" width="450" height="450">
          <Rectangle x="0" y="0" width="450" height="450">
            <Fill color="#ff00ff00">
              <LinearGradient startX="0" startY="0" endX="450" endY="0" colors="#ffff0000 #ff0000ff" positions="0 1"/>
            </Fill>
          </Rectangle>
        </PartDraw>
      </Scene>
    </WatchFace>
    """
      .trimIndent()

  private fun Bitmap.pixels() =
    (0 until width step 7).flatMap { x -> (0 until height step 7).map { y -> getColor(x, y) } }

  @Test
  fun `a declared gradient draws as its raw form does`() {
    val raw = import(gradient, null)
    val typed = import(gradient, projection)
    assertEquals(1, typed.count("wff/linear-gradient"))
    assertEquals(0, typed.count(WatchFaceXmlExporter.RAW))
    val rawPicture = renderWffFaceAt(raw, 120, "gradient-raw")
    val typedPicture = renderWffFaceAt(typed, 120, "gradient-typed", projection)
    assertEquals(rawPicture.pixels(), typedPicture.pixels())
    // Red at the left, blue at the right: the gradient, not the flat green fill.
    assertTrue(rawPicture.argb(4, 120)[1] > 200, rawPicture.argb(4, 120).toString())
    assertTrue(rawPicture.argb(235, 120)[3] > 200, rawPicture.argb(235, 120).toString())
    // Without the catalog's projection the typed gradient is not read: the fill is flat.
    assertNotEquals(rawPicture.pixels(), renderWffFaceAt(typed, 120).pixels())
  }

  /** A stroked arc from -150 to [end] degrees, swept further by [transform] when given. */
  private fun arc(end: Int, transform: String = "") =
    """
    <WatchFace width="450" height="450" clipShape="NONE">
      <Scene backgroundColor="#ff000000">
        <PartDraw x="0" y="0" width="450" height="450">
          <Arc centerX="225" centerY="225" width="400" height="400" startAngle="-150" endAngle="$end">
            <Stroke color="#ffffffff" thickness="40"/>
            $transform
          </Arc>
        </PartDraw>
      </Scene>
    </WatchFace>
    """
      .trimIndent()

  @Test
  fun `an arc filled by a declared preset sweeps to the preview's battery level`() {
    val swept =
      import(
        arc(
          150,
          """<Transform target="endAngle" value="-150 + 300 * clamp([BATTERY_PERCENT]/100, 0, 1)"/>""",
        ),
        projection,
      )
    // The importer recognised the preset: the transform holds it, not the expression.
    val transform = swept.nodes.values.single { it.componentId == WatchFaceXmlExporter.TRANSFORM }
    assertEquals(
      "battery",
      ((transform.properties["fillWith"] as JsonObject)["value"] as JsonPrimitive).content,
    )
    assertTrue("value" !in transform.properties)
    // The preview battery is 85%: -150 + 300 * 0.85 = 105.
    val shape = swept.nodes.values.single { it.componentId == WatchFaceXmlExporter.SHAPE }
    val moved = wffTransformed(swept, shape, WffPreviewContext().withProjection(projection))
    assertEquals(105f, moved.float("endAngle"))
    val picture = renderWffFaceAt(swept, 120, "battery-arc", projection).pixels()
    assertEquals(
      renderWffFaceAt(import(arc(105), projection), 120, projection = projection).pixels(),
      picture,
    )
    assertNotEquals(
      renderWffFaceAt(import(arc(150), projection), 120, projection = projection).pixels(),
      picture,
    )
  }

  /** A white ring stroked [width] wide, its thickness driven by a transform when given. */
  private fun ring(width: Int, vararg transform: Pair<String, Any>) =
    wffFace(
      listOf("ring"),
      listOfNotNull(
          wffNode(
            "ring",
            WatchFaceXmlExporter.PART_DRAW,
            mapOf(
              "x" to 0,
              "y" to 0,
              "width" to 450,
              "height" to 450,
              "shape" to "ellipse",
              "strokeColor" to "#ffffffff",
              "strokeWidth" to width,
            ),
            if (transform.isEmpty()) emptyMap() else mapOf("content" to listOf("thick")),
          ),
          if (transform.isEmpty()) null
          else wffNode("thick", WatchFaceXmlExporter.TRANSFORM, transform.toMap()),
        )
        .joinToString(","),
    )

  @Test
  fun `a thickness transform of an inline stroke drives the part's stroke width`() {
    val preview = WffPreviewContext().withProjection(projection)
    val to = ring(4, "target" to "thickness", "value" to "16")
    val by = ring(4, "target" to "thickness", "value" to "12", "mode" to "BY")
    for (document in listOf(to, by)) {
      val part = document.nodes.getValue("ring")
      assertEquals(16f, wffTransformed(document, part, preview).float("strokeWidth"))
    }
    val sixteen = renderWffFaceAt(ring(16), 120, projection = projection).pixels()
    assertNotEquals(renderWffFaceAt(ring(4), 120, projection = projection).pixels(), sixteen)
    assertEquals(sixteen, renderWffFaceAt(to, 120, "thickness-to", projection).pixels())
    assertEquals(sixteen, renderWffFaceAt(by, 120, "thickness-by", projection).pixels())
    // And the export writes it inside the part's inline <Stroke>.
    val xml =
      (WatchFaceXmlExporter.export(to, WatchFaceXmlExporter.Options(projection = projection))
          as WatchFaceXmlExporter.Result.Emitted)
        .xml
    assertTrue(
      Regex("""<Stroke[^>]*>\s*<Transform target="thickness" value="16"/>""").containsMatchIn(xml),
      xml,
    )
  }
}
