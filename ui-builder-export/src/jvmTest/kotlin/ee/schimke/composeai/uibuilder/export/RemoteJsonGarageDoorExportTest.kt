package ee.schimke.composeai.uibuilder.export

import ee.schimke.composeai.remotecompose.json.RemoteComposeJson
import kotlin.test.*
import kotlinx.serialization.json.*

/**
 * An ha-cards garage-door card, shaped as the hosted UI Builder holds one, lowers to Remote JSON:
 * an uploaded `asset/image` behind everything, a box placed by `offset` and its `contentAlignment`,
 * a door picture rotated by `graphicsLayer` `rotationX` bound to a bool state, a theme colour, and
 * a night scrim whose alpha is an expression over a float state.
 *
 * Every one of those was a refusal before (`asset/image needs a declared Remote JSON lowering
 * recipe`, `contentAlignment: property lowering is not available`, `modifier remoteCall has no JSON
 * mapping`, `modifier offset has no JSON mapping`, `catalog tokens must be resolved before JSON
 * export`, `alpha: expected a finite number`), so the PNG lane, which plays this JSON, drew
 * nothing.
 */
class RemoteJsonGarageDoorExportTest {
  private val book =
    RemoteJsonRecipeBook.parse(
      """
      {
        "schema": "compose-ui-builder-remote-json-recipes/v1",
        "colors": {"accent": {"name": "__rc_ha_accent", "value": "#FFB26A00"}}
      }
      """,
    )

  private fun literal(type: String, value: Any) = buildJsonObject {
    put("type", type)
    when (value) {
      is Number -> put("value", value)
      is Boolean -> put("value", value)
      else -> put("value", value.toString())
    }
  }

  private fun expr(op: String, vararg args: JsonElement) = buildJsonObject {
    put("type", "expr")
    put("op", op)
    put("args", JsonArray(args.toList()))
  }

  private fun state(name: String) = buildJsonObject {
    put("type", "state")
    put("variable", name)
  }

  private fun modifier(type: String, vararg fields: Pair<String, JsonElement>) = buildJsonObject {
    put("type", type)
    fields.forEach { (k, v) -> put(k, v) }
  }

  private fun node(
    id: String,
    componentId: String,
    properties: Map<String, JsonElement> = emptyMap(),
    modifiers: List<JsonElement> = emptyList(),
    children: List<String> = emptyList(),
  ) =
    UiBuilderNode(
      id,
      componentId,
      properties = JsonObject(properties),
      modifiers = JsonArray(modifiers),
      slots = if (children.isEmpty()) emptyMap() else mapOf("children" to children),
    )

  private val fillMaxSize = modifier("fillMaxSize")

  private fun garage(open: Boolean = true, sun: Double = 0.1, density: Int = 2): UiBuilderDocument {
    val nodes =
      listOf(
        node(
          "card",
          "layout/box",
          modifiers =
            listOf(
              fillMaxSize,
              modifier("background", "color" to literal("colorToken", "accent")),
            ),
          children = listOf("scene", "door-well", "night"),
        ),
        node(
          "scene",
          "asset/image",
          mapOf(
            "assetKey" to literal("string", "scene"),
            "contentScale" to literal("enum", "crop"),
          ),
          listOf(fillMaxSize),
        ),
        node(
          "door-well",
          "layout/box",
          mapOf("contentAlignment" to literal("enum", "topCenter")),
          listOf(
            modifier("offset", "xDp" to JsonPrimitive(40), "yDp" to JsonPrimitive(30)),
            modifier("size", "widthDp" to JsonPrimitive(120), "heightDp" to JsonPrimitive(90)),
          ),
          listOf("inside", "door"),
        ),
        node(
          "inside",
          "asset/image",
          mapOf(
            "assetKey" to literal("string", "inside"),
            "contentDescription" to literal("string", "Garage"),
          ),
          listOf(fillMaxSize),
        ),
        node(
          "door",
          "asset/image",
          mapOf("assetKey" to literal("string", "door")),
          listOf(
            fillMaxSize,
            buildJsonObject {
              put("type", "remoteCall")
              put("name", "graphicsLayer")
              putJsonObject("args") {
                put(
                  "rotationX",
                  expr("select", state("open"), literal("float", 86.0), literal("float", 0.0)),
                )
                put("transformOriginY", literal("float", 0.0))
                put("cameraDistance", literal("float", 12.0))
                put("alpha", literal("float", 1.0))
                put("translationY", literal("float", 6.0))
              }
            },
          ),
        ),
        node(
          "night",
          "layout/box",
          modifiers =
            listOf(
              fillMaxSize,
              modifier(
                "alpha",
                "alpha" to
                  expr(
                    "mul",
                    expr(
                      "sub",
                      literal("float", 1.0),
                      expr(
                        "smoothstep",
                        literal("float", 0.0),
                        literal("float", 0.5),
                        state("sun"),
                      ),
                    ),
                    literal("float", 0.6),
                  ),
              ),
              modifier("background", "color" to literal("color", "#FF000000")),
            ),
        ),
      )
    return UiBuilderDocument(
      schema = "ui-builder-design-v1",
      id = "garage",
      title = "Garage",
      revision = 1,
      catalogPin =
        buildJsonObject {
          put("systemId", "ha-cards")
          put("catalogRevision", "1")
          put("capabilityDigest", "sha256:ha-cards")
          put("nativeRuntimeId", "ha-cards")
        },
      environment =
        buildJsonObject {
          put("widthDp", 200)
          put("heightDp", 150)
          put("density", density)
          put("theme", "dark")
          put("locale", "en-US")
          put("fontScale", 1)
          put("layoutDirection", "ltr")
        },
      stateVariables =
        buildJsonObject {
          putJsonObject("open") {
            put("type", "value")
            put("valueType", "bool")
            put("nullable", false)
            put("persistence", "preview")
            put("initialValue", open)
          }
          putJsonObject("sun") {
            put("type", "value")
            put("valueType", "float")
            put("nullable", false)
            put("persistence", "preview")
            put("initialValue", sun)
          }
        },
      roots = listOf("card"),
      nodes = nodes.associateBy { it.id },
      assets =
        buildJsonObject {
          put("scene", uploaded("scene-key"))
          put("inside", uploaded("inside-key"))
          putJsonObject("door") {
            put("mediaType", "image/png")
            put("contentDigest", "sha256:door")
            putJsonObject("source") {
              put("type", "embedded")
              put("base64", PNG)
            }
          }
        },
    )
  }

