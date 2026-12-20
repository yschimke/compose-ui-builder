package ee.schimke.composeai.uibuilder.export

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * A watch face design to Remote Compose, directly: the design's `wff/…` nodes (and the `rc/…` nodes
 * of the `rc-watchface` superset catalog) become calls to the composables of
 * `ee.schimke.watchface:watchface-remote`. No WFF XML is written or parsed on the way, so a design
 * that WFF cannot express (one with an `rc/…` component) exports here and only here.
 *
 * The mapping is the one `RemoteWatchFaceTree` (watchface-remote) applies at run time; this writes
 * it out as source a developer owns. `wff/…` nodes are WFF's own vocabulary; an `rc/…` node is
 * written from the call its catalog publishes ([Options.calls], [RemoteComponentCall]), so this
 * exporter knows no Remote-Compose-only component and a new one needs no change here.
 * Deterministic, and total: what Remote Compose draws differently from a watch's WFF runtime (a
 * bitmap hand, complication data, a gyro, a custom transform expression) is listed in
 * [Result.Emitted.notes] and marked in a comment at the call, never dropped silently.
 *
 * Colours written `[CONFIGURATION.<id>.<n>]` take colour `n` of the configuration's default option,
 * and a configuration-driven container writes its default branch: Remote Compose has no user
 * configuration, so the face is exported as its author left the editor's pickers.
 */
object WatchFaceRemoteComposeExporter {
  /** The catalogs whose designs this exports: WFF's own and its Remote Compose superset. */
  val CATALOG_SYSTEM_IDS: Set<String> =
    setOf(WatchFaceXmlExporter.CATALOG_SYSTEM_ID, "rc-watchface")

  /** The prefix of the components only Remote Compose can draw. */
  const val REMOTE_ONLY_PREFIX = "rc/"

  /** A face's layout states (watchface-tools' `docs/design/adaptive-layout.md`). */
  const val LAYOUT_STATES = "rc/layout-states"

  /** Where its parent group is in one layout state. */
  const val STATE_VARIANT = "rc/state-variant"

  /** The bottom-inset state's id, as an `rc/state-variant` names it. */
  const val INSET_BOTTOM = "inset.bottom"

  /** The editing session's state id: on while a watch face editor is open on the face. */
  const val EDITING = "editing"

  /** The state id of the face's user-style setting [index] while the editor is on it. */
  fun editingSettingId(index: Int): String = "editing.setting.$index"

  /** The setting index of an [editingSettingId], or null for another id. */
  internal fun editingSetting(id: String): Int? =
    Regex("""editing\.setting\.(\d+)""").matchEntire(id)?.groupValues?.get(1)?.toIntOrNull()

  /** How a complication slot's editing highlight is drawn: read by watchface-remote's player. */
  const val EDIT_HIGHLIGHT = "rc/edit-highlight"

  /** A complication slot that grows into a card while the host expands it. */
  const val EXPANDABLE_SLOT = "rc/expandable-slot"

  /** The expanded state's id for complication slot [slot]. */
  fun expandedId(slot: Int): String = "complication.$slot.expanded"

  /** The slot of an [expandedId], or null for another id. */
  internal fun expandedSlot(id: String): Int? =
    Regex("""complication\.(\d+)\.expanded""").matchEntire(id)?.groupValues?.get(1)?.toIntOrNull()

  /** The watchface-remote package the generated code imports. */
  const val LIBRARY_PACKAGE = "ee.schimke.watchface.remote"

  data class Options(
    val packageName: String = "com.example.watchface",
    /** The generated composable's name; derived from the design's title when null. */
    val functionName: String? = null,
    /**
     * How each `rc/…` component is called, as its catalog publishes it ([RemoteComponentCall.from]
     * over the catalog's `remoteComposeSource` policy). A component with no call is named in a note
     * and skipped: this exporter knows no `rc/…` component itself.
     */
    val calls: Map<String, RemoteComponentCall> = emptyMap(),
  )

  sealed interface Result {
    /**
     * [remoteOnly] is true when the design uses an `rc/…` component, so this is the only export
     * that can carry it. [notes] name what plays differently from a watch's WFF runtime.
     */
    data class Emitted(
      val fileName: String,
      val source: String,
      val remoteOnly: Boolean,
      val notes: List<String>,
    ) : Result

    data class Refused(val reasons: List<String>) : Result
  }

  fun export(document: UiBuilderDocument, options: Options = Options()): Result {
    val system = (document.catalogPin["systemId"] as? JsonPrimitive)?.contentOrNull
    if (system != null && system !in CATALOG_SYSTEM_IDS) {
      return Result.Refused(listOf("catalogPin.systemId: `$system` is not a watch face catalog"))
    }
    val root = document.roots.singleOrNull()?.let(document.nodes::get)
    if (root == null || root.componentId != WatchFaceXmlExporter.SCENE) {
      return Result.Refused(
        listOf("roots: a watch face has one ${WatchFaceXmlExporter.SCENE} root"),
      )
    }
    val name = options.functionName ?: functionName(document.title)
    val writer = Writer(document, Configurations.from(document, root), options.calls)
    val body = writer.scene(root)
    // Before the imports are written: it imports WatchFaceAdaptive.
    val adaptive = writer.adaptive(root)
    val source = buildString {
      appendLine(
        "// Generated by compose-ui-builder from the design \"${document.title}\" (${document.id}).",
      )
      appendLine(
        "// Remote Compose, written directly from the design; no Watch Face Format XML involved.",
      )
      appendLine("package ${options.packageName}")
      appendLine()
      appendLine("import androidx.compose.runtime.Composable")
      appendLine("import ee.schimke.composeai.rccreation.compose.layout.RemoteComposable")
      for (symbol in writer.imports.sorted()) appendLine("import $symbol")
      appendLine()
      appendLine("@Composable")
      appendLine("@RemoteComposable")
      appendLine("fun $name() {")
      append(body)
      appendLine("}")
      adaptive?.let { adaptive ->
        appendLine()
        appendLine(
          "/** What [$name] tells its host (`adaptive.json`): `${name}Adaptive.toJson()`. */",
        )
        appendLine("val ${name}Adaptive: WatchFaceAdaptive =")
        appendLine("  $adaptive")
      }
    }
    return Result.Emitted("$name.kt", source, writer.remoteOnly, writer.notes.toList())
  }

  /**
   * The branches the source export draws for [document] with root [scene]: a condition's default
   * branch (else its first comparison) and a scene configuration's default option (else its first),
   * as [export] chooses them.
   */
  internal class Branches(private val document: UiBuilderDocument, scene: UiBuilderNode) {
    private val configurations = Configurations.from(document, scene)

    private fun children(node: UiBuilderNode, slot: String? = null): List<UiBuilderNode> =
      (if (slot != null) node.slots[slot].orEmpty() else node.slots.values.flatten()).mapNotNull(
        document.nodes::get,
      )

    private fun id(node: UiBuilderNode): String? =
      WatchFaceXmlExporter.Props(node, mutableListOf()).text("id")

    /** The nodes drawn for [node], or null when [node] is not a branching node. */
    fun drawn(node: UiBuilderNode): List<UiBuilderNode>? =
      when (node.componentId) {
        WatchFaceXmlExporter.SCENE_BOOLEAN_CONFIGURATION,
        WatchFaceXmlExporter.SCENE_LIST_CONFIGURATION -> {
          val options = children(node, "options")
          val default = id(node)?.let(configurations::default)
          val chosen =
            if (default != null) options.firstOrNull { id(it) == default }
            else options.firstOrNull()
          chosen?.let { children(it, "content") }.orEmpty()
        }
        WatchFaceXmlExporter.CONDITION -> {
          val branch =
            children(node).firstOrNull { it.componentId == WatchFaceXmlExporter.DEFAULT }
              ?: children(node).firstOrNull { it.componentId == WatchFaceXmlExporter.COMPARE }
          branch?.let { children(it, "content") }.orEmpty()
        }
        else -> null
      }
  }

  internal fun functionName(title: String): String {
    val words = title.split(Regex("[^A-Za-z0-9]+")).filter { it.isNotEmpty() }
    val joined = words.joinToString("") { it.replaceFirstChar(Char::uppercaseChar) }
    return when {
      joined.isEmpty() -> "WatchFace"
      joined.first().isDigit() -> "WatchFace$joined"
      else -> joined
    }
  }

