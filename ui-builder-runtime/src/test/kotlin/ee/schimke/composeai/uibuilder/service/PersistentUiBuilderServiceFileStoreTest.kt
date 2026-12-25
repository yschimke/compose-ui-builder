package ee.schimke.composeai.uibuilder.service

import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.protocol.*
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.io.path.createTempDirectory
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive

private const val DAY_MILLIS: Long = 24L * 60 * 60 * 1_000

/**
 * When a design deleted at the tests' fixed 1,000 ms leaves the trash, at the default retention.
 */
internal const val RESTORABLE_UNTIL: Long = 1_000 + DAY_MILLIS

/**
 * The service on the per-design store, end to end: a restart onto the same directory serves the
 * same designs, undo still replays, and an edit to one design writes nothing of another.
 */
val PersistentUiBuilderServiceFileStoreTest by testSuite {
  test("designs survive a restart onto the same directory") {
    val root = createTempDirectory("ui-builder-service-store")
    val first = service(root)
    create(first, "checkout")
    applyPersistentUiBuilderServiceFileStore(
      first,
      "checkout",
      "op-1",
      0,
      InsertNodeMutationV1(node("node-1"), NodeLocationV1()),
    )

    val reopened = service(root)
    val snapshot =
      assertIs<UiBuilderServiceResponse.Snapshot>(
        execute(reopened, owner, UiBuilderServiceRequest.OpenDesign("checkout")),
      )
    assertEquals(1, snapshot.snapshot.state.document.revision)
    assertEquals(setOf("node-1"), snapshot.snapshot.state.document.nodes.keys)
  }

  test("two servers on one directory never leave a design that will not read") {
    // A rolling deploy: the incoming server loads while the outgoing one is still serving edits.
    val root = createTempDirectory("ui-builder-service-store")
    val outgoing = service(root)
    create(outgoing, "checkout")
    applyPersistentUiBuilderServiceFileStore(
      outgoing,
      "checkout",
      "op-1",
      0,
      InsertNodeMutationV1(node("node-1"), NodeLocationV1()),
    )
    val incoming = service(root)
    applyPersistentUiBuilderServiceFileStore(outgoing, "checkout", "op-2", 1, text("outgoing"))

    // The incoming server still holds revision 1. Its change is refused, as a failed write is,
    // rather than written over the journal the outgoing one extended, and it takes revision 2 from
    // the disk, so the client's retry lands.
    assertFailsWith<UiBuilderPersistenceException> {
      execute(
        incoming,
        owner,
        UiBuilderServiceRequest.ApplyOperation(
          UiBuilderSubmission.Batch("checkout", "op-3", "browser", 1, listOf(text("stale"))),
        ),
      )
    }
    applyPersistentUiBuilderServiceFileStore(incoming, "checkout", "op-4", 2, text("incoming"))

    val reopened = service(root)
    val snapshot =
      assertIs<UiBuilderServiceResponse.Snapshot>(
        execute(reopened, owner, UiBuilderServiceRequest.OpenDesign("checkout")),
      )
    assertEquals(3, snapshot.snapshot.state.document.revision)
    assertEquals(
      StringValueV1("incoming"),
      snapshot.snapshot.state.document.nodes.getValue("node-1").properties["text"],
    )
  }

  test("undo replays after a restart") {
    val root = createTempDirectory("ui-builder-service-store")
    val first = service(root)
    create(first, "checkout")
    applyPersistentUiBuilderServiceFileStore(
      first,
      "checkout",
      "op-1",
      0,
      InsertNodeMutationV1(node("node-1"), NodeLocationV1()),
    )

    val reopened = service(root)
    val undone =
      execute(
        reopened,
        owner,
        UiBuilderServiceRequest.ApplyOperation(
          UiBuilderSubmission.Undo("checkout", "undo-1", "browser", 1, "op-1"),
        ),
      )
    assertIs<UiBuilderServiceResponse.OperationOutcome>(undone)
    assertIs<AcceptedOutcomeV1>((undone as UiBuilderServiceResponse.OperationOutcome).outcome)

    val snapshot =
      assertIs<UiBuilderServiceResponse.Snapshot>(
        execute(reopened, owner, UiBuilderServiceRequest.OpenDesign("checkout")),
      )
    assertEquals(emptySet(), snapshot.snapshot.state.document.nodes.keys)
  }

  test("conflict history survives a restart") {
    // Every staleness check reads `conflictTouches` and nothing else, so a collection the journal
    // does not carry is a collection that is empty after the first restart — and an empty one
    // answers "nobody wrote this" to every question. The in-memory store hides that entirely; this
    // is the production one.
    val root = createTempDirectory("ui-builder-service-store")
    val first = service(root)
    create(first, "checkout")
    applyPersistentUiBuilderServiceFileStore(
      first,
      "checkout",
      "op-1",
      0,
      InsertNodeMutationV1(node("node-1"), NodeLocationV1()),
    )
    applyPersistentUiBuilderServiceFileStore(
      first,
      "checkout",
      "op-2",
      1,
      SetPropertyMutationV1("node-1", "text", StringValueV1("first")),
    )

    val reopened = service(root)
    // Submitted against revision 1 — before `op-2` wrote this property — so it is stale.
    val response =
      execute(
        reopened,
        owner,
        UiBuilderServiceRequest.ApplyOperation(
          UiBuilderSubmission.Batch(
            "checkout",
            "op-3",
            "browser",
            1,
            listOf(SetPropertyMutationV1("node-1", "text", StringValueV1("second"))),
          ),
        ),
      )

    val outcome = assertIs<UiBuilderServiceResponse.OperationOutcome>(response)
    val accepted = assertIs<AcceptedOutcomeV1>(outcome.outcome)
    assertEquals(
      listOf(ConflictCodeV1.STALE_PROPERTY_WRITE),
      accepted.conflicts.map { it.code },
      "the touch recorded before the restart has to still be there after it",
    )
  }

  test("an edit writes nothing belonging to another design") {
    val root = createTempDirectory("ui-builder-service-store")
    val service = service(root)
    create(service, "checkout")
    create(service, "settings")
    val untouched = fingerprint(designDirectory(root, "settings"))

    applyPersistentUiBuilderServiceFileStore(
      service,
      "checkout",
      "op-1",
      0,
      InsertNodeMutationV1(node("node-1"), NodeLocationV1()),
    )

    assertEquals(
      untouched,
      fingerprint(designDirectory(root, "settings")),
      "one design's edit is one design's write",
    )
  }

  test("a design whose files cannot be read is reported without taking the host down") {
    val root = createTempDirectory("ui-builder-service-store")
    val first = service(root)
    create(first, "checkout")
    create(first, "settings")
    val document =
      Files.list(designDirectory(root, "checkout")).use { paths ->
        paths.filter { it.fileName.toString().startsWith("document-") }.toList()
      }
    Files.writeString(document.single(), "not json")

    val reopened = service(root)

    val unusable = reopened.adminUnusableDesigns()
    assertTrue("checkout" in unusable, "the unreadable design is named: $unusable")
    assertIs<UiBuilderServiceResponse.Snapshot>(
      execute(reopened, owner, UiBuilderServiceRequest.OpenDesign("settings")),
      "and every other design still serves",
    )
  }

  test("a design that cannot be read can still be retired") {
    val root = createTempDirectory("ui-builder-service-store")
    val first = service(root)
    create(first, "checkout")
    create(first, "settings")
    Files.writeString(
      Files.list(designDirectory(root, "checkout"))
        .use { paths -> paths.filter { it.fileName.toString().startsWith("document-") }.toList() }
        .single(),
      "not json",
    )
    val reopened = service(root)

    // Download and repair genuinely cannot work on a design whose document would not decode; being
    // able to retire it is what keeps the quarantine from being a one-way door.
    assertTrue(reopened.adminDeleteDesign("checkout"))

    assertTrue("checkout" !in reopened.adminUnusableDesigns())
    assertFalse(Files.exists(designDirectory(root, "checkout")))
    assertIs<UiBuilderServiceResponse.Snapshot>(
      execute(reopened, owner, UiBuilderServiceRequest.OpenDesign("settings")),
    )
  }

  test("a quarantined id cannot be created over until it is retired") {
    val root = createTempDirectory("ui-builder-service-store")
    create(service(root), "checkout")
    Files.writeString(
      Files.list(designDirectory(root, "checkout"))
        .use { paths -> paths.filter { it.fileName.toString().startsWith("document-") }.toList() }
        .single(),
      "not json",
    )
    val reopened = service(root)

    // The quarantined design is absent from the design map but present on the disk, under the
    // directory this id resolves to: creating over it would write into somebody else's design, and
    // the id would then answer every request with the stale quarantine.
    val refused =
      execute(reopened, owner, UiBuilderServiceRequest.CreateDesign(document("checkout")))
    val error = assertIs<UiBuilderServiceResponse.Error>(refused)
    assertTrue(error.error.message.contains("quarantined"), error.error.message)

    // Retiring it is the door, and it opens.
    assertTrue(reopened.adminDeleteDesign("checkout"))
    assertIs<UiBuilderServiceResponse.Snapshot>(
      execute(reopened, owner, UiBuilderServiceRequest.CreateDesign(document("checkout"))),
    )
  }

  test("a design whose header will not parse still holds its id's place") {
    val root = createTempDirectory("ui-builder-service-store")
    create(service(root), "checkout")
    // The header is the thing that names the design, so a header that will not parse leaves no id
    // to report the quarantine under and it is reported under the directory instead. The directory
    // is still the one "checkout" resolves to: creating over it would put a live design and a stale
    // quarantine in the same place, and retiring the quarantine would take the new design with it.
    Files.writeString(designDirectory(root, "checkout").resolve("design.json"), "not json")
    val reopened = service(root)
    val reported = reopened.adminUnusableDesigns().keys.single()
    assertTrue("checkout" !in reopened.adminUnusableDesigns(), "reported as $reported")

    val refused =
      execute(reopened, owner, UiBuilderServiceRequest.CreateDesign(document("checkout")))

    val error = assertIs<UiBuilderServiceResponse.Error>(refused)
    assertTrue(error.error.message.contains("quarantined"), error.error.message)
    assertTrue(error.error.message.contains(reported), error.error.message)

    // And retiring it by the name it was reported under is still the door.
    assertTrue(reopened.adminDeleteDesign(reported))
    assertIs<UiBuilderServiceResponse.Snapshot>(
      execute(reopened, owner, UiBuilderServiceRequest.CreateDesign(document("checkout"))),
    )
  }

  test("a design whose files failed is told apart from one the catalog outgrew") {
    val root = createTempDirectory("ui-builder-service-store")
    create(service(root), "checkout")
    Files.writeString(
      Files.list(designDirectory(root, "checkout"))
        .use { paths -> paths.filter { it.fileName.toString().startsWith("document-") }.toList() }
        .single(),
      "not json",
    )

    val reopened = service(root)

    // The startup warning offers a remedy per design, and download/repair is not one of them here:
    // there is no document to hand anybody.
    assertEquals(setOf("checkout"), reopened.adminUnreadableDesigns())
    assertTrue("checkout" in reopened.adminUnusableDesigns())
  }

  test("a journal cut short is salvaged back into service without a restart") {
    val root = createTempDirectory("ui-builder-service-store")
    val first = service(root)
    create(first, "checkout")
    applyPersistentUiBuilderServiceFileStore(
      first,
      "checkout",
      "op-1",
      0,
      InsertNodeMutationV1(node("node-1"), NodeLocationV1()),
    )
    // What production saw: the journal some bytes shorter than its header commits to, its last
    // record cut part way.
    val journal = journalFile(root, "checkout")
    val committed = Files.size(journal)
    truncate(journal, committed - 10)
    val reopened = service(root)
    assertEquals(setOf("checkout"), reopened.adminUnreadableDesigns())

    val restored =
      assertIs<UiBuilderAdminRestore.Restored>(
        reopened.adminRestoreStoredDesign("checkout", salvageJournal = true),
      )

    assertTrue(restored.droppedJournalBytes > 0, "the cut record is dropped: $restored")
    assertTrue(restored.droppedJournalBytes < committed, "and only the cut record: $restored")
    assertTrue(restored.previousReason!!.contains("header commits to"), restored.previousReason)
    assertEquals(null, restored.unusableReason)
    assertEquals(1, restored.revision, "the document is a part of its own and loses nothing")
    assertTrue("checkout" !in reopened.adminUnusableDesigns())
    val snapshot =
      assertIs<UiBuilderServiceResponse.Snapshot>(
        execute(reopened, owner, UiBuilderServiceRequest.OpenDesign("checkout")),
      )
    assertEquals(setOf("node-1"), snapshot.snapshot.state.document.nodes.keys)
    // It is an ordinary design again: it takes an edit, and the edit survives a restart.
    applyPersistentUiBuilderServiceFileStore(
      reopened,
      "checkout",
      "op-2",
      1,
      DeleteNodeMutationV1("node-1"),
    )
    val again =
      assertIs<UiBuilderServiceResponse.Snapshot>(
        execute(service(root), owner, UiBuilderServiceRequest.OpenDesign("checkout")),
      )
    assertEquals(emptySet(), again.snapshot.state.document.nodes.keys)
    assertEquals(2, again.snapshot.state.document.revision)
  }

  test("the owner's agent repairs a design whose journal was cut short, without the operator") {
    val root = createTempDirectory("ui-builder-service-store")
    val first = service(root)
    create(first, "checkout")
    applyPersistentUiBuilderServiceFileStore(
      first,
      "checkout",
      "op-1",
      0,
      InsertNodeMutationV1(node("node-1"), NodeLocationV1()),
    )
    val journal = journalFile(root, "checkout")
    truncate(journal, Files.size(journal) - 10)
    val reopened = service(root)
    val agent = AuthenticatedUiBuilderActor("agent:abc", onBehalfOfActorId = "owner")

    // Without salvage the files still do not read, and nothing changes.
    assertIs<UiBuilderStoredDesignRepair.Rejected>(
      reopened.repairStoredDesign(agent, "checkout", salvageJournal = false),
    )
    assertEquals(setOf("checkout"), reopened.adminUnreadableDesigns())

    val repaired =
      assertIs<UiBuilderStoredDesignRepair.Repaired>(
        reopened.repairStoredDesign(agent, "checkout", salvageJournal = true),
      )
    assertTrue(repaired.droppedJournalBytes > 0, "$repaired")
    assertEquals(1, repaired.revision)
    assertTrue(repaired.previousReason!!.contains("header commits to"), repaired.previousReason)
    assertEquals(emptySet(), reopened.adminUnreadableDesigns())
    val snapshot =
      assertIs<UiBuilderServiceResponse.Snapshot>(
        execute(reopened, owner, UiBuilderServiceRequest.OpenDesign("checkout")),
      )
    assertEquals(setOf("node-1"), snapshot.snapshot.state.document.nodes.keys)
    // Once it reads, it is no longer this door's to open.
    assertIs<UiBuilderStoredDesignRepair.NotFound>(
      reopened.repairStoredDesign(owner, "checkout", salvageJournal = true),
    )
  }

  test("only the owner or their agent may repair, and an outsider cannot tell the design exists") {
    val root = createTempDirectory("ui-builder-service-store")
    val first = service(root)
    create(first, "checkout")
    val editor = AuthenticatedUiBuilderActor("editor")
    val access =
      assertIs<UiBuilderServiceResponse.DesignAccess>(
        execute(first, owner, UiBuilderServiceRequest.GetDesignAccess("checkout")),
      )
    assertIs<UiBuilderServiceResponse.DesignAccess>(
      execute(
        first,
        owner,
        UiBuilderServiceRequest.UpdateDesignAccess(
          "checkout",
          access.access.accessRevision,
          listOf(
            GrantActorAccessMutationV1(
              editor.actorId,
              DesignAccessRoleV1.EDITOR,
              listOf(DesignAccessActionV1.READ, DesignAccessActionV1.WRITE),
            ),
          ),
        ),
      ),
    )
    applyPersistentUiBuilderServiceFileStore(
      first,
      "checkout",
      "op-1",
      0,
      InsertNodeMutationV1(node("node-1"), NodeLocationV1()),
    )
    val journal = journalFile(root, "checkout")
    truncate(journal, Files.size(journal) - 10)
    val reopened = service(root)

    assertIs<UiBuilderStoredDesignRepair.NotFound>(
      reopened.repairStoredDesign(outsider, "checkout", salvageJournal = true),
    )
    assertIs<UiBuilderStoredDesignRepair.NotFound>(
      reopened.repairStoredDesign(
        AuthenticatedUiBuilderActor("agent:xyz", onBehalfOfActorId = "outsider"),
        "checkout",
        salvageJournal = true,
      ),
    )
    assertIs<UiBuilderStoredDesignRepair.Forbidden>(
      reopened.repairStoredDesign(editor, "checkout", salvageJournal = true),
    )
    assertIs<UiBuilderStoredDesignRepair.Forbidden>(
      reopened.repairStoredDesign(
        AuthenticatedUiBuilderActor("agent:ed", onBehalfOfActorId = editor.actorId),
        "checkout",
        salvageJournal = true,
      ),
    )
    assertIs<UiBuilderStoredDesignRepair.NotFound>(
      reopened.repairStoredDesign(owner, "no-such-design", salvageJournal = true),
    )
    assertEquals(setOf("checkout"), reopened.adminUnreadableDesigns(), "nobody above changed it")

    assertIs<UiBuilderStoredDesignRepair.Repaired>(
      reopened.repairStoredDesign(owner, "checkout", salvageJournal = true),
    )
  }

  test("a salvage that drops an edit sends a client behind it a snapshot, not an empty delta") {
    val root = createTempDirectory("ui-builder-service-store")
    val first = service(root)
    create(first, "checkout")
    applyPersistentUiBuilderServiceFileStore(
      first,
      "checkout",
      "op-1",
      0,
      InsertNodeMutationV1(node("node-1"), NodeLocationV1()),
    )
    applyPersistentUiBuilderServiceFileStore(
      first,
      "checkout",
      "op-2",
      1,
      DeleteNodeMutationV1("node-1"),
    )
    // op-2's record is cut, op-1's survives: the document is at revision 2, the log stops at 1.
    val journal = journalFile(root, "checkout")
    truncate(journal, Files.size(journal) - 10)
    val reopened = service(root)
    assertIs<UiBuilderAdminRestore.Restored>(
      reopened.adminRestoreStoredDesign("checkout", salvageJournal = true),
    )

    for (host in listOf(reopened, service(root))) {
      // A client that last saw revision 1 cannot be caught up from a log that lost op-2.
      val delta =
        execute(host, owner, UiBuilderServiceRequest.GetDelta("checkout", afterSequence = 1, 10))
      assertEquals(
        ServiceErrorCodeV1.SNAPSHOT_REQUIRED,
        assertIs<UiBuilderServiceResponse.Error>(delta).error.code,
      )
      val snapshot =
        assertIs<UiBuilderServiceResponse.Snapshot>(
          execute(host, owner, UiBuilderServiceRequest.OpenDesign("checkout")),
        )
      assertEquals(2, snapshot.snapshot.state.document.revision)
      assertEquals(emptySet(), snapshot.snapshot.state.document.nodes.keys)
    }
  }

  test("a record overwritten in place is dropped with everything after it") {
    val root = createTempDirectory("ui-builder-service-store")
    val first = service(root)
    create(first, "checkout")
    applyPersistentUiBuilderServiceFileStore(
      first,
      "checkout",
      "op-1",
      0,
      InsertNodeMutationV1(node("node-1"), NodeLocationV1()),
    )
    // The other shape production saw: the length is right, but the start of the last record was
    // overwritten with spaces, so what is left of it is no longer JSON. (A record that is all
    // spaces reads as a blank line, which replay skips.)
    val journal = journalFile(root, "checkout")
    val bytes = Files.readAllBytes(journal)
    val lastLine = bytes.dropLast(1).lastIndexOf('\n'.code.toByte()) + 1
    for (index in lastLine until (lastLine + bytes.size - 1) / 2) bytes[index] = ' '.code.toByte()
    Files.write(journal, bytes)
    val reopened = service(root)
    assertEquals(setOf("checkout"), reopened.adminUnreadableDesigns())

    val restored =
      assertIs<UiBuilderAdminRestore.Restored>(
        reopened.adminRestoreStoredDesign("checkout", salvageJournal = true),
      )

    assertEquals((bytes.size - lastLine).toLong(), restored.droppedJournalBytes)
    assertEquals(1, restored.revision)
  }

  test("a restore that would still not read changes nothing on disk") {
    val root = createTempDirectory("ui-builder-service-store")
    val first = service(root)
    create(first, "checkout")
    applyPersistentUiBuilderServiceFileStore(
      first,
      "checkout",
      "op-1",
      0,
      InsertNodeMutationV1(node("node-1"), NodeLocationV1()),
    )
    val journal = journalFile(root, "checkout")
    truncate(journal, Files.size(journal) - 10)
    val reopened = service(root)
    val before = reopened.adminStoredDesignFiles("checkout")!!.files.mapValues { it.value.toList() }

    // Without salvage the files are put back as they are, and as they are they do not read.
    val refused =
      assertIs<UiBuilderAdminRestore.Rejected>(reopened.adminRestoreStoredDesign("checkout"))

    assertTrue(refused.reason.contains("header commits to"), refused.reason)
    assertEquals(setOf("checkout"), reopened.adminUnreadableDesigns())
    assertEquals(
      before,
      reopened.adminStoredDesignFiles("checkout")!!.files.mapValues { it.value.toList() },
    )
  }

  test("a design that will not read even salvaged is put back from its daily backup") {
    val root = createTempDirectory("ui-builder-service-store")
    val first = service(root)
    create(first, "checkout")
    applyPersistentUiBuilderServiceFileStore(
      first,
      "checkout",
      "op-1",
      0,
      InsertNodeMutationV1(node("node-1"), NodeLocationV1()),
    )
    // A design that read whole at startup gets its first backup there.
    val backedUp = service(root)
    assertEquals(listOf(1L), backedUp.adminDesignBackups("checkout").map { it.revision })
    designDirectory(root, "checkout")
      .toFile()
      .walk()
      .filter {
        it.isFile && it.name.startsWith("document-")
      }
      .forEach { it.writeText("not json") }
    val reopened = service(root)
    assertEquals(setOf("checkout"), reopened.adminUnreadableDesigns())

    // The salvage cannot mend a lost document, and says where to go next.
    val refused =
      assertIs<UiBuilderAdminRestore.Rejected>(
        reopened.adminRestoreStoredDesign("checkout", salvageJournal = true),
      )
    val day = reopened.adminDesignBackups("checkout").single().day
    assertTrue(refused.reason.contains("backups to restore instead: $day"), refused.reason)

    val restored =
      assertIs<UiBuilderAdminRestore.Restored>(reopened.adminRestoreDesignBackup("checkout", day))

    assertEquals(1, restored.revision)
    assertTrue("checkout" !in reopened.adminUnusableDesigns())
    val snapshot =
      assertIs<UiBuilderServiceResponse.Snapshot>(
        execute(service(root), owner, UiBuilderServiceRequest.OpenDesign("checkout")),
      )
    assertEquals(setOf("node-1"), snapshot.snapshot.state.document.nodes.keys)
  }

  test("a backup never replaces a design this host serves") {
    val root = createTempDirectory("ui-builder-service-store")
    create(service(root), "checkout")
    val reopened = service(root)
    val day = reopened.adminDesignBackups("checkout").single().day

    assertIs<UiBuilderAdminRestore.Rejected>(reopened.adminRestoreDesignBackup("checkout", day))
    assertIs<UiBuilderAdminRestore.NotFound>(reopened.adminRestoreDesignBackup("absent", day))
  }

  test("fetched files restore a design that was retired") {
    val root = createTempDirectory("ui-builder-service-store")
    val first = service(root)
    create(first, "checkout")
    applyPersistentUiBuilderServiceFileStore(
      first,
      "checkout",
      "op-1",
      0,
      InsertNodeMutationV1(node("node-1"), NodeLocationV1()),
    )
    // A readable design can be fetched too: the backup an operator takes before acting.
    val backup = assertNotNull(first.adminStoredDesignFiles("checkout"))
    assertEquals(null, backup.unreadableReason)
    assertTrue("design.json" in backup.files, backup.files.keys.toString())
    assertTrue(first.adminDeleteDesign("checkout"))

    // An id with nothing stored is NotFound unless files are supplied.
    assertIs<UiBuilderAdminRestore.NotFound>(first.adminRestoreStoredDesign("checkout"))
    val restored =
      assertIs<UiBuilderAdminRestore.Restored>(
        first.adminRestoreStoredDesign("checkout", backup.files),
      )

    assertEquals(1, restored.revision)
    assertEquals(null, restored.previousReason)
    val snapshot =
      assertIs<UiBuilderServiceResponse.Snapshot>(
        execute(service(root), owner, UiBuilderServiceRequest.OpenDesign("checkout")),
      )
    assertEquals(setOf("node-1"), snapshot.snapshot.state.document.nodes.keys)
  }

  test("a restore never replaces a design this host serves") {
    val root = createTempDirectory("ui-builder-service-store")
    val first = service(root)
    create(first, "checkout")
    val files = assertNotNull(first.adminStoredDesignFiles("checkout")).files

    val refused =
      assertIs<UiBuilderAdminRestore.Rejected>(first.adminRestoreStoredDesign("checkout", files))

    assertTrue(refused.reason.contains("readable"), refused.reason)
  }

  test("restored files cannot name a path outside the design's directory") {
    val root = createTempDirectory("ui-builder-service-store")
    val first = service(root)
    create(first, "checkout")
    val files = assertNotNull(first.adminStoredDesignFiles("checkout")).files
    assertTrue(first.adminDeleteDesign("checkout"))

    for (name in listOf("../escape.json", "/abs.json", "revisions/../../x", "a/b/c", "parts/x")) {
      val refused =
        assertIs<UiBuilderAdminRestore.Rejected>(
          first.adminRestoreStoredDesign("checkout", files + (name to byteArrayOf(1))),
          name,
        )
      assertTrue(refused.reason.contains("not a design part"), "$name: ${refused.reason}")
    }
    assertFalse(Files.exists(root.resolve("escape.json")))
    assertFalse(Files.exists(designDirectory(root, "checkout")), "and nothing was left behind")
  }

  test("a restore stopped between its renames loses neither side") {
    val root = createTempDirectory("ui-builder-service-store")
    val first = service(root)
    create(first, "checkout")
    applyPersistentUiBuilderServiceFileStore(
      first,
      "checkout",
      "op-1",
      0,
      InsertNodeMutationV1(node("node-1"), NodeLocationV1()),
    )
    val slot = designDirectory(root, "checkout")
    val restoring = slot.parent.resolve(".restoring")
    Files.createDirectories(restoring)

    // Stopped after the old directory moved aside, before the restored one arrived: the slot is
    // empty, so the next open puts the old directory back.
    Files.move(slot, restoring.resolve(slot.fileName))
    val reopened =
      assertIs<UiBuilderServiceResponse.Snapshot>(
        execute(service(root), owner, UiBuilderServiceRequest.OpenDesign("checkout")),
      )
    assertEquals(setOf("node-1"), reopened.snapshot.state.document.nodes.keys)
    assertFalse(Files.exists(restoring))

    // Stopped after the restored one arrived: what is left aside is the old side, and goes.
    Files.createDirectories(restoring.resolve(slot.fileName))
    Files.writeString(restoring.resolve(slot.fileName).resolve("design.json"), "stale")
    val again =
      assertIs<UiBuilderServiceResponse.Snapshot>(
        execute(service(root), owner, UiBuilderServiceRequest.OpenDesign("checkout")),
      )
    assertEquals(setOf("node-1"), again.snapshot.state.document.nodes.keys)
    assertFalse(Files.exists(restoring))
  }

  test("retiring a design that is neither stored nor quarantined is still false") {
    val service = service(createTempDirectory("ui-builder-service-store"))
    assertFalse(service.adminDeleteDesign("nothing-here"))
  }

  test("a design whose header will not parse is not its owner's to delete") {
    val root = createTempDirectory("ui-builder-service-store")
    val first = service(root)
    create(first, "checkout")
    create(first, "settings")
    // A header that will not parse leaves no access record, so even the creator's `delete` is
    // refused (reason and directory intact); only the operator's door opens.
    val headerFile = designDirectory(root, "checkout").resolve("design.json")
    val stored = Files.readString(headerFile)
    val checksum = Regex("\"checksumSha256\":\"([0-9a-f]+)\"").find(stored)!!.groupValues[1]
    Files.writeString(headerFile, stored.replace(checksum, "0".repeat(checksum.length)))
    val reopened = service(root)

    val refused =
      assertIs<UiBuilderServiceResponse.Error>(
        execute(reopened, owner, UiBuilderServiceRequest.DeleteDesign("checkout")),
      )
    assertEquals(ServiceErrorCodeV1.INTERNAL, refused.error.code)
    assertTrue(refused.error.message.contains("cannot be read"), refused.error.message)
    assertTrue(Files.exists(designDirectory(root, "checkout")), "nothing was removed")

    assertTrue(reopened.adminDeleteDesign("checkout"))
    assertFalse(Files.exists(designDirectory(root, "checkout")))
    assertIs<UiBuilderServiceResponse.Snapshot>(
      execute(reopened, owner, UiBuilderServiceRequest.OpenDesign("settings")),
      "and every other design still serves",
    )
  }

  test("a design the store cannot read is still its owner's to delete") {
    val root = createTempDirectory("ui-builder-service-store")
    val first = service(root)
    create(first, "checkout")
    create(first, "settings")
    // The document part is corrupt, but the header parsed, and it travels with the quarantine: the
    // access record answers the ownership question, so the actor that created the design retires it
    // through the ordinary delete -- the same door the file manager's button posts through.
    Files.writeString(
      Files.list(designDirectory(root, "checkout"))
        .use { paths -> paths.filter { it.fileName.toString().startsWith("document-") }.toList() }
        .single(),
      "not json",
    )
    val reopened = service(root)

    assertEquals(
      UiBuilderServiceResponse.DesignDeleted("checkout"),
      execute(reopened, owner, UiBuilderServiceRequest.DeleteDesign("checkout")),
    )
    assertFalse(Files.exists(designDirectory(root, "checkout")))
    assertTrue("checkout" !in reopened.adminUnusableDesigns(), "the quarantine went with it")
    // And the id is free again, which the quarantine had held.
    create(reopened, "checkout")

    val restarted = service(root)
    assertIs<UiBuilderServiceResponse.Snapshot>(
      execute(restarted, owner, UiBuilderServiceRequest.OpenDesign("checkout")),
    )
  }

  test("a quarantined design whose header parsed is listed to its owner, and to nobody else") {
    val root = createTempDirectory("ui-builder-service-store")
    val first = service(root)
    create(first, "checkout")
    create(first, "settings")
    Files.writeString(
      Files.list(designDirectory(root, "checkout"))
        .use { paths -> paths.filter { it.fileName.toString().startsWith("document-") }.toList() }
        .single(),
      "not json",
    )
    val reopened = service(root)

    val ownerListed =
      assertIs<UiBuilderServiceResponse.Designs>(
        execute(reopened, owner, UiBuilderServiceRequest.ListDesigns(null, 10)),
      )
    val row =
      ownerListed.designs.singleOrNull { it.designId == "checkout" }
        ?: error("the quarantined design is listed: ${ownerListed.designs.map { it.designId }}")
    assertEquals(DesignAccessRoleV1.OWNER, row.requesterAccess.role)
    assertEquals("checkout", row.title, "titled from the header the quarantine kept")
    assertEquals(
      emptySet(),
      assertIs<UiBuilderServiceResponse.Designs>(
          execute(reopened, outsider, UiBuilderServiceRequest.ListDesigns(null, 10)),
        )
        .designs
        .map { it.designId }
        .toSet(),
      "a design nobody can read is not listed to an actor it does not belong to",
    )
  }

  test(
    "an agent may delete what it created for its principal, and nothing else, across a restart",
  ) {
    val root = createTempDirectory("ui-builder-service-store")
    val first = service(root)
    val agent = AuthenticatedUiBuilderActor("agent:abc", onBehalfOfActorId = "owner")
    val otherAgent = AuthenticatedUiBuilderActor("agent:def", onBehalfOfActorId = "owner")
    assertIs<UiBuilderServiceResponse.Snapshot>(
      execute(first, agent, UiBuilderServiceRequest.CreateDesign(document("probe"))),
    )
    create(first, "mine")

    val reopened = service(root)
    // Owned by the human, as every delegated creation is; the creator rides along.
    assertEquals(
      DesignAccessRoleV1.OWNER,
      assertIs<UiBuilderServiceResponse.Designs>(
          execute(reopened, owner, UiBuilderServiceRequest.ListDesigns(null, 10)),
        )
        .designs
        .single { it.designId == "probe" }
        .requesterAccess
        .role,
    )
    for ((actor, designId) in listOf(agent to "mine", otherAgent to "probe", outsider to "probe")) {
      assertEquals(
        ServiceErrorCodeV1.FORBIDDEN,
        assertIs<UiBuilderServiceResponse.Error>(
            execute(reopened, actor, UiBuilderServiceRequest.DeleteDesign(designId)),
          )
          .error
          .code,
        "${actor.actorId} deleting $designId",
      )
    }
    assertEquals(
      UiBuilderServiceResponse.DesignDeleted("probe", RESTORABLE_UNTIL),
      execute(reopened, agent, UiBuilderServiceRequest.DeleteDesign("probe")),
    )
    assertEquals(
      UiBuilderServiceResponse.DesignDeleted("mine", RESTORABLE_UNTIL),
      execute(reopened, owner, UiBuilderServiceRequest.DeleteDesign("mine")),
    )
  }

  test("a deleted design waits in the trash, restorable whole, across a restart") {
    val root = createTempDirectory("ui-builder-service-store")
    val first = service(root)
    create(first, "checkout")
    applyPersistentUiBuilderServiceFileStore(
      first,
      "checkout",
      "op-1",
      0,
      InsertNodeMutationV1(node("node-1"), NodeLocationV1()),
    )
    assertEquals(
      UiBuilderServiceResponse.DesignDeleted("checkout", RESTORABLE_UNTIL),
      execute(first, owner, UiBuilderServiceRequest.DeleteDesign("checkout")),
    )
    // Gone for every live path, as a hard delete was.
    assertEquals(
      ServiceErrorCodeV1.NOT_FOUND,
      assertIs<UiBuilderServiceResponse.Error>(
          execute(first, owner, UiBuilderServiceRequest.OpenDesign("checkout")),
        )
        .error
        .code,
    )
    assertEquals(emptyList(), first.adminListDesigns())
    // But its files stay, so the id cannot be created over.
    assertTrue(Files.exists(designDirectory(root, "checkout")))
    val refused =
      assertIs<UiBuilderServiceResponse.Error>(
        execute(first, owner, UiBuilderServiceRequest.CreateDesign(document("checkout"))),
      )
    assertTrue(refused.error.message.contains("trash"), refused.error.message)
    create(first, "settings")
    val branchRefused =
      assertIs<UiBuilderBranchResponse.Error>(
        runSuspend {
          first.executeBranch(
            UiBuilderBranchCall(
              owner,
              UiBuilderBranchRequest.CreateBranch("settings", "Alt", branchId = "checkout"),
            ),
          )
        },
      )
    assertTrue(branchRefused.error.message.contains("trash"), branchRefused.error.message)

    val reopened = service(root)
    val listed =
      assertIs<UiBuilderServiceResponse.Trash>(
        execute(reopened, owner, UiBuilderServiceRequest.ListTrash),
      )
    assertEquals(
      listOf(
        UiBuilderTrashedDesign(
          designId = "checkout",
          title = "checkout",
          ownerActorId = "owner",
          trashedAtEpochMillis = 1_000,
          trashedByActorId = "owner",
          restorableUntilEpochMillis = RESTORABLE_UNTIL,
        ),
      ),
      listed.designs,
    )
    assertEquals(listed.designs, reopened.adminListTrash())
    assertEquals(
      emptyList(),
      assertIs<UiBuilderServiceResponse.Trash>(
          execute(reopened, outsider, UiBuilderServiceRequest.ListTrash),
        )
        .designs,
      "only what an actor could have deleted is listed to it",
    )
    assertEquals(
      ServiceErrorCodeV1.FORBIDDEN,
      assertIs<UiBuilderServiceResponse.Error>(
          execute(reopened, outsider, UiBuilderServiceRequest.RestoreDesign("checkout")),
        )
        .error
        .code,
    )

    val restored =
      assertIs<UiBuilderServiceResponse.DesignRestored>(
        execute(reopened, owner, UiBuilderServiceRequest.RestoreDesign("checkout")),
      )
    assertEquals(1, restored.design.revision)
    val snapshot =
      assertIs<UiBuilderServiceResponse.Snapshot>(
        execute(service(root), owner, UiBuilderServiceRequest.OpenDesign("checkout")),
      )
    assertEquals(setOf("node-1"), snapshot.snapshot.state.document.nodes.keys)
    assertEquals(
      emptyList(),
      assertIs<UiBuilderServiceResponse.Trash>(
          execute(reopened, owner, UiBuilderServiceRequest.ListTrash),
        )
        .designs,
    )
  }

  test("the trash is purged once its retention passes, and only then") {
    val root = createTempDirectory("ui-builder-service-store")
    val clock = PersistentUiBuilderServiceFileStoreMutableClock(1_000)
    val service = service(root, clock)
    create(service, "old")
    create(service, "recent")
    execute(service, owner, UiBuilderServiceRequest.DeleteDesign("old"))
    clock.nowMillis = 1_000 + DAY_MILLIS / 2
    execute(service, owner, UiBuilderServiceRequest.DeleteDesign("recent"))

    clock.nowMillis = RESTORABLE_UNTIL - 1
    assertEquals(emptyList(), service.purgeExpiredTrash())
    clock.nowMillis = RESTORABLE_UNTIL
    // Past its deadline a design cannot come back, whether or not the host has purged yet.
    assertEquals(
      ServiceErrorCodeV1.NOT_FOUND,
      assertIs<UiBuilderServiceResponse.Error>(
          execute(service, owner, UiBuilderServiceRequest.RestoreDesign("old")),
        )
        .error
        .code,
    )
    assertEquals(listOf("old"), service.purgeExpiredTrash())
    assertFalse(Files.exists(designDirectory(root, "old")))
    assertTrue(Files.exists(designDirectory(root, "recent")))
    assertEquals(
      ServiceErrorCodeV1.NOT_FOUND,
      assertIs<UiBuilderServiceResponse.Error>(
          execute(service, owner, UiBuilderServiceRequest.RestoreDesign("old")),
        )
        .error
        .code,
    )
    // The id is free again.
    create(service, "old")

    // The operator's delete is permanent and empties the trash too.
    assertTrue(service.adminDeleteDesign("recent"))
    assertFalse(Files.exists(designDirectory(root, "recent")))
    assertEquals(emptyList(), service.adminListTrash())
  }

  test("an agent restores what it deleted, and its trash is nobody else's") {
    val root = createTempDirectory("ui-builder-service-store")
    val service = service(root)
    val agent = AuthenticatedUiBuilderActor("agent:abc", onBehalfOfActorId = "owner")
    val otherAgent = AuthenticatedUiBuilderActor("agent:def", onBehalfOfActorId = "owner")
    assertIs<UiBuilderServiceResponse.Snapshot>(
      execute(service, agent, UiBuilderServiceRequest.CreateDesign(document("probe"))),
    )
    execute(service, agent, UiBuilderServiceRequest.DeleteDesign("probe"))
    assertEquals(
      emptyList(),
      assertIs<UiBuilderServiceResponse.Trash>(
          execute(service, otherAgent, UiBuilderServiceRequest.ListTrash),
        )
        .designs,
    )
    assertEquals(
      "agent:abc",
      assertIs<UiBuilderServiceResponse.Trash>(
          execute(service, owner, UiBuilderServiceRequest.ListTrash),
        )
        .designs
        .single()
        .trashedByActorId,
    )
    assertIs<UiBuilderServiceResponse.DesignRestored>(
      execute(service, agent, UiBuilderServiceRequest.RestoreDesign("probe")),
    )
  }
}

