package ee.schimke.composeai.uibuilder.export

import ee.schimke.composeai.uibuilder.protocol.CatalogCapabilityV1
import ee.schimke.composeai.uibuilder.protocol.DesignDocumentV1
import kotlin.math.roundToInt
import kotlinx.serialization.json.*

/** Design semantics lowered to authoring JSON, shared by the editor and service export lanes. */
object RemoteDocumentJsonExporter {
  const val INTEGER_PROFILE = "compose-preview-integer-expressions-v1"
  const val STATE_PROFILE = "compose-preview-state-v1"

  /**
   * A state name: an identifier, or a dotted path optionally qualified by a domain
   * (`HA:sun.sun.elevation`). The domain is the prefix `RemoteValue.Domain` writes, so the whole
   * name is the one a host sets and the exporter never rewrites it.
   */
  internal val STATE_NAME =
    Regex("(?:[A-Za-z_][A-Za-z0-9_]*:)?[A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)*")

  private val IDENTIFIER = Regex("[A-Za-z_][A-Za-z0-9_]*")

  private val INT_RANGE = Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble()

  /** The keys a recipe directive may carry beside its own. */
  private val DIRECTIVE_ARGUMENTS = setOf("cases", "default", "else", "unit", "as")

  /** A colour a recipe reads from a property: `#RRGGBB` or `#AARRGGBB`. */
  private val COLOR_LITERAL = Regex("#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?")

  /** A node's share of its row or column, as a property. */
  private const val WEIGHT = "weight"

  /** The most nodes one expanded document may emit, loops and component instances included. */
  private const val MAX_EXPANDED_NODES = 10_000

  sealed interface Result {
    /** Boolean state uses named integers (0/1); the host bridge must use [stateKinds]. */
    data class Emitted(val source: String, val stateKinds: Map<String, String>) : Result

    data class Refused(val reasons: List<String>) : Result
  }

  /**
   * Lowers [document] with the recipes its [catalog] declares (`statusSemantics.remoteJson`). A
   * catalog component without one is refused, as is a malformed declaration.
   */
  fun export(document: DesignDocumentV1, catalog: CatalogCapabilityV1): Result {
    val recipes =
      try {
        RemoteJsonRecipeBook.of(catalog.statusSemantics)
      } catch (e: IllegalArgumentException) {
        return Result.Refused(
          listOf(
            "catalog ${catalog.benchmark.catalogSystemId}: statusSemantics." +
              "${RemoteJsonRecipeBook.STATUS_SEMANTICS_KEY} is malformed: ${e.message}",
          ),
        )
      }
    return export(document, recipes)
  }

  fun export(
    document: DesignDocumentV1,
    recipes: RemoteJsonRecipeBook = RemoteJsonRecipeBook.EMPTY,
  ): Result {
    val unsupported = buildList {
      if (document.tokenBindings.isNotEmpty())
        add("tokenBindings: resolve catalog tokens before JSON export")
      document.nodes.forEach { (id, node) ->
        if (node.predicate != null) add("nodes.$id.predicate: predicate lowering is not available")
        if (node.accessibility != null)
          add("nodes.$id.accessibility: semantics lowering is not available")
        if (node.assetBindings.isNotEmpty())
          add("nodes.$id.assetBindings: asset lowering is not available")
        if (node.tokenBindings.isNotEmpty())
          add("nodes.$id.tokenBindings: resolve catalog tokens before JSON export")
      }
    }
    if (unsupported.isNotEmpty()) return Result.Refused(unsupported)
    return export(document.toUiBuilderDocument(), recipes)
  }

  /**
   * Lowers [document]. Box, Row, Column and the collapsible layouts are lowered here; a catalog
   * component only through its declared recipe in [recipes].
   */
  fun export(
    document: UiBuilderDocument,
    recipes: RemoteJsonRecipeBook = RemoteJsonRecipeBook.EMPTY,
  ): Result =
    try {
      Emitter(document, recipes).export()
    } catch (e: IllegalArgumentException) {
      Result.Refused(listOf("document: malformed Remote JSON input: ${e.message}"))
    }

  private class Emitter(val document: UiBuilderDocument, val recipes: RemoteJsonRecipeBook) {
    val errors = mutableListOf<String>()
    val stateKinds = linkedMapOf<String, String>()
    val integers = linkedMapOf<String, JsonElement>()
    val floats = linkedMapOf<String, JsonElement>()
    val strings = linkedMapOf<String, JsonElement>()
    val textLiterals = mutableListOf<JsonObject>()
    val aliases = linkedMapOf<String, JsonObject>()
    val active = mutableSetOf<String>()
    var emittedNodes = 0
    var expressionIndex = 0
    var usesIntegerProfile = false
    var usesStateProfile = false
    var density = 1.0
    /** Recipe colours by resource name, declared as the recipes use them. */
    val colors = linkedMapOf<String, JsonElement>()
    /** Root operations recipe instances declare ahead of the layout. */
    val declarations = mutableListOf<JsonElement>()
    /** What enclosing recipe slots give their children, innermost last. */
    val contexts = ArrayDeque<Map<String, JsonElement>>()
    /** The main axis of each enclosing row or column, innermost last, for a child's weight. */
    val axes = ArrayDeque<String?>()

    fun export(): Result {
      density = number(document.environment["density"], "environment.density", 1.0)
      val width = number(document.environment["widthDp"], "environment.widthDp", 400.0)
      val height = number(document.environment["heightDp"], "environment.heightDp", 800.0)
      if (
        density <= 0 ||
          width <= 0 ||
          height <= 0 ||
          width * density > Int.MAX_VALUE ||
          height * density > Int.MAX_VALUE
      )
        errors += "environment: dimensions and density must produce positive Int pixel dimensions"
      val widthPx = (width * density).roundToInt()
      val heightPx = (height * density).roundToInt()
      if (widthPx <= 0 || heightPx <= 0)
        errors += "environment: rounded pixel dimensions must be positive"
      if (document.environment["layoutDirection"]?.jsonPrimitive?.contentOrNull == "rtl")
        errors += "environment.layoutDirection: RTL lowering is not available"
      if (document.environment["background"]?.takeUnless { it is JsonNull } != null)
        errors += "environment.background: background lowering is not available"
      document.stateVariables.entries
        .sortedBy { it.key }
        .forEach { (name, value) -> declare(name, value) }
      validateReferences()
      if (errors.isNotEmpty()) return Result.Refused(errors.distinct())
      // Counted before anything is built. The emitter's own limit stops a runaway expansion, but
      // only after it has built ten thousand nodes; a loop nested in a loop reaches that from two
      // hundred authored rows, and building them is the cost the limit exists to refuse.
      // The emitter's count runs across every root, so the check totals them too.
      val expanded = document.roots.sumOf { expandedSize(it, JsonObject(emptyMap())).toLong() }
      if (expanded > MAX_EXPANDED_NODES)
        return Result.Refused(
          listOf(
            "nodes.${document.roots.joinToString(",")}: expanded document exceeds " +
              "$MAX_EXPANDED_NODES nodes",
          ),
        )
      val roots = document.roots.mapNotNull { node(it, JsonObject(emptyMap())) }
      val source = buildJsonObject {
        if (strings.isNotEmpty() || usesStateProfile) put("compilerProfile", STATE_PROFILE)
        else if (usesIntegerProfile) put("compilerProfile", INTEGER_PROFILE)
        putJsonObject("header") {
          put("width", widthPx)
          put("height", heightPx)
          put("apiLevel", 7)
          put("profiles", 513)
        }
        putJsonArray("root") {
          add(
            buildJsonObject {
              put("type", "resources")
              if (colors.isNotEmpty()) put("colors", JsonObject(colors))
              put("integers", JsonObject(integers))
              put("variables", JsonObject(floats))
            },
          )
          aliases.values.forEach(::add)
          textLiterals.forEach(::add)
          strings.forEach { (name, value) ->
            add(
              buildJsonObject {
                put("type", "mutableString")
                put("name", name)
                put("value", value)
              },
            )
          }
          declarations.forEach(::add)
          roots.forEach(::add)
        }
      }
      return if (errors.isEmpty()) Result.Emitted(source.toString(), stateKinds.toMap())
      else Result.Refused(errors.distinct())
    }

