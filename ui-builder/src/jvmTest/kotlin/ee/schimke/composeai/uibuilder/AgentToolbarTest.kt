@file:OptIn(ExperimentalTestApi::class)

package ee.schimke.composeai.uibuilder

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.canvas.UiBuilderBoard
import ee.schimke.composeai.uibuilder.capability.CapabilityCatalogParser
import ee.schimke.composeai.uibuilder.editor.*
import ee.schimke.composeai.uibuilder.export.UiBuilderDocument
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonObject

val AgentToolbarTest by testSuite {
  test("agent toolbar shows connect, reported agents, and unavailable state") {
    runComposeUiTest {
      lateinit var host: AgentToolbarHost
      setContent {
        host = remember { AgentToolbarHost() }
        MaterialTheme { AgentToolbarAction(host, {}) }
      }
      onNodeWithText("Connect agent").assertExists()
      assertEquals("Connect an agent", agentToolbarDescription(host))
      runOnIdle { host.agents = listOf(claude) }
      onNodeWithText("Claude Code").assertExists()
      assertTrue(agentToolbarDescription(host).contains("Claude Code · Claude Sonnet (reported)"))
      runOnIdle { host.agents = listOf(claude, codex) }
      onNodeWithText("Claude Code +1").assertExists()
      runOnIdle { host.agents = null }
      onNodeWithText("Agents").assertExists()
      assertTrue(agentToolbarDescription(host).contains("unavailable"))
    }
  }

  test("agent prompt dialog without local agent shows prompt directly with no tab row") {
    runComposeUiTest {
      lateinit var host: AgentToolbarHost
      var opened by mutableStateOf(false)
      setContent {
        host = remember { AgentToolbarHost().apply { agents = listOf(claude) } }
        MaterialTheme {
          AgentToolbarAction(host, { opened = true })
          if (opened) AgentPromptDialog(host, { opened = false }) {}
        }
      }
      onNodeWithText("Claude Code").performSemanticsAction(SemanticsActions.OnClick) { it() }
      onNodeWithText("Local agent").assertDoesNotExist()
      onNodeWithText("Your agent").assertDoesNotExist()
      onNodeWithText("Browser chat").assertDoesNotExist()
      onNodeWithText("External agent").assertDoesNotExist()
      onNodeWithText("Copy prompt").assertExists()
      onNodeWithText("Active on this design").assertExists()
      assertTrue(
        onAllNodesWithText("Claude Sonnet (reported)", substring = true)
          .fetchSemanticsNodes()
          .isNotEmpty(),
      )
    }
  }

  test("agent prompt dialog with local agent shows Local agent and Your agent tabs") {
    runComposeUiTest {
      setContent {
        val scope = rememberCoroutineScope()
        val local = remember {
          object : UiBuilderLocalAgentHost {
            override val harnesses = listOf(UiBuilderLocalHarness("codex", "Codex", true))
            override val selected = "codex"
            override val conversation = UiBuilderChatController(LocalChatHost(), scope)

            override fun select(id: String) {}

            override fun refresh() {}

            override fun openSetup() {}
          }
        }
        val host = remember { AgentToolbarHost(local = local) }
        MaterialTheme { AgentPromptDialog(host, {}) {} }
      }
      onNodeWithText("Local agent").assertExists()
      onNodeWithText("Your agent").assertExists()
      onNodeWithText("Browser chat").assertDoesNotExist()
      onNodeWithText("External agent").assertDoesNotExist()
      onNodeWithText("Copy prompt").assertDoesNotExist()
      onNodeWithText("Your agent").performClick()
      onNodeWithText("Copy prompt").assertExists()
    }
  }

  test("editor has one agent entry and preserves access notice at desktop and compact sizes") {
    // A window as wide as the widest layout, so the 1280dp box is not clipped to the default 1024.
    runDesktopComposeUiTest(width = 1280, height = 800) {
      var width by mutableStateOf(1280)
      var showAccessNotice by mutableStateOf(true)
      val host = AgentToolbarHost()
      var sharingOpened = 0
      val empty = JsonObject(emptyMap())
      val document =
        UiBuilderDocument(
          "ui-builder-document.v1",
          "toolbar",
          "Design",
          1,
          empty,
          empty,
          empty,
          listOf("board"),
          mapOf("board" to UiBuilderBoard.node("board")),
        )
      val catalog =
        CapabilityCatalogParser.parse(
          checkNotNull(object {}.javaClass.getResource("/m3-catalog-capabilities-v1.json"))
            .readText(),
        )
      setContent {
        MaterialTheme {
          Box(Modifier.width(width.dp).height(800.dp).testTag("agent-toolbar-layout")) {
            UiBuilderEditor(
              document,
              catalog,
              agentHost = host,
              visibilityLabel = "Private · invited collaborators only",
              onManageVisibility = { sharingOpened++ },
              openingNotice = if (showAccessNotice) "Read-only" else null,
              openingNoticeAction =
                if (showAccessNotice) EditorNoticeAction("Sign in") {} else null,
            )
          }
        }
      }
      val output = File("build/agent-toolbar").apply { mkdirs() }
      for ((name, size) in listOf("desktop" to 1280, "compact" to 412)) {
        runOnIdle {
          width = size
          showAccessNotice = true
          host.agents = emptyList()
        }
        waitForIdle()
        onAllNodesWithText("Connect agent").assertCountEquals(1)
        onNodeWithText("Bring your agent into this design").assertDoesNotExist()
        onNodeWithText("Read-only").assertExists()
        onNodeWithText("Sign in").assertExists()
        onAllNodesWithText("Private · invited collaborators only").assertCountEquals(0)
        if (size > 840) {
          onNodeWithContentDescription("Sharing · Private · invited collaborators only")
            .performSemanticsAction(SemanticsActions.OnClick) { it() }
        }
        assertEquals(1, sharingOpened)
        runOnIdle { showAccessNotice = false }
        waitForIdle()
        ImageIO.write(
          onNodeWithTag("agent-toolbar-layout").captureToImage().toAwtImage(),
          "png",
          File(output, "$name-connect.png"),
        )
        runOnIdle { host.agents = listOf(claude) }
        waitForIdle()
        onNodeWithText("Claude Code").assertExists()
        ImageIO.write(
          onNodeWithTag("agent-toolbar-layout").captureToImage().toAwtImage(),
          "png",
          File(output, "$name-agent.png"),
        )
      }
      onNodeWithContentDescription("More editor actions").performSemanticsAction(
        SemanticsActions.OnClick,
      ) {
        it()
      }
      onNodeWithText("Private · invited collaborators only").assertExists()
      onNodeWithText("Sharing").performSemanticsAction(SemanticsActions.OnClick) { it() }
      assertEquals(2, sharingOpened)
    }
  }

  // The fold follows the window size class, so each width is its own window rather than a resized
  // box inside one.
  testSuite(
    "hosted toolbar folds session actions and viewers into More below the Large width class",
  ) {
    for (width in listOf(960, 848)) {
      test("at $width dp") {
        hostedToolbar(width) { output ->
          // The agent control and More are the trailing controls the row used to clip.
          assertFullyOnToolbar(hasText("Connect agent"), 100.dp)
          assertFullyOnToolbar(hasContentDescription("More editor actions"), 40.dp)
          onNodeWithContentDescription("New design").assertDoesNotExist()
          onNodeWithContentDescription("Fork this design").assertDoesNotExist()
          onNodeWithContentDescription("Sharing · Private · invited collaborators only")
            .assertDoesNotExist()
          onNodeWithText("Viewers · 2").assertDoesNotExist()
          onNodeWithContentDescription("More editor actions").performSemanticsAction(
            SemanticsActions.OnClick,
          ) {
            it()
          }
          onNodeWithText("New design").assertIsDisplayed()
          onNodeWithText("Fork this design").assertIsDisplayed()
          onNodeWithText("Private · invited collaborators only").assertIsDisplayed()
          onNodeWithText("Viewers · 2").assertIsDisplayed()
          onNodeWithText("Ada · browser").assertIsDisplayed()
          onNodeWithText("Fork this design").performSemanticsAction(SemanticsActions.OnClick) {
            it()
          }
          assertEquals(1, forked)
          onNodeWithContentDescription("More editor actions").performSemanticsAction(
            SemanticsActions.OnClick,
          ) {
            it()
          }
          onNodeWithText("Sharing").performSemanticsAction(SemanticsActions.OnClick) { it() }
          assertEquals(1, sharingOpened)
          capture(output, "intermediate-$width.png")
        }
      }
    }
  }

  test("hosted toolbar shows every action from the Large width class up") {
    hostedToolbar(1440) { output ->
      capture(output, "wide-1440.png")
      assertFullyOnToolbar(hasContentDescription("New design"), 40.dp)
      assertFullyOnToolbar(hasContentDescription("Fork this design"), 40.dp)
      assertFullyOnToolbar(
        hasContentDescription("Sharing · Private · invited collaborators only"),
        40.dp,
      )
      assertFullyOnToolbar(hasText("Viewers · 2"), 40.dp)
      assertFullyOnToolbar(hasText("Connect agent"), 100.dp)
      assertFullyOnToolbar(hasContentDescription("More editor actions"), 40.dp)
    }
  }
}

