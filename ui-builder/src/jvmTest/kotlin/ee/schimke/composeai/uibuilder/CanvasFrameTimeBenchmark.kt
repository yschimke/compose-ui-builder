@file:OptIn(ExperimentalTestApi::class)

package ee.schimke.composeai.uibuilder

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runDesktopComposeUiTest
import de.infix.testBalloon.framework.core.TestConfig
import de.infix.testBalloon.framework.core.disable
import de.infix.testBalloon.framework.core.testScope
import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.canvas.UiBuilderSurface
import ee.schimke.composeai.uibuilder.capability.CapabilityCatalogParser
import ee.schimke.composeai.uibuilder.editor.UiBuilderEditorEvent
import ee.schimke.composeai.uibuilder.editor.UiBuilderEditorReducer
import ee.schimke.composeai.uibuilder.editor.UiBuilderEditorState
import ee.schimke.composeai.uibuilder.export.UiBuilderReducer
import java.io.File
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * How long one editor edit takes to reach the canvas: the reducer, then recomposition, layout and
 * draw of the Jetcaster fixture, for a scripted sequence (select, drag a property through twenty
 * values, insert, undo).
 *
 * **JVM desktop backend, not the Wasm canvas**: not comparable to the browser's 39.5ms p95 spec
 * figure (see #193), but catches regressions in the shared reducer and canvas composition. Browser
 * measurement belongs with the headless-Chromium smoke (see #185).
 *
 * Records numbers without judging them (shared runners are too noisy for an absolute threshold).
 * Off in ordinary test runs; run `./gradlew :ui-builder:canvasFrameBenchmark`, which writes
 * `build/reports/ui-builder/canvas-frame-times.json`.
 */
val CanvasFrameTimeBenchmark by
  testSuite(
    testConfig =
      if (System.getProperty(ENABLED_PROPERTY) == "true")
        TestConfig.testScope(isEnabled = true, timeout = 10.minutes)
      else TestConfig.disable(),
  ) {
    test("scripted edits reach the canvas") {
      runDesktopComposeUiTest(width = 1200, height = 900) {
        var state by mutableStateOf(reducer.initial(document, selectedNodeId = null))
        setContent {
          MaterialTheme {
            UiBuilderSurface(
              state.document,
              editorOverlay = true,
              selectedNodeId = state.selectedNodeId,
            )
          }
        }
        waitForIdle()

        val samples = mutableMapOf<String, MutableList<Long>>()
        repeat(WARMUP_PASSES + MEASURED_PASSES) { pass ->
          for ((step, event) in script(state, pass)) {
            val start = System.nanoTime()
            state = reducer.reduce(state, event)
            waitForIdle()
            val elapsed = System.nanoTime() - start
            if (pass >= WARMUP_PASSES) samples.getOrPut(step) { mutableListOf() } += elapsed
          }
        }

        val report = report(samples)
        System.getProperty(REPORT_PROPERTY)?.let { path ->
          File(path).apply { parentFile.mkdirs() }.writeText(report)
        }
        println(report)
        assertTrue(samples.values.all { it.isNotEmpty() }, "every step was measured")
      }
    }
  }

private const val ENABLED_PROPERTY = "uiBuilder.canvasBenchmark"

private const val REPORT_PROPERTY = "uiBuilder.canvasBenchmark.report"

private const val GRID_ID = "discover-grid"

private const val DRAG_STEPS = 20

private const val WARMUP_PASSES = 3

private const val MEASURED_PASSES = 10

private val catalog by lazy {
  CapabilityCatalogParser.parse(resource("/m3-catalog-capabilities-v1.json"))
}

private val reducer by lazy {
  UiBuilderEditorReducer(catalog)
}

private val document by lazy {
  UiBuilderReducer.replay(
      Json.parseToJsonElement(resource("/jetcaster-discover-operations-v1.json")).jsonObject,
    )
    .document
}

/**
 * One pass of the edit sequence, as named steps: twenty commits of one text property (as a slider
 * or typing arrives), an insert into the Discover grid and its undo, so each pass starts from the
 * same tree. The selected node alternates by [pass], since undo restores the previous selection.
 */
private fun script(
  state: UiBuilderEditorState,
  pass: Int,
): List<Pair<String, UiBuilderEditorEvent>> {
  val text =
    state.document.nodes.values.first { it.componentId == "m3/text" && "text" in it.properties }
  val target =
    requireNotNull(reducer.dropTarget(reducer.initial(state.document, GRID_ID), "m3/text"))
  return buildList {
    add("select" to UiBuilderEditorEvent.SelectNode(if (pass % 2 == 0) text.id else GRID_ID))
    repeat(DRAG_STEPS) { step ->
      add("drag" to UiBuilderEditorEvent.CommitProperty(text.id, "text", "Frame $step"))
    }
    add(
      "insert" to UiBuilderEditorEvent.InsertComponent(componentId = "m3/text", target = target),
    )
    add("undo" to UiBuilderEditorEvent.Undo)
  }
}

private fun report(samples: Map<String, List<Long>>): String {
  val all = samples.values.flatten()
  val json = buildJsonObject {
    put("fixture", "jetcaster-discover")
    // Not the Wasm canvas: see the class comment before comparing with a browser number.
    put("backend", "jvm-desktop")
    put("warmupPasses", WARMUP_PASSES)
    put("measuredPasses", MEASURED_PASSES)
    put("all", summary(all))
    putJsonObject("steps") { samples.forEach { (step, values) -> put(step, summary(values)) } }
  }
  return Json { prettyPrint = true }.encodeToString(json)
}

private fun summary(nanos: List<Long>) = buildJsonObject {
  val sorted = nanos.sorted()
  put("count", sorted.size)
  put("p50Ms", millis(sorted.percentile(0.50)))
  put("p95Ms", millis(sorted.percentile(0.95)))
  put("maxMs", millis(sorted.last()))
}

private fun List<Long>.percentile(fraction: Double): Long =
  this[((size - 1) * fraction).toInt().coerceIn(0, size - 1)]

private fun millis(nanos: Long) = JsonPrimitive((nanos / 10_000) / 100.0)

private fun resource(path: String): String =
  checkNotNull(object {}.javaClass.getResource(path)) { "missing $path" }.readText()
