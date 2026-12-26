@file:Suppress("RestrictedApi")

package proof

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.RemoteComposeBuffer
import androidx.compose.remote.creation.compose.capture.RemoteCreationDisplayInfo
import androidx.compose.remote.creation.compose.capture.captureSingleRemoteDocument
import androidx.compose.remote.player.core.platform.AndroidRemoteContext
import androidx.test.core.app.ApplicationProvider
import de.infix.testBalloon.framework.core.TestConfig
import de.infix.testBalloon.framework.core.testSuite
import de.infix.testBalloon.integration.robolectric.RobolectricTestSuiteContent
import de.infix.testBalloon.integration.robolectric.robolectric
import de.infix.testBalloon.integration.robolectric.robolectricTestSuite
import java.io.File
import kotlin.test.*
import kotlinx.coroutines.test.runTest
import proof.boundactions.remote.RemoteRepeatedContent

val BoundActionSourceProofTest by testSuite {
  robolectricTestSuite<BoundActionSourceProofTestContent>(
    "API 35",
    testConfig = TestConfig.robolectric { sdk = 35 },
  )
}

internal class BoundActionSourceProofTestContent :
  RobolectricTestSuiteContent({
    for (density in 1..2) test("bound callbacks at density $density") { verify(density) }
  })

private fun verify(density: Int) = runTest {
  val captured =
    captureSingleRemoteDocument(
      ApplicationProvider.getApplicationContext<Context>(),
      creationDisplayInfo =
        RemoteCreationDisplayInfo(100 * density, 120 * density, 160 * density, 1f),
    ) {
      RemoteRepeatedContent()
    }
  val core =
    CoreDocument().apply {
      initFromBuffer(RemoteComposeBuffer.fromInputStream(captured.bytes.inputStream()))
    }
  val bitmap = Bitmap.createBitmap(100 * density, 120 * density, Bitmap.Config.ARGB_8888)
  val context =
    AndroidRemoteContext().apply {
      useCanvas(Canvas(bitmap))
      this.density = density.toFloat()
    }
  core.initializeContext(context)
  val output = File("build/bound-action-evidence").apply { mkdirs() }
  File(output, "remote-$density.rc").writeBytes(captured.bytes)
  fun paint() {
    bitmap.eraseColor(0)
    core.paint(context, 0)
    core.paint(context, 0)
  }
  fun save(name: String) {
    File(output, "$name-$density.png").outputStream().use {
      bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
    }
  }
  paint()
  save("remote-initial")
  // Compare every pixel with the independently generated JSON/player artifact.
  val expected =
    BitmapFactory.decodeFile(
      File("../../docs/design/evidence/ui-builder-repetition-proof/rows-$density.png").path,
    )
  assertNotNull(expected, "independent JSON/player reference")
  assertEquals(expected.width, bitmap.width)
  assertEquals(expected.height, bitmap.height)
  val actualPixels = IntArray(bitmap.width * bitmap.height)
  val expectedPixels = IntArray(actualPixels.size)
  bitmap.getPixels(actualPixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
  expected.getPixels(expectedPixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
  assertContentEquals(
    expectedPixels,
    actualPixels,
    "creation-compose and JSON must draw the same layout",
  )
  val cases =
    listOf(
      Triple(2, "select", 0xff0000ff.toInt()),
      Triple(0, "select", 0xffff0000.toInt()),
      Triple(1, "select", 0xff00ff00.toInt()),
      Triple(2, "reset", 0xffff0000.toInt()),
      Triple(2, "select", 0xff0000ff.toInt()),
      Triple(0, "reset", 0xffff0000.toInt()),
      Triple(1, "select", 0xff00ff00.toInt()),
      Triple(1, "reset", 0xffff0000.toInt()),
    )
  for ((index, step) in cases.withIndex()) {
    val (row, name, color) = step
    val x = if (name == "select") 12 else 28 + row * 8
    assertTrue(
      core.onClick(context, x.toFloat() * density, (10f + row * 24) * density),
      "$name click in row $row",
    )
    paint()
    assertEquals(
      color,
      bitmap.getPixel(30 * density, 78 * density),
      "$name from row $row retains its own bound value",
    )
    save("remote-$index-row-$row-$name")
  }
}
