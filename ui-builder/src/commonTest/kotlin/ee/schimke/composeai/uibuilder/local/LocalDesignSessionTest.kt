package ee.schimke.composeai.uibuilder.local

import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.CommandOutcome
import ee.schimke.composeai.uibuilder.DesignOperation
import ee.schimke.composeai.uibuilder.ParentSlot
import ee.schimke.composeai.uibuilder.UndoCommand
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * What survives a reload (the undo stack, via the stored log) and what a full browser costs
 * (compaction inside a ~5 MB origin).
 */
val LocalDesignSessionTest by testSuite {
  testFixture {
    object {
      val storage = InMemoryLocalDesignStorage()

      val store = LocalDesignStore(storage)

      fun open(record: LocalDesignRecordV1, thresholdBytes: Int = 1_000_000) =
        LocalDesignSession.open(
          record = record,
          store = store,
          clock = { 1_700_000_000_000 },
          compactionThresholdBytes = thresholdBytes,
        )
    }
  } asContextForEach
    {
      test("once another tab has written the design, edits here are shown but not saved") {
        val session = open(seeded())
        session.submit(LocalDesignFixtures.insert("first", baseRevision = 0))
        // What the other tab wrote: the record as it stands in storage after its own edit.
        val otherTab = open(assertNotNull(store.read(LocalDesignFixtures.DESIGN_ID)))
        otherTab.submit(
          LocalDesignFixtures.insert("theirs", baseRevision = otherTab.document.revision),
        )
        val theirs = assertNotNull(store.storedText(LocalDesignFixtures.DESIGN_ID))

        session.markChangedElsewhere()
        val result =
          session.submit(
            LocalDesignFixtures.insert("second", baseRevision = session.document.revision),
          )

        assertIs<CommandOutcome.Accepted>(result.outcome)
        assertEquals(
          LocalPersistence.Refused(LocalDesignSession.CHANGED_ELSEWHERE),
          result.persistence,
        )
        assertTrue("second" in session.document.nodes, "the edit is still applied in this tab")
        assertEquals(
          theirs,
          store.storedText(LocalDesignFixtures.DESIGN_ID),
          "the other tab's record",
        )
      }

      test("an accepted edit is written, and a reload replays it") {
        val session = open(seeded())

        val result = session.submit(LocalDesignFixtures.insert("first", baseRevision = 0))

        assertIs<CommandOutcome.Accepted>(result.outcome)
        assertEquals(LocalPersistence.Stored, result.persistence)
        assertEquals(1, result.sequence)
        assertTrue("first" in session.document.nodes)

        val reloaded = open(assertNotNull(store.read(LocalDesignFixtures.DESIGN_ID)))

        assertTrue("first" in reloaded.document.nodes)
        assertEquals(session.document.revision, reloaded.document.revision)
        assertEquals(1, reloaded.sequence)
        assertEquals(emptyList(), reloaded.replayRefusals)
      }

      test("the undo stack is part of what a reload keeps") {
        val session = open(seeded())
        session.submit(LocalDesignFixtures.insert("first", baseRevision = 0))

        // Undo needs the command in the reducer's history, which only replaying the log provides.
        val reloaded = open(assertNotNull(store.read(LocalDesignFixtures.DESIGN_ID)))
        val undo =
          reloaded.submit(
            LocalSubmissionRecordV1.Undo(
              UndoCommand(
                designId = LocalDesignFixtures.DESIGN_ID,
                operationId = "undo-1",
                actorId = "tester",
                clientId = "test-client",
                baseRevision = reloaded.document.revision,
                targetOperationId = "op-first",
              ),
            ),
          )

        assertIs<CommandOutcome.Accepted>(undo.outcome)
        assertTrue("first" !in reloaded.document.nodes)
        assertTrue(
          "first" !in open(assertNotNull(store.read(LocalDesignFixtures.DESIGN_ID))).document.nodes,
        )
      }

      test("a rejected edit changes nothing durable") {
        val session = open(seeded())
        session.submit(LocalDesignFixtures.insert("first", baseRevision = 0))
        val before = store.read(LocalDesignFixtures.DESIGN_ID)

        // A delete of a node nothing has. Stale inserts and property writes converge on purpose —
        // see
        // the reducer — so a refusal has to be asked for by naming something that does not exist.
        val refused =
          session.submit(LocalDesignFixtures.deleteMissing("op-missing", baseRevision = 1))

        assertIs<CommandOutcome.Rejected>(refused.outcome)
        assertEquals(before, store.read(LocalDesignFixtures.DESIGN_ID))
      }

      test("a log past its budget is compacted onto the document it produced") {
        // Small enough that the second edit crosses it, which is the whole of what a real quota
        // does
        // more slowly.
        val session = open(seeded(), thresholdBytes = 1)

        val first = session.submit(LocalDesignFixtures.insert("first", baseRevision = 0))

        assertIs<LocalPersistence.Compacted>(first.persistence)
        val stored = assertNotNull(store.read(LocalDesignFixtures.DESIGN_ID))
        assertEquals(emptyList(), stored.log)
        // The design itself is intact, and the durable sequence did not rewind — a client that had
        // already seen sequence 1 must not be handed a snapshot claiming 0.
        assertTrue("first" in stored.seed.nodes)
        assertEquals(1, stored.seedSequence)
        assertEquals(1, open(stored).sequence)
        // Compaction drops history, not identity: the design keeps the time it was created (0
        // here),
        // rather than reading as created at the moment its log was cut.
        assertEquals(0L, stored.createdAtEpochMillis)
        assertEquals(1_700_000_000_000, stored.updatedAtEpochMillis)
      }

      test("a browser with no room keeps the edit on screen and says the design is not stored") {
        val full = InMemoryLocalDesignStorage(quotaBytes = 1)
        val session =
          LocalDesignSession.open(record = seeded(), store = LocalDesignStore(full), clock = { 0 })

        val result = session.submit(LocalDesignFixtures.insert("first", baseRevision = 0))

        assertIs<CommandOutcome.Accepted>(result.outcome)
        assertIs<LocalPersistence.Refused>(result.persistence)
        assertTrue("first" in session.document.nodes)
      }

      test("a rename the browser refuses is rolled back, so a later edit cannot store it") {
        val original = LocalDesignFixtures.document().title
        val full = InMemoryLocalDesignStorage(quotaBytes = 1)
        val refusedStore = LocalDesignStore(full)
        val session =
          LocalDesignSession.open(record = seeded(), store = refusedStore, clock = { 0 })

        assertIs<LocalPersistence.Refused>(session.rename("Never stored"))
        assertEquals(original, session.document.title)
        assertEquals(original, session.protocolDocument.title)

        // Another tab owns it now: refused the same way, and rolled back the same way.
        val stored = open(seeded())
        stored.markChangedElsewhere()
        assertIs<LocalPersistence.Refused>(stored.rename("Also never stored"))
        assertEquals(original, stored.document.title)
      }

      test("a stored rename survives a later edit and a reload") {
        val session = open(seeded())
        assertEquals(LocalPersistence.Stored, session.rename("Renamed"))
        session.submit(LocalDesignFixtures.insert("first", baseRevision = 0))

        val reloaded = open(assertNotNull(store.read(LocalDesignFixtures.DESIGN_ID)))
        assertEquals("Renamed", reloaded.document.title)
        assertTrue("first" in reloaded.document.nodes)
      }

      test("a log that no longer replays opens at the last revision that did") {
        val session = open(seeded())
        session.submit(LocalDesignFixtures.insert("first", baseRevision = 0))
        val stored = assertNotNull(store.read(LocalDesignFixtures.DESIGN_ID))

        // A command naming a node the design does not have: what a record edited by hand, or
        // written
        // by a builder whose reducer differed, looks like from here.
        val corrupt =
          stored.copy(
            log = stored.log + LocalDesignFixtures.deleteMissing("op-broken", baseRevision = 1),
          )

        val reopened = open(corrupt)

        assertTrue("first" in reopened.document.nodes)
        assertEquals(1, reopened.replayRefusals.size)
      }

      test("a stored undo that would be refused today still replays, with what came after it") {
        val session = open(seeded())
        session.submit(LocalDesignFixtures.insert("first", baseRevision = 0))
        session.submit(
          LocalDesignFixtures.insert("inside", baseRevision = 1).let { inside ->
            val insert = inside.command.operations.single() as DesignOperation.InsertNode
            val within = insert.copy(parent = ParentSlot("first", "content"))
            inside.copy(command = inside.command.copy(operations = listOf(within)))
          },
        )
        val undo =
          LocalSubmissionRecordV1.Undo(
            UndoCommand(
              designId = LocalDesignFixtures.DESIGN_ID,
              operationId = "undo-first",
              actorId = "tester",
              clientId = "test-client",
              baseRevision = 2,
              targetOperationId = "op-first",
            ),
          )
        val stored = assertNotNull(store.read(LocalDesignFixtures.DESIGN_ID))
        assertIs<CommandOutcome.Rejected>(session.submit(undo).outcome)

        val reopened =
          open(
            stored.copy(
              log = stored.log + undo + LocalDesignFixtures.insert("last", baseRevision = 3),
            ),
          )

        assertEquals(emptyList(), reopened.replayRefusals)
        assertEquals(setOf("root", "last"), reopened.document.nodes.keys)
      }
    }
}

private fun seeded(): LocalDesignRecordV1 =
  localDesignRecord(
    document = LocalDesignFixtures.document(),
    catalogSystemId = LocalDesignFixtures.CATALOG_SYSTEM_ID,
    sequence = 0,
    nowEpochMillis = 0,
  )
