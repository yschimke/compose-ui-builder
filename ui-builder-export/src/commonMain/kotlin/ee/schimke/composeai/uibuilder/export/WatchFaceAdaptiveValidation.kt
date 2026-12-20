package ee.schimke.composeai.uibuilder.export

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Checks an `rc-watchface` design's layout states (watchface-tools'
 * `docs/design/adaptive-layout.md` §4.4) across their transitions, not only at rest: each state's
 * progress is sampled from 0 to 1, and every pair of states over an 11 × 11 grid, with the same
 * pose math watchface-remote plays (smoothstep windows, a higher state holding a lower one back).
 * It reports what a state changes: content a pose moves off the round face, into other content or
 * into the system's strip, text it shrinks too small or leaves half faded, and transitions longer
 * or shorter than the host contract.
 *
 * Boxes are a node's own box: a text's box, a complication slot's, an expanded card's. A failure
 * the face already has at rest is the design's choice, not the state's, and is not reported here.
 */
object WatchFaceAdaptiveValidation {
  enum class Severity {
    ERROR,
    WARNING,
  }

  data class Finding(
    val severity: Severity,
    val code: String,
    val message: String,
    val nodeId: String? = null,
    /**
     * Where in each state's transition this was found, by state id: the progress from its first
     * failing sample to its last, from the samples that move that state alone. Empty for a check
     * that is not sampled (a duration) or that failed only with states blended.
     */
    val ranges: Map<String, ClosedFloatingPointRange<Float>> = emptyMap(),
    /** The other nodes the finding involves (an overlap's second box), so either can show it. */
    val related: List<String> = emptyList(),
  )

  const val SAFE_AREA = "ADAPTIVE_SAFE_AREA"
  const val OVERLAP = "ADAPTIVE_OVERLAP"
  const val INSET_CLEARANCE = "ADAPTIVE_INSET_CLEARANCE"
  const val TEXT_SIZE = "ADAPTIVE_TEXT_SIZE"
  const val HALF_FADED = "ADAPTIVE_HALF_FADED"
  const val DURATION = "ADAPTIVE_DURATION"
  const val ORDERING = "ADAPTIVE_ORDERING"

  /** How far inside a round face's edge content stays: 12 px on a 450 px face. */
  const val SAFE_MARGIN = 12f

  /** The gap two content boxes keep at every sample. */
  const val MIN_GAP = 8f

  /** The smallest text a pose may leave legible: about 12 sp on a 227 dp, 450 px face. */
  const val MIN_TEXT = 24f

  private const val INSET = "inset.bottom"
  private const val STEPS = 60
  private const val GRID = 10

  /** Every finding for [document], most serious first; empty for a face with no layout states. */
  fun findings(document: UiBuilderDocument): List<Finding> {
    val scene = document.roots.singleOrNull()?.let(document.nodes::get) ?: return emptyList()
    if (scene.componentId != WatchFaceXmlExporter.SCENE) return emptyList()
    val face = Face.of(document, scene) ?: return emptyList()
    val found = linkedMapOf<Pair<String, String?>, Finding>()
    val ranges =
      mutableMapOf<Pair<String, String?>, MutableMap<String, ClosedFloatingPointRange<Float>>>()
    fun report(finding: Finding, sample: Map<String, Float> = emptyMap()) {
      // One finding per check and node (per pair, for an overlap, so each participant keeps its
      // own ranges): an error outranks a warning of the same check.
      val key =
        finding.code to
          (listOfNotNull(finding.nodeId) + finding.related).joinToString(" ").ifEmpty { null }
      val existing = found[key]
      if (
        existing == null ||
          (existing.severity == Severity.WARNING && finding.severity == Severity.ERROR)
      ) {
        found[key] = finding
      }
      // A sample that moves one state alone places the finding on that state's timeline; a
      // setting's session rises with it, so that sample is the setting's.
      val moving =
        sample
          .filterValues { it > 0f }
          .let { m ->
            if (m.size == 2 && EDITING in m && m.keys.any { editingSetting(it) != null })
              m - EDITING
            else m
          }
      if (moving.size == 1) {
        val (state, p) = moving.entries.single()
        val spans = ranges.getOrPut(key) { mutableMapOf() }
        spans[state] = spans[state]?.let { minOf(it.start, p)..maxOf(it.endInclusive, p) } ?: p..p
      }
    }
    face.durations().forEach { report(it) }
    val rest = face.boxes(emptyMap())
    for (sample in face.samples()) {
      val settled = sample.values.all { it == 0f || it == 1f }
      face.check(sample, face.boxes(sample), rest, settled) { report(it, sample) }
    }
    face.insetClearance { finding, sample -> report(finding, sample) }
    return found
      .map { (key, finding) -> finding.copy(ranges = ranges[key].orEmpty()) }
      .sortedBy { it.severity.ordinal }
  }