private class PersistentUiBuilderServiceFileStoreMutableClock(var nowMillis: Long) : Clock() {
  override fun getZone(): ZoneId = ZoneOffset.UTC

  override fun withZone(zone: ZoneId): Clock = this

  override fun instant(): Instant = Instant.ofEpochMilli(nowMillis)

  override fun millis(): Long = nowMillis
}

private object PersistentUiBuilderServiceFileStoreTestCatalogs : UiBuilderCatalogExecutor {
  override fun listCatalogs(): List<CatalogCapabilityV1> = listOf(CATALOG)

  override fun resolve(reference: CatalogReferenceV1): CatalogCapabilityV1? = CATALOG.takeIf {
    reference == CATALOG_REFERENCE
  }

  override fun reference(catalog: CatalogCapabilityV1): CatalogReferenceV1? =
    CATALOG_REFERENCE.takeIf {
      catalog == CATALOG
    }

  override fun validate(
    document: DesignDocumentV1,
    catalog: CatalogCapabilityV1,
  ): UiBuilderCatalogIssue? =
    document.nodes.values
      .firstOrNull { it.componentId != "m3.Text" }
      ?.let { UiBuilderCatalogIssue("UNKNOWN_COMPONENT", "unknown component", it.id) }
}

private val CATALOG_REFERENCE = CatalogReferenceV1("m3", "catalog", "digest", "m3-runtime")

