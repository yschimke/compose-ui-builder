package ee.schimke.composeai.uibuilder.export

import kotlin.test.*
import kotlinx.serialization.json.*

internal fun drawNumber(value: Double) = buildJsonObject {
  put("type", "float")
  put("value", value)
}

internal fun drawString(value: String) = buildJsonObject {
  put("type", "string")
  put("value", value)
}

internal fun drawEnum(value: String) = buildJsonObject {
  put("type", "enum")
  put("value", value)
}

internal fun drawNode(
  id: String,
  componentId: String,
  vararg properties: Pair<String, Any>,
  ops: List<String>? = null,
): UiBuilderNode =
  UiBuilderNode(
    id,
    componentId,
    properties =
      JsonObject(
        properties.associate { (name, value) ->
          name to
            when (value) {
              is Number -> drawNumber(value.toDouble())
              is String -> drawString(value)
              is JsonElement -> value
              else -> error("unsupported $value")
            }
        },
      ),
    slots = ops?.let { mapOf(UiDrawing.OPS_SLOT to it) }.orEmpty(),
  )

internal fun sizeModifier(width: Double, height: Double) = buildJsonObject {
  put("type", "size")
  put("widthDp", width)
  put("heightDp", height)
}

internal val FILL_MAX_SIZE = buildJsonObject { put("type", "fillMaxSize") }

/**
 * A `draw/canvas` shaped like the ha-cards speaker art: a viewport the size of the canvas, a
 * rounded body with a vertical gradient, a stroked edge, a capped line, a clip holding a grille of
 * dots, a ring, a centred label and a rotated group.
 */
internal fun remoteJsonCanvasFixture(
  density: Int = 1,
  canvasModifiers: List<JsonElement> = listOf(sizeModifier(112.0, 178.0)),
  viewportMode: String = "fit",
  extraOps: List<UiBuilderNode> = emptyList(),
): UiBuilderDocument {
  val dots =
    (0 until 3).map { index ->
      drawNode(
        "dot-$index",
        "draw/circle",
        "centerXDp" to 20.0 + index * 6,
        "centerYDp" to 30.0,
        "radiusDp" to 1.5,
        "color" to "#FF000000",
        "alpha" to 0.5,
      )
    }
  val ops =
    listOf(
      drawNode(
        "body",
        "draw/rect",
        "xDp" to 4,
        "yDp" to 4,
        "widthDp" to 104,
        "heightDp" to 170,
        "cornerRadiusDp" to 20,
        "color" to "#FF1A1B1E",
        "style" to "fill",
        "gradient" to "vertical",
        "gradientColor" to "#FF101318",
        "gradientEndDp" to 170,
      ),
      drawNode(
        "edge",
        "draw/rect",
        "xDp" to 4,
        "yDp" to 4,
        "widthDp" to 104,
        "heightDp" to 170,
        "cornerRadiusDp" to 20,
        "color" to "#FF2A2C31",
        "style" to "stroke",
        "strokeWidthDp" to 1.5,
      ),
      drawNode(
        "sheen",
        "draw/rect",
        "xDp" to 8,
        "yDp" to 8,
        "widthDp" to 96,
        "heightDp" to 20,
        "color" to "#FF2E3036",
        "gradient" to "horizontal",
        "gradientColors" to "#FF23252A,#FF141518",
        "gradientStartDp" to 8,
        "gradientEndDp" to 104,
      ),
      drawNode(
        "groove",
        "draw/line",
        "startXDp" to 40,
        "startYDp" to 16,
        "endXDp" to 72,
        "endYDp" to 16,
        "strokeWidthDp" to 3,
        "color" to "#FFFFFFFF",
        "alpha" to 0.6,
        "strokeCap" to "round",
      ),
      drawNode(
        "grille",
        "draw/clip",
        "xDp" to 14,
        "yDp" to 24,
        "widthDp" to 84,
        "heightDp" to 120,
        ops = dots.map { it.id },
      ),
      drawNode(
        "ring",
        "draw/circle",
        "centerXDp" to 56,
        "centerYDp" to 150,
        "radiusDp" to 8,
        "color" to "#FF8A8D93",
        "style" to "stroke",
        "strokeWidthDp" to 2,
      ),
      drawNode(
        "label",
        "draw/text",
        "text" to "ERA",
        "xDp" to 56,
        "yDp" to 166,
        "textSizeSp" to 8,
        "align" to "center",
        "verticalAlign" to "center",
        "color" to "#FFAAAAAA",
      ),
      drawNode(
        "tilt",
        "draw/group",
        "rotate" to 45,
        "pivotXDp" to 56,
        "pivotYDp" to 89,
        ops = listOf("led"),
      ),
      drawNode(
        "led",
        "draw/oval",
        "xDp" to 52,
        "yDp" to 85,
        "widthDp" to 8,
        "heightDp" to 8,
        "color" to "#FF4CAF50",
      ),
    ) + extraOps
  val topLevel = ops.map { it.id } - "led"
  val canvas =
    drawNode(
        "speaker-art",
        UiDrawing.CANVAS,
        "viewportWidth" to 112,
        "viewportHeight" to 178,
        "viewportMode" to viewportMode,
        ops = topLevel,
      )
      .copy(modifiers = JsonArray(canvasModifiers))
  val root =
    UiBuilderNode(
      "root",
      "layout/box",
      modifiers = JsonArray(listOf(FILL_MAX_SIZE)),
      slots = mapOf("children" to listOf("speaker-art")),
    )
  return UiBuilderDocument(
    "ui-builder-design-v1",
    "canvas",
    "Canvas",
    1,
    JsonObject(emptyMap()),
    buildJsonObject {
      put("widthDp", 112)
      put("heightDp", 178)
      put("density", density)
    },
    JsonObject(emptyMap()),
    listOf("root"),
    (listOf(root, canvas) + ops + dots).associateBy { it.id },
  )
}

