package ee.schimke.composeai.uibuilder.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import ee.schimke.composeai.uibuilder.export.UiBuilderDocument
import ee.schimke.composeai.uibuilder.guidelines.DesignGuidelineController
import ee.schimke.composeai.uibuilder.guidelines.DesignGuidelineFinding
import ee.schimke.composeai.uibuilder.guidelines.DesignGuidelineRequest
import ee.schimke.composeai.uibuilder.guidelines.DesignGuidelineResult
import ee.schimke.composeai.uibuilder.guidelines.DesignGuidelineState
import ee.schimke.composeai.uibuilder.guidelines.agentGuidelinesPrompt
import ee.schimke.composeai.uibuilder.guidelines.describe
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

/**
 * The Issues panel's guidelines section: checks the design against its platform's Android design
 * guides through the user's own agent over MCP (`ui_builder_guidelines_prompt` +
 * `ui_builder_record_guidelines`) or via the design host's server check where permitted. Advisory
 * only; never feeds the export gate.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GuidelinesSection(
  controller: DesignGuidelineController,
  document: UiBuilderDocument,
  onTextInputFocusChanged: (Boolean) -> Unit,
  dispatch: (UiBuilderEditorEvent) -> Unit,
) {
  val state by controller.state.collectAsState()
  val clipboard = LocalClipboard.current
  val scope = rememberCoroutineScope()
  var copiedAgentPrompt by remember(document.id) { mutableStateOf(false) }
  // The first item of the Issues list, which scrolls as one; no inner scroll box of its own.
  Column(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
    Text("Design guidelines", style = MaterialTheme.typography.labelLarge)
    val prompt by controller.prompt.collectAsState()
    val shared by controller.shared.collectAsState()
    LaunchedEffect(controller, document.id) {
      controller.loadAccess()
      controller.loadShared()
    }
    // A prompt left open is rebuilt when the design moves on, so it never shows (or copies) an
    // earlier revision's tree, source and pictures as the current request. Keyed on the prompt
    // too: a prompt still loading when the design is edited lands with the old revision, and is
    // rebuilt then. Once per revision, so a host that answers with another revision cannot loop.
    var rebuiltFor by remember(controller) { mutableStateOf<Int?>(null) }
    LaunchedEffect(controller, document.revision, prompt) {
      val shown = prompt as? DesignGuidelineController.PromptView.Shown
      if (
        shown != null &&
          shown.request.revision != document.revision &&
          rebuiltFor != document.revision
      ) {
        rebuiltFor = document.revision
        controller.preview(document, DesignGuidelineController.encode(document))
      }
    }
    var local: DesignGuidelineResult? = null
    when (val current = state) {
      DesignGuidelineState.AgentOnly -> {
        Text(
          "Ask your own agent to check this design against its platform's Android design guides " +
            "using ui_builder_guidelines_prompt and record findings with " +
            "ui_builder_record_guidelines. Findings are advice; they never block an export.",
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          style = MaterialTheme.typography.bodySmall,
        )
        FlowRow(
          Modifier.fillMaxWidth().padding(top = 4.dp),
          horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          OutlinedButton(
            onClick = {
              scope.launch {
                runCatching {
                  clipboard.setClipEntry(plainTextClipEntry(agentGuidelinesPrompt(document.id)))
                  copiedAgentPrompt = true
                }
              }
            },
          ) {
            Text(if (copiedAgentPrompt) "Copied agent prompt" else "Copy agent prompt")
          }
          TextButton(
            onClick = {
              if (prompt is DesignGuidelineController.PromptView.Hidden) {
                scope.launch {
                  controller.preview(document, DesignGuidelineController.encode(document))
                }
              } else {
                controller.hidePrompt()
              }
            },
          ) {
            Text(
              if (prompt is DesignGuidelineController.PromptView.Hidden) "Show the prompt"
              else "Hide the prompt",
            )
          }
        }
      }
      is DesignGuidelineState.ServerReady -> {
        local = current.result
        val modelNote = current.model?.let { " with $it" }.orEmpty()
        Text(
          "Checks this design against its catalog's design guidelines$modelNote on this server, " +
            "or ask your own agent over MCP. Findings are advice; they never block an export.",
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          style = MaterialTheme.typography.bodySmall,
        )
        FlowRow(
          Modifier.fillMaxWidth().padding(top = 4.dp),
          horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          OutlinedButton(
            onClick = { scope.launch { controller.check(document) } },
            enabled = !current.running,
          ) {
            Text(if (current.running) "Checking…" else "Check guidelines")
          }
          TextButton(
            onClick = {
              scope.launch {
                runCatching {
                  clipboard.setClipEntry(plainTextClipEntry(agentGuidelinesPrompt(document.id)))
                  copiedAgentPrompt = true
                }
              }
            },
          ) {
            Text(if (copiedAgentPrompt) "Copied agent prompt" else "Copy agent prompt")
          }
          TextButton(
            onClick = {
              if (prompt is DesignGuidelineController.PromptView.Hidden) {
                scope.launch {
                  controller.preview(document, DesignGuidelineController.encode(document))
                }
              } else {
                controller.hidePrompt()
              }
            },
          ) {
            Text(
              if (prompt is DesignGuidelineController.PromptView.Hidden) "Show the prompt"
              else "Hide the prompt",
            )
          }
        }
        current.notice?.let {
          Text(
            it,
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
          )
        }
      }
    }
    PromptView(prompt)
    val overlay by controller.overlay.collectAsState()
    Row(
      Modifier.fillMaxWidth().padding(top = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Text("Show findings on the canvas", style = MaterialTheme.typography.bodySmall)
      Switch(
        checked = overlay,
        onCheckedChange = controller::setOverlay,
        modifier = Modifier.semantics { contentDescription = "Show findings on the canvas" },
      )
    }
    // This run, or else the design's latest recorded one — from an agent, a collaborator, or the
    // server.
    (local ?: shared)?.let { result -> ResultSummary(result, document, dispatch) }
    HorizontalDivider(Modifier.padding(top = 8.dp))
  }
}

@Composable
private fun GuidelineFindingRow(
  finding: DesignGuidelineFinding,
  dispatch: (UiBuilderEditorEvent) -> Unit,
) {
  val uriHandler = LocalUriHandler.current
  var detailsOpen by remember(finding.rule.id) { mutableStateOf(false) }
  Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
    Text(
      finding.reason,
      color =
        if (finding.rule.severity == "warning") MaterialTheme.colorScheme.tertiary
        else MaterialTheme.colorScheme.onSurfaceVariant,
      style = MaterialTheme.typography.labelMedium,
    )
    Text(
      "${finding.rule.id} · ${finding.confidencePercent}% sure" +
        finding.nodeIds.takeIf { it.isNotEmpty() }?.let { " · ${it.joinToString()}" }.orEmpty(),
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      style = MaterialTheme.typography.labelSmall,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
      finding.nodeIds.firstOrNull()?.let { nodeId ->
        TextButton(
          onClick = {
            dispatch(UiBuilderEditorEvent.SelectNode(nodeId))
            dispatch(UiBuilderEditorEvent.ShowInspector(EditorInspectorMode.Properties))
          },
          modifier = Modifier.semantics { contentDescription = "Go to layer $nodeId" },
        ) {
          Text("Go to layer")
        }
      }
      TextButton(onClick = { detailsOpen = !detailsOpen }) {
        Text(if (detailsOpen) "Hide guideline" else "Guideline")
      }
      if (finding.rule.source.startsWith("https://")) {
        TextButton(onClick = { uriHandler.openUri(finding.rule.source) }) { Text("Open guide") }
      }
    }
    if (detailsOpen) {
      SelectionContainer {
        Column {
          Text("“${finding.rule.guidance}”", style = MaterialTheme.typography.bodySmall)
          Text(finding.rule.source, style = MaterialTheme.typography.labelSmall)
        }
      }
    }
  }
}

@Composable
private fun ResultSummary(
  result: DesignGuidelineResult,
  document: UiBuilderDocument,
  dispatch: (UiBuilderEditorEvent) -> Unit,
) {
  val stale = result.revision != document.revision
  Text(
    buildString {
      append("Revision ").append(result.revision).append(" · ")
      append(result.served?.describe(result.model) ?: result.model)
      result.ranBy?.let { append(" · run by ").append(it) }
    },
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    style = MaterialTheme.typography.labelSmall,
    modifier = Modifier.padding(top = 4.dp),
  )
  Text(
    when {
      result.judged == 0 && result.unanswered.isEmpty() ->
        "No guidelines are written for this design's catalog yet."
      result.findings.isEmpty() -> "${result.judged} guideline(s) checked; none broken."
      else -> "${result.findings.size} of ${result.judged} guideline(s) look broken."
    } +
      (if (result.visualSkipped > 0)
        " ${result.visualSkipped} visual guideline(s) need a picture of the design, which this " +
          "host could not provide."
      else "") +
      (if (result.request != null && result.platform != null && !result.sourceAttached)
        " Judged from the design tree alone; this host could not export its Compose source."
      else "") +
      (if (result.unanswered.isNotEmpty())
        " The model gave no answer for ${result.unanswered.size} guideline(s); they are " +
          "unchecked, not passed."
      else "") +
      (if (stale) " Checked an earlier revision; check again to update." else ""),
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    style = MaterialTheme.typography.labelSmall,
  )
  result.findings.forEach { finding -> GuidelineFindingRow(finding, dispatch) }
}

/**
 * The prompt, as the model reads it, with where each part comes from. Everything in it is
 * selectable, and Copy hands the whole request to another tool or agent.
 */
