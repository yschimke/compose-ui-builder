package ee.schimke.composeai.uibuilder.guidelines

import androidx.compose.runtime.staticCompositionLocalOf
import ee.schimke.composeai.uibuilder.export.UiBuilderDocument
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * What the guidelines section needs from wherever the editor runs: the design's latest recorded
 * result, prompt preview inputs, overlay preference, and optional server-key check.
 */
interface DesignGuidelineHost {
  /** Whether this person last chose to see findings over the design; null when never chosen. */
  fun storedOverlay(): Boolean? = null

  fun storeOverlay(shown: Boolean) {}

  /** A PNG of [document] as a `data:` URL, for the visual rules; null where none can be made. */
  suspend fun picture(document: UiBuilderDocument): String? = null

  /**
   * The Jetpack Compose source [document] exports to, shown in the prompt preview beside the design
   * tree. Null where the host can't export it or the gate refuses.
   */
  suspend fun source(document: UiBuilderDocument): String? = null

  /**
   * The request the design host builds for [document] (as `ui_builder_guidelines_prompt` gives
   * agents, with native device and unrolled pictures). Null without such a host; the editor then
   * builds its own from [picture] and [source].
   */
  suspend fun hostedRequest(document: UiBuilderDocument): DesignGuidelineRequest? = null

  /** The design's latest recorded result, whoever ran it; null where the host keeps none. */
  suspend fun sharedResult(): DesignGuidelineRecord? = null

  /**
   * Whether this person may run the check on the design host's own key, and on which model; null
   * where the host has no such check.
   */
  suspend fun serverAccess(): ServerCheckAccess? = null

  /** Runs the check on the host's key and returns the result it recorded. */
  suspend fun runServerCheck(document: UiBuilderDocument): ServerCheckOutcome =
    ServerCheckOutcome.Refused("this host does not run the check on its own key")

  /**
   * What [serverAccess] answers: `serverCheck` is false with a [reason] for an account not allowed.
   */
  data class ServerCheckAccess(val serverCheck: Boolean, val model: String?, val reason: String?)

  sealed interface ServerCheckOutcome {
    data class Recorded(val record: DesignGuidelineRecord) : ServerCheckOutcome

    data class Refused(val reason: String) : ServerCheckOutcome
  }
}

sealed interface DesignGuidelineState {
  /** No server check available for this account/host; hand off to the user's own agent over MCP. */
  data object AgentOnly : DesignGuidelineState

  /** The design host allows this account to run the check on its server key. */
  data class ServerReady(
    val model: String? = null,
    val result: DesignGuidelineResult? = null,
    val running: Boolean = false,
    val notice: String? = null,
  ) : DesignGuidelineState
}

data class DesignGuidelineResult(
  /** The design revision judged, so the panel can say when it is out of date. */
  val revision: Int,
  val platform: String?,
  val findings: List<DesignGuidelineFinding>,
  val judged: Int,
  val visualSkipped: Int,
  val model: String,
  /** Rules asked about that the model returned no verdict for: unchecked, not passed. */
  val unanswered: List<String> = emptyList(),
  /** Whether the generated Compose source went to the model with the design tree. */
  val sourceAttached: Boolean = false,
  /** Exactly what the model was asked; null for a result read back without its prompt. */
  val request: DesignGuidelineRequest? = null,
  /** Who ran it, as the host records it (`github:…`, `agent:…`, `server`); null when unknown. */
  val ranBy: String? = null,
  /** The model that actually answered, and how it was chosen; null when not reported. */
  val served: DesignGuidelineServed? = null,
)

/** A pasteable prompt telling the user's own MCP agent to review and record design guidelines. */
internal fun agentGuidelinesPrompt(designId: String): String =
  """
  Check the Compose UI Builder design `$designId` against its platform's Android design guidelines.

  1. Call `ui_builder_guidelines_prompt` for `$designId` to read the rules, exported Compose source, and rendered pictures.
  2. Judge each asked rule with your own model.
  3. Record your verdicts with `ui_builder_record_guidelines` so the findings appear in the editor and on the canvas, then summarize any broken rules.
  """
    .trimIndent()

/**
 * The editor half of the guidelines check: reads the design's recorded results, builds the prompt
 * preview for inspection or agent handoff, and triggers server-hosted checks where allowed.
 */