/** A column spacing its header row and footer apart, the row arranging its own children. */
internal fun remoteJsonArrangedFixture(
  rowArrangement: String = "spaceBetween",
  columnArrangement: String = "spaceBetween",
  rowComponent: String = "layout/row",
  density: Int = 1,
): UiBuilderDocument {
  fun swatch(id: String, color: String) =
    UiBuilderNode(
      id,
      "layout/box",
      modifiers =
        buildJsonArray {
          add(sizeModifier(24.0, 24.0))
          add(
            buildJsonObject {
              put("type", "background")
              putJsonObject("color") {
                put("type", "color")
                put("value", color)
              }
            },
          )
        },
    )
  val nodes =
    listOf(
      UiBuilderNode(
        "info",
        "layout/column",
        properties =
          buildJsonObject {
            put("verticalArrangement", drawString(columnArrangement))
            put("verticalSpacingDp", drawNumber(4.0))
            put("horizontalAlignment", drawEnum("center"))
          },
        modifiers = JsonArray(listOf(FILL_MAX_SIZE)),
        slots = mapOf("children" to listOf("header", "footer")),
      ),
      UiBuilderNode(
        "header",
        rowComponent,
        properties =
          buildJsonObject {
            put("horizontalArrangement", drawString(rowArrangement))
            put("horizontalSpacingDp", drawNumber(8.0))
            put("verticalAlignment", drawEnum("center"))
          },
        modifiers = JsonArray(listOf(buildJsonObject { put("type", "fillMaxWidth") })),
        slots = mapOf("children" to listOf("a", "b")),
      ),
      swatch("a", "#FFFF0000"),
      swatch("b", "#FF00FF00"),
      swatch("footer", "#FF0000FF"),
    )
  return UiBuilderDocument(
    "ui-builder-design-v1",
    "arranged",
    "Arranged",
    1,
    JsonObject(emptyMap()),
    buildJsonObject {
      put("widthDp", 120)
      put("heightDp", 80)
      put("density", density)
    },
    JsonObject(emptyMap()),
    listOf("info"),
    nodes.associateBy { it.id },
  )
}

class RemoteDocumentJsonCanvasTest {
  private fun emitted(document: UiBuilderDocument): JsonObject {
    val result = RemoteDocumentJsonExporter.export(document)
    assertIs<RemoteDocumentJsonExporter.Result.Emitted>(result, "$result")
    return Json.parseToJsonElement(result.source).jsonObject
  }

  private fun refusals(document: UiBuilderDocument): List<String> {
    val result = RemoteDocumentJsonExporter.export(document)
    assertIs<RemoteDocumentJsonExporter.Result.Refused>(result, "$result")
    return result.reasons
  }

