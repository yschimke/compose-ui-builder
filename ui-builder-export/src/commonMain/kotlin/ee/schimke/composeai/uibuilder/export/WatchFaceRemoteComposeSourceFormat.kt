package ee.schimke.composeai.uibuilder.export

import ee.schimke.composeai.uibuilder.protocol.DiagnosticSeverityV1
import ee.schimke.composeai.uibuilder.protocol.ExportCapabilitiesV1
import ee.schimke.composeai.uibuilder.protocol.ExportDiagnosticV1
import ee.schimke.composeai.uibuilder.protocol.ExportEncodingV1
import ee.schimke.composeai.uibuilder.protocol.ExportFormatV1
import kotlinx.serialization.json.JsonObject

/**
 * A watch face design written as Remote Compose Kotlin, as a [CatalogDocumentFormat]:
 * [WatchFaceRemoteComposeExporter], with each `rc/…` component written from the call the catalog
 * publishes in its `statusSemantics.remoteComposeSource` policy (`{"calls": {"<id>": {…}}}`, see
 * [RemoteComponentCall]).
 *
 * A catalog opts in with `documentFormat {"adapter": "remote-compose-watch-face-source"}`; the
 * editor's code pane and Issues panel and the runtime's export then reach it through
 * [CatalogDocumentFormats] like any other format, and nothing names the catalog. Its wire format is
 * [ExportFormatV1.COMPOSE]: what it writes is Compose source.
 */
object WatchFaceRemoteComposeSourceFormat : CatalogDocumentFormat {
  override val id: String = "remote-compose-watch-face-source"
  override val version: Int = 1
  override val label: String = "Remote Compose source"
  override val policyKey: String = "remoteComposeSource"
  override val wireFormat: ExportFormatV1 = ExportFormatV1.COMPOSE
  override val mediaType: String = "text/x-kotlin; charset=utf-8"
  override val encoding: ExportEncodingV1 = ExportEncodingV1.UTF8

  override fun offered(capabilities: ExportCapabilitiesV1): Boolean = capabilities.composeCode

  /**
   * Only ever turns Compose source on. [CatalogDocumentFormats.capabilities] clears every format's
   * flag for every catalog before offering the declared one, and this format's flag is the Compose
   * lane every other catalog keeps.
   */
  override fun offer(builder: ExportCapabilitiesV1.Builder, enabled: Boolean) {
    if (enabled) builder.composeCode = true
  }

  /**
   * The design's layout states, checked across their transitions ([WatchFaceAdaptiveValidation]).
   */
  override fun diagnostics(
    document: UiBuilderDocument,
    policy: JsonObject,
  ): List<ExportDiagnosticV1> =
    WatchFaceAdaptiveValidation.findings(document).map {
      ExportDiagnosticV1(
        severity =
          when (it.severity) {
            WatchFaceAdaptiveValidation.Severity.ERROR -> DiagnosticSeverityV1.ERROR
            WatchFaceAdaptiveValidation.Severity.WARNING -> DiagnosticSeverityV1.WARNING
          },
        code = it.code,
        message = it.message,
        nodeId = it.nodeId,
      )
    }

  override fun export(
    document: UiBuilderDocument,
    policy: JsonObject,
  ): CatalogDocumentFormat.Result =
    when (
      val result =
        WatchFaceRemoteComposeExporter.export(
          document,
          WatchFaceRemoteComposeExporter.Options(calls = RemoteComponentCall.from(policy)),
        )
    ) {
      is WatchFaceRemoteComposeExporter.Result.Emitted ->
        CatalogDocumentFormat.Result.Emitted(result.source)
      is WatchFaceRemoteComposeExporter.Result.Refused ->
        CatalogDocumentFormat.Result.Refused(result.reasons)
    }
}
