package ee.schimke.composeai.uibuilder.export

import ee.schimke.composeai.uibuilder.export.WatchFaceXmlExporter.ATTR_ORDER
import ee.schimke.composeai.uibuilder.export.WatchFaceXmlExporter.FACE_ATTR_ORDER
import ee.schimke.watchface.wff.WffAttribute
import ee.schimke.watchface.wff.WffCData
import ee.schimke.watchface.wff.WffComment
import ee.schimke.watchface.wff.WffDiagnosticCode
import ee.schimke.watchface.wff.WffDocument
import ee.schimke.watchface.wff.WffElement
import ee.schimke.watchface.wff.WffNode
import ee.schimke.watchface.wff.WffParseException
import ee.schimke.watchface.wff.WffText
import ee.schimke.watchface.wff.WffValidator
import ee.schimke.watchface.wff.WffVersion
import ee.schimke.watchface.wff.WffXmlParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * Watch Face Format XML (`watchface.xml`) read into a `wff-watchface` design the builder can edit:
 * the inverse of [WatchFaceXmlExporter], and lossless. Importing a face and exporting it again
 * yields the same XML tree: element names, attribute order and values, text and comments.
 *
 * Each element with a `wff/` builtin becomes that node, its attributes the node's properties (named
 * as the attribute, with the original order kept in `wffAttrOrder`), its children the node's slots.
 * An element is only taken as a builtin if the exporter writes exactly that element back, checked
 * per element; anything else, and every element without a builtin (`Metadata`, `BitmapFonts`,
 * gradients, a `Transform` inside a shape or font, future elements?), is kept as a `wff/raw` node
 * holding the element's canonical XML and written back verbatim at the same position. Comments, the
 * licence header included, are `wff/raw` nodes too: in the scene's `prolog` and `epilog` slots
 * outside the root, in `face` and `faceAfter` between the `<WatchFace>` children, and in place
 * inside the `<Scene>`.
 *
 * What is not kept, because it is not part of the XML tree: the XML declaration (a `standalone` or
 * `encoding` attribute), a DOCTYPE, other processing instructions, and whitespace between elements
 * (the writer re-indents).
 *
 * XML carries no format version, so the caller states it ([Options.wffVersion]); it lands on the
 * scene as `wffVersion`.
 */
object WatchFaceXmlImporter {
  data class Options(
    /** The Watch Face Format version the XML targets, held on the scene as `wffVersion`. */
    val wffVersion: Int = WatchFaceXmlExporter.DEFAULT_WFF_VERSION,
    val id: String = "imported-watch-face",
    val title: String = "Imported watch face",
    /**
     * The catalog's declarative projection: elements with a declaration there import as their
     * builtin (and its placement, replacement, override and preset rules are undone) rather than as
     * raw XML.
     */
    val projection: XmlProjection? = null,
  )

  sealed interface Result {
    /**
     * @param warnings what was kept as raw XML rather than as a builtin: still lossless, but not
     *   editable as a node.
     */
    data class Imported(val document: UiBuilderDocument, val warnings: List<String>) : Result

    /** @param line,column 1-based, set when the XML is malformed. */
    data class Failed(
      val reasons: List<String>,
      val line: Int? = null,
      val column: Int? = null,
    ) : Result
  }

  const val SCENE_ID = "scene"

  /**
   * The named expressions of a `<Condition>`'s `<Expressions>` block, held as `wff/raw` [xml]: each
   * `<Expression name>` to its text, which a `<Compare expression>` names. Empty when [xml] is not
   * an `<Expressions>` element.
   */
  fun conditionExpressions(xml: String): Map<String, String> {
    val element =
      try {
        WffXmlParser.parse("<r>$xml</r>").root.children.singleOrNull() as? WffElement
      } catch (e: WffParseException) {
        null
      } ?: return emptyMap()
    if (element.name != "Expressions") return emptyMap()
    return element.children
      .filterIsInstance<WffElement>()
      .filter { it.name == "Expression" }
      .mapNotNull { expression ->
        val name = expression.attr("name") ?: return@mapNotNull null
        name to
          expression.children
            .joinToString("") {
              when (it) {
                is WffText -> it.text
                is WffCData -> it.text
                else -> ""
              }
            }
            .trim()
      }
      .toMap()
  }

  /**
   * The attributes of the `<Animation>` a `wff/raw` node holds as [xml], or of the one a raw
   * `<Transform>` holds: what the canvas plays a transform's change over. Null when there is none,
   * or [xml] does not parse.
   */
  fun animationAttributes(xml: String): Map<String, String>? {
    val element =
      try {
        WffXmlParser.parse("<r>${xml.trim()}</r>")
          .root
          .children
          .filterIsInstance<WffElement>()
          .singleOrNull()
      } catch (e: WffParseException) {
        null
      } ?: return null
    val animation =
      when (element.name) {
        "Animation" -> element
        "Transform" ->
          element.children.filterIsInstance<WffElement>().firstOrNull { it.name == "Animation" }
        else -> null
      } ?: return null
    return animation.attributes.associate { it.name to it.value }
  }

  /**
   * A `wff/raw` node's `<Transform>` as the typed `wff/transform` node an import makes of it, or
   * null when [xml] is not one plain transform. The canvas reads a design imported before the
   * transform had a builtin through this, so both draw the same.
   */
  fun transformNode(xml: String, id: String = "transform"): UiBuilderNode? {
    val element =
      try {
        WffXmlParser.parse("<r>$xml</r>").root.children.singleOrNull() as? WffElement
      } catch (e: WffParseException) {
        null
      } ?: return null
    if (element.name != "Transform") return null
    val importer = Importer(Options())
    val placed = importer.place(element, setOf(WatchFaceXmlExporter.TRANSFORM))
    return importer.nodes[placed]
      ?.takeIf { it.componentId == WatchFaceXmlExporter.TRANSFORM }
      ?.copy(id = id)
  }

