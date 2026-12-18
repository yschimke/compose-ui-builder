package ee.schimke.composeai.uibuilder.service

import ee.schimke.composeai.uibuilder.protocol.CatalogReferenceV1

/**
 * One design as an operator sees it, regardless of ownership or grants. Not
 * [ee.schimke.composeai.uibuilder.protocol.DesignListItemV1], which carries the requester's access.
 */
public data class UiBuilderAdminDesignSummary(
  val designId: String,
  val title: String,
  val revision: Long,
  val catalogPin: CatalogReferenceV1,
  val ownerActorId: String,
  /** How many actors beside the owner hold a grant on the design. */
  val collaborators: Int,
  val createdAtEpochMillis: Long,
  val updatedAtEpochMillis: Long,
  /** Live subscribers on the design right now (open editors, agent streams). */
  val activeSubscribers: Int,
)

/**
 * The operator's view of a UI-builder host, reached only through an admin-token route; not an actor
 * operation, so no ACL, capability or protocol shape. New methods get defaults to stay
 * binary-compatible.
 */
public interface UiBuilderAdminPort {
  /** Every design on the host, oldest-created first. */
  public fun adminListDesigns(): List<UiBuilderAdminDesignSummary>

  /**
   * One design by id, or null. The default scans [adminListDesigns]; stores keyed by id override
   * it.
   */
  public fun adminDesignSummary(designId: String): UiBuilderAdminDesignSummary? =
    adminListDesigns().firstOrNull { it.designId == designId }

  /**
   * Remove a design and everything held for it (history, snapshots, presence, subscribers), at once
   * and for good, bypassing the trash; a design already in the trash is emptied out of it. Durable
   * before it returns; false when no such design exists.
   */
  public fun adminDeleteDesign(designId: String): Boolean

  /** Every design in the trash, whoever deleted it, most recently deleted first. */
  public fun adminListTrash(): List<UiBuilderTrashedDesign> = emptyList()

  /**
   * Permanently remove every trashed design whose retention has passed, returning their ids so the
   * host can drop what it keeps beside each design (comments, links, overlays). The runtime runs no
   * timer: a host calls this on a schedule. See `UI_BUILDER_TRASH.md`.
   */
  public fun purgeExpiredTrash(): List<String> = emptyList()

  /**
   * Stored designs this build cannot serve, by id, with the reason — so an operator can repair the
   * pinned catalog or retire the design with [adminDeleteDesign].
   */
  public fun adminUnusableDesigns(): Map<String, String> = emptyMap()

  /**
   * Stored designs that still open but carry properties their pinned catalog no longer declares.
   * Unlike [adminUnusableDesigns] they stay editable and export without the stale properties.
   */
  public fun adminDegradedDesigns(): Map<String, String> = emptyMap()

  /**
   * The subset of [adminUnusableDesigns] whose stored files could not be read. They have no
   * document to download or repair; [adminStoredDesignFiles] takes their files out as stored, and
   * [adminRestoreStoredDesign] puts files back, or salvages the ones there, without a shell.
   */
  public fun adminUnreadableDesigns(): Set<String> = emptySet()

  /**
   * The stored design document as JSON, or null when no design has this id. The recovery path for a
   * quarantined design, which the catalog-rendered export cannot reach. Reads the document as
   * stored without interpreting it; grants, history and presence are not included.
   */
  public fun adminDesignDocument(designId: String): String? = null

  /**
   * Put a repaired document back in place of a design [adminUnusableDesigns] names, without a
   * restart. The candidate is checked against the same conditions that held the original back, and
   * refused with what is still wrong.
   */
  public fun adminRepairDesign(designId: String, documentJson: String): UiBuilderAdminRepair =
    UiBuilderAdminRepair.Rejected("design repair is not supported by this runtime")

  /**
   * The files a design is stored as, byte for byte, whether or not they read; null when nothing is
   * stored under this id. The low-level way out for a design [adminUnreadableDesigns] names: copy
   * the files off the host through the admin route, look at them, mend them, and put them back with
   * [adminRestoreStoredDesign]. A design that reads can be fetched too, as a backup.
   */
  public fun adminStoredDesignFiles(designId: String): UiBuilderStoredDesignFiles? = null