  private fun JsonObject.layoutRoot(): JsonObject = this["root"]!!.jsonArray.last().jsonObject

  private fun JsonObject.canvas(): JsonObject =
    layoutRoot()["children"]!!.jsonArray.single().jsonObject

  private fun JsonElement.string(key: String) = jsonObject[key]!!.jsonPrimitive.content

  @Test
  fun `a row and a column lower their main-axis arrangement`() {
    val column = emitted(remoteJsonArrangedFixture()).layoutRoot()
    assertEquals("column", column.string("type"))
    assertEquals("spaceBetween", column.string("verticalAlignment"))
    assertEquals("center", column.string("horizontalAlignment"))
    // A `space*` arrangement places its children itself: the gap is not written.
    assertTrue(column["modifiers"]!!.jsonArray.none { "spacedBy" in it.jsonObject })
    val row = column["children"]!!.jsonArray.first().jsonObject
    assertEquals("row", row.string("type"))
    assertEquals("spaceBetween", row.string("horizontalAlignment"))
    assertEquals("center", row.string("verticalAlignment"))
    assertTrue(row["modifiers"]!!.jsonArray.none { "spacedBy" in it.jsonObject })
  }

  @Test
  fun `an aligned arrangement keeps its spacing`() {
    val column =
      emitted(
          remoteJsonArrangedFixture(
            rowArrangement = "end",
            columnArrangement = "center",
            density = 2,
          ),
        )
        .layoutRoot()
    assertEquals("center", column.string("verticalAlignment"))
    assertEquals(
      JsonPrimitive(8.0),
      column["modifiers"]!!.jsonArray.single { "spacedBy" in it.jsonObject }.jsonObject["spacedBy"],
    )
    val row = column["children"]!!.jsonArray.first().jsonObject
    assertEquals("end", row.string("horizontalAlignment"))
    assertEquals(
      JsonPrimitive(16.0),
      row["modifiers"]!!.jsonArray.single { "spacedBy" in it.jsonObject }.jsonObject["spacedBy"],
    )
  }

  @Test
  fun `a collapsible row takes an arrangement too`() {
    val row =
      emitted(remoteJsonArrangedFixture(rowComponent = "layout/collapsible-row"))
        .layoutRoot()["children"]!!
        .jsonArray
        .first()
    assertEquals("collapsibleRow", row.string("type"))
    assertEquals("spaceBetween", row.string("horizontalAlignment"))
  }

  @Test
  fun `an unknown arrangement is refused with its path`() {
    val reasons =
      refusals(remoteJsonArrangedFixture(rowArrangement = "top", columnArrangement = "end"))
    assertContains(
      reasons,
      "nodes.header.properties.horizontalArrangement: expected start, center, end, spaceBetween, spaceAround, spaceEvenly",
    )
    assertContains(
      reasons,
      "nodes.info.properties.verticalArrangement: expected top, center, bottom, spaceBetween, spaceAround, spaceEvenly",
    )
  }

