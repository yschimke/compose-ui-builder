package ee.schimke.composeai.uibuilder.export

import ee.schimke.composeai.remotecompose.json.RemoteComposeJson
import java.io.File
import kotlin.test.*
import kotlinx.serialization.json.*

/**
 * The JSON lane's canvas is [RemoteJsonImporter]'s inverse: a design exported and read back has the
 * same operations with the same properties, and what it writes compiles with the released
 * authoring-JSON compiler, arranged rows and columns included.
 */
class RemoteJsonCanvasRoundTripTest {
  private fun source(document: UiBuilderDocument): String {
    val result = RemoteDocumentJsonExporter.export(document)
    assertIs<RemoteDocumentJsonExporter.Result.Emitted>(result, "$result")
    return result.source
  }

  /**
   * A container's operations as the design reads them: a group with no transform is a `save` the
   * importer keeps as a node of its own, and says nothing, so its operations stand in its place.
   */
  private fun operations(
    document: UiBuilderDocument,
    container: UiBuilderNode,
  ): List<UiBuilderNode> =
    container.slots[UiDrawing.OPS_SLOT].orEmpty().map(document.nodes::getValue).flatMap {
      if (it.componentId == UiDrawing.GROUP && it.properties.isEmpty()) operations(document, it)
      else listOf(it)
    }

  /** What a property's value says, whatever wrapper it is written in. */
  private fun said(value: JsonElement): String {
    val literal = ((value as? JsonObject)?.get("value") ?: value).jsonPrimitive
    return literal.doubleOrNull?.toString() ?: literal.content
  }

  /** What the importer writes out that the design left to its default. */
  private val defaults =
    mapOf(
      "alpha" to "1.0",
      "style" to "fill",
      "strokeCap" to "butt",
      "strokeJoin" to "miter",
      "gradientStartDp" to "0.0",
    )

  private fun assertSameOperations(
    original: UiBuilderDocument,
    originalOps: List<UiBuilderNode>,
    imported: UiBuilderDocument,
    importedOps: List<UiBuilderNode>,
  ) {
    assertEquals(
      originalOps.map { it.componentId },
      importedOps.map { it.componentId },
      "operations of ${originalOps.map { it.id }}",
    )
    originalOps.zip(importedOps).forEach { (before, after) ->
      before.properties.forEach { (name, value) ->
        val read = after.properties[name]
        if (read == null)
          assertEquals(
            defaults[name],
            said(value),
            "${before.id}.$name, not read back, is a default",
          )
        else assertEquals(said(value), said(read), "${before.id}.$name")
      }
      (after.properties.keys - before.properties.keys).forEach { name ->
        assertEquals(
          defaults[name],
          said(after.properties.getValue(name)),
          "${before.id}.$name is only the default",
        )
      }
      if (UiDrawing.OPS_SLOT in before.slots)
        assertSameOperations(
          original,
          operations(original, before),
          imported,
          operations(imported, after),
        )
    }
  }

  @Test
  fun `a canvas exported and imported again has the same operations`() {
    val document = remoteJsonCanvasFixture()
    val result =
      RemoteJsonImporter.import(Json.parseToJsonElement(source(document)).jsonObject, "remote-m3")
    assertEquals(emptyList(), result.gaps)
    val imported = result.document
    val canvas = imported.nodes.values.single { it.componentId == UiDrawing.CANVAS }
    // The importer states the viewport the commands were drawn in: the canvas's own.
    assertEquals("112.0", said(canvas.properties.getValue("viewportWidth")))
    assertEquals("178.0", said(canvas.properties.getValue("viewportHeight")))
    val original = document.nodes.getValue("speaker-art")
    assertSameOperations(
      document,
      operations(document, original),
      imported,
      operations(imported, canvas),
    )
  }

  @Test
  fun `a scaled viewport reads back as the same operations under its transform`() {
    val document = remoteJsonCanvasFixture(density = 2)
    val result =
      RemoteJsonImporter.import(Json.parseToJsonElement(source(document)).jsonObject, "remote-m3")
    assertEquals(emptyList(), result.gaps)
    val imported = result.document
    val canvas = imported.nodes.values.single { it.componentId == UiDrawing.CANVAS }
    val scaled = operations(imported, canvas).single()
    assertEquals(UiDrawing.GROUP, scaled.componentId)
    assertEquals("2.0", said(scaled.properties.getValue("scaleX")))
    assertSameOperations(
      document,
      operations(document, document.nodes.getValue("speaker-art")),
      imported,
      operations(imported, scaled),
    )
  }

  @Test
  fun `a translucent colour under an alpha reads back as the same colour and alpha`() {
    val document = remoteJsonCanvasFixture(extraOps = translucentOps())
    val result =
      RemoteJsonImporter.import(Json.parseToJsonElement(source(document)).jsonObject, "remote-m3")
    assertEquals(emptyList(), result.gaps)
    val imported = result.document
    val canvas = imported.nodes.values.single { it.componentId == UiDrawing.CANVAS }
    assertSameOperations(
      document,
      operations(document, document.nodes.getValue("speaker-art")),
      imported,
      operations(imported, canvas),
    )
  }

