package ee.schimke.composeai.uibuilder.editor

/**
 * The [LocalDocumentPreview]s this build ships: the one list that names them, as
 * `BuiltInCatalogDocumentFormats` is for the formats.
 */
internal object BuiltInLocalDocumentPreviews {
  val ALL: List<LocalDocumentPreview> = listOf(WatchFaceRemotePreview)
}