  fun import(xml: String, options: Options = Options()): Result =
    try {
      Importer(options).run(xml)
    } catch (e: WffParseException) {
      Result.Failed(listOf("xml: ${e.message}"), e.line, e.column)
    } catch (e: Exception) {
      Result.Failed(listOf("import failed: ${e::class.simpleName}: ${e.message}"))
    }

  private val BUILTIN_TAGS =
    setOf(
      "Group",
      "PartDraw",
      "PartImage",
      "PartText",
      "AnalogClock",
      "HourHand",
      "MinuteHand",
      "SecondHand",
      "DigitalClock",
      "TimeText",
      "ComplicationSlot",
      "Variant",
      "Transform",
      "Gyro",
      "Condition",
      "Compare",
      "Default",
      "Launch",
      "Complication",
      "Ellipse",
      "Rectangle",
      "RoundRectangle",
      "Arc",
      "Line",
      "Fill",
      "Stroke",
      "UserConfigurations",
      "ColorConfiguration",
      "ColorOption",
      "ListConfiguration",
      "ListOption",
      "BooleanConfiguration",
      "BooleanOption",
      "Flavors",
      "Flavor",
      "Configuration",
    )

  /** The `wff/shape` element tags, and the kind each is. */
  private val SHAPE_KINDS: Map<String, String> =
    WatchFaceXmlExporter.SHAPE_TAGS.entries.associate { (kind, tag) -> tag to kind }

  /** An element written as its attributes alone, with raw children, by tag. */
  private val ATTRIBUTE_ELEMENTS: Map<String, String> =
    mapOf(
      "Fill" to WatchFaceXmlExporter.FILL,
      "Stroke" to WatchFaceXmlExporter.STROKE,
      "UserConfigurations" to WatchFaceXmlExporter.USER_CONFIGURATIONS,
      "ColorConfiguration" to WatchFaceXmlExporter.COLOR_CONFIGURATION,
      "ColorOption" to WatchFaceXmlExporter.COLOR_OPTION,
      "ListConfiguration" to WatchFaceXmlExporter.LIST_CONFIGURATION,
      "ListOption" to WatchFaceXmlExporter.LIST_OPTION,
      "BooleanConfiguration" to WatchFaceXmlExporter.BOOLEAN_CONFIGURATION,
      "Flavors" to WatchFaceXmlExporter.FLAVORS,
      "Flavor" to WatchFaceXmlExporter.FLAVOR,
      "Configuration" to WatchFaceXmlExporter.FLAVOR_CONFIGURATION,
    )

  /** Where a component's node sits: its parent's component and slot, up to the scene. */
  private val PARENTS: Map<String, Pair<String, String>> =
    mapOf(
      WatchFaceXmlExporter.CLOCK_HAND to (WatchFaceXmlExporter.ANALOG_CLOCK to "hands"),
      WatchFaceXmlExporter.TIME_TEXT to (WatchFaceXmlExporter.DIGITAL_CLOCK to "texts"),
      WatchFaceXmlExporter.COMPARE to (WatchFaceXmlExporter.CONDITION to "branches"),
      WatchFaceXmlExporter.DEFAULT to (WatchFaceXmlExporter.CONDITION to "branches"),
      WatchFaceXmlExporter.COMPLICATION to (WatchFaceXmlExporter.COMPLICATION_SLOT to "variants"),
      WatchFaceXmlExporter.LAUNCH to (WatchFaceXmlExporter.GROUP to "variants"),
      WatchFaceXmlExporter.GYRO to (WatchFaceXmlExporter.GROUP to "variants"),
      WatchFaceXmlExporter.SHAPE to (WatchFaceXmlExporter.PART_DRAW to "content"),
      WatchFaceXmlExporter.FILL to (WatchFaceXmlExporter.SHAPE to "content"),
      WatchFaceXmlExporter.STROKE to (WatchFaceXmlExporter.SHAPE to "content"),
      WatchFaceXmlExporter.COLOR_CONFIGURATION to
        (WatchFaceXmlExporter.USER_CONFIGURATIONS to "content"),
      WatchFaceXmlExporter.LIST_CONFIGURATION to
        (WatchFaceXmlExporter.USER_CONFIGURATIONS to "content"),
      WatchFaceXmlExporter.BOOLEAN_CONFIGURATION to
        (WatchFaceXmlExporter.USER_CONFIGURATIONS to "content"),
      WatchFaceXmlExporter.FLAVORS to (WatchFaceXmlExporter.USER_CONFIGURATIONS to "content"),
      WatchFaceXmlExporter.COLOR_OPTION to (WatchFaceXmlExporter.COLOR_CONFIGURATION to "options"),
      WatchFaceXmlExporter.LIST_OPTION to (WatchFaceXmlExporter.LIST_CONFIGURATION to "options"),
      WatchFaceXmlExporter.FLAVOR to (WatchFaceXmlExporter.FLAVORS to "content"),
      WatchFaceXmlExporter.FLAVOR_CONFIGURATION to (WatchFaceXmlExporter.FLAVOR to "content"),
      WatchFaceXmlExporter.SCENE_BOOLEAN_OPTION to
        (WatchFaceXmlExporter.SCENE_BOOLEAN_CONFIGURATION to "options"),
      WatchFaceXmlExporter.SCENE_LIST_OPTION to
        (WatchFaceXmlExporter.SCENE_LIST_CONFIGURATION to "options"),
    )

  private val RESERVED_SCENE = setOf("width", "height", "clipShape", "clockType", "previewTime")
  private val CANONICAL_NUMBER = Regex("-?(0|[1-9][0-9]{0,14})(\\.[0-9]{1,15})?")

  private fun literal(type: String, value: JsonPrimitive): JsonObject = buildJsonObject {
    put("type", type)
    put("value", value)
  }

  /** An attribute value as a property: a canonical number as a number, anything else a string. */
  private fun typed(value: String): JsonObject {
    if (
      CANONICAL_NUMBER.matches(value) &&
        WatchFaceXmlExporter.formatNumber(value.toDouble()) == value
    ) {
      return if ('.' in value) literal("float", JsonPrimitive(value.toDouble()))
      else literal("int", JsonPrimitive(value.toLong()))
    }
    return literal("string", JsonPrimitive(value))
  }