  @Test
  fun `each draw operation lowers to the command the importer reads`() {
    val canvas = emitted(remoteJsonCanvasFixture()).canvas()
    assertEquals("canvas", canvas.string("type"))
    assertEquals(
      listOf(buildJsonObject { put("width", 112.0) }, buildJsonObject { put("height", 178.0) }),
      canvas["modifiers"]!!.jsonArray.toList(),
    )
    // The viewport is the canvas's own size here, so there is nothing to transform.
    val commands = canvas["commands"]!!.jsonArray.map { it.jsonObject }
    assertEquals(
      listOf(
        "paint",
        "drawRoundRect",
        "paint",
        "drawRoundRect",
        "paint",
        "drawRect",
        "paint",
        "drawLine",
        "save",
        "paint",
        "drawCircle",
        "paint",
        "drawTextAnchored",
        "save",
      ),
      commands.map { it.keys.single() },
    )
    assertEquals(
      Json.parseToJsonElement(
        """{"paint":{"ops":[{"color":"#FF1A1B1E"},{"style":"fill"},
          {"linearGradient":{"colors":["#FF1A1B1E","#FF101318"],"x1":0.0,"y1":0.0,"x2":0.0,"y2":170.0}}]}}""",
      ),
      commands[0],
    )
    assertEquals(
      Json.parseToJsonElement(
        """{"drawRoundRect":{"left":4.0,"top":4.0,"right":108.0,"bottom":174.0,"rx":20.0,"ry":20.0}}""",
      ),
      commands[1],
    )
    // Only what changes is set again; a stroke states its width, cap and join, and clears the
    // gradient the body left on the paint.
    assertEquals(
      Json.parseToJsonElement(
        """{"paint":{"ops":[{"color":"#FF2A2C31"},{"style":"stroke"},{"strokeWidth":1.5},
          {"strokeCap":"butt"},{"strokeJoin":"miter"},{"shader":0}]}}""",
      ),
      commands[2],
    )
    assertEquals(
      Json.parseToJsonElement(
        """{"linearGradient":{"colors":["#FF23252A","#FF141518"],"x1":8.0,"y1":0.0,"x2":104.0,"y2":0.0}}""",
      ),
      commands[4]["paint"]!!.jsonObject["ops"]!!.jsonArray.last(),
    )
    assertEquals(
      Json.parseToJsonElement(
        """{"paint":{"ops":[{"color":"#FFFFFFFF"},{"alpha":0.6},{"style":"stroke"},{"strokeWidth":3.0},
          {"strokeCap":"round"},{"shader":0}]}}""",
      ),
      commands[6],
    )
    assertEquals(
      Json.parseToJsonElement("""{"drawLine":{"x1":40.0,"y1":16.0,"x2":72.0,"y2":16.0}}"""),
      commands[7],
    )
    // A clip saves, clips and draws inside; three dots share one paint.
    val clip = commands[8]["save"]!!.jsonObject["commands"]!!.jsonArray.map { it.jsonObject }
    assertEquals(
      Json.parseToJsonElement(
        """{"clipRect":{"left":14.0,"top":24.0,"right":98.0,"bottom":144.0}}""",
      ),
      clip[0],
    )
    assertEquals(
      listOf("clipRect", "paint", "drawCircle", "drawCircle", "drawCircle"),
      clip.map { it.keys.single() },
    )
    assertEquals(
      Json.parseToJsonElement("""{"drawCircle":{"cx":26.0,"cy":30.0,"radius":1.5}}"""),
      clip[3],
    )
    // After a clip the paint is unknown, so the ring sets all it needs; its colour sets the alpha.
    assertEquals(
      listOf("color", "style", "strokeWidth", "strokeCap", "strokeJoin", "shader"),
      commands[9]["paint"]!!.jsonObject["ops"]!!.jsonArray.map { it.jsonObject.keys.single() },
    )
    assertEquals(
      Json.parseToJsonElement(
        """{"drawTextAnchored":{"text":"ERA","x":56.0,"y":166.0,"panX":0,"panY":0}}""",
      ),
      commands[12],
    )
    assertEquals(
      listOf("color", "style", "textSize"),
      commands[11]["paint"]!!.jsonObject["ops"]!!.jsonArray.map { it.jsonObject.keys.single() },
    )
    val tilt = commands[13]["save"]!!.jsonObject["commands"]!!.jsonArray.map { it.jsonObject }
    assertEquals(
      Json.parseToJsonElement("""{"rotate":{"angle":45.0,"pivotX":56.0,"pivotY":89.0}}"""),
      tilt[0],
    )
    assertEquals(
      Json.parseToJsonElement(
        """{"drawOval":{"left":52.0,"top":85.0,"right":60.0,"bottom":93.0}}""",
      ),
      tilt[2],
    )
  }

  @Test
  fun `lengths are pixels at the captured density, and a viewport scales its units`() {
    val dense = emitted(remoteJsonCanvasFixture(density = 2)).canvas()
    assertEquals(
      listOf(buildJsonObject { put("width", 224.0) }, buildJsonObject { put("height", 356.0) }),
      dense["modifiers"]!!.jsonArray.toList(),
    )
    val transform = dense["commands"]!!.jsonArray.single().jsonObject["save"]!!.jsonObject
    val commands = transform["commands"]!!.jsonArray.map { it.jsonObject }
    // Fit: the viewport's units scaled evenly onto the canvas; the operations keep their units.
    assertEquals(
      Json.parseToJsonElement("""{"scale":{"sx":2.0,"sy":2.0}}"""),
      commands[0],
    )
    assertEquals(
      Json.parseToJsonElement(
        """{"drawRoundRect":{"left":4.0,"top":4.0,"right":108.0,"bottom":174.0,"rx":20.0,"ry":20.0}}""",
      ),
      commands[2],
    )
  }

