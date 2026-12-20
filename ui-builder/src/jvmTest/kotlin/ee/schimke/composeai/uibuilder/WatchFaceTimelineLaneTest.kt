package ee.schimke.composeai.uibuilder

import androidx.compose.foundation.layout.width
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import ee.schimke.composeai.rcplayer.runtime.RcNamedValue
import ee.schimke.composeai.uibuilder.editor.Grip
import ee.schimke.composeai.uibuilder.editor.RemoteWatchFaceHost
import ee.schimke.composeai.uibuilder.editor.RemoteWatchFaceHostState
import ee.schimke.composeai.uibuilder.editor.RemoteWatchFaceScrub
import ee.schimke.composeai.uibuilder.editor.WatchFaceTimelineLane
import ee.schimke.composeai.uibuilder.editor.dragWindow
import ee.schimke.composeai.uibuilder.editor.timelineBars
import ee.schimke.composeai.uibuilder.editor.timelineStates
import ee.schimke.composeai.uibuilder.editor.windowDrafts
import ee.schimke.composeai.uibuilder.export.UiBuilderDocument
import ee.schimke.composeai.uibuilder.export.UiBuilderNode
import ee.schimke.composeai.uibuilder.export.WatchFaceAdaptiveValidation
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.serialization.json.Json

/**
 * The timeline lane under an rc-watchface Preview: one bar per node a layout state moves, over its
 * staging window, a scrub that holds the face at an exact point of the transition, and drags that
 * edit a pose's window.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
class WatchFaceTimelineLaneTest {
  private val fixtures: File =
    generateSequence(File("").absoluteFile) { it.parentFile }
      .map { File(it, "docs/design/fixtures/ui-builder") }
      .first { it.isDirectory }

  private val template: UiBuilderDocument =
    Json.decodeFromString(
      UiBuilderDocument.serializer(),
      File(fixtures, "rc-watchface/designs/adaptive-watch-face.json").readText(),
    )

  /** The template with the step count's slot (0) wrapped in an expandable slot. */
  private fun withExpandable(): UiBuilderDocument {
    val root = template.roots.single()
    val scene = template.nodes.getValue(root)
    val content = scene.slots.getValue("content").map { if (it == "steps") "expandable" else it }
    return template.copy(
      nodes =
        template.nodes +
          mapOf(
            root to scene.copy(slots = scene.slots + ("content" to content)),
            "expandable" to
              UiBuilderNode(
                id = "expandable",
                componentId = "rc/expandable-slot",
                slots = mapOf("compact" to listOf("steps")),
              ),
          ),
    )
  }

  @Test
  fun `the lane offers the states the design moves in`() {
    assertEquals(listOf("inset.bottom"), template.timelineStates().map { it.id })
    assertEquals(150f, template.timelineStates().single().insetAuthored)
    assertEquals(
      listOf("inset.bottom", "complication.0.expanded"),
      withExpandable().timelineStates().map { it.id },
    )
  }

  @Test
  fun `each pose is a bar over its window, in the order they start`() {
    val bars = template.timelineBars("inset.bottom")
    assertEquals(
      listOf(
        Triple("clock-group-inset", 0f, 0.7f),
        Triple("title-group-inset", 0f, 0.7f),
        Triple("steps-inset", 0.2f, 1f),
      ),
      bars.map { Triple(it.variantId, it.start, it.end) },
    )
    assertEquals("clock-group: y -60, scale 0.75", bars.first().label)
  }

  @Test
  fun `an expandable slot's own stages are fixed bars on its state`() {
    val bars = withExpandable().timelineBars("complication.0.expanded")
    assertEquals(
      listOf(0.25f to 0.45f, 0.35f to 0.85f, 0.75f to 1f),
      bars.map { it.start to it.end },
    )
    assertTrue(bars.all { it.variantId == null && it.nodeId == "expandable" })
  }

  @Test
  fun `a finding marks the range it failed over on its node's bar`() {
    val finding =
      WatchFaceAdaptiveValidation.Finding(
        WatchFaceAdaptiveValidation.Severity.ERROR,
        WatchFaceAdaptiveValidation.OVERLAP,
        "overlap",
        nodeId = "steps",
        ranges = mapOf("inset.bottom" to 0.4f..0.6f),
      )
    val steps =
      template.timelineBars("inset.bottom", listOf(finding)).single { it.nodeId == "steps" }
    assertEquals(listOf(0.4f..0.6f), steps.failing)
    assertTrue(steps.error)
  }

  /** This design with [id]'s properties set to [values]. */
  private fun UiBuilderDocument.with(
    id: String,
    vararg values: Pair<String, Number>,
  ): UiBuilderDocument {
    val node = nodes.getValue(id)
    val properties =
      kotlinx.serialization.json.JsonObject(
        node.properties +
          values.map { (k, v) ->
            k to
              kotlinx.serialization.json.JsonObject(
                mapOf(
                  "type" to kotlinx.serialization.json.JsonPrimitive("float"),
                  "value" to kotlinx.serialization.json.JsonPrimitive(v),
                ),
              )
          },
      )
    return copy(nodes = nodes + (id to node.copy(properties = properties)))
  }

  @Test
  fun `a finding inside a posed group marks the group's bar`() {
    // Shrunk to 0.2, the clock group's time is too small: the finding names `time`, inside it.
    val document = template.with("clock-group-inset", "scale" to 0.2)
    val findings = WatchFaceAdaptiveValidation.findings(document)
    assertTrue(findings.any { it.nodeId == "time" && "inset.bottom" in it.ranges }, "$findings")
    val clock =
      document.timelineBars("inset.bottom", findings).single { it.nodeId == "clock-group" }
    assertTrue(clock.failing.isNotEmpty() && clock.error, "$clock")
  }

  @Test
  fun `an overlap shows on the bar of the node that moves into it`() {
    // The title stays put (its pose removed) and the clock rises into it: the overlap may name the
    // title, which has no bar, but it belongs on the clock's.
    val title = template.nodes.getValue("title-group")
    val stays =
      template.copy(
        nodes =
          template.nodes - "title-group-inset" +
            ("title-group" to
              title.copy(slots = title.slots.mapValues { (_, ids) -> ids - "title-group-inset" })),
      )
    val document = stays.with("clock-group-inset", "y" to -100, "scale" to 1)
    val findings = WatchFaceAdaptiveValidation.findings(document)
    assertTrue(
      findings.any {
        it.code == WatchFaceAdaptiveValidation.OVERLAP && "inset.bottom" in it.ranges
      },
      "$findings",
    )
    val clock =
      document.timelineBars("inset.bottom", findings).single { it.nodeId == "clock-group" }
    assertTrue(clock.failing.isNotEmpty(), "$clock")
  }

  @Test
  fun `a finding inside an expandable slot goes to the group that moves it in the inset`() {
    // The expandable slot sits in a group with an inset pose, and the slot has none of its own.
    val base = withExpandable()
    val root = base.roots.single()
    val scene = base.nodes.getValue(root)
    val steps = base.nodes.getValue("steps")
    val document =
      base.copy(
        nodes =
          base.nodes - "steps-inset" +
            mapOf(
              root to
                scene.copy(
                  slots =
                    scene.slots +
                      ("content" to
                        scene.slots.getValue("content").map {
                          if (it == "expandable") "outer" else it
                        }),
                ),
              "steps" to
                steps.copy(slots = steps.slots.mapValues { (_, ids) -> ids - "steps-inset" }),
              "outer" to
                UiBuilderNode(
                  id = "outer",
                  componentId = "wff/group",
                  slots = mapOf("content" to listOf("expandable", "outer-inset")),
                ),
              "outer-inset" to
                UiBuilderNode(
                  id = "outer-inset",
                  componentId = "rc/state-variant",
                  properties =
                    kotlinx.serialization.json.JsonObject(
                      mapOf(
                        "state" to
                          kotlinx.serialization.json.JsonObject(
                            mapOf(
                              "type" to kotlinx.serialization.json.JsonPrimitive("string"),
                              "value" to kotlinx.serialization.json.JsonPrimitive("inset.bottom"),
                            ),
                          ),
                      ),
                    ),
                ),
            ),
      )
    val finding =
      WatchFaceAdaptiveValidation.Finding(
        WatchFaceAdaptiveValidation.Severity.ERROR,
        WatchFaceAdaptiveValidation.TEXT_SIZE,
        "too small",
        nodeId = "steps-text",
        ranges = mapOf("inset.bottom" to 0.5f..1f),
      )
    val outer =
      document.timelineBars("inset.bottom", listOf(finding)).single { it.nodeId == "outer" }
    assertEquals(listOf(0.5f..1f), outer.failing)
  }

  @Test
  fun `a node left under the strip is marked where the clearance fails`() {
    val document = template.with("steps-inset", "y" to 380)
    val findings = WatchFaceAdaptiveValidation.findings(document)
    val clearance = findings.single {
      it.code == WatchFaceAdaptiveValidation.INSET_CLEARANCE && it.nodeId == "steps"
    }
    assertEquals(1f, clearance.ranges.getValue("inset.bottom").endInclusive, "$clearance")
    val steps = document.timelineBars("inset.bottom", findings).single { it.nodeId == "steps" }
    assertTrue(steps.error, "$steps")
  }

  @Test
  fun `dragging an end of a window narrower than the minimum keeps it a window`() {
    for ((start, end) in listOf(0f to 0.02f, 0.97f to 1f, 0.4f to 0.42f)) {
      for (grip in Grip.entries) for (delta in listOf(-0.5f, -0.01f, 0.01f, 0.5f)) {
        val (s, e) = dragWindow(grip, start, end, delta)
        assertTrue(s in 0f..1f && e in 0f..1f && s < e, "$grip $delta on $start..$end: $s..$e")
      }
    }
    // A wide window still keeps the minimum when its ends are pushed together.
    assertEquals(0.45f, dragWindow(Grip.START, 0.2f, 0.5f, 0.6f).first, 0.0001f)
    assertEquals(0.25f, dragWindow(Grip.END, 0.2f, 0.5f, -0.6f).second, 0.0001f)
  }

  @Test
  fun `a dragged window stays open once written to the design`() {
    assertEquals("0.2" to "0.75", windowDrafts(0.2004f, 0.7496f), "two places, as typed")
    // Moved by 0.1, 0.001..0.004 is 0.101..0.104: both ends would round to 0.1.
    val (start, end) =
      dragWindow(Grip.BODY, 0.001f, 0.004f, 0.1f).let { windowDrafts(it.first, it.second) }
    assertTrue(start.toFloat() < end.toFloat(), "$start..$end")
  }

  @Test
  fun `a scrub holds a state at an exact point, with the channels landing at once`() {
    fun RemoteWatchFaceHost.value(name: String) =
      (namedValues()["USER:$name"] as RcNamedValue.FloatValue).value
    val inset = RemoteWatchFaceHost(scrub = RemoteWatchFaceScrub("inset.bottom", 0.4f, 150f))
    assertEquals(60f, inset.value("watchface.inset.bottom"))
    assertEquals(1f, inset.value("watchface.motion.reduced"))
    val slot =
      RemoteWatchFaceHost(
        insetBottom = 100f,
        expanded = mapOf(3 to true),
        scrub = RemoteWatchFaceScrub("complication.2.expanded", 0.5f),
      )
    assertEquals(0.5f, slot.value("watchface.complication.2.expanded"))
    assertEquals(0f, slot.value("watchface.complication.3.expanded"), "nothing else is on")
    assertEquals(0f, slot.value("watchface.inset.bottom"))
  }

  @Test
  fun `a released slot scrub sends the slot back to rest`() {
    val state = RemoteWatchFaceHostState(CoroutineScope(Dispatchers.Unconfined + Job()))
    fun expanded() = state.host.namedValues()["USER:watchface.complication.2.expanded"]
    state.scrub("complication.2.expanded", 0.6f)
    assertEquals(RcNamedValue.FloatValue(0.6f), expanded())
    state.stopScrub()
    assertEquals(RcNamedValue.FloatValue(0f), expanded(), "an explicit 0, not a dropped value")
    state.scrub("complication.2.expanded", 0.6f)
    state.mediaStrip()
    assertEquals(RcNamedValue.FloatValue(0f), expanded())
  }

  /**
   * The template taking part in editing: the clock fades in the session, the title shrinks while
   * setting 1 ("accent") is edited, and `rc/layout-states` lists two settings.
   */
  private fun withEditing(): UiBuilderDocument {
    fun text(v: String) =
      kotlinx.serialization.json.JsonObject(
        mapOf(
          "type" to kotlinx.serialization.json.JsonPrimitive("string"),
          "value" to kotlinx.serialization.json.JsonPrimitive(v),
        ),
      )
    fun pose(id: String, state: String) =
      UiBuilderNode(
        id = id,
        componentId = "rc/state-variant",
        properties = kotlinx.serialization.json.JsonObject(mapOf("state" to text(state))),
      )
    fun withChild(id: String, child: String): UiBuilderNode {
      val at = template.nodes.getValue(id)
      return at.copy(slots = at.slots + ("content" to at.slots["content"].orEmpty() + child))
    }
    val states = template.nodes.getValue("states")
    return template
      .copy(
        nodes =
          template.nodes +
            mapOf(
              "clock-editing" to pose("clock-editing", "editing"),
              "title-setting" to pose("title-setting", "editing.setting.1"),
              "clock-group" to withChild("clock-group", "clock-editing"),
              "title-group" to withChild("title-group", "title-setting"),
              "states" to
                states.copy(
                  properties =
                    kotlinx.serialization.json.JsonObject(
                      states.properties + ("editingSettings" to text("style, accent")),
                    ),
                ),
            ),
      )
      .with("clock-editing", "alpha" to 102)
      .with("title-setting", "scale" to 0.8)
  }

  @Test
  fun `editing lanes come first, named by the settings the face publishes`() {
    val states = withEditing().timelineStates()
    assertEquals(
      listOf("editing", "editing.setting.1", "inset.bottom"),
      states.map { it.id },
    )
    assertEquals(listOf("Editing", "Editing accent", "Inset"), states.map { it.label })
    assertEquals(
      listOf("title-setting"),
      withEditing().timelineBars("editing.setting.1").map { it.variantId },
    )
  }

  @Test
  fun `the simulated editor tells the face its session, focused slot and setting`() {
    fun RemoteWatchFaceHost.value(name: String) =
      (namedValues()["USER:$name"] as RcNamedValue.FloatValue).value
    val state = RemoteWatchFaceHostState(CoroutineScope(Dispatchers.Unconfined + Job()))
    assertEquals(0f, state.host.value("watchface.editing"))
    assertEquals(-1f, state.host.value("watchface.editing.slot"))
    state.expand(2)
    state.editing(true)
    assertEquals(1f, state.host.value("watchface.editing"))
    assertEquals(0f, state.host.value("watchface.complication.2.expanded"), "no slot is expanded")
    state.focusSlot(0)
    state.editSetting(1)
    assertEquals(0f, state.host.value("watchface.editing.slot"))
    assertEquals(1f, state.host.value("watchface.editing.setting"))
    state.expand(2)
    assertEquals(null, state.host.editing, "an update closes the editor")
    state.editing(true)
    state.editing(false)
    assertEquals(0f, state.host.value("watchface.editing"))
    assertEquals(-1f, state.host.value("watchface.editing.setting"))
  }

  @Test
  fun `a scrubbed setting is held in its session, with nothing focused`() {
    fun RemoteWatchFaceHost.value(name: String) =
      (namedValues()["USER:$name"] as RcNamedValue.FloatValue).value
    val held =
      RemoteWatchFaceHost(
        editing = ee.schimke.composeai.uibuilder.editor.RemoteWatchFaceEditing(slot = 3),
        scrub = RemoteWatchFaceScrub("editing.setting.1", 0.3f),
      )
    assertEquals(0.3f, held.value("watchface.editing"))
    assertEquals(1f, held.value("watchface.editing.setting"))
    assertEquals(-1f, held.value("watchface.editing.slot"))
    assertEquals(null, RemoteWatchFaceScrub("editing.setting.1", 0.3f).slot)
    val session = RemoteWatchFaceHost(scrub = RemoteWatchFaceScrub("editing", 0.6f))
    assertEquals(0.6f, session.value("watchface.editing"))
    assertEquals(-1f, session.value("watchface.editing.setting"))
  }

  @Test
  fun `a strip or an expansion releases the scrub`() {
    val state = RemoteWatchFaceHostState(CoroutineScope(Dispatchers.Unconfined + Job()))
    state.scrub("inset.bottom", 0.5f)
    state.mediaStrip()
    assertEquals(null, state.host.scrub)
    state.scrub("inset.bottom", 0.5f)
    state.update(state.host.copy(insetBottom = 40f))
    assertEquals(null, state.host.scrub, "moving the inset hands the face back to the host")
  }

  @Test
  fun `dragging a bar's body moves its window as one edit`() =
    runSkikoComposeUiTest(Size(900f, 600f), Density(1f)) {
      val commits = mutableListOf<Pair<String, Map<String, String>>>()
      val state = RemoteWatchFaceHostState(CoroutineScope(Dispatchers.Unconfined + Job()))
      setContent {
        WatchFaceTimelineLane(
          template,
          state,
          onCommitProperties = { node, drafts -> commits += node to drafts },
          modifier = Modifier.width(900.dp),
        )
      }
      // The steps pose's bar, 0.2..1: dragged left by its body, it keeps its width.
      onNodeWithContentDescription("steps: y 222: 0.2 to 1.0", substring = true).performTouchInput {
        swipeLeft(startX = centerX, endX = centerX - width * 0.1f)
      }
      waitForIdle()
      val (node, drafts) = commits.single()
      assertEquals("steps-inset", node)
      val start = drafts.getValue("windowStart").toFloat()
      val end = drafts.getValue("windowEnd").toFloat()
      assertTrue(start < 0.2f && end < 1f, "$drafts")
      assertEquals(0.8f, end - start, 0.02f)
    }
}