  /**
   * The component a `<tag>` is, in a parent that accepts [allowed]. A `BooleanConfiguration`,
   * `ListConfiguration` or `ListOption` is a declaration under `<UserConfigurations>` and a
   * container in the `<Scene>`; the parent says which.
   */
  private fun componentOf(tag: String, allowed: Set<String>): String? {
    val scene =
      when (tag) {
        "BooleanConfiguration" -> WatchFaceXmlExporter.SCENE_BOOLEAN_CONFIGURATION
        "BooleanOption" -> WatchFaceXmlExporter.SCENE_BOOLEAN_OPTION
        "ListConfiguration" -> WatchFaceXmlExporter.SCENE_LIST_CONFIGURATION
        "ListOption" -> WatchFaceXmlExporter.SCENE_LIST_OPTION
        else -> null
      }
    val declared = componentOf(tag)
    return if (scene != null && scene in allowed && declared !in allowed) scene
    else declared ?: scene
  }

  private fun componentOf(tag: String): String? =
    when (tag) {
      "Group" -> WatchFaceXmlExporter.GROUP
      "AnalogClock" -> WatchFaceXmlExporter.ANALOG_CLOCK
      "DigitalClock" -> WatchFaceXmlExporter.DIGITAL_CLOCK
      "HourHand",
      "MinuteHand",
      "SecondHand" -> WatchFaceXmlExporter.CLOCK_HAND
      "Variant" -> WatchFaceXmlExporter.VARIANT
      "Transform" -> WatchFaceXmlExporter.TRANSFORM
      "Gyro" -> WatchFaceXmlExporter.GYRO
      "TimeText" -> WatchFaceXmlExporter.TIME_TEXT
      "PartText" -> WatchFaceXmlExporter.PART_TEXT
      "PartImage" -> WatchFaceXmlExporter.PART_IMAGE
      "PartDraw" -> WatchFaceXmlExporter.PART_DRAW
      "ComplicationSlot" -> WatchFaceXmlExporter.COMPLICATION_SLOT
      "Condition" -> WatchFaceXmlExporter.CONDITION
      "Compare" -> WatchFaceXmlExporter.COMPARE
      "Default" -> WatchFaceXmlExporter.DEFAULT
      "Launch" -> WatchFaceXmlExporter.LAUNCH
      "Complication" -> WatchFaceXmlExporter.COMPLICATION
      else -> SHAPE_KINDS[tag]?.let { WatchFaceXmlExporter.SHAPE } ?: ATTRIBUTE_ELEMENTS[tag]
    }

  /**
   * A node's properties as the catalog declares them. A value goes in a property of its own when
   * the catalog declares one that accepts it; anything else (an attribute with no property, a value
   * of the wrong kind or outside the allowed values, the attribute orders) is held in the declared
   * `wffExtras` string, which the exporter reads back wherever the property is absent.
   */
  private class Sink(private val declared: Map<String, WatchFaceCatalogShape.Declared>) {
    private val props = linkedMapOf<String, JsonElement>()
    private val extras = linkedMapOf<String, String>()

    fun put(name: String, value: String): Boolean {
      if (name in props || name in extras) return false
      val property = declared[name]
      val literal =
        when (property?.type) {
          // The service refuses a colour written as `string`: it is a `color` of a drawable value.
          "string" ->
            if (PropertyValueKinds.isColour(name)) {
              if (value.isNotEmpty() && PropertyValueKinds.isDrawableColour(value))
                literal("color", JsonPrimitive(value))
              else null
            } else literal("string", JsonPrimitive(value))
          "number",
          "integer" ->
            typed(value).takeIf {
              val type = (it["type"] as JsonPrimitive).content
              type == "int" || (type == "float" && property.type == "number")
            }
          else -> null
        }
      if (literal != null && (property!!.allowed.isEmpty() || value in property.allowed))
        props[name] = literal
      else extras[name] = value
      return true
    }

    fun order(key: String, attributes: List<WffAttribute>) {
      extras[key] = attributes.joinToString(" ") { it.name }
    }

    /** A value with no property of its own, held in `wffExtras` under [key]. */
    fun extra(key: String, value: String) {
      extras[key] = value
    }

    fun finish(): LinkedHashMap<String, JsonElement> {
      if (extras.isNotEmpty())
        props[WatchFaceXmlExporter.EXTRAS] =
          literal(
            "string",
            JsonPrimitive(
              Json.encodeToString(
                JsonObject.serializer(),
                JsonObject(extras.mapValues { JsonPrimitive(it.value) }),
              ),
            ),
          )
      return props
    }
  }

  private class Candidate(
    val component: String,
    val props: LinkedHashMap<String, JsonElement>,
    val slotted: List<WffNode>,
  )

  private class Importer(val options: Options) {
    val projection = options.projection

    /** An import holds the XML it is given, valid or not; the export is what judges the face. */
    val lenient = WatchFaceXmlExporter.Options(lenient = true, projection = projection)

    /**
     * The builtins being placed, outermost first, with their properties: whose children these are.
     */
    val ancestors = mutableListOf<Pair<String, LinkedHashMap<String, JsonElement>>>()

    /** The scene slot the outermost of [ancestors] sits in. */
    var rootSlot = "content"

    fun sink(component: String) =
      Sink(WatchFaceCatalogShape.declared(component, projection).orEmpty())

    /** The component a `<tag>` is, by this build's table and then the catalog's projection. */
    fun componentFor(tag: String, allowed: Set<String>): String? =
      componentOf(tag, allowed) ?: projection?.componentForTag(tag)

    val nodes = LinkedHashMap<String, UiBuilderNode>()
    var counter = 0
    val unmodelled = linkedMapOf<String, Int>()

    /** Elements kept raw though they have a builtin, by element and the reason, with a count. */
    val inexact = linkedMapOf<String, Int>()

    /** Why the last [candidate] gave none: set at each place it declines. */
    var why: String? = null