class DesignGuidelineController(
  private val host: DesignGuidelineHost,
  private val rules: DesignGuidelineRuleSet = DesignGuidelineRuleSet.Bundled,
) {
  private val _state = MutableStateFlow<DesignGuidelineState>(DesignGuidelineState.AgentOnly)
  val state: StateFlow<DesignGuidelineState> = _state.asStateFlow()

  private val _prompt = MutableStateFlow<PromptView>(PromptView.Hidden)

  /** The request shown under Prompt: what the model reads, and where each part came from. */
  val prompt: StateFlow<PromptView> = _prompt.asStateFlow()

  private val _overlay = MutableStateFlow(host.storedOverlay() ?: true)

  /** Whether the findings are drawn over the design on the canvas; on unless turned off. */
  val overlay: StateFlow<Boolean> = _overlay.asStateFlow()

  fun setOverlay(shown: Boolean) {
    host.storeOverlay(shown)
    _overlay.value = shown
  }

  private val _shared = MutableStateFlow<DesignGuidelineResult?>(null)

  /** The design's latest recorded result — from an agent, another collaborator, or the server. */
  val shared: StateFlow<DesignGuidelineResult?> = _shared.asStateFlow()

  sealed interface PromptView {
    data object Hidden : PromptView

    data object Loading : PromptView

    data class Shown(val request: DesignGuidelineRequest) : PromptView

    data class Failed(val reason: String) : PromptView
  }

  private var serverAccess: DesignGuidelineHost.ServerCheckAccess? = null

  /** Asks the host whether this account may run the check on the host's own key. */
  suspend fun loadAccess() {
    val access = runCatching { host.serverAccess() }.getOrNull() ?: return
    serverAccess = access
    if (!access.serverCheck) return
    val current = _state.value
    if (current is DesignGuidelineState.ServerReady && current.running) return
    _state.value =
      DesignGuidelineState.ServerReady(
        model = access.model,
        result = (current as? DesignGuidelineState.ServerReady)?.result,
      )
  }

  /** Whether the host offered its own key to this account. */
  val canUseServer: Boolean
    get() = serverAccess?.serverCheck == true

  /** Reads the design's latest recorded result from the host, when it keeps one. */
  suspend fun loadShared() {
    val record = runCatching { host.sharedResult() }.getOrNull() ?: return
    _shared.value = record.toResult(rules)
  }

  /** Builds the request [document] would send, without sending it. */
  suspend fun preview(document: UiBuilderDocument, encoded: JsonObject) {
    _prompt.value = PromptView.Loading
    _prompt.value =
      try {
        PromptView.Shown(prepare(document, encoded))
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (thrown: Exception) {
        PromptView.Failed("The prompt could not be built: ${thrown.message}")
      }
  }

  fun hidePrompt() {
    _prompt.value = PromptView.Hidden
  }

  private suspend fun prepare(
    document: UiBuilderDocument,
    encoded: JsonObject,
  ): DesignGuidelineRequest =
    runCatching { host.hostedRequest(document) }.getOrNull()
      ?: run {
        val platform =
          (encoded["catalogPin"] as? JsonObject)
            ?.get("systemId")
            ?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
            ?.let(DesignGuidelinePrompt::platformOf)
        val visual = platform != null && rules.forPlatform(platform).any { it.visual }
        DesignGuidelinePrompt.prepare(
          rules = rules,
          designId = document.id,
          revision = document.revision,
          document = encoded,
          devicePicture = if (visual) host.picture(document) else null,
          source = if (platform != null) host.source(document) else null,
        )
      }

  suspend fun check(document: UiBuilderDocument) {
    val ready = _state.value as? DesignGuidelineState.ServerReady ?: return
    _state.value = ready.copy(running = true, notice = null)
    _state.value =
      try {
        when (val outcome = host.runServerCheck(document)) {
          is DesignGuidelineHost.ServerCheckOutcome.Recorded -> {
            val result = outcome.record.toResult(rules)
            _shared.value = result
            ready.copy(result = result, running = false)
          }
          is DesignGuidelineHost.ServerCheckOutcome.Refused ->
            ready.copy(running = false, notice = outcome.reason)
        }
      } catch (cancelled: CancellationException) {
        _state.value = ready.copy(running = false)
        throw cancelled
      } catch (thrown: Exception) {
        ready.copy(running = false, notice = "The check could not run: ${thrown.message}")
      }
  }

  companion object {
    /** The document as the protocol writes it, which is what the outline reads. */
    fun encode(document: UiBuilderDocument): JsonObject =
      ENCODE_JSON.encodeToJsonElement(UiBuilderDocument.serializer(), document.copy(home = null))
        .jsonObject
  }
}

/**
 * The guidelines check, where the host offers one. Provided by the browser app around the editor;
 * null in previews, tests and hosts without one, where the Issues panel leaves the section out.
 */
val LocalDesignGuidelineCheck = staticCompositionLocalOf<DesignGuidelineController?> { null }

private val ENCODE_JSON = kotlinx.serialization.json.Json { explicitNulls = false }

/**
 * [this] as a result the panel can show. A verdict on a rule this editor's set does not know (a
 * newer rule set on the host) is kept as its id and reason rather than dropped.
 */
fun DesignGuidelineRecord.toResult(rules: DesignGuidelineRuleSet): DesignGuidelineResult {
  val known = rules.rules.associateBy { it.id }
  val askedRules = asked.map { id ->
    known[id]
      // A record from before a rule was renamed: its guidance under the id the record used, so
      // the verdicts still match.
      ?: rules.rules.firstOrNull { it.answersTo(id) }?.copy(id = id)
      ?: DesignGuidelineRule(id, emptyList(), "structure", "info", "", id, GUIDELINE_RULES_URL)
  }
  val answered = DesignGuidelinePrompt.answered(verdicts, askedRules)
  val nodeIds = verdicts.flatMap { it.nodeIds }.toSet()
  return DesignGuidelineResult(
    revision = revision,
    platform = askedRules.firstOrNull()?.platforms?.firstOrNull(),
    findings = DesignGuidelinePrompt.findings(answered, askedRules, nodeIds),
    judged = answered.size,
    visualSkipped = 0,
    model = model,
    unanswered = asked - answered.map { it.ruleId }.toSet(),
    ranBy = ranBy,
    served = served.takeIf { it.model != null || it.routing != null },
  )
}