  /**
   * Put a design that this host could not read back into service, without a restart: replace its
   * stored files with [files] (null keeps the files stored now), then read them as startup does.
   * With [salvageJournal], a journal shorter than its header commits to, or with a damaged record,
   * is cut back to its last whole record that verifies; the document and retained revisions are
   * separate files and are kept whole, so what is lost is edit history only, and
   * [UiBuilderAdminRestore.Restored.droppedJournalBytes] says how much. Refused, with nothing on
   * disk changed, when the result still does not read, or when the design is one this host serves.
   * An id with no stored design is restored from [files] alone.
   */
  public fun adminRestoreStoredDesign(
    designId: String,
    files: Map<String, ByteArray>? = null,
    salvageJournal: Boolean = false,
  ): UiBuilderAdminRestore =
    UiBuilderAdminRestore.Rejected("restoring stored design files is not supported by this runtime")

  /**
   * The daily backups this host keeps of [designId], newest first: one for each of the most recent
   * days it was edited (five by default), each the last state it had that day, read back before it
   * was kept. Listed whether or not the design reads now.
   */
  public fun adminDesignBackups(designId: String): List<UiBuilderDesignBackup> = emptyList()

  /**
   * Put a design this host could not read back into service as its backup from [day] holds it: the
   * fallback when [adminRestoreStoredDesign]'s salvage does not bring it back. Everything after
   * that backup is lost, which [UiBuilderAdminRestore.Restored.revision] shows. Refused, with
   * nothing changed, for a design this host serves or a day with no backup.
   */
  public fun adminRestoreDesignBackup(designId: String, day: String): UiBuilderAdminRestore =
    UiBuilderAdminRestore.Rejected("design backups are not supported by this runtime")
}

/** One backup [UiBuilderAdminPort.adminDesignBackups] lists. */
public class UiBuilderDesignBackup(
  /** The UTC day, `yyyy-MM-dd`, whose last state this is; what a restore names it by. */
  public val day: String,
  public val revision: Long,
  public val updatedAtEpochMillis: Long,
  public val bytes: Long,
)

/**
 * A design's files as [UiBuilderAdminPort.adminStoredDesignFiles] found them, keyed by path
 * relative to the design's directory (`design.json`, `revisions/<file>`, ...).
 */
public class UiBuilderStoredDesignFiles(
  public val designId: String,
  public val files: Map<String, ByteArray>,
  /** Why this host does not read the design, or null when it does. */
  public val unreadableReason: String?,
)

/** What [UiBuilderAdminPort.adminRestoreStoredDesign] did, or why it did nothing. */
public sealed interface UiBuilderAdminRestore {
  /**
   * The files read and the design is back at [revision]. [previousReason] is why it could not be
   * read before, if it was stored; [unusableReason] is what still holds it back (a catalog this
   * host does not serve, say), if anything — it then shows in
   * [UiBuilderAdminPort.adminUnusableDesigns] like any other design with that problem.
   */
  public data class Restored(
    val designId: String,
    val revision: Long,
    val droppedJournalBytes: Long,
    val previousReason: String?,
    val unusableReason: String?,
  ) : UiBuilderAdminRestore

  /** No design is stored under this id and no files were supplied. */
  public data class NotFound(val designId: String) : UiBuilderAdminRestore

  /** Nothing was changed; [reason] says what is wrong. */
  public data class Rejected(val reason: String) : UiBuilderAdminRestore
}

/** What [UiBuilderAdminPort.adminRepairDesign] did, or why it did nothing. */
public sealed interface UiBuilderAdminRepair {
  /** The design is servable again at [revision]; [previousReason] is what had held it back. */
  public data class Repaired(
    val designId: String,
    val revision: Long,
    val previousReason: String,
  ) : UiBuilderAdminRepair

  /** No design on this host has this id. */
  public data class NotFound(val designId: String) : UiBuilderAdminRepair

  /**
   * Nothing was written: the candidate is unreadable or still unservable, and [reason] says why in
   * the quarantine's words.
   */
  public data class Rejected(val reason: String) : UiBuilderAdminRepair
}