    fun declare(name: String, value: JsonElement) {
      val path = "stateVariables.$name"
      val declaration = value as? JsonObject
      val initial = declaration?.get("initialValue") as? JsonPrimitive
      val kind =
        declaration?.get("valueType")?.jsonPrimitive?.contentOrNull
          ?: initial
            ?.takeUnless { it is JsonNull }
            ?.let { selectionLiteral(it)["type"]!!.jsonPrimitive.content }
      if (!STATE_NAME.matches(name)) {
        errors += "$path: state names must be identifiers or domain-qualified paths"
        return
      }
      if (declaration?.get("nullable") == JsonPrimitive(true) || !matches(initial, kind)) {
        errors += "$path: JSON export requires a non-null $kind initial value"
        return
      }
      if (kind == "string") {
        stateKinds[name] = kind
        strings[name] = initial!!
        return
      }
      stateKinds[name] = kind!!
      val encoded =
        if (kind == "bool") JsonPrimitive(if (initial!!.boolean) 1 else 0) else initial!!
      val resource = buildJsonObject {
        put("value", encoded)
        put("export", true)
      }
      when (kind) {
        "int",
        "bool" -> integers[name] = resource
        "float" -> floats[name] = resource
      }
    }

    /** Validate references even under an empty loop, where no body is emitted. */
    fun validateReferences() {
      val visiting = mutableSetOf<String>()
      val visited = mutableSetOf<String>()
      fun visit(id: String) {
        if (id in visited) return
        require(visiting.size < 128) { "nodes.$id: nesting exceeds 128 levels" }
        if (!visiting.add(id)) {
          errors += "nodes.$id: cyclic child or component reference"
          return
        }
        val authored = document.nodes[id]
        if (authored == null) errors += "nodes.$id: missing node"
        else {
          authored.slots.values.flatten().forEach(::visit)
          authored.component?.let { placement ->
            componentRoot(placement, "nodes.$id.component")?.let(::visit)
          }
        }
        visiting.remove(id)
        visited.add(id)
      }
      document.roots.forEach(::visit)
    }

    fun componentRoot(placement: JsonObject, path: String): String? {
      val key = (placement["componentKey"] as? JsonPrimitive)?.takeIf { it.isString }?.content
      val definition = key?.let { document.components[it] as? JsonObject }
      val root = (definition?.get("root") as? JsonPrimitive)?.takeIf { it.isString }?.content
      if (root == null) errors += "$path: missing component definition or root for $key"
      definition
        ?.keys
        ?.filter { it !in setOf("name", "root", "description", "source") }
        ?.forEach { errors += "components.$key.$it: component field lowering is not available" }
      return root
    }

    // Match the canvas's lexical argument scopes: direct property reads and forwarded arguments.
    // Nested modifier/action bindings are not substituted until those surfaces define their types.
    fun resolve(value: JsonElement, arguments: JsonObject, path: String): JsonElement {
      val binding =
        (value as? JsonObject)?.takeIf { it["type"] == JsonPrimitive("binding") } ?: return value
      val key = (binding["value"] as? JsonPrimitive)?.takeIf { it.isString }?.content
      val supplied = key?.let { arguments[it] }
      if (
        binding.keys != setOf("type", "value") ||
          supplied == null ||
          (supplied as? JsonObject)?.get("type") == JsonPrimitive("binding")
      ) {
        errors += "$path: missing or invalid argument ${key ?: "binding key"}"
        return value
      }
      return supplied
    }

    val expandedSizes = mutableMapOf<Pair<String, JsonObject>, Int>()
    val sizing = mutableSetOf<String>()

    /**
     * How many nodes [node] would emit for [id] under [arguments], capped just past
     * [MAX_EXPANDED_NODES].
     *
     * It follows [node]'s own reading of the tree: a placement's arguments are resolved against the
     * scope it sits in, and a loop's rows are read after its `data` binding is resolved, so a loop
     * whose rows arrive through a component argument is counted by the rows it will get. A cycle
     * counts as one node: [node] reports it as an error rather than expanding it.
     */
    fun expandedSize(id: String, arguments: JsonObject): Int {
      val key = id to arguments
      expandedSizes[key]?.let {
        return it
      }
      val raw = document.nodes[id] ?: return 0
      if (!sizing.add(id)) return 1
      try {
        val quiet = { value: JsonElement -> sizingResolve(value, arguments) }
        val placement = raw.component
        val inner: Long =
          when {
            placement != null -> {
              val componentKey = (placement["componentKey"] as? JsonPrimitive)?.content
              val root =
                ((componentKey?.let { document.components[it] } as? JsonObject)?.get("root")
                    as? JsonPrimitive)
                  ?.content
              val supplied =
                JsonObject(
                  (placement["arguments"] as? JsonObject).orEmpty().mapValues { quiet(it.value) },
                )
              root?.let { expandedSize(it, supplied).toLong() } ?: 0L
            }
            raw.componentId == "layout/for-each" -> {
              val data = raw.properties["data"]?.let(quiet) as? JsonObject
              val rows = (data?.get("values") as? JsonArray).orEmpty()
              val template = raw.slots["template"]?.singleOrNull()
              var total = 0L
              if (template != null) {
                // Stops at the cap: rows with distinct fields are each counted afresh, and past
                // the limit the answer is already known.
                for (row in rows) {
                  val fields = (row as? JsonObject)?.get("fields") as? JsonObject ?: continue
                  total += expandedSize(template, fields)
                  if (total > MAX_EXPANDED_NODES) break
                }
              }
              total
            }
            else -> raw.slots["children"].orEmpty().sumOf { expandedSize(it, arguments).toLong() }
          }
        return (1L + inner).coerceAtMost(MAX_EXPANDED_NODES + 1L).toInt().also {
          expandedSizes[key] = it
        }
      } finally {
        sizing.remove(id)
      }
    }