private class LocalChatHost : UiBuilderChatHost {
  override val connected = true
  override val rememberConnection = false
  override val monitoringAvailable = false

  override fun connect() {}

  override fun useKey(key: String) {}

  override fun rememberConnection(remember: Boolean) {}

  override fun disconnect() {}

  override fun load() = UiBuilderChatSession()

  override fun save(session: UiBuilderChatSession): String? = null

  override fun clear(): String? = null

  override suspend fun complete(model: String, messages: List<UiBuilderChatMessage>): String =
    CompletableDeferred<String>().await()
}

private class AgentToolbarHost(override val local: UiBuilderLocalAgentHost? = null) :
  UiBuilderAgentHost {
  override val preferences = UiBuilderAgentPreferences()
  override var agents: List<UiBuilderCollaborator>? by mutableStateOf(emptyList())

  override fun prompt(includeSetup: Boolean, instructions: String) = "Design prompt"

  override fun save(preferences: UiBuilderAgentPreferences): String? = null

  override suspend fun copy(text: String) = "Copied"

  override fun openSetup() {}

  override fun connectVsCode() {}
}

private class HostedToolbar(test: ComposeUiTest) : ComposeUiTest by test {
  var forked = 0
  var sharingOpened = 0

  fun capture(output: File, name: String) {
    ImageIO.write(
      onNodeWithTag("toolbar-overflow-layout").captureToImage().toAwtImage(),
      "png",
      File(output, name),
    )
  }

