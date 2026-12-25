@file:OptIn(ExperimentalTestApi::class, ExperimentalEncodingApi::class)

package ee.schimke.composeai.uibuilder

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.editor.AgentPromptContents
import ee.schimke.composeai.uibuilder.editor.UiBuilderAgentHost
import ee.schimke.composeai.uibuilder.editor.UiBuilderAgentPreferences
import ee.schimke.composeai.uibuilder.editor.UiBuilderAgentPromptTarget
import ee.schimke.composeai.uibuilder.editor.UiBuilderCollaborator
import ee.schimke.composeai.uibuilder.editor.agentPromptDeepLink
import ee.schimke.composeai.uibuilder.editor.cursorMcpInstallDeepLink
import ee.schimke.composeai.uibuilder.editor.vsCodeMcpInstallDeepLink
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

val AgentPromptContentsTest by testSuite {
  test("launched and copied prompts include canvas comment monitoring by default") {
    runComposeUiTest {
      val host = AgentPromptContentsHost(promptTargets = UiBuilderAgentPromptTarget.entries)
      setContent { MaterialTheme { AgentPromptContents(host) {} } }
      onNodeWithText("Watch canvas comments").assertDoesNotExist()
      onNodeWithText("Antigravity").performScrollTo().performClick()
      waitForIdle()
      assertEquals(UiBuilderAgentPromptTarget.Antigravity, host.openedTarget)
      assertTrue(host.openedPrompt.contains("ui_builder_await_comments"))
      assertTrue(host.openedPrompt.contains("do not keep polling indefinitely"))
      assertTrue(host.openedPrompt.contains("your own runtime"))
      assertTrue(host.openedPrompt.contains("ask before posting replies"))
      assertTrue(host.openedPrompt.contains("never send provider credentials"))
      onNodeWithText("Copy prompt").performScrollTo().performClick()
      waitForIdle()
      assertTrue(host.copied.contains("ui_builder_await_comments"))
    }
  }

  test("prompt and setup stay collapsed by default and open cleanly on demand") {
    runComposeUiTest {
      val host = AgentPromptContentsHost()
      setContent { MaterialTheme { AgentPromptContents(host) {} } }
      onNodeWithText("Prompt").assertDoesNotExist()
      onNodeWithText("Instructions for all designs").assertDoesNotExist()
      onNodeWithText("No recent activity").assertDoesNotExist()
      onNodeWithText("You · browser").assertDoesNotExist()
      onNodeWithText("Show prompt & setup").performClick()
      onNodeWithText("Prompt").performTextReplacement("My edited prompt")
      onNodeWithText("Prompt").performTouchInput { click() }
      waitForIdle()
      assertEquals("My edited prompt", host.copied)
      onNodeWithText("Prompt").performTextReplacement("Updated again")
      onNodeWithText("Copy prompt").performScrollTo().performClick()
      waitForIdle()
      assertEquals("Updated again", host.copied)
    }
  }

  test("customization survives collapsing and setup has one remembered choice") {
    runComposeUiTest {
      val host = AgentPromptContentsHost(monitoringHandoffAvailable = false)
      setContent { MaterialTheme { AgentPromptContents(host) {} } }
      onNodeWithText("Show prompt & setup").performClick()
      onNodeWithText("Instructions for this design")
        .performScrollTo()
        .performTextReplacement("Use purple")
      onNodeWithText("Hide prompt & setup").performScrollTo().performClick()
      onNodeWithText("Instructions for this design").assertDoesNotExist()
      onNodeWithText("Show prompt & setup").performScrollTo().performClick()
      onNodeWithText("Include setup in prompt").performScrollTo().performClick()
      onNodeWithText("Copy prompt").performScrollTo().performClick()
      waitForIdle()
      assertEquals("Design prompt; setup=true; Use purple", host.copied)
      assertFalse(host.preferences.connectedBefore)
      assertEquals("Use purple", host.preferences.documentInstructions)
      onNodeWithText("Include setup in prompt").performScrollTo().performClick()
      onNodeWithText("Copy prompt").performScrollTo().performClick()
      waitForIdle()
      assertTrue(host.preferences.connectedBefore)
      assertEquals("Design prompt; setup=false; Use purple", host.copied)
    }
  }

  test("choosing an agent remembers it as the sticky primary action and Switch agent changes it") {
    runComposeUiTest {
      val host =
        AgentPromptContentsHost(
          promptTargets = UiBuilderAgentPromptTarget.entries,
          cursorInstallAvailable = true,
        )
      setContent { MaterialTheme { AgentPromptContents(host) {} } }
      onNodeWithText("Show prompt & setup").performClick()
      onNodeWithText("Prompt").performTextReplacement("Review my screen")
      onNodeWithText("Claude").performScrollTo().performClick()
      assertEquals(UiBuilderAgentPromptTarget.Claude, host.openedTarget)
      assertEquals("Review my screen", host.openedPrompt)
      assertEquals(UiBuilderAgentPromptTarget.Claude.name, host.preferences.preferredTarget)
      onNodeWithText("Open in Claude").assertExists()
      onNodeWithText("Codex").assertDoesNotExist()
      onNodeWithText("Switch agent").performScrollTo().performClick()
      onNodeWithText("Codex").performScrollTo().performClick()
      assertEquals(UiBuilderAgentPromptTarget.Codex, host.openedTarget)
      assertEquals(UiBuilderAgentPromptTarget.Codex.name, host.preferences.preferredTarget)
      onNodeWithText("Open in Codex").assertExists()
      onNodeWithText("Switch agent").performScrollTo().performClick()
      onNodeWithText("Antigravity").performScrollTo().performClick()
      assertEquals(UiBuilderAgentPromptTarget.Antigravity, host.openedTarget)
      assertEquals(UiBuilderAgentPromptTarget.Antigravity.name, host.preferences.preferredTarget)
      onNodeWithText("Switch agent").performScrollTo().performClick()
      onNodeWithText("ChatGPT").performScrollTo().performClick()
      assertEquals(UiBuilderAgentPromptTarget.ChatGpt, host.openedTarget)
      onNodeWithText("Add to Cursor").performScrollTo().performClick()
      assertEquals(1, host.cursorConnected)
    }
  }

  test("deep link builders encode prompts and MCP endpoints cleanly without credentials") {
    assertEquals(
      "https://claude.ai/new?q=Hello%20world%0Aline%202%20%26%20more",
      agentPromptDeepLink(UiBuilderAgentPromptTarget.Claude, "  Hello world\nline 2 & more  "),
    )
    assertEquals(
      "codex://new?prompt=Hello%20world",
      agentPromptDeepLink(UiBuilderAgentPromptTarget.Codex, "Hello world"),
    )
    assertEquals(
      "antigravity://open?prompt=Hello%20world",
      agentPromptDeepLink(UiBuilderAgentPromptTarget.Antigravity, "Hello world"),
    )
    assertEquals(
      "https://chatgpt.com/?q=Hello%20world",
      agentPromptDeepLink(UiBuilderAgentPromptTarget.ChatGpt, "Hello world"),
    )
    assertEquals(
      "https://chatgpt.com/?q=Hello%20world",
      ee.schimke.composeai.uibuilder.editor.agentPromptFallbackUrl(
        UiBuilderAgentPromptTarget.Codex,
        "Hello world",
      ),
    )
    assertEquals(
      "https://antigravity.google.com",
      ee.schimke.composeai.uibuilder.editor.agentPromptFallbackUrl(
        UiBuilderAgentPromptTarget.Antigravity,
        "Hello world",
      ),
    )
    assertEquals(
      null,
      ee.schimke.composeai.uibuilder.editor.agentPromptFallbackUrl(
        UiBuilderAgentPromptTarget.Claude,
        "Hello world",
      ),
    )
    assertEquals(
      null,
      ee.schimke.composeai.uibuilder.editor.agentPromptFallbackUrl(
        UiBuilderAgentPromptTarget.ChatGpt,
        "Hello world",
      ),
    )
    val huge = "a".repeat(20_000)
    assertEquals(
      "https://claude.ai/new?q=${"a".repeat(12_000)}",
      agentPromptDeepLink(UiBuilderAgentPromptTarget.Claude, huge),
    )
    val vsCode = vsCodeMcpInstallDeepLink("https://preview.coo.ee/mcp", "compose-preview-catalog")
    assertTrue(vsCode.startsWith("vscode:mcp/install?"))
    assertTrue(vsCode.contains("compose-preview-catalog"))
    val cursor = cursorMcpInstallDeepLink("https://preview.coo.ee/mcp", "compose-preview-catalog")
    val expectedBase64 =
      Base64.encode("""{"url":"https://preview.coo.ee/mcp"}""".encodeToByteArray())
    assertTrue(
      cursor.startsWith(
        "cursor://anysphere.cursor-deeplink/mcp/install?name=compose-preview-catalog&config=",
      ),
    )
    assertTrue(cursor.endsWith(expectedBase64.replace("=", "%3D")))
  }
}

private class AgentPromptContentsHost(
  override val promptTargets: List<UiBuilderAgentPromptTarget> = emptyList(),
  override val cursorInstallAvailable: Boolean = false,
  override val monitoringHandoffAvailable: Boolean = true,
) : UiBuilderAgentHost {
  override var preferences by
    mutableStateOf(
      UiBuilderAgentPreferences(connectedBefore = true, generalInstructions = "Keep it concise"),
    )
  override val agents = emptyList<UiBuilderCollaborator>()
  var copied = ""
  var openedTarget: UiBuilderAgentPromptTarget? = null
  var openedPrompt = ""
  var cursorConnected = 0

  override fun prompt(includeSetup: Boolean, instructions: String) =
    "Design prompt; setup=$includeSetup; $instructions"

  override fun save(preferences: UiBuilderAgentPreferences): String? {
    this.preferences = preferences
    return null
  }

  override suspend fun copy(text: String): String {
    copied = text
    return "Copied"
  }

  override fun openPrompt(target: UiBuilderAgentPromptTarget, prompt: String) {
    openedTarget = target
    openedPrompt = prompt
  }

  override fun openSetup() {}

  override fun connectVsCode() {}

  override fun connectCursor() {
    cursorConnected++
  }
}