  /**
   * Each content box at [sample] (state id to progress) as left, top, right, bottom and text size,
   * by node id: what the checks see, for tests.
   */
  internal fun boxesAt(
    document: UiBuilderDocument,
    sample: Map<String, Float>,
  ): Map<String, List<Float>> {
    val scene = document.roots.singleOrNull()?.let(document.nodes::get) ?: return emptyMap()
    val face = Face.of(document, scene) ?: return emptyMap()
    return face.boxes(sample).associate {
      it.id to listOf(it.left, it.top, it.right, it.bottom, it.textSize)
    }
  }

  /**
   * A node's box in face pixels, its text size (0 when not text) and its opacity (0..1). [collides]
   * is false for text a complication slot owns: the slot's own box stands for it. [mover] is the
   * posed node that moves it (itself or its nearest posed ancestor), with where each state's window
   * starts for it.
   */
  private data class Box(
    val id: String,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val textSize: Float,
    val alpha: Float,
    val collides: Boolean = true,
    val mover: Mover? = null,
  ) {
    fun sameGeometry(other: Box?): Boolean =
      other != null &&
        left == other.left &&
        top == other.top &&
        right == other.right &&
        bottom == other.bottom &&
        textSize == other.textSize &&
        alpha == other.alpha

    fun gap(other: Box): Float {
      val dx = max(other.left - right, left - other.right)
      val dy = max(other.top - bottom, top - other.bottom)
      return if (dx < 0f && dy < 0f) max(dx, dy) else max(dx, dy).coerceAtLeast(0f)
    }

    fun intersects(other: Box): Boolean =
      left < other.right && other.left < right && top < other.bottom && other.top < bottom

    override fun toString(): String =
      "${format(left)},${format(top)} ${format(right - left)}×${format(bottom - top)}"
  }

  /** The posed node that moves a box, and where each state's window starts for it. */
  private data class Mover(val id: String, val starts: Map<String, Float>)

  /**
   * Where a group places its children, as an affine map from its box to its parent's: `x' = a·x +
   * c·y + e`, `y' = b·x + d·y + f`.
   */
  private data class Place(
    val a: Float,
    val b: Float,
    val c: Float,
    val d: Float,
    val e: Float,
    val f: Float,
  ) {
    fun apply(x: Float, y: Float): Pair<Float, Float> = (a * x + c * y + e) to (b * x + d * y + f)

    /**
     * How much it scales text: its smaller singular value, so a squashed text reads at its short
     * side. Taken from the combined placement, as nested scales can cancel out.
     */
    val textScale: Float
      get() {
        val sum = a * a + b * b + c * c + d * d
        val det = a * d - b * c
        val root = sqrt(max(0f, sum * sum - 4f * det * det))
        return sqrt(max(0f, (sum - root) / 2f))
      }

    /** This placement after [inner]: [inner] applies first. */
    fun then(inner: Place): Place =
      Place(
        a * inner.a + c * inner.b,
        b * inner.a + d * inner.b,
        a * inner.c + c * inner.d,
        b * inner.c + d * inner.d,
        a * inner.e + c * inner.f + e,
        b * inner.e + d * inner.f + f,
      )

    companion object {
      fun translate(x: Float, y: Float) = Place(1f, 0f, 0f, 1f, x, y)

      /**
       * A group's placement as watchface-remote applies it: translate to ([x], [y]), then rotate by
       * [degrees] and scale by ([sx], [sy]), both about the pivot ([px], [py]) in its box.
       */
      fun group(
        x: Float,
        y: Float,
        degrees: Float,
        sx: Float,
        sy: Float,
        px: Float,
        py: Float,
      ): Place {
        val r = degrees * (kotlin.math.PI.toFloat() / 180f)
        val cos = kotlin.math.cos(r)
        val sin = kotlin.math.sin(r)
        // T(x, y) · T(pivot) · R · S · T(-pivot)
        val a = cos * sx
        val b = sin * sx
        val c = -sin * sy
        val d = cos * sy
        val e = x + px - (a * px + c * py)
        val f = y + py - (b * px + d * py)
        return Place(a, b, c, d, e, f)
      }
    }
  }