  private fun uploaded(storageKey: String) = buildJsonObject {
    put("mediaType", "image/png")
    put("contentDigest", "sha256:$storageKey")
    putJsonObject("source") {
      put("type", "uploaded")
      put("storageKey", storageKey)
    }
  }

  /** The host's store: uploaded keys answer, as the server's asset store does. */
  private val store = WidgetAssetBytes { key ->
    if (key == "scene" || key == "inside") PNG else null
  }

  private fun emitted(document: UiBuilderDocument = garage()): JsonObject {
    val result = RemoteDocumentJsonExporter.export(document, book, store)
    assertIs<RemoteDocumentJsonExporter.Result.Emitted>(result, "$result")
    return Json.parseToJsonElement(result.source).jsonObject
  }

  private fun JsonObject.components(): List<JsonObject> = buildList {
    fun walk(value: JsonElement) {
      when (value) {
        is JsonObject -> {
          if ("type" in value) add(value)
          value.values.forEach(::walk)
        }
        is JsonArray -> value.forEach(::walk)
        else -> Unit
      }
    }
    walk(this@components.getValue("root"))
  }

  private fun JsonObject.modifiers(): List<JsonObject> =
    (this["modifiers"] as JsonArray).map { it.jsonObject }

  @Test
  fun `the garage card lowers, pictures inlined once each`() {
    val source = emitted()
    assertEquals(
      RemoteDocumentJsonExporter.STATE_PROFILE,
      source["compilerProfile"]?.jsonPrimitive?.content,
    )
    val resources = source.components().first { it["type"]?.jsonPrimitive?.content == "resources" }
    val bitmaps = resources.getValue("bitmaps").jsonObject
    assertEquals(3, bitmaps.size, "$bitmaps")
    assertTrue(bitmaps.values.all { it.jsonObject["base64"]?.jsonPrimitive?.content == PNG })
    val images = source.components().filter { it["type"]?.jsonPrimitive?.content == "image" }
    assertEquals(3, images.size)
    assertEquals(
      setOf("crop"),
      images.map { it.getValue("contentScale").jsonPrimitive.content }.toSet(),
    )
    assertEquals("Garage", images[1]["contentDescription"]?.jsonPrimitive?.content)
    images.forEach {
      val name = it.getValue("bitmap").jsonPrimitive.content.removePrefix("@bitmaps.")
      assertTrue(name in bitmaps, name)
    }
  }

  @Test
  fun `the well is placed by its offset and aligns by contentAlignment`() {
    val well =
      emitted().components().single {
        it["type"]?.jsonPrimitive?.content == "box" && it.modifiers().any { m -> "offset" in m }
      }
    assertEquals("center", well.getValue("horizontalAlignment").jsonPrimitive.content)
    assertEquals("top", well.getValue("verticalAlignment").jsonPrimitive.content)
    // dp in the design, pixels at density 2 in the document.
    val offset = well.modifiers().first { "offset" in it }.getValue("offset").jsonObject
    assertEquals(80.0, offset.getValue("x").jsonPrimitive.double)
    assertEquals(60.0, offset.getValue("y").jsonPrimitive.double)
  }

