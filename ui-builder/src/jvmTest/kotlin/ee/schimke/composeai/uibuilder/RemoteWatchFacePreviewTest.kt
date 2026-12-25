@file:OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)

package ee.schimke.composeai.uibuilder

import androidx.compose.foundation.layout.size
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.rcplayer.runtime.RcNamedValue
import ee.schimke.composeai.uibuilder.editor.RemoteWatchFaceHost
import ee.schimke.composeai.uibuilder.editor.RemoteWatchFaceHostState
import ee.schimke.composeai.uibuilder.editor.RemoteWatchFacePreviewPane
import ee.schimke.composeai.uibuilder.editor.WatchFaceRemotePreview
import ee.schimke.composeai.uibuilder.editor.expandableSlots
import ee.schimke.composeai.uibuilder.editor.hasLayoutStates
import ee.schimke.composeai.uibuilder.editor.localDocumentPreview
import ee.schimke.composeai.uibuilder.editor.remoteWatchFaceTree
import ee.schimke.composeai.uibuilder.export.UiBuilderDocument
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * An `rc-watchface` design's Preview plays the design itself: watchface-remote writes its node tree
 * as a `.rc` document in the editor, and the CMP player plays it with a simulated host's named
 * values, with no export round trip.
 */
val RemoteWatchFacePreviewTest by testSuite {
  test("only a catalog written as Remote Compose watch face source plays its own designs") {
    assertEquals(
      WatchFaceRemotePreview,
      statusSemantics("rc-watchface/ui-builder.json").localDocumentPreview(),
    )
    assertEquals(null, statusSemantics("wff-watchface-published-v1.json").localDocumentPreview())
  }

  test("a design becomes watchface-remote's node tree with its properties as text") {
    val tree = assertNotNull(design("rc-watchface", "remote-watch-face").remoteWatchFaceTree())
    assertEquals("wff/scene", tree.component)
    val content = tree.slots.getValue("content")
    val ticks = content.single { it.id == "ticks" }
    assertEquals("rc/tick-ring", ticks.component)
    assertEquals("200", ticks.properties["radius"])
    assertEquals("450", tree.properties["width"])
  }

  test("the simulated host sets the named values a host supplies") {
    val values = RemoteWatchFaceHost(ambient = true, insetBottom = 150f).namedValues()
    assertEquals(RcNamedValue.FloatValue(1f), values["USER:watchface.ambient"])
    assertEquals(RcNamedValue.FloatValue(150f), values["USER:watchface.inset.bottom"])
    assertEquals(RcNamedValue.FloatValue(0f), values["USER:watchface.motion.reduced"])
  }

  test("layout state controls are offered only for a design with layout states") {
    assertFalse(design("rc-watchface", "remote-watch-face").hasLayoutStates())
  }

  test("the design captures as a Remote Compose document") {
    val tree = assertNotNull(design("rc-watchface", "remote-watch-face").remoteWatchFaceTree())
    val bytes =
      kotlinx.coroutines.runBlocking {
        ee.schimke.watchface.remote.captureRemoteWatchFace(tree, 450)
      }
    assertTrue(bytes.size > 1000, "${bytes.size} bytes")
  }

  test("a media strip clears itself, unless the viewer sets the inset meanwhile") {
    runBlocking {
      val scope = CoroutineScope(coroutineContext + Job())
      try {
        val state = RemoteWatchFaceHostState(scope, stripMillis = 100)
        state.mediaStrip()
        assertEquals(RemoteWatchFaceHost.MEDIA_STRIP, state.host.insetBottom)
        delay(300)
        assertEquals(0f, state.host.insetBottom, "the strip cleared itself")

        // A change from any tab's controls goes through the shared state, so it cancels the reset.
        state.mediaStrip()
        state.update(state.host.copy(insetBottom = 60f))
        delay(300)
        assertEquals(60f, state.host.insetBottom, "the viewer's inset stays")

        // Another change keeps a running strip; a second strip restarts its time.
        state.mediaStrip()
        state.update(state.host.copy(reducedMotion = true))
        delay(60)
        state.mediaStrip()
        delay(60)
        assertEquals(
          RemoteWatchFaceHost.MEDIA_STRIP,
          state.host.insetBottom,
          "the second strip's time",
        )
        assertTrue(state.host.reducedMotion)
        delay(300)
        assertEquals(0f, state.host.insetBottom)
      } finally {
        scope.cancel()
      }
    }
  }

  test("an expanded slot holds for a while, one slot at a time, and the player hears the clear") {
    runBlocking {
      val scope = CoroutineScope(coroutineContext + Job())
      try {
        val state = RemoteWatchFaceHostState(scope, expandedMillis = 100)
        fun value(slot: Int) =
          (state.host.namedValues()["USER:watchface.complication.$slot.expanded"]
              as? RcNamedValue.FloatValue)
            ?.value
        state.expand(2)
        assertEquals(1f, value(2))
        state.expand(3)
        assertEquals(0f, value(2), "another slot clears the first")
        assertEquals(1f, value(3))
        delay(300)
        assertEquals(0f, value(3), "the update resolved; the 0 is still sent")
      } finally {
        scope.cancel()
      }
    }
  }

  test("a design without expandable slots offers none") {
    assertEquals(emptyList(), design("rc-watchface", "adaptive-watch-face").expandableSlots())
  }

  test("an expandable slot is offered by its slot id") {
    val template = design("rc-watchface", "adaptive-watch-face")
    val root = template.roots.single()
    val scene = template.nodes.getValue(root)
    val expandable =
      ee.schimke.composeai.uibuilder.export.UiBuilderNode(
        id = "expandable",
        componentId = "rc/expandable-slot",
        slots = mapOf("compact" to listOf("steps")),
      )
    val content = scene.slots.getValue("content").map { if (it == "steps") "expandable" else it }
    val document =
      template.copy(
        nodes =
          template.nodes +
            mapOf(
              root to scene.copy(slots = scene.slots + ("content" to content)),
              "expandable" to expandable,
            ),
      )
    assertTrue(document.hasLayoutStates())
    assertEquals(listOf(0), document.expandableSlots(), "the step count's slot 0")
  }

  test("the Preview plays the design's watch face") {
    runSkikoComposeUiTest(Size(400f, 400f), Density(1f)) {
      val document = design("rc-watchface", "remote-watch-face")
      setContent {
        RemoteWatchFacePreviewPane(
          document = document,
          host = RemoteWatchFaceHost(),
          modifier = Modifier.size(400.dp),
        )
      }
      fun lit(): Int {
        val pixels =
          onNodeWithContentDescription("Watch face preview").captureToImage().toPixelMap()
        var count = 0
        for (x in 0 until pixels.width step 4) for (y in 0 until pixels.height step 4) {
          val c = pixels[x, y]
          if (c.red + c.green + c.blue > 0.3f) count++
        }
        return count
      }
      waitUntil(timeoutMillis = 30_000) { lit() > 200 }
    }
  }
}

private val fixtures: File by lazy {
  generateSequence(File("").absoluteFile) { it.parentFile }
    .map { File(it, "docs/design/fixtures/ui-builder") }
    .first { it.isDirectory }
}

/** A catalog fixture's `statusSemantics`: a catalog file, or a published catalog envelope. */
private fun statusSemantics(file: String): JsonObject =
  Json.parseToJsonElement(File(fixtures, file).readText())
    .jsonObject
    .getValue("statusSemantics")
    .jsonObject

private fun design(catalog: String, name: String): UiBuilderDocument =
  Json.decodeFromString(
    UiBuilderDocument.serializer(),
    File(fixtures, "$catalog/designs/$name.json").readText(),
  )
