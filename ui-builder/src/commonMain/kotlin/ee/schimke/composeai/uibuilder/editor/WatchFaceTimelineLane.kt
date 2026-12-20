package ee.schimke.composeai.uibuilder.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ee.schimke.composeai.uibuilder.export.UiBuilderDocument
import ee.schimke.composeai.uibuilder.export.UiBuilderNode
import ee.schimke.composeai.uibuilder.export.WatchFaceAdaptiveValidation
import ee.schimke.watchface.remote.WatchFaceAdaptive
import ee.schimke.watchface.remote.WatchFaceExpandableDefaults
import ee.schimke.watchface.remote.WatchFaceStates
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** One layout state a design moves in, as its timeline lane offers it. */
internal data class WatchFaceTimelineState(
  val id: String,
  val label: String,
  /** For the inset: the strip height its poses are authored for, which the scrub scales. */
  val insetAuthored: Float = WatchFaceStates.DEFAULT_INSET_BOTTOM,
)

/**
 * One bar of a state's timeline lane: a node that moves in the state, over the part of the state's
 * progress its pose's window covers. [variantId] is the `rc/state-variant` whose `windowStart` and
 * `windowEnd` the bar edits; null for a stage the library fixes (an expandable slot's).
 */
internal data class WatchFaceTimelineBar(
  val variantId: String?,
  val nodeId: String,
  val label: String,
  val start: Float,
  val end: Float,
  /** The validator's failing ranges for this node in this state, and whether any is an error. */
  val failing: List<ClosedFloatingPointRange<Float>> = emptyList(),
  val error: Boolean = false,
)

/**
 * The layout states [this] design moves in, highest priority first: the editing session and each
 * setting a pose names, the inset, then each expandable slot.
 */
internal fun UiBuilderDocument.timelineStates(): List<WatchFaceTimelineState> {
  val tree = remoteWatchFaceTree() ?: return emptyList()
  val adaptive = WatchFaceAdaptive.of(tree)
  val named =
    nodes.values.filter { it.componentId == "rc/state-variant" }.mapNotNull { it.text("state") }
  return buildList {
    adaptive.editing?.let { editing ->
      if (WatchFaceStates.EDITING_ID in named) {
        add(WatchFaceTimelineState(WatchFaceStates.EDITING_ID, "Editing"))
      }
      val settings =
        named
          .mapNotNull { it.removePrefix("editing.setting.").takeIf { i -> i != it }?.toIntOrNull() }
          .distinct()
          .sorted()
      for (index in settings) {
        val name = editing.settings.getOrNull(index) ?: "setting $index"
        add(WatchFaceTimelineState(WatchFaceStates.editingSettingId(index), "Editing $name"))
      }
    }
    adaptive.insetBottom?.let {
      add(WatchFaceTimelineState(WatchFaceStates.INSET_BOTTOM_ID, "Inset", it.authored))
    }
    for (slot in adaptive.expandable) {
      add(WatchFaceTimelineState(WatchFaceStates.expandedId(slot.slot), "Slot ${slot.slot}"))
    }
  }
}

/**
 * The bars of [stateId]'s lane: each `rc/state-variant` for it, under the node it moves, and an
 * expandable slot's fixed stages for its own state, each with where [findings] failed on it.
 */
