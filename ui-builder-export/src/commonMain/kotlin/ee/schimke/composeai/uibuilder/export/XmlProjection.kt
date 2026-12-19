package ee.schimke.composeai.uibuilder.export

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * A catalog's XML projection, stated as data: how each builtin is written as an XML element and
 * read back, for a catalog whose designs export to an XML format. Nothing here knows a format or a
 * catalog; the catalog says it all in `statusSemantics.xmlProjection` (see
 * `docs/design/UI_BUILDER_CATALOG_FORMATS.md`, "XML projection"):
 * ```
 * "xmlProjection": {
 *   "version": 1,
 *   "extrasProperty": "extras",
 *   "builtins": {
 *     "<component>": {
 *       "element": {"tag": "Gradient", "attributes": [{"property": "colors", "kind": "string",
 *                   "required": true}], "slots": ["content"]},
 *       "placement": [{"when": {"property": "target", "in": ["start", "end"]}, "into": "Arc",
 *                      "refuse": "…"}],
 *       "replaces": {"element": "Image", "provides": [{"property": "resource",
 *                    "attribute": "resource"}], "refuseIfSet": "…"},
 *       "overrides": [{"when": {"property": "font"}, "element": "Font", "renameTo": "Glyphs",
 *                      "attributes": {"family": "{font}"}}],
 *       "presets": {"fill": {"passThrough": ["custom"], "let": {"sweep": "parent.end - parent.start"},
 *                   "set": {"value": "{sweep} * {fraction}"}, "values": {"half": {"fraction": "0.5"}},
 *                   "unresolved": "…"}},
 *       "assets": {"resource": "image", "family": "font"},
 *       "after": ["Config"]
 *     }
 *   }
 * }
 * ```
 *
 * It also reads the catalog's own `statusSemantics.builtins` table (each builtin's `properties`,
 * `traits` and `slots.*.acceptedTraits`), so the declared properties, allowed values and slot rules
 * come from the catalog rather than from a copy in code.
 *
 * An exporter uses it three ways: [element] writes a builtin it has no code for; [presetValues]
 * rewrites a node's properties from a preset before it is written; and [arrange] applies the
 * placement, replacement and override rules to what a parent wrote. The importer reverses each
 * ([componentForTag], [invertReplacement], [invertOverrides], [matchPreset]), so a round trip is
 * lossless.
 */
