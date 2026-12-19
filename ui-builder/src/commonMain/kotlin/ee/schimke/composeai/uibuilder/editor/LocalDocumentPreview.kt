package ee.schimke.composeai.uibuilder.editor

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import ee.schimke.composeai.uibuilder.export.BuiltInCatalogDocumentFormats
import ee.schimke.composeai.uibuilder.export.UiBuilderDocument
import kotlinx.serialization.json.JsonObject

/**
 * A document format whose designs the editor previews in-process: it plays a design itself, in the
 * browser and on the desktop alike, rather than asking the host to export it. Chosen by the
 * catalog's declared document format ([formatId] is its `CatalogDocumentFormat.id`), so the editor
 * names no catalog. The shipped ones are [BuiltInLocalDocumentPreviews].
 */
internal interface LocalDocumentPreview {
  /** The `CatalogDocumentFormat.id` whose designs this previews. */
  val formatId: String

  /** The preview's state for one design: what the Preview pane and its controls share. */
  @Composable fun rememberSession(documentId: String): LocalDocumentPreviewSession
}

/** One design's local preview: its controls above the Preview pane, and the pane itself. */
internal interface LocalDocumentPreviewSession {
  /** What a viewer can change about how the design is played; editor state, never the design's. */
  @Composable fun Controls(document: UiBuilderDocument, modifier: Modifier)

  /**
   * The design, played. [timeRunning] lets its clock run rather than hold the design's time;
   * [onTimeRunningChange], when given, is the viewer's toggle for it. [onCommitProperty], when
   * given, edits the design as the inspector does (one undoable edit per call), for a pane that
   * offers direct edits (a timeline's windows); a pane without it is read-only.
   */
  @Composable
  fun Pane(
    document: UiBuilderDocument,
    modifier: Modifier,
    timeRunning: Boolean,
    onTimeRunningChange: ((Boolean) -> Unit)?,
    onCommitProperty: ((nodeId: String, property: String, draft: String) -> Unit)? = null,
  )
}

/** The local preview for a catalog with these `statusSemantics`, or null when it has none. */
internal fun JsonObject.localDocumentPreview(): LocalDocumentPreview? {
  val formatId = BuiltInCatalogDocumentFormats.ALL.supported(this)?.format?.id ?: return null
  return BuiltInLocalDocumentPreviews.ALL.firstOrNull { it.formatId == formatId }
}
