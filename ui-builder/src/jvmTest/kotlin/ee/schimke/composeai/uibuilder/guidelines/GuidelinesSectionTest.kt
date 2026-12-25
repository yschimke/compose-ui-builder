@file:OptIn(ExperimentalTestApi::class)

package ee.schimke.composeai.uibuilder.guidelines

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.editor.GuidelinesSection
import ee.schimke.composeai.uibuilder.editor.ProblemsInspector
import ee.schimke.composeai.uibuilder.editor.UiBuilderEditorEvent
import ee.schimke.composeai.uibuilder.editor.promptForCopy
import ee.schimke.composeai.uibuilder.export.UiBuilderDocument
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json

val GuidelinesSectionTest by testSuite {
  test("a prompt that lands for an earlier revision is rebuilt for the design on screen") {
    runComposeUiTest {
      val controller = DesignGuidelineController(GuidelinesSectionHost())
      val earlier = document().copy(revision = 0)
      kotlinx.coroutines.runBlocking {
        controller.preview(earlier, DesignGuidelineController.encode(earlier))
      }
      assertEquals(
        0,
        assertIs<DesignGuidelineController.PromptView.Shown>(controller.prompt.value)
          .request
          .revision,
      )
      setContent { MaterialTheme { IssuesPanel(controller, {}) } }
      waitUntil(timeoutMillis = 5_000) {
        (controller.prompt.value as? DesignGuidelineController.PromptView.Shown)
          ?.request
          ?.revision == 1
      }
    }
  }

  test("the prompt is readable without a server key, with where it came from") {
    runComposeUiTest {
      val controller = DesignGuidelineController(GuidelinesSectionHost())
      setContent { MaterialTheme { IssuesPanel(controller, {}) } }
      onNodeWithText("Connect OpenRouter").assertDoesNotExist()
      onNodeWithText("Copy agent prompt").assertExists()
      onNodeWithText("Show the prompt").performScrollTo().performClick()
      waitUntil(timeoutMillis = 5_000) {
        onAllNodesWithText("Where this prompt comes from").fetchSemanticsNodes().isNotEmpty()
      }
      onNodeWithText("Open the rule set").assertExists()
      onNodeWithContentDescription("Copy the prompt").assertExists()
      onNodeWithText("System prompt").assertExists()
      val request =
        assertIs<DesignGuidelineController.PromptView.Shown>(controller.prompt.value).request
      assertTrue("ruleId: wear.layout.responsive-width" in request.userText)
      onNodeWithText("Hide the prompt").performScrollTo().performClick()
      onNodeWithText("Where this prompt comes from").assertDoesNotExist()
    }
  }

  test("the design's recorded result shows who ran it, and when it is stale") {
    runComposeUiTest {
      val host = GuidelinesSectionHost()
      host.shared =
        DesignGuidelineRecord(
          revision = 0,
          model = "anthropic/claude-haiku-5.5",
          rulesVersion = 3,
          asked = listOf("wear.layout.responsive-width"),
          verdicts =
            DesignGuidelinePrompt.parseVerdicts(
              """{"verdicts":[{"ruleId":"wear.layout.responsive-width","verdict":"fail",""" +
                """"confidence":0.9,"nodeIds":["stop"],"reason":"Recorded by an agent."}]}""",
            ),
          ranBy = "agent:review-bot",
        )
      val controller = DesignGuidelineController(host)
      setContent { MaterialTheme { IssuesPanel(controller, {}) } }
      waitUntil(timeoutMillis = 5_000) {
        onAllNodesWithText("Recorded by an agent.").fetchSemanticsNodes().isNotEmpty()
      }
      onNodeWithText("run by agent:review-bot", substring = true).assertExists()
      onNodeWithText("Checked an earlier revision", substring = true).assertExists()
    }
  }

  test("the copied prompt leaves picture bytes out") {
    val request =
      DesignGuidelinePrompt.prepare(
        DesignGuidelineRuleSet.Bundled,
        "workout",
        1,
        DesignGuidelineController.encode(document()),
        "data:image/png;base64,SECRETBYTES",
        null,
      )
    val copied = promptForCopy(request)
    assertTrue("SECRETBYTES" !in copied)
    assertTrue("device picture" in copied)
  }

  test("a server check lists what broke and goes to the layer it is about") {
    runComposeUiTest {
      val host =
        GuidelinesSectionHost().apply {
          access = DesignGuidelineHost.ServerCheckAccess(true, "deepseek/deepseek-v4.1-flash", null)
          serverOutcome =
            DesignGuidelineHost.ServerCheckOutcome.Recorded(
              DesignGuidelineRecord(
                revision = 1,
                model = "deepseek/deepseek-v4.1-flash",
                rulesVersion = 6,
                asked = listOf("wear.layout.responsive-width"),
                verdicts =
                  DesignGuidelinePrompt.parseVerdicts(
                    """{"verdicts":[{"ruleId":"wear.layout.responsive-width","verdict":"fail",""" +
                      """"confidence":0.9,"nodeIds":["stop"],"reason":"The Stop button has a fixed width."}]}""",
                  ),
                ranBy = "github:yschimke",
              ),
            )
        }
      val controller = DesignGuidelineController(host)
      val events = mutableListOf<UiBuilderEditorEvent>()
      setContent { MaterialTheme { IssuesPanel(controller, { events += it }) } }
      waitUntil(timeoutMillis = 5_000) {
        onAllNodesWithText("Check guidelines").fetchSemanticsNodes().isNotEmpty()
      }
      onNodeWithText("Check guidelines").performClick()
      waitUntil(timeoutMillis = 5_000) {
        onAllNodesWithText("The Stop button has a fixed width.").fetchSemanticsNodes().isNotEmpty()
      }
      assertEquals(1, host.serverChecks)
      onNodeWithContentDescription("Go to layer stop").performScrollTo().performClick()
      assertEquals(UiBuilderEditorEvent.SelectNode("stop"), events.first())
    }
  }
}

private class GuidelinesSectionHost : DesignGuidelineHost {
  var shared: DesignGuidelineRecord? = null
  var access: DesignGuidelineHost.ServerCheckAccess? = null
  var serverOutcome: DesignGuidelineHost.ServerCheckOutcome =
    DesignGuidelineHost.ServerCheckOutcome.Refused("none")
  var serverChecks = 0

  override suspend fun sharedResult() = shared

  override suspend fun serverAccess() = access

  override suspend fun runServerCheck(
    document: UiBuilderDocument,
  ): DesignGuidelineHost.ServerCheckOutcome {
    serverChecks++
    return serverOutcome
  }
}

/** The section as the editor shows it: the first item of the Issues list, which scrolls. */
@androidx.compose.runtime.Composable
private fun IssuesPanel(
  controller: DesignGuidelineController,
  dispatch: (UiBuilderEditorEvent) -> Unit,
) {
  ProblemsInspector(
    emptyList(),
    dispatch,
    header = { GuidelinesSection(controller, document(), {}, dispatch) },
  )
}

private fun document(): UiBuilderDocument =
  Json.decodeFromString(
    UiBuilderDocument.serializer(),
    """
      {
        "schema": "compose-ui-builder-document/v1-candidate",
        "id": "workout", "title": "Workout", "revision": 1,
        "catalogPin": {"systemId": "wear-m3"},
        "environment": {"widthDp": 192, "heightDp": 192},
        "stateVariables": {},
        "roots": ["stop"],
        "nodes": {"stop": {"id": "stop", "componentId": "wear-m3/button",
          "modifiers": [{"type": "width", "value": 80}]}}
      }
      """,
  )