    /** [resolve] without recording an error: the emitter reports a bad binding when it meets it. */
    fun sizingResolve(value: JsonElement, arguments: JsonObject): JsonElement {
      val binding =
        (value as? JsonObject)?.takeIf { it["type"] == JsonPrimitive("binding") } ?: return value
      val key = (binding["value"] as? JsonPrimitive)?.takeIf { it.isString }?.content
      return key?.let { arguments[it] } ?: value
    }

    fun node(id: String, arguments: JsonObject): JsonObject? {
      require(++emittedNodes <= MAX_EXPANDED_NODES) {
        "nodes.$id: expanded document exceeds $MAX_EXPANDED_NODES nodes"
      }
      require(active.size < 128) { "nodes.$id: nesting exceeds 128 levels" }
      val raw = document.nodes[id] ?: return null // Already checked by validateReferences.
      if (!active.add(id)) {
        errors += "nodes.$id: cyclic child or component reference"
        return null
      }
      try {
        val path = "nodes.$id"
        val node =
          raw.copy(
            properties =
              JsonObject(
                raw.properties.mapValues { (name, value) ->
                  resolve(value, arguments, "$path.properties.$name")
                },
              ),
          )
        val placement = node.component
        if (placement != null) {
          if (
            node.componentId != "design/component-instance" ||
              node.properties.isNotEmpty() ||
              node.slots.isNotEmpty()
          )
            errors +=
              "$path.component: a placement requires design/component-instance with no properties or slots"
          placement.keys
            .filter { it !in setOf("componentKey", "arguments") }
            .forEach { errors += "$path.component.$it: placement field lowering is not available" }
          val declared = placement["arguments"]
          if (declared != null && declared !is JsonObject)
            errors += "$path.component.arguments: expected an argument dictionary"
          val supplied =
            JsonObject(
              (declared as? JsonObject).orEmpty().mapValues { (name, value) ->
                resolve(value, arguments, "$path.component.arguments.$name")
              },
            )
          val root = componentRoot(placement, "$path.component") ?: return null
          // The body's parent is the box written below, which has no axis for a weight.
          val body = within(null) { node(root, supplied) }
          return layout(
            node.copy(
              componentId = "layout/box",
              component = null,
              properties = JsonObject(emptyMap()),
              slots = emptyMap(),
            ),
            arguments,
            listOfNotNull(body),
          )
        }
        if (node.componentId == "layout/for-each") {
          node.properties.keys
            .filter { it !in setOf("data", "verticalSpacingDp") }
            .forEach { errors += "$path.properties.$it: loop property lowering is not available" }
          val template = node.slots["template"]?.singleOrNull()
          if (template == null || node.slots.keys != setOf("template")) {
            errors += "$path.slots: a loop requires exactly one template child"
            return null
          }
          val data = node.properties["data"] as? JsonObject
          val rows = data?.get("values") as? JsonArray
          if (
            data?.get("type") != JsonPrimitive("list") ||
              data.keys != setOf("type", "values") ||
              rows == null
          ) {
            errors += "$path.properties.data: expected an authored list of row objects"
            return null
          }
          require(rows.size <= 10_000) {
            "$path.properties.data: expanded document exceeds 10000 rows"
          }
          // The rows' parent is the column written below.
          val children =
            within("column") {
              rows.mapIndexedNotNull { index, row ->
                val record = row as? JsonObject
                val fields = record?.get("fields") as? JsonObject
                if (
                  record?.get("type") != JsonPrimitive("object") ||
                    record.keys != setOf("type", "fields") ||
                    fields == null
                ) {
                  errors +=
                    "$path.properties.data.values[$index]: expected a row object with fields"
                  null
                } else node(template, fields)
              }
            }
          return layout(
            node.copy(
              componentId = "layout/column",
              properties = JsonObject(node.properties - "data"),
              slots = emptyMap(),
            ),
            arguments,
            children,
          )
        }
        return layout(node, arguments)
      } finally {
        active.remove(id)
      }
    }

    fun layout(
      node: UiBuilderNode,
      arguments: JsonObject,
      expandedContents: List<JsonObject>? = null,
    ): JsonObject? {
      val path = "nodes.${node.id}"
      recipes[node.componentId]?.let {
        return recipe(node, it, arguments)
      }
      val type =
        when (node.componentId) {
          "layout/box" -> "box"
          "layout/row" -> "row"
          "layout/column" -> "column"
          "layout/collapsible-row" -> "collapsibleRow"
          "layout/collapsible-column" -> "collapsibleColumn"
          else -> {
            errors +=
              "$path.componentId: ${node.componentId} needs a declared Remote JSON lowering recipe"
            return null
          }
        }
      val axis =
        when (type) {
          "row",
          "collapsibleRow" -> "row"
          "column",
          "collapsibleColumn" -> "column"
          else -> null
        }
      val allowedProperties =
        setOf(SHOW_BY_STATE, WEIGHT) +
          when (axis) {
            "row" -> setOf("verticalAlignment", "horizontalSpacingDp")
            "column" -> setOf("horizontalAlignment", "verticalSpacingDp")
            else -> emptySet()
          }
      node.properties.keys
        .filter { it !in allowedProperties }
        .forEach { errors += "$path.properties.$it: property lowering is not available" }
      node.slots.keys
        .filter { it != "children" }
        .forEach { errors += "$path.slots.$it: unsupported slot" }
      stateSelectionIssue(node, document.stateVariables)?.let {
        errors += "$path.$SHOW_BY_STATE: $it"
        return null
      }
      val authoredChildren = node.slots["children"].orEmpty()
      if (authoredChildren.size != authoredChildren.toSet().size)
        errors += "$path.slots.children: duplicate child references"
      val children =
        if (expandedContents != null) emptyMap()
        else
          within(axis) {
            authoredChildren
              .mapNotNull { child -> node(child, arguments)?.let { child to it } }
              .toMap()
          }
      val selection = node.stateSelection()
      val contents =
        expandedContents
          ?: if (selection == null) children.values.toList()
          else selection(node, selection, children)
      val modifiers = authoredModifiers(node).toMutableList()
      val spacing = if (axis == "row") "horizontalSpacingDp" else "verticalSpacingDp"
      node.properties[spacing]?.let { value ->
        val literal = value as? JsonObject
        if (
          literal?.get("type") !in listOf(JsonPrimitive("int"), JsonPrimitive("float")) ||
            literal?.get("value") == null
        )
          errors += "$path.properties.$spacing: expected a numeric literal"
        modifiers += buildJsonObject {
          put(
            "spacedBy",
            number((value as? JsonObject)?.get("value"), "$path.properties.$spacing", 0.0) *
              density,
          )
        }
      }
      node.eventBindings.forEach { (event, value) ->
        if (event != "click")
          errors += "$path.eventBindings.$event: only click actions have a JSON mapping"
        else onClick(emptyList(), value, "$path.eventBindings.$event")?.let { modifiers += it }
      }
      return buildJsonObject {
        put("type", type)
        put(
          "horizontalAlignment",
          alignment(node, "horizontalAlignment", "start", setOf("start", "center", "end")),
        )
        put(
          "verticalAlignment",
          alignment(
            node,
            "verticalAlignment",
            if (axis == "row") "center" else "top",
            setOf("top", "center", "bottom"),
          ),
        )
        put("modifiers", JsonArray(modifiers))
        if (contents.isNotEmpty()) put("children", JsonArray(contents))
      }
    }