  @Test
  fun `a viewport on a measured canvas reads the canvas's size`() {
    val fill =
      emitted(
          remoteJsonCanvasFixture(canvasModifiers = listOf(FILL_MAX_SIZE), viewportMode = "fill"),
        )
        .canvas()
    val commands =
      fill["commands"]!!.jsonArray.single().jsonObject["save"]!!.jsonObject["commands"]!!.jsonArray
    assertEquals(
      Json.parseToJsonElement(
        """{"clipRect":{"left":0.0,"top":0.0,"right":"componentWidth()","bottom":"componentHeight()"}}""",
      ),
      commands[0],
    )
    assertEquals(
      Json.parseToJsonElement(
        """{"translate":{
          "dx":"(componentWidth() - (112.0 * max(componentWidth() / 112.0, componentHeight() / 178.0))) / 2.0",
          "dy":"(componentHeight() - (178.0 * max(componentWidth() / 112.0, componentHeight() / 178.0))) / 2.0"}}""",
      ),
      commands[1],
    )
    val stretch =
      emitted(
          remoteJsonCanvasFixture(
            canvasModifiers = listOf(FILL_MAX_SIZE),
            viewportMode = "stretch",
          ),
        )
        .canvas()
    assertEquals(
      Json.parseToJsonElement(
        """{"scale":{"sx":"componentWidth() / 112.0","sy":"componentHeight() / 178.0"}}""",
      ),
      stretch["commands"]!!
        .jsonArray
        .single()
        .jsonObject["save"]!!
        .jsonObject["commands"]!!
        .jsonArray
        .first(),
    )
  }

  @Test
  fun `defaults follow the canvas and a float state is read live`() {
    val document =
      remoteJsonCanvasFixture(
          extraOps =
            listOf(
              drawNode(
                "whole",
                "draw/circle",
                "style" to "stroke",
                "strokeWidthDp" to 4,
                "color" to "#336699",
                "alpha" to
                  buildJsonObject {
                    put("type", "state")
                    put("variable", "level")
                  },
              ),
            ),
        )
        .copy(
          stateVariables =
            buildJsonObject {
              putJsonObject("level") {
                put("valueType", "float")
                put("initialValue", 0.5)
              }
            },
        )
    val commands = emitted(document).canvas()["commands"]!!.jsonArray
    // Centred, and inset by half its stroke to stay inside the viewport, as the Kotlin lane does.
    assertEquals(
      Json.parseToJsonElement("""{"drawCircle":{"cx":56.0,"cy":89.0,"radius":54.0}}"""),
      commands.last(),
    )
    val ops = commands[commands.size - 2].jsonObject["paint"]!!.jsonObject["ops"]!!.jsonArray
    assertEquals(Json.parseToJsonElement("""{"color":"#FF336699"}"""), ops[0])
    assertEquals(Json.parseToJsonElement("""{"alpha":"@level"}"""), ops[1])
  }

  @Test
  fun `a translucent colour's alpha is multiplied by the operation's`() {
    val document =
      remoteJsonCanvasFixture(
        extraOps =
          listOf(
            drawNode(
              "veil",
              "draw/rect",
              "widthDp" to 10,
              "heightDp" to 10,
              "color" to "#80FF0000",
            ),
            drawNode(
              "fainter",
              "draw/rect",
              "widthDp" to 10,
              "heightDp" to 10,
              "color" to "#80FF0000",
              "alpha" to 0.5,
            ),
            drawNode(
              "solid",
              "draw/rect",
              "widthDp" to 10,
              "heightDp" to 10,
              "color" to "#FF00FF00",
            ),
          ),
      )
    val paints =
      emitted(document).canvas()["commands"]!!.jsonArray.takeLast(6).chunked(2).map {
        it[0].jsonObject["paint"]!!.jsonObject["ops"]!!.jsonArray.toList()
      }
    // The colour carries its own alpha, so none follows it…
    assertEquals(Json.parseToJsonElement("""{"color":"#80FF0000"}"""), paints[0][0])
    assertTrue(paints[0].none { "alpha" in it.jsonObject }, "${paints[0]}")
    // …and an authored alpha is the colour's times the operation's, as `drawColor` draws it.
    assertEquals(listOf(buildJsonObject { put("alpha", 128 / 255.0 * 0.5) }), paints[1])
    // An opaque colour resets the player's alpha to 1 itself.
    assertEquals(listOf(buildJsonObject { put("color", "#FF00FF00") }), paints[2])
  }

