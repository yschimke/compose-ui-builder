package ee.schimke.composeai.uibuilder

import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.editor.canvasFrameDp
import ee.schimke.composeai.uibuilder.editor.referencePieceCentrePx
import ee.schimke.composeai.uibuilder.export.WearWidgetHostShape
import ee.schimke.composeai.uibuilder.export.blankUiBuilderDocument
import ee.schimke.composeai.uibuilder.export.weatherWidgetUiBuilderDocument
import ee.schimke.composeai.uibuilder.reference.ReferenceImage
import ee.schimke.composeai.uibuilder.reference.ReferencePiece
import kotlin.test.assertEquals
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The canvas frames a Wear widget by its host container, not by the environment (widget designs
 * carry the phone fixture's 1280x800dp).
 */
val CanvasFrameTest by testSuite {
  test("a widget is framed by its host container in the shape being viewed") {
    val weather = weatherWidgetUiBuilderDocument("weather", JsonObject(emptyMap()), tablet)

    // The Large host's frames, from the same table the preview panes draw at.
    assertEquals(232f to 144f, weather.canvasFrameDp(WearWidgetHostShape.Rectangular))
    assertEquals(216f to 124f, weather.canvasFrameDp(WearWidgetHostShape.Squircle))
    assertEquals(230f to 168f, weather.canvasFrameDp(WearWidgetHostShape.Round))
  }

  test("a screen is framed by its environment") {
    val screen = blankUiBuilderDocument("screen", JsonObject(emptyMap()), tablet)

    assertEquals(1280f to 800f, screen.canvasFrameDp(WearWidgetHostShape.Default))
  }

  test("a reference piece over a widget converts through the widget's frame") {
    // Density 1 so the pixels are the dp, and the frame is all that decides them.
    val environment =
      JsonObject(
        mapOf(
          "widthDp" to JsonPrimitive(1280),
          "heightDp" to JsonPrimitive(800),
          "density" to JsonPrimitive(1),
        ),
      )
    val weather = weatherWidgetUiBuilderDocument("weather", JsonObject(emptyMap()), environment)
    // The piece covers the middle half of the frame, so its centre is the frame's centre.
    val piece =
      ReferencePiece(
        id = "piece",
        image = ReferenceImage(id = "img", name = "Mock", mediaType = "image/png", base64 = "AAAA"),
        left = 0.25f,
        top = 0.25f,
        right = 0.75f,
        bottom = 0.75f,
      )

    // The Rectangular Large host is 232x144, not the 1280x800 environment.
    assertEquals(
      116f to 72f,
      weather.referencePieceCentrePx(piece, WearWidgetHostShape.Rectangular),
    )
  }
}

private val tablet =
  JsonObject(mapOf("widthDp" to JsonPrimitive(1280), "heightDp" to JsonPrimitive(800)))