private val CATALOG =
  CatalogCapabilityV1.Builder(
      "compose-catalog-capabilities/v1",
      CatalogBenchmarkV1.Builder("m3", "source", "m3", "catalog", "m3-runtime").build(),
      listOf(
        ComponentCapabilityV1.Builder(
            "m3.Text",
            "Text",
            "text",
            WasmCapabilityV1.Builder(JsonPrimitive(true), WasmAdapterStatusV1.SUPPORTED).build(),
          )
          .also { it.properties = emptyList() }
          .build(),
      ),
    )
    .also {
      it.exportCapabilities =
        ExportCapabilitiesV1.Builder()
          .also {
            it.composeCode = true
            it.svg = true
            it.png = true
          }
          .build()
    }
    .build()

private val owner = AuthenticatedUiBuilderActor("owner")

private val outsider = AuthenticatedUiBuilderActor("outsider")

private fun text(value: String) = SetPropertyMutationV1("node-1", "text", StringValueV1(value))

private fun journalFile(root: Path, designId: String): Path =
  Files.list(designDirectory(root, designId)).use { paths ->
    paths.filter { it.fileName.toString().startsWith("journal-") }.toList().single()
  }

private fun truncate(path: Path, length: Long) {
  java.nio.channels.FileChannel.open(path, java.nio.file.StandardOpenOption.WRITE).use {
    it.truncate(length)
  }
}

