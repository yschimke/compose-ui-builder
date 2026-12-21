package ee.schimke.composeai.uibuilder.editor

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

private const val COMMENT_MONITORING_INSTRUCTIONS =
  "While actively working on this task or discussing the design with me, check for new canvas " +
    "comments with ui_builder_await_comments (do not keep polling indefinitely after the task " +
    "or discussion finishes). Keep your conversation and last processed comment sequence in your " +
    "own runtime, ask before posting replies, resolving threads or applying changes to the main " +
    "design, and never send provider credentials or private conversation history to the design " +
    "server."

/** Presence names are reported by the agent. */
internal fun agentToolbarLabel(host: UiBuilderAgentHost): String {
  host.local?.let { local ->
    val name = local.harnesses.firstOrNull { it.id == local.selected }?.name ?: "Local agent"
    return when {
      local.conversation.busy -> "$name · working"
      local.conversation.monitoring -> "$name · monitoring"
      !local.conversation.host.connected -> "Set up $name"
      else -> name
    }
  }
  val agents = host.agents ?: return "Agents"
  val primary = agents.firstOrNull() ?: return "Connect agent"
  val name = primary.displayName.trim().ifBlank { "Agent" }
  val others = agents.size - 1
  val count = if (others > 0) " +$others" else ""
  return name + count
}

internal fun agentToolbarDescription(host: UiBuilderAgentHost): String = buildList {
  host.local?.let { local ->
    val name = local.harnesses.firstOrNull { it.id == local.selected }?.name ?: "Local agent"
    add(name + if (local.conversation.host.connected) " · installed locally" else " · not found")
  }
  host.agents?.forEach { agent ->
    add(listOfNotNull(agent.displayName, agent.modelName).joinToString(" · ") + " (reported)")
  }
  if (host.agents == null) add("Agent activity unavailable")
}
  .joinToString("; ")
  .ifBlank { "Connect an agent" }

@Composable
internal fun AgentToolbarAction(
  host: UiBuilderAgentHost,
  onOpen: () -> Unit,
  compact: Boolean = false,
) {
  val description = agentToolbarDescription(host)
  MaterialChromeTooltip(description, "") {
    Surface(
      color = MaterialTheme.colorScheme.primaryContainer,
      shape = MaterialTheme.shapes.small,
    ) {
      TextButton(
        onClick = onOpen,
        modifier = Modifier.semantics { contentDescription = description },
      ) {
        Text(
          agentToolbarLabel(host),
          modifier = Modifier.widthIn(max = if (compact) 108.dp else 180.dp),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
  }
}

@Composable
internal fun AgentPromptDialog(
  host: UiBuilderAgentHost,
  onDismiss: () -> Unit,
  onNotice: (String) -> Unit,
) {
  var tab by remember { mutableStateOf(if (host.local != null) "local" else "external") }
  TrackEditorOverlay(true)
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Work with your agent") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (host.local != null) {
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { tab = "local" }, enabled = tab != "local") {
              Text("Local agent")
            }
            TextButton(onClick = { tab = "external" }, enabled = tab != "external") {
              Text("Your agent")
            }
          }
        }
        if (tab == "local" && host.local != null) LocalAgentContents(host.local!!)
        else AgentPromptContents(host, onNotice = onNotice)
      }
    },
    confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
  )
}

