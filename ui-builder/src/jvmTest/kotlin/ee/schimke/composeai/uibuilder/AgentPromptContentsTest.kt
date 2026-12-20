package ee.schimke.composeai.uibuilder

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class AgentPromptContentsTest {
  private class Host(
    override val promptTargets: List<UiBuilderAgentPromptTarget> = emptyList(),
    override val cursorInstallAvailable: Boolean = false,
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

  @Test
  fun `background handoff asks for a personal runtime and review before shared writes`() =
    runComposeUiTest {
      val host = Host()
      setContent { MaterialTheme { AgentPromptContents(host) {} } }
      onNodeWithText("Copy monitoring prompt").performScrollTo().performClick()
      waitForIdle()
      assertTrue(host.copied.contains("ui_builder_await_comments"))
      assertTrue(host.copied.contains("your own runtime"))
      assertTrue(host.copied.contains("ask before posting replies"))
      assertTrue(host.copied.contains("Do not send provider credentials"))
    }

  @Test
  fun `editing and clicking copies the visible prompt`() = runComposeUiTest {
    val host = Host()
    setContent { MaterialTheme { AgentPromptContents(host) {} } }
    onNodeWithText("Instructions for all designs").assertDoesNotExist()
    onNodeWithText("My agent is already set up").assertDoesNotExist()
    onNodeWithText("Prompt").performTextReplacement("My edited prompt")
    onNodeWithText("Prompt").performTouchInput { click() }
    waitForIdle()
    assertEquals("My edited prompt", host.copied)
    onNodeWithText("Prompt").performTextReplacement("Updated again")
    onNodeWithText("Copy prompt").performScrollTo().performClick()
    waitForIdle()
    assertEquals("Updated again", host.copied)
  }

  @Test
  fun `customization survives collapsing and setup has one remembered choice`() = runComposeUiTest {
    val host = Host()
    setContent { MaterialTheme { AgentPromptContents(host) {} } }
    onNodeWithText("Talk to it on the canvas").performScrollTo().assertExists()
    onNodeWithText("Customize").performScrollTo().performClick()
    onNodeWithText("Instructions for this design")
      .performScrollTo()
      .performTextReplacement("Use purple")
    onNodeWithText("Customize").performScrollTo().performClick()
    onNodeWithText("Instructions for this design").assertDoesNotExist()
    onNodeWithText("Include setup").performScrollTo().performClick()
    onNodeWithText("Copy prompt").performScrollTo().performClick()
    waitForIdle()
    assertEquals("Design prompt; setup=true; Use purple", host.copied)
    assertFalse(host.preferences.connectedBefore)
    assertEquals("Use purple", host.preferences.documentInstructions)
    onNodeWithText("Include setup").performScrollTo().performClick()
    onNodeWithText("Copy prompt").performScrollTo().performClick()
    waitForIdle()
    assertTrue(host.preferences.connectedBefore)
    assertEquals("Design prompt; setup=false; Use purple", host.copied)
  }

  @Test
  fun `host deep link actions open edited prompt and connect Cursor when supported`() =
    runComposeUiTest {
      val host =
        Host(promptTargets = UiBuilderAgentPromptTarget.entries, cursorInstallAvailable = true)
      setContent { MaterialTheme { AgentPromptContents(host) {} } }
      onNodeWithText("Prompt").performTextReplacement("Review my screen")
      onNodeWithText("Open in Claude").performScrollTo().performClick()
      assertEquals(UiBuilderAgentPromptTarget.Claude, host.openedTarget)
      assertEquals("Review my screen", host.openedPrompt)
      onNodeWithText("Open in ChatGPT").performScrollTo().performClick()
      assertEquals(UiBuilderAgentPromptTarget.ChatGpt, host.openedTarget)
      onNodeWithText("Open in Codex").performScrollTo().performClick()
      assertEquals(UiBuilderAgentPromptTarget.Codex, host.openedTarget)
      onNodeWithText("Include setup").performScrollTo().performClick()
      onNodeWithText("Add to Cursor").performScrollTo().performClick()
      assertEquals(1, host.cursorConnected)
    }

  @OptIn(ExperimentalEncodingApi::class)
  @Test
  fun `deep link builders encode prompts and MCP endpoints cleanly without credentials`() {
    assertEquals(
      "https://claude.ai/new?q=Hello%20world%0Aline%202%20%26%20more",
      agentPromptDeepLink(UiBuilderAgentPromptTarget.Claude, "  Hello world\nline 2 & more  "),
    )
    assertEquals(
      "https://chatgpt.com/?q=Hello%20world",
      agentPromptDeepLink(UiBuilderAgentPromptTarget.ChatGpt, "Hello world"),
    )
    assertEquals(
      "codex://new?prompt=Hello%20world",
      agentPromptDeepLink(UiBuilderAgentPromptTarget.Codex, "Hello world"),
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