    fun run(xml: String): Result {
      if (options.wffVersion !in WatchFaceXmlExporter.WFF_VERSIONS)
        return Result.Failed(
          listOf(
            "wffVersion ${options.wffVersion} is not supported; use ${WatchFaceXmlExporter.WFF_VERSIONS}",
          ),
        )
      val parsed = WffXmlParser.parse(xml)
      val face = parsed.root
      if (face.name != "WatchFace")
        return Result.Failed(listOf("root: expected <WatchFace>, found <${face.name}>"))
      if (face.children.any { it is WffText || it is WffCData })
        return Result.Failed(listOf("WatchFace: text content is not Watch Face Format"))
      val sceneIndex = face.children.indexOfFirst { it is WffElement && it.name == "Scene" }
      val scenes = face.children.count { it is WffElement && it.name == "Scene" }
      if (scenes != 1)
        return Result.Failed(listOf("WatchFace: expected exactly one <Scene>, found $scenes"))
      val sceneElement = face.children[sceneIndex] as WffElement
      if (sceneElement.children.any { it is WffText || it is WffCData })
        return Result.Failed(listOf("Scene: text content is not Watch Face Format"))

      val sink = sink(WatchFaceXmlExporter.SCENE)
      for (attribute in face.attributes) {
        val name =
          if (attribute.name in setOf("width", "height", "clipShape")) attribute.name
          else "face:${attribute.name}"
        sink.put(name, attribute.value)
      }
      sink.order(FACE_ATTR_ORDER, face.attributes)
      for (attribute in sceneElement.attributes) {
        if (
          attribute.name in RESERVED_SCENE ||
            attribute.name in setOf("wffVersion", "verbatim") ||
            !sink.put(attribute.name, attribute.value)
        )
          return Result.Failed(listOf("Scene: attribute `${attribute.name}` is not supported"))
      }
      sink.order(ATTR_ORDER, sceneElement.attributes)
      val props = sink.finish()
      props["wffVersion"] = literal("int", JsonPrimitive(options.wffVersion))
      props["verbatim"] = literal("bool", JsonPrimitive(true))

      val sceneContent =
        WatchFaceXmlExporter.SCENE_CONTENT +
          projection?.acceptedIn(WatchFaceXmlExporter.SCENE, "content").orEmpty()
      val content = sceneElement.children.map { place(it, sceneContent) }
      // The user configurations, and what the catalog's projection declares there, are builtins;
      // `<Metadata>` and comments are raw.
      val faceContent =
        WatchFaceXmlExporter.FACE_CONTENT +
          projection?.acceptedIn(WatchFaceXmlExporter.SCENE, WatchFaceXmlExporter.FACE).orEmpty()
      fun aroundScene(node: WffNode): String {
        if (node !is WffElement) return raw(node)
        val component = componentFor(node.name, faceContent)
        if (component == null || component !in faceContent || component == WatchFaceXmlExporter.RAW)
          return raw(node)
        rootSlot = WatchFaceXmlExporter.FACE
        return try {
          place(node, faceContent)
        } finally {
          rootSlot = "content"
        }
      }
      val before = face.children.subList(0, sceneIndex).map(::aroundScene)
      val after = face.children.subList(sceneIndex + 1, face.children.size).map(::aroundScene)
      val slots = buildMap {
        if (parsed.prolog.isNotEmpty()) put(WatchFaceXmlExporter.PROLOG, parsed.prolog.map(::raw))
        if (before.isNotEmpty()) put(WatchFaceXmlExporter.FACE, before)
        put("content", content)
        if (after.isNotEmpty()) put(WatchFaceXmlExporter.FACE_AFTER, after)
        if (parsed.epilog.isNotEmpty()) put(WatchFaceXmlExporter.EPILOG, parsed.epilog.map(::raw))
      }
      nodes[SCENE_ID] =
        UiBuilderNode(SCENE_ID, WatchFaceXmlExporter.SCENE, JsonObject(props), slots = slots)
      val document = document(options)

      // The guarantee, checked whole: what the exporter writes for this design is this XML tree.
      val rebuilt = WatchFaceXmlExporter.build(document, lenient)
      return when {
        rebuilt is WatchFaceXmlExporter.Built.Refused ->
          Result.Failed(listOf("import would not export: ") + rebuilt.reasons)
        (rebuilt as WatchFaceXmlExporter.Built.Tree).document != parsed ->
          Result.Failed(listOf("import would not be lossless: the exported tree differs"))
        else -> Result.Imported(document, warnings() + versionWarnings(parsed))
      }
    }

    /** What the XML needs that the stated format version does not have. */
    private fun versionWarnings(parsed: WffDocument): List<String> {
      val target = WffVersion.fromNumber(options.wffVersion) ?: return emptyList()
      val needed = WffValidator.minimumVersion(parsed)
      if (needed <= target) return emptyList()
      val first =
        WffValidator.errors(parsed, target)
          .filter {
            it.code == WffDiagnosticCode.ELEMENT_TOO_NEW ||
              it.code == WffDiagnosticCode.ATTRIBUTE_TOO_NEW
          }
          .take(3)
          .joinToString("; ") { it.message }
      return listOf(
        "the XML needs Watch Face Format version ${needed.number}, but this design targets " +
          "version ${target.number}: export is refused until wffVersion is raised ($first)",
      )
    }