  private class Configurations(
    private val colors: Map<String, List<String>>,
    private val defaults: Map<String, String>,
  ) {
    fun color(id: String, index: Int): String? = colors[id]?.getOrNull(index)

    fun default(id: String): String? = defaults[id]

    companion object {
      fun from(document: UiBuilderDocument, scene: UiBuilderNode): Configurations {
        val colors = mutableMapOf<String, List<String>>()
        val defaults = mutableMapOf<String, String>()
        fun visit(id: String) {
          val node = document.nodes[id] ?: return
          val p = node.properties
          val own = p.text("id")
          // An omitted default is TRUE for a boolean and the first option for a list, as the
          // editor resolves it.
          val default =
            p.text("defaultValue")?.takeIf { it.isNotBlank() }
              ?: when (node.componentId) {
                WatchFaceXmlExporter.BOOLEAN_CONFIGURATION -> "TRUE"
                WatchFaceXmlExporter.LIST_CONFIGURATION ->
                  node.slots["options"]
                    .orEmpty()
                    .mapNotNull(document.nodes::get)
                    .firstOrNull { it.componentId == WatchFaceXmlExporter.LIST_OPTION }
                    ?.properties
                    ?.text("id")
                else -> null
              }
          if (own != null && default != null) defaults[own] = default
          if (node.componentId == WatchFaceXmlExporter.COLOR_CONFIGURATION && own != null) {
            val options = node.slots["options"].orEmpty().mapNotNull(document.nodes::get)
            val chosen =
              options.firstOrNull { it.properties.text("id") == default } ?: options.firstOrNull()
            colors[own] =
              chosen?.properties?.text("colors")?.split(' ')?.filter { it.isNotBlank() }.orEmpty()
          }
          node.slots.values.flatten().forEach(::visit)
        }
        scene.slots.filterKeys { it != "content" }.values.flatten().forEach(::visit)
        return Configurations(colors, defaults)
      }
    }
  }