  @Test
  fun `the door rotates about its top by the open state, as the preview stands`() {
    fun layer(open: Boolean) =
      emitted(garage(open = open))
        .components()
        .flatMap { c ->
          if (c["type"]?.jsonPrimitive?.content == "image") c.modifiers() else emptyList()
        }
        .single { "graphicsLayer" in it }
        .getValue("graphicsLayer")
        .jsonObject
    val open = layer(true)
    assertEquals(86.0, open.getValue("rotationX").jsonPrimitive.double)
    assertEquals(0.0, open.getValue("transformOriginY").jsonPrimitive.double)
    // Unsaid, the origin is centred, as `RemoteModifier.graphicsLayer` writes it.
    assertEquals(0.5, open.getValue("transformOriginX").jsonPrimitive.double)
    assertEquals(12.0, open.getValue("cameraDistance").jsonPrimitive.double)
    assertEquals(1.0, open.getValue("alpha").jsonPrimitive.double)
    assertEquals(0.0, layer(false).getValue("rotationX").jsonPrimitive.double)
  }

  @Test
  fun `graphicsLayer translations are pixels, written as given at density 2`() {
    // Unlike `offset`'s dp, a graphicsLayer translation is pixels in the design, as the editor's
    // canvas and the Kotlin lane draw it, so density 2 leaves it as authored.
    val layer =
      emitted(garage(density = 2))
        .components()
        .flatMap { c ->
          if (c["type"]?.jsonPrimitive?.content == "image") c.modifiers() else emptyList()
        }
        .single { "graphicsLayer" in it }
        .getValue("graphicsLayer")
        .jsonObject
    assertEquals(6.0, layer.getValue("translationY").jsonPrimitive.double)
  }

  @Test
  fun `a theme colour reads the catalog's Remote JSON theme`() {
    val card = emitted().components().first { it["type"]?.jsonPrimitive?.content == "box" }
    assertEquals(
      "#FFB26A00",
      card.modifiers().first { "background" in it }.getValue("background").jsonPrimitive.content,
    )
  }

  @Test
  fun `a theme colour the catalog does not declare is refused by name`() {
    val result = RemoteDocumentJsonExporter.export(garage(), RemoteJsonRecipeBook.EMPTY, store)
    assertIs<RemoteDocumentJsonExporter.Result.Refused>(result)
    assertTrue(result.reasons.any { "theme colour `accent`" in it }, "${result.reasons}")
  }

  @Test
  fun `the night scrim's alpha is its expression at the preview state`() {
    fun alpha(sun: Double) =
      emitted(garage(sun = sun))
        .components()
        .last { it["type"]?.jsonPrimitive?.content == "box" }
        .modifiers()
        .first { "graphicsLayer" in it }
        .getValue("graphicsLayer")
        .jsonObject
        .getValue("alpha")
        .jsonPrimitive
        .double
    // smoothstep(0, 0.5, 0.1) = 0.104, so (1 - 0.104) * 0.6.
    assertEquals(0.5376, alpha(0.1), 1e-4)
    assertEquals(0.0, alpha(0.9), 1e-9)
  }

  @Test
  fun `an uploaded picture the host cannot read is refused by key`() {
    val result = RemoteDocumentJsonExporter.export(garage(), book, WidgetAssetBytes { null })
    assertIs<RemoteDocumentJsonExporter.Result.Refused>(result)
    assertTrue(result.reasons.any { "`scene`" in it && "uploaded" in it }, "${result.reasons}")
  }

  @Test
  fun `the protocol document lowers the same way`() {
    val document = garage()
    val viaProtocol = RemoteDocumentJsonExporter.export(document.toDesignDocumentV1(), book, store)
    assertIs<RemoteDocumentJsonExporter.Result.Emitted>(viaProtocol, "$viaProtocol")
    assertEquals(
      (RemoteDocumentJsonExporter.export(document, book, store)
          as RemoteDocumentJsonExporter.Result.Emitted)
        .source,
      viaProtocol.source,
    )
  }

  /**
   * Compiled by the authoring-JSON compiler this build links, once that compiler has the state
   * profile's `image` and full `graphicsLayer` (compose-ai-tools' remotecompose-json, after
   * 2.113.4). Until then the probe says so and the shape tests above stand alone.
   */
  @Test
  fun `the lowered card compiles where the compiler draws images`() {
    if (!imagesCompile) return
    assertTrue(RemoteComposeJson.compile(emitted().toString()).isNotEmpty())
  }

  private val imagesCompile: Boolean by lazy {
    runCatching {
      RemoteComposeJson.compile(
        """{"compilerProfile":"${RemoteDocumentJsonExporter.STATE_PROFILE}","header":{"width":4,"height":4},"root":[{"type":"resources","bitmaps":{"p":{"base64":"$PNG"}}},{"type":"image","bitmap":"@bitmaps.p"}]}""",
      )
    }
      .isSuccess
  }

  private companion object {
    /** A 4×2 opaque red PNG. */
    const val PNG =
      "iVBORw0KGgoAAAANSUhEUgAAAAQAAAACCAYAAAB/qH1jAAAAEklEQVR4nGP4z8DwHxkzoAsAAA8hD/EEN8afAAAAAElFTkSuQmCC"
  }
}