    fun <T> within(axis: String?, block: () -> T): T {
      axes.addLast(axis)
      try {
        return block()
      } finally {
        axes.removeLast()
      }
    }

    /** [node]'s ordered modifiers, then its `weight`, which is its share of the enclosing axis. */
    fun authoredModifiers(node: UiBuilderNode): List<JsonElement> {
      val path = "nodes.${node.id}"
      val lowered =
        node.modifiers.flatMapIndexed { index, value ->
          modifier(value as? JsonObject, "$path.modifiers[$index]")
        }
      val authored = node.properties[WEIGHT] ?: return lowered
      val weight = number((authored as? JsonObject)?.get("value"), "$path.properties.$WEIGHT", 1.0)
      if (weight <= 0) errors += "$path.properties.$WEIGHT: a weight must be greater than zero"
      val key =
        when (axes.lastOrNull()) {
          "row" -> "horizontalWeight"
          "column" -> "verticalWeight"
          else -> {
            errors += "$path.properties.$WEIGHT: a weight needs a row or column parent"
            return lowered
          }
        }
      return lowered + buildJsonObject { put(key, weight) }
    }

    /** [actions] as an `onClick` modifier; the authored ones keep their indexes in [path]. */
    fun onClick(writeBack: List<JsonObject>, actions: JsonElement?, path: String): JsonObject? =
      onClick(lowerActions(writeBack, actions, path).orEmpty())

    fun onClick(lowered: List<JsonObject>): JsonObject? =
      if (lowered.isEmpty()) null else buildJsonObject { put("onClick", JsonArray(lowered)) }

    /** [writeBack] then the authored [actions], lowered; null when [actions] is no list. */
    fun lowerActions(
      writeBack: List<JsonObject>,
      actions: JsonElement?,
      path: String,
    ): List<JsonObject>? {
      val authored = actions as? JsonArray
      if (actions != null && authored == null) {
        errors += "$path: expected an ordered action list"
        return null
      }
      return writeBack.mapNotNull { action(it, path) } +
        authored.orEmpty().mapIndexedNotNull { index, action ->
          action(action as? JsonObject, "$path[$index]")
        }
    }

    /**
     * [node] through its catalog [recipe]. Every authored property, slot and event must be one the
     * recipe reads: anything else is refused rather than dropped.
     */
    fun recipe(
      node: UiBuilderNode,
      recipe: RemoteJsonRecipeBook.Recipe,
      arguments: JsonObject,
    ): JsonObject? {
      val path = "nodes.${node.id}"
      val before = errors.size
      node.properties.keys
        .filter { it !in recipe.properties && it != WEIGHT }
        .forEach {
          errors += "$path.properties.$it: the ${node.componentId} recipe has no lowering for it"
        }
      node.slots
        .filter { (name, children) ->
          val slot = recipe.slots[name]
          children.isNotEmpty() && (slot == null || slot["empty"] == JsonPrimitive(true))
        }
        .forEach { (name, _) ->
          errors +=
            "$path.slots.$name: the ${node.componentId} recipe has no lowering for content here"
        }
      val events = recipeEvents(node, recipe, path)
      if (errors.size > before) return null
      var local: String
      do {
        local = "__rc_${expressionIndex++}"
      } while (stateKinds.keys.any { it.startsWith(local) })
      val scope = RecipeScope(node, recipe, path, local, arguments, emptyMap())
      // The recipe's own actions (a component's built-in tap) are expanded once its scope exists,
      // after the authored ones were lowered, so a book without them names everything as before.
      scope.events = events.mapValues { (event, authored) ->
        if (authored == null) return@mapValues null
        val own =
          (recipe.events[event]?.get("actions") as? JsonArray).orEmpty().flatMapIndexed {
            index,
            template ->
            val where = "$path.recipe.events.$event.actions[$index]"
            splice(template, scope, where).mapNotNull { expanded ->
              val action = expanded as? JsonObject
              if (action == null) {
                errors += "$where: expected an action object"
                null
              } else action(action, where)
            }
          }
        onClick(own + authored)
      }
      recipe.declare.forEachIndexed { index, template ->
        expand(template, scope, "$path.recipe.declare[$index]")?.let { declarations += it }
      }
      usesStateProfile = usesStateProfile || recipe.declare.isNotEmpty()
      return expand(recipe.body, scope, "$path.recipe") as? JsonObject
    }

    /**
     * Each recipe event's authored actions, led by its write back, lowered and keyed by the
     * recipe's name; null for a malformed list.
     */
    fun recipeEvents(
      node: UiBuilderNode,
      recipe: RemoteJsonRecipeBook.Recipe,
      path: String,
    ): Map<String, List<JsonObject>?> {
      val claimed = mutableSetOf<String>()
      val events =
        recipe.events.mapValues { (event, spec) ->
          val writes = (spec["writesBack"] as? JsonPrimitive)?.contentOrNull
          // A change event is still bound under `click` by older designs.
          val bound =
            if (writes != null) TwoWayStateBinding.eventFor(writes, node.eventBindings) else event
          claimed += bound
          val actions = node.eventBindings[bound]
          val writeBack =
            writes
              ?.let { TwoWayStateBinding.writeBackVariable(node.properties[it], actions) }
              ?.takeIf { variable ->
                val declaration = document.stateVariables[variable] as? JsonObject
                declaration?.isHostInput() == false && stateKinds[variable] == "bool"
              }
              ?.let { variable ->
                buildJsonObject {
                  put("type", "toggle")
                  put("variable", variable)
                }
              }
          lowerActions(listOfNotNull(writeBack), actions, "$path.eventBindings.$bound")
        }
      node.eventBindings.keys
        .filter { it !in claimed }
        .forEach {
          errors += "$path.eventBindings.$it: the ${node.componentId} recipe has no lowering for it"
        }
      return events
    }

    class RecipeScope(
      val node: UiBuilderNode,
      val recipe: RemoteJsonRecipeBook.Recipe,
      val path: String,
      val local: String,
      val arguments: JsonObject,
      var events: Map<String, JsonObject?>,
    ) {
      /** What each property the recipe's `states` maps reads: its state, or null for itself. */
      val bound = mutableMapOf<String, String?>()
    }

    fun expand(template: JsonElement, scope: RecipeScope, path: String): JsonElement? =
      when (template) {
        is JsonNull -> template
        is JsonPrimitive ->
          if (template.isString) JsonPrimitive(interpolate(template.content, scope, path))
          else template
        is JsonArray ->
          JsonArray(
            template.flatMapIndexed { index, item -> splice(item, scope, "$path[$index]") },
          )
        is JsonObject -> {
          val directive =
            template.keys
              .filter { it.startsWith("$") && it != "\$spread" }
              .singleOrNull()
              ?.takeIf { template.keys.all { key -> key == it || key in DIRECTIVE_ARGUMENTS } }
          if (directive != null) directive(template, scope, path)
          else
            buildJsonObject {
              template.forEach { (key, value) ->
                if (key == "\$spread") {
                  val spread = expand(value, scope, "$path.$key")
                  (spread as? JsonObject)?.forEach { (k, v) -> put(k, v) }
                } else expand(value, scope, "$path.$key")?.let { put(key, it) }
              }
            }
        }
      }