private fun designDirectory(root: Path, designId: String): Path =
  root.resolve("designs/${FileUiBuilderDesignStore.slug(designId)}")

private fun fingerprint(directory: Path): Map<String, String> {
  val entries = mutableMapOf<String, String>()
  if (!Files.isDirectory(directory)) return entries
  Files.walk(directory).use { stream ->
    stream.forEach { path ->
      if (Files.isRegularFile(path)) {
        entries[directory.relativize(path).toString()] = Files.readString(path)
      }
    }
  }
  return entries
}

private fun service(
  root: Path,
  clock: Clock = Clock.fixed(Instant.ofEpochMilli(1_000), ZoneOffset.UTC),
): PersistentUiBuilderService =
  PersistentUiBuilderService(
    designStore = UiBuilderDesignStateStore.open(root),
    catalogs = PersistentUiBuilderServiceFileStoreTestCatalogs,
    exporter = UiBuilderExportExecutor { error("no export in this test") },
    clock = clock,
  )

private fun create(service: PersistentUiBuilderService, designId: String) {
  assertIs<UiBuilderServiceResponse.Snapshot>(
    execute(service, owner, UiBuilderServiceRequest.CreateDesign(document(designId))),
  )
}

private fun applyPersistentUiBuilderServiceFileStore(
  service: PersistentUiBuilderService,
  designId: String,
  operationId: String,
  baseRevision: Long,
  vararg mutations: DesignMutationV1,
) {
  val response =
    execute(
      service,
      owner,
      UiBuilderServiceRequest.ApplyOperation(
        UiBuilderSubmission.Batch(
          designId,
          operationId,
          "browser",
          baseRevision,
          mutations.toList(),
        ),
      ),
    )
  val outcome = assertIs<UiBuilderServiceResponse.OperationOutcome>(response)
  assertIs<AcceptedOutcomeV1>(outcome.outcome)
}