/** Also rendered directly by the preview: popup content is not captured by static previews. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AgentPromptContents(
  host: UiBuilderAgentHost,
  initialShowDetails: Boolean = false,
  onNotice: (String) -> Unit,
) {
  var draft by remember(host.preferences) { mutableStateOf(host.preferences) }
  val includeSetup = !draft.connectedBefore
  var showDetails by remember { mutableStateOf(initialShowDetails) }
  var switchingAgent by remember { mutableStateOf(false) }
  val preferred = draft.preferredPromptTarget()?.takeIf { it in host.promptTargets }
  val otherTargets = host.promptTargets.filter { it != preferred }
  val effectiveInstructions =
    if (host.monitoringHandoffAvailable) {
      listOf(draft.instructions(), COMMENT_MONITORING_INSTRUCTIONS)
        .filter { it.isNotBlank() }
        .joinToString("\n")
    } else {
      draft.instructions()
    }
  val generatedPrompt = host.prompt(includeSetup, effectiveInstructions)
  var prompt by remember(generatedPrompt) { mutableStateOf(generatedPrompt) }
  val promptInteraction = remember { MutableInteractionSource() }
  val scope = rememberCoroutineScope()
  val copyPrompt by
    rememberUpdatedState<() -> Unit> {
      val text = prompt
      host.save(draft)?.let(onNotice)
      scope.launch { onNotice(host.copy(text)) }
    }
  val launchTarget: (UiBuilderAgentPromptTarget) -> Unit = { target ->
    val nextDraft = draft.copy(preferredTarget = target.name)
    draft = nextDraft
    switchingAgent = false
    host.save(nextDraft)?.let(onNotice)
    host.openPrompt(target, prompt, onNotice)
  }
  LaunchedEffect(promptInteraction) {
    promptInteraction.interactions.collect { interaction ->
      if (interaction is PressInteraction.Release) copyPrompt()
    }
  }
  Column(
    Modifier.fillMaxWidth().heightIn(max = 560.dp).verticalScroll(rememberScrollState()),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Text(
      when {
        preferred != null -> "Open this design in ${preferred.label}, or copy the prompt."
        host.promptTargets.isNotEmpty() -> "Open this design in your agent, or copy the prompt."
        else -> "Copy this prompt into your agent to work on this design."
      },
      style = MaterialTheme.typography.bodySmall,
    )
    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      if (preferred != null) {
        Button(onClick = { launchTarget(preferred) }) { Text("Open in ${preferred.label}") }
      } else {
        host.promptTargets.forEach { target ->
          FilledTonalButton(onClick = { launchTarget(target) }) { Text(target.label) }
        }
      }
      OutlinedButton(onClick = { copyPrompt() }) { Text("Copy prompt") }
    }
    if (preferred != null && switchingAgent && otherTargets.isNotEmpty()) {
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        otherTargets.forEach { target ->
          FilledTonalButton(onClick = { launchTarget(target) }) { Text(target.label) }
        }
      }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      if (preferred != null && otherTargets.isNotEmpty()) {
        TextButton(onClick = { switchingAgent = !switchingAgent }) {
          Text(if (switchingAgent) "Hide agents" else "Switch agent")
        }
      }
      TextButton(onClick = { showDetails = !showDetails }) {
        Text(if (showDetails) "Hide prompt & setup" else "Show prompt & setup")
      }
    }
    if (showDetails) {
      OutlinedTextField(
        value = prompt,
        onValueChange = { prompt = it },
        label = { Text("Prompt") },
        supportingText = { Text("Click to copy") },
        modifier = Modifier.fillMaxWidth(),
        minLines = 4,
        maxLines = 6,
        textStyle = MaterialTheme.typography.bodySmall,
        interactionSource = promptInteraction,
      )
      Row(
        Modifier.fillMaxWidth()
          .heightIn(min = 40.dp)
          .toggleable(
            value = includeSetup,
            role = Role.Checkbox,
            onValueChange = { draft = draft.copy(connectedBefore = !it) },
          ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        Checkbox(checked = includeSetup, onCheckedChange = null)
        Text("Include setup in prompt", style = MaterialTheme.typography.bodySmall)
      }
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = host::openSetup) { Text("Agent setup") }
        if (host.local == null) {
          TextButton(onClick = host::connectVsCode) { Text("Add to VS Code") }
          if (host.cursorInstallAvailable) {
            TextButton(onClick = host::connectCursor) { Text("Add to Cursor") }
          }
        }
      }
      OutlinedTextField(
        value = draft.generalInstructions,
        onValueChange = { draft = draft.copy(generalInstructions = it) },
        label = { Text("Instructions for all designs") },
        modifier = Modifier.fillMaxWidth(),
        minLines = 2,
      )
      OutlinedTextField(
        value = draft.documentInstructions,
        onValueChange = { draft = draft.copy(documentInstructions = it) },
        label = { Text("Instructions for this design") },
        placeholder = { Text("Leave blank to use general instructions") },
        modifier = Modifier.fillMaxWidth(),
        minLines = 2,
      )
      Text(
        if (host.local != null) "Saved for this session." else "Saved on this browser.",
        style = MaterialTheme.typography.bodySmall,
      )
      TextButton(onClick = { onNotice(host.save(draft) ?: "Prompt preferences saved") }) {
        Text("Save preferences")
      }
    }
    val showPresence =
      host.agents == null || host.agents?.isNotEmpty() == true || host.viewers.isNotEmpty()
    if (showPresence) {
      HorizontalDivider()
      Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        when (val agents = host.agents) {
          null -> Text("Activity unavailable", style = MaterialTheme.typography.bodySmall)
          else -> {
            if (agents.isNotEmpty()) {
              Text("Active on this design", style = MaterialTheme.typography.labelMedium)
              agents.forEach { agent ->
                Text(
                  listOfNotNull(agent.displayName, agent.modelName?.let { "$it (reported)" })
                    .joinToString(" · "),
                  style = MaterialTheme.typography.bodySmall,
                )
              }
            }
          }
        }
        host.viewers.forEach { viewer ->
          Text(
            "${viewer.displayName} · ${if (viewer.kind == UiBuilderParticipantKind.Browser) "browser" else "participant"}",
            style = MaterialTheme.typography.bodySmall,
          )
        }
      }
    }
  }
}
