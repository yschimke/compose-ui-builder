package ee.schimke.composeai.uibuilder.service

/**
 * The owner's way to put back a design of theirs that this host could not read, without the
 * operator: the same salvage [UiBuilderAdminPort.adminRestoreStoredDesign] runs, reached through an
 * authenticated actor instead of the admin token.
 *
 * Narrower than the admin call on purpose. It never takes files, so nothing but what is already on
 * disk can be put in place; it reaches only a design whose stored header still names an owner, and
 * only for that owner or a delegate acting for them
 * ([AuthenticatedUiBuilderActor.onBehalfOfActorId]); and it never touches a design this host
 * serves. Whether a delegate may ask at all is the host's decision (the `ui-builder-repair` grant
 * capability), made before this is called.
 */
public interface UiBuilderStoredDesignRepairPort {
  /**
   * Read [designId]'s stored files again, as startup does, and put the design back into service if
   * they now read. With [salvageJournal], a journal shorter than its header commits to, or with a
   * damaged record, is cut back to its last whole record that verifies; the document and retained
   * revisions are kept whole, so only edit history is lost, and
   * [UiBuilderStoredDesignRepair.Repaired.droppedJournalBytes] says how much. Nothing on disk
   * changes unless the result reads.
   */
  public fun repairStoredDesign(
    actor: AuthenticatedUiBuilderActor,
    designId: String,
    salvageJournal: Boolean,
  ): UiBuilderStoredDesignRepair
}

/** What [UiBuilderStoredDesignRepairPort.repairStoredDesign] did, or why it did nothing. */
public sealed interface UiBuilderStoredDesignRepair {
  /**
   * The design reads again, at [revision]. [previousReason] is why it could not be read;
   * [unusableReason] is what still holds it back, if anything (a catalog this host does not serve,
   * say), which the owner can see but not mend here.
   */
  public data class Repaired(
    val designId: String,
    val revision: Long,
    val droppedJournalBytes: Long,
    val previousReason: String?,
    val unusableReason: String?,
  ) : UiBuilderStoredDesignRepair

  /**
   * No unreadable design by this id that the actor may see: none at all, one that reads, one that
   * is not theirs to see, or one whose header did not survive to say whose it is (only the operator
   * can repair that one). Told apart from [Forbidden] only for an actor who could list it.
   */
  public data class NotFound(val designId: String) : UiBuilderStoredDesignRepair

  /**
   * The actor sees the design (it is shared with them) but does not own it and does not act for its
   * owner.
   */
  public data class Forbidden(val designId: String, val message: String) :
    UiBuilderStoredDesignRepair

  /** The files still do not read, even salvaged; nothing on disk changed. */
  public data class Rejected(val designId: String, val message: String) :
    UiBuilderStoredDesignRepair
}