private fun node(id: String): DesignNodeV1 = DesignNodeV1(id = id, componentId = "m3.Text")

private fun document(designId: String): DesignDocumentV1 =
  DesignDocumentV1(
    schema = "compose-ui-builder/v1",
    id = designId,
    title = designId,
    revision = 0,
    catalogPin = CATALOG_REFERENCE,
    environment =
      DesignEnvironmentV1(
        widthDp = 1280,
        heightDp = 800,
        density = 1.0,
        theme = ThemeV1.DARK,
        locale = "en-GB",
        fontScale = 1.0,
        layoutDirection = LayoutDirectionV1.LTR,
      ),
    roots = emptyList(),
    nodes = emptyMap(),
  )

private fun execute(
  service: PersistentUiBuilderService,
  actor: AuthenticatedUiBuilderActor,
  request: UiBuilderServiceRequest,
): UiBuilderServiceResponse = runSuspend { service.execute(UiBuilderServiceCall(actor, request)) }

private fun <T> runSuspend(block: suspend () -> T): T {
  var completion: Result<T>? = null
  block.startCoroutine(
    object : Continuation<T> {
      override val context = EmptyCoroutineContext

      override fun resumeWith(result: Result<T>) {
        completion = result
      }
    },
  )
  return checkNotNull(completion) { "suspended without completing" }.getOrThrow()
}