internal fun UiBuilderDocument.timelineBars(
  stateId: String,
  findings: List<WatchFaceAdaptiveValidation.Finding> = emptyList(),
): List<WatchFaceTimelineBar> {
  val parents = buildMap {
    for (node in nodes.values) for (ids in node.slots.values) for (id in ids) put(id, node.id)
  }
  // A finding names the node the check measured, often the text or part inside the group a pose
  // moves: it belongs to the bar of its nearest ancestor that moves in this state.
  val slot = stateId.removePrefix("complication.").removeSuffix(".expanded").toIntOrNull()
  // The expandable slot that wraps [slot]'s complication, which has fixed bars in its own state.
  fun wrapsSlot(node: UiBuilderNode): Boolean =
    slot != null &&
      node.componentId == "rc/expandable-slot" &&
      node.slots["compact"].orEmpty().mapNotNull(nodes::get).any {
        it.componentId == "wff/complication-slot" &&
          (it.text("slotId")?.toFloatOrNull()?.toInt() ?: 0) == slot
      }
  // Only a node with a bar in this state owns a finding: an expandable slot only in its own state,
  // so in the inset a finding inside one goes on to the group that moves it.
  val owners =
    nodes.values
      .filter {
        (it.componentId == "rc/state-variant" && it.text("state") == stateId) || wrapsSlot(it)
      }
      .mapNotNull { if (it.componentId == "rc/expandable-slot") it.id else parents[it.id] }
      .toSet()
  fun ownerOf(nodeId: String): String? {
    var at: String? = nodeId
    val seen = mutableSetOf<String>()
    while (at != null && seen.add(at)) {
      if (at in owners) return at
      at = parents[at]
    }
    return null
  }
  // An overlap names two nodes, often one still and one moving: it shows on every bar that moves
  // one of them.
  val placed =
    findings
      .filter { stateId in it.ranges }
      .flatMap { finding ->
        (listOfNotNull(finding.nodeId) + finding.related).mapNotNull(::ownerOf).distinct().map {
          it to finding
        }
      }
      .groupBy({ it.first }, { it.second })
  fun failing(nodeId: String): Pair<List<ClosedFloatingPointRange<Float>>, Boolean> {
    val mine = placed[nodeId].orEmpty()
    return mine.mapNotNull { it.ranges[stateId] } to
      mine.any { it.severity == WatchFaceAdaptiveValidation.Severity.ERROR }
  }
  val bars = mutableListOf<WatchFaceTimelineBar>()
  for (node in nodes.values) {
    if (node.componentId != "rc/state-variant" || node.text("state") != stateId) continue
    val owner = parents[node.id] ?: continue
    val changes =
      listOfNotNull(
        node.text("x")?.let { "x $it" },
        node.text("y")?.let { "y $it" },
        node.text("scale")?.let { "scale $it" },
        node.text("alpha")?.let { if (it.toFloatOrNull() == 0f) "fades out" else "alpha $it" },
      )
    val (ranges, error) = failing(owner)
    bars +=
      WatchFaceTimelineBar(
        variantId = node.id,
        nodeId = owner,
        label =
          listOf(owner, changes.joinToString(", ")).filter { it.isNotEmpty() }.joinToString(": "),
        start = node.text("windowStart")?.toFloatOrNull() ?: 0f,
        end = node.text("windowEnd")?.toFloatOrNull() ?: 1f,
        failing = ranges,
        error = error,
      )
  }
  if (slot != null) {
    for (node in nodes.values) {
      if (!wrapsSlot(node)) continue
      val (ranges, error) = failing(node.id)
      for ((label, window) in
        listOf(
          "compact fades" to WatchFaceExpandableDefaults.COMPACT_FADE,
          "card grows" to WatchFaceExpandableDefaults.MORPH,
          "card content" to WatchFaceExpandableDefaults.EXPANDED_FADE,
        )) {
        bars +=
          WatchFaceTimelineBar(
            null,
            node.id,
            "${node.id}: $label",
            window.start,
            window.endInclusive,
            ranges,
            error,
          )
      }
    }
  }
  return bars.sortedWith(compareBy({ it.start }, { it.end }, { it.label }))
}

private fun UiBuilderNode.text(name: String): String? =
  when (val value = properties[name]) {
      is JsonObject -> (value["value"] as? JsonPrimitive)?.contentOrNull
      is JsonPrimitive -> value.contentOrNull
      else -> null
    }
    ?.trim()
    ?.takeIf { it.isNotEmpty() }

/** A window rounded for the design: two places, as a designer types one. */
internal fun timelineDraft(value: Float): String =
  ((value.coerceIn(0f, 1f) * 100f).roundToInt() / 100f).toString()

/**
 * A window's ends as the design stores them: two places, as a designer types them, unless that
 * would close the window (an authored window narrower than 0.01), when they keep their precision.
 */
