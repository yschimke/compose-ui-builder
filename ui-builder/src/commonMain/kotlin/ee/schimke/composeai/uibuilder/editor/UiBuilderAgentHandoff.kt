package ee.schimke.composeai.uibuilder.editor

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Browser-local preferences. Document instructions override the general instructions when set. */
data class UiBuilderAgentPreferences(
  val connectedBefore: Boolean = false,
  val hintDismissed: Boolean = false,
  val generalInstructions: String = "",
  val documentInstructions: String = "",
  val preferredTarget: String? = null,
) {
  fun instructions(): String = documentInstructions.ifBlank { generalInstructions }

  fun preferredPromptTarget(): UiBuilderAgentPromptTarget? = preferredTarget?.let { name ->
    UiBuilderAgentPromptTarget.entries.firstOrNull { it.name == name }
  }
}

/** Agent hosts that accept a prefilled prompt via a documented URL without auto-sending it. */
enum class UiBuilderAgentPromptTarget(val label: String) {
  Claude("Claude"),
  Codex("Codex"),
  Antigravity("Antigravity"),
  ChatGpt("ChatGPT"),
}

private const val MAX_DEEP_LINK_PROMPT_CHARS = 12_000

internal fun agentPromptDeepLink(target: UiBuilderAgentPromptTarget, prompt: String): String {
  val encoded = encodeUriQueryComponent(prompt.trim().take(MAX_DEEP_LINK_PROMPT_CHARS))
  return when (target) {
    UiBuilderAgentPromptTarget.Claude -> "https://claude.ai/new?q=$encoded"
    UiBuilderAgentPromptTarget.Codex -> "codex://new?prompt=$encoded"
    UiBuilderAgentPromptTarget.Antigravity -> "antigravity://open?prompt=$encoded"
    UiBuilderAgentPromptTarget.ChatGpt -> "https://chatgpt.com/?q=$encoded"
  }
}

/** Web fallback when a custom protocol scheme (`codex://`, `antigravity://`) has no local app. */
internal fun agentPromptFallbackUrl(target: UiBuilderAgentPromptTarget, prompt: String): String? {
  val encoded = encodeUriQueryComponent(prompt.trim().take(MAX_DEEP_LINK_PROMPT_CHARS))
  return when (target) {
    UiBuilderAgentPromptTarget.Codex -> "https://chatgpt.com/?q=$encoded"
    UiBuilderAgentPromptTarget.Antigravity -> "https://antigravity.google.com"
    UiBuilderAgentPromptTarget.Claude,
    UiBuilderAgentPromptTarget.ChatGpt -> null
  }
}

internal fun vsCodeMcpInstallDeepLink(endpoint: String, name: String): String {
  val config = buildJsonObject {
    put("name", name)
    put("type", "http")
    put("url", endpoint)
  }
  return "vscode:mcp/install?${encodeUriQueryComponent(config.toString())}"
}

@OptIn(ExperimentalEncodingApi::class)
internal fun cursorMcpInstallDeepLink(endpoint: String, name: String): String {
  val config = buildJsonObject { put("url", endpoint) }
  val encodedConfig = Base64.encode(config.toString().encodeToByteArray())
  return "cursor://anysphere.cursor-deeplink/mcp/install?name=${encodeUriQueryComponent(name)}&config=${encodeUriQueryComponent(encodedConfig)}"
}

private fun encodeUriQueryComponent(value: String): String {
  val bytes = value.encodeToByteArray()
  val hex = "0123456789ABCDEF"
  return buildString(bytes.size) {
    for (byte in bytes) {
      val code = byte.toInt() and 0xFF
      val unreserved =
        code in 'A'.code..'Z'.code ||
          code in 'a'.code..'z'.code ||
          code in '0'.code..'9'.code ||
          code == '-'.code ||
          code == '_'.code ||
          code == '.'.code ||
          code == '~'.code
      if (unreserved) {
        append(code.toChar())
      } else {
        append('%')
        append(hex[code ushr 4])
        append(hex[code and 0x0F])
      }
    }
  }
}

/** Origin and clipboard belong to the host; the editor owns the invitation and prompt panel. */
interface UiBuilderAgentHost {
  val local: UiBuilderLocalAgentHost?
    get() = null

  val monitoringHandoffAvailable: Boolean
    get() = true

  val promptTargets: List<UiBuilderAgentPromptTarget>
    get() = emptyList()

  val cursorInstallAvailable: Boolean
    get() = false

  val preferences: UiBuilderAgentPreferences
  /** Null means this host has not supplied presence, rather than an empty room. */
  val agents: List<UiBuilderCollaborator>?
  val viewers: List<UiBuilderCollaborator>
    get() = emptyList()

  fun prompt(includeSetup: Boolean, instructions: String): String

  fun save(preferences: UiBuilderAgentPreferences): String?

  suspend fun copy(text: String): String

  fun openPrompt(target: UiBuilderAgentPromptTarget, prompt: String) {}

  fun openPrompt(target: UiBuilderAgentPromptTarget, prompt: String, onNotice: (String) -> Unit) =
    openPrompt(target, prompt)

  fun openSetup()

  fun connectVsCode()

  fun connectCursor() {}
}