  private class Writer(
    val document: UiBuilderDocument,
    val configurations: Configurations,
    val calls: Map<String, RemoteComponentCall>,
  ) {
    /** Fully qualified names the generated file imports. */
    val imports = mutableSetOf<String>()

    private fun lib(symbol: String) {
      imports += "$LIBRARY_PACKAGE.$symbol"
    }

    private fun state(symbol: String) {
      imports += "ee.schimke.composeai.rccreation.compose.state.$symbol"
    }

    val notes = linkedSetOf<String>()
    var remoteOnly = false
    private val out = StringBuilder()
    private var depth = 1

    private fun line(text: String) {
      repeat(depth) { out.append("  ") }
      out.appendLine(text)
    }

    private fun note(node: UiBuilderNode, message: String) {
      notes += "nodes.${node.id} (${node.componentId}): $message"
      line("// ${node.id}: $message")
    }

    private fun block(header: String, content: () -> Unit) {
      line("$header {")
      depth++
      content()
      depth--
      line("}")
    }

    private fun call(name: String, args: List<Pair<String?, String>>) {
      lib(name.substringBefore('.'))
      write(name, args)
    }

    /** `name(args)` on one line, or one argument a line when that is too long. */
    private fun write(name: String, args: List<Pair<String?, String>>) {
      val rendered = args.joinToString(", ") { (k, v) -> if (k == null) v else "$k = $v" }
      val single = "$name($rendered)"
      if (single.length + depth * 2 <= 100) {
        line(single)
      } else {
        line("$name(")
        depth++
        args.forEach { (k, v) -> line(if (k == null) "$v," else "$k = $v,") }
        depth--
        line(")")
      }
    }

    private fun props(node: UiBuilderNode): Map<String, String> {
      val own =
        node.properties.mapNotNull { (k, v) -> node.properties.text(k)?.let { k to it } }.toMap()
      // Imported extras are fallbacks: a property the design sets wins.
      return extras(own["wffExtras"]) + own
    }

    private fun children(node: UiBuilderNode, slot: String): List<UiBuilderNode> =
      node.slots[slot].orEmpty().mapNotNull(document.nodes::get)

    private fun allChildren(node: UiBuilderNode): List<UiBuilderNode> =
      node.slots.values.flatten().mapNotNull(document.nodes::get)

    /**
     * The `val` each layout state is held in, highest priority first (the editing session, its
     * settings by index, the inset, then expanded slots by slot id), for the states the design's
     * `rc/state-variant`s and `rc/expandable-slot`s name; empty when nothing moves.
     */
    private val stateValues: Map<String, String> by lazy {
      val named =
        document.nodes.values.mapNotNull {
          when (it.componentId) {
            STATE_VARIANT -> props(it)["state"]?.trim()
            EXPANDABLE_SLOT -> expandableSlotId(it)?.let(::expandedId)
            else -> null
          }
        }
      val session = listOfNotNull(EDITING.takeIf { it in named }).associateWith { "editing" }
      val settings =
        named.mapNotNull(::editingSetting).distinct().sorted().associate {
          editingSettingId(it) to "editingSetting$it"
        }
      val inset = listOfNotNull(INSET_BOTTOM.takeIf { it in named }).associateWith { "insetBottom" }
      val expanded =
        named.mapNotNull(::expandedSlot).distinct().sorted().associate {
          expandedId(it) to "expanded$it"
        }
      session + settings + inset + expanded
    }

    /**
     * The user-style settings an editor steps through, by index, as `rc/layout-states` lists them
     * (`editingSettings`, comma-separated); empty when it lists none.
     */
    private val editingSettings: List<String> by lazy {
      document.nodes.values
        .firstOrNull { it.componentId == LAYOUT_STATES }
        ?.let { props(it)["editingSettings"] }
        .orEmpty()
        .split(',')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
    }

    /**
     * Whether the face takes part in editing, as watchface-remote decides it: a pose names an
     * editing state, or `rc/layout-states` lists the settings.
     */
    private val editable: Boolean by lazy {
      editingSettings.isNotEmpty() ||
        stateValues.keys.any { it == EDITING || editingSetting(it) != null }
    }

    /** The complication slot an `rc/expandable-slot` wraps: the first in its `compact` slot. */
    private fun expandableSlotNode(node: UiBuilderNode): UiBuilderNode? =
      children(node, "compact").firstOrNull {
        it.componentId == WatchFaceXmlExporter.COMPLICATION_SLOT
      }

    private fun expandableSlotId(node: UiBuilderNode): Int? =
      expandableSlotNode(node)?.let { props(it)["slotId"]?.toFloatOrNull()?.toInt() ?: 0 }

    /** The `WatchFaceAdaptive(…)` a host reads, or null when the face has no layout state. */
    fun adaptive(root: UiBuilderNode): String? {
      if (stateValues.isEmpty() && !editable) return null
      lib("WatchFaceAdaptive")
      val declared = layoutStates(root)?.let(::props).orEmpty()
      val args = buildList {
        if (editable) {
          // Every setting a pose names is listed, by index, though the design names fewer.
          val count =
            maxOf(
              editingSettings.size,
              (stateValues.keys.mapNotNull(::editingSetting).maxOrNull() ?: -1) + 1,
            )
          val names = (0 until count).map { i -> editingSettings.getOrNull(i) ?: "setting$i" }
          val ms = declared.number("editingDurationMs")?.toIntLiteral() ?: "300"
          add(
            "editing = WatchFaceAdaptive.Editing(listOf(" +
              names.joinToString(", ") { kotlinString(it) } +
              "), $ms)",
          )
        }
        if (INSET_BOTTOM in stateValues) {
          val authored = declared.float("insetBottom") ?: "150f"
          val ms = declared.number("insetDurationMs")?.toIntLiteral() ?: "250"
          add("insetBottom = WatchFaceAdaptive.Inset($authored, $ms)")
        }
        val slots = stateValues.keys.mapNotNull(::expandedSlot)
        if (slots.isNotEmpty()) {
          val ms = declared.number("expandedDurationMs")?.toIntLiteral() ?: "450"
          add(
            "expandable = listOf(" +
              slots.joinToString(", ") { "WatchFaceAdaptive.Expandable($it, $ms)" } +
              ")",
          )
        }
      }
      return "WatchFaceAdaptive(${args.joinToString(", ")})"
    }

    /** The first `rc/layout-states` node placed under [root]'s content. */
    private fun layoutStates(root: UiBuilderNode): UiBuilderNode? {
      fun find(node: UiBuilderNode): UiBuilderNode? =
        if (node.componentId == LAYOUT_STATES) node
        else allChildren(node).firstNotNullOfOrNull(::find)
      return children(root, "content").firstNotNullOfOrNull(::find)
    }

    fun scene(root: UiBuilderNode): String {
      val p = props(root)
      call0(
        "RemoteWatchFace",
        listOf(
          "width" to (p.number("width") ?: "450").toIntLiteral(),
          "height" to (p.number("height") ?: "450").toIntLiteral(),
          "backgroundColor" to (color(root, p["backgroundColor"]) ?: "0xFF000000"),
          "clipCircle" to
            ((p["clipShape"] ?: "CIRCLE").equals("CIRCLE", ignoreCase = true)).toString(),
        ),
      ) {
        if (stateValues.isNotEmpty()) {
          val declared = layoutStates(root)?.let(::props).orEmpty()
          lib("WatchFaceStates")
          val created =
            stateValues.keys.map { id ->
              val setting = editingSetting(id)
              val args = buildList {
                if (id == EDITING || setting != null) {
                  setting?.let { add("index" to it.toString()) }
                  declared.number("editingDurationMs")?.let {
                    add("durationMillis" to it.toIntLiteral())
                  }
                } else if (id == INSET_BOTTOM) {
                  declared.float("insetBottom")?.let { add("authored" to it) }
                  declared.number("insetDurationMs")?.let {
                    add("durationMillis" to it.toIntLiteral())
                  }
                } else {
                  add("slot" to expandedSlot(id).toString())
                  declared.number("expandedDurationMs")?.let {
                    add("durationMillis" to it.toIntLiteral())
                  }
                }
              }
              val factory =
                when {
                  id == EDITING -> "editing"
                  setting != null -> "editingSetting"
                  id == INSET_BOTTOM -> "insetBottom"
                  else -> "expanded"
                }
              "WatchFaceStates.$factory(" +
                args.joinToString(", ") { "${it.first} = ${it.second}" } +
                ")"
            }
          val names = stateValues.values.toList()
          when {
            names.size == 1 -> line("val ${names[0]} = ${created[0]}")
            names.size <= 5 -> {
              // Gated by priority: while a higher state is on, every node yields it first.
              line("val (${names.joinToString(", ")}) =")
              depth++
              write("WatchFaceStates.prioritized", created.map { null to it })
              depth--
            }
            else -> {
              line("val layoutStates =")
              depth++
              write("WatchFaceStates.prioritized", created.map { null to it })
              depth--
              names.forEachIndexed { i, name -> line("val $name = layoutStates[$i]") }
            }
          }
        }
        children(root, "content").forEach(::node)
      }
      return out.toString()
    }

    /** A call with a trailing content lambda. */
    private fun call0(name: String, args: List<Pair<String, String>>, content: () -> Unit) {
      lib(name)
      val defaults = args.filter { it.second.isNotEmpty() }
      block("$name(${defaults.joinToString(", ") { "${it.first} = ${it.second}" }})", content)
    }

    /** A node's `<Transform>` rotation and its ambient opacity, 0..1, from an AMBIENT variant. */
    private class Motion(
      val rotation: String?,
      val ambientAlpha: Float?,
      /**
       * Every transform has `mode="BY"`, adding to the static angle; a TO (the default) replaces
       * it.
       */
      val rotationAddsToAngle: Boolean = false,
      /** `WatchFacePose(…)` for each `rc/state-variant` child, in document order. */
      val poses: List<String> = emptyList(),
    ) {
      val hiddenInAmbient: Boolean
        get() = ambientAlpha == 0f

      /** The static angle literal kept under [rotation]: with `mode="BY"`, else none. */
      fun angle(static: String?): String? =
        if (rotation != null && !rotationAddsToAngle) null else static?.takeIf { it != "0f" }
    }

    /**
     * Whether a node draws, only in ambient mode, and at what opacity: WFF writes ambient-only
     * content as `alpha="0"` with an ambient variant raising it (as watchface-remote reads it).
     */
    private class Visibility(val drawn: Boolean, val shownOnlyInAmbient: Boolean, val alpha: Float)

    /** The opacity (0..1) the enclosing groups are drawn at; WFF multiplies it into each child. */
    private var inheritedAlpha = 1f

    /** The slot whose data `[COMPLICATION.*]` reads, inside a complication's drawing. */
    private var complicationSlot: Int? = null

    private fun <T> within(
      alpha: Float = inheritedAlpha,
      slot: Int? = complicationSlot,
      body: () -> T,
    ): T {
      val (savedAlpha, savedSlot) = inheritedAlpha to complicationSlot
      inheritedAlpha = alpha
      complicationSlot = slot
      try {
        return body()
      } finally {
        inheritedAlpha = savedAlpha
        complicationSlot = savedSlot
      }
    }

    private fun visibility(p: Map<String, String>, m: Motion): Visibility {
      val static = alpha(p)
      val ambient = m.ambientAlpha
      return when {
        static == 0f && ambient != null && ambient > 0f ->
          Visibility(true, true, ambient * inheritedAlpha)
        static == 0f -> Visibility(false, false, 0f)
        else -> Visibility(true, false, static * inheritedAlpha)
      }
    }

    private fun motion(node: UiBuilderNode): Motion {
      var rotation: String? = null
      var ambientAlpha: Float? = null
      var replacesAngle = false
      val poses = mutableListOf<String>()
      val staticAlpha = alpha(props(node))
      for (child in allChildren(node)) {
        val p = props(child)
        when (child.componentId) {
          WatchFaceXmlExporter.TRANSFORM ->
            if ((p["target"] ?: "angle") == "angle") {
              val turn =
                when (p["rotateWith"]) {
                  "hour" -> "WatchFaceTime.hourAngle()"
                  "minute" -> "WatchFaceTime.minuteAngle()"
                  "second-ticking" -> "WatchFaceTime.secondAngleTicking()"
                  "second-sweep" -> "WatchFaceTime.secondAngleSweep()"
                  else -> {
                    note(child, "custom transform `${p["value"]}` is exported at its static value")
                    null
                  }
                }
              // In document order: BY adds to the rotation so far, TO replaces it and the angle.
              if (turn != null) {
                val by = p["mode"] == "BY"
                rotation = if (by) rotation?.let { "$it + $turn" } ?: turn else turn
                if (!by) replacesAngle = true
                lib("WatchFaceTime")
              }
            } else {
              note(child, "a transform of `${p["target"]}` is exported at its static value")
            }
          WatchFaceXmlExporter.VARIANT -> {
            val value = p["value"]?.toFloatOrNull()
            if ((p["mode"] ?: "AMBIENT") == "AMBIENT" && p["target"] == "alpha" && value != null) {
              val fraction = (value / 255f).coerceIn(0f, 1f)
              // Exported when it hides (0) or reveals an element hidden otherwise (alpha 0).
              if (fraction == 0f || staticAlpha == 0f) ambientAlpha = fraction
              else
                note(
                  child,
                  "an ambient alpha of `${p["value"]}` is exported at the interactive alpha",
                )
            } else {
              note(child, "only an ambient alpha variant has a Remote Compose form")
            }
          }
          WatchFaceXmlExporter.GYRO ->
            note(child, "Remote Compose has no wrist tilt; exported untilted")
          STATE_VARIANT -> pose(child, p)?.let(poses::add)
        }
      }
      return Motion(rotation, ambientAlpha, rotationAddsToAngle = !replacesAngle, poses = poses)
    }

    /**
     * The `WatchFacePose(…)` an `rc/state-variant` writes, as watchface-remote's
     * `RemoteWatchFaceTree` plays it; null, with a note, when it names no state this export knows.
     */
    private fun pose(variant: UiBuilderNode, p: Map<String, String>): String? {
      val id = p["state"]?.trim()
      val state = id?.let(stateValues::get)
      if (state == null) {
        note(variant, if (id == null) "a state variant names no state" else "no layout state `$id`")
        return null
      }
      lib("WatchFacePose")
      val start = p.float("windowStart")
      val end = p.float("windowEnd")
      val s = start?.removeSuffix("f")?.toFloatOrNull() ?: 0f
      val e = end?.removeSuffix("f")?.toFloatOrNull() ?: 1f
      val valid = s in 0f..1f && e in 0f..1f && s < e
      if (!valid) {
        note(variant, "the window $s..$e is not a range within 0..1; moved over the whole state")
      }
      val args = buildList {
        add(state)
        p.float("x")?.let { add("x = $it") }
        p.float("y")?.let { add("y = $it") }
        p.float("scale")?.let { add("scale = $it") }
        // WFF's 0..255, as the group's own `alpha`; the pose takes 0..1.
        p.number("alpha")?.toFloatOrNull()?.let {
          add("alpha = ${floatLiteral((it / 255f).coerceIn(0f, 1f).toString())}")
        }
        if (valid) {
          start?.takeIf { s != 0f }?.let { add("windowStart = $it") }
          end?.takeIf { e != 1f }?.let { add("windowEnd = $it") }
        }
      }
      return "WatchFacePose(${args.joinToString(", ")})"
    }

    /**
     * A part with its own transforms: its static `angle` and scale and any `<Transform>` turn it
     * around its own pivot (fractions of its box), so it is drawn at (0, 0) of a group placed at
     * the part. [content] draws the part in the box it is handed.
     */
    private fun part(
      node: UiBuilderNode,
      p: Map<String, String>,
      content: (List<Pair<String?, String>>, Map<String, String>) -> Unit,
    ) {
      val m = motion(node)
      if (m.poses.isNotEmpty()) {
        note(node, "state variants move groups; wrap this part in a group to move it")
      }
      val shown = visibility(p, m)
      if (!shown.drawn) {
        line("// ${node.id}: alpha 0, not drawn")
        return
      }
      // The props the part draws with carry the opacity it is shown at.
      val drawn = p + ("alpha" to (shown.alpha * 255f).toString())
      val angle = m.angle(p.float("angle"))
      val scaleX = p.float("scaleX")?.takeIf { it != "1f" }
      val scaleY = p.float("scaleY")?.takeIf { it != "1f" }
      if (
        m.rotation == null &&
          !m.hiddenInAmbient &&
          !shown.shownOnlyInAmbient &&
          angle == null &&
          scaleX == null &&
          scaleY == null
      ) {
        return content(box(p), drawn)
      }
      val (x, y, w, h) = box(p).map { it.second }
      val args = buildList {
        add("x" to x)
        add("y" to y)
        add("width" to w)
        add("height" to h)
        angle?.let { add("angle" to it) }
        m.rotation?.let { add("rotation" to it) }
        p.float("pivotX")?.takeIf { it != "0.5f" }?.let { add("pivotX" to it) }
        p.float("pivotY")?.takeIf { it != "0.5f" }?.let { add("pivotY" to it) }
        scaleX?.let { add("scaleX" to it) }
        scaleY?.let { add("scaleY" to it) }
        if (m.hiddenInAmbient) add("hiddenInAmbient" to "true")
        if (shown.shownOnlyInAmbient) add("shownOnlyInAmbient" to "true")
      }
      call0("WatchFaceGroup", args) {
        content(listOf(null to "0f", null to "0f", null to w, null to h), drawn)
      }
    }

    /** Wraps [content] in a group when the node's own transforms or variants move or hide it. */
    private fun moving(
      node: UiBuilderNode,
      shownOnlyInAmbient: Boolean = false,
      content: () -> Unit,
    ) {
      val m = motion(node)
      if (m.rotation == null && !m.hiddenInAmbient && !shownOnlyInAmbient) return content()
      val args = buildList {
        m.rotation?.let { add("rotation" to it) }
        if (m.hiddenInAmbient) add("hiddenInAmbient" to "true")
        if (shownOnlyInAmbient) add("shownOnlyInAmbient" to "true")
      }
      call0("WatchFaceGroup", args, content)
    }

    /** Notes each numeric attribute of [node] written as an expression, which is not translated. */
    private fun expressions(node: UiBuilderNode, p: Map<String, String> = props(node)) {
      if (!node.componentId.startsWith("wff/")) return
      for (name in NUMERIC_ATTRIBUTES) {
        val value = p[name]?.trim()?.takeIf { it.isNotEmpty() } ?: continue
        if (value.toDoubleOrNull() == null) {
          note(node, "`$name` is the expression `$value`, exported at its default")
        }
      }
    }

    private fun node(node: UiBuilderNode) {
      val p = props(node)
      expressions(node, p)
      if (node.componentId.startsWith("rc/") && inheritedAlpha < 1f) {
        note(node, "an enclosing group's partial alpha is not applied to rc/ components")
      }
      when (node.componentId) {
        WatchFaceXmlExporter.GROUP,
        WatchFaceXmlExporter.ANALOG_CLOCK,
        WatchFaceXmlExporter.DIGITAL_CLOCK -> {
          val m = motion(node)
          val shown = visibility(p, m)
          if (!shown.drawn) {
            line("// ${node.id}: alpha 0, not drawn")
            return
          }
          val name =
            when (node.componentId) {
              WatchFaceXmlExporter.ANALOG_CLOCK -> "WatchFaceAnalogClock"
              WatchFaceXmlExporter.DIGITAL_CLOCK -> "WatchFaceDigitalClock"
              else -> "WatchFaceGroup"
            }
          val bounds = buildList {
            p.float("x")?.let { add("x" to it) }
            p.float("y")?.let { add("y" to it) }
            p.float("width")?.let { add("width" to it) }
            p.float("height")?.let { add("height" to it) }
          }
          val transforms = buildList {
            m.angle(p.float("angle"))?.let { add("angle" to it) }
            m.rotation?.let { add("rotation" to it) }
            p.float("pivotX")?.takeIf { it != "0.5f" }?.let { add("pivotX" to it) }
            p.float("pivotY")?.takeIf { it != "0.5f" }?.let { add("pivotY" to it) }
            p.float("scaleX")?.takeIf { it != "1f" }?.let { add("scaleX" to it) }
            p.float("scaleY")?.takeIf { it != "1f" }?.let { add("scaleY" to it) }
            if (m.hiddenInAmbient) add("hiddenInAmbient" to "true")
            if (shown.shownOnlyInAmbient) add("shownOnlyInAmbient" to "true")
            if (m.poses.isNotEmpty()) {
              lib("WatchFacePose")
              add("poses" to "listOf(${m.poses.joinToString(", ")})")
            }
          }
          // A clock takes only its bounds: a transformed clock sits at (0, 0) of a group at its
          // own bounds that turns, scales or hides it around the clock's pivot.
          val wrapped = name != "WatchFaceGroup" && transforms.isNotEmpty()
          val groupArgs =
            when {
              name == "WatchFaceGroup" -> bounds + transforms
              wrapped -> bounds.filter { it.first == "width" || it.first == "height" }
              else -> bounds
            }
          val emit = {
            call0(name, groupArgs) {
              // Its children are drawn at the group's opacity.
              within(alpha = shown.alpha) {
                if (node.componentId == WatchFaceXmlExporter.DIGITAL_CLOCK) {
                  // NaN: the box the clock's group resolved, its parent's when it names none.
                  val w = p.float("width") ?: "Float.NaN"
                  val h = p.float("height") ?: "Float.NaN"
                  // The slot also holds the clock's own variants and launches, read by motion().
                  for (text in children(node, "texts")) {
                    if (text.componentId == WatchFaceXmlExporter.TIME_TEXT) timeText(text, w, h)
                    else node(text)
                  }
                }
                children(node, "content").forEach(::node)
                children(node, "hands").forEach(::node)
              }
            }
          }
          if (wrapped) call0("WatchFaceGroup", bounds + transforms, emit) else emit()
        }
        WatchFaceXmlExporter.PART_DRAW -> part(node, p) { box, drawn -> partDraw(node, drawn, box) }
        WatchFaceXmlExporter.PART_TEXT ->
          part(node, p) { box, drawn -> partText(node, drawn, box, complicationSlot) }
        WatchFaceXmlExporter.CLOCK_HAND -> {
          lib("WatchFaceHand")
          val hand =
            when (p["type"]) {
              "hour" -> "WatchFaceHand.HOUR"
              "minute" -> "WatchFaceHand.MINUTE"
              else -> "WatchFaceHand.SECOND"
            }
          note(node, "the bitmap `${p["resource"]}` is drawn as a rounded bar")
          val m = motion(node)
          val shown = visibility(p, m)
          if (!shown.drawn) {
            line("// ${node.id}: alpha 0, not drawn")
            return
          }
          val width = p.float("width") ?: "12f"
          val emitHand = {
            call(
              "WatchFaceClockHand",
              listOf(
                null to hand,
                null to (p.float("x") ?: "0f"),
                null to (p.float("y") ?: "0f"),
                null to width,
                null to (p.float("height") ?: "200f"),
                "color" to
                  fade(
                    color(node, p["tintColor"]) ?: "0xFFFFFFFF",
                    mapOf("alpha" to (shown.alpha * 255f).toString()),
                  ),
              ) +
                listOfNotNull(
                  p.float("pivotX")?.takeIf { it != "0.5f" }?.let { "pivotX" to it },
                  p.float("pivotY")?.takeIf { it != "0.5f" }?.let { "pivotY" to it },
                ) +
                if (m.hiddenInAmbient) listOf("hiddenInAmbient" to "true") else emptyList(),
            )
          }
          if (shown.shownOnlyInAmbient) {
            call0("WatchFaceGroup", listOf("shownOnlyInAmbient" to "true")) { emitHand() }
          } else {
            emitHand()
          }
        }
        WatchFaceXmlExporter.COMPLICATION_SLOT -> complicationSlot(node, p)
        WatchFaceXmlExporter.PART_IMAGE -> {
          note(node, "the bitmap `${p["resource"]}` is not carried; its bounds are outlined")
          lib("WatchFaceShape")
          lib("WatchFacePaint")
          part(node, p) { box, _ ->
            call(
              "WatchFacePartDraw",
              listOf(null to "WatchFaceShape.RECTANGLE") +
                box +
                listOf("stroke" to "WatchFacePaint.stroke(0x66FFFFFF, 2f)"),
            )
          }
        }
        WatchFaceXmlExporter.SCENE_BOOLEAN_CONFIGURATION,
        WatchFaceXmlExporter.SCENE_LIST_CONFIGURATION -> {
          val options = children(node, "options")
          val default = p["id"]?.let(configurations::default)
          // The declared configuration's default branch (an omitted default resolved from its
          // declaration); for an undeclared one, the first. A default with no branch draws nothing.
          val chosen =
            if (default != null) options.firstOrNull { props(it)["id"] == default }
            else options.firstOrNull()
          if (chosen != null) {
            line(
              "// ${node.id}: the default branch `${props(chosen)["id"]}` of configuration `${p["id"]}`",
            )
            children(chosen, "content").forEach(::node)
          }
        }
        WatchFaceXmlExporter.CONDITION -> {
          note(node, "a condition exports its default branch")
          val branch =
            allChildren(node).firstOrNull { it.componentId == WatchFaceXmlExporter.DEFAULT }
              ?: allChildren(node).firstOrNull { it.componentId == WatchFaceXmlExporter.COMPARE }
          branch?.let { children(it, "content").forEach(::node) }
        }
        WatchFaceXmlExporter.LAUNCH -> {
          note(node, "Launch has no Remote Compose form here; its parts are drawn")
          children(node, "content").forEach(::node)
        }
        WatchFaceXmlExporter.TRANSFORM,
        WatchFaceXmlExporter.VARIANT,
        WatchFaceXmlExporter.GYRO,
        STATE_VARIANT -> Unit // read by the parent through motion()
        EDIT_HIGHLIGHT -> Unit // the player's highlight ring; see complicationSlot()
        LAYOUT_STATES -> Unit // written once, at the top of the face
        EXPANDABLE_SLOT -> expandableSlot(node, p)
        WatchFaceXmlExporter.RAW -> note(node, "raw WFF has no Remote Compose form; skipped")
        else ->
          if (node.componentId.startsWith(REMOTE_ONLY_PREFIX)) remoteOnly(node, p)
          else note(node, "not a watch face component; skipped")
      }
    }

    /**
     * A part's box; a missing width or height is NaN, which the library reads as its enclosing
     * box's.
     */
    private fun box(p: Map<String, String>): List<Pair<String?, String>> =
      listOf(
        null to (p.float("x") ?: "0f"),
        null to (p.float("y") ?: "0f"),
        null to (p.float("width") ?: "Float.NaN"),
        null to (p.float("height") ?: "Float.NaN"),
      )

    /** `clockwise = false` for an arc whose WFF `direction` is counter-clockwise. */
    private fun direction(p: Map<String, String>): List<Pair<String?, String>> =
      if (p["direction"] == "COUNTER_CLOCKWISE") listOf("clockwise" to "false") else emptyList()

    private val shapes =
      mapOf(
        "ellipse" to "ELLIPSE",
        "rectangle" to "RECTANGLE",
        "round-rectangle" to "ROUND_RECTANGLE",
        "arc" to "ARC",
        "line" to "LINE",
      )

    private fun partDraw(
      node: UiBuilderNode,
      p: Map<String, String>,
      box: List<Pair<String?, String>>,
    ) {
      lib("WatchFaceShape")
      val shapeNodes =
        children(node, "content").filter { it.componentId == WatchFaceXmlExporter.SHAPE }
      if (shapeNodes.isEmpty()) {
        // `none` draws nothing: paints left behind by a shape change in the editor stay unused.
        if (p["shape"] == "none") {
          line("// ${node.id}: shape none, not drawn")
          return
        }
        val args =
          buildList<Pair<String?, String>> {
            val kind = shapes[p["shape"] ?: "ellipse"] ?: "ELLIPSE"
            add(null to "WatchFaceShape.$kind")
            addAll(inlineArcBox(kind, p, box) ?: box)
            color(node, p["fillColor"])?.let {
              add("fill" to "WatchFacePaint.fill(${fade(it, p)})")
            }
            color(node, p["strokeColor"])?.let {
              add(
                "stroke" to
                  "WatchFacePaint.stroke(${fade(it, p)}, ${p.float("strokeWidth") ?: "1f"})",
              )
            }
            p.float("cornerRadiusX")?.let { add("cornerRadiusX" to it) }
            p.float("cornerRadiusY")
              ?.takeIf { it != p.float("cornerRadiusX") }
              ?.let { add("cornerRadiusY" to it) }
            p.float("startAngle")?.let { add("startAngle" to it) }
            p.float("endAngle")?.let { add("endAngle" to it) }
            p.float("startX")?.let { add("startX" to it) }
            p.float("startY")?.let { add("startY" to it) }
            p.float("endX")?.let { add("endX" to it) }
            p.float("endY")?.let { add("endY" to it) }
            addAll(direction(p))
          }
        if (args.any { it.first == "fill" || it.first == "stroke" }) lib("WatchFacePaint")
        call("WatchFacePartDraw", args)
        return
      }
      val groupArgs =
        box.zip(listOf("x", "y", "width", "height")).mapNotNull { (v, k) ->
          v.second.takeIf { it != "Float.NaN" }?.let { k to it }
        }
      call0("WatchFaceGroup", groupArgs) {
        for (shapeNode in shapeNodes) {
          val s = props(shapeNode)
          // An unset shape is an ellipse, as for the shorthand form.
          val kind = shapes[s["shape"] ?: "ellipse"] ?: continue
          val paints = children(shapeNode, "content")
          expressions(shapeNode, s)
          paints.forEach { expressions(it) }
          // A shape's own transforms (an arc's `endAngle` following the time, say) are dropped.
          for (other in allChildren(shapeNode)) {
            if (
              other.componentId != WatchFaceXmlExporter.FILL &&
                other.componentId != WatchFaceXmlExporter.STROKE
            ) {
              note(other, "a ${other.componentId} inside a shape is exported at its static value")
            }
          }
          for (paint in paints) {
            if (allChildren(paint).isNotEmpty()) {
              note(
                paint,
                "a gradient in this paint has no Remote Compose form; its flat colour is used",
              )
            }
          }
          val fill = paints.firstOrNull { it.componentId == WatchFaceXmlExporter.FILL }
          val stroke = paints.firstOrNull { it.componentId == WatchFaceXmlExporter.STROKE }
          val position =
            if (kind == "ARC") {
              // An arc's box is its size (else the part's) around its centre (else the part's).
              // With both inherited it fills the enclosing box (NaN); a stated size or centre in
              // an inherited box has no literal position.
              fun axis(size: String, center: String): Pair<String, String> {
                val partSize = p.number(size)?.toFloat()
                val extent = s.number(size)?.toFloat() ?: partSize
                val middle = s.number(center)?.toFloat() ?: partSize?.div(2f)
                return when {
                  extent != null && middle != null ->
                    floatLiteral((middle - extent / 2f).toString()) to
                      floatLiteral(extent.toString())
                  extent == null && middle == null -> "0f" to "Float.NaN"
                  else -> {
                    note(
                      shapeNode,
                      "an arc's `$size` / `$center` in an inherited box is placed at its origin",
                    )
                    "0f" to (extent?.let { floatLiteral(it.toString()) } ?: "Float.NaN")
                  }
                }
              }
              val (x, w) = axis("width", "centerX")
              val (y, h) = axis("height", "centerY")
              listOf(null to x, null to y, null to w, null to h)
            } else {
              listOf(
                null to (s.float("x") ?: "0f"),
                null to (s.float("y") ?: "0f"),
                null to (s.float("width") ?: p.float("width") ?: "Float.NaN"),
                null to (s.float("height") ?: p.float("height") ?: "Float.NaN"),
              )
            }
          val args =
            buildList<Pair<String?, String>> {
              add(null to "WatchFaceShape.$kind")
              addAll(position)
              fill
                ?.let { color(it, props(it)["color"]) }
                ?.let { add("fill" to "WatchFacePaint.fill(${fade(it, p)})") }
              stroke?.let { node ->
                val sp = props(node)
                color(node, sp["color"])?.let {
                  val cap = if (sp["cap"] == "ROUND") ", roundCap = true" else ""
                  add(
                    "stroke" to
                      "WatchFacePaint.stroke(${fade(it, p)}, ${sp.float("thickness") ?: "1f"}$cap)",
                  )
                }
              }
              s.float("cornerRadiusX")?.let { add("cornerRadiusX" to it) }
              s.float("cornerRadiusY")
                ?.takeIf { it != s.float("cornerRadiusX") }
                ?.let { add("cornerRadiusY" to it) }
              s.float("startAngle")?.let { add("startAngle" to it) }
              s.float("endAngle")?.let { add("endAngle" to it) }
              s.float("startX")?.let { add("startX" to it) }
              s.float("startY")?.let { add("startY" to it) }
              s.float("endX")?.let { add("endX" to it) }
              s.float("endY")?.let { add("endY" to it) }
              addAll(direction(s))
            }
          if (args.any { it.first == "fill" || it.first == "stroke" }) lib("WatchFacePaint")
          call("WatchFacePartDraw", args)
        }
      }
    }

    private fun align(p: Map<String, String>): List<Pair<String?, String>> {
      val a = p["align"]?.uppercase()
      if (a == null || a == "CENTER" || a !in setOf("START", "END")) return emptyList()
      lib("WatchFaceTextAlign")
      return listOf("align" to "WatchFaceTextAlign.$a")
    }

    private fun partText(
      node: UiBuilderNode,
      p: Map<String, String>,
      box: List<Pair<String?, String>>,
      complicationSlot: Int?,
    ) {
      // A part with parameters and no text shows its first parameter, as the canvas does.
      val raw = p["text"].orEmpty().ifEmpty { if (p["parameters"].isNullOrBlank()) "" else "%s" }
      val text = template(node, raw, p["parameters"], complicationSlot)
      call(
        "WatchFaceText",
        listOf(null to text) +
          box +
          listOf(
            "fontSize" to (p.float("fontSize") ?: "32f"),
            "color" to fade(color(node, p["color"]) ?: "0xFFFFFFFF", p),
          ) +
          align(p),
      )
    }

    private fun timeText(node: UiBuilderNode, clockWidth: String, clockHeight: String) {
      val p = props(node)
      val shown = visibility(p, motion(node))
      if (!shown.drawn) {
        line("// ${node.id}: alpha 0, not drawn")
        return
      }
      val emit = {
        call(
          "WatchFaceTimeText",
          listOf(
            null to kotlinString(withHourFormat(p["format"] ?: "hh:mm", p["hourFormat"])),
            null to (p.float("x") ?: "0f"),
            null to (p.float("y") ?: "0f"),
            null to (p.float("width") ?: clockWidth),
            null to (p.float("height") ?: clockHeight),
            "fontSize" to (p.float("fontSize") ?: "48f"),
            "color" to
              fade(
                color(node, p["color"]) ?: "0xFFFFFFFF",
                mapOf("alpha" to (shown.alpha * 255f).toString()),
              ),
          ) + align(p),
        )
      }
      moving(node, shown.shownOnlyInAmbient, emit)
    }

    /**
     * An `rc/expandable-slot`: its compact complication slot, which grows into the card its `card*`
     * properties place while the slot's expanded state is on, and the card's content.
     */
    private fun expandableSlot(node: UiBuilderNode, p: Map<String, String>) {
      val slot = expandableSlotNode(node)
      val state = expandableSlotId(node)?.let { stateValues[expandedId(it)] }
      if (slot == null || state == null) {
        note(node, "an expandable slot wraps no complication slot; it is exported as it is")
        children(node, "compact").forEach(::node)
        return
      }
      remoteOnly = true
      val slotId = expandableSlotId(node) ?: 0
      val sp = props(slot)
      val x = sp.float("x") ?: "0f"
      val y = sp.float("y") ?: "0f"
      val width = sp.float("width") ?: "0f"
      val height = sp.float("height") ?: "0f"
      lib("WatchFaceClipArea")
      val card =
        "WatchFaceClipArea(${p.float("cardX") ?: x}, ${p.float("cardY") ?: y}, " +
          "${p.float("cardWidth") ?: width}, ${p.float("cardHeight") ?: height})"
      val poses = motion(slot).poses
      val args = buildList {
        add("state" to state)
        add("x" to x)
        add("y" to y)
        add("width" to width)
        add("height" to height)
        add("card" to card)
        p.float("cornerRadius")?.let { add("cornerRadius" to it) }
        p.float("compactCornerRadius")?.let { add("compactCornerRadius" to it) }
        color(node, p["cardColor"])?.let { add("cardColor" to it) }
        if (poses.isNotEmpty()) {
          lib("WatchFacePose")
          add("poses" to "listOf(${poses.joinToString(", ")})")
        }
        if (children(node, "cue").isNotEmpty()) {
          val at =
            listOfNotNull(
              p.float("cueX")?.let { "x = $it" },
              p.float("cueY")?.let { "y = $it" },
              p.float("cueSize")?.let { "size = $it" },
            )
          if (at.isNotEmpty()) {
            lib("WatchFaceExpandableCue")
            add("cueAt" to "WatchFaceExpandableCue(${at.joinToString(", ")})")
          }
        }
      }
      lib("WatchFaceExpandableSlot")
      line("WatchFaceExpandableSlot(")
      depth++
      args.forEach { (k, v) -> line("$k = $v,") }
      if (children(node, "cue").isNotEmpty()) {
        // The slot's shape, which shrinks into the card's corner; it reads the slot's data too.
        block("cue =") { within(slot = slotId) { children(node, "cue").forEach(::node) } }
        out.setLength(out.length - 1)
        out.appendLine(",")
      }
      block("compact =") { listOf(slot).forEach(::node) }
      out.setLength(out.length - 1)
      out.appendLine(",")
      block("expanded =") {
        // The card reads its slot's data, as the slot's own layouts do.
        within(slot = slotId) { children(node, "expanded").forEach(::node) }
      }
      out.setLength(out.length - 1)
      out.appendLine(",")
      depth--
      line(")")
    }

    private fun complicationSlot(node: UiBuilderNode, p: Map<String, String>) {
      val slotId = p["slotId"]?.toFloatOrNull()?.toInt() ?: 0
      // The slot's own alpha and ambient variants hide or fade everything it draws.
      val m = motion(node)
      val shown = visibility(p, m)
      if (!shown.drawn) {
        line("// ${node.id}: alpha 0, not drawn")
        return
      }
      // The layout for the slot's default data type, as the watch shows it before the user picks.
      val type =
        p["defaultSystemProviderType"]?.takeIf { it.isNotBlank() }
          ?: p["supportedTypes"]?.split(' ')?.firstOrNull { it.isNotBlank() }
          ?: "SHORT_TEXT"
      val layouts =
        children(node, "variants").filter { it.componentId == WatchFaceXmlExporter.COMPLICATION }
      val body =
        layouts.firstOrNull { props(it)["type"] == type }
          ?: layouts.firstOrNull { props(it)["type"].isNullOrBlank() }
      if (body == null && layouts.isNotEmpty()) {
        note(node, "no layout for the default type $type; the host-filled slot is exported")
      }
      note(node, "complication data comes from the host as `watchface.complication.$slotId.*`")
      if (editable) {
        note(
          node,
          "the editing highlight (the slot's growth and ring) is drawn by watchface-remote's " +
            "RemoteWatchFaceTree; this source draws the slot without it",
        )
      }
      val opacity = mapOf("alpha" to (shown.alpha * 255f).toString())
      // The host-filled placeholder, at [origin] in its box, faded with the slot.
      fun placeholder(origin: List<Pair<String?, String>>) =
        call(
          "WatchFaceComplicationSlot",
          listOf(null to slotId.toString()) +
            origin +
            box(p).drop(2) +
            if (shown.alpha < 1f) {
              listOf(
                "backgroundColor" to fade("0x26FFFFFF", opacity),
                "textColor" to fade("0xFFFFFFFF", opacity),
              )
            } else {
              emptyList()
            },
        )
      if (body == null && type == "EMPTY") {
        line("// ${node.id}: no provider and no EMPTY layout, not drawn")
        return
      }
      val turned = m.rotation != null || m.angle(p.float("angle")) != null
      val posed = m.poses.isNotEmpty()
      if (body == null && !turned && !posed && !m.hiddenInAmbient && !shown.shownOnlyInAmbient) {
        placeholder(box(p).take(2))
        return
      }
      val groupArgs = buildList {
        addAll(box(p).zip(listOf("x", "y", "width", "height")).map { (v, k) -> k to v.second })
        m.angle(p.float("angle"))?.let { add("angle" to it) }
        m.rotation?.let { add("rotation" to it) }
        p.float("pivotX")?.takeIf { it != "0.5f" }?.let { add("pivotX" to it) }
        p.float("pivotY")?.takeIf { it != "0.5f" }?.let { add("pivotY" to it) }
        if (m.hiddenInAmbient) add("hiddenInAmbient" to "true")
        if (shown.shownOnlyInAmbient) add("shownOnlyInAmbient" to "true")
        if (posed) {
          lib("WatchFacePose")
          add("poses" to "listOf(${m.poses.joinToString(", ")})")
        }
      }
      if (body == null) {
        // Placed by the group: drawn at (0, 0) of its box.
        call0("WatchFaceGroup", groupArgs) { placeholder(listOf(null to "0f", null to "0f")) }
        return
      }
      // A complication's drawing stays inside its slot, or the bounding box it states.
      val clip =
        boundingArea(node, p)?.let { area ->
          lib("WatchFaceClipArea")
          "clipArea" to
            "WatchFaceClipArea(${listOf(area.x, area.y, area.width, area.height)
              .joinToString { floatLiteral(it.toString()) }})"
        } ?: ("clip" to "true")
      call0("WatchFaceGroup", groupArgs + clip) {
        // Nested groups and conditions keep the slot, so wrapped text still reads its data.
        within(alpha = shown.alpha, slot = slotId) { children(body, "content").forEach(::node) }
      }
    }

    /** The slot's stated `<BoundingBox>`, as the XML export writes it; null for its whole box. */
    private fun boundingArea(
      node: UiBuilderNode,
      p: Map<String, String>,
    ): WatchFaceComplicationBounds.Area? {
      val width = p["width"]?.toFloatOrNull() ?: return null
      val height = p["height"]?.toFloatOrNull() ?: return null
      return WatchFaceComplicationBounds.boundingArea(node, width, height).takeIf {
        it != WatchFaceComplicationBounds.Area(0f, 0f, width, height)
      }
    }

    /** An `rc/…` node: the call its catalog publishes, each argument from its property. */
    private fun remoteOnly(node: UiBuilderNode, p: Map<String, String>) {
      remoteOnly = true
      val call = calls[node.componentId]
      if (call == null) {
        note(node, "the catalog publishes no call for `${node.componentId}`; skipped")
        return
      }
      imports += call.imports
      write(
        call.function,
        call.arguments.mapNotNull { a ->
          argument(node, a, p[a.property])?.let { a.parameter to it }
        },
      )
    }

    /**
     * [raw], or [RemoteComponentCall.Argument.default] when the node does not set it, as the
     * argument's kind of Kotlin value; null leaves the parameter to its Kotlin default.
     */
    private fun argument(
      node: UiBuilderNode,
      a: RemoteComponentCall.Argument,
      raw: String?,
    ): String? {
      fun literal(value: String?): String? {
        val v = value?.trim() ?: return null
        return when (a.value) {
          "float" -> v.takeIf { it.toDoubleOrNull() != null }?.let(::floatLiteral)
          "int" ->
            v.toDoubleOrNull()?.toInt()?.let {
              it.coerceIn(a.min ?: Int.MIN_VALUE, a.max ?: Int.MAX_VALUE).toString()
            }
          "boolean" ->
            when {
              a.trueWhen != null -> (v == a.trueWhen).toString()
              v.equals("true", ignoreCase = true) -> "true"
              v.equals("false", ignoreCase = true) -> "false"
              else -> null
            }
          "string" -> kotlinString(value)
          "color" -> if (v.equals("none", ignoreCase = true)) null else color(node, v)
          "optionalColor" -> if (v.equals("none", ignoreCase = true)) "null" else color(node, v)
          "enum" ->
            v.takeIf { a.allowedValues.isEmpty() || it in a.allowedValues }
              ?.uppercase()
              ?.replace('-', '_')
              ?.takeIf { Regex("[A-Z_][A-Z0-9_]*").matches(it) }
          "intSet" -> {
            val hours = v.split(',').mapNotNull { it.trim().toIntOrNull() }.distinct()
            if (hours.isEmpty()) "emptySet()" else "setOf(${hours.joinToString(", ")})"
          }
          else -> null
        }
      }
      val written = literal(raw) ?: literal(a.default) ?: return null
      return a.template?.replace("%s", written) ?: written
    }

    /**
     * A `<Template>` as a Kotlin expression: the text with each `%s` / `%d` replaced by its
     * parameter. Sources the library has no expression for are exported as `--`.
     */
    private fun template(
      node: UiBuilderNode,
      text: String,
      parameters: String?,
      complicationSlot: Int?,
    ): String {
      val params = parameters?.split('\n')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
      // `%[0][width][.precision](s|d|f|%)`, as the canvas's fillWffTemplate reads it.
      val matches = TEMPLATE_SPECIFIER.findAll(text).toList()
      if (matches.all { it.groupValues[4] == "%" }) {
        return kotlinString(TEMPLATE_SPECIFIER.replace(text) { "%" })
      }
      val pieces = mutableListOf<String>()
      val literal = StringBuilder()
      fun flush() {
        if (literal.isNotEmpty())
          pieces += "${kotlinString(literal.toString())}.rs".also { state("rs") }
        literal.clear()
      }
      var next = 0
      var last = 0
      for (match in matches) {
        literal.append(text, last, match.range.first)
        last = match.range.last + 1
        val (zero, width, precision, kind) = match.destructured
        if (kind == "%") {
          literal.append('%')
          continue
        }
        flush()
        pieces +=
          source(
            node,
            params.getOrNull(next++),
            complicationSlot,
            zeroPad = zero.isNotEmpty(),
            width = width.toIntOrNull() ?: 0,
            precision = precision.toIntOrNull(),
          )
      }
      literal.append(text, last, text.length)
      flush()
      return pieces.joinToString(" + ").ifEmpty { "\"\".rs".also { state("rs") } }
    }

    private fun source(
      node: UiBuilderNode,
      expression: String?,
      complicationSlot: Int?,
      zeroPad: Boolean = false,
      width: Int = 0,
      precision: Int? = null,
    ): String {
      fun num(fn: String, natural: Int): String {
        if (precision != null)
          note(node, "a template precision (.$precision) is exported as a whole number")
        if (width > 0 && !zeroPad) note(node, "space padding to $width is not exported; unpadded")
        val pad = if (zeroPad) maxOf(width, natural) else natural
        return "WatchFaceTime.digits(WatchFaceTime.$fn(), $pad)".also { lib("WatchFaceTime") }
      }
      fun text(value: String): String {
        if (width > 0 || precision != null) {
          note(node, "a width or precision on text source $expression is not exported")
        }
        return value
      }
      return when (expression) {
        // Plain sources are unpadded numbers; the _Z sources are two digits, as the canvas reads.
        "[HOUR_0_23]" -> num("hour24", 1)
        "[HOUR_0_23_Z]" -> num("hour24", 2)
        "[HOUR_1_12]" -> num("hour12", 1)
        "[HOUR_1_12_Z]" -> num("hour12", 2)
        "[MINUTE]" -> num("minute", 1)
        "[MINUTE_Z]" -> num("minute", 2)
        "[SECOND]" -> num("second", 1)
        "[SECOND_Z]" -> num("second", 2)
        "[DAY]" -> num("dayOfMonth", 1)
        "[DAY_OF_WEEK_S]" -> text("WatchFaceTime.dayOfWeekShort()".also { lib("WatchFaceTime") })
        "[COMPLICATION.TEXT]",
        "[COMPLICATION.TITLE]" -> {
          val suffix = if (expression == "[COMPLICATION.TEXT]") "text" else "title"
          if (complicationSlot == null) {
            note(node, "$expression outside a complication is exported as --")
            state("rs")
            "\"--\".rs"
          } else {
            text(
              "RemoteString.createNamedRemoteString(\"watchface.complication.$complicationSlot.$suffix\", \"--\")"
                .also { state("RemoteString") },
            )
          }
        }
        null -> "\"\".rs".also { state("rs") }
        else -> {
          note(node, "source $expression has no Remote Compose expression; exported as --")
          state("rs")
          "\"--\".rs"
        }
      }
    }

    /** A colour as an ARGB `Long` literal, or null when absent or not a colour. */
    private fun color(node: UiBuilderNode, raw: String?): String? {
      val value = raw?.trim() ?: return null
      Regex("""\[CONFIGURATION\.([^.\]]+)\.(\d+)]""").matchEntire(value)?.let { match ->
        val resolved = configurations.color(match.groupValues[1], match.groupValues[2].toInt())
        if (resolved == null) {
          note(node, "colour $value names no configured colour")
          return null
        }
        return argb(resolved)
      }
      return argb(value)
        ?: run {
          note(node, "`$value` is not a colour; left out")
          null
        }
    }
  }

  /** A `%[0][width][.precision](s|d|f|%)` template specifier. */
  private val TEMPLATE_SPECIFIER = Regex("%(0?)(\\d*)(?:\\.(\\d+))?([sdf%])")

  /** WFF's `alpha`, 0..255, as a fraction; opaque when unset. */
  private fun alpha(p: Map<String, String>): Float =
    ((p["alpha"]?.trim()?.toFloatOrNull() ?: 255f) / 255f).coerceIn(0f, 1f)

  /** A `0xAARRGGBB` literal with its alpha scaled by the part's own `alpha`. */
  private fun fade(literal: String, p: Map<String, String>): String {
    val alpha = alpha(p)
    if (alpha >= 1f) return literal
    val color = literal.removePrefix("0x").toLongOrNull(16) ?: return literal
    val a = (((color ushr 24) and 0xFF).toFloat() * alpha).toLong().coerceIn(0L, 255L)
    val faded = (a shl 24) or (color and 0xFFFFFFL)
    return "0x" + faded.toString(16).uppercase().padStart(8, '0')
  }

  /** As watchface-remote's `WatchFaceTime.withHourFormat`: WFF's `hourFormat` forces the hours. */
  private fun withHourFormat(pattern: String, hourFormat: String?): String {
    val (from, to) =
      when (hourFormat) {
        "24" -> 'h' to 'H'
        "12" -> 'H' to 'h'
        else -> return pattern
      }
    var quoted = false
    return buildString {
      for (c in pattern) {
        if (c == '\'') quoted = !quoted
        append(if (!quoted && c == from) to else c)
      }
    }
  }

  /**
   * An inline arc's own box, `shapeWidth` x `shapeHeight` around (`centerX`, `centerY`) inside the
   * part at [box]; null when the arc has none and fills the part.
   */
  private fun inlineArcBox(
    kind: String,
    p: Map<String, String>,
    box: List<Pair<String?, String>>,
  ): List<Pair<String?, String>>? {
    if (kind != "ARC") return null
    val w = p["shapeWidth"]?.toFloatOrNull() ?: return null
    val h = p["shapeHeight"]?.toFloatOrNull() ?: return null
    val x = box[0].second.removeSuffix("f").toFloatOrNull() ?: 0f
    val y = box[1].second.removeSuffix("f").toFloatOrNull() ?: 0f
    val cx = p["centerX"]?.toFloatOrNull() ?: 0f
    val cy = p["centerY"]?.toFloatOrNull() ?: 0f
    return listOf(x + cx - w / 2f, y + cy - h / 2f, w, h).map {
      null to floatLiteral(it.toString())
    }
  }

  private fun argb(text: String): String? {
    val hex = text.trim().removePrefix("#")
    if (hex.toLongOrNull(16) == null) return null
    return when (hex.length) {
      6 -> "0xFF${hex.uppercase()}"
      8 -> "0x${hex.uppercase()}"
      else -> null
    }
  }

  private fun JsonObject.text(name: String): String? =
    when (val property = this[name]) {
      is JsonObject -> (property["value"] as? JsonPrimitive)?.contentOrNull
      is JsonPrimitive -> property.contentOrNull
      else -> null
    }

  /** The WFF attributes read as numbers; a design may author any of them as an expression. */
  private val NUMERIC_ATTRIBUTES =
    listOf(
      "x",
      "y",
      "width",
      "height",
      "angle",
      "pivotX",
      "pivotY",
      "scaleX",
      "scaleY",
      "alpha",
      "centerX",
      "centerY",
      "startAngle",
      "endAngle",
      "startX",
      "startY",
      "endX",
      "endY",
      "cornerRadiusX",
      "cornerRadiusY",
      "thickness",
      "fontSize",
    )

  private fun Map<String, String>.number(name: String): String? =
    this[name]?.trim()?.takeIf { it.toDoubleOrNull() != null }

  private fun Map<String, String>.float(name: String): String? = number(name)?.let(::floatLiteral)

  private fun floatLiteral(number: String): String {
    val value = number.toDouble()
    val whole = value.toLong()
    return if (value == whole.toDouble()) "${whole}f" else "${value.toFloat()}f"
  }

  private fun String.toIntLiteral(): String = toDouble().toInt().toString()

  private fun kotlinString(text: String): String =
    "\"" +
      text.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$").replace("\n", "\\n") +
      "\""

  /** The flat `{"name":"value",…}` object a builtin keeps in `wffExtras`. */
  private fun extras(json: String?): Map<String, String> {
    if (json.isNullOrBlank()) return emptyMap()
    return Regex(""""([^"\\]+)"\s*:\s*"((?:[^"\\]|\\.)*)"""").findAll(json).associate {
      it.groupValues[1] to it.groupValues[2].replace("\\\"", "\"").replace("\\\\", "\\")
    }
  }
}