internal fun windowDrafts(start: Float, end: Float): Pair<String, String> {
  val rounded = timelineDraft(start) to timelineDraft(end)
  return if (rounded.first.toFloat() < rounded.second.toFloat()) rounded
  else start.coerceIn(0f, 1f).toString() to end.coerceIn(0f, 1f).toString()
}

internal const val WATCH_FACE_TIMELINE_TAG = "watch-face-timeline"

/**
 * The timeline lane under an rc-watchface Preview: pick a layout state, scrub its progress (the
 * face shows that exact still, its channels landing at once), and see one bar per node that moves
 * in it, over its staging window. Dragging a bar's ends or body edits the variant's `windowStart`
 * and `windowEnd`, together as one edit, through [onCommitProperties]; the validator's failing
 * ranges are marked on the bars they belong to.
 */
@Composable
internal fun WatchFaceTimelineLane(
  document: UiBuilderDocument,
  state: RemoteWatchFaceHostState,
  onCommitProperties: ((nodeId: String, drafts: Map<String, String>) -> Unit)?,
  modifier: Modifier = Modifier,
) {
  val states = remember(document.nodes) { document.timelineStates() }
  if (states.isEmpty()) return
  val findings =
    remember(document.nodes) {
      runCatching { WatchFaceAdaptiveValidation.findings(document) }.getOrDefault(emptyList())
    }
  val scrub = state.host.scrub
  var selected by remember(document.id) { mutableStateOf(states.first().id) }
  val current = states.firstOrNull { it.id == (scrub?.state ?: selected) } ?: states.first()
  val bars =
    remember(document.nodes, current.id, findings) { document.timelineBars(current.id, findings) }
  val progress = scrub?.takeIf { it.state == current.id }?.progress
  Column(
    modifier.testTag(WATCH_FACE_TIMELINE_TAG).padding(horizontal = 12.dp, vertical = 4.dp),
    verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    Row(
      Modifier.horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text("Timeline", style = MaterialTheme.typography.labelLarge)
      for (option in states) {
        FilterChip(
          selected = option.id == current.id,
          onClick = {
            selected = option.id
            if (scrub != null) state.scrub(option.id, scrub.progress, option.insetAuthored)
          },
          label = { Text(option.label, style = MaterialTheme.typography.labelMedium) },
          modifier = Modifier.semantics { contentDescription = "Timeline state: ${option.label}" },
        )
      }
      if (progress != null) {
        TextButton(onClick = state::stopScrub) {
          Text("Release", style = MaterialTheme.typography.labelMedium)
        }
      }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(
        "p = ${progress?.let(::timelineDraft) ?: "–"}",
        style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.width(LABEL_WIDTH),
      )
      Slider(
        value = progress ?: 0f,
        onValueChange = { state.scrub(current.id, it, current.insetAuthored) },
        modifier = Modifier.weight(1f).semantics { contentDescription = "Scrub ${current.label}" },
      )
    }
    if (bars.isEmpty()) {
      Text(
        "Nothing moves in ${current.label}.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    for (bar in bars) {
      TimelineRow(bar, progress, onCommitProperties)
    }
  }
}

private val LABEL_WIDTH = 180.dp
private val HANDLE = 8.dp

/** Which part of a bar a drag holds: its start, its end, or the whole window. */
internal enum class Grip {
  START,
  END,
  BODY,
}

@Composable
private fun TimelineRow(
  bar: WatchFaceTimelineBar,
  progress: Float?,
  onCommitProperties: ((String, Map<String, String>) -> Unit)?,
) {
  val editable = bar.variantId != null && onCommitProperties != null
  // The window as dragged, committed on release: the design takes one edit per drag.
  var dragged by remember(bar) { mutableStateOf<Pair<Float, Float>?>(null) }
  val (start, end) = dragged ?: (bar.start to bar.end)
  val primary = MaterialTheme.colorScheme.primary
  val muted = MaterialTheme.colorScheme.outline
  val failColor = if (bar.error) MaterialTheme.colorScheme.error else Color(0xFFE0A100)
  val track = MaterialTheme.colorScheme.surfaceVariant
  val playhead = MaterialTheme.colorScheme.onSurface
  Row(verticalAlignment = Alignment.CenterVertically) {
    Text(
      bar.label,
      style = MaterialTheme.typography.bodySmall,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.width(LABEL_WIDTH),
    )
    BoxWithConstraints(
      Modifier.weight(1f).height(20.dp).clip(RoundedCornerShape(4.dp)).background(track).semantics {
        contentDescription =
          "${bar.label}: ${timelineDraft(start)} to ${timelineDraft(end)}" +
            if (bar.failing.isNotEmpty()) ", fails" else ""
      },
    ) {
      val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
      Canvas(Modifier.fillMaxSize()) {
        for (range in bar.failing) {
          val left = range.start * size.width
          val right = maxOf(range.endInclusive * size.width, left + 3f)
          drawRect(failColor.copy(alpha = 0.35f), Offset(left, 0f), Size(right - left, size.height))
        }
        drawRect(
          if (bar.variantId == null) muted else primary,
          Offset(start * size.width, size.height * 0.25f),
          Size((end - start) * size.width, size.height * 0.5f),
        )
        if (progress != null) {
          val x = progress * size.width
          drawLine(playhead, Offset(x, 0f), Offset(x, size.height), strokeWidth = 2f)
        }
      }
      if (editable) {
        Box(
          Modifier.fillMaxSize().pointerInput(bar, widthPx) {
            // Keyed on the track's width too: a resized editor restarts the gesture with the new
            // width, or its hit-testing and drag distances would use the old one.
            var grip = Grip.BODY
            detectHorizontalDragGestures(
              onDragStart = { at ->
                val handle = HANDLE.toPx()
                val s = (dragged?.first ?: bar.start) * widthPx
                val e = (dragged?.second ?: bar.end) * widthPx
                grip =
                  when {
                    kotlin.math.abs(at.x - s) <= handle -> Grip.START
                    kotlin.math.abs(at.x - e) <= handle -> Grip.END
                    else -> Grip.BODY
                  }
                dragged = bar.start to bar.end
              },
              onDragEnd = {
                val (s, e) = dragged ?: return@detectHorizontalDragGestures
                val id = bar.variantId!!
                val (start, end) = windowDrafts(s, e)
                val (wasStart, wasEnd) = windowDrafts(bar.start, bar.end)
                // Both ends at once: two edits would pass through a window with its ends reversed,
                // which an undo could land on.
                val changed = buildMap {
                  if (start != wasStart) put("windowStart", start)
                  if (end != wasEnd) put("windowEnd", end)
                }
                if (changed.isNotEmpty()) onCommitProperties!!(id, changed)
                dragged = null
              },
              onDragCancel = { dragged = null },
            ) { _, amount ->
              val delta = amount / widthPx
              val (s, e) = dragged ?: (bar.start to bar.end)
              dragged = dragWindow(grip, s, e, delta)
            }
          },
        )
      }
    }
  }
}

/**
 * The window [start]..[end] with [grip] dragged by [delta] (a share of the track): within 0..1, at
 * least [MIN_WINDOW] wide where a drag makes it so. A window authored narrower keeps what room it
 * has: its ends may move apart, never past each other, and the bounds never reverse.
 */
internal fun dragWindow(grip: Grip, start: Float, end: Float, delta: Float): Pair<Float, Float> =
  when (grip) {
    Grip.START -> {
      val latest = maxOf(end - MIN_WINDOW, minOf(start, end - TINY)).coerceAtLeast(0f)
      start.plus(delta).coerceIn(0f, latest) to end
    }
    Grip.END -> {
      val earliest = minOf(start + MIN_WINDOW, maxOf(end, start + TINY)).coerceAtMost(1f)
      start to end.plus(delta).coerceIn(earliest, 1f)
    }
    Grip.BODY -> {
      val shift = delta.coerceIn(-start, 1f - end)
      (start + shift) to (end + shift)
    }
  }

/** The narrowest window a drag leaves: a pose must move over some of the state's progress. */
private const val MIN_WINDOW = 0.05f

/** How close a drag lets an already narrow window's ends come. */
private const val TINY = 0.01f