    /** One template array entry: a slot, the authored modifiers or an event expand to many. */
    fun splice(item: JsonElement, scope: RecipeScope, path: String): List<JsonElement> {
      val directive = (item as? JsonObject)?.entries?.singleOrNull()
      val node = scope.node
      return when (directive?.key) {
        "\$slot" -> {
          val name = directive.value.jsonPrimitive.content
          val slot = scope.recipe.slots[name] ?: JsonObject(emptyMap())
          val context =
            (slot["context"] as? JsonObject).orEmpty().mapNotNull { (key, value) ->
              expand(value, scope, "$path.context.$key")?.let { key to it }
            }
          contexts.addLast(context.toMap())
          try {
            within((slot["axis"] as? JsonPrimitive)?.contentOrNull) {
              node.slots[name].orEmpty().mapNotNull { child -> node(child, scope.arguments) }
            }
          } finally {
            contexts.removeLast()
          }
        }
        "\$modifiers" -> authoredModifiers(node)
        "\$event" -> listOfNotNull(scope.events[directive.value.jsonPrimitive.content])
        else -> listOfNotNull(expand(item, scope, path))
      }
    }

    fun directive(template: JsonObject, scope: RecipeScope, path: String): JsonElement? {
      val (key, argument) = template.entries.first { it.key.startsWith("$") }
      val name = (argument as? JsonPrimitive)?.contentOrNull
      val node = scope.node
      val property = name?.let { node.properties[it] }
      val where = "nodes.${node.id}.properties.$name"
      return when (key) {
        "\$dp" -> {
          val value = argument as? JsonPrimitive
          if (value?.isString == true) {
            val expression = interpolate(value.content, scope, path)
            JsonPrimitive(if (density == 1.0) expression else "($expression) * $density")
          } else JsonPrimitive((value?.doubleOrNull ?: 0.0) * density)
        }
        "\$text" -> {
          bound(scope, name, path) { default(template, scope, path) }
            ?.let {
              return JsonPrimitive("@$it")
            }
          if (property == null && "default" in template) return default(template, scope, path)
          val text = recipeText(property, where) ?: return null
          JsonPrimitive(text)
        }
        "\$int" -> {
          if (property == null) return default(template, scope, path)
          val literal =
            (property as? JsonObject)?.takeIf {
              it["type"] == JsonPrimitive("int") || it["type"] == JsonPrimitive("float")
            }
          val number = (literal?.get("value") as? JsonPrimitive)?.takeUnless { it.isString }
          // A float that holds a whole number is read as one: designs store some counts as 1.0.
          val value =
            number?.intOrNull
              ?: number?.doubleOrNull?.takeIf { it % 1.0 == 0.0 && it in INT_RANGE }?.toInt()
          if (value == null) errors += "$where: expected an integer literal"
          value?.let(::JsonPrimitive)
        }
        "\$number" -> number(template, scope, path, name, where)
        "\$color" -> color(template, scope, path, property, where)
        "\$fraction" -> {
          bound(scope, name, path) { default(template, scope, path) }
            ?.let {
              return JsonPrimitive("@$it")
            }
          if (property == null && "default" in template) return default(template, scope, path)
          when (val read = fraction(property, where)) {
            null -> null
            is Int -> JsonPrimitive(read)
            else -> JsonPrimitive("@$read")
          }
        }
        "\$context" ->
          contexts.reversed().firstNotNullOfOrNull { it[name] } ?: default(template, scope, path)
        "\$switch" -> {
          val cases = template["cases"] as? JsonObject ?: JsonObject(emptyMap())
          val literal = (property as? JsonObject)?.get("value") as? JsonPrimitive
          val type = ((property as? JsonObject)?.get("type") as? JsonPrimitive)?.contentOrNull
          val case =
            when {
              property == null -> (template["default"] as? JsonPrimitive)?.contentOrNull
              literal == null || literal is JsonNull -> null
              // A choice is an enum, or a string where the component's parameter is a String.
              (type == "enum" || type == "string") && literal.isString -> literal.content
              type == "bool" && !literal.isString && literal.booleanOrNull != null ->
                literal.content
              else -> null
            }
          if (property != null && case == null) {
            errors += "$where: expected an enum, string or Boolean literal"
            return null
          }
          val chosen = case?.let { cases[it] } ?: template["else"]
          when {
            chosen == null -> {
              errors +=
                "$where: the ${node.componentId} recipe has no evidence for '$case' " +
                  "(it has ${cases.keys.joinToString()})"
              null
            }
            // A null case writes nothing: the key is left out, the array entry dropped.
            chosen is JsonNull -> null
            else -> expand(chosen, scope, "$path.cases.$case")
          }
        }
        else -> {
          errors += "$path: unknown recipe directive $key"
          null
        }
      }
    }

    fun default(template: JsonObject, scope: RecipeScope, path: String): JsonElement? =
      template["default"]?.let { expand(it, scope, "$path.default") }

