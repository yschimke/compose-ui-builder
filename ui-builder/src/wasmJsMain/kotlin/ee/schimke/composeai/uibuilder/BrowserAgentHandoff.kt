@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package ee.schimke.composeai.uibuilder

import ee.schimke.composeai.uibuilder.editor.UiBuilderAgentPreferences
import ee.schimke.composeai.uibuilder.editor.UiBuilderCollaborator
import ee.schimke.composeai.uibuilder.editor.UiBuilderParticipantKind
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal const val AGENT_SETUP_URL = "https://ui.coo.ee/start/#get-started"

@Serializable
internal data class BrowserAgentPreferences(
  val connectedBefore: Boolean = false,
  val hintDismissed: Boolean = false,
  val generalInstructions: String = "",
  val preferredTarget: String? = null,
)

private val agentJson = Json { ignoreUnknownKeys = true }

internal fun readAgentPreferences(designId: String): UiBuilderAgentPreferences {
  val general = runCatching {
    agentJson.decodeFromString<BrowserAgentPreferences>(
      readAgentPreference("ui-builder.agent.preferences"),
    )
  }
    .getOrDefault(BrowserAgentPreferences())
  return UiBuilderAgentPreferences(
    general.connectedBefore,
    general.hintDismissed,
    general.generalInstructions,
    readAgentPreference("ui-builder.agent.document.$designId"),
    general.preferredTarget,
  )
}

internal fun saveAgentPreferences(
  designId: String,
  preferences: UiBuilderAgentPreferences,
): String? {
  val general =
    agentJson.encodeToString(
      BrowserAgentPreferences.serializer(),
      BrowserAgentPreferences(
        preferences.connectedBefore,
        preferences.hintDismissed,
        preferences.generalInstructions,
        preferences.preferredTarget,
      ),
    )
  return writeAgentPreferences(designId, general, preferences.documentInstructions).takeIf {
    it.isNotEmpty()
  }
}

@JsFun("(key) => { try { return localStorage.getItem(key) || ''; } catch (_) { return ''; } }")
private external fun readAgentPreference(key: String): String

@JsFun(
  """(designId, general, instructions) => {
  try {
    localStorage.setItem('ui-builder.agent.preferences', general);
    localStorage.setItem('ui-builder.agent.document.' + designId, instructions);
    return '';
  } catch (_) { return 'Could not save prompt preferences in this browser'; }
}""",
)
private external fun writeAgentPreferences(
  designId: String,
  general: String,
  instructions: String,
): String

@Serializable
internal data class AgentPresencePayload(val agents: List<AgentPresenceParticipant> = emptyList())

@Serializable
internal data class AgentPresenceParticipant(
  val id: String,
  val name: String,
  val model: String? = null,
) {
  fun collaborator(): UiBuilderCollaborator =
    UiBuilderCollaborator(
      actorId = id,
      displayName = name,
      colorArgbHex = "#FF6750A4",
      selectedNodeIds = emptyList(),
      kind = UiBuilderParticipantKind.Agent,
      modelName = model,
    )
}

internal suspend fun fetchAgentPresence(designId: String): List<UiBuilderCollaborator> =
  agentJson
    .decodeFromString<AgentPresencePayload>(
      fetchText("/api/ui-builder/v1/designs/${encodeUriComponent(designId)}/agents"),
    )
    .agents
    .map { it.collaborator() }

/**
 * A user gesture opens a documented protocol URL (vscode:, cursor://, codex://, antigravity://).
 */
@JsFun("(url) => { globalThis.location.href = url; }")
internal external fun openAgentProtocol(url: String)

/**
 * Tries a custom protocol URL (`antigravity://`, `codex://`). Browsers cannot query installed OS
 * handlers, so if the page stays focused and visible after [timeoutMs], opens [fallbackUrl] in a
 * new tab with `noopener,noreferrer`. Mobile browsers go straight to [fallbackUrl] inside the user
 * gesture. Because `noopener` intentionally causes `window.open` to return `null` even on success,
 * this reports only which fallback path ran: `0` = desktop fallback attempted, `1` = mobile web
 * fallback opened.
 */
@JsFun(
  """(protocolUrl, fallbackUrl, copyText, timeoutMs, onFallback) => {
  const isMobile = /Android|iPhone|iPad|iPod/i.test(navigator.userAgent || '');
  const tryCopy = () => {
    if (!copyText) return;
    try {
      const p = navigator.clipboard && navigator.clipboard.writeText && navigator.clipboard.writeText(copyText);
      if (p && p.catch) p.catch(() => {});
    } catch (_) {}
  };
  if (isMobile) {
    tryCopy();
    globalThis.open(fallbackUrl, '_blank', 'noopener,noreferrer');
    onFallback(1);
    return;
  }
  let handled = false;
  const cleanup = () => {
    globalThis.removeEventListener('blur', onLeave);
    globalThis.removeEventListener('pagehide', onLeave);
    document.removeEventListener('visibilitychange', onVisibility);
  };
  const onLeave = () => { handled = true; cleanup(); };
  const onVisibility = () => { if (document.hidden) onLeave(); };
  globalThis.addEventListener('blur', onLeave);
  globalThis.addEventListener('pagehide', onLeave);
  document.addEventListener('visibilitychange', onVisibility);
  globalThis.location.href = protocolUrl;
  globalThis.setTimeout(() => {
    cleanup();
    if (handled || document.hidden || !document.hasFocus()) return;
    tryCopy();
    globalThis.open(fallbackUrl, '_blank', 'noopener,noreferrer');
    onFallback(0);
  }, timeoutMs);
}""",
)
internal external fun openAgentProtocolWithFallback(
  protocolUrl: String,
  fallbackUrl: String,
  copyText: String,
  timeoutMs: Int,
  onFallback: (Int) -> Unit,
)

@JsFun("(url) => { globalThis.open(url, '_blank', 'noopener,noreferrer'); }")
internal external fun openAgentSetup(url: String)

@JsFun(
  """(designId, endpoint, guide, prompt) => {
  globalThis.__uiBuilderAgent = {designId, mcpEndpoint: endpoint, serverName: 'compose-preview-catalog', setupUrl: guide, prompt};
  document.querySelector('meta[name="ui-builder-mcp-endpoint"]')?.setAttribute('content', endpoint);
}""",
)
internal external fun publishAgentHandoff(
  designId: String,
  endpoint: String,
  guide: String,
  prompt: String,
)
