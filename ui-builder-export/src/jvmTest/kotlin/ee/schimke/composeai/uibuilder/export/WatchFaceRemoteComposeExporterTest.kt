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

  /**
   * The calls the `rc-watchface` catalog fixture (watchface-tools' generated catalog) publishes.
   */
  private val calls: Map<String, RemoteComponentCall> by lazy {
    val catalog =
      Json.parseToJsonElement(File(fixtures, "rc-watchface/ui-builder.json").readText())
        as JsonObject
    val semantics = catalog["statusSemantics"] as JsonObject
    RemoteComponentCall.from(semantics["remoteComposeSource"] as JsonObject)
  }

  private fun emitted(
    document: UiBuilderDocument,
    options: WatchFaceRemoteComposeExporter.Options =
      WatchFaceRemoteComposeExporter.Options(calls = calls),
  ) =
    WatchFaceRemoteComposeExporter.export(document, options).let {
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

  /**
   * The adaptive template (watchface-tools' `adaptive-watch-face`): its groups' `rc/state-variant`s
   * become `poses` over one bottom-inset state, read from `rc/layout-states`, and the same design
   * still exports to WFF, at rest, with the adaptive nodes noted rather than refused.
   */
  @Test
  fun `the adaptive template writes its bottom-inset poses and stays a WFF face at rest`() {
    val document = design("rc-watchface", "adaptive-watch-face")
    val result = emitted(document)
    assertTrue(!result.remoteOnly, "layout states do not make a face Remote-only")
    golden("rc-watchface", "adaptive-watch-face", result.source)
    assertTrue(
      "val insetBottom = WatchFaceStates.insetBottom(authored = 150f, durationMillis = 250)" in
        result.source,
      result.source,
    )
    assertTrue(
      "WatchFacePose(insetBottom, y = 222f, windowStart = 0.2f)" in result.source,
      result.source,
    )
    assertTrue(
      "WatchFacePose(insetBottom, y = -60f, scale = 0.75f, windowEnd = 0.7f)" in result.source,
      result.source,
    )
    assertEquals(emptyList(), result.notes.filter { "state" in it || "publishes no call" in it })

    val wffResult = WatchFaceXmlExporter.export(document)
    val wff =
      assertIs<WatchFaceXmlExporter.Result.Emitted>(
        wffResult,
        (wffResult as? WatchFaceXmlExporter.Result.Refused)?.reasons.toString(),
      )
    assertTrue("rc/" !in wff.xml, wff.xml)
    assertEquals(
      setOf("rc/layout-states", "rc/state-variant"),
      wff.notes.mapNotNull { Regex("`(rc/[a-z-]+)`").find(it)?.groupValues?.get(1) }.toSet(),
    )
  }

  @Test
  fun `a state variant for a state this export does not know is noted, not written`() {
    val document = design("rc-watchface", "adaptive-watch-face")
    val variant = document.nodes.getValue("steps-inset")
    val state =
      JsonObject(
        mapOf(
          "type" to kotlinx.serialization.json.JsonPrimitive("string"),
          "value" to kotlinx.serialization.json.JsonPrimitive("expanded.2"),
        ),
      )
    val unknown = variant.copy(properties = JsonObject(variant.properties + ("state" to state)))
    val result = emitted(document.copy(nodes = document.nodes + ("steps-inset" to unknown)))
    assertTrue(result.notes.any { "no layout state `expanded.2`" in it }, result.notes.toString())
    assertTrue("y = 222f" !in result.source)
  }

  /**
   * The adaptive template with its step count made expandable: the slot grows into a card while the
   * host expands slot 0, the clock fades out for it, and the inset still outranks it.
   */
  private fun expandableDesign(): UiBuilderDocument {
    val base =
      Json.parseToJsonElement(
          File(fixtures, "rc-watchface/designs/adaptive-watch-face.json").readText(),
        )
        .let { it as JsonObject }
    fun value(v: Any): JsonObject =
      JsonObject(
        mapOf(
          "type" to JsonPrimitive(if (v is String) "string" else "float"),
          "value" to if (v is String) JsonPrimitive(v) else JsonPrimitive(v as Number),
        ),
      )
    fun node(
      id: String,
      component: String,
      properties: Map<String, Any>,
      slots: Map<String, List<String>> = emptyMap(),
    ) =
      JsonObject(
        mapOf(
          "id" to JsonPrimitive(id),
          "componentId" to JsonPrimitive(component),
          "properties" to JsonObject(properties.mapValues { value(it.value) }),
          "modifiers" to kotlinx.serialization.json.JsonArray(emptyList()),
          "slots" to
            JsonObject(
              slots.mapValues { (_, ids) ->
                kotlinx.serialization.json.JsonArray(ids.map(::JsonPrimitive))
              },
            ),
        ),
      )
    val nodes = base["nodes"] as JsonObject
    val scene = nodes["scene"] as JsonObject
    val sceneSlots = scene["slots"] as JsonObject
    val content =
      (sceneSlots["content"] as kotlinx.serialization.json.JsonArray).map {
        JsonPrimitive(if ((it as JsonPrimitive).content == "steps") "expandable" else it.content)
      }
    val clock = nodes["clock-group"] as JsonObject
    val clockSlots = clock["slots"] as JsonObject
    val clockContent =
      (clockSlots["content"] as kotlinx.serialization.json.JsonArray) + JsonPrimitive("clock-fade")
    val states = nodes["states"] as JsonObject
    val edited =
      nodes +
        mapOf(
          "scene" to
            JsonObject(
              scene +
                ("slots" to
                  JsonObject(
                    sceneSlots + ("content" to kotlinx.serialization.json.JsonArray(content)),
                  )),
            ),
          "clock-group" to
            JsonObject(
              clock +
                ("slots" to
                  JsonObject(
                    clockSlots + ("content" to kotlinx.serialization.json.JsonArray(clockContent)),
                  )),
            ),
          "clock-fade" to
            node(
              "clock-fade",
              "rc/state-variant",
              mapOf("state" to "complication.0.expanded", "alpha" to 0, "windowEnd" to 0.4),
            ),
          "states" to
            JsonObject(
              states +
                ("properties" to
                  JsonObject(
                    (states["properties"] as JsonObject) + ("expandedDurationMs" to value(500)),
                  )),
            ),
          "expandable" to
            node(
              "expandable",
              "rc/expandable-slot",
              mapOf(
                "cardX" to 60,
                "cardY" to 120,
                "cardWidth" to 330,
                "cardHeight" to 210,
                "cardColor" to "#ff1e2a33",
              ),
              mapOf("compact" to listOf("steps"), "expanded" to listOf("card-title")),
            ),
          "card-title" to
            node(
              "card-title",
              "wff/part-draw",
              mapOf(
                "shape" to "rectangle",
                "x" to 20,
                "y" to 20,
                "width" to 290,
                "height" to 40,
                "fillColor" to "#ffffffff",
              ),
            ),
        )
    return Json.decodeFromString(
      UiBuilderDocument.serializer(),
      JsonObject(base + ("nodes" to JsonObject(edited))).toString(),
    )
  }

  /** [expandableDesign] with a pink shape round the step slot as its cue, 65 wide at (24, 24). */
  private fun cuedDesign(): UiBuilderDocument {
    val base = expandableDesign()
    fun value(v: Any): JsonObject =
      JsonObject(
        mapOf(
          "type" to JsonPrimitive(if (v is String) "string" else "float"),
          "value" to if (v is String) JsonPrimitive(v) else JsonPrimitive(v as Number),
        ),
      )
    val shape =
      UiBuilderNode(
        id = "cue-shape",
        componentId = "wff/part-draw",
        properties =
          JsonObject(
            mapOf(
              "shape" to value("ellipse"),
              "x" to value(160),
              "y" to value(318),
              "width" to value(130),
              "height" to value(70),
              "fillColor" to value("#ffffc4d6"),
            ),
          ),
      )
    val expandable = base.nodes.getValue("expandable")
    return base.copy(
      nodes =
        base.nodes +
          mapOf(
            "cue-shape" to shape,
            "expandable" to
              expandable.copy(
                properties =
                  JsonObject(
                    expandable.properties +
                      mapOf("cueX" to value(24), "cueY" to value(24), "cueSize" to value(65)),
                  ),
                slots = expandable.slots + ("cue" to listOf("cue-shape")),
              ),
          ),
    )
  }

  /**
   * The adaptive template taking part in editing: the clock fades for the whole session, the title
   * shrinks while setting 1 is edited, `rc/layout-states` lists two settings and the step slot
   * restyles its highlight ring.
   */
  private fun editingDesign(): UiBuilderDocument {
    val base = design("rc-watchface", "adaptive-watch-face")
    fun value(v: Any): JsonObject =
      JsonObject(
        mapOf(
          "type" to JsonPrimitive(if (v is String) "string" else "float"),
          "value" to if (v is String) JsonPrimitive(v) else JsonPrimitive(v as Number),
        ),
      )
    fun node(id: String, component: String, properties: Map<String, Any>) =
      UiBuilderNode(
        id = id,
        componentId = component,
        properties = JsonObject(properties.mapValues { value(it.value) }),
      )
    fun withChild(id: String, slot: String, child: String): UiBuilderNode {
      val at = base.nodes.getValue(id)
      return at.copy(slots = at.slots + (slot to at.slots[slot].orEmpty() + child))
    }
    val states = base.nodes.getValue("states")
    return base.copy(
      nodes =
        base.nodes +
          mapOf(
            "clock-editing" to
              node(
                "clock-editing",
                "rc/state-variant",
                mapOf("state" to "editing", "alpha" to 102),
              ),
            "title-setting" to
              node(
                "title-setting",
                "rc/state-variant",
                mapOf("state" to "editing.setting.1", "scale" to 0.8),
              ),
            "steps-ring" to
              node("steps-ring", "rc/edit-highlight", mapOf("shape" to "roundRect", "stroke" to 3)),
            "clock-group" to withChild("clock-group", "content", "clock-editing"),
            "title-group" to withChild("title-group", "content", "title-setting"),
            "steps" to withChild("steps", "variants", "steps-ring"),
            "states" to
              states.copy(
                properties =
                  JsonObject(
                    states.properties +
                      mapOf(
                        "editingSettings" to value("style, accent"),
                        "editingDurationMs" to value(350),
                      ),
                  ),
              ),
          ),
    )
  }

  @Test
  fun `editing states are written above the inset, with the settings the host steps through`() {
    val result = emitted(editingDesign())
    val source = result.source
    for (expected in
      listOf(
        "val (editing, editingSetting1, insetBottom) =",
        "WatchFaceStates.editing(durationMillis = 350)",
        "WatchFaceStates.editingSetting(index = 1, durationMillis = 350)",
        "WatchFacePose(editing, alpha = 0.4f)",
        "WatchFacePose(editingSetting1, scale = 0.8f)",
        "WatchFaceAdaptive(editing = WatchFaceAdaptive.Editing(listOf(\"style\", \"accent\"), 350), " +
          "insetBottom = WatchFaceAdaptive.Inset(150f, 250))",
      )) {
      assertTrue(expected in source, "no `$expected` in\n$source")
    }
    assertTrue(source.indexOf("WatchFaceStates.editing(") < source.indexOf("insetBottom("), source)
    assertTrue("rc/edit-highlight" !in source, "the ring is the player's: $source")
    assertTrue(result.notes.any { "editing highlight" in it }, result.notes.toString())
    assertTrue(result.notes.none { "no layout state" in it }, result.notes.toString())
  }

  @Test
  fun `a face with an edit highlight is still written to WFF, at rest`() {
    val result = WatchFaceXmlExporter.export(editingDesign())
    val wff =
      assertIs<WatchFaceXmlExporter.Result.Emitted>(
        result,
        (result as? WatchFaceXmlExporter.Result.Refused)?.reasons.toString(),
      )
    assertTrue("rc/" !in wff.xml, wff.xml)
    assertTrue("<ComplicationSlot" in wff.xml, wff.xml)
    assertTrue(wff.notes.any { "steps-ring" in it }, wff.notes.toString())
  }

  @Test
  fun `a face that lists settings but poses nothing for them still tells its host`() {
    val document = editingDesign()
    val bare =
      document.copy(nodes = document.nodes - "clock-editing" - "title-setting").let { d ->
        d.copy(
          nodes =
            d.nodes +
              listOf("clock-group", "title-group").associateWith { id ->
                val at = d.nodes.getValue(id)
                at.copy(
                  slots =
                    at.slots.mapValues { (_, ids) ->
                      ids - "clock-editing" - "title-setting"
                    },
                )
              },
        )
      }
    val source = emitted(bare).source
    assertTrue(
      "editing = WatchFaceAdaptive.Editing(listOf(\"style\", \"accent\"), 350)" in source,
      source,
    )
    assertTrue("WatchFaceStates.editing(" !in source, source)
  }

  @Test
  fun `an expandable slot's cue is written to the source and kept at rest in WFF`() {
    val document = cuedDesign()
    val source = emitted(document).source
    for (expected in
      listOf(
        "cueAt = WatchFaceExpandableCue(x = 24f, y = 24f, size = 65f),",
        "import ee.schimke.watchface.remote.WatchFaceExpandableCue",
        "cue = {",
      )) {
      assertTrue(expected in source, "no `$expected` in\n$source")
    }
    assertTrue(source.indexOf("cue = {") < source.indexOf("compact = {"), source)
    val wff =
      assertIs<WatchFaceXmlExporter.Result.Emitted>(WatchFaceXmlExporter.export(document)).xml
    val shape = wff.indexOf("<Ellipse")
    assertTrue(shape >= 0, "the cue's shape is drawn in WFF: $wff")
    assertTrue(shape < wff.indexOf("<ComplicationSlot"), "before the slot it sits under: $wff")
  }

  @Test
  fun `an expandable slot writes its card, gated below the inset, and WFF keeps its slot`() {
    val document = expandableDesign()
    val result = emitted(document)
    assertTrue(result.remoteOnly, "the card is Remote Compose only")
    golden("rc-watchface", "adaptive-expandable-watch-face", result.source)
    val source = result.source
    for (expected in
      listOf(
        "val (insetBottom, expanded0) =",
        "WatchFaceStates.prioritized(",
        "WatchFaceStates.insetBottom(authored = 150f, durationMillis = 250)",
        "WatchFaceStates.expanded(slot = 0, durationMillis = 500)",
        "WatchFacePose(expanded0, alpha = 0f, windowEnd = 0.4f)",
        "import ee.schimke.watchface.remote.WatchFaceAdaptive",
        "WatchFaceExpandableSlot(",
        "state = expanded0,",
        "card = WatchFaceClipArea(60f, 120f, 330f, 210f),",
        "poses = listOf(WatchFacePose(insetBottom, y = 222f, windowStart = 0.2f)),",
        "compact = {",
        "expanded = {",
        "val AdaptiveWatchFaceAdaptive: WatchFaceAdaptive =",
        "WatchFaceAdaptive(insetBottom = WatchFaceAdaptive.Inset(150f, 250), " +
          "expandable = listOf(WatchFaceAdaptive.Expandable(0, 500)))",
      )) {
      assertTrue(expected in source, "no `$expected` in\n$source")
    }
    assertEquals(emptyList(), result.notes.filter { "state" in it || "expandable" in it })

    val wffResult = WatchFaceXmlExporter.export(document)
    val wff =
      assertIs<WatchFaceXmlExporter.Result.Emitted>(
        wffResult,
        (wffResult as? WatchFaceXmlExporter.Result.Refused)?.reasons.toString(),
      )
    assertTrue("rc/" !in wff.xml, wff.xml)
    assertTrue("<ComplicationSlot" in wff.xml, "WFF keeps the compact slot")
    assertTrue(
      wff.notes.any { "WFF keeps its complication slot `steps`" in it },
      wff.notes.toString(),
    )
  }

  @Test
  fun `the archetype templates export from the catalog's calls`() {
    for ((name, expected) in
      listOf(
        "dive-watch-face" to "RemoteDiveBezel(",
        "dress-watch-face" to "RemoteGuillocheDial(",
        "lcd-watch-face" to "RemoteSegmentTime(",
      )) {
      val result = emitted(design("rc-watchface", name))
      assertTrue(result.remoteOnly)
      assertTrue(expected in result.source, "$name: no $expected")
      assertEquals(emptyList(), result.notes.filter { "publishes no call" in it }, name)
      golden("rc-watchface", name, result.source)
    }
  }

  /**
   * Every `rc/…` component the catalog publishes, from a node with no properties, one function
   * each: watchface-tools compiles this file and plays each function against its interpreter.
   */
  @Test
  fun `every rc component exports from its published call`() {
    val template = design("rc-watchface", "remote-watch-face")
    val scene = template.nodes.getValue(template.roots.single())
    assertEquals(44, calls.size, calls.keys.toString())
    val imports = sortedSetOf<String>()
    val bodies = StringBuilder()
    for (id in calls.keys) {
      val node = UiBuilderNode(id = "component", componentId = id)
      val document =
        template.copy(
          nodes =
            mapOf(
              scene.id to scene.copy(slots = mapOf("content" to listOf(node.id))),
              node.id to node,
            ),
        )
      val name =
        "Component" +
          id.removePrefix("rc/").split('-').joinToString("") {
            it.replaceFirstChar(Char::uppercaseChar)
          }
      val source =
        emitted(
            document,
            WatchFaceRemoteComposeExporter.Options(functionName = name, calls = calls),
          )
          .source
      source.lines().filter { it.startsWith("import ") }.forEach(imports::add)
      bodies.appendLine().append(source.substring(source.indexOf("@Composable")))
    }
    val file = buildString {
      appendLine(
        "// Generated by compose-ui-builder: every rc-watchface component, from a node with no",
      )
      appendLine("// properties, as the catalog's published call writes it.")
      appendLine("package com.example.watchface")
      appendLine()
      imports.forEach(::appendLine)
      append(bodies)
    }
    golden("rc-watchface", "components", file)
  }

  @Test
  fun `an rc component the catalog publishes no call for is named, not guessed`() {
    val result =
      emitted(
        design("rc-watchface", "remote-watch-face"),
        WatchFaceRemoteComposeExporter.Options(calls = emptyMap()),
      )
    assertFalse("RemoteTickRing(" in result.source)
    assertTrue(
      result.notes.any { "publishes no call for `rc/tick-ring`" in it },
      result.notes.toString(),
    )
  }

  @Test
  fun `a property the call cannot write falls back to its default`() {
    val template = design("rc-watchface", "dress-watch-face")
    val hands = template.nodes.getValue("hands")
    val odd =
      template.copy(
        nodes =
          template.nodes +
            ("hands" to
              hands.copy(
                properties =
                  JsonObject(
                    hands.properties +
                      mapOf(
                        "style" to
                          JsonObject(
                            mapOf(
                              "type" to JsonPrimitive("string"),
                              "value" to JsonPrimitive("Nope\"); evil()"),
                            ),
                          ),
                      ),
                  ),
              )),
      )
    val source = emitted(odd).source
    assertTrue("style = HandStyle.DAUPHINE" in source, source)
    assertFalse("evil" in source)
  }

  @Test
  fun `a malformed call is not offered`() {
    val semantics =
      Json.parseToJsonElement(
        """{"calls":{
          "rc/ok":{"function":"RemoteOk","imports":["a.b.RemoteOk"],
            "arguments":[{"parameter":"x","property":"x","value":"float"}]},
          "rc/kind":{"function":"RemoteKind","imports":[],
            "arguments":[{"parameter":"x","property":"x","value":"lambda"}]},
          "rc/name":{"function":"Remote(); evil","imports":[],"arguments":[]},
          "rc/template":{"function":"RemoteTemplate","imports":[],
            "arguments":[{"parameter":"x","property":"x","value":"string",
              "template":"WatchFaceData.source(%d)"}]},
          "rc/inject":{"function":"RemoteInject","imports":[],
            "arguments":[{"parameter":"x","property":"x","value":"float",
              "template":"run { evil() }; (%s)"}]}
        }}""",
      ) as JsonObject
    assertEquals(setOf("rc/ok"), RemoteComponentCall.from(semantics).keys)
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

  /** The digital template's scene holding only [nodes] (id to component and properties). */
  private fun sceneWith(vararg nodes: Triple<String, String, Map<String, Any>>): UiBuilderDocument {
    val base =
      Json.parseToJsonElement(
          File(fixtures, "wff-watchface/designs/digital-watch-face.json").readText(),
        )
        .let { it as JsonObject }
    val scene = (base["nodes"] as JsonObject)["scene"] as JsonObject
    fun node(id: String, component: String, properties: Map<String, Any>) =
      JsonObject(
        mapOf(
          "id" to JsonPrimitive(id),
          "componentId" to JsonPrimitive(component),
          "properties" to
            JsonObject(
              properties.mapValues { (_, v) ->
                JsonObject(
                  mapOf(
                    "type" to JsonPrimitive(if (v is String) "string" else "float"),
                    "value" to if (v is String) JsonPrimitive(v) else JsonPrimitive(v as Number),
                  ),
                )
              },
            ),
          "modifiers" to kotlinx.serialization.json.JsonArray(emptyList()),
          "slots" to JsonObject(emptyMap()),
        ),
      )
    val newScene =
      JsonObject(
        scene +
          ("slots" to
            JsonObject(
              mapOf(
                "content" to
                  kotlinx.serialization.json.JsonArray(nodes.map { JsonPrimitive(it.first) }),
              ),
            )),
      )
    val allNodes =
      mapOf("scene" to newScene) + nodes.associate { (id, c, p) -> id to node(id, c, p) }
    return Json.decodeFromJsonElement(
      UiBuilderDocument.serializer(),
      JsonObject(base + ("nodes" to JsonObject(allNodes))),
    )
  }

  @Test
  fun `parts keep their own pivot, size, arc direction and hand anchor`() {
    val source =
      emitted(
          sceneWith(
            Triple(
              "bar",
              "wff/part-draw",
              mapOf(
                "x" to 300,
                "y" to 200,
                "width" to 100,
                "height" to 20,
                "angle" to 90,
                "shape" to "rectangle",
                "fillColor" to "#ffff0000",
              ),
            ),
            Triple(
              "fill",
              "wff/part-draw",
              mapOf("shape" to "rectangle", "fillColor" to "#ff00ff00"),
            ),
            Triple(
              "arc",
              "wff/part-draw",
              mapOf(
                "x" to 25,
                "y" to 25,
                "width" to 400,
                "height" to 400,
                "shape" to "arc",
                "endAngle" to 90,
                "direction" to "COUNTER_CLOCKWISE",
                "strokeColor" to "#ffff0000",
              ),
            ),
            Triple(
              "line",
              "wff/part-draw",
              mapOf(
                "x" to 0,
                "y" to 0,
                "width" to 450,
                "height" to 450,
                "shape" to "line",
                "startX" to 225,
                "startY" to 40,
                "endX" to 225,
                "endY" to 90,
                "strokeColor" to "#ffffffff",
              ),
            ),
            Triple(
              "ghost",
              "wff/part-draw",
              mapOf("shape" to "rectangle", "alpha" to 0, "fillColor" to "#ff123456"),
            ),
            Triple(
              "half",
              "wff/part-text",
              mapOf("text" to "HALF", "alpha" to 128, "color" to "#ffffffff"),
            ),
            Triple(
              "dial",
              "wff/part-draw",
              mapOf(
                "x" to 100,
                "y" to 100,
                "width" to 300,
                "height" to 300,
                "shape" to "arc",
                "centerX" to 50,
                "centerY" to 60,
                "shapeWidth" to 40,
                "shapeHeight" to 20,
                "strokeColor" to "#ff00ff00",
              ),
            ),
            Triple(
              "hand",
              "wff/clock-hand",
              mapOf(
                "type" to "hour",
                "x" to 219,
                "y" to 105,
                "width" to 12,
                "height" to 120,
                "pivotY" to 1,
              ),
            ),
          ),
        )
        .source
    // A turned part is drawn at (0, 0) of a group at the part, turning on the part's own centre.
    assertTrue("x = 300f, y = 200f, width = 100f, height = 20f, angle = 90f" in source, source)
    // A part with no size takes its enclosing box's.
    assertTrue("Float.NaN" in source, source)
    assertTrue("clockwise = false" in source, source)
    assertTrue("pivotY = 1f" in source, source)
    // Alpha: 0 is not drawn, 128 halves the colour's alpha.
    assertTrue("0xFF123456" !in source, source)
    assertTrue("0x80FFFFFF" in source, source)
    // An inline arc in its own box: centred at (150, 160), 40 x 20.
    for (v in listOf("130f", "150f", "40f", "20f")) assertTrue(v in source, source)
    // A shorthand line keeps its own endpoints.
    for (end in listOf("startX = 225f", "startY = 40f", "endX = 225f", "endY = 90f")) {
      assertTrue(end in source, source)
    }
  }

  @Test
  fun `ambient-only content plays only in ambient, and a missing configuration branch draws nothing`() {
    val json =
      Json.parseToJsonElement(
        File(fixtures, "wff-watchface/designs/digital-watch-face.json").readText(),
      ) as JsonObject
    fun value(v: String) =
      JsonObject(mapOf("type" to JsonPrimitive("string"), "value" to JsonPrimitive(v)))
    fun node(
      id: String,
      component: String,
      props: Map<String, String>,
      slots: Map<String, List<String>> = emptyMap(),
    ) =
      id to
        JsonObject(
          mapOf(
            "id" to JsonPrimitive(id),
            "componentId" to JsonPrimitive(component),
            "properties" to JsonObject(props.mapValues { value(it.value) }),
            "modifiers" to kotlinx.serialization.json.JsonArray(emptyList()),
            "slots" to
              JsonObject(
                slots.mapValues { (_, ids) ->
                  kotlinx.serialization.json.JsonArray(ids.map(::JsonPrimitive))
                },
              ),
          ),
        )
    val scene = ((json["nodes"] as JsonObject)["scene"] as JsonObject)
    val nodes =
      mapOf(
        "scene" to
          JsonObject(
            scene +
              ("slots" to
                JsonObject(
                  mapOf(
                    "content" to
                      kotlinx.serialization.json.JsonArray(
                        listOf(JsonPrimitive("ambient-text"), JsonPrimitive("cfg")),
                      ),
                    "configurations" to
                      kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive("setting"))),
                  ),
                )),
          ),
        node(
          "ambient-text",
          "wff/part-text",
          mapOf("text" to "AMBIENT", "alpha" to "0", "color" to "#ffffffff"),
          mapOf("content" to listOf("v")),
        ),
        node("v", "wff/variant", mapOf("mode" to "AMBIENT", "target" to "alpha", "value" to "255")),
        node(
          "setting",
          "wff/boolean-configuration",
          mapOf("id" to "showRed", "defaultValue" to "FALSE"),
        ),
        node(
          "cfg",
          "wff/scene-boolean-configuration",
          mapOf("id" to "showRed"),
          mapOf("options" to listOf("t")),
        ),
        node(
          "t",
          "wff/scene-boolean-option",
          mapOf("id" to "TRUE"),
          mapOf("content" to listOf("red")),
        ),
        node("red", "wff/part-draw", mapOf("shape" to "rectangle", "fillColor" to "#ffff0000")),
      )
    val document =
      Json.decodeFromJsonElement(
        UiBuilderDocument.serializer(),
        JsonObject(json + ("nodes" to JsonObject(nodes))),
      )
    val source = emitted(document).source
    assertTrue("shownOnlyInAmbient = true" in source, source)
    assertTrue("\"AMBIENT\"" in source, source)
    assertFalse("0xFFFF0000" in source, source)
  }

  /** A digital-template document whose scene content is [content], drawn from [nodes]. */
  private fun documentOf(
    content: List<String>,
    vararg nodes: Pair<String, Triple<String, Map<String, String>, Map<String, List<String>>>>,
    configurations: List<String> = emptyList(),
  ): UiBuilderDocument {
    val json =
      Json.parseToJsonElement(
        File(fixtures, "wff-watchface/designs/digital-watch-face.json").readText(),
      ) as JsonObject
    fun ids(list: List<String>) = kotlinx.serialization.json.JsonArray(list.map(::JsonPrimitive))
    val scene = (json["nodes"] as JsonObject)["scene"] as JsonObject
    val all =
      mapOf(
        "scene" to
          JsonObject(
            scene +
              ("slots" to
                JsonObject(
                  mapOf("content" to ids(content)) +
                    if (configurations.isEmpty()) emptyMap()
                    else mapOf("configurations" to ids(configurations)),
                )),
          ),
      ) +
        nodes.associate { (id, n) ->
          val (component, props, slots) = n
          id to
            JsonObject(
              mapOf(
                "id" to JsonPrimitive(id),
                "componentId" to JsonPrimitive(component),
                "properties" to
                  JsonObject(
                    props.mapValues { (_, v) ->
                      JsonObject(
                        mapOf("type" to JsonPrimitive("string"), "value" to JsonPrimitive(v)),
                      )
                    },
                  ),
                "modifiers" to kotlinx.serialization.json.JsonArray(emptyList()),
                "slots" to JsonObject(slots.mapValues { ids(it.value) }),
              ),
            )
        }
    return Json.decodeFromJsonElement(
      UiBuilderDocument.serializer(),
      JsonObject(json + ("nodes" to JsonObject(all))),
    )
  }

  @Test
  fun `a group's alpha fades its children and a complication's slot reaches nested text`() {
    val source =
      emitted(
          documentOf(
            listOf("half", "slot"),
            "half" to
              Triple(
                "wff/group",
                mapOf("alpha" to "128"),
                mapOf("content" to listOf("red")),
              ),
            "red" to
              Triple(
                "wff/part-draw",
                mapOf("shape" to "rectangle", "fillColor" to "#ffff0000"),
                emptyMap(),
              ),
            "slot" to
              Triple(
                "wff/complication-slot",
                mapOf(
                  "slotId" to "2",
                  "x" to "100",
                  "y" to "100",
                  "width" to "100",
                  "height" to "50",
                ),
                mapOf("variants" to listOf("short")),
              ),
            "short" to Triple("wff/complication", emptyMap(), mapOf("content" to listOf("wrap"))),
            "wrap" to Triple("wff/group", emptyMap(), mapOf("content" to listOf("label"))),
            "label" to
              Triple(
                "wff/part-text",
                mapOf("text" to "%s", "parameters" to "[COMPLICATION.TEXT]"),
                emptyMap(),
              ),
          ),
        )
        .source
    // Opaque red inside a group at alpha 128 is drawn at half alpha.
    assertTrue("0x80FF0000" in source, source)
    assertFalse("0xFFFF0000" in source, source)
    // Text wrapped in a group inside the complication still reads slot 2's data.
    assertTrue("watchface.complication.2.text" in source, source)
    // A complication's drawing is clipped to its slot.
    assertTrue("clip = true" in source, source)
  }

  @Test
  fun `a complication slot's own alpha and ambient variant hide what it draws`() {
    val source =
      emitted(
          documentOf(
            listOf("hidden", "ambient"),
            "hidden" to
              Triple("wff/complication-slot", mapOf("slotId" to "1", "alpha" to "0"), emptyMap()),
            "ambient" to
              Triple(
                "wff/complication-slot",
                mapOf("slotId" to "2", "alpha" to "0"),
                mapOf("content" to listOf("v")),
              ),
            "v" to
              Triple(
                "wff/variant",
                mapOf("mode" to "AMBIENT", "target" to "alpha", "value" to "255"),
                emptyMap(),
              ),
          ),
        )
        .source
    assertTrue("hidden: alpha 0, not drawn" in source, source)
    assertTrue("shownOnlyInAmbient = true" in source, source)
    assertFalse("WatchFaceComplicationSlot(\n      1," in source, source)
  }

  @Test
  fun `a rotation replaces the static angle unless BY, and a slot keeps its own angle`() {
    fun bar(id: String, transform: String) =
      id to
        Triple(
          "wff/part-draw",
          mapOf(
            "x" to "220",
            "y" to "25",
            "width" to "10",
            "height" to "200",
            "angle" to if (id == "to") "30" else "60",
            "shape" to "rectangle",
            "fillColor" to "#ffff0000",
          ),
          mapOf("content" to listOf(transform)),
        )
    fun transform(id: String, mode: String?) =
      id to
        Triple(
          "wff/transform",
          buildMap {
            put("target", "angle")
            put("rotateWith", "second-ticking")
            mode?.let { put("mode", it) }
          },
          emptyMap<String, List<String>>(),
        )
    val source =
      emitted(
          documentOf(
            listOf("to", "by", "slot"),
            bar("to", "tTo"),
            bar("by", "tBy"),
            transform("tTo", null),
            transform("tBy", "BY"),
            "slot" to
              Triple(
                "wff/complication-slot",
                mapOf(
                  "slotId" to "1",
                  "x" to "100",
                  "y" to "200",
                  "width" to "250",
                  "height" to "50",
                  "angle" to "90",
                ),
                emptyMap(),
              ),
          ),
        )
        .source
    assertFalse("angle = 30f" in source, source)
    assertTrue("angle = 60f" in source, source)
    assertTrue("angle = 90f" in source, source)
  }

  @Test
  fun `a BY rotation adds to the one before it`() {
    fun transform(id: String, rotateWith: String, mode: String?) =
      id to
        Triple(
          "wff/transform",
          buildMap {
            put("target", "angle")
            put("rotateWith", rotateWith)
            mode?.let { put("mode", it) }
          },
          emptyMap<String, List<String>>(),
        )
    val source =
      emitted(
          documentOf(
            listOf("hand"),
            "hand" to
              Triple(
                "wff/part-draw",
                mapOf(
                  "x" to "220",
                  "y" to "25",
                  "width" to "10",
                  "height" to "200",
                  "angle" to "45",
                  "shape" to "rectangle",
                  "fillColor" to "#ffff0000",
                ),
                mapOf("content" to listOf("tSecond", "tMinute")),
              ),
            transform("tSecond", "second-ticking", null),
            transform("tMinute", "minute", "BY"),
          ),
        )
        .source
    assertTrue(
      "rotation = WatchFaceTime.secondAngleTicking() + WatchFaceTime.minuteAngle()" in source,
      source,
    )
    // The first transform is TO, so the static angle is replaced.
    assertFalse("angle = 45f" in source, source)
  }

  @Test
  fun `a slot clips to its stated bounding box and draws its default type's layout`() {
    fun layout(id: String, type: String, fill: String) =
      id to Triple("wff/complication", mapOf("type" to type), mapOf("content" to listOf(fill)))
    fun fill(id: String, color: String) =
      id to
        Triple(
          "wff/part-draw",
          mapOf("shape" to "rectangle", "fillColor" to color),
          emptyMap<String, List<String>>(),
        )
    fun slot(defaultType: String) =
      "slot" to
        Triple(
          "wff/complication-slot",
          mapOf(
            "slotId" to "1",
            "x" to "100",
            "y" to "200",
            "width" to "250",
            "height" to "50",
            "supportedTypes" to "SHORT_TEXT EMPTY",
            "defaultSystemProviderType" to defaultType,
            "wffExtras" to """{"bounds:x":"50","bounds:width":"100","boundsAttrOrder":"x width"}""",
          ),
          mapOf("variants" to listOf("empty", "short")),
        )
    fun source(defaultType: String) =
      emitted(
          documentOf(
            listOf("slot"),
            slot(defaultType),
            layout("empty", "EMPTY", "red"),
            layout("short", "SHORT_TEXT", "green"),
            fill("red", "#ffff0000"),
            fill("green", "#ff00ff00"),
          ),
        )
        .source
    val short = source("SHORT_TEXT")
    assertTrue("clipArea = WatchFaceClipArea(50f, 0f, 100f, 50f)" in short, short)
    assertTrue("0xFF00FF00" in short, short)
    assertFalse("0xFFFF0000" in short, short)
    val empty = source("EMPTY")
    assertTrue("0xFFFF0000" in empty && "0xFF00FF00" !in empty, empty)
  }

  @Test
  fun `an omitted configuration default is resolved from its declaration`() {
    fun fill(id: String, color: String) =
      id to
        Triple(
          "wff/part-draw",
          mapOf("shape" to "rectangle", "fillColor" to color),
          emptyMap<String, List<String>>(),
        )
    fun branch(component: String, id: String) =
      "b-$id" to Triple(component, mapOf("id" to id), mapOf("content" to listOf("f-$id")))
    val source =
      emitted(
          documentOf(
            listOf("flagged", "styled"),
            "flagged" to
              Triple(
                "wff/scene-boolean-configuration",
                mapOf("id" to "flag"),
                mapOf("options" to listOf("b-FALSE")),
              ),
            branch("wff/scene-boolean-option", "FALSE"),
            fill("f-FALSE", "#ff123456"),
            "flag" to Triple("wff/boolean-configuration", mapOf("id" to "flag"), emptyMap()),
            "styled" to
              Triple(
                "wff/scene-list-configuration",
                mapOf("id" to "style"),
                mapOf("options" to listOf("b-loud", "b-plain")),
              ),
            branch("wff/scene-list-option", "loud"),
            branch("wff/scene-list-option", "plain"),
            fill("f-loud", "#ffff0000"),
            fill("f-plain", "#ff00ff00"),
            "style" to
              Triple(
                "wff/list-configuration",
                mapOf("id" to "style"),
                mapOf("options" to listOf("o-plain", "o-loud")),
              ),
            "o-plain" to Triple("wff/list-option", mapOf("id" to "plain"), emptyMap()),
            "o-loud" to Triple("wff/list-option", mapOf("id" to "loud"), emptyMap()),
            configurations = listOf("flag", "style"),
          ),
        )
        .source
    // The boolean defaults to TRUE, which has no branch; the list to its first option, `plain`.
    assertFalse("0xFF123456" in source, source)
    assertTrue("0xFF00FF00" in source && "0xFFFF0000" !in source, source)
  }

  @Test
  fun `an arc without a size in a part without one fills the enclosing box`() {
    val source =
      emitted(
          documentOf(
            listOf("group"),
            "group" to
              Triple(
                "wff/group",
                mapOf("x" to "50", "y" to "50", "width" to "200", "height" to "200"),
                mapOf("content" to listOf("part")),
              ),
            "part" to Triple("wff/part-draw", emptyMap(), mapOf("content" to listOf("arc"))),
            "arc" to
              Triple(
                "wff/shape",
                mapOf("shape" to "arc", "startAngle" to "0", "endAngle" to "90"),
                mapOf("content" to listOf("stroke")),
              ),
            "stroke" to
              Triple(
                "wff/stroke",
                mapOf("color" to "#ffff0000", "thickness" to "10"),
                emptyMap(),
              ),
          ),
        )
        .source
    // The arc fills the part, which fills the group: its box is the enclosing one, not 0 x 0.
    assertTrue(
      Regex("""WatchFaceShape\.ARC,\s*0f,\s*0f,\s*Float\.NaN,\s*Float\.NaN,""")
        .containsMatchIn(source),
      source,
    )
  }

  @Test
  fun `a shape without a type is an ellipse`() {
    val source =
      emitted(
          documentOf(
            listOf("p"),
            "p" to
              Triple(
                "wff/part-draw",
                mapOf("x" to "100", "y" to "100", "width" to "250", "height" to "250"),
                mapOf("content" to listOf("s")),
              ),
            "s" to
              Triple(
                "wff/shape",
                mapOf("x" to "0", "y" to "0", "width" to "250", "height" to "250"),
                mapOf("content" to listOf("f")),
              ),
            "f" to Triple("wff/fill", mapOf("color" to "#ffff0000"), emptyMap()),
          ),
        )
        .source
    assertTrue("WatchFaceShape.ELLIPSE" in source, source)
    assertTrue("0xFFFF0000" in source, source)
  }

  @Test
  fun `a clock's variant is no extra time text, and parameter-only text shows its parameter`() {
    val source =
      emitted(
          documentOf(
            listOf("clock", "label"),
            "clock" to Triple("wff/digital-clock", emptyMap(), mapOf("texts" to listOf("t", "v"))),
            "t" to Triple("wff/time-text", mapOf("format" to "HH:mm"), emptyMap()),
            "v" to
              Triple(
                "wff/variant",
                mapOf("mode" to "AMBIENT", "target" to "alpha", "value" to "0"),
                emptyMap(),
              ),
            "label" to Triple("wff/part-text", mapOf("parameters" to "[MINUTE]"), emptyMap()),
          ),
        )
        .source
    assertEquals(1, Regex("WatchFaceTimeText\\(").findAll(source).count(), source)
    assertTrue("hiddenInAmbient = true" in source, source)
    assertTrue("WatchFaceTime.minute()" in source, source)
  }

  @Test
  fun `formatted and escaped template specifiers are filled`() {
    val source =
      emitted(
          documentOf(
            listOf("time", "pct", "sec"),
            "time" to
              Triple(
                "wff/part-text",
                mapOf("text" to "%02d:%02d", "parameters" to "[HOUR_0_23]\n[MINUTE]"),
                emptyMap(),
              ),
            "pct" to Triple("wff/part-text", mapOf("text" to "100%%"), emptyMap()),
            "sec" to
              Triple(
                "wff/part-text",
                mapOf("text" to "%d s %s", "parameters" to "[SECOND]\n[SECOND_Z]"),
                emptyMap(),
              ),
          ),
        )
        .source
    assertTrue("WatchFaceTime.digits(WatchFaceTime.hour24(), 2)" in source, source)
    assertTrue("WatchFaceTime.digits(WatchFaceTime.minute(), 2)" in source, source)
    assertFalse("%02d" in source, source)
    assertTrue("\"100%\"" in source, source)
    // [SECOND] is unpadded; [SECOND_Z] is two digits.
    assertTrue("WatchFaceTime.digits(WatchFaceTime.second(), 1)" in source, source)
    assertTrue("WatchFaceTime.digits(WatchFaceTime.second(), 2)" in source, source)
  }

  @Test
  fun `a turned clock is wrapped, a none shape draws nothing and a gradient is noted`() {
    val source =
      emitted(
          documentOf(
            listOf("clock", "blank", "shaped"),
            "clock" to
              Triple(
                "wff/analog-clock",
                mapOf(
                  "x" to "100",
                  "y" to "100",
                  "width" to "250",
                  "height" to "250",
                  "angle" to "30",
                ),
                emptyMap(),
              ),
            "blank" to
              Triple(
                "wff/part-draw",
                mapOf("shape" to "none", "fillColor" to "#ff123456"),
                emptyMap(),
              ),
            "shaped" to Triple("wff/part-draw", emptyMap(), mapOf("content" to listOf("s"))),
            "s" to
              Triple(
                "wff/shape",
                mapOf(
                  "shape" to "ellipse",
                  "endAngle" to
                    "[COMPLICATION.RANGED_VALUE_VALUE] / [COMPLICATION.RANGED_VALUE_MAX] * 360",
                ),
                mapOf("content" to listOf("f", "endTurn")),
              ),
            "endTurn" to
              Triple(
                "wff/raw",
                mapOf("xml" to """<Transform target="endAngle" value="[SECOND] * 6"/>"""),
                emptyMap(),
              ),
            "f" to
              Triple("wff/fill", mapOf("color" to "#ff00ff00"), mapOf("content" to listOf("g"))),
            "g" to Triple("wff/raw", mapOf("xml" to "<LinearGradient/>"), emptyMap()),
          ),
        )
        .source
    // The clock sits at (0, 0) of a group at its own bounds that turns it by 30 degrees.
    assertTrue("x = 100f, y = 100f, width = 250f, height = 250f, angle = 30f" in source, source)
    assertTrue("WatchFaceAnalogClock(width = 250f, height = 250f)" in source, source)
    assertFalse("0xFF123456" in source, source)
    assertTrue("a gradient in this paint" in source, source)
    assertTrue("a wff/raw inside a shape is exported at its static value" in source, source)
    assertTrue("`endAngle` is the expression" in source, source)
  }
}
