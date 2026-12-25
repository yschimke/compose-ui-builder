package ee.schimke.composeai.uibuilder

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.canvas.DeviceSceneHost
import kotlin.test.assertEquals
import kotlin.test.assertSame

/**
 * A device pane follows the design, not only the pointer: an edit must also restart the scene's
 * frame pump, or panes keep drawing the revision they opened on.
 */
@OptIn(ExperimentalTestApi::class)
val DeviceSceneHostTest by testSuite {
  test("an edit recomposes the scene with no input to the pane") {
    runComposeUiTest {
      var revision by mutableStateOf(0)
      val composed = mutableListOf<Int>()
      setContent {
        val current = revision
        DeviceSceneHost(
          key = "pane",
          sizePx = IntSize(100, 100),
          density = Density(1f),
          rotary = false,
          contentKey = current,
        ) {
          SideEffect { composed += current }
        }
      }
      waitForIdle()
      assertEquals(0, composed.last())

      revision = 1
      waitForIdle()
      assertEquals(1, composed.last())

      revision = 2
      waitForIdle()
      assertEquals(2, composed.last())
    }
  }

  /**
   * The scene resolves fonts through the editor's resolver, where the web's downloaded glyph
   * fallbacks are installed; a private resolver would re-download the same emoji font on every
   * layout.
   */
  test("the scene shares the editor's font resolver") {
    runComposeUiTest {
      val editorResolver = createFontFamilyResolver()
      var sceneResolver: FontFamily.Resolver? = null
      setContent {
        CompositionLocalProvider(LocalFontFamilyResolver provides editorResolver) {
          DeviceSceneHost(
            key = "pane",
            sizePx = IntSize(100, 100),
            density = Density(1f),
            rotary = false,
          ) {
            val resolver = LocalFontFamilyResolver.current
            SideEffect { sceneResolver = resolver }
          }
        }
      }
      waitForIdle()
      assertSame(editorResolver, sceneResolver)
    }
  }
}
