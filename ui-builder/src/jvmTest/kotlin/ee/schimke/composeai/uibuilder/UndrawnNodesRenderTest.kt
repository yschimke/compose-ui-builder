@file:OptIn(ExperimentalTestApi::class)

package ee.schimke.composeai.uibuilder

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runDesktopComposeUiTest
import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.canvas.UiBuilderPlaceholderRefused
import ee.schimke.composeai.uibuilder.editor.undrawnStatusLabel
import ee.schimke.composeai.uibuilder.export.LovelaceConfigExporter
import ee.schimke.composeai.uibuilder.renderer.sdk.UiBuilderUndrawnNode
import ee.schimke.composeai.uibuilder.renderer.sdk.UiBuilderUndrawnNodes
import ee.schimke.composeai.uibuilder.renderer.sdk.undrawnGenerationKey
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * The editing canvas says which nodes it did not draw as themselves, so a diagnostic box is never
 * the only sign that it disagrees with the export and the device previews.
 */
val UndrawnNodesRenderTest by testSuite {
  testFixture {
    object {
      fun reset() = UiBuilderUndrawnNodes.clear()
    }
  }
    .closeWith { reset() }
    .asContextForEach {
      test("a component the canvas cannot draw is recorded, and a drawing is not") {
        runDesktopComposeUiTest(width = 600, height = 400) {
          val document = decodeProductionRendererDocument(DOCUMENT)
          setContent { ProductionUiBuilderSurface(document) }
          waitForIdle()

          assertEquals(
            listOf(
              UiBuilderUndrawnNode("mystery", "nowhere/mystery", UiBuilderUndrawnNode.UNSUPPORTED),
            ),
            UiBuilderUndrawnNodes.forGeneration(
              undrawnGenerationKey(document.id, document.revision),
            ),
          )
        }
      }

      test("a strict export render refuses a placeholder, naming it, and draws a design it can") {
        val document = decodeProductionRendererDocument(DOCUMENT)
        val refused =
          assertFailsWith<UiBuilderPlaceholderRefused> {
            runDesktopComposeUiTest(width = 600, height = 400) {
              setContent { ProductionUiBuilderSurface(document, refusePlaceholders = true) }
              waitForIdle()
            }
          }
        assertEquals("nowhere/mystery", refused.componentId)
        assertTrue(refused.message!!.contains("opt into placeholders"), refused.message)

        // Every node drawable: strict changes nothing.
        val drawable =
          decodeProductionRendererDocument(
            DOCUMENT.replace("""["canvas","mystery"]""", """["canvas"]"""),
          )
        runDesktopComposeUiTest(width = 600, height = 400) {
          setContent { ProductionUiBuilderSurface(drawable, refusePlaceholders = true) }
          waitForIdle()
        }
      }

      test("a strict export render refuses a Lovelace card it has no host preview for") {
        val dashboard =
          LovelaceConfigExporter.import(
            Json.parseToJsonElement(
                """{"views":[{"type":"sections","title":"Home","sections":[{"type":"grid",
               "cards":[{"type":"tile","entity":"light.kitchen"}]}]}]}""",
              )
              .jsonObject,
            "lovelace-strict",
            buildJsonObject {
              put("systemId", "lovelace")
              put("catalogRevision", "candidate")
              put("capabilityDigest", "candidate")
              put("nativeRuntimeId", "candidate")
            },
          )
        val refused =
          assertFailsWith<UiBuilderPlaceholderRefused> {
            runDesktopComposeUiTest(width = 600, height = 400) {
              setContent { ProductionUiBuilderSurface(dashboard, refusePlaceholders = true) }
              waitForIdle()
            }
          }
        assertTrue(refused.componentId.startsWith("lovelace/card/"), refused.componentId)
        // Opted in: drawn as its stand-in, as before.
        runDesktopComposeUiTest(width = 600, height = 400) {
          setContent { ProductionUiBuilderSurface(dashboard) }
          waitForIdle()
        }
      }

      test("the status bar names the components, most severe colouring aside") {
        assertNull(undrawnStatusLabel(emptyList()))
        assertEquals(
          "3 not drawn here: draw/canvas, nowhere/mystery",
          undrawnStatusLabel(
            listOf(
              UiBuilderUndrawnNode("a", "draw/canvas", UiBuilderUndrawnNode.UNSUPPORTED),
              UiBuilderUndrawnNode("b", "draw/canvas", UiBuilderUndrawnNode.UNSUPPORTED),
              UiBuilderUndrawnNode("c", "nowhere/mystery", UiBuilderUndrawnNode.STAND_IN),
            ),
          ),
        )
        assertEquals(
          "4 not drawn here: a/a, b/b, c/c +1",
          undrawnStatusLabel(
            listOf("a/a", "b/b", "c/c", "d/d").map {
              UiBuilderUndrawnNode(it, it, UiBuilderUndrawnNode.STAND_IN)
            },
          ),
        )
      }
    }
}

private val DOCUMENT =
  """
  {"schema":"compose-ui-builder-document/v1-candidate","id":"undrawn","title":"Undrawn",
   "revision":3,
   "catalogPin":{"systemId":"remote-m3","catalogRevision":"candidate",
     "capabilityDigest":"candidate","nativeRuntimeId":"candidate"},
   "environment":{"widthDp":216,"heightDp":124,"density":2.0,"theme":"dark",
     "locale":"en-US","fontScale":1.0,"layoutDirection":"ltr"},
   "stateVariables":{},"roots":["widget"],
   "nodes":{
    "widget":{"id":"widget","componentId":"remote-m3/widget-container-large",
      "properties":{},"modifiers":[],
      "slots":{"background":[],"content":["row"]},"eventBindings":{}},
    "row":{"id":"row","componentId":"layout/row","properties":{},"modifiers":[],
      "slots":{"children":["canvas","mystery"]},"eventBindings":{}},
    "canvas":{"id":"canvas","componentId":"draw/canvas","properties":{},
      "modifiers":[{"type":"size","widthDp":40,"heightDp":40}],
      "slots":{"ops":["square"]},"eventBindings":{}},
    "square":{"id":"square","componentId":"draw/rect","properties":{
      "color":{"type":"color","value":"#FFFF0000"}},
      "modifiers":[],"slots":{},"eventBindings":{}},
    "mystery":{"id":"mystery","componentId":"nowhere/mystery","properties":{},
      "modifiers":[],"slots":{},"eventBindings":{}}}}
  """
    .trimIndent()