@Composable
private fun PromptView(view: DesignGuidelineController.PromptView) {
  val uriHandler = LocalUriHandler.current
  val clipboard = LocalClipboard.current
  val scope = rememberCoroutineScope()
  when (view) {
    DesignGuidelineController.PromptView.Hidden -> Unit
    DesignGuidelineController.PromptView.Loading ->
      Text(
        "Building the prompt…",
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall,
      )
    is DesignGuidelineController.PromptView.Failed ->
      Text(
        view.reason,
        color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodySmall,
      )
    is DesignGuidelineController.PromptView.Shown -> {
      val request = view.request
      Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text("Where this prompt comes from", style = MaterialTheme.typography.labelMedium)
        request.provenance.forEach { line ->
          Text(
            "• $line",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
          )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
          TextButton(onClick = { uriHandler.openUri(request.rules.source) }) {
            Text("Open the rule set")
          }
          TextButton(
            onClick = {
              scope.launch {
                runCatching { clipboard.setClipEntry(plainTextClipEntry(promptForCopy(request))) }
              }
            },
            modifier = Modifier.semantics { contentDescription = "Copy the prompt" },
          ) {
            Text("Copy prompt")
          }
        }
        if (request.pictures.isNotEmpty()) {
          Text("Pictures attached", style = MaterialTheme.typography.labelMedium)
          request.pictures.forEach { picture ->
            Text(
              "• ${picture.description}",
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              style = MaterialTheme.typography.bodySmall,
            )
          }
        }
        Text(
          "Rules asked: ${request.rules.asked.size} of ${request.rules.forPlatform} " +
            "(rule set version ${request.rules.version})",
          style = MaterialTheme.typography.labelMedium,
          modifier = Modifier.padding(top = 4.dp),
        )
        Text("System prompt", style = MaterialTheme.typography.labelMedium)
        SelectionContainer {
          Text(
            request.systemPrompt,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
          )
        }
        Text(
          "User message",
          style = MaterialTheme.typography.labelMedium,
          modifier = Modifier.padding(top = 4.dp),
        )
        SelectionContainer {
          Text(
            request.userText,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
          )
        }
      }
    }
  }
}

/** The request as JSON for the clipboard, with picture bytes left out to keep it pasteable. */
internal fun promptForCopy(request: DesignGuidelineRequest): String =
  PROMPT_COPY_JSON.encodeToString(
    DesignGuidelineRequest.serializer(),
    request.copy(pictures = request.pictures.map { it.copy(dataUrl = null) }),
  )

private val PROMPT_COPY_JSON = Json { prettyPrint = true }