class XmlProjection
internal constructor(
  private val declarations: Map<String, Builtin>,
  private val catalog: Map<String, CatalogBuiltin>,
  /**
   * The property an import keeps attribute values in that have no property of their own, as a JSON
   * object of strings (`xmlProjection.extrasProperty`); read where the named property is absent.
   */
  private val extrasProperty: String? = null,
) {
  /** A property as the catalog declares it: its `jsonType` and any `allowedValues`. */
  class PropertyShape(val type: String, val allowed: Set<String>)

  internal class CatalogBuiltin(
    val properties: Map<String, PropertyShape>,
    val traits: Set<String>,
    /** Slot name to the traits it accepts. */
    val slots: Map<String, Set<String>>,
  )

  /** One attribute of a declared element. */
  class Attribute(
    val property: String,
    val attribute: String,
    /** `string`, `number`, `integer` or `boolean`. */
    val kind: String,
    val required: Boolean,
    val default: String?,
  )

  /** An element a builtin is written as: its tag, attributes in order, and the slots inside it. */
  class Element(val tag: String, val attributes: List<Attribute>, val slots: List<String>)

  /** A test on a node's own property: one of [values], or set at all when [values] is null. */
  class Condition(val property: String, val values: Set<String>?) {
    fun holds(values: Values): Boolean {
      val value = values.string(property) ?: return false
      return this.values == null || value in this.values
    }
  }

  /**
   * A node matching [condition] is written inside the parent's first `<into>` element.
   * [parentProperties] says, per parent builtin, which of its properties writes an attribute of
   * that element (`thickness` of an inline `<Stroke>` from the part's `strokeWidth`): what the node
   * drives when it targets the attribute.
   */
  class Placement(
    val condition: Condition,
    val into: String,
    val refuse: String,
    val parentProperties: Map<String, Map<String, String>> = emptyMap(),
  )

  /**
   * This node's element replaces the parent's first `<element>`. The parent is written as if each
   * of [provides] (property to the attribute it fills) were set, so a parent that requires one does
   * not refuse; [refuseIfSet] is the reason given when the parent sets one itself.
   */
  class Replacement(
    val element: String,
    val provides: List<Pair<String, String>>,
    val refuseIfSet: String?,
  )

  /**
   * While [condition] holds, the builtin's own `<element>` (a descendant it writes, not one of its
   * slot children) is renamed [renameTo], each of [attributes] set from its template and each of
   * [drop] taken off. A template may name a [let] number: arithmetic over the node's own properties
   * and `element.<attribute>`, an attribute of the element the builtin wrote (its root). A let that
   * cannot be worked out leaves the attributes it fills unset.
   *
   * With [owned], [attributes] exist only on the renamed element, so the properties are their one
   * source: while [condition] holds an attribute whose template cannot be filled is taken off, and
   * while it does not each is taken off the original element. An import that kept them there (for
   * their order) then writes nothing stale.
   */
  class Override(
    val condition: Condition,
    val element: String,
    val renameTo: String?,
    val attributes: Map<String, String>,
    val let: List<Pair<String, String>> = emptyList(),
    val drop: Set<String> = emptySet(),
    val owned: Boolean = false,
  )

  /**
   * A property whose value picks a set of property values: [set] (property to template) rendered
   * with [let] (numeric expressions, which may read `parent.<property>`) and the chosen value's own
   * variables from [values]. A value in [passThrough] (or none) writes the node as it is.
   */
  class Preset(
    val property: String,
    val passThrough: Set<String>,
    val let: List<Pair<String, String>>,
    val set: Map<String, String>,
    val values: Map<String, Map<String, String>>,
    val unresolved: String,
  )

  internal class Builtin(
    val element: Element?,
    val placements: List<Placement>,
    val replaces: Replacement?,
    val overrides: List<Override>,
    val presets: List<Preset>,
    val assets: Map<String, String>,
    val after: List<String>,
  )

  /** A node's literal property values, as an exporter reads them. */
  interface Values {
    fun string(name: String): String?

    /** A number as the format writes it; a non-number written as it is. */
    fun number(name: String): String?
  }

  /**
   * A written child of a parent: its component, the values it was written from, its node, and the
   * id a refusal about it names.
   */
  class Child(
    val component: String,
    val values: Values?,
    val node: XmlNode,
    val id: String? = null,
  )

  // ---- The catalog's own declarations ----------------------------------------------------------

  /** Every builtin the catalog declares properties for. */
  val components: Set<String>
    get() = catalog.keys

  /** The properties [component] declares, or null when the catalog does not name it. */
  fun properties(component: String): Map<String, PropertyShape>? = catalog[component]?.properties

  /** Whether [parent]'s [slot] accepts [child], by the catalog's traits. */
  fun accepts(parent: String, slot: String, child: String): Boolean {
    val accepted = catalog[parent]?.slots?.get(slot) ?: return false
    val traits = catalog[child]?.traits ?: return false
    return traits.any { it in accepted }
  }

  /** The builtins [parent]'s [slot] accepts, by the catalog's traits. */
  fun acceptedIn(parent: String, slot: String): Set<String> =
    catalog.keys.filter { accepts(parent, slot, it) }.toSet()

  // ---- Elements
  // ----------------------------------------------------------------------------------

  /** The element [component] is declared as, when the catalog states one. */
  fun element(component: String): Element? = declarations[component]?.element

  /** The builtin a `<tag>` is, among the declared elements. */
  fun componentForTag(tag: String): String? =
    declarations.entries.firstOrNull { it.value.element?.tag == tag }?.key

  /** Whether [component] has any declaration at all. */
  fun declares(component: String): Boolean = component in declarations

  /**
   * [component]'s declared element, from [values], holding [children]; null after [refuse] when a
   * required attribute is unset.
   */
  fun write(
    component: String,
    values: Values,
    children: List<XmlNode>,
    refuse: (String) -> Unit,
  ): XmlElement? {
    val element = element(component) ?: return null
    fun valueOf(attribute: Attribute) =
      (if (attribute.kind == "string") values.string(attribute.property)
      else values.number(attribute.property)) ?: attribute.default
    val missing = element.attributes.filter { it.required && valueOf(it) == null }
    if (missing.isNotEmpty()) {
      refuse(
        "${missing.joinToString(" and ") { it.property }}: <${element.tag}> requires " +
          if (missing.size == 1) "it" else "them",
      )
      return null
    }
    return XmlElement(
      element.tag,
      element.attributes.mapNotNull { a -> valueOf(a)?.let { XmlAttribute(a.attribute, it) } },
      children,
    )
  }

  /**
   * [nodes] with each element a declaration orders `after` some tags moved after the last of those
   * siblings, keeping the rest in place. [componentOf] names the builtin an element was written
   * from.
   */
  fun ordered(nodes: List<XmlNode>, componentOf: (XmlNode) -> String?): List<XmlNode> {
    var out = nodes
    for (node in nodes) {
      val after = componentOf(node)?.let { declarations[it]?.after }.orEmpty()
      if (after.isEmpty()) continue
      val rest = out.filterNot { it === node }
      val last = rest.indexOfLast { it is XmlElement && it.name in after }
      if (last < 0 || out.indexOfFirst { it === node } > last) continue
      out = rest.take(last + 1) + node + rest.drop(last + 1)
    }
    return out
  }

  // ---- Presets
  // -----------------------------------------------------------------------------------

  sealed interface PresetResult {
    /** The node is written as it is. */
    data object None : PresetResult

    /** The properties a preset writes, to be set over the node's own. */
    data class Write(val properties: Map<String, String>) : PresetResult

    data class Refused(val why: String) : PresetResult
  }

  /** What [component]'s presets write for a node with [own] values under a parent with [parent]. */
  fun presetValues(component: String, own: Values, parent: Values?): PresetResult {
    val written = linkedMapOf<String, String>()
    for (preset in declarations[component]?.presets.orEmpty()) {
      val chosen = own.string(preset.property) ?: continue
      if (chosen in preset.passThrough) continue
      val variables =
        preset.values[chosen]
          ?: return PresetResult.Refused(
            "${preset.property} `$chosen` is not " +
              (preset.values.keys + preset.passThrough).joinToString(", "),
          )
      val rendered =
        render(preset, chosen, variables, own, parent)
          ?: return PresetResult.Refused(
            fill(preset.unresolved, own, mapOf("value" to chosen)) ?: preset.unresolved,
          )
      written += rendered
    }
    return if (written.isEmpty()) PresetResult.None else PresetResult.Write(written)
  }

  /**
   * The property of [parent] that holds the element attribute [attribute] a [component] node with
   * [own] values drives, when its placement says (`parentProperties`); else [attribute] itself, the
   * parent property of the same name.
   */
  fun parentProperty(component: String, own: Values, parent: String, attribute: String): String =
    declarations[component]
      ?.placements
      ?.firstOrNull { it.condition.holds(own) }
      ?.parentProperties
      ?.get(parent)
      ?.get(attribute) ?: attribute

  /** Whether a preset of [component] is chosen by [own]: the node is written from its parent. */
  fun choosesPreset(component: String, own: Values): Boolean =
    declarations[component]?.presets.orEmpty().any { preset ->
      own.string(preset.property)?.let { it !in preset.passThrough } == true
    }

  /**
   * The preset [own] values are exactly the output of, as (preset property, value, the properties
   * it writes); null when none. What an importer keeps in place of the written properties.
   */
  fun matchPreset(
    component: String,
    own: Values,
    parent: Values?,
  ): Triple<String, String, Set<String>>? {
    for (preset in declarations[component]?.presets.orEmpty()) {
      for ((value, variables) in preset.values) {
        val rendered = render(preset, value, variables, own, parent) ?: continue
        if (rendered.all { (name, text) -> own.string(name) == text })
          return Triple(preset.property, value, rendered.keys)
      }
    }
    return null
  }

  private fun render(
    preset: Preset,
    chosen: String,
    variables: Map<String, String>,
    own: Values,
    parent: Values?,
  ): Map<String, String>? {
    val numbers = linkedMapOf<String, Double>()
    for ((name, expression) in preset.let) {
      numbers[name] =
        Arithmetic(expression) { reference ->
            // Unset is null (`??` falls back); set but not a number is NaN, which nothing rescues.
            numbers[reference]
              ?: (if (reference.startsWith("parent."))
                  parent?.number(reference.removePrefix("parent."))
                else own.number(reference))
                ?.let { it.toDoubleOrNull() ?: Double.NaN }
          }
          .evaluate()
          ?.takeIf { it.isFinite() } ?: return null
    }
    val scope = variables + ("value" to chosen)
    return preset.set.mapValues { (_, template) ->
      fill(template, own, scope, numbers) ?: return null
    }
  }

  // ---- Placement, replacement and overrides
  // ------------------------------------------------------

  /**
   * The properties [parent] is written with besides its own, for the [children] that replace one of
   * its elements: each replacement's `provides`, set to [PLACEHOLDER]. Null after [refuse] when the
   * parent sets one itself and the declaration refuses that.
   */
  fun provided(
    children: List<String>,
    parent: Values,
    refuse: (String) -> Unit,
  ): Map<String, String>? {
    val out = linkedMapOf<String, String>()
    for (child in children) {
      val replacement = declarations[child]?.replaces ?: continue
      for ((property, _) in replacement.provides) {
        if (parent.string(property) != null) {
          replacement.refuseIfSet?.let {
            refuse(fill(it, parent, mapOf("property" to property, "child" to child)) ?: it)
            return null
          }
        } else out[property] = PLACEHOLDER
      }
    }
    return out
  }

  /**
   * [written] (what [component] wrote from [values], holding [children]) with the declared rules
   * applied: the builtin's own overrides, then each child's replacement and placement. In [lenient]
   * mode a placement with nowhere to go leaves the child where it is (an import holds what it is
   * given); otherwise it is refused with the declaration's reason, naming the child (null for the
   * parent itself).
   */
  fun arrange(
    component: String,
    values: Values,
    written: XmlElement,
    children: List<Child>,
    lenient: Boolean,
    refuse: (Child?, String) -> Unit,
  ): XmlElement {
    val slotNodes = children.map { it.node }
    var element = written
    for (override in declarations[component]?.overrides.orEmpty()) {
      if (!override.condition.holds(values)) {
        if (override.owned) {
          element =
            replaceFirst(element, slotNodes, { it.name == override.element }) { found ->
              found.copy(attributes = found.attributes.filterNot { it.name in override.attributes })
            } ?: element
        }
        continue
      }
      val numbers = overrideNumbers(override, values, element)
      element =
        replaceFirst(element, slotNodes, { it.name == override.element }) { found ->
          val renamed = override.renameTo?.let { found.copy(name = it) } ?: found
          val set =
            override.attributes.entries.fold(renamed) { e, (attribute, template) ->
              fill(template, values, emptyMap(), numbers)?.let { e.withAttribute(attribute, it) }
                ?: if (override.owned)
                  e.copy(attributes = e.attributes.filterNot { it.name == attribute })
                else e
            }
          if (override.drop.isEmpty()) set
          else set.copy(attributes = set.attributes.filterNot { it.name in override.drop })
        } ?: element
    }
    for (child in children) {
      val declaration = declarations[child.component] ?: continue
      val node = child.node as? XmlElement ?: continue
      declaration.replaces?.let { replacement ->
        val without = element.copy(children = element.children.filterNot { it === node })
        val replaced = replaceFirst(without, slotNodes, { it.name == replacement.element }) { node }
        if (replaced != null) element = replaced
        else if (!lenient)
          refuse(child, "<${node.name}> replaces a <${replacement.element}> that is not written")
      }
      val values = child.values ?: continue
      val placement = declaration.placements.firstOrNull { it.condition.holds(values) } ?: continue
      if (element.name == placement.into && element.children.any { it === node }) continue
      val without = element.copy(children = element.children.filterNot { it === node })
      val placed =
        replaceFirst(without, slotNodes - node, { it.name == placement.into }, slotDepth = 1) {
          it.copy(children = it.children + node)
        }
      when {
        placed != null -> element = placed
        !lenient ->
          refuse(
            child,
            fill(placement.refuse, values, mapOf("parent" to component)) ?: placement.refuse,
          )
      }
    }
    return element
  }

  /**
   * The properties of [component] that only an override writes, while its `when` does not hold for
   * [values]: a circle's radius on a text that is not bent. An editor hides them and an export
   * writes none of them. The `when` property itself is never one.
   */
  fun inapplicable(component: String, values: Values): Set<String> {
    val overrides = declarations[component]?.overrides.orEmpty()
    val out = mutableSetOf<String>()
    for (override in overrides) {
      if (override.condition.holds(values)) continue
      val lets = override.let.map { it.first }.toSet()
      val read =
        override.attributes.values.flatMap { template ->
          REFERENCE.findAll(template).map { it.groupValues[1] }
        } +
          override.let.flatMap { (_, expression) -> LET_TOKEN.findAll(expression).map { it.value } }
      out += read.filter { it !in lets && '.' !in it && it.first().isLetter() }
      out -= override.condition.property
    }
    // A property another override that holds writes still applies.
    for (override in overrides) {
      if (override.condition.holds(values)) {
        out -=
          override.attributes.values.flatMap { REFERENCE.findAll(it).map { m -> m.groupValues[1] } }
        out -= override.let.flatMap { (_, e) -> LET_TOKEN.findAll(e).map { it.value } }.toSet()
      }
    }
    return out
  }

  /**
   * [override]'s `let` numbers for a node with [values] whose builtin wrote [written]: each one
   * that can be worked out, in order. A reference is an earlier let, `element.<attribute>` (of
   * [written]), or the node's own property; one that is set but not a number cannot be.
   */
  private fun overrideNumbers(
    override: Override,
    values: Values,
    written: XmlElement,
  ): Map<String, Double> {
    val numbers = linkedMapOf<String, Double>()
    for ((name, expression) in override.let) {
      Arithmetic(expression) { reference ->
          numbers[reference]
            ?: (if (reference.startsWith(ELEMENT_PREFIX))
                written.attr(reference.removePrefix(ELEMENT_PREFIX))
              else values.number(reference))
              ?.let { it.toDoubleOrNull() ?: Double.NaN }
        }
        .evaluate()
        ?.takeIf { it.isFinite() }
        ?.let { numbers[name] = it }
    }
    return numbers
  }

  /**
   * [root] with the first element matching [test] (itself, then depth first through what it wrote
   * itself; a slot child, one of [slotNodes], is searched only to [slotDepth] levels) replaced by
   * [change]; null when there is none.
   */
  private fun replaceFirst(
    root: XmlElement,
    slotNodes: List<XmlNode>,
    test: (XmlElement) -> Boolean,
    slotDepth: Int = 0,
    change: (XmlElement) -> XmlNode,
  ): XmlElement? {
    if (test(root)) return change(root) as? XmlElement
    fun walk(element: XmlElement, depth: Int?): XmlElement? {
      for ((index, child) in element.children.withIndex()) {
        if (child !is XmlElement) continue
        val slot = depth == null && slotNodes.any { it === child }
        val limit = if (slot) slotDepth else depth
        if (limit != null && limit <= 0) continue
        if (test(child))
          return element.copy(
            children = element.children.toMutableList().also { it[index] = change(child) },
          )
        walk(child, limit?.minus(1))?.let {
          return element.copy(
            children = element.children.toMutableList().also { list -> list[index] = it },
          )
        }
      }
      return null
    }
    return walk(root, null)
  }

  // ---- The importer's inverse
  // ----------------------------------------------------------------------

  /**
   * [element] with a [PLACEHOLDER] `<element>` put back where a declared child replaced it, so a
   * builtin that writes one reads as it would without the replacement. Its placeholder properties
   * are dropped again by the importer.
   */
  fun invertReplacement(element: XmlElement): XmlElement {
    var children = element.children
    for ((index, child) in element.children.withIndex()) {
      if (child !is XmlElement) continue
      val replacement = componentForTag(child.name)?.let { declarations[it]?.replaces } ?: continue
      if (children.any { it is XmlElement && it.name == replacement.element }) continue
      val stand =
        XmlElement(
          replacement.element,
          replacement.provides.map { (_, attribute) -> XmlAttribute(attribute, PLACEHOLDER) },
          emptyList(),
        )
      val at = children.indexOfFirst { it === child }.takeIf { it >= 0 } ?: index
      children = children.take(at) + stand + children.drop(at)
    }
    return if (children === element.children) element else element.copy(children = children)
  }

  /**
   * [element] (a [component]) with its declared overrides undone, and the property values they were
   * written from: an element renamed back to its own tag. Only an override whose attributes are
   * each a single `{property}` reference can be undone; a reference to a `let` of the form
   * `property ?? …` gives that property back.
   */
  fun invertOverrides(
    component: String,
    element: XmlElement,
  ): Pair<XmlElement, Map<String, String>> {
    var out = element
    val found = linkedMapOf<String, String>()
    for (override in declarations[component]?.overrides.orEmpty()) {
      val renamed = override.renameTo ?: continue
      val sources =
        override.attributes.mapNotNull { (attribute, template) ->
          val name =
            SINGLE_REFERENCE.matchEntire(template)?.groupValues?.get(1) ?: return@mapNotNull null
          val let = override.let.firstOrNull { it.first == name }
          val property = if (let == null) name else letSource(let.second) ?: return@mapNotNull null
          attribute to property
        }
      if (sources.size != override.attributes.size) continue
      out =
        replaceFirst(out, emptyList(), { it.name == renamed }) { e ->
          for ((attribute, property) in sources) e.attr(attribute)?.let { found[property] = it }
          e.copy(name = override.element)
        } ?: out
    }
    return out to found
  }

  // ---- A node back to its element

  /**
   * The XML element a node the projection declares is written as, with its declared children in
   * slot order, from its literal property values: what a reader that understands the element's XML
   * (a canvas parsing a paint or a timing) reads a typed node by. Null for a node with no declared
   * element, or one missing a required attribute. Children with no declared element are left out.
   */
  fun xmlOf(document: UiBuilderDocument, node: UiBuilderNode): String? =
    elementOf(document, node, mutableSetOf())?.let(::writeXml)

  private fun elementOf(
    document: UiBuilderDocument,
    node: UiBuilderNode,
    seen: MutableSet<String>,
  ): XmlElement? {
    val element = element(node.componentId) ?: return null
    if (!seen.add(node.id)) return null
    val children =
      element.slots
        .flatMap { node.slots[it].orEmpty() }
        .mapNotNull { id -> document.nodes[id]?.let { elementOf(document, it, seen) } }
    return write(node.componentId, valuesOf(node), children) {}
  }

  /** [node]'s literal property values, falling back to the import's extras property. */
  fun valuesOf(node: UiBuilderNode): Values {
    val extras: Map<String, String> by lazy {
      val encoded = extrasProperty?.let { literalText(node, it) } ?: return@lazy emptyMap()
      runCatching { Json.parseToJsonElement(encoded) as? JsonObject }
        .getOrNull()
        ?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }
        ?.toMap()
        .orEmpty()
    }
    return object : Values {
      override fun string(name: String): String? =
        literalText(node, name)?.takeIf { it.isNotEmpty() }
          ?: extras[name]?.takeIf { it.isNotEmpty() }

      override fun number(name: String): String? {
        val own = node.properties[name] as? JsonObject
        val type = (own?.get("type") as? JsonPrimitive)?.contentOrNull
        val text = string(name) ?: return null
        return if (own != null && type != "string") text.toDoubleOrNull()?.let(::format) ?: text
        else text
      }
    }
  }

  private fun literalText(node: UiBuilderNode, name: String): String? =
    ((node.properties[name] as? JsonObject)?.get("value") as? JsonPrimitive)?.contentOrNull

  // ---- Assets
  // ----------------------------------------------------------------------------------------

  /**
   * The design assets [document] names through a declared asset property, with the kind each is
   * named as (`image`, `font`, …): what a host packs, and where. A value that names no asset of the
   * document is not one.
   */
  fun assetReferences(document: UiBuilderDocument): Map<String, String> {
    val out = linkedMapOf<String, String>()
    for (node in document.nodes.values) {
      for ((property, kind) in declarations[node.componentId]?.assets.orEmpty()) {
        val key = literal(node, property) ?: continue
        if (key in document.assets) out[key] = kind
      }
    }
    return out
  }

  /**
   * Each node naming an asset of another kind than its property declares, as (node id, property,
   * reason). The kind of an asset is its media type's top-level type (`image/png` is `image`,
   * `font/ttf` is `font`).
   */
  fun assetIssues(document: UiBuilderDocument): List<Triple<String, String, String>> {
    val issues = mutableListOf<Triple<String, String, String>>()
    for (node in document.nodes.values) {
      for ((property, kind) in declarations[node.componentId]?.assets.orEmpty()) {
        val key = literal(node, property) ?: continue
        val media =
          ((document.assets[key] as? JsonObject)?.get("mediaType") as? JsonPrimitive)?.contentOrNull
            ?: continue
        val actual = media.substringBefore('/')
        if (actual != kind)
          issues +=
            Triple(
              node.id,
              property,
              "$property `$key` names a `$actual` asset ($media); it must name a `$kind` asset",
            )
      }
    }
    return issues
  }

  private fun literal(node: UiBuilderNode, property: String): String? =
    ((node.properties[property] as? JsonObject)?.get("value") as? JsonPrimitive)
      ?.contentOrNull
      ?.takeIf { it.isNotEmpty() }

  companion object {
    /** What a replaced element's provided properties are written as; never reaches the output. */
    const val PLACEHOLDER: String = "{{replaced}}"

    /** The `statusSemantics` key holding a catalog's projection. */
    const val POLICY_KEY: String = "xmlProjection"

    private val SINGLE_REFERENCE = Regex("""\{([A-Za-z0-9_.]+)}""")

    /** A let `property ?? fallback`: the property it reads first, what an import gives back. */
    private val LET_SOURCE = Regex("""^\s*([A-Za-z_][A-Za-z0-9_]*)\s*\?\?""")

    /**
     * The property a let gives back on import: only for a pure fallback, `property ?? fallback`
     * with nothing but `??` outside parentheses, whose value is the property's own when it is set.
     * `radius ?? 50 * 2` reads `(radius ?? 50) * 2`, which does not, so it gives nothing back.
     */
    internal fun letSource(expression: String): String? {
      val property = LET_SOURCE.find(expression)?.groupValues?.get(1) ?: return null
      var depth = 0
      var previous = '?' // what precedes the next token: an operator, so a leading `-` is unary
      for (c in expression) {
        when {
          c == ' ' -> continue
          c == '(' -> depth++
          c == ')' -> depth--
          depth == 0 && (c == '+' || c == '*' || c == '/') -> return null
          depth == 0 && c == '-' && previous !in "?(" -> return null
        }
        previous = c
      }
      return property
    }

    /** A name a let expression reads. */
    private val LET_TOKEN = Regex("""[A-Za-z_][A-Za-z0-9_.]*""")

    /** A let reference to an attribute of the element the builtin wrote. */
    private const val ELEMENT_PREFIX = "element."
    private val REFERENCE = Regex("""\{([A-Za-z0-9_.]+)(:signed)?}""")

    /**
     * The projection a catalog's [statusSemantics] declares, with its `builtins` table; null when
     * it declares none. Malformed entries are skipped, never guessed.
     */
    fun from(statusSemantics: JsonObject?): XmlProjection? {
      val policy = statusSemantics?.get(POLICY_KEY) as? JsonObject ?: return null
      val declared = (policy["builtins"] as? JsonObject).orEmpty()
      val builtins = declared.mapNotNull { (component, value) ->
        (value as? JsonObject)?.let { component to builtin(it) }
      }
      val catalog =
        ((statusSemantics["builtins"] as? JsonObject).orEmpty()).mapNotNull { (component, value) ->
          (value as? JsonObject)?.let { component to catalogBuiltin(it) }
        }
      return XmlProjection(builtins.toMap(), catalog.toMap(), policy.string("extrasProperty"))
    }

    private fun JsonObject?.orEmpty() = this ?: JsonObject(emptyMap())

    private fun JsonObject.string(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.strings(name: String): List<String> =
      (this[name] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()

    private fun JsonObject.stringMap(name: String): Map<String, String> =
      (this[name] as? JsonObject)
        ?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }
        ?.toMap()
        .orEmpty()

    private fun condition(json: JsonObject?): Condition? {
      val property = json?.string("property") ?: return null
      return Condition(property, (json["in"] as? JsonArray)?.let { json.strings("in").toSet() })
    }

    private fun builtin(json: JsonObject): Builtin {
      val element =
        (json["element"] as? JsonObject)?.let { e ->
          val tag = e.string("tag") ?: return@let null
          Element(
            tag,
            (e["attributes"] as? JsonArray).orEmpty().mapNotNull { a ->
              val o = a as? JsonObject ?: return@mapNotNull null
              val property = o.string("property") ?: return@mapNotNull null
              Attribute(
                property,
                o.string("attribute") ?: property,
                o.string("kind") ?: "string",
                (o["required"] as? JsonPrimitive)?.booleanOrNull == true,
                o.string("default"),
              )
            },
            e.strings("slots"),
          )
        }
      val placements =
        (json["placement"] as? JsonArray).orEmpty().mapNotNull { p ->
          val o = p as? JsonObject ?: return@mapNotNull null
          val condition = condition(o["when"] as? JsonObject) ?: return@mapNotNull null
          val into = o.string("into") ?: return@mapNotNull null
          Placement(
            condition,
            into,
            o.string("refuse") ?: "nothing to place this in: no <$into>",
            (o["parentProperties"] as? JsonObject)
              .orEmpty()
              .mapNotNull { (parent, map) ->
                (map as? JsonObject)?.let { parent to it.stringMap0() }
              }
              .toMap(),
          )
        }
      val replaces =
        (json["replaces"] as? JsonObject)?.let { r ->
          val tag = r.string("element") ?: return@let null
          Replacement(
            tag,
            (r["provides"] as? JsonArray).orEmpty().mapNotNull { p ->
              val o = p as? JsonObject ?: return@mapNotNull null
              val property = o.string("property") ?: return@mapNotNull null
              property to (o.string("attribute") ?: property)
            },
            r.string("refuseIfSet"),
          )
        }
      val overrides =
        (json["overrides"] as? JsonArray).orEmpty().mapNotNull { v ->
          val o = v as? JsonObject ?: return@mapNotNull null
          val condition = condition(o["when"] as? JsonObject) ?: return@mapNotNull null
          val tag = o.string("element") ?: return@mapNotNull null
          Override(
            condition,
            tag,
            o.string("renameTo"),
            o.stringMap("attributes"),
            o.stringMap("let").toList(),
            o.strings("drop").toSet(),
            (o["owned"] as? JsonPrimitive)?.booleanOrNull == true,
          )
        }
      val presets =
        (json["presets"] as? JsonObject).orEmpty().mapNotNull { (property, value) ->
          val o = value as? JsonObject ?: return@mapNotNull null
          Preset(
            property,
            o.strings("passThrough").toSet(),
            o.stringMap("let").toList(),
            o.stringMap("set"),
            (o["values"] as? JsonObject)
              .orEmpty()
              .mapNotNull { (name, vars) ->
                (vars as? JsonObject)?.let { name to JsonObject(it).stringMap0() }
              }
              .toMap(),
            o.string("unresolved") ?: "$property: its template cannot be written here",
          )
        }
      return Builtin(
        element,
        placements,
        replaces,
        overrides,
        presets,
        json.stringMap("assets"),
        json.strings("after"),
      )
    }

    private fun JsonObject.stringMap0(): Map<String, String> = mapNotNull { (k, v) ->
      (v as? JsonPrimitive)?.contentOrNull?.let { k to it }
    }
      .toMap()

    private fun catalogBuiltin(json: JsonObject): CatalogBuiltin =
      CatalogBuiltin(
        (json["properties"] as? JsonArray)
          .orEmpty()
          .mapNotNull { p ->
            val o = p as? JsonObject ?: return@mapNotNull null
            val name = o.string("name") ?: return@mapNotNull null
            name to
              PropertyShape(o.string("jsonType") ?: "string", o.strings("allowedValues").toSet())
          }
          .toMap(),
        json.strings("traits").toSet(),
        (json["slots"] as? JsonObject)
          .orEmpty()
          .mapNotNull { (slot, value) ->
            (value as? JsonObject)?.let { slot to it.strings("acceptedTraits").toSet() }
          }
          .toMap(),
      )

    private fun JsonArray?.orEmpty(): List<kotlinx.serialization.json.JsonElement> =
      this ?: emptyList()

    /**
     * [template] with each `{name}` replaced: a [numbers] value (formatted as a number;
     * `{name:signed}` as `+ n` or `- n`), a [scope] value, or the node's own property. Null when
     * one is unknown.
     */
    internal fun fill(
      template: String,
      own: Values,
      scope: Map<String, String>,
      numbers: Map<String, Double> = emptyMap(),
    ): String? {
      var missing = false
      val out =
        REFERENCE.replace(template) { match ->
          val name = match.groupValues[1]
          val signed = match.groupValues[2].isNotEmpty()
          numbers[name]?.let { n ->
            return@replace if (signed) (if (n < 0) "- " else "+ ") + format(kotlin.math.abs(n))
            else format(n)
          }
          scope[name]
            ?: own.string(name)
            ?: run {
              missing = true
              ""
            }
        }
      return if (missing) null else out
    }

    internal fun format(value: Double): String =
      if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()
  }

  /**
   * The arithmetic a preset's `let` may use: numbers, references (resolved by [lookup]), `+ - * /`,
   * unary minus, parentheses and `a ?? b` (b when a is unknown).
   */
  private class Arithmetic(private val text: String, private val lookup: (String) -> Double?) {
    private var at = 0

    fun evaluate(): Double? {
      val value = sum()
      skip()
      return if (at == text.length) value else null
    }

    private fun skip() {
      while (at < text.length && text[at] == ' ') at++
    }

    private fun peek(token: String): Boolean {
      skip()
      return text.startsWith(token, at)
    }

    private fun sum(): Double? {
      var value = product()
      while (true) {
        value =
          when {
            peek("+") -> {
              at++
              val right = product()
              if (value == null || right == null) null else value + right
            }
            peek("-") -> {
              at++
              val right = product()
              if (value == null || right == null) null else value - right
            }
            else -> return value
          }
      }
    }

    private fun product(): Double? {
      var value = fallback()
      while (true) {
        value =
          when {
            peek("*") -> {
              at++
              val right = fallback()
              if (value == null || right == null) null else value * right
            }
            peek("/") -> {
              at++
              val right = fallback()
              if (value == null || right == null || right == 0.0) null else value / right
            }
            else -> return value
          }
      }
    }

    private fun fallback(): Double? {
      var value = unary()
      while (peek("??")) {
        at += 2
        val right = unary()
        value = value ?: right
      }
      return value
    }

    private fun unary(): Double? {
      if (peek("-")) {
        at++
        return unary()?.let { -it }
      }
      if (peek("(")) {
        at++
        val value = sum()
        if (!peek(")")) return null
        at++
        return value
      }
      skip()
      val start = at
      while (at < text.length && (text[at].isLetterOrDigit() || text[at] in "._")) at++
      val token = text.substring(start, at)
      if (token.isEmpty()) return null
      return token.toDoubleOrNull() ?: lookup(token)
    }
  }
}
