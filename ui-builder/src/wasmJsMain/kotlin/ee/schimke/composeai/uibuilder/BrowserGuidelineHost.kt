@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package ee.schimke.composeai.uibuilder

import ee.schimke.composeai.uibuilder.export.UiBuilderDocument
import ee.schimke.composeai.uibuilder.guidelines.DesignGuidelineHost
import ee.schimke.composeai.uibuilder.guidelines.DesignGuidelineRecord
import ee.schimke.composeai.uibuilder.guidelines.DesignGuidelineRequest
import kotlin.js.JsString
import kotlin.js.Promise
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The browser half of the guidelines section: reads the design's recorded results, fetches the
 * server-built prompt preview and optional server-key check, and persists the canvas overlay
 * toggle.
 */
internal class BrowserGuidelineHost(
  private val designId: String,
  private val hostedByServer: Boolean,
) : DesignGuidelineHost {
  override fun storedOverlay(): Boolean? =
    when (readGuidelineSetting(OVERLAY_STORAGE)) {
      "1" -> true
      "0" -> false
      else -> null
    }

  override fun storeOverlay(shown: Boolean) {
    writeGuidelineSetting(OVERLAY_STORAGE, if (shown) "1" else "0")
  }

  override suspend fun picture(document: UiBuilderDocument): String? {
    if (!hostedByServer) return null
    val url =
      try {
        sameOriginRequestUrl(
          "/api/ui-builder/v1/designs/${encodeUriComponent(designId)}/thumbnail.png" +
            "?revision=${document.revision}",
        )
      } catch (_: Throwable) {
        return null
      }
    return try {
      awaitCommentString(fetchAsDataUrl(url)).takeIf { it.startsWith("data:image/") }
    } catch (_: Exception) {
      null
    }
  }

  /**
   * The Compose source this revision exports to, from compose-preview-server's live export. Null
   * off that host, without the export grant, or when the gate refuses (422).
   */
  override suspend fun source(document: UiBuilderDocument): String? {
    if (!hostedByServer) return null
    val url =
      try {
        sameOriginRequestUrl(
          "/api/ui-builder/v1/designs/${encodeUriComponent(designId)}/export.compose" +
            "?revision=${document.revision}",
        )
      } catch (_: Throwable) {
        return null
      }
    return try {
      val wire =
        guidelineJson.decodeFromString(
          ResponseWire.serializer(),
          awaitCommentString(commentFetch("GET", url, "", false)),
        )
      wire.body.takeIf { wire.status == 200 && it.isNotBlank() }
    } catch (_: Exception) {
      null
    }
  }

  /**
   * The request compose-preview-server builds for this revision (native and unrolled pictures,
   * exported source), so the Prompt view matches `ui_builder_guidelines_prompt`. Null elsewhere;
   * the editor then builds its own.
   */
  override suspend fun hostedRequest(document: UiBuilderDocument): DesignGuidelineRequest? =
    serverGet("/guidelines/prompt?revision=${document.revision}&rendered=true")?.let {
      guidelineJson.decodeFromString(DesignGuidelineRequest.serializer(), it)
    }

  override suspend fun sharedResult(): DesignGuidelineRecord? =
    serverGet("/guidelines")?.let {
      guidelineJson.decodeFromString(DesignGuidelineRecord.serializer(), it)
    }

  override suspend fun serverAccess(): DesignGuidelineHost.ServerCheckAccess? =
    serverGet("/guidelines/access")?.let {
      val wire = guidelineJson.decodeFromString(AccessWire.serializer(), it)
      DesignGuidelineHost.ServerCheckAccess(wire.serverCheck, wire.model, wire.reason)
    }

  /**
   * Runs the check on compose-preview-server's own key (`POST …/guidelines/check`), answering with
   * the record it wrote or a reason.
   */
  override suspend fun runServerCheck(
    document: UiBuilderDocument,
  ): DesignGuidelineHost.ServerCheckOutcome {
    val url =
      designUrl("/guidelines/check?revision=${document.revision}")
        ?: return DesignGuidelineHost.ServerCheckOutcome.Refused(
          "this page is not served by a design host that runs the check",
        )
    val wire =
      guidelineJson.decodeFromString(
        ResponseWire.serializer(),
        awaitCommentString(commentFetch("POST", url, "{}", true)),
      )
    if (wire.status !in 200..299) {
      return DesignGuidelineHost.ServerCheckOutcome.Refused(
        "The server could not run the check (${wire.status}): " +
          (runCatching {
            guidelineJson.decodeFromString(ErrorWire.serializer(), wire.body).let {
              it.message ?: it.error
            }
          }
            .getOrNull() ?: wire.body.take(200)),
      )
    }
    // The route answers with the stored record itself; a reply shaped like `GET …/guidelines`
    // (the record under `record`) is read too, so either server shape works.
    val record =
      runCatching { guidelineJson.decodeFromString(DesignGuidelineRecord.serializer(), wire.body) }
        .getOrNull()
        ?: runCatching {
          guidelineJson.decodeFromString(GuidelinesWire.serializer(), wire.body).record
        }
          .getOrNull()
    return record?.let { DesignGuidelineHost.ServerCheckOutcome.Recorded(it) }
      ?: DesignGuidelineHost.ServerCheckOutcome.Refused(
        "The server ran the check but recorded nothing.",
      )
  }

  private fun designUrl(suffix: String): String? {
    if (!hostedByServer) return null
    return try {
      sameOriginRequestUrl("/api/ui-builder/v1/designs/${encodeUriComponent(designId)}$suffix")
    } catch (_: Throwable) {
      null
    }
  }

  /** A same-origin GET's body when it answers 200, else null. */
  private suspend fun serverGet(suffix: String): String? {
    val url = designUrl(suffix) ?: return null
    return try {
      val wire =
        guidelineJson.decodeFromString(
          ResponseWire.serializer(),
          awaitCommentString(commentFetch("GET", url, "", false)),
        )
      wire.body.takeIf { wire.status == 200 && it.isNotBlank() }
    } catch (_: Exception) {
      null
    }
  }

  @Serializable private data class ResponseWire(val status: Int, val body: String)

  @Serializable
  private data class AccessWire(
    val serverCheck: Boolean = false,
    val model: String? = null,
    val reason: String? = null,
  )

  @Serializable private data class GuidelinesWire(val record: DesignGuidelineRecord? = null)

  @Serializable private data class ErrorWire(val message: String? = null, val error: String? = null)

  private companion object {
    const val OVERLAY_STORAGE = "ui-builder.guidelines.overlay"
    val guidelineJson = Json { ignoreUnknownKeys = true }
  }
}

@JsFun("(key) => { try { return localStorage.getItem(key) || ''; } catch (_) { return ''; } }")
private external fun readGuidelineSetting(key: String): String

@JsFun(
  """(key, value) => {
  try {
    if (value) localStorage.setItem(key, value); else localStorage.removeItem(key);
  } catch (_) {}
}""",
)
private external fun writeGuidelineSetting(key: String, value: String)

/** Same-origin PNG fetch turned into a `data:image/png;base64,…` URL for visual rules. */
@JsFun(
  """(url) => fetch(url, { credentials: 'same-origin' })
  .then((res) => res.ok ? res.blob() : Promise.reject(new Error('HTTP ' + res.status)))
  .then((blob) => new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(String(reader.result || ''));
    reader.onerror = () => reject(reader.error || new Error('read failed'));
    reader.readAsDataURL(blob);
  }))""",
)
private external fun fetchAsDataUrl(url: String): Promise<JsString>
