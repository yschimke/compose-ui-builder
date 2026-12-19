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
  )

  const val SAFE_AREA = "ADAPTIVE_SAFE_AREA"
  const val OVERLAP = "ADAPTIVE_OVERLAP"
  const val INSET_CLEARANCE = "ADAPTIVE_INSET_CLEARANCE"
  const val TEXT_SIZE = "ADAPTIVE_TEXT_SIZE"
  const val HALF_FADED = "ADAPTIVE_HALF_FADED"
  const val DURATION = "ADAPTIVE_DURATION"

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
    fun report(finding: Finding) {
      val key = finding.code to finding.nodeId
      val existing = found[key]
      // One finding per check and node: an error outranks a warning of the same check.
      if (
        existing == null ||
          (existing.severity == Severity.WARNING && finding.severity == Severity.ERROR)
      ) {
        found[key] = finding
      }
    }
    face.durations().forEach(::report)
    val rest = face.boxes(emptyMap())
    for (sample in face.samples()) {
      val settled = sample.values.all { it == 0f || it == 1f }
      face.check(sample, face.boxes(sample), rest, settled, ::report)
    }
    face.insetClearance(::report)
    return found.values.sortedBy { it.severity.ordinal }
  }

  /** A node's box in face pixels, its text size (0 when not text) and its opacity (0..1). */
  private data class Box(
    val id: String,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val textSize: Float,
    val alpha: Float,
  ) {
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

  /** Where a group places its children: offset, then scale about its pivot. */
  private data class Place(
    val x: Float,
    val y: Float,
    val scale: Float,
    val pivotX: Float,
    val pivotY: Float,
  ) {
    fun x(local: Float) = x + pivotX + (local - pivotX) * scale

    fun y(local: Float) = y + pivotY + (local - pivotY) * scale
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
      for (state in states) {
        val pose = poses.firstOrNull { it.state == state }
        val p = sample[state] ?: 0f
        val e = if (pose != null) stage(p, pose.start, pose.end) else stage(p)
        pose?.let(pick)?.let { value += held * e * (it - rest) }
        held *= 1f - e
      }
      return value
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
      fun walk(node: UiBuilderNode, places: List<Place>, boxW: Float, boxH: Float, alpha: Float) {
        for (child in children(node, if (node === scene) "content" else null)) {
          if (!visited.add(child.id)) continue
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
          when (child.componentId) {
            EXPANDABLE_SLOT -> expandable(child, places, own, sample, out)
            WatchFaceXmlExporter.COMPLICATION_SLOT -> {
              val place = placeOf(child, x, y, w, h, sample)
              out += box(child.id, places + place, 0f, 0f, w, h, 0f, own * alphaOf(child, sample))
            }
            WatchFaceXmlExporter.GROUP -> {
              val place = placeOf(child, x, y, w, h, sample)
              walk(child, places + place, w, h, own * alphaOf(child, sample))
            }
            else -> {
              val size = p.float("fontSize") ?: if (child.componentId == TIME_TEXT) 48f else 0f
              if (size > 0f) out += box(child.id, places, x, y, w, h, size, own)
              // A digital clock's texts fill its box.
              walk(child, places + Place(x, y, 1f, 0f, 0f), w, h, own)
            }
          }
        }
      }
      walk(scene, emptyList(), width, height, 1f)
      return out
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
      return Place(
        posed(x, poses, sample) { it.x },
        posed(y, poses, sample) { it.y },
        posed(1f, poses, sample) { it.scale },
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
      out: MutableList<Box>,
    ) {
      val slot =
        children(node, "compact").firstOrNull {
          it.componentId == WatchFaceXmlExporter.COMPLICATION_SLOT
        } ?: return
      val sp = props(slot)
      val slotId = sp.int("slotId") ?: 0
      val state = "complication.$slotId.expanded"
      val x = sp.float("x") ?: 0f
      val y = sp.float("y") ?: 0f
      val w = sp.float("width") ?: 0f
      val h = sp.float("height") ?: 0f
      val place = placeOf(slot, x, y, w, h, sample)
      val compact = box(slot.id, places + place, 0f, 0f, w, h, 0f, alpha * alphaOf(slot, sample))
      val morph = gated(state, sample, 0.35f, 0.85f)
      if (morph <= 0f) {
        out += compact
        return
      }
      val p = props(node)
      fun lerp(a: Float, b: Float) = a + (b - a) * morph
      val cardLeft = places.fold(p.float("cardX") ?: x) { v, it -> it.x(v) }
      val cardTop = places.fold(p.float("cardY") ?: y) { v, it -> it.y(v) }
      val cardRight =
        places.fold((p.float("cardX") ?: x) + (p.float("cardWidth") ?: w)) { v, it -> it.x(v) }
      val cardBottom =
        places.fold((p.float("cardY") ?: y) + (p.float("cardHeight") ?: h)) { v, it -> it.y(v) }
      out +=
        Box(
          node.id,
          lerp(compact.left, cardLeft),
          lerp(compact.top, cardTop),
          lerp(compact.right, cardRight),
          lerp(compact.bottom, cardBottom),
          0f,
          alpha,
        )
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
    ): Box {
      var left = x
      var top = y
      var right = x + w
      var bottom = y + h
      var scale = 1f
      for (place in places.asReversed()) {
        left = place.x(left)
        right = place.x(right)
        top = place.y(top)
        bottom = place.y(bottom)
        scale *= place.scale
      }
      return Box(
        id,
        min(left, right),
        min(top, bottom),
        max(left, right),
        max(top, bottom),
        text * scale,
        alpha,
      )
    }

    /** Each state alone from 0 to 1, and every pair of states over an 11 × 11 grid. */
    fun samples(): Sequence<Map<String, Float>> = sequence {
      for (s in states) for (k in 1..STEPS) yield(mapOf(s to k / STEPS.toFloat()))
      for (i in states.indices) for (j in i + 1 until states.size) {
        for (a in 0..GRID) for (b in 0..GRID) {
          if (a == 0 || b == 0) continue
          yield(mapOf(states[i] to a / GRID.toFloat(), states[j] to b / GRID.toFloat()))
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
        val moved = was == null || was != box
        if (!moved) continue
        if (round && box.alpha > 0.05f && !inside(box) && (was == null || inside(was))) {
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
      val visible = boxes.filter { it.alpha > 0.05f }
      for (i in visible.indices) for (j in i + 1 until visible.size) {
        val a = visible[i]
        val b = visible[j]
        if (restById[a.id] == a && restById[b.id] == b) continue
        if (contains(a, b) || contains(b, a)) continue
        val restGap = restById[a.id]?.let { ra -> restById[b.id]?.let(ra::gap) }
        val gap = a.gap(b)
        if (a.intersects(b) && (restGap == null || restGap > 0f)) {
          report(
            Finding(
              severity,
              OVERLAP,
              "`${a.id}` and `${b.id}` overlap $at ($a and $b). Stage their windows so one " +
                "makes room first, or move a pose.",
              a.id,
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
            ),
          )
        }
      }
    }

    /** Content left in the system's strip, at the authored inset and below it. */
    fun insetClearance(report: (Finding) -> Unit) {
      if (INSET !in states) return
      for (v in listOf(insetAuthored, 100f, 50f).distinct().filter { it in 0f..insetAuthored }) {
        val strip = height - v
        val sample = mapOf(INSET to v / insetAuthored)
        for (box in boxes(sample)) {
          if (box.alpha <= 0.05f || box.bottom <= strip) continue
          report(
            Finding(
              Severity.ERROR,
              INSET_CLEARANCE,
              "`${box.id}` is under the system's ${format(v)} px bottom strip " +
                "(y ≥ ${format(strip)}): its box $box. Move it above the strip in `$INSET`.",
              box.id,
            ),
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
      if (states.any { it != INSET } && expandedMillis !in 200..600) {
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

    /** Whether [outer] wholly holds [inner]: a slot's own text, a card over its slot. */
    fun contains(outer: Box, inner: Box): Boolean =
      inner.left >= outer.left - 0.5f &&
        inner.top >= outer.top - 0.5f &&
        inner.right <= outer.right + 0.5f &&
        inner.bottom <= outer.bottom + 0.5f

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
        val states =
          listOfNotNull(INSET.takeIf { it in named }) + expanded.map { "complication.$it.expanded" }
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
  private const val TIME_TEXT = "wff/time-text"
  private val EXPANDED = Regex("""complication\.(\d+)\.expanded""")

  private fun WatchFaceXmlExporter.Props.float(name: String): Float? =
    if (has(name)) number(name)?.toFloatOrNull() else null

  private fun format(value: Float): String {
    val rounded = (value * 10f).toInt() / 10f
    return if (rounded == rounded.toInt().toFloat()) rounded.toInt().toString()
    else rounded.toString()
  }
}