  @Test
  fun `canvas text is sized in sp at the captured font scale`() {
    val fixture =
      remoteJsonCanvasFixture(
        density = 2,
        extraOps = listOf(drawNode("plain", "draw/text", "text" to "A", "xDp" to 1, "yDp" to 1)),
      )
    val document =
      fixture.copy(
        environment = JsonObject(fixture.environment + ("fontScale" to JsonPrimitive(1.5))),
      )
    val commands =
      emitted(document)
        .canvas()["commands"]!!
        .jsonArray
        .single()
        .jsonObject["save"]!!
        .jsonObject["commands"]!!
        .jsonArray
    fun textSizes(): List<JsonElement> = commands.flatMap { command ->
      command.jsonObject["paint"]?.jsonObject?.get("ops")?.jsonArray.orEmpty().mapNotNull {
        it.jsonObject["textSize"]
      }
    }
    // Inside the viewport a unit is a dp, scaled by the font scale as the Kotlin lane's
    // `drawSpPx` scales it: 8sp and the default 14sp at 1.5.
    assertEquals(listOf(JsonPrimitive(12.0), JsonPrimitive(21.0)), textSizes())
    assertEquals(
      listOf("environment.fontScale: a font scale is above 0"),
      refusals(
        fixture.copy(
          environment = JsonObject(fixture.environment + ("fontScale" to JsonPrimitive(0))),
        ),
      ),
    )
  }

  @Test
  fun `what has no faithful lowering is refused with its path`() {
    val document =
      remoteJsonCanvasFixture(
        extraOps =
          listOf(
            drawNode("path", "draw/path", "pathData" to "M0 0 L10 10"),
            drawNode(
              "pie",
              "draw/arc",
              "useCenter" to
                buildJsonObject {
                  put("type", "bool")
                  put("value", true)
                },
            ),
            drawNode("themed", "draw/rect", "color" to "primary"),
            drawNode(
              "formula",
              "draw/rect",
              "xDp" to
                buildJsonObject {
                  put("type", "expr")
                  put("value", "time.continuousSecond")
                },
            ),
            drawNode("blend", "draw/rect", "blendMode" to "multiply"),
            drawNode("decal", "draw/rect", "gradient" to "radial", "gradientTileMode" to "decal"),
            drawNode("loop", "draw/repeat", "until" to 3, ops = emptyList()),
            drawNode(
              "outside",
              "draw/clip",
              "exclude" to
                buildJsonObject {
                  put("type", "bool")
                  put("value", true)
                },
              ops = emptyList(),
            ),
            drawNode("tilted", "draw/text", "rotate" to 4),
          ),
      )
    val canvas = document.nodes.getValue("speaker-art")
    val reasons =
      refusals(
        document.copy(
          nodes =
            document.nodes +
              ("speaker-art" to
                canvas.copy(
                  slots =
                    mapOf(
                      UiDrawing.OPS_SLOT to
                        listOf(
                          "path",
                          "pie",
                          "themed",
                          "formula",
                          "blend",
                          "decal",
                          "loop",
                          "outside",
                          "tilted",
                        ),
                    ),
                )),
        ),
      )
    listOf(
        "nodes.path.componentId: draw/path has no Remote JSON lowering",
        "nodes.pie.properties.useCenter:",
        "nodes.themed.properties.color: resolve the colour",
        "nodes.formula.properties.xDp: a drawing reads a literal number or declared float state",
        "nodes.blend.properties.blendMode:",
        "nodes.decal.properties.gradientTileMode: the player has no decal tile mode",
        "nodes.loop.componentId: draw/repeat has no Remote JSON lowering",
        "nodes.outside.properties.exclude:",
        "nodes.tilted.properties.rotate: property lowering is not available",
      )
      .forEach { expected ->
        assertTrue(reasons.any { it.startsWith(expected) }, "$expected in $reasons")
      }
  }
}