    /**
     * The named state the recipe's `states` maps [property] to, or null when it maps it to none or
     * a property its name reads (`{{string:entityId}}`) is unset or blank. The state is declared
     * once, under that name verbatim as a document's own state is, with the property's literal (or
     * the reading directive's [default]) as its initial value, unless the document or an earlier
     * instance declares it. This is how a component bound by an entity id
     * (`HaCardStatusChip(entityId = …)`) reads `<entityId>.is_on`.
     */
    fun bound(
      scope: RecipeScope,
      property: String?,
      path: String,
      default: () -> JsonElement?,
    ): String? {
      property ?: return null
      if (property in scope.bound) return scope.bound[property]
      val pattern = scope.recipe.states[property] ?: return null
      val where = "nodes.${scope.node.id}.properties.$property"
      val statePath = "${scope.path}.recipe.states.$property"
      val blank =
        placeholder.findAll(pattern).any { match ->
          val (reads, read) = match.destructured
          val value = scope.node.properties[read] as? JsonObject
          reads in setOf("string", "json") &&
            (value == null ||
              value["type"] == JsonPrimitive("string") &&
                (value["value"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.isBlank() ==
                  true)
        }
      val name =
        if (blank) null
        else
          interpolate(pattern, scope, statePath).let { name ->
            val authored = scope.node.properties[property]
            val kind =
              when (scope.recipe.properties[property]) {
                "string" -> "string"
                "bool" -> "bool"
                "int",
                "float" -> "float"
                else -> null
              }
            when {
              !STATE_NAME.matches(name) -> {
                errors += "$statePath: '$name' is not a state name"
                null
              }
              kind == null -> {
                errors += "$statePath: only a string, bool, int or float property follows a state"
                null
              }
              TwoWayStateBinding.boundVariable(authored) != null -> {
                errors += "$where: the recipe binds this to $name; leave it a literal"
                null
              }
              stateKinds[name] != null -> {
                if (stateKinds[name] != kind)
                  errors += "$where: $name is ${stateKinds[name]} state, not $kind"
                name.takeIf { stateKinds[it] == kind }
              }
              else -> {
                val literal =
                  ((authored as? JsonObject)?.get("value")
                    ?: if (authored == null) default() else null)
                    as? JsonPrimitive
                val initial =
                  when (kind) {
                    "bool" ->
                      literal
                        ?.takeUnless { it.isString }
                        ?.let { value ->
                          value.booleanOrNull?.let(::JsonPrimitive)
                            ?: value.intOrNull
                              ?.takeIf { it == 0 || it == 1 }
                              ?.let { JsonPrimitive(it == 1) }
                        }
                    "float" ->
                      literal?.takeUnless { it.isString }?.doubleOrNull?.let(::JsonPrimitive)
                    else -> literal?.takeIf { it.isString }
                  }
                if (initial == null) {
                  errors += "$where: expected a $kind literal as the initial value of $name"
                  null
                } else {
                  declare(
                    name,
                    buildJsonObject {
                      put("valueType", kind)
                      put("initialValue", initial)
                    },
                  )
                  name.takeIf { stateKinds[it] == kind }
                }
              }
            }
          }
      scope.bound[property] = name
      return name
    }

    /**
     * `$number`: a number property (`int` or `float`) as written, or in pixels with `"unit": "dp"`;
     * a `@state` reference for a read of number state, or for the state `states` maps it to.
     */
    fun number(
      template: JsonObject,
      scope: RecipeScope,
      path: String,
      name: String?,
      where: String,
    ): JsonElement? {
      val property = name?.let { scope.node.properties[it] }
      val unit = (template["unit"] as? JsonPrimitive)?.contentOrNull
      if (template["unit"] != null && unit != "dp") {
        errors += "$path.unit: expected \"dp\""
        return null
      }
      fun scaled(reference: String) =
        JsonPrimitive(
          if (unit == null || density == 1.0) "@$reference"
          else "(${numberOperand(reference)}) * $density",
        )
      // A state holds the property's own value: a default in pixels starts it in dp.
      bound(scope, name, path) {
          (default(template, scope, path) as? JsonPrimitive)
            ?.takeUnless { it.isString }
            ?.doubleOrNull
            ?.let { JsonPrimitive(if (unit == null) it else it / density) }
        }
        ?.let {
          return scaled(it)
        }
      if (property == null) return default(template, scope, path)
      TwoWayStateBinding.boundVariable(property)?.let { variable ->
        if (stateKinds[variable] in setOf("float", "int")) return scaled(variable)
        errors += "$where: a number reads declared int or float state"
        return null
      }
      val value = property as? JsonObject
      val literal = (value?.get("value") as? JsonPrimitive)?.takeUnless { it.isString }
      if (
        value?.get("type") !in listOf(JsonPrimitive("int"), JsonPrimitive("float")) ||
          literal?.doubleOrNull?.isFinite() != true
      ) {
        errors += "$where: expected a number literal or a number state read"
        return null
      }
      return if (unit == null) literal else JsonPrimitive(literal.double * density)
    }

    /**
     * `$color`: a colour property, `#RRGGBB` or `#AARRGGBB` held as a `string` or `color` literal.
     * With `"as": "reference"` it is declared as a colour resource and read as `@colors.<name>`,
     * which is what a `colorTween` takes.
     */
    fun color(
      template: JsonObject,
      scope: RecipeScope,
      path: String,
      property: JsonElement?,
      where: String,
    ): JsonElement? {
      val form = (template["as"] as? JsonPrimitive)?.contentOrNull
      if (template["as"] != null && form != "reference") {
        errors += "$path.as: expected \"reference\""
        return null
      }
      if (property == null) return default(template, scope, path)
      val value = property as? JsonObject
      val literal = (value?.get("value") as? JsonPrimitive)?.takeIf { it.isString }?.content
      if (
        value?.get("type") !in listOf(JsonPrimitive("string"), JsonPrimitive("color")) ||
          literal == null ||
          !COLOR_LITERAL.matches(literal)
      ) {
        errors +=
          "$where: expected a #RRGGBB or #AARRGGBB literal; resolve a theme colour or a binding " +
            "before JSON export"
        return null
      }
      if (form == null) return JsonPrimitive(literal)
      val resource = "${scope.local}_${(template.getValue("\$color") as JsonPrimitive).content}"
      colors[resource] = JsonPrimitive(literal)
      return JsonPrimitive("@colors.$resource")
    }

    /**
     * A Boolean property: `1`/`0` for a literal, or the state name a `bool` read reads. The state
     * is an integer 0/1 resource ([declare]).
     */
    fun fraction(property: JsonElement?, where: String): Any? {
      val value = property as? JsonObject
      if (value?.get("type") == JsonPrimitive("bool")) {
        val literal = (value["value"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
        if (literal != null) return if (literal) 1 else 0
      }
      val variable = TwoWayStateBinding.boundVariable(value)
      if (variable != null && stateKinds[variable] == "bool") return variable
      errors += "$where: expected a Boolean literal or a declared bool state"
      return null
    }

    /** A string property as text: a literal, or a `@state` reference to declared string state. */
    fun recipeText(property: JsonElement?, where: String): String? {
      val value = property as? JsonObject
      val variable = TwoWayStateBinding.boundVariable(value)
      if (variable != null) {
        if (stateKinds[variable] == "string") return "@$variable"
        errors += "$where: text reads declared string state"
        return null
      }
      val literal = (value?.get("value") as? JsonPrimitive)?.takeIf { it.isString }
      if (value?.get("type") != JsonPrimitive("string") || literal == null) {
        errors += "$where: expected a string literal or a string state read"
        return null
      }
      val text = literal.content
      if (!text.startsWith("@") && !text.startsWith("$")) return text
      // The parser reads a leading @ or $ as a reference: intern the literal, as actions do.
      return "@${internText(literal)}"
    }

    /** [literal] as an immutable string variable, so the parser cannot read it as a reference. */
    fun internText(literal: JsonPrimitive): String {
      var name: String
      do {
        name = "__rc_text_${expressionIndex++}"
      } while (name in stateKinds)
      textLiterals += buildJsonObject {
        put("type", "variable")
        put("vtype", "string")
        put("name", name)
        put("value", literal)
      }
      return name
    }

    val placeholder =
      Regex("\\{\\{(color|local|fraction|string|json|number):([A-Za-z0-9_]+)(?:\\|([^}]*))?}}")

    fun interpolate(text: String, scope: RecipeScope, path: String): String =
      placeholder.replace(text) { match ->
        val (kind, name, fallback) = match.destructured
        val hasFallback = match.groups[3] != null
        val property = scope.node.properties[name]
        val where = "nodes.${scope.node.id}.properties.$name"
        when (kind) {
          "color" -> {
            val color = recipes.colors[name]
            if (color == null) {
              errors += "$path: the recipe book declares no colour $name"
              ""
            } else {
              colors[color.name] = JsonPrimitive(color.value)
              color.name
            }
          }
          "local" -> "${scope.local}_$name"
          "string",
          "json" -> {
            val literal =
              ((property as? JsonObject)?.get("value") as? JsonPrimitive)?.takeIf {
                property["type"] in listOf(JsonPrimitive("string"), JsonPrimitive("enum")) &&
                  it.isString
              }
            val value =
              when {
                property == null && hasFallback -> fallback
                literal == null -> {
                  errors += "$where: expected a string literal"
                  ""
                }
                else -> literal.content
              }
            if (kind == "json")
              JsonPrimitive(value).toString().let { it.substring(1, it.length - 1) }
            else value
          }
          "number" -> {
            val variable =
              bound(scope, name, path) {
                fallback.takeIf { hasFallback }?.toDoubleOrNull()?.let(::JsonPrimitive)
              } ?: TwoWayStateBinding.boundVariable(property)
            val literal =
              ((property as? JsonObject)?.get("value") as? JsonPrimitive)?.takeUnless {
                it.isString
              }
            when {
              // A state the recipe maps the property to wins over the unset property's fallback:
              // the fallback is only its initial value.
              variable != null && stateKinds[variable] in setOf("float", "int") ->
                numberOperand(variable)
              property == null && hasFallback -> fallback
              literal?.doubleOrNull?.isFinite() == true &&
                property["type"] in listOf(JsonPrimitive("int"), JsonPrimitive("float")) ->
                literal.content
              else -> {
                errors += "$where: expected a number literal or a number state read"
                "0"
              }
            }
          }
          else -> {
            val state =
              bound(scope, name, path) {
                fallback.takeIf { hasFallback }?.toIntOrNull()?.let(::JsonPrimitive)
              }
            when {
              state != null -> "ifElse(0, 1, ${operand(state)})"
              property == null && hasFallback -> fallback
              else ->
                when (val read = fraction(property, where)) {
                  null -> "0"
                  is Int -> read.toString()
                  else -> "ifElse(0, 1, ${operand(read as String)})"
                }
            }
          }
        }
      }

    fun alignment(node: UiBuilderNode, key: String, default: String, allowed: Set<String>): String {
      val property = node.properties[key] ?: return default
      val value = (property as? JsonObject)?.get("value") as? JsonPrimitive
      if (value?.isString != true || value.content !in allowed) {
        errors += "nodes.${node.id}.properties.$key: expected ${allowed.joinToString()}"
        return default
      }
      return value.content
    }

    fun selection(
      node: UiBuilderNode,
      selection: StateSelection,
      children: Map<String, JsonObject>,
    ): List<JsonObject> {
      val selector = selection.selector
      val variable = selector["variable"]?.jsonPrimitive?.contentOrNull
      val kind =
        if (selector["type"] == JsonPrimitive("state")) stateKinds[variable]
        else selector["type"]?.jsonPrimitive?.contentOrNull
      val path = "nodes.${node.id}.$SHOW_BY_STATE"
      if (kind !in setOf("int", "bool", "float")) {
        errors += "$path: exact $kind selection needs a supported JSON expression mapping"
        return emptyList()
      }
      fun integer(value: JsonPrimitive): Int =
        if (kind == "bool") {
          if (value.boolean) 1 else 0
        } else value.int
      val reference =
        if (variable != null) "@$variable"
        else if (kind == "float") selector["value"]!!.jsonPrimitive.float.toString()
        else integer(selector["value"]!!.jsonPrimitive).toString()
      val result = mutableListOf<JsonObject>()
      fun expression(value: String): String {
        usesIntegerProfile = true
        var name: String
        do {
          name = "__rc_${expressionIndex++}"
        } while (name in stateKinds)
        result += buildJsonObject {
          put("type", "integerExpression")
          put("name", name)
          put("value", value)
        }
        return "@$name"
      }
      // Quotient/remainder halves preserve all Int bits and avoid abs(Int.MIN_VALUE) overflow.
      val low = if (kind != "float") expression("$reference % 65536") else ""
      val high = if (kind != "float") expression("$reference / 65536") else ""
      val ordered = node.slots["children"].orEmpty().filter { it in selection.cases }
      var ordinal = ordered.size.toString()
      ordered.withIndex().reversed().forEach { (index, child) ->
        val match =
          if (kind == "float") {
            usesStateProfile = true
            var name: String
            do {
              name = "__rc_${expressionIndex++}"
            } while (name in stateKinds)
            result += buildJsonObject {
              put("type", "floatEquals")
              put("name", name)
              put(
                "left",
                if (variable != null) JsonPrimitive(reference)
                else JsonPrimitive(reference.toFloat()),
              )
              put("right", selection.cases.getValue(child).float)
            }
            "@$name"
          } else {
            val value = integer(selection.cases.getValue(child))
            val lowMatch = expression("1 - min(1, abs($low - (${value % 65536})))")
            val highMatch = expression("1 - min(1, abs($high - (${value / 65536})))")
            expression("$lowMatch * $highMatch")
          }
        ordinal = expression("$match * $index + (1 - $match) * $ordinal")
      }
      result += buildJsonObject {
        put("type", "stateLayout")
        put("indexId", ordinal)
        putJsonArray("children") {
          ordered.forEach { child -> children[child]?.let { add(it) } }
          add(
            selection.fallback?.let(children::get)
              ?: buildJsonObject {
                put("type", "box")
                put("horizontalAlignment", "start")
                put("verticalAlignment", "top")
              },
          )
        }
      }
      return result
    }

    /**
     * Number state as a float-expression operand. The expression tokenizer reads a dotted name but
     * ends one at a domain's `:`, so a qualified name is read through a float `variable` declared
     * as `@name`: the parser binds that alias to the state's own id, so it follows the state. An
     * integer state is read through [operand]'s integer alias.
     */
    fun numberOperand(variable: String): String {
      if (':' !in variable) return "@$variable"
      if (stateKinds[variable] == "int") return operand(variable)
      val alias =
        aliases.getOrPut(variable) {
          var name: String
          do {
            name = "__rc_${expressionIndex++}"
          } while (name in stateKinds)
          buildJsonObject {
            put("type", "variable")
            put("vtype", "float")
            put("name", name)
            put("value", "@$variable")
          }
        }
      return "@${alias["name"]!!.jsonPrimitive.content}"
    }

    /**
     * An integer state as an action-expression operand. Those expressions go to the stock parser,
     * whose tokenizer ends a name at `:` or reads `.` as part of a number, so a qualified name is
     * read through an integer-expression alias of the same value.
     */
    fun operand(variable: String): String {
      if (IDENTIFIER.matches(variable)) return "@$variable"
      val alias =
        aliases.getOrPut(variable) {
          usesIntegerProfile = true
          var name: String
          do {
            name = "__rc_${expressionIndex++}"
          } while (name in stateKinds)
          buildJsonObject {
            put("type", "integerExpression")
            put("name", name)
            put("value", "@$variable")
          }
        }
      return "@${alias["name"]!!.jsonPrimitive.content}"
    }

    fun action(action: JsonObject?, path: String): JsonObject? {
      if (action != null && HostActions.isHostAction(action)) return hostAction(action, path)
      val variable = action?.get("variable")?.jsonPrimitive?.contentOrNull
      val kind = stateKinds[variable]
      if (variable == null || kind == null) {
        errors += "$path.variable: state is not declared"
        return null
      }
      val type = action["type"]?.jsonPrimitive?.contentOrNull
      val value = action["value"] as? JsonPrimitive
      if (type == "toggle" && kind == "bool")
        return buildJsonObject {
          put("type", "valueIntegerExpressionChange")
          put("target", "@$variable")
          put("expression", "1 - ${operand(variable)}")
        }
      // An integer counts in the same expression vocabulary as `toggle`'s `1 - @v`. A negative step
      // is written as a subtraction rather than relying on a unary minus in the expression.
      if (type == "increment") {
        val step =
          (action["amount"] as? JsonPrimitive ?: JsonPrimitive(1)).takeUnless { it.isString }
        val whole = step?.intOrNull
        if (kind != "int" || whole == null) {
          errors += "$path: increment needs a declared int and a whole amount"
          return null
        }
        return buildJsonObject {
          put("type", "valueIntegerExpressionChange")
          put("target", "@$variable")
          put(
            "expression",
            if (whole < 0) "${operand(variable)} - ${-whole.toLong()}"
            else "${operand(variable)} + $whole",
          )
        }
      }
      if (type !in setOf("set", "select") || !matches(value, kind)) {
        errors += "$path: $type needs a non-null $kind literal"
        return null
      }
      if (kind == "string") {
        // Stock string actions interpret @/$ prefixes as references. Intern a separate immutable
        // literal, then reference its ID, so every authored String remains a literal assignment.
        val name = internText(value!!)
        return buildJsonObject {
          put("type", "valueStringChange")
          put("target", "@$variable")
          put("value", "@$name")
        }
      }
      return buildJsonObject {
        put(
          "type",
          when (kind) {
            "int",
            "bool" -> "valueIntegerChange"
            else -> "valueFloatChange"
          },
        )
        put("target", "@$variable")
        put(
          "value",
          when (kind) {
            "bool" -> JsonPrimitive(if (value!!.boolean) 1 else 0)
            else -> value!!
          },
        )
      }
    }

    /**
     * A host action as the stock parser reads one: `{"type": "hostAction", "name": …, "value": …}`
     * is `HostAction(name, STRING_TYPE, textId)`, and without a value `HostAction(name)`, the
     * operations `hostAction(name.rs, value.rs)` and `hostAction(name.rs)` write. The parser reads
     * the value as text only, so a number is refused rather than sent as its digits.
     */
    fun hostAction(action: JsonObject, path: String): JsonObject? {
      HostActions.issue(action)?.let {
        errors += "$path: $it"
        return null
      }
      action.keys
        .filter { it !in setOf("type", "name", "value") }
        .forEach { errors += "$path.$it: host action field lowering is not available" }
      val name = HostActions.name(action)!!
      return when (val value = HostActions.value(action)) {
        null -> HostActions.encode(name)
        is HostActions.Value.Text ->
          buildJsonObject {
            put("type", HostActions.TYPE)
            put("name", name)
            // The parser reads a leading @ or $ as a reference: intern the literal.
            put(
              "value",
              if (value.value.startsWith("@") || value.value.startsWith("$"))
                "@${internText(JsonPrimitive(value.value))}"
              else value.value,
            )
          }
        else -> {
          errors +=
            "$path.value: the authoring JSON parser sends a host action's value as text only; " +
              "send \"${value.json.content}\" or use the Remote Kotlin export"
          null
        }
      }
    }

    fun modifier(modifier: JsonObject?, path: String): List<JsonElement> {
      val type = modifier?.get("type")?.jsonPrimitive?.contentOrNull
      val fields =
        when (type) {
          "fillMaxSize",
          "fillMaxWidth",
          "fillMaxHeight" -> setOf("fraction")
          "width",
          "height" -> setOf("${type}Dp")
          "size" -> setOf("widthDp", "heightDp")
          "padding" -> setOf("startDp", "topDp", "endDp", "bottomDp")
          "background" -> setOf("color")
          "alpha" -> setOf("alpha")
          else -> emptySet()
        }
      modifier
        ?.entries
        ?.filter { it.key != "type" && it.key !in fields && it.value !is JsonNull }
        ?.forEach { errors += "$path.${it.key}: modifier field lowering is not available" }
      fun pixels(key: String, default: Double = 0.0): Double {
        if (type != "padding" && modifier?.get(key) == null)
          errors += "$path.$key: dimension is required"
        val value = number(modifier?.get(key), "$path.$key", default) * density
        if (value < 0) errors += "$path.$key: dimension must be non-negative"
        return value
      }
      fun single(key: String, value: JsonElement) = listOf(buildJsonObject { put(key, value) })
      return when (type) {
        "fillMaxSize",
        "fillMaxWidth",
        "fillMaxHeight" -> {
          val fraction = number(modifier?.get("fraction"), "$path.fraction", 1.0)
          if (fraction !in 0.0..1.0) errors += "$path.fraction: expected a value in 0..1"
          single(type, JsonPrimitive(fraction))
        }
        "width",
        "height" -> single(type, JsonPrimitive(pixels("${type}Dp")))
        "size" ->
          listOf(
            buildJsonObject { put("width", pixels("widthDp")) },
            buildJsonObject { put("height", pixels("heightDp")) },
          )
        "padding" ->
          single(
            "padding",
            buildJsonObject {
              listOf("start", "top", "end", "bottom").forEach { put(it, pixels("${it}Dp")) }
            },
          )
        "background" -> {
          val authored = modifier?.get("color")
          if (authored is JsonObject && authored["type"] != JsonPrimitive("color")) {
            errors += "$path.color: catalog tokens must be resolved before JSON export"
          }
          val color =
            (authored as? JsonObject)?.get("value") as? JsonPrimitive ?: authored as? JsonPrimitive
          if (
            color?.isString == true &&
              Regex("#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?").matches(color.content)
          )
            single(type, color)
          else {
            errors += "$path.color: resolve the catalog color to #RRGGBB or #AARRGGBB"
            emptyList()
          }
        }
        "alpha" ->
          single(
            "graphicsLayer",
            buildJsonObject { put("alpha", number(modifier?.get("alpha"), "$path.alpha", 1.0)) },
          )
        else -> {
          errors += "$path: modifier $type has no JSON mapping"
          emptyList()
        }
      }
    }

    fun number(value: JsonElement?, path: String, default: Double): Double {
      if (value == null) return default
      val number = (value as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull
      if (number == null || !number.isFinite()) {
        errors += "$path: expected a finite number"
        return default
      }
      return number
    }

    fun matches(value: JsonPrimitive?, kind: String?): Boolean =
      value != null &&
        value !is JsonNull &&
        when (kind) {
          "int" -> !value.isString && value.intOrNull != null
          "float" -> !value.isString && value.floatOrNull?.isFinite() == true
          "bool" -> !value.isString && value.booleanOrNull != null
          "string" -> value.isString
          else -> false
        }
  }
}