    private fun document(options: Options) =
      UiBuilderDocument(
        schema = "compose-ui-builder-document/v1-candidate",
        id = options.id,
        title = options.title,
        revision = 0,
        catalogPin =
          buildJsonObject {
            put("systemId", WatchFaceXmlExporter.CATALOG_SYSTEM_ID)
            put("catalogRevision", "wff-v1")
            put("capabilityDigest", "candidate")
            put("nativeRuntimeId", "candidate")
          },
        environment =
          buildJsonObject {
            put("widthDp", 227)
            put("heightDp", 227)
            put("density", 2.0)
            put("theme", "dark")
            put("dynamicColor", false)
            put("locale", "en-US")
            put("fontScale", 1)
            put("layoutDirection", "ltr")
            put("windowPosture", "flat")
            put("browserZoomPercent", 100)
            put("animations", "settled")
            put("networkAccess", false)
            put(
              "exportDevices",
              kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive("id:wearos_large_round"))),
            )
          },
        stateVariables = JsonObject(emptyMap()),
        roots = listOf(SCENE_ID),
        nodes = nodes,
      )

    private fun warnings(): List<String> = buildList {
      if (unmodelled.isNotEmpty())
        add(
          "kept as raw XML, with no wff/ element: " +
            unmodelled.entries.joinToString { "${it.key} x${it.value}" },
        )
      for ((reason, count) in inexact) add(
        "kept as raw XML, not modelled as a wff/ element: $reason (x$count)",
      )
    }

    private fun MutableMap<String, Int>.count(name: String) {
      this[name] = (this[name] ?: 0) + 1
    }

    fun newId() = "n${++counter}"

    fun raw(node: WffNode): String {
      val id = newId()
      nodes[id] =
        UiBuilderNode(
          id,
          WatchFaceXmlExporter.RAW,
          JsonObject(
            mapOf("xml" to literal("string", JsonPrimitive(WatchFaceXmlExporter.rawXml(node)))),
          ),
        )
      return id
    }

    /** [node] as the builtin it is exactly, if it is one [allowed] here, else as raw XML. */
    fun place(node: WffNode, allowed: Set<String>): String {
      if (node is WffElement) {
        if (node.name in BUILTIN_TAGS || projection?.componentForTag(node.name) != null) {
          builtin(node, allowed)?.let {
            return it
          }
          // The tag has a builtin only in another context (a scene's `ListConfiguration` selects a
          // layout; the one under `UserConfigurations` declares options).
          if (why?.startsWith("not valid here") == true) unmodelled.count(node.name)
          else inexact.count("<${node.name}>: ${why ?: "the exporter writes it differently"}")
        } else unmodelled.count(node.name)
      }
      return raw(node)
    }

    private fun builtin(element: WffElement, allowed: Set<String>): String? {
      why = null
      val component = componentFor(element.name, allowed)
      component?.let {
        if (it !in allowed) {
          why = "not valid here: $it does not go in this parent"
          return null
        }
      }
      // The catalog's rules undone: a replaced element put back, an override renamed back.
      var source = element
      var overridden = emptyMap<String, String>()
      if (projection != null && component != null) {
        source = projection.invertReplacement(source)
        val (inverted, values) = projection.invertOverrides(component, source)
        source = inverted
        overridden = values
      }
      val found = candidate(source, allowed) ?: return null
      if (found.component !in allowed) {
        why = "not valid here: ${found.component} does not go in this parent"
        return null
      }
      val candidate = withProjection(found, overridden)
      val mark = nodes.size
      val slots = WatchFaceXmlExporter.slotsOf(candidate.component, projection)
      val accepted = slots.values.flatten().toSet()
      ancestors += candidate.component to candidate.props
      val childIds =
        try {
          candidate.slotted.map { place(it, accepted) }
        } finally {
          ancestors.removeAt(ancestors.lastIndex)
        }
      val placed = linkedMapOf<String, MutableList<String>>()
      for (childId in childIds) {
        val component = nodes.getValue(childId).componentId
        val slot =
          slots.entries
            .firstOrNull { component == WatchFaceXmlExporter.RAW || component in it.value }
            ?.key
        if (slot == null) {
          discard(mark)
          why = "a child (${nodes.getValue(childId).componentId}) fits none of its slots"
          return null
        }
        placed.getOrPut(slot) { mutableListOf() } += childId
      }
      val id = newId()
      nodes[id] =
        UiBuilderNode(id, candidate.component, JsonObject(candidate.props), slots = placed)
      val difference = writesBack(id, candidate.component, element)
      if (difference != null) {
        discard(mark)
        why = difference
        return null
      }
      return id
    }

    private fun discard(mark: Int) {
      nodes.keys.toList().drop(mark).forEach(nodes::remove)
    }

    /**
     * Null when the exporter writes [element] from node [id], alone in a scaffold; else what it
     * writes differently.
     */
    private fun writesBack(id: String, component: String, element: WffElement): String? {
      // The element is written alone inside empty stand-ins for its ancestors, nearest first; one
      // the catalog's projection declares (or whose preset reads its parent) inside stand-ins for
      // its real ancestors.
      val node = nodes.getValue(id)
      val real =
        projection != null &&
          (projection.declares(component) ||
            projection.choosesPreset(
              component,
              WatchFaceXmlExporter.Props(node, mutableListOf()).values(),
            ))
      val ancestry = if (real) ancestors.reversed() else emptyList()
      val chain = buildList {
        if (real) {
          var below = component
          for ((ancestor, _) in ancestry) {
            val slot =
              WatchFaceXmlExporter.slotsOf(ancestor, projection)
                .entries
                .firstOrNull {
                  below in it.value
                }
                ?.key ?: "content"
            add(ancestor to slot)
            below = ancestor
          }
        } else {
          var at = component
          while (true) {
            val up = PARENTS[at] ?: break
            add(up)
            at = up.first
          }
        }
      }
      val empty = literal("string", JsonPrimitive(""))
      fun standIn(componentId: String, slots: Map<String, List<String>>, index: Int) =
        UiBuilderNode(
          "verify-$index",
          componentId,
          JsonObject(
            buildMap {
              put(ATTR_ORDER, empty)
              // A slot refuses to write without these; its own attributes are not under test.
              if (componentId == WatchFaceXmlExporter.COMPLICATION_SLOT) {
                put("slotId", literal("int", JsonPrimitive(0)))
                put("supportedTypes", literal("string", JsonPrimitive("SHORT_TEXT")))
              }
              if (componentId == WatchFaceXmlExporter.SHAPE)
                put("shape", literal("string", JsonPrimitive("ellipse")))
              // A real ancestor keeps its values (a preset reads them), not where its own parts
              // sit.
              ancestry.getOrNull(index)?.second?.let {
                putAll(withoutLayout(it))
                put(ATTR_ORDER, empty)
              }
            },
          ),
          slots = slots,
        )
      val scaffold = buildMap {
        putAll(nodes)
        var below = id
        chain.forEachIndexed { index, (parentComponent, slot) ->
          put("verify-$index", standIn(parentComponent, mapOf(slot to listOf(below)), index))
          below = "verify-$index"
        }
        val top = chain.lastOrNull()?.first ?: component
        put(
          "verify-scene",
          UiBuilderNode(
            "verify-scene",
            WatchFaceXmlExporter.SCENE,
            JsonObject(
              mapOf(
                "verbatim" to literal("bool", JsonPrimitive(true)),
                FACE_ATTR_ORDER to empty,
                ATTR_ORDER to empty,
              ),
            ),
            slots =
              mapOf(
                (if (
                  top == WatchFaceXmlExporter.USER_CONFIGURATIONS ||
                    (real && rootSlot == WatchFaceXmlExporter.FACE)
                )
                  WatchFaceXmlExporter.FACE
                else "content") to listOf(below),
              ),
          ),
        )
      }
      val document = document(options).copy(roots = listOf("verify-scene"), nodes = scaffold)
      val built = WatchFaceXmlExporter.build(document, lenient)
      if (built !is WatchFaceXmlExporter.Built.Tree)
        return "the exporter refuses it: " +
          (built as WatchFaceXmlExporter.Built.Refused).reasons.firstOrNull().orEmpty()
      val top = chain.lastOrNull()?.first ?: component
      val inFace =
        top == WatchFaceXmlExporter.USER_CONFIGURATIONS ||
          (real && rootSlot == WatchFaceXmlExporter.FACE)
      val outer =
        if (inFace) built.document.root
        else
          built.document.root.children.filterIsInstance<WffElement>().firstOrNull {
            it.name == "Scene"
          }
      // The element under test is the last child of each scaffold parent: a slot writes its bounds
      // element first.
      var written: WffNode? =
        if (inFace) outer?.children?.firstOrNull { it is WffElement && it.name != "Scene" }
        else outer?.children?.singleOrNull()
      repeat(chain.size) {
        written = if (written is WffElement) (written as WffElement).children.lastOrNull() else null
      }
      return if (written == element) null
      else (written as? WffElement)?.let { difference(it, element) } ?: "it is not written back"
    }

    /** The first place [written] and the face's [element] disagree, in words. */
    private fun difference(written: WffElement, element: WffElement, path: String = ""): String {
      val here = "$path<${element.name}>"
      if (written.name != element.name) return "$here is written as <${written.name}>"
      val got = written.attributes.map { it.name }
      val want = element.attributes.map { it.name }
      if (got != want)
        return "$here attributes are written as [${got.joinToString(" ")}] but the face has " +
          "[${want.joinToString(" ")}]"
      written.attributes
        .zip(element.attributes)
        .firstOrNull { it.first != it.second }
        ?.let {
          return "$here attribute `${it.second.name}` is written as `${it.first.value}` but the " +
            "face has `${it.second.value}`"
        }
      val gotChildren = written.children
      val wantChildren = element.children
      for (index in 0 until maxOf(gotChildren.size, wantChildren.size)) {
        val g = gotChildren.getOrNull(index)
        val w = wantChildren.getOrNull(index)
        if (g == w) continue
        if (g is WffElement && w is WffElement && g.name == w.name)
          return difference(g, w, "$here ")
        fun label(n: WffNode?) =
          when (n) {
            null -> "nothing"
            is WffElement -> "<${n.name}>"
            is WffText -> "text"
            is WffCData -> "CDATA"
            is WffComment -> "a comment"
          }
        return "$here child ${index + 1} is written as ${label(g)} but the face has ${label(w)}"
      }
      return "$here differs"
    }

    // ---- Element to node ---------------------------------------------------------------------

    private fun candidate(e: WffElement, allowed: Set<String>): Candidate? {
      val component = componentFor(e.name, allowed) ?: return null
      val sink = sink(component)

      fun no(reason: String): Candidate? {
        why = reason
        return null
      }

      fun put(name: String, value: String): Boolean = sink.put(name, value)

      /** Every attribute of [e], as a property named as it is, and their order. */
      fun top(): Boolean {
        if (!e.attributes.all { put(it.name, it.value) }) return false
        sink.order(ATTR_ORDER, e.attributes)
        return true
      }

      /**
       * The attributes of an inner element: those with a property of their own by [named], the rest
       * as `prefix:name`, and their order under [key]. An attribute in [expected] with the value
       * the exporter computes needs nothing kept; one that differs is kept as `prefix:name`.
       */
      fun inner(
        element: WffElement,
        key: String,
        prefix: String,
        named: Map<String, String> = emptyMap(),
        expected: Map<String, String?> = emptyMap(),
      ): Boolean {
        for (attribute in element.attributes) {
          if (attribute.name in expected) {
            if (attribute.value == expected[attribute.name]) continue
            if (!put("$prefix:${attribute.name}", attribute.value)) return false
            continue
          }
          val name = named[attribute.name] ?: "$prefix:${attribute.name}"
          if (!put(name, attribute.value)) return false
        }
        sink.order(key, element.attributes)
        return true
      }

      /** The one `<tag>` child with only attributes (no children): else why not. */
      fun leaf(element: WffElement): String? =
        if (element.children.isEmpty()) null
        else
          "<${element.name}> has " +
            element.children.joinToString(", ") {
              when (it) {
                is WffElement -> "a <${it.name}> child"
                is WffText -> "text"
                is WffCData -> "CDATA"
                is WffComment -> "a comment"
              }
            }

      /**
       * Everything but the child at [core] (all of [cores]), when each is an element or comment.
       */
      fun rest(cores: Set<Int>): List<WffNode>? {
        val others = e.children.filterIndexed { index, _ -> index !in cores }
        val bad = others.firstOrNull { it !is WffElement && it !is WffComment }
        if (bad != null) {
          why = "<${e.name}> has " + (if (bad is WffCData) "CDATA" else "text") + " content"
          return null
        }
        return others
      }

      fun indexOf(vararg names: String): Int =
        e.children.indexOfFirst { it is WffElement && it.name in names }

      /** Records where the core part sat among the slot children, when it was not first. */
      fun coreAt(index: Int) {
        if (index > 0) sink.extra(WatchFaceXmlExporter.CORE_AT, index.toString())
      }

      val fonts = mapOf("family" to "family", "size" to "fontSize", "color" to "color")
      return when (e.name) {
        "Group",
        "AnalogClock",
        "DigitalClock" -> {
          if (!top()) return no("an attribute clashes with another")
          rest(emptySet())?.let { Candidate(component, sink.finish(), it) }
        }
        "HourHand",
        "MinuteHand",
        "SecondHand" -> {
          val type = e.name.removeSuffix("Hand").lowercase()
          if (!top() || !put("type", type)) return no("an attribute clashes with another")
          rest(emptySet())?.let { Candidate(component, sink.finish(), it) }
        }
        "Variant" ->
          if (e.children.isEmpty() && top()) Candidate(component, sink.finish(), emptyList())
          else no("<Variant> has children")
        "Transform" -> {
          // An angle driven by exactly a preset's expression is that preset, so the inspector
          // shows "Rotate with: Hour" rather than the formula; any other value is written as is.
          val preset =
            if (e.attr("target") == "angle")
              WatchFaceXmlExporter.ROTATE_WITH.entries
                .firstOrNull { it.value == e.attr("value") }
                ?.key
            else null
          val kept =
            e.attributes.all {
              if (it.name == "value" && preset != null) put("rotateWith", preset)
              else put(it.name, it.value)
            }
          if (!kept) return no("an attribute clashes with another")
          sink.order(ATTR_ORDER, e.attributes)
          rest(emptySet())?.let { Candidate(component, sink.finish(), it) }
        }
        "Gyro" ->
          if (e.children.isNotEmpty()) no(leaf(e) ?: "<Gyro> has children")
          else if (!top()) no("an attribute clashes with another")
          else Candidate(component, sink.finish(), emptyList())
        "Condition",
        "Default" ->
          if (!top()) no("an attribute clashes with another")
          else rest(emptySet())?.let { Candidate(component, sink.finish(), it) }
        "Compare",
        "Complication" ->
          if (!top()) no("an attribute clashes with another")
          else rest(emptySet())?.let { Candidate(component, sink.finish(), it) }
        "Launch" ->
          if (e.children.isNotEmpty()) no(leaf(e) ?: "<Launch> has children")
          else if (!top()) no("an attribute clashes with another")
          else Candidate(component, sink.finish(), emptyList())
        "TimeText" -> {
          val at = indexOf("Font")
          if (at < 0) return no("<TimeText> has no <Font> child")
          val font = e.children[at] as WffElement
          leaf(font)?.let {
            return no(it)
          }
          if (!top() || !inner(font, "fontAttrOrder", "font", fonts))
            return no("an attribute clashes with another")
          coreAt(at)
          rest(setOf(at))?.let { Candidate(component, sink.finish(), it) }
        }
        "PartText" -> {
          val at = indexOf("Text")
          if (at < 0) return no("<PartText> has no <Text> child")
          val text = e.children[at] as WffElement
          val font =
            (text.children.singleOrNull() as? WffElement)?.takeIf { it.name == "Font" }
              ?: return no("<Text> does not hold exactly one <Font>")
          // Static text written straight into the `<Font>`, as a face's dim "88" behind its digits.
          (font.children.singleOrNull() as? WffText)?.let { plain ->
            if (
              !top() ||
                !inner(
                  text.copy(children = emptyList()),
                  "textAttrOrder",
                  "text",
                  mapOf("align" to "align"),
                ) ||
                !inner(font.copy(children = emptyList()), "fontAttrOrder", "font", fonts) ||
                !put("text", plain.text)
            )
              return no("an attribute clashes with another")
            sink.extra(WatchFaceXmlExporter.FONT_TEXT, "1")
            coreAt(at)
            return rest(setOf(at))?.let { Candidate(component, sink.finish(), it) }
          }
          val template =
            (font.children.singleOrNull() as? WffElement)?.takeIf { it.name == "Template" }
              ?: return no("<Font> holds neither text nor exactly one <Template>")
          if (template.attributes.isNotEmpty())
            return no("<Template> has attributes (${template.attributes.joinToString { it.name }})")
          val items = template.children
          val main = items.indexOfFirst { it is WffText || it is WffCData }
          val badParameter = items.firstOrNull {
            it is WffComment ||
              (it is WffElement &&
                (it.name != "Parameter" ||
                  it.attributes.map { a -> a.name } != listOf("expression") ||
                  it.children.isNotEmpty() ||
                  '\n' in it.attributes.single().value))
          }
          if (badParameter != null)
            return no(
              "<Template> holds " +
                (if (badParameter is WffElement)
                  "<${badParameter.name}> that is not a plain <Parameter expression>"
                else "a comment") +
                ", not text and <Parameter expression> elements",
            )
          val parameters = items.filterIsInstance<WffElement>()
          // The simple shape is the main text then the parameters; anything else is kept as a
          // layout.
          val layout = items.mapIndexed { index, item ->
            when {
              item is WffElement -> "p"
              index == main -> if (item is WffCData) "M" else "m"
              item is WffCData -> "c" + item.text
              else -> "t" + (item as WffText).text
            }
          }
          val simple =
            layout == (if (main >= 0) listOf("m") else emptyList()) + parameters.map { "p" }
          val fontShell = font.copy(children = emptyList())
          val textShell = text.copy(children = emptyList())
          if (
            !top() ||
              !inner(textShell, "textAttrOrder", "text", mapOf("align" to "align")) ||
              !inner(fontShell, "fontAttrOrder", "font", fonts) ||
              !put(
                "text",
                when (val node = items.getOrNull(main)) {
                  is WffText -> node.text
                  is WffCData -> node.text
                  else -> ""
                },
              ) ||
              (parameters.isNotEmpty() &&
                !put(
                  "parameters",
                  parameters.joinToString("\n") { (it as WffElement).attributes.single().value },
                ))
          )
            return no("an attribute clashes with another")
          if (!simple)
            sink.extra(
              WatchFaceXmlExporter.TEMPLATE_LAYOUT,
              kotlinx.serialization.json.JsonArray(layout.map { JsonPrimitive(it) }).toString(),
            )
          coreAt(at)
          rest(setOf(at))?.let { Candidate(component, sink.finish(), it) }
        }
        "PartImage" -> {
          val at = indexOf("Image")
          if (at < 0) return no("<PartImage> has no <Image> child")
          val image = e.children[at] as WffElement
          leaf(image)?.let {
            return no(it)
          }
          if (!top() || !inner(image, "imageAttrOrder", "image", mapOf("resource" to "resource")))
            return no("an attribute clashes with another")
          coreAt(at)
          rest(setOf(at))?.let { Candidate(component, sink.finish(), it) }
        }
        "PartDraw" -> {
          // The part's children, in order, are its shapes (builtins of their own, each with its
          // `Fill` and `Stroke`), overrides and whatever else. The part draws nothing itself.
          if (!top() || !put("shape", "none")) return no("an attribute clashes with another")
          rest(emptySet())?.let { Candidate(component, sink.finish(), it) }
        }
        "Ellipse",
        "Rectangle",
        "RoundRectangle",
        "Arc",
        "Line" -> {
          if (!put("shape", SHAPE_KINDS.getValue(e.name)) || !top())
            return no("an attribute clashes with another")
          rest(emptySet())?.let { Candidate(component, sink.finish(), it) }
        }
        "Fill",
        "Stroke",
        "UserConfigurations",
        "ColorConfiguration",
        "ColorOption",
        "ListConfiguration",
        "ListOption",
        "BooleanConfiguration",
        "BooleanOption",
        "Flavors",
        "Flavor",
        "Configuration" -> {
          if (!top()) return no("an attribute clashes with another")
          rest(emptySet())?.let { Candidate(component, sink.finish(), it) }
        }
        "ComplicationSlot" -> {
          val boxAt = indexOf("BoundingOval", "BoundingBox", "BoundingRoundBox")
          if (boxAt < 0)
            return no(
              "<ComplicationSlot> has no <BoundingOval>, <BoundingBox> or <BoundingRoundBox>",
            )
          val policyAt = indexOf("DefaultProviderPolicy")
          if (policyAt >= 0 && kotlin.math.abs(policyAt - boxAt) != 1)
            return no("<DefaultProviderPolicy> and the bounds element are not next to each other")
          val box = e.children[boxAt] as WffElement
          val policy = if (policyAt >= 0) e.children[policyAt] as WffElement else null
          (listOfNotNull(box, policy))
            .firstNotNullOfOrNull { leaf(it) }
            ?.let {
              return no(it)
            }
          val provider =
            mapOf(
              "defaultSystemProvider" to "defaultSystemProvider",
              "defaultSystemProviderType" to "defaultSystemProviderType",
            )
          val boxExpected =
            mapOf("x" to "0", "y" to "0", "width" to e.attr("width"), "height" to e.attr("height"))
          if (
            !top() ||
              (box.name == "BoundingBox" && !put("boundsType", "RECTANGLE")) ||
              (box.name == "BoundingRoundBox" && !put("boundsType", "ROUND_RECTANGLE")) ||
              !inner(box, "boundsAttrOrder", "bounds", expected = boxExpected) ||
              (policy != null && !inner(policy, "policyAttrOrder", "policy", provider))
          )
            return no("an attribute clashes with another")
          if (policy != null && policyAt < boxAt)
            sink.extra(WatchFaceXmlExporter.SLOT_CHILD_ORDER, "policy bounds")
          coreAt(minOf(boxAt, if (policyAt >= 0) policyAt else boxAt))
          rest(setOfNotNull(boxAt, policyAt.takeIf { it >= 0 }))?.let {
            Candidate(component, sink.finish(), it)
          }
        }
        // An element the catalog's projection declares: its attributes are its properties.
        else ->
          if (projection?.element(component) == null) null
          else if (!top()) no("an attribute clashes with another")
          else rest(emptySet())?.let { Candidate(component, sink.finish(), it) }
      }
    }

    /**
     * [found] with the catalog's rules undone in its properties: placeholder values a replacement
     * provided dropped, override values added, and properties a preset writes replaced by it.
     */
    private fun withProjection(found: Candidate, overridden: Map<String, String>): Candidate {
      projection ?: return found
      val props = LinkedHashMap(found.props)
      props.entries.removeAll { (_, value) ->
        ((value as? JsonObject)?.get("value") as? JsonPrimitive)?.contentOrNull ==
          XmlProjection.PLACEHOLDER
      }
      for ((name, value) in overridden) props[name] = literal("string", JsonPrimitive(value))
      fun values(of: Map<String, JsonElement>) =
        WatchFaceXmlExporter.Props(UiBuilderNode("candidate", "", JsonObject(of)), mutableListOf())
          .values()
      projection
        .matchPreset(found.component, values(props), ancestors.lastOrNull()?.second?.let(::values))
        ?.let { (property, value, written) ->
          written.forEach(props::remove)
          props[property] = literal("string", JsonPrimitive(value))
        }
      return Candidate(found.component, props, found.slotted)
    }

    /** [props] without where the element's own parts sit among its children ([CORE_AT]). */
    private fun withoutLayout(props: Map<String, JsonElement>): Map<String, JsonElement> {
      val extras = props[WatchFaceXmlExporter.EXTRAS] ?: return props
      val encoded = ((extras as? JsonObject)?.get("value") as? JsonPrimitive)?.contentOrNull
      val parsed =
        encoded?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
          ?: return props
      return props +
        (WatchFaceXmlExporter.EXTRAS to
          literal(
            "string",
            JsonPrimitive((JsonObject(parsed - WatchFaceXmlExporter.CORE_AT)).toString()),
          ))
    }
  }
}
