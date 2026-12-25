@file:OptIn(ExperimentalTestApi::class)

package ee.schimke.composeai.uibuilder

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runDesktopComposeUiTest
import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.editor.EditorCanvasView
import ee.schimke.composeai.uibuilder.protocol.UiBuilderRendererSurfaceModeV2
import ee.schimke.composeai.uibuilder.renderer.sdk.UiBuilderInspectionSnapshot
import ee.schimke.composeai.uibuilder.renderer.sdk.bottom
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The editor's two views of a runtime-drawn design for the plainest scroller: a foundation `Column`
 * with `verticalScroll`, several frames tall. Uses [InProcessCatalogRuntime] (the SDK's real host
 * in a surface-sized root), so it fails as the hosted editor does when a runtime lays content out
 * in its frame rather than at its own extent.
 */
val CanvasRuntimeScrollingColumnTest by testSuite {
  testFixture {
    object {
      val column = replay(scrollingColumnFixture(ROWS))
    }
  } asContextForEach
    {
      test("the device view switch moves between the whole column and the frame") {
        runDesktopComposeUiTest(width = 900, height = 1400) {
          val runtime = InProcessCatalogRuntime()
          var view by mutableStateOf(EditorCanvasView.Extent)
          // The drawn frame, in dp at this zoom and density, read from the frame's positioning (the
          // metrics callback's effect doesn't run on this test clock).
          var frame = Rect.Zero
          setContent {
            DeviceViewCanvasHost(
              column,
              view = view,
              onFrame = { frame = it },
              canvasRenderer = runtime.renderer,
            )
          }
          awaitFrames("the extent grows past the frame") { frame.height > FRAME_DP }
          val extent = frame.height
          val extentSurface = assertNotNull(runtime.surfaceFor(column.roots))

          view = EditorCanvasView.Device
          awaitFrames("the device view is the frame") { frame.height == FRAME_DP.toFloat() }
          val deviceSurface = assertNotNull(runtime.surfaceFor(column.roots))

          view = EditorCanvasView.Extent
          awaitFrames("the extent unrolls again") { frame.height > FRAME_DP }
          val extentAgain = frame.height

          assertEquals(UiBuilderRendererSurfaceModeV2.AUTHORING_UNROLLED, extentSurface.mode)
          assertEquals(UiBuilderRendererSurfaceModeV2.DEVICE, deviceSurface.mode)
          assertEquals(
            FRAME_DP.toFloat(),
            deviceSurface.heightDp,
            "the device view draws the frame",
          )
          assertTrue(
            extent > FRAME_DP * 1.5,
            "the extent holds every row rather than one frame's worth ($extent)",
          )
          assertEquals(extent, extentAgain, 0.5f, "switching back unrolls the column again")
        }
      }

      test("the extent draws the last row below the frame") {
        runDesktopComposeUiTest(width = 900, height = 1400) {
          val runtime = InProcessCatalogRuntime()
          setContent {
            DeviceViewCanvasHost(
              column,
              view = EditorCanvasView.Extent,
              canvasRenderer = runtime.renderer,
            )
          }
          awaitFrames("the last row is measured below the frame") {
            (bounds(runtime.inspectionFor(column.roots), "row-$ROWS")?.bottom ?: 0f) > FRAME_DP
          }

          val last = assertNotNull(bounds(runtime.inspectionFor(column.roots), "row-$ROWS"))
          val first = assertNotNull(bounds(runtime.inspectionFor(column.roots), "row-1"))
          assertTrue(last.height > 0f, "the last row was squeezed to nothing ($last)")
          assertTrue(last.bottom > FRAME_DP, "the last row is drawn past the frame ($last)")
          assertEquals(first.height, last.height, 0.5f, "every row is drawn at its own height")
        }
      }

      /** Selected from the layers panel: the column itself, not a row in it. */
      test("selecting the scrolling column in the device view pops it out whole") {
        runDesktopComposeUiTest(width = 1400, height = 1400) {
          val runtime = InProcessCatalogRuntime()
          setContent {
            DeviceViewCanvasHost(
              column,
              view = EditorCanvasView.Device,
              selectedNodeId = "column",
              canvasRenderer = runtime.renderer,
            )
          }
          awaitFrames("the pop-out draws the last row") {
            bounds(runtime.inspectionFor(listOf("column")), "row-$ROWS") != null
          }

          assertPoppedOutWhole(runtime)
        }
      }

      test("selecting a row in the device view pops its column out whole") {
        runDesktopComposeUiTest(width = 1400, height = 1400) {
          val runtime = InProcessCatalogRuntime()
          setContent {
            DeviceViewCanvasHost(
              column,
              view = EditorCanvasView.Device,
              selectedNodeId = "row-3",
              canvasRenderer = runtime.renderer,
            )
          }
          awaitFrames("the pop-out draws the last row") {
            bounds(runtime.inspectionFor(listOf("column")), "row-$ROWS") != null
          }

          assertPoppedOutWhole(runtime)
        }
      }
    }
}

private const val ROWS = 40

private const val MAX_FRAMES = 60

/** The frame filled by one column that scrolls, holding [rows] texts. */
private fun scrollingColumnFixture(rows: Int): String =
  fixture(
    "canvas-runtime-scrolling-column",
    """
        {"operationId": "column", "type": "insertNode", "parent": null,
         "node": {"id": "column", "componentId": "layout/column",
                  "modifiers": [{"type": "fillMaxSize"}, {"type": "verticalScroll"}]}},
        ${children("column", "children", "row", "Row", rows)}
        """,
  )

private fun assertPoppedOutWhole(runtime: InProcessCatalogRuntime) {
  val popOut = assertNotNull(runtime.surfaceFor(listOf("column")), "the column came out")
  assertEquals(UiBuilderRendererSurfaceModeV2.AUTHORING_UNROLLED, popOut.mode)
  assertEquals(FRAME_DP.toFloat(), popOut.widthDp, 0.5f, "at the width it has in the frame")
  val inspection = runtime.inspectionFor(listOf("column"))
  (1..ROWS).forEach { row ->
    val box = assertNotNull(bounds(inspection, "row-$row"), "row $row is in the pop-out")
    assertTrue(box.height > 0f, "row $row is drawn in the pop-out ($box)")
  }
  val last = assertNotNull(bounds(inspection, "row-$ROWS"))
  assertTrue(
    popOut.heightDp >= last.bottom - 0.5f,
    "the pop-out settles tall enough for its last row (${popOut.heightDp} vs $last)",
  )
}

/**
 * Steps frames until [condition] holds: the size is learned in a layout callback, reported from an
 * effect, and the runtime surface grows a frame later.
 */
private fun DesktopComposeUiTest.awaitFrames(
  description: String,
  condition: () -> Boolean,
) {
  repeat(MAX_FRAMES) {
    waitForIdle()
    if (condition()) return
    mainClock.advanceTimeByFrame()
  }
  waitForIdle()
  assertTrue(condition(), "$description, within $MAX_FRAMES frames")
}

private fun bounds(snapshot: UiBuilderInspectionSnapshot?, nodeId: String) =
  snapshot?.nodes?.firstOrNull { it.nodeId == nodeId }?.bounds