  @Test
  fun `a gradient under a translucent colour keeps the colour's alpha`() {
    val document =
      remoteJsonCanvasFixture(
        extraOps =
          listOf(
            drawNode(
              "glow",
              "draw/rect",
              "xDp" to 1,
              "yDp" to 1,
              "widthDp" to 10,
              "heightDp" to 10,
              "color" to "#80000000",
              "gradient" to "horizontal",
              "gradientColors" to "#FFFF0000,#FF0000FF",
            ),
          ),
      )
    val json = Json.parseToJsonElement(source(document)).jsonObject
    // The exporter states the alpha a gradient draws at, even when it is 1.
    val paint = { source: JsonObject ->
      Regex(""""paint":\{"ops":\[\{"color":"#80000000"}[^]]*Gradient""")
        .find(source.toString())!!
        .value
    }
    assertTrue("{\"alpha\":1.0}" in paint(json), paint(json))
    // A player paint that leaves the colour's alpha in place draws the gradient at it.
    val implicit =
      Json.parseToJsonElement(
          json
            .toString()
            .replace("""{"color":"#80000000"},{"alpha":1.0},""", """{"color":"#80000000"},"""),
        )
        .jsonObject
    val result = RemoteJsonImporter.import(implicit, "remote-m3")
    assertEquals(emptyList(), result.gaps)
    val glow =
      result.document.nodes.values.single {
        it.componentId == "draw/rect" && said(it.properties.getValue("color")) == "#80000000"
      }
    assertEquals((128 / 255.0).toString(), said(glow.properties.getValue("alpha")))
    // Exported again, the colour sets that alpha itself.
    val reread =
      document.copy(
        nodes =
          document.nodes +
            ("glow" to document.nodes.getValue("glow").copy(properties = glow.properties)),
      )
    val again = Json.parseToJsonElement(source(reread)).jsonObject
    assertFalse("alpha" in paint(again), paint(again))
  }

  private fun translucentOps() =
    listOf(
      drawNode(
        "veil",
        "draw/rect",
        "xDp" to 1,
        "yDp" to 1,
        "widthDp" to 10,
        "heightDp" to 10,
        "color" to "#80FF0000",
      ),
      drawNode(
        "fainter",
        "draw/rect",
        "xDp" to 1,
        "yDp" to 1,
        "widthDp" to 10,
        "heightDp" to 10,
        "color" to "#80FF0000",
        "alpha" to 0.5,
      ),
      drawNode(
        "solid",
        "draw/rect",
        "xDp" to 1,
        "yDp" to 1,
        "widthDp" to 10,
        "heightDp" to 10,
        "color" to "#FF00FF00",
      ),
    )

  @Test
  fun `canvas and arranged layouts compile with the released compiler`() {
    val output = File("build/remote-json-canvas").apply { mkdirs() }
    val documents =
      mapOf(
        "canvas" to remoteJsonCanvasFixture(),
        "canvas-dense" to remoteJsonCanvasFixture(density = 2),
        "canvas-translucent" to remoteJsonCanvasFixture(extraOps = translucentOps()),
        "canvas-measured-fill" to
          remoteJsonCanvasFixture(canvasModifiers = listOf(FILL_MAX_SIZE), viewportMode = "fill"),
        "canvas-measured-fit" to
          remoteJsonCanvasFixture(canvasModifiers = listOf(FILL_MAX_SIZE), density = 2),
        "canvas-stretch" to
          remoteJsonCanvasFixture(
            canvasModifiers = listOf(FILL_MAX_SIZE),
            viewportMode = "stretch",
          ),
        "canvas-state" to
          remoteJsonCanvasFixture(
              extraOps =
                listOf(
                  drawNode(
                    "level",
                    "draw/rect",
                    "widthDp" to
                      buildJsonObject {
                        put("type", "state")
                        put("variable", "level")
                      },
                    "heightDp" to 4,
                    "color" to "#FF4CAF50",
                    "gradient" to "radial",
                    "gradientColors" to "#FF4CAF50,#FF1B5E20,#00000000",
                    "gradientStops" to "0,0.5,1",
                  ),
                ),
            )
            .copy(
              stateVariables =
                buildJsonObject {
                  putJsonObject("level") {
                    put("valueType", "float")
                    put("initialValue", 60.0)
                  }
                },
            ),
        "arranged" to remoteJsonArrangedFixture(density = 2),
        "arranged-aligned" to
          remoteJsonArrangedFixture(rowArrangement = "end", columnArrangement = "center"),
        "arranged-evenly" to
          remoteJsonArrangedFixture(
            rowArrangement = "spaceEvenly",
            columnArrangement = "spaceAround",
          ),
        "arranged-collapsible" to
          remoteJsonArrangedFixture(rowComponent = "layout/collapsible-row"),
      )
    documents.forEach { (name, document) ->
      val json = source(document)
      val bytes =
        try {
          RemoteComposeJson.compile(json)
        } catch (e: Exception) {
          fail("$name does not compile: ${e.message}\n$json")
        }
      assertTrue(bytes.isNotEmpty(), name)
      File(output, "$name.json").writeText(json)
      File(output, "$name.rc").writeBytes(bytes)
    }
  }
}