  private class Pose(
    val state: String,
    val x: Float?,
    val y: Float?,
    val scale: Float?,
    val alpha: Float?,
    val start: Float,
    val end: Float,
  )

  private class Face(
    val document: UiBuilderDocument,
    val scene: UiBuilderNode,
    val width: Float,
    val height: Float,
    val round: Boolean,
    /** The states the design names, highest priority first. */
    val states: List<String>,
    val insetAuthored: Float,
    val insetMillis: Int,
    val expandedMillis: Int,
  ) {
    fun props(node: UiBuilderNode) = WatchFaceXmlExporter.Props(node, mutableListOf())

    val branches = WatchFaceRemoteComposeExporter.Branches(document, scene)

    fun children(node: UiBuilderNode, slot: String? = null): List<UiBuilderNode> =
      (if (slot != null) node.slots[slot].orEmpty() else node.slots.values.flatten()).mapNotNull(
        document.nodes::get,
      )

    fun poses(node: UiBuilderNode): List<Pose> =
      children(node)
        .filter { it.componentId == STATE_VARIANT }
        .mapNotNull { v ->
          val p = props(v)
          val state = p.text("state")?.trim()?.takeIf { it in states } ?: return@mapNotNull null
          val start = p.float("windowStart") ?: 0f
          val end = p.float("windowEnd") ?: 1f
          val valid = start in 0f..1f && end in 0f..1f && start < end
          Pose(
            state,
            p.float("x"),
            p.float("y"),
            p.float("scale"),
            p.float("alpha")?.let { (it / 255f).coerceIn(0f, 1f) },
            if (valid) start else 0f,
            if (valid) end else 1f,
          )
        }

    /** A state's eased stage over a window, as watchface-remote's smoothstep. */
    fun stage(p: Float, start: Float = 0f, end: Float = 1f): Float {
      val t = ((p - start) / (end - start)).coerceIn(0f, 1f)
      return t * t * (3f - 2f * t)
    }

    /** A property's value from [rest] across [poses] at [sample], gated by priority. */
    fun posed(
      rest: Float,
      poses: List<Pose>,
      sample: Map<String, Float>,
      pick: (Pose) -> Float?,
    ): Float {
      var value = rest
      var held = 1f
      for (state in ranked(poses)) {
        val pose = poses.firstOrNull { it.state == state }
        val p = sample[state] ?: 0f
        val e = if (pose != null) stage(p, pose.start, pose.end) else stage(p)
        pose?.let(pick)?.let { value += held * e * (it - rest) }
        held *= 1f - e
      }
      return value
    }

    /**
     * [states] in the order a node with [poses] blends them, as watchface-remote ranks them: the
     * editing settings it has a pose for, then the session, then the settings it has none for, so a
     * setting's pose holds the session's back; every other state in its own order.
     */
    fun ranked(poses: List<Pose>): List<String> {
      val posed = poses.map { it.state }.toSet()
      return states.sortedBy {
        when {
          editingSetting(it) != null -> if (it in posed) 0 else 2
          it == EDITING -> 1
          else -> 3
        }
      }
    }

    /** [state]'s gated stage over a window, as an expandable slot's morph and fades take it. */
    fun gated(state: String, sample: Map<String, Float>, start: Float, end: Float): Float {
      var held = 1f
      for (s in states) {
        val p = sample[s] ?: 0f
        if (s == state) return held * stage(p, start, end)
        held *= 1f - stage(p)
      }
      return 0f
    }

    /** Every content box at [sample]: texts, complication slots and expanded cards. */
    fun boxes(sample: Map<String, Float>): List<Box> {
      val out = mutableListOf<Box>()
      val visited = mutableSetOf<String>()
      fun walk(
        node: UiBuilderNode,
        slot: String?,
        places: List<Place>,
        boxW: Float,
        boxH: Float,
        alpha: Float,
        mover: Mover?,
        owned: Boolean,
      ) {
        for (child in children(node, slot)) {
          if (!visited.add(child.id)) continue
          // A condition or a scene configuration draws only the branch the source export writes.
          branches.drawn(child)?.let { drawn ->
            val list =
              UiBuilderNode(
                child.id + "#drawn",
                "",
                slots = mapOf("content" to drawn.map { it.id }),
              )
            walk(list, "content", places, boxW, boxH, alpha, mover, owned)
            continue
          }
          val p = props(child)
          if (
            child.componentId == STATE_VARIANT || child.componentId == WatchFaceXmlExporter.VARIANT
          )
            continue
          val w = p.float("width") ?: boxW
          val h = p.float("height") ?: boxH
          val x = p.float("x") ?: 0f
          val y = p.float("y") ?: 0f
          val own = alpha * ((p.float("alpha") ?: 255f) / 255f).coerceIn(0f, 1f)
          val moves = moverOf(child) ?: mover
          when (child.componentId) {
            EXPANDABLE_SLOT ->
              expandable(child, places, own, sample, moves, out) { parent, slotName, at, a, m ->
                walk(parent, slotName, at, w, h, a, m, owned = true)
              }
            WatchFaceXmlExporter.COMPLICATION_SLOT -> {
              if (drawsNothing(child)) continue
              val at = places + placeOf(child, x, y, w, h, sample)
              val shown = own * alphaOf(child, sample)
              out += box(child.id, at, 0f, 0f, w, h, 0f, shown, !owned, moves)
              // The layout the watch shows before the user picks: its text scales and fades with
              // it.
              layoutOf(child)?.let { walk(it, "content", at, w, h, shown, moves, owned = true) }
            }
            WatchFaceXmlExporter.GROUP -> {
              val at = places + placeOf(child, x, y, w, h, sample)
              walk(child, null, at, w, h, own * alphaOf(child, sample), moves, owned)
            }
            else -> {
              // The sizes the source export writes when a design states none.
              val size =
                p.float("fontSize")
                  ?: when (child.componentId) {
                    WatchFaceXmlExporter.PART_TEXT -> 32f
                    WatchFaceXmlExporter.TIME_TEXT -> 48f
                    else -> 0f
                  }
              if (size > 0f) {
                // The source export draws a part in a group of its own static angle and scale.
                val part =
                  Place.group(
                    x,
                    y,
                    p.float("angle") ?: 0f,
                    p.float("scaleX") ?: 1f,
                    p.float("scaleY") ?: 1f,
                    (p.float("pivotX") ?: 0.5f) * w,
                    (p.float("pivotY") ?: 0.5f) * h,
                  )
                out += box(child.id, places + part, 0f, 0f, w, h, size, own, !owned, moves)
              }
              // A digital clock's texts fill its box, placed by the clock's own angle and scale and
              // any pose on it, as the source export wraps a clock in a group.
              val place = placeOf(child, x, y, w, h, sample)
              walk(child, null, places + place, w, h, own * alphaOf(child, sample), moves, owned)
            }
          }
        }
      }
      walk(scene, "content", emptyList(), width, height, 1f, null, owned = false)
      return out
    }

    /** The posed node [node] is, with its windows' starts, or null when it has no pose. */
    fun moverOf(node: UiBuilderNode): Mover? =
      poses(node)
        .takeIf { it.isNotEmpty() }
        ?.let { poses ->
          Mover(node.id, poses.associate { it.state to it.start })
        }

    /** Whether [slot] draws nothing: an EMPTY default type with no layout for it, as exported. */
    fun drawsNothing(slot: UiBuilderNode): Boolean =
      layoutOf(slot) == null && defaultType(slot) == "EMPTY"

    fun defaultType(slot: UiBuilderNode): String {
      val p = props(slot)
      return p.text("defaultSystemProviderType")?.takeIf { it.isNotBlank() }
        ?: p.text("supportedTypes")?.split(' ')?.firstOrNull { it.isNotBlank() }
        ?: "SHORT_TEXT"
    }

    /** A slot's layout for its default type, as the watch shows it before the user picks one. */
    fun layoutOf(slot: UiBuilderNode): UiBuilderNode? {
      val type = defaultType(slot)
      val layouts =
        children(slot, "variants").filter { it.componentId == WatchFaceXmlExporter.COMPLICATION }
      return layouts.firstOrNull { props(it).text("type") == type }
        ?: layouts.firstOrNull { props(it).text("type").isNullOrBlank() }
    }

    fun placeOf(
      node: UiBuilderNode,
      x: Float,
      y: Float,
      w: Float,
      h: Float,
      sample: Map<String, Float>,
    ): Place {
      val p = props(node)
      val poses = poses(node)
      // A pose's scale replaces the node's own `scaleX` and `scaleY`, as watchface-remote blends
      // it.
      return Place.group(
        posed(x, poses, sample) { it.x },
        posed(y, poses, sample) { it.y },
        p.float("angle") ?: 0f,
        posed(p.float("scaleX") ?: 1f, poses, sample) { it.scale },
        posed(p.float("scaleY") ?: 1f, poses, sample) { it.scale },
        (p.float("pivotX") ?: 0.5f) * w,
        (p.float("pivotY") ?: 0.5f) * h,
      )
    }

    fun alphaOf(node: UiBuilderNode, sample: Map<String, Float>): Float =
      posed(1f, poses(node), sample) { it.alpha }.coerceIn(0f, 1f)

    /** An expandable slot: its compact slot until the card grows, then the card's box. */
    fun expandable(
      node: UiBuilderNode,
      places: List<Place>,
      alpha: Float,
      sample: Map<String, Float>,
      mover: Mover?,
      out: MutableList<Box>,
      walkInside: (UiBuilderNode, String, List<Place>, Float, Mover?) -> Unit,
    ) {
      val slot =
        children(node, "compact").firstOrNull {
          it.componentId == WatchFaceXmlExporter.COMPLICATION_SLOT
        } ?: return
      // An EMPTY slot with no layout draws nothing compact, but the card still grows from its box.
      val empty = drawsNothing(slot)
      val sp = props(slot)
      val slotId = sp.int("slotId") ?: 0
      val state = "complication.$slotId.expanded"
      val x = sp.float("x") ?: 0f
      val y = sp.float("y") ?: 0f
      val w = sp.float("width") ?: 0f
      val h = sp.float("height") ?: 0f
      val place = placeOf(slot, x, y, w, h, sample)
      val moves = moverOf(slot) ?: mover
      // The compact slot's own opacity, as the source export's slot fades or omits it.
      val slotOwn = ((sp.float("alpha") ?: 255f) / 255f).coerceIn(0f, 1f)
      val slotAlpha = alpha * slotOwn * alphaOf(slot, sample)
      val compact = box(slot.id, places + place, 0f, 0f, w, h, 0f, slotAlpha, true, moves)
      // The compact layout's text fades out over [0.25, 0.45] as the card arrives.
      val compactShown = slotAlpha * (1f - gated(state, sample, 0.25f, 0.45f))
      layoutOf(slot)?.let { walkInside(it, "content", places + place, compactShown, moves) }
      val morph = gated(state, sample, 0.35f, 0.85f)
      // The cue (the slot's shape) does not fade: it shrinks with the box from the slot's rect into
      // a badge cueSize wide at (cueX, cueY) in the card, about the slot's top left corner.
      if (children(node, "cue").isNotEmpty()) {
        val np = props(node)
        val (left, top) = place.apply(0f, 0f)
        val size = np.float("cueSize") ?: 64f
        val scale = 1f + morph * ((if (w > 0f) size / w else 1f) - 1f)
        val cardLeft = (np.float("cardX") ?: x) + (np.float("cueX") ?: 20f)
        val cardTop = (np.float("cardY") ?: y) + (np.float("cueY") ?: 20f)
        val cue =
          Place.group(
            morph * (cardLeft - left),
            morph * (cardTop - top),
            0f,
            scale,
            scale,
            left,
            top,
          )
        walkInside(node, "cue", places + cue, alpha, moves)
      }
      if (morph <= 0f) {
        if (!empty) out += compact
        return
      }
      val p = props(node)
      val cardX = p.float("cardX") ?: x
      val cardY = p.float("cardY") ?: y
      val cardW = p.float("cardWidth") ?: w
      val cardH = p.float("cardHeight") ?: h
      // The card in face pixels, through the same transforms as every other box.
      val card = box(node.id, places, cardX, cardY, cardW, cardH, 0f, alpha)
      fun lerp(a: Float, b: Float) = a + (b - a) * morph
      out +=
        Box(
          node.id,
          lerp(compact.left, card.left),
          lerp(compact.top, card.top),
          lerp(compact.right, card.right),
          lerp(compact.bottom, card.bottom),
          0f,
          alpha,
          mover = Mover(node.id, mapOf(state to 0.35f)),
        )
      // The card's own content, laid out at its full size, fades in over [0.75, 1].
      val shown = alpha * gated(state, sample, 0.75f, 1f)
      walkInside(node, "expanded", places + Place.translate(cardX, cardY), shown, moves)
    }

    /** A box at ([x], [y]), [w] × [h] in the innermost place of [places], in face pixels. */
    fun box(
      id: String,
      places: List<Place>,
      x: Float,
      y: Float,
      w: Float,
      h: Float,
      text: Float,
      alpha: Float,
      collides: Boolean = true,
      mover: Mover? = null,
    ): Box {
      // Every corner, innermost place first; a turned box is checked by its upright bounds.
      // The places composed, outermost first, so the text scale reads the combined map.
      val combined = places.fold(Place.translate(0f, 0f)) { outer, inner -> outer.then(inner) }
      val corners =
        listOf(x to y, x + w to y, x to y + h, x + w to y + h).map { (cx, cy) ->
          combined.apply(cx, cy)
        }
      val scale = combined.textScale
      return Box(
        id,
        corners.minOf { it.first },
        corners.minOf { it.second },
        corners.maxOf { it.first },
        corners.maxOf { it.second },
        text * scale,
        alpha,
        collides,
        mover,
      )
    }

    /** Each state alone from 0 to 1, and every pair of states over an 11 × 11 grid. */
    fun samples(): Sequence<Map<String, Float>> = sequence {
      // A setting is only on in a session: the host's session rises with it.
      fun withSession(sample: Map<String, Float>): Map<String, Float> {
        val setting =
          sample.entries.filter { editingSetting(it.key) != null }.maxOfOrNull { it.value }
        return if (setting == null || EDITING in sample) sample else sample + (EDITING to setting)
      }
      for (s in states) for (k in 1..STEPS) yield(withSession(mapOf(s to k / STEPS.toFloat())))
      val settings = states.filter { editingSetting(it) != null }
      // The editor opens first and then moves to a setting: each setting in an open session.
      for (s in settings) for (k in 1..STEPS) yield(mapOf(EDITING to 1f, s to k / STEPS.toFloat()))
      for (i in states.indices) for (j in i + 1 until states.size) {
        // The session with a setting is sampled above; two settings only cross-fade, below.
        if (editingTier(states[i]) && editingTier(states[j])) continue
        for (a in 0..GRID) for (b in 0..GRID) {
          if (a == 0 || b == 0) continue
          yield(
            withSession(mapOf(states[i] to a / GRID.toFloat(), states[j] to b / GRID.toFloat())),
          )
        }
      }
      // Stepping from one setting to the next, as the editor does, in the open session.
      for (i in settings.indices) for (j in settings.indices) {
        if (i == j) continue
        for (k in 1 until GRID) {
          val t = k / GRID.toFloat()
          yield(mapOf(EDITING to 1f, settings[i] to 1f - t, settings[j] to t))
        }
      }
    }

    fun describe(sample: Map<String, Float>): String =
      sample.entries.joinToString(" and ") { (s, p) ->
        if (p == 1f) "in `$s`" else "at ${(p * 100).toInt()}% of `$s`"
      }

    fun check(
      sample: Map<String, Float>,
      boxes: List<Box>,
      rest: List<Box>,
      settled: Boolean,
      report: (Finding) -> Unit,
    ) {
      val at = describe(sample)
      val restById = rest.associateBy { it.id }
      val severity = if (settled) Severity.ERROR else Severity.WARNING
      for (box in boxes) {
        val was = restById[box.id]
        if (box.sameGeometry(was)) continue
        if (
          round && box.collides && box.alpha > 0.05f && !inside(box) && (was == null || inside(was))
        ) {
          report(
            Finding(
              severity,
              SAFE_AREA,
              "`${box.id}` leaves the round face's safe area $at: its box $box reaches past " +
                "${format(width / 2f - SAFE_MARGIN)} px from the centre. Move or shrink its pose.",
              box.id,
            ),
          )
        }
        if (
          box.textSize > 0f &&
            box.alpha > 0.5f &&
            box.textSize < MIN_TEXT &&
            (was == null || was.textSize >= MIN_TEXT)
        ) {
          report(
            Finding(
              severity,
              TEXT_SIZE,
              "`${box.id}` shrinks to ${format(box.textSize)} px text $at, below the " +
                "${format(MIN_TEXT)} px a watch reads; scale it less or hide it in this state.",
              box.id,
            ),
          )
        }
        if (settled && box.textSize > 0f && box.alpha > 0.05f && box.alpha < 0.5f) {
          report(
            Finding(
              Severity.WARNING,
              HALF_FADED,
              "`${box.id}` is half-faded text $at (opacity ${format(box.alpha)}): fade it out " +
                "or keep it legible.",
              box.id,
            ),
          )
        }
      }
      // Overlap: content a state moves into other content, which did not touch it at rest.
      val visible = boxes.filter { it.alpha > 0.05f && it.collides }
      for (i in visible.indices) for (j in i + 1 until visible.size) {
        val a = visible[i]
        val b = visible[j]
        val restA = restById[a.id]
        val restB = restById[b.id]
        if (a.sameGeometry(restA) && b.sameGeometry(restB)) continue
        val restGap = restA?.let { ra -> restB?.let(ra::gap) }
        val gap = a.gap(b)
        if (a.intersects(b) && (restGap == null || restGap > 0f)) {
          val hint =
            if (settled) null
            else ordering(a, b, sample, restById) ?: ordering(b, a, sample, restById)
          if (hint != null) {
            report(hint)
            continue
          }
          report(
            Finding(
              severity,
              OVERLAP,
              "`${a.id}` and `${b.id}` overlap $at ($a and $b). Stage their windows so one " +
                "makes room first, or move a pose.",
              a.id,
              related = listOf(b.id),
            ),
          )
        } else if (settled && gap < MIN_GAP && (restGap == null || restGap >= MIN_GAP)) {
          report(
            Finding(
              Severity.WARNING,
              OVERLAP,
              "`${a.id}` and `${b.id}` come within ${format(gap)} px $at; keep content " +
                "${format(MIN_GAP)} px apart.",
              a.id,
              related = listOf(b.id),
            ),
          )
        }
      }
    }

    /**
     * "Make room first" (§4.4.7): [moving] grows into [waiting]'s rest box while [waiting] is still
     * at rest because its own window in a sampled state has not started. Null when that is not why
     * they meet.
     */
    fun ordering(
      moving: Box,
      waiting: Box,
      sample: Map<String, Float>,
      restById: Map<String, Box>,
    ): Finding? {
      if (moving.sameGeometry(restById[moving.id]) || !waiting.sameGeometry(restById[waiting.id])) {
        return null
      }
      val mover = moving.mover ?: return null
      val held = waiting.mover ?: return null
      if (mover.id == held.id) return null
      val (state, start) =
        sample.entries.firstNotNullOfOrNull { (s, p) ->
          held.starts[s]?.takeIf { p < it && it > (mover.starts[s] ?: 0f) }?.let { s to it }
        } ?: return null
      return Finding(
        Severity.WARNING,
        ORDERING,
        "make room first: `${mover.id}` moves `${moving.id}` into `${waiting.id}` at " +
          "${((sample[state] ?: 0f) * 100).toInt()}% of `$state`, before `${held.id}` starts " +
          "moving at ${(start * 100).toInt()}%. Start `${held.id}` earlier or delay `${mover.id}`.",
        held.id,
      )
    }

    /** Content left in the system's strip, at the authored inset and below it. */
    /** [report] hears each finding with the inset sample it was found at. */
    fun insetClearance(report: (Finding, Map<String, Float>) -> Unit) {
      if (INSET !in states) return
      for (v in listOf(insetAuthored, 100f, 50f).distinct().filter { it in 0f..insetAuthored }) {
        val strip = height - v
        val sample = mapOf(INSET to v / insetAuthored)
        for (box in boxes(sample)) {
          if (!box.collides || box.alpha <= 0.05f || box.bottom <= strip) continue
          report(
            Finding(
              Severity.ERROR,
              INSET_CLEARANCE,
              "`${box.id}` is under the system's ${format(v)} px bottom strip " +
                "(y ≥ ${format(strip)}): its box $box. Move it above the strip in `$INSET`.",
              box.id,
            ),
            sample,
          )
        }
      }
    }

    fun durations(): List<Finding> = buildList {
      if (INSET in states && insetMillis > 250) {
        add(
          Finding(
            Severity.WARNING,
            DURATION,
            "the bottom inset takes $insetMillis ms; keep it to 250 ms or less, so content " +
              "clears before the system's strip (about 300 ms) arrives.",
          ),
        )
      }
      if (states.any { EXPANDED.matches(it) } && expandedMillis !in 200..600) {
        add(
          Finding(
            Severity.WARNING,
            DURATION,
            "an expanded slot takes $expandedMillis ms; keep it between 200 and 600 ms.",
          ),
        )
      }
    }

    fun inside(box: Box): Boolean {
      val cx = width / 2f
      val cy = height / 2f
      val r = min(width, height) / 2f - SAFE_MARGIN
      return listOf(
          box.left to box.top,
          box.right to box.top,
          box.left to box.bottom,
          box.right to box.bottom,
        )
        .all { (x, y) -> sqrt((x - cx) * (x - cx) + (y - cy) * (y - cy)) <= r + 0.5f }
    }

    companion object {
      fun of(document: UiBuilderDocument, scene: UiBuilderNode): Face? {
        val probe = Face(document, scene, 0f, 0f, false, emptyList(), 0f, 0, 0)
        val named =
          document.nodes.values.mapNotNull {
            when (it.componentId) {
              STATE_VARIANT -> probe.props(it).text("state")?.trim()
              EXPANDABLE_SLOT ->
                probe
                  .children(it, "compact")
                  .firstOrNull { c -> c.componentId == WatchFaceXmlExporter.COMPLICATION_SLOT }
                  ?.let { c -> "complication.${probe.props(c).int("slotId") ?: 0}.expanded" }
              else -> null
            }
          }
        val expanded =
          named
            .mapNotNull { EXPANDED.matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() }
            .distinct()
            .sorted()
        val settings = named.mapNotNull(::editingSetting).distinct().sorted()
        // Highest priority first: the editing session, its settings, the inset, expanded slots.
        val states =
          listOfNotNull(EDITING.takeIf { it in named }) +
            settings.map { "editing.setting.$it" } +
            listOfNotNull(INSET.takeIf { it in named }) +
            expanded.map { "complication.$it.expanded" }
        if (states.isEmpty()) return null
        val sp = probe.props(scene)
        val declared =
          document.nodes.values.firstOrNull { it.componentId == LAYOUT_STATES }?.let(probe::props)
        val width = sp.float("width") ?: WatchFaceXmlExporter.DEFAULT_SIZE.toFloat()
        val height = sp.float("height") ?: WatchFaceXmlExporter.DEFAULT_SIZE.toFloat()
        return Face(
          document,
          scene,
          width,
          height,
          (sp.text("clipShape") ?: "CIRCLE").equals("CIRCLE", ignoreCase = true),
          states,
          declared?.float("insetBottom")?.takeIf { it > 0f } ?: 150f,
          declared?.int("insetDurationMs") ?: 250,
          declared?.int("expandedDurationMs") ?: 450,
        )
      }
    }
  }

  private const val STATE_VARIANT = "rc/state-variant"
  private const val LAYOUT_STATES = "rc/layout-states"
  private const val EXPANDABLE_SLOT = "rc/expandable-slot"
  private val EXPANDED = Regex("""complication\.(\d+)\.expanded""")
  private const val EDITING = "editing"
  private val SETTING = Regex("""editing\.setting\.(\d+)""")

  /** The index of an `editing.setting.<i>` state id, or null for another id. */
  private fun editingSetting(id: String): Int? =
    SETTING.matchEntire(id)?.groupValues?.get(1)?.toIntOrNull()

  /** Whether [id] is the editing session or one of its settings: one tier, none gating another. */
  private fun editingTier(id: String): Boolean = id == EDITING || editingSetting(id) != null

  private fun WatchFaceXmlExporter.Props.float(name: String): Float? =
    if (has(name)) number(name)?.toFloatOrNull() else null

  private fun format(value: Float): String {
    val rounded = (value * 10f).toInt() / 10f
    return if (rounded == rounded.toInt().toFloat()) rounded.toInt().toString()
    else rounded.toString()
  }
}