  // Whole and full size, not merely intersecting the window: a control squeezed to a sliver or
  // half pushed off the end still counts as displayed.
  fun assertFullyOnToolbar(matcher: SemanticsMatcher, minWidth: Dp) {
    val node =
      onNode(matcher).assertIsDisplayed().assertWidthIsAtLeast(minWidth).fetchSemanticsNode()
    val layout = onNodeWithTag("toolbar-overflow-layout").fetchSemanticsNode().boundsInRoot
    assertTrue(
      node.boundsInRoot.right <= layout.right,
      "${matcher.description} ends at ${node.boundsInRoot.right}",
    )
  }
}

private val claude =
  UiBuilderCollaborator(
    "claude",
    "Claude Code",
    "#123456",
    emptyList(),
    UiBuilderParticipantKind.Agent,
    "Claude Sonnet",
  )

private val codex =
  UiBuilderCollaborator(
    "codex",
    "Codex",
    "#654321",
    emptyList(),
    UiBuilderParticipantKind.Agent,
    "GPT-5",
  )

/** The editor filling a [width]dp window, with everything LiveSessionApp supplies at once. */
private fun hostedToolbar(width: Int, block: HostedToolbar.(output: File) -> Unit) =
  runDesktopComposeUiTest(width = width, height = 700) {
    val toolbar = HostedToolbar(this)
    val empty = JsonObject(emptyMap())
    val document =
      UiBuilderDocument(
        "ui-builder-document.v1",
        "toolbar",
        "Design",
        1,
        empty,
        empty,
        empty,
        listOf("board"),
        mapOf("board" to UiBuilderBoard.node("board")),
      )
    val catalog =
      CapabilityCatalogParser.parse(
        checkNotNull(object {}.javaClass.getResource("/m3-catalog-capabilities-v1.json"))
          .readText(),
      )
    val exportHost =
      object : UiBuilderExportHost {
        override val formats = listOf(EditorExportFormat.Png)

        override suspend fun copyPicture(format: EditorExportFormat) = "copied"

        override suspend fun copyLink(format: EditorExportFormat) = "linked"

        override suspend fun download(format: EditorExportFormat) = "downloaded"
      }
    val reviewer =
      UiBuilderCollaborator(
        "ada",
        "Ada",
        "#AA3355",
        emptyList(),
        UiBuilderParticipantKind.Browser,
      )
    setContent {
      MaterialTheme {
        Box(Modifier.fillMaxSize().testTag("toolbar-overflow-layout")) {
          UiBuilderEditor(
            document,
            catalog,
            collaborators = listOf(reviewer),
            agentHost = AgentToolbarHost(),
            exportHost = exportHost,
            newDesignCatalogs = listOf(UiBuilderNewDesignCatalog("m3", "Material 3", emptyList())),
            onCreateDesign = { _, _, _, _, _ -> },
            onBrowseDesigns = {},
            onForkDesign = { toolbar.forked++ },
            visibilityLabel = "Private · invited collaborators only",
            onManageVisibility = { toolbar.sharingOpened++ },
          )
        }
      }
    }
    waitForIdle()
    toolbar.block(File("build/toolbar-overflow").apply { mkdirs() })
  }
