package ee.schimke.composeai.uibuilder.service

import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.export.KobentoDocumentFormat
import ee.schimke.composeai.uibuilder.export.UiBuilderBuildFeatures
import ee.schimke.composeai.uibuilder.export.UiBuilderDocument
import ee.schimke.composeai.uibuilder.export.toDesignDocumentV1
import ee.schimke.composeai.uibuilder.protocol.*
import ee.schimke.composeai.uibuilder.protocol.RejectedOutcomeV1
import ee.schimke.composeai.uibuilder.protocol.SetComponentArgumentsMutationV1
import java.io.Closeable
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

val PersistentUiBuilderServiceTest by testSuite {
  testFixture {
    object {
      val temporaryDirectory: Path = kotlin.io.path.createTempDirectory()
    }
  }
    .closeWith { temporaryDirectory.toFile().deleteRecursively() }
    .asContextForEach {
      test("document identity excludes its storage home") {
        val document = document()

        assertEquals(
          documentHash(document),
          documentHash(
            document.copy(home = DesignHomeV1.Server("https://preview.coo.ee", document.id)),
          ),
        )
      }

      test("revision retention charges the storage home that every snapshot keeps") {
        val limits =
          UiBuilderServiceLimits(
            retainedRevisionSnapshots = 64,
            retainedRevisionBytes = 8_000,
            minimumRetainedRevisionSnapshots = 2,
          )
        val unhomed = document()
        val homed =
          unhomed.copy(home = DesignHomeV1.Repo("designs/${"nested/".repeat(2_000)}a.uid"))

        assertEquals(documentHash(unhomed), documentHash(homed), "home is not content identity")
        assertTrue(documentRetentionBytes(homed) > documentRetentionBytes(unhomed))
        assertTrue(
          limits.retainedRevisionsFor(documentRetentionBytes(unhomed)) >
            limits.minimumRetainedRevisionSnapshots,
        )
        assertEquals(
          limits.minimumRetainedRevisionSnapshots,
          limits.retainedRevisionsFor(documentRetentionBytes(homed)),
          "a large home must reduce retention to the configured floor",
        )
      }

      test("a supplied document's export carries whether it opts into placeholders") {
        val requests = mutableListOf<RevisionPinnedUiBuilderExport>()
        val service = service(exportRequests = requests)
        val source = document()
        for (allow in listOf(false, true)) {
          assertIs<UiBuilderServiceResponse.Export>(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ExportDocument(
                source,
                ExportFormatV1.COMPOSE,
                allowPlaceholders = allow,
              ),
            ),
          )
        }
        assertEquals(listOf(false, true), requests.map { it.allowPlaceholders })
        // Off unless asked: a request that says nothing refuses placeholders.
        assertEquals(
          false,
          UiBuilderServiceRequest.ExportDesign("design", null, ExportFormatV1.PNG)
            .allowPlaceholders,
        )
      }

      test(
        "supplied Compose source retains identity and revision without creating or overwriting a design",
      ) {
        val requests = mutableListOf<RevisionPinnedUiBuilderExport>()
        val service = service(exportRequests = requests)
        val source = document().copy(revision = 27)
        assertIs<UiBuilderServiceResponse.Export>(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ExportDocument(source, ExportFormatV1.COMPOSE),
          ),
        )
        assertEquals(source, requests.single().document)
        assertEquals(27, requests.single().revision)
        assertEquals(source.id, requests.single().designId)
        assertIs<UiBuilderServiceResponse.Error>(
          execute(service, owner, UiBuilderServiceRequest.GetSnapshot(source.id, null)),
        )
        // A stored design with the same ID is never read or replaced by supplied-source export.
        create(service)
        assertIs<UiBuilderServiceResponse.Export>(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ExportDocument(source, ExportFormatV1.COMPOSE),
          ),
        )
        val stored =
          assertIs<UiBuilderServiceResponse.Snapshot>(
            execute(service, owner, UiBuilderServiceRequest.GetSnapshot(source.id, null)),
          )
        assertEquals(0, stored.snapshot.state.document.revision)
        val invalid =
          source.copy(
            catalogPin = CatalogReferenceV1("missing", "candidate", "candidate", "candidate"),
          )
        assertIs<UiBuilderServiceResponse.Error>(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ExportDocument(invalid, ExportFormatV1.COMPOSE),
          ),
        )
        assertEquals(2, requests.size)
      }

      test(
        "a supplied document in a declared format exports its format and compiled rc in any build",
      ) {
        val published =
          assertIs<PublishedUiBuilderCatalog.Result.Composed>(
              PublishedUiBuilderCatalog.compose(
                checkNotNull(CatalogCutoverFixtures.text("kobento/ui-builder.json.gz")),
                null,
                ExportCapabilitiesV1.Builder().build(),
              ),
            )
            .catalog
        fun kobento(compilers: Set<String>) =
          CurrentM3UiBuilderCatalogExecutor.Builder()
            .apply {
              catalogSystemIds = setOf("kobento")
              this.published = mapOf("kobento" to published)
              exportCapabilities =
                ExportCapabilitiesV1.Builder().apply { kobentoJson = true }.build()
              documentCompilers = compilers
            }
            .build()
        val compiling = kobento(setOf(KobentoDocumentFormat.id))
        val catalog = compiling.listCatalogs().single()
        val draft =
          Json.decodeFromString(
              UiBuilderDocument.serializer(),
              checkNotNull(CatalogCutoverFixtures.text("kobento/designs/kobento-thermostat.json")),
            )
            .toDesignDocumentV1()
            .copy(catalogPin = checkNotNull(compiling.reference(catalog)))

        val requests = mutableListOf<RevisionPinnedUiBuilderExport>()
        val service = service(exportRequests = requests, catalogs = compiling)
        for (format in listOf(ExportFormatV1.KOBENTO_JSON, ExportFormatV1.RC)) {
          assertIs<UiBuilderServiceResponse.Export>(
            execute(service, owner, UiBuilderServiceRequest.ExportDocument(draft, format)),
            format.name,
          )
        }
        assertEquals(
          listOf(ExportFormatV1.KOBENTO_JSON, ExportFormatV1.RC),
          requests.map { it.format },
        )
        assertEquals(draft.id, requests.last().designId)

        // Without a compiler there is no `.rc` to supply a draft for.
        val plain = kobento(emptySet())
        val withoutCompiler = service(catalogs = plain)
        val refused =
          assertIs<UiBuilderServiceResponse.Error>(
            execute(
              withoutCompiler,
              owner,
              UiBuilderServiceRequest.ExportDocument(
                draft.copy(
                  catalogPin = checkNotNull(plain.reference(plain.listCatalogs().single())),
                ),
                ExportFormatV1.RC,
              ),
            ),
          )
        assertEquals(ServiceErrorCodeV1.BAD_REQUEST, refused.error.code)
      }

      test("disabled supplied document requests never reach an exporter") {
        if (UiBuilderBuildFeatures.remoteCompose) return@test
        val requests = mutableListOf<RevisionPinnedUiBuilderExport>()
        val service = service(exportRequests = requests)
        for (format in listOf(ExportFormatV1.PNG, ExportFormatV1.JSON, ExportFormatV1.RC)) {
          val result =
            assertIs<UiBuilderServiceResponse.Error>(
              execute(service, owner, UiBuilderServiceRequest.ExportDocument(document(), format)),
            )
          assertEquals(ServiceErrorCodeV1.BAD_REQUEST, result.error.code)
          assertContains(result.error.message, "disabled in this build")
        }
        assertTrue(requests.isEmpty())
      }

      test("detached component bodies persist once while several instances reference them") {
        val storage = PersistentUiBuilderServiceMemoryStorage()
        val placed =
          document()
            .copy(
              roots = listOf("root"),
              nodes =
                mapOf(
                  "root" to
                    textNode("root").copy(slots = mapOf("content" to listOf("first", "second"))),
                  "first" to
                    DesignNodeV1(
                      "first",
                      DESIGN_COMPONENT_INSTANCE_COMPONENT_ID,
                      component = DesignComponentInstanceV1("cell"),
                    ),
                  "second" to
                    DesignNodeV1(
                      "second",
                      DESIGN_COMPONENT_INSTANCE_COMPONENT_ID,
                      component = DesignComponentInstanceV1("cell"),
                    ),
                  "body" to textNode("body"),
                ),
              components = mapOf("cell" to DesignComponentV1("Cell", "body")),
            )
        assertIs<UiBuilderServiceResponse.Snapshot>(
          execute(service(storage), owner, UiBuilderServiceRequest.CreateDesign(placed)),
        )
        val restored = currentDocument(service(storage))
        assertEquals(
          placed,
          restored.copy(createdAtEpochMillis = null, updatedAtEpochMillis = null),
        )
        val cyclic =
          placed.copy(
            nodes = placed.nodes + ("body" to placed.nodes.getValue("first").copy(id = "body")),
          )
        assertIs<UiBuilderServiceResponse.Error>(
          execute(service(), owner, UiBuilderServiceRequest.CreateDesign(cyclic)),
        )
        val orphan = placed.copy(components = emptyMap())
        assertIs<UiBuilderServiceResponse.Error>(
          execute(service(), owner, UiBuilderServiceRequest.CreateDesign(orphan)),
        )
      }

      test("a design says what an actor may do to it, and says nothing to a stranger") {
        val service = service()
        create(service)
        val viewer = AuthenticatedUiBuilderActor("github:viewer")
        val stranger = AuthenticatedUiBuilderActor("github:stranger")

        // The owner holds everything, reported as actions rather than as a role: a caller asking
        // "may
        // I write" should not have to re-derive what OWNER permits.
        assertEquals(
          DesignAccessActionV1.entries,
          assertIs<UiBuilderServiceResponse.DesignActions>(
              execute(service, owner, UiBuilderServiceRequest.GetDesignActions("design")),
            )
            .actions,
        )

        execute(
          service,
          owner,
          UiBuilderServiceRequest.UpdateDesignAccess(
            "design",
            0,
            listOf(
              GrantActorAccessMutationV1(
                viewer.actorId,
                DesignAccessRoleV1.VIEWER,
                listOf(DesignAccessActionV1.READ, DesignAccessActionV1.EXPORT),
              ),
            ),
          ),
        )

        // A viewer learns its own reach — which is the point: before this, a grantee could only
        // find
        // out by attempting the write, and `GetDesignAccess` is owner-only because it names
        // everybody.
        assertEquals(
          listOf(DesignAccessActionV1.READ, DesignAccessActionV1.EXPORT),
          assertIs<UiBuilderServiceResponse.DesignActions>(
              execute(service, viewer, UiBuilderServiceRequest.GetDesignActions("design")),
            )
            .actions,
        )

        // And an actor with no access is told what a caller asking about a design that is not here
        // is
        // told, so this cannot be used to confirm an id exists.
        assertEquals(
          ServiceErrorCodeV1.NOT_FOUND,
          error(execute(service, stranger, UiBuilderServiceRequest.GetDesignActions("design")))
            .code,
        )
        assertEquals(
          ServiceErrorCodeV1.NOT_FOUND,
          error(execute(service, owner, UiBuilderServiceRequest.GetDesignActions("no-such"))).code,
        )

        // A delegate is answered with its principal's reach, less what stays with the owner's own
        // credential: sharing always, and deleting unless the principal opted in.
        assertEquals(
          listOf(
            DesignAccessActionV1.READ,
            DesignAccessActionV1.WRITE,
            DesignAccessActionV1.EXPORT,
          ),
          assertIs<UiBuilderServiceResponse.DesignActions>(
              execute(
                service,
                AuthenticatedUiBuilderActor("agent:abc123", onBehalfOfActorId = owner.actorId),
                UiBuilderServiceRequest.GetDesignActions("design"),
              ),
            )
            .actions,
        )
      }

      test("a public design opens for anyone, read-only, and is listed only to its own people") {
        val service = service()
        create(service)
        val stranger = AuthenticatedUiBuilderActor("anonymous")

        assertEquals(
          ServiceErrorCodeV1.FORBIDDEN,
          error(execute(service, stranger, UiBuilderServiceRequest.OpenDesign("design"))).code,
          "private is still the default",
        )

        // Anyone may be let in to look — never to change.
        assertEquals(
          ServiceErrorCodeV1.BAD_REQUEST,
          error(
              execute(
                service,
                owner,
                UiBuilderServiceRequest.UpdateDesignAccess(
                  "design",
                  0,
                  listOf(
                    GrantActorAccessMutationV1(
                      UiBuilderPublicAccess.ANYONE_ACTOR_ID,
                      DesignAccessRoleV1.EDITOR,
                      DesignAccessActionV1.entries,
                    ),
                  ),
                ),
              ),
            )
            .code,
        )
        assertIs<UiBuilderServiceResponse.DesignAccess>(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.UpdateDesignAccess(
              "design",
              0,
              listOf(
                GrantActorAccessMutationV1(
                  UiBuilderPublicAccess.ANYONE_ACTOR_ID,
                  DesignAccessRoleV1.VIEWER,
                  UiBuilderPublicAccess.PUBLIC_ACTIONS,
                ),
              ),
            ),
          ),
        )

        assertIs<UiBuilderServiceResponse.Snapshot>(
          execute(service, stranger, UiBuilderServiceRequest.OpenDesign("design")),
        )
        assertEquals(
          UiBuilderPublicAccess.PUBLIC_ACTIONS,
          assertIs<UiBuilderServiceResponse.DesignActions>(
              execute(service, stranger, UiBuilderServiceRequest.GetDesignActions("design")),
            )
            .actions,
        )
        assertEquals(
          ServiceErrorCodeV1.FORBIDDEN,
          error(
              execute(
                service,
                stranger,
                UiBuilderServiceRequest.ApplyOperation(
                  batch("public-write", 0, InsertNodeMutationV1(textNode("t"), NodeLocationV1())),
                ),
              ),
            )
            .code,
        )
        // Readable by everyone is not "mine": a stranger's list stays empty, the owner's does not.
        assertTrue(
          assertIs<UiBuilderServiceResponse.Designs>(
              execute(service, stranger, UiBuilderServiceRequest.ListDesigns(null, 10)),
            )
            .designs
            .isEmpty(),
        )
        assertEquals(
          listOf("design"),
          assertIs<UiBuilderServiceResponse.Designs>(
              execute(service, owner, UiBuilderServiceRequest.ListDesigns(null, 10)),
            )
            .designs
            .map { it.designId },
        )
      }

      test("a retained revision is listed and restored forward as a new revision") {
        val service = service()
        create(service)
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("add-first", 0, InsertNodeMutationV1(textNode("first"), NodeLocationV1())),
            ),
          ),
        )
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "edit-first",
                1,
                SetPropertyMutationV1("first", "text", StringValueV1("second")),
              ),
            ),
          ),
        )
        val listed =
          assertIs<UiBuilderServiceResponse.Revisions>(
            execute(service, owner, UiBuilderServiceRequest.ListRevisions("design")),
          )
        assertEquals(2, listed.currentRevision)
        assertEquals(listOf(2L, 1L, 0L), listed.revisions.map { it.revision })
        assertEquals(owner.actorId, listed.revisions.first().actorId)

        // Somebody the design was never shared with sees no history of it.
        assertEquals(
          ServiceErrorCodeV1.FORBIDDEN,
          error(execute(service, outsider, UiBuilderServiceRequest.ListRevisions("design"))).code,
        )

        // Stale base: refused rather than silently discarding the newer edit.
        assertEquals(
          RejectionCodeV1.REVISION_MISMATCH,
          rejected(
              execute(
                service,
                owner,
                UiBuilderServiceRequest.RestoreRevision(
                  "design",
                  1,
                  baseRevision = 1,
                  "restore-stale",
                ),
              ),
            )
            .code,
        )
        val restored =
          accepted(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.RestoreRevision("design", 1, baseRevision = 2, "restore-1"),
            ),
          )
        assertEquals(3, restored.committedRevision)
        // A retry whose first answer was lost replays that answer rather than being refused.
        val replayed =
          accepted(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.RestoreRevision("design", 1, baseRevision = 2, "restore-1"),
            ),
          )
        assertTrue(replayed.idempotentReplay)
        assertEquals(3, replayed.committedRevision)
        // The same id for a different revision, or for an ordinary edit, is a reused id — never a
        // replay that reports a restore nobody made.
        assertEquals(
          RejectionCodeV1.OPERATION_ID_REUSED,
          rejected(
              execute(
                service,
                owner,
                UiBuilderServiceRequest.RestoreRevision("design", 0, baseRevision = 3, "restore-1"),
              ),
            )
            .code,
        )
        assertEquals(
          RejectionCodeV1.OPERATION_ID_REUSED,
          rejected(
              execute(
                service,
                owner,
                UiBuilderServiceRequest.RestoreRevision(
                  "design",
                  1,
                  baseRevision = 3,
                  "edit-first",
                ),
              ),
            )
            .code,
        )
        // A collaborator who may read but not write is refused, never told the restore succeeded.
        grant(service, owner, viewer, 0, listOf(DesignAccessActionV1.READ))
        assertEquals(
          ServiceErrorCodeV1.FORBIDDEN,
          error(
              execute(
                service,
                viewer,
                UiBuilderServiceRequest.RestoreRevision("design", 1, baseRevision = 3, "restore-1"),
              ),
            )
            .code,
        )
        // And somebody who may not even read is answered as for a design that is not there, rather
        // than told a restore succeeded.
        assertEquals(
          ServiceErrorCodeV1.NOT_FOUND,
          error(
              execute(
                service,
                outsider,
                UiBuilderServiceRequest.RestoreRevision("design", 1, baseRevision = 3, "restore-1"),
              ),
            )
            .code,
        )
        val document = currentDocument(service)
        assertEquals(3, document.revision)
        assertTrue("first" in document.nodes)
        assertNull(document.nodes.getValue("first").properties["text"], "the later edit is undone")

        // Forward, never a rewind: restoring the newest revision again brings the edit back.
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.RestoreRevision("design", 2, baseRevision = 3, "restore-2"),
          ),
        )
        assertEquals(
          StringValueV1("second"),
          currentDocument(service).nodes.getValue("first").properties["text"],
        )

        // An editor keeps working on a restored design.
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("after-restore", 4, DeleteNodeMutationV1("first")),
            ),
          ),
        )
      }

      test("moving a design home is revision pinned idempotent retained and broadcast") {
        val storage = PersistentUiBuilderServiceMemoryStorage()
        val clock = PersistentUiBuilderServiceMutableClock(1_000)
        val service = service(storage = storage, clock = clock)
        val serverHome = DesignHomeV1.Server("https://preview.coo.ee", "design")
        val repoHome = DesignHomeV1.Repo("designs/design.uid")
        assertIs<UiBuilderServiceResponse.Snapshot>(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.CreateDesign(document().copy(home = serverHome)),
          ),
        )
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "insert-before-move",
                0,
                InsertNodeMutationV1(textNode("temporary"), NodeLocationV1()),
              ),
            ),
          ),
        )
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("delete-before-move", 1, DeleteNodeMutationV1("temporary")),
            ),
          ),
        )
        val updates = mutableListOf<UiBuilderServiceUpdate>()
        val subscription =
          service.subscribe(UiBuilderSubscriptionCall(owner, "design", 0), updates::add)
        clock.nowMillis = 2_000

        val request =
          UiBuilderServiceRequest.MoveDesignHome(
            designId = "design",
            sourceHome = serverHome,
            targetHome = repoHome,
            baseRevision = 2,
            operationId = "move-home",
          )
        val moved = accepted(execute(service, owner, request))
        assertEquals(3, moved.committedRevision)
        assertEquals(3, moved.sequence)
        assertFalse(moved.idempotentReplay)
        val current = currentDocument(service)
        assertEquals(repoHome, current.home)
        assertEquals(1_000, current.createdAtEpochMillis)
        assertEquals(2_000, current.updatedAtEpochMillis)
        val pushed = assertIs<UiBuilderServiceUpdate.Snapshot>(updates.last()).snapshot
        assertEquals(repoHome, pushed.state.document.home)
        assertNull(pushed.access, "one broadcast must not leak the owner's access list to viewers")

        // A home change has no v1 CommittedOperation representation. A client disconnected just
        // before it must receive the authoritative snapshot instead of an empty delta that leaves
        // its
        // cursor and home stranded at sequence 2.
        val caughtUp = mutableListOf<UiBuilderServiceUpdate>()
        val catchUpSubscription =
          service.subscribe(UiBuilderSubscriptionCall(owner, "design", 2), caughtUp::add)
        val catchUp = assertIs<UiBuilderServiceUpdate.Snapshot>(caughtUp.single()).snapshot
        assertEquals(3, catchUp.state.lastSequence)
        assertEquals(repoHome, catchUp.state.document.home)
        catchUpSubscription.close()

        val replay = accepted(execute(service, owner, request))
        assertTrue(replay.idempotentReplay)
        assertEquals(3, replay.committedRevision)
        assertEquals(
          RejectionCodeV1.OPERATION_ID_REUSED,
          rejected(
              execute(
                service,
                owner,
                request.copy(targetHome = DesignHomeV1.Repo("designs/other.uid")),
              ),
            )
            .code,
        )
        assertEquals(
          RejectionCodeV1.REVISION_MISMATCH,
          rejected(
              execute(
                service,
                owner,
                UiBuilderServiceRequest.MoveDesignHome(
                  "design",
                  repoHome,
                  serverHome,
                  baseRevision = 2,
                  operationId = "stale-move",
                ),
              ),
            )
            .code,
        )
        assertContains(
          rejected(
              execute(
                service,
                owner,
                UiBuilderServiceRequest.MoveDesignHome(
                  "design",
                  serverHome,
                  DesignHomeV1.Server("https://other.example", "other-design"),
                  baseRevision = 3,
                  operationId = "wrong-source-home",
                ),
              ),
            )
            .message,
          "source home",
        )
        assertEquals(
          ServiceErrorCodeV1.FORBIDDEN,
          error(
              execute(
                service,
                outsider,
                UiBuilderServiceRequest.MoveDesignHome(
                  "design",
                  repoHome,
                  serverHome,
                  baseRevision = 3,
                  operationId = "outsider-move",
                ),
              ),
            )
            .code,
        )
        assertEquals(
          serverHome,
          snapshot(execute(service, owner, UiBuilderServiceRequest.GetSnapshot("design", 0)))
            .state
            .document
            .home,
        )
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              UiBuilderSubmission.Undo(
                "design",
                "undo-delete-after-move",
                "browser",
                3,
                "delete-before-move",
              ),
            ),
          ),
        )
        assertTrue("temporary" in currentDocument(service).nodes)

        // Moving home is provenance-only, so it must also retain the allocated structural position
        // keys used to prove that an earlier insert can still be compensated safely.
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              UiBuilderSubmission.Undo(
                "design",
                "undo-insert-after-home-move",
                "browser",
                4,
                "insert-before-move",
              ),
            ),
          ),
        )
        assertFalse("temporary" in currentDocument(service).nodes)
        subscription.close()

        val restarted = service(storage = storage, clock = clock)
        assertEquals(repoHome, currentDocument(restarted).home)
        assertTrue(accepted(execute(restarted, owner, request)).idempotentReplay)
        accepted(
          execute(
            restarted,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "edit-after-move",
                5,
                InsertNodeMutationV1(textNode("after-restart"), NodeLocationV1()),
              ),
            ),
          ),
        )
      }

      test("a rate limited home move can retry the same operation id after refill") {
        val clock = PersistentUiBuilderServiceMutableClock(1_000)
        val service =
          service(
            clock = clock,
            limits =
              UiBuilderServiceLimits(
                mutationBurstCapacity = 1,
                mutationRefillAmount = 1,
                mutationRefillIntervalMillis = 1_000,
              ),
          )
        val serverHome = DesignHomeV1.Server("https://preview.coo.ee", "design")
        val repoHome = DesignHomeV1.Repo("designs/design.uid")
        assertIs<UiBuilderServiceResponse.Snapshot>(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.CreateDesign(document().copy(home = serverHome)),
          ),
        )
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.MoveDesignHome(
              "design",
              serverHome,
              repoHome,
              baseRevision = 0,
              operationId = "consume-burst",
            ),
          ),
        )
        val retry =
          UiBuilderServiceRequest.MoveDesignHome(
            "design",
            repoHome,
            serverHome,
            baseRevision = 1,
            operationId = "retry-after-refill",
          )
        assertContains(rejected(execute(service, owner, retry)).message, "rate limit")

        clock.nowMillis += 1_000
        assertEquals(2, accepted(execute(service, owner, retry)).committedRevision)
        assertEquals(serverHome, currentDocument(service).home)
      }

      test("home moves prune undo records whose outcomes aged out") {
        val service = service(limits = UiBuilderServiceLimits(retainedOperationOutcomes = 2))
        val serverHome = DesignHomeV1.Server("https://preview.coo.ee", "design")
        val repoHome = DesignHomeV1.Repo("designs/design.uid")
        assertIs<UiBuilderServiceResponse.Snapshot>(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.CreateDesign(document().copy(home = serverHome)),
          ),
        )
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "aged-out-insert",
                0,
                InsertNodeMutationV1(textNode("temporary"), NodeLocationV1()),
              ),
            ),
          ),
        )
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "newer-edit",
                1,
                SetPropertyMutationV1("temporary", "text", StringValueV1("newer")),
              ),
            ),
          ),
        )
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.MoveDesignHome(
              "design",
              serverHome,
              repoHome,
              baseRevision = 2,
              operationId = "move-home",
            ),
          ),
        )
        // The insert outcome is outside the two-entry window, so its id is reusable. Reusing it for
        // a
        // provenance operation must not leave the old insert's undo record addressable under that
        // id.
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.MoveDesignHome(
              "design",
              repoHome,
              serverHome,
              baseRevision = 3,
              operationId = "aged-out-insert",
            ),
          ),
        )
        assertEquals(
          RejectionCodeV1.UNKNOWN_OPERATION,
          rejected(
              execute(
                service,
                owner,
                UiBuilderServiceRequest.ApplyOperation(
                  UiBuilderSubmission.Undo(
                    "design",
                    "undo-aged-out",
                    "browser",
                    4,
                    "aged-out-insert",
                  ),
                ),
              ),
            )
            .code,
        )
        assertTrue("temporary" in currentDocument(service).nodes)
      }

      test("whole document replacement preserves authority validates and survives restart") {
        val storage = PersistentUiBuilderServiceMemoryStorage()
        val clock = PersistentUiBuilderServiceMutableClock(1_000)
        val service = service(storage = storage, clock = clock)
        val home = DesignHomeV1.Server("https://preview.coo.ee", "design")
        assertIs<UiBuilderServiceResponse.Snapshot>(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.CreateDesign(document().copy(home = home)),
          ),
        )
        grant(
          service,
          owner,
          viewer,
          baseRevision = 0,
          actions = listOf(DesignAccessActionV1.READ),
        )
        val updates = mutableListOf<UiBuilderServiceUpdate>()
        val subscription =
          service.subscribe(UiBuilderSubscriptionCall(owner, "design", 0), updates::add)
        clock.nowMillis = 2_000
        val localCopy =
          document()
            .copy(
              title = "Saved temporary copy",
              revision = 41,
              roots = listOf("saved"),
              nodes = mapOf("saved" to textNode("saved")),
              createdAtEpochMillis = 17,
              updatedAtEpochMillis = 18,
              home = home,
            )
        val request =
          UiBuilderServiceRequest.ReplaceDesignDocument(
            designId = "design",
            document = localCopy,
            baseRevision = 0,
            operationId = "replace-document",
          )

        assertEquals(
          ServiceErrorCodeV1.FORBIDDEN,
          error(execute(service, viewer, request)).code,
          "read access must not authorize a replacement",
        )
        val replaced = accepted(execute(service, owner, request))
        assertEquals(1, replaced.committedRevision)
        val current = currentDocument(service)
        assertEquals("design", current.id)
        assertEquals(home, current.home)
        assertEquals("Saved temporary copy", current.title)
        assertEquals(listOf("saved"), current.roots)
        assertEquals(1, current.revision)
        assertEquals(1_000, current.createdAtEpochMillis)
        assertEquals(2_000, current.updatedAtEpochMillis)
        assertIs<UiBuilderServiceResponse.Snapshot>(
          execute(service, viewer, UiBuilderServiceRequest.OpenDesign("design")),
          "the service-owned access record survives replacement",
        )
        assertEquals(
          "Discover",
          snapshot(execute(service, owner, UiBuilderServiceRequest.GetSnapshot("design", 0)))
            .state
            .document
            .title,
        )
        assertEquals(
          RejectionCodeV1.REVISION_NOT_RETAINED,
          rejected(
              execute(
                service,
                owner,
                UiBuilderServiceRequest.ApplyOperation(
                  batch(
                    "stale-after-replacement",
                    0,
                    InsertNodeMutationV1(textNode("stale"), NodeLocationV1()),
                  ),
                ),
              ),
            )
            .code,
          "a historical document remains readable, but cannot be a mutation base after replacement",
        )
        val pushed = assertIs<UiBuilderServiceUpdate.Snapshot>(updates.last()).snapshot
        assertEquals("Saved temporary copy", pushed.state.document.title)
        assertNull(pushed.access)

        assertTrue(accepted(execute(service, owner, request)).idempotentReplay)
        assertEquals(
          RejectionCodeV1.OPERATION_ID_REUSED,
          rejected(
              execute(
                service,
                owner,
                request.copy(document = localCopy.copy(title = "Different retry")),
              ),
            )
            .code,
        )
        assertEquals(
          RejectionCodeV1.REVISION_MISMATCH,
          rejected(
              execute(
                service,
                owner,
                request.copy(operationId = "stale-replace", baseRevision = 0),
              ),
            )
            .code,
        )
        assertContains(
          rejected(
              execute(
                service,
                owner,
                request.copy(
                  operationId = "wrong-home",
                  baseRevision = 1,
                  document = localCopy.copy(home = DesignHomeV1.Repo("designs/design.uid")),
                ),
              ),
            )
            .message,
          "home",
        )
        assertContains(
          rejected(
              execute(
                service,
                owner,
                request.copy(
                  operationId = "wrong-id",
                  baseRevision = 1,
                  document = localCopy.copy(id = "other-design"),
                ),
              ),
            )
            .message,
          "id",
        )
        assertContains(
          rejected(
              execute(
                service,
                owner,
                request.copy(
                  operationId = "invalid-topology",
                  baseRevision = 1,
                  document = localCopy.copy(roots = listOf("missing"), nodes = emptyMap()),
                ),
              ),
            )
            .message,
          "missing",
        )
        subscription.close()

        val restarted = service(storage = storage, clock = clock)
        assertEquals("Saved temporary copy", currentDocument(restarted).title)
        assertTrue(accepted(execute(restarted, owner, request)).idempotentReplay)
        accepted(
          execute(
            restarted,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "edit-after-replace",
                1,
                SetPropertyMutationV1("saved", "text", StringValueV1("still editable")),
              ),
            ),
          ),
        )
      }

      test(
        "whole document replacement repairs a stored key id mismatch without creating an alias",
      ) {
        val storage = PersistentUiBuilderServiceMemoryStorage()
        create(service(storage = storage))
        val loaded = LegacyUiBuilderState.decode(assertNotNull(storage.bytes)).value
        val stored = loaded.designs.getValue("design")
        storage.bytes =
          LegacyUiBuilderState.encode(
            loaded.copy(
              designs =
                mapOf("design" to stored.copy(document = stored.document.copy(id = "wrong-id"))),
            ),
            LegacyUiBuilderState.Format.V2,
          )
        val reopened = service(storage = storage)
        assertEquals(setOf("design"), reopened.adminUnusableDesigns().keys)

        val refused =
          rejected(
            execute(
              reopened,
              owner,
              UiBuilderServiceRequest.ReplaceDesignDocument(
                designId = "design",
                document = stored.document.copy(id = "wrong-id"),
                baseRevision = 0,
                operationId = "refused-repair",
              ),
            ),
          )
        assertContains(refused.message, "requested design")
        assertEquals(
          setOf("design"),
          LegacyUiBuilderState.decode(assertNotNull(storage.bytes)).value.designs.keys,
          "a rejection must be recorded under the requested map key, not the corrupt document id",
        )
        assertEquals(setOf("design"), reopened.adminUnusableDesigns().keys)

        accepted(
          execute(
            reopened,
            owner,
            UiBuilderServiceRequest.ReplaceDesignDocument(
              designId = "design",
              document = stored.document.copy(id = "design", title = "Repaired"),
              baseRevision = 0,
              operationId = "repair-key",
            ),
          ),
        )
        assertEquals(emptyMap(), reopened.adminUnusableDesigns())
        assertEquals("design", currentDocument(reopened).id)
        assertEquals("Repaired", currentDocument(reopened).title)
        assertEquals(
          setOf("design"),
          LegacyUiBuilderState.decode(assertNotNull(storage.bytes)).value.designs.keys,
        )
      }

      test("whole document replacement enforces serialized document quota") {
        val service =
          service(limits = UiBuilderServiceLimits(maximumSerializedDocumentBytes = 2_000))
        create(service)
        val oversized = document().copy(title = "x".repeat(4_000))
        assertContains(
          error(
              execute(
                service,
                owner,
                UiBuilderServiceRequest.ReplaceDesignDocument(
                  "design",
                  document(),
                  baseRevision = 0,
                  operationId = "",
                ),
              ),
            )
            .message,
          "operation id",
        )

        val rejection =
          rejected(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ReplaceDesignDocument(
                "design",
                oversized,
                baseRevision = 0,
                operationId = "oversized-replacement",
              ),
            ),
          )

        assertContains(rejection.message, "serialized document byte limit")
        assertEquals(0, currentDocument(service).revision)
      }

      test("whole document replacement answers to the catalog's write rules for every property") {
        val checked = mutableListOf<Pair<String, String>>()
        val catalogs =
          object : UiBuilderCatalogExecutor by PersistentUiBuilderServiceTestCatalogs {
            override fun validateWrite(
              catalog: CatalogCapabilityV1,
              document: DesignDocumentV1,
              node: DesignNodeV1,
              property: String,
            ): UiBuilderCatalogIssue? {
              checked += node.id to property
              val value = node.properties[property]
              return if (value is StringValueV1 && value.value == "refused")
                UiBuilderCatalogIssue("INVALID_PROPERTY", "text is refused", node.id, property)
              else null
            }
          }
        val service = service(catalogs = catalogs)
        create(service)
        // Shape-valid, so `validate` passes it: only the write rule can refuse this value.
        val replacement =
          document()
            .copy(
              roots = listOf("t"),
              nodes =
                mapOf(
                  "t" to textNode("t").copy(properties = mapOf("text" to StringValueV1("refused"))),
                ),
            )

        val rejection =
          rejected(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ReplaceDesignDocument(
                "design",
                replacement,
                baseRevision = 0,
                operationId = "replace-refused",
              ),
            ),
          )
        assertEquals(RejectionCodeV1.INVALID_PROPERTY, rejection.code, rejection.message)
        assertEquals("t", rejection.nodeId)
        assertEquals("text", rejection.field)
        assertEquals("text is refused", rejection.message)
        assertEquals(0, currentDocument(service).revision)
        assertTrue(currentDocument(service).nodes.isEmpty())

        checked.clear()
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ReplaceDesignDocument(
              "design",
              replacement.copy(
                roots = listOf("fine"),
                nodes =
                  mapOf(
                    "fine" to
                      textNode("fine").copy(properties = mapOf("text" to StringValueV1("fine"))),
                  ),
              ),
              baseRevision = 0,
              operationId = "replace-fine",
            ),
          ),
        )
        assertEquals(listOf("fine" to "text"), checked)
      }

      test("a whole document rejection prunes undo records whose outcomes aged out") {
        val service = service(limits = UiBuilderServiceLimits(retainedOperationOutcomes = 2))
        create(service)
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "aged-out-insert",
                0,
                InsertNodeMutationV1(textNode("temporary"), NodeLocationV1()),
              ),
            ),
          ),
        )
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "newer-edit",
                1,
                SetPropertyMutationV1("temporary", "text", StringValueV1("newer")),
              ),
            ),
          ),
        )
        // A recorded whole-document rejection pushes the insert's outcome out of the two-entry
        // window;
        // its undo record must leave with it, as it would for an ordinary operation outcome.
        assertEquals(
          RejectionCodeV1.REVISION_MISMATCH,
          rejected(
              execute(
                service,
                owner,
                UiBuilderServiceRequest.ReplaceDesignDocument(
                  "design",
                  document(),
                  baseRevision = 0,
                  operationId = "stale-replace",
                ),
              ),
            )
            .code,
        )
        assertEquals(
          RejectionCodeV1.UNKNOWN_OPERATION,
          rejected(
              execute(
                service,
                owner,
                UiBuilderServiceRequest.ApplyOperation(
                  UiBuilderSubmission.Undo(
                    "design",
                    "undo-aged-out",
                    "browser",
                    2,
                    "aged-out-insert",
                  ),
                ),
              ),
            )
            .code,
        )
        assertTrue("temporary" in currentDocument(service).nodes)
      }

      test(
        "a stale whole document request spends the mutation budget and a rate limit is not recorded",
      ) {
        val clock = PersistentUiBuilderServiceMutableClock(1_000)
        val service =
          service(
            clock = clock,
            limits =
              UiBuilderServiceLimits(
                mutationBurstCapacity = 1,
                mutationRefillAmount = 1,
                mutationRefillIntervalMillis = 1_000,
              ),
          )
        create(service)
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("consume-burst", 0, InsertNodeMutationV1(textNode("t"), NodeLocationV1())),
            ),
          ),
        )
        val stale =
          UiBuilderServiceRequest.ReplaceDesignDocument(
            "design",
            document(),
            baseRevision = 0,
            operationId = "stale-replace",
          )
        // Out of budget: refused by the rate limit before the base revision is even compared, and
        // not
        // recorded, so the same operation id is answered afresh once the bucket refills.
        assertContains(rejected(execute(service, owner, stale)).message, "rate limit")

        clock.nowMillis += 1_000
        assertEquals(
          RejectionCodeV1.REVISION_MISMATCH,
          rejected(execute(service, owner, stale)).code,
        )
        // That stale rejection spent the refilled token.
        assertContains(
          rejected(
              execute(
                service,
                owner,
                UiBuilderServiceRequest.ReplaceDesignDocument(
                  "design",
                  currentDocument(service),
                  baseRevision = 1,
                  operationId = "current-replace",
                ),
              ),
            )
            .message,
          "rate limit",
        )
      }

      test("an agent acting for a person reaches the designs that person owns") {
        val service = service()
        create(service)
        val delegate =
          AuthenticatedUiBuilderActor("agent:abc123", onBehalfOfActorId = owner.actorId)

        assertIs<UiBuilderServiceResponse.Snapshot>(
          execute(service, delegate, UiBuilderServiceRequest.OpenDesign("design")),
          "a delegate reads what its principal owns",
        )
        accepted(
          execute(
            service,
            delegate,
            UiBuilderServiceRequest.ApplyOperation(
              batch("delegated-insert", 0, InsertNodeMutationV1(textNode("t"), NodeLocationV1())),
            ),
          ),
        )
        val delta =
          assertIs<UiBuilderServiceResponse.Delta>(
            execute(service, owner, UiBuilderServiceRequest.GetDelta("design", 0, 10)),
          )
        // The edit is attributed to the agent, not to the person it acted for: delegation decides
        // what
        // may be touched and never who touched it.
        assertEquals(
          "agent:abc123",
          (delta.delta.operations.single().submission as DesignCommandV1).actorId,
        )
        assertIs<UiBuilderServiceResponse.Error>(
          execute(
            service,
            AuthenticatedUiBuilderActor("agent:other"),
            UiBuilderServiceRequest.OpenDesign("design"),
          ),
          "an agent nobody delegated to is still refused",
        )
      }

      test("acting for the owner edits the design but never shares, transfers or deletes it") {
        val service = service()
        create(service)
        val delegate =
          AuthenticatedUiBuilderActor("github:guest", onBehalfOfActorId = owner.actorId)

        for (mutation in
          listOf(
            GrantActorAccessMutationV1(
              delegate.actorId,
              DesignAccessRoleV1.EDITOR,
              DesignAccessActionV1.entries,
            ),
            TransferDesignOwnershipMutationV1(delegate.actorId),
          )) {
          assertEquals(
            ServiceErrorCodeV1.FORBIDDEN,
            error(
                execute(
                  service,
                  delegate,
                  UiBuilderServiceRequest.UpdateDesignAccess("design", 0, listOf(mutation)),
                ),
              )
              .code,
          )
        }
        assertEquals(
          ServiceErrorCodeV1.FORBIDDEN,
          error(execute(service, delegate, UiBuilderServiceRequest.DeleteDesign("design"))).code,
        )

        val row =
          assertIs<UiBuilderServiceResponse.Designs>(
              execute(service, delegate, UiBuilderServiceRequest.ListDesigns(null, 10)),
            )
            .designs
            .single()
        assertEquals(DesignAccessRoleV1.EDITOR, row.requesterAccess.role)
        assertEquals(delegate.actorId, row.requesterAccess.actorId)
        assertEquals(
          listOf(
            DesignAccessActionV1.READ,
            DesignAccessActionV1.WRITE,
            DesignAccessActionV1.EXPORT,
          ),
          row.requesterAccess.allowedActions,
          "the listing offers no action the service would refuse",
        )
        assertEquals(
          row.requesterAccess.allowedActions,
          assertIs<UiBuilderServiceResponse.DesignActions>(
              execute(service, delegate, UiBuilderServiceRequest.GetDesignActions("design")),
            )
            .actions,
        )
        assertIs<UiBuilderServiceResponse.Snapshot>(
          execute(service, delegate, UiBuilderServiceRequest.OpenDesign("design")),
        )
        assertEquals(
          owner.actorId,
          assertIs<UiBuilderServiceResponse.DesignAccess>(
              execute(service, owner, UiBuilderServiceRequest.GetDesignAccess("design")),
            )
            .access
            .ownerActorId,
          "ownership did not move",
        )
      }

      test(
        "a delegate allowed to delete for its principal trashes any of the principal's designs",
      ) {
        val service = service()
        create(service)
        val delegate =
          AuthenticatedUiBuilderActor(
            "agent:abc",
            onBehalfOfActorId = owner.actorId,
            mayDeleteForPrincipal = true,
          )

        val row =
          assertIs<UiBuilderServiceResponse.Designs>(
              execute(service, delegate, UiBuilderServiceRequest.ListDesigns(null, 10)),
            )
            .designs
            .single()
        assertEquals(
          listOf(
            DesignAccessActionV1.READ,
            DesignAccessActionV1.WRITE,
            DesignAccessActionV1.EXPORT,
            DesignAccessActionV1.DELETE,
          ),
          row.requesterAccess.allowedActions,
        )
        // Deleting is all it gains: sharing stays with the owner's own credential.
        assertEquals(
          ServiceErrorCodeV1.FORBIDDEN,
          error(
              execute(
                service,
                delegate,
                UiBuilderServiceRequest.UpdateDesignAccess(
                  "design",
                  0,
                  listOf(TransferDesignOwnershipMutationV1(delegate.actorId)),
                ),
              ),
            )
            .code,
        )
        // The opt-in is the principal's, so it reaches nobody else's designs.
        assertEquals(
          ServiceErrorCodeV1.FORBIDDEN,
          error(
              execute(
                service,
                AuthenticatedUiBuilderActor(
                  "agent:abc",
                  onBehalfOfActorId = "someone-else",
                  mayDeleteForPrincipal = true,
                ),
                UiBuilderServiceRequest.DeleteDesign("design"),
              ),
            )
            .code,
        )
        // And without a principal it means nothing.
        assertEquals(
          ServiceErrorCodeV1.FORBIDDEN,
          error(
              execute(
                service,
                AuthenticatedUiBuilderActor("agent:abc", mayDeleteForPrincipal = true),
                UiBuilderServiceRequest.DeleteDesign("design"),
              ),
            )
            .code,
        )

        assertEquals(
          UiBuilderServiceResponse.DesignDeleted("design", RESTORABLE_UNTIL),
          execute(service, delegate, UiBuilderServiceRequest.DeleteDesign("design")),
        )
        assertIs<UiBuilderServiceResponse.DesignRestored>(
          execute(service, owner, UiBuilderServiceRequest.RestoreDesign("design")),
          "the owner can still bring it back from the trash",
        )
      }

      test("a design an agent creates for a person is owned by that person") {
        val service = service()
        val delegate =
          AuthenticatedUiBuilderActor("agent:abc123", onBehalfOfActorId = owner.actorId)
        assertIs<UiBuilderServiceResponse.Snapshot>(
          execute(service, delegate, UiBuilderServiceRequest.CreateDesign(document())),
        )

        val access =
          assertIs<UiBuilderServiceResponse.DesignAccess>(
            execute(service, owner, UiBuilderServiceRequest.GetDesignAccess("design")),
            "the approver owns it, so the approver may manage it",
          )
        assertEquals(owner.actorId, access.access.ownerActorId)
        assertIs<UiBuilderServiceResponse.Snapshot>(
          execute(service, owner, UiBuilderServiceRequest.OpenDesign("design")),
          "the person who approved the grant can open what the agent made — the whole point",
        )
        // The delegate keeps editing through its principal for as long as the grant lives, but
        // managing access stays with the owner's own credential.
        assertIs<UiBuilderServiceResponse.Snapshot>(
          execute(service, delegate, UiBuilderServiceRequest.OpenDesign("design")),
        )
        assertEquals(
          ServiceErrorCodeV1.FORBIDDEN,
          error(execute(service, delegate, UiBuilderServiceRequest.GetDesignAccess("design"))).code,
        )
        assertIs<UiBuilderServiceResponse.Error>(
          execute(service, outsider, UiBuilderServiceRequest.OpenDesign("design")),
        )
      }

      test("a delegate is listed under its own id with the access its principal has") {
        val service = service()
        create(service)
        grant(service, owner, viewer, 0, listOf(DesignAccessActionV1.READ))
        val delegate =
          AuthenticatedUiBuilderActor("agent:abc123", onBehalfOfActorId = viewer.actorId)

        val listed =
          assertIs<UiBuilderServiceResponse.Designs>(
            execute(service, delegate, UiBuilderServiceRequest.ListDesigns(null, 10)),
          )
        val row = listed.designs.single()
        assertEquals(owner.actorId, row.ownerActorId)
        assertEquals(
          "agent:abc123",
          row.requesterAccess.actorId,
          "the caller is told about its own id",
        )
        assertContentEquals(listOf(DesignAccessActionV1.READ), row.requesterAccess.allowedActions)
        assertIs<UiBuilderServiceResponse.Error>(
          execute(
            service,
            delegate,
            UiBuilderServiceRequest.ApplyOperation(
              batch("no-write", 0, InsertNodeMutationV1(textNode("t"), NodeLocationV1())),
            ),
          ),
          "a delegate gets no more than its principal was granted",
        )
      }

      test("typed render environment updates are document level atomic and compensatable") {
        val clock = PersistentUiBuilderServiceMutableClock(1_000)
        val storage = PersistentUiBuilderServiceMemoryStorage()
        var service = service(storage = storage, clock = clock)
        create(service)
        val original = currentDocument(service)

        clock.nowMillis = 2_000
        val accepted =
          accepted(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch(
                  "render-environment",
                  0,
                  UpdateEnvironmentMutationV1(
                    listOf(
                      SetWidthDpEnvironmentChangeV1(412),
                      SetHeightDpEnvironmentChangeV1(915),
                      SetDensityEnvironmentChangeV1(3.0),
                      SetThemeEnvironmentChangeV1(ThemeV1.DARK),
                      SetLocaleEnvironmentChangeV1("ar-EG"),
                      SetFontScaleEnvironmentChangeV1(1.4),
                      SetLayoutDirectionEnvironmentChangeV1(LayoutDirectionV1.RTL),
                    ),
                  ),
                ),
              ),
            ),
          )
        assertEquals(2_000L, accepted.documentUpdatedAtEpochMillis)
        val committed = currentDocument(service)
        assertEquals(412, committed.environment.widthDp)
        assertEquals(915, committed.environment.heightDp)
        assertEquals(3.0, committed.environment.density)
        assertEquals(ThemeV1.DARK, committed.environment.theme)
        assertEquals("ar-EG", committed.environment.locale)
        assertEquals(1.4, committed.environment.fontScale)
        assertEquals(LayoutDirectionV1.RTL, committed.environment.layoutDirection)
        assertEquals(original.nodes, committed.nodes, "environment values must not leak into nodes")

        service = service(storage = storage, clock = clock)
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              UiBuilderSubmission.Undo(
                "design",
                "undo-render-environment",
                "browser",
                1,
                "render-environment",
              ),
            ),
          ),
        )
        assertEquals(original.environment, currentDocument(service).environment)
      }

      test("a theme typeface is set, reset and undone like any other environment field") {
        val storage = PersistentUiBuilderServiceMemoryStorage()
        val service = service(storage = storage)
        create(service)
        val original = currentDocument(service)
        assertNull(original.environment.typeface, "a new document names no face")

        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "set-typeface",
                0,
                UpdateEnvironmentMutationV1(
                  listOf(SetTypefaceEnvironmentChangeV1("Space Grotesk")),
                ),
              ),
            ),
          ),
        )
        assertEquals("Space Grotesk", currentDocument(service).environment.typeface)

        // Reset is the way back to the default face, and it has to reach null rather than "".
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "reset-typeface",
                1,
                UpdateEnvironmentMutationV1(listOf(ResetTypefaceEnvironmentChangeV1)),
              ),
            ),
          ),
        )
        assertNull(currentDocument(service).environment.typeface)
      }

      test("a modifier chain is written whole, undone and redone") {
        val service = service()
        create(service)
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("insert", 0, InsertNodeMutationV1(textNode("node"), NodeLocationV1())),
            ),
          ),
        )
        assertEquals(emptyList<DesignModifierV1>(), currentNode(service, "node").modifiers)

        val padded =
          listOf(
            PaddingModifierV1(
              JsonPrimitive(16),
              JsonPrimitive(16),
              JsonPrimitive(16),
              JsonPrimitive(16),
            ),
            FillMaxWidthModifierV1,
          )
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("pad", 1, SetModifiersMutationV1("node", padded)),
            ),
          ),
        )
        // Order is the contract: padding then fill is a different layout from fill then padding.
        assertEquals(padded, currentNode(service, "node").modifiers)

        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              UiBuilderSubmission.Undo("design", "undo-pad", "browser", 2, "pad"),
            ),
          ),
        )
        assertEquals(emptyList<DesignModifierV1>(), currentNode(service, "node").modifiers)

        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              UiBuilderSubmission.Redo("design", "redo-pad", "browser", 3, "undo-pad"),
            ),
          ),
        )
        assertEquals(padded, currentNode(service, "node").modifiers)

        // An empty list is a value — "this node has no modifiers any more" — not an absence.
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("clear", 4, SetModifiersMutationV1("node", emptyList())),
            ),
          ),
        )
        assertEquals(emptyList<DesignModifierV1>(), currentNode(service, "node").modifiers)
      }

      test("a chain written on an unknown node is refused, and a stale chain write conflicts") {
        val service = service()
        create(service)
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("insert", 0, InsertNodeMutationV1(textNode("node"), NodeLocationV1())),
            ),
          ),
        )

        val unknown =
          rejected(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch(
                  "missing",
                  1,
                  SetModifiersMutationV1("absent", listOf(FillMaxSizeModifierV1)),
                ),
              ),
            ),
          )
        assertEquals(RejectionCodeV1.UNKNOWN_NODE, unknown.code)

        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("first", 1, SetModifiersMutationV1("node", listOf(FillMaxWidthModifierV1))),
            ),
          ),
        )
        // Written from a base revision that predates the first write: accepted, because the chain
        // is a
        // value and the last writer wins, but the other actor is told their read was stale.
        val stale =
          accepted(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch("second", 1, SetModifiersMutationV1("node", listOf(FillMaxSizeModifierV1))),
              ),
            ),
          )
        val conflict = stale.conflicts.single()
        assertEquals(ConflictCodeV1.STALE_PROPERTY_WRITE, conflict.code)
        assertEquals("node", conflict.nodeId)
        assertEquals("modifiers", conflict.field)
        assertEquals(listOf(FillMaxSizeModifierV1), currentNode(service, "node").modifiers)
      }

      test("a state variable is declared, redefined, removed and compensated") {
        val storage = PersistentUiBuilderServiceMemoryStorage()
        var service = service(storage = storage)
        create(service)
        assertEquals(emptyMap(), currentDocument(service).stateVariables)

        val flag =
          StateVariableV1(
            type = StateVariableTypeV1.VALUE,
            valueType = StateValueTypeV1.BOOLEAN,
            initialValue = JsonPrimitive(false),
            persistence = StatePersistenceV1.PREVIEW,
          )
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("declare", 0, SetStateVariableMutationV1("expanded", flag)),
            ),
          ),
        )
        assertEquals(mapOf("expanded" to flag), currentDocument(service).stateVariables)

        // Redefining is the same mutation: the name is the identity and the declaration is the
        // value.
        val nullableFlag = flag.copy(nullable = true)
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("redeclare", 1, SetStateVariableMutationV1("expanded", nullableFlag)),
            ),
          ),
        )
        assertEquals(nullableFlag, currentDocument(service).stateVariables.getValue("expanded"))

        // Undo puts back the declaration that was there, not the absence — the record carries both
        // sides, so the same change type compensates a redefinition and an introduction.
        service = service(storage = storage)
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              UiBuilderSubmission.Undo("design", "undo-redeclare", "browser", 2, "redeclare"),
            ),
          ),
        )
        assertEquals(flag, currentDocument(service).stateVariables.getValue("expanded"))

        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("remove", 3, RemoveStateVariableMutationV1("expanded")),
            ),
          ),
        )
        assertEquals(emptyMap(), currentDocument(service).stateVariables)

        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              UiBuilderSubmission.Undo("design", "undo-remove", "browser", 4, "remove"),
            ),
          ),
        )
        assertEquals(flag, currentDocument(service).stateVariables.getValue("expanded"))
      }

      test("a removal that would strand a reader is refused rather than applied") {
        val service = service()
        create(service)
        val text =
          StateVariableV1(
            type = StateVariableTypeV1.TEXT,
            initialValue = JsonPrimitive(""),
            persistence = StatePersistenceV1.PREVIEW,
          )
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "declare",
                0,
                SetStateVariableMutationV1("query", text),
                InsertNodeMutationV1(
                  textNode("node").copy(predicate = StateTruthyPredicateV1("query")),
                  NodeLocationV1(),
                ),
              ),
            ),
          ),
        )

        // The document would render blank rather than fail, which is the failure mode the contract
        // names on this mutation: the reference has to be gone before the declaration can be.
        val refused =
          rejected(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch("remove", 1, RemoveStateVariableMutationV1("query")),
              ),
            ),
          )
        assertEquals(RejectionCodeV1.INVALID_DOCUMENT, refused.code)
        assertEquals("node", refused.nodeId)
        assertEquals("predicate", refused.field)
        assertEquals(text, currentDocument(service).stateVariables.getValue("query"))

        // A name nothing declared is a client bug, not a no-op: there is no before to compensate
        // to.
        val absent =
          rejected(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch("remove-absent", 1, RemoveStateVariableMutationV1("nothing")),
              ),
            ),
          )
        assertEquals(RejectionCodeV1.INVALID_COMMAND, absent.code)
      }

      /**
       * A design already open gains a component: one atomic batch (body nodes, then the
       * declaration), so no export ever sees an unnamed body mid-import.
       */
      test("a component is declared over its body, redeclared, removed and undone") {
        val storage = PersistentUiBuilderServiceMemoryStorage()
        var service = service(storage = storage)
        create(service)
        val cell = DesignComponentV1(name = "ContributionCell", root = "cell")
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "declare",
                0,
                InsertNodeMutationV1(textNode("root"), NodeLocationV1()),
                // The body is an ordinary subtree placed like any other — a design has one root,
                // and
                // a component's body is not an exception to that.
                InsertNodeMutationV1(
                  textNode("cell"),
                  NodeLocationV1(ParentSlotV1("root", "content")),
                ),
                DeclareComponentMutationV1("contribution-cell", cell),
              ),
            ),
          ),
        )
        assertEquals(cell, currentDocument(service).components.getValue("contribution-cell"))

        // A redeclaration is a write over the same key — what an import of a newer version of the
        // symbol does — and the record carries both sides, so one type compensates it.
        val renamed = cell.copy(name = "ContributionTile")
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("redeclare", 1, DeclareComponentMutationV1("contribution-cell", renamed)),
            ),
          ),
        )
        assertEquals(renamed, currentDocument(service).components.getValue("contribution-cell"))

        service = service(storage = storage)
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              UiBuilderSubmission.Undo("design", "undo-redeclare", "browser", 2, "redeclare"),
            ),
          ),
        )
        assertEquals(cell, currentDocument(service).components.getValue("contribution-cell"))

        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("remove", 3, RemoveComponentMutationV1("contribution-cell")),
            ),
          ),
        )
        assertEquals(emptyMap(), currentDocument(service).components)

        // The body outlives the name, deliberately: undeclaring leaves a subtree nothing draws,
        // which
        // is what a body looks like between being written and being named.
        assertTrue("cell" in currentDocument(service).nodes)

        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              UiBuilderSubmission.Undo("design", "undo-remove", "browser", 4, "remove"),
            ),
          ),
        )
        assertEquals(cell, currentDocument(service).components.getValue("contribution-cell"))
      }

      /**
       * Making a component of an existing subtree in one batch: a placement takes its place, the
       * subtree becomes a body, the command ends with one root, and one undo restores it.
       */
      test("a subtree is made a component in one batch and undone in one step") {
        val service = service()
        create(service)
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "screen",
                0,
                InsertNodeMutationV1(textNode("root"), NodeLocationV1()),
                InsertNodeMutationV1(
                  textNode("cell"),
                  NodeLocationV1(ParentSlotV1("root", "content")),
                ),
                InsertNodeMutationV1(
                  textNode("other"),
                  NodeLocationV1(ParentSlotV1("root", "content"), afterNodeId = "cell"),
                ),
              ),
            ),
          ),
        )
        val before = currentDocument(service)
        val makeOutcome =
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "make",
                1,
                InsertNodeMutationV1(
                  DesignNodeV1(
                    id = "placed",
                    componentId = DESIGN_COMPONENT_INSTANCE_COMPONENT_ID,
                    component =
                      DesignComponentInstanceV1(
                        "cell-key",
                        mapOf("label" to StringValueV1("Cell")),
                      ),
                  ),
                  NodeLocationV1(ParentSlotV1("root", "content"), afterNodeId = "cell"),
                ),
                MoveNodeMutationV1("cell", NodeLocationV1()),
                DeclareComponentMutationV1("cell-key", DesignComponentV1("Cell", "cell")),
                // The body's text becomes the parameter the placement passes.
                SetPropertyMutationV1("cell", "text", BindingValueV1("label")),
              ),
            ),
          )
        assertIs<AcceptedOutcomeV1>(
          (makeOutcome as UiBuilderServiceResponse.OperationOutcome).outcome,
          "${makeOutcome}",
        )
        val made = currentDocument(service)
        assertEquals(listOf("root"), made.roots)
        assertEquals(
          listOf("placed", "other"),
          made.nodes.getValue("root").slots.getValue("content"),
        )
        assertEquals("cell", made.components.getValue("cell-key").root)
        assertEquals(BindingValueV1("label"), made.nodes.getValue("cell").properties["text"])

        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              UiBuilderSubmission.Undo("design", "undo-make", "browser", 2, "make"),
            ),
          ),
        )
        val undone = currentDocument(service)
        assertEquals(before.roots, undone.roots)
        assertEquals(before.nodes, undone.nodes)
        assertEquals(before.components, undone.components)
      }

      /**
       * What one placement passes changes in place: the node keeps its id — the address comments,
       * selection and reviews hold — and one undo puts the old arguments back.
       */
      test("a placement's arguments change in place and are undone in one step") {
        val service = service()
        create(service)
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "screen",
                0,
                InsertNodeMutationV1(textNode("root"), NodeLocationV1()),
                InsertNodeMutationV1(
                  textNode("cell"),
                  NodeLocationV1(ParentSlotV1("root", "content")),
                ),
                InsertNodeMutationV1(
                  DesignNodeV1(
                    id = "placed",
                    componentId = DESIGN_COMPONENT_INSTANCE_COMPONENT_ID,
                    component =
                      DesignComponentInstanceV1("cell-key", mapOf("label" to StringValueV1("Mon"))),
                  ),
                  NodeLocationV1(ParentSlotV1("root", "content"), afterNodeId = "cell"),
                ),
                MoveNodeMutationV1("cell", NodeLocationV1()),
                DeclareComponentMutationV1("cell-key", DesignComponentV1("Cell", "cell")),
                SetPropertyMutationV1("cell", "text", BindingValueV1("label")),
              ),
            ),
          ),
        )
        val before = currentDocument(service)

        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "edit",
                1,
                SetComponentArgumentsMutationV1.Builder(
                    "placed",
                    mapOf("label" to StringValueV1("Tue")),
                  )
                  .build(),
              ),
            ),
          ),
        )
        val edited = currentDocument(service)
        assertEquals(before.nodes.keys, edited.nodes.keys)
        assertEquals(
          mapOf("label" to StringValueV1("Tue")),
          edited.nodes.getValue("placed").component?.arguments,
        )

        // A node that places nothing has no arguments to set.
        val refused =
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "wrong",
                2,
                SetComponentArgumentsMutationV1.Builder("root", emptyMap()).build(),
              ),
            ),
          )
        assertIs<RejectedOutcomeV1>(
          (refused as UiBuilderServiceResponse.OperationOutcome).outcome,
          "$refused",
        )

        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              UiBuilderSubmission.Undo("design", "undo-edit", "browser", 2, "edit"),
            ),
          ),
        )
        assertEquals(before.nodes, currentDocument(service).nodes)
      }

      /**
       * A component pasted from another design: its body arrives as a fresh parentless node, the
       * declaration detaches it, and the placement names it — one batch, still one screen root.
       */
      test("a pasted component's body is inserted parentless and declared in one batch") {
        val service = service()
        create(service)
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("screen", 0, InsertNodeMutationV1(textNode("root"), NodeLocationV1())),
            ),
          ),
        )
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "paste",
                1,
                InsertNodeMutationV1(textNode("body"), NodeLocationV1()),
                DeclareComponentMutationV1("cell-key", DesignComponentV1("Cell", "body")),
                InsertNodeMutationV1(
                  DesignNodeV1(
                    id = "placed",
                    componentId = DESIGN_COMPONENT_INSTANCE_COMPONENT_ID,
                    component = DesignComponentInstanceV1("cell-key"),
                  ),
                  NodeLocationV1(ParentSlotV1("root", "content")),
                ),
              ),
            ),
          ),
        )
        val pasted = currentDocument(service)
        assertEquals(listOf("root"), pasted.roots)
        assertEquals(listOf("placed"), pasted.nodes.getValue("root").slots.getValue("content"))
        assertEquals("body", pasted.components.getValue("cell-key").root)
      }

      test("a removal that would strand a placement is refused rather than applied") {
        val service = service()
        create(service)
        val cell = DesignComponentV1(name = "ContributionCell", root = "cell")
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "declare",
                0,
                InsertNodeMutationV1(textNode("root"), NodeLocationV1()),
                InsertNodeMutationV1(
                  textNode("cell"),
                  NodeLocationV1(ParentSlotV1("root", "content")),
                ),
                DeclareComponentMutationV1("contribution-cell", cell),
                InsertNodeMutationV1(
                  DesignNodeV1(
                    id = "placed",
                    componentId = DESIGN_COMPONENT_INSTANCE_COMPONENT_ID,
                    component = DesignComponentInstanceV1("contribution-cell"),
                  ),
                  NodeLocationV1(ParentSlotV1("root", "content")),
                ),
              ),
            ),
          ),
        )

        // The obligation this mutation's contract names: a placement whose component is gone draws
        // nothing while reporting success, which is the worse of the two ways to be wrong.
        val refused =
          rejected(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch("remove", 1, RemoveComponentMutationV1("contribution-cell")),
              ),
            ),
          )
        assertEquals(RejectionCodeV1.INVALID_DOCUMENT, refused.code)
        assertEquals("placed", refused.nodeId)
        assertEquals(cell, currentDocument(service).components.getValue("contribution-cell"))

        // A key nothing declared is a client bug, not a no-op: there is no before to compensate to.
        val absent =
          rejected(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch("remove-absent", 1, RemoveComponentMutationV1("nothing")),
              ),
            ),
          )
        assertEquals(RejectionCodeV1.INVALID_COMMAND, absent.code)
      }

      test("a declaration naming a body this design does not hold is refused") {
        val service = service()
        create(service)

        // Not a pedantic check: the name is the only thing that makes the body drawable, and a
        // declaration pointing at nothing renders blank while reporting success — the same failure
        // the
        // removal rule refuses, arriving through the other door.
        val refused =
          rejected(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch(
                  "declare",
                  0,
                  DeclareComponentMutationV1(
                    "contribution-cell",
                    DesignComponentV1(name = "ContributionCell", root = "never-inserted"),
                  ),
                ),
              ),
            ),
          )
        assertEquals(RejectionCodeV1.INVALID_DOCUMENT, refused.code)
        assertEquals("never-inserted", refused.field)
        assertEquals(emptyMap(), currentDocument(service).components)

        val blank =
          rejected(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch("blank", 0, DeclareComponentMutationV1("", DesignComponentV1("X", "cell"))),
              ),
            ),
          )
        assertEquals(RejectionCodeV1.INVALID_COMMAND, blank.code)
      }

      test("an event binding is written, unbound by an empty list and undone") {
        val storage = PersistentUiBuilderServiceMemoryStorage()
        val service = service(storage = storage)
        create(service)
        val flag =
          StateVariableV1(
            type = StateVariableTypeV1.VALUE,
            valueType = StateValueTypeV1.BOOLEAN,
            initialValue = JsonPrimitive(false),
            persistence = StatePersistenceV1.PREVIEW,
          )
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "seed",
                0,
                SetStateVariableMutationV1("expanded", flag),
                InsertNodeMutationV1(textNode("node"), NodeLocationV1()),
              ),
            ),
          ),
        )

        val actions = listOf(ToggleActionV1("expanded"))
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("bind", 1, SetEventBindingMutationV1("node", "click", actions)),
            ),
          ),
        )
        assertEquals(mapOf("click" to actions), currentNode(service, "node").eventBindings)

        // `actions` has no default on the wire, so an unbind arrives as a present empty list. The
        // event loses its binding rather than gaining an empty one.
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("unbind", 2, SetEventBindingMutationV1("node", "click", emptyList())),
            ),
          ),
        )
        assertEquals(emptyMap(), currentNode(service, "node").eventBindings)

        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              UiBuilderSubmission.Undo("design", "undo-unbind", "browser", 3, "unbind"),
            ),
          ),
        )
        assertEquals(mapOf("click" to actions), currentNode(service, "node").eventBindings)
      }

      test("host logic is stored, refused when no engine could take it, and undone") {
        val service = service()
        create(service)
        val logic =
          HostLogicV1.Builder(HostLogicLanguageV1.JAVASCRIPT, "export function init() {}").build()
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("logic", 0, SetHostLogicMutationV1.Builder(logic).build()),
            ),
          ),
        )
        assertEquals(logic, currentDocument(service).hostLogic)

        val huge =
          rejected(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch(
                  "huge",
                  1,
                  SetHostLogicMutationV1.Builder(
                      HostLogicV1.Builder(HostLogicLanguageV1.JAVASCRIPT, "x".repeat(70_000))
                        .build(),
                    )
                    .build(),
                ),
              ),
            ),
          )
        assertEquals(RejectionCodeV1.INVALID_DOCUMENT, huge.code)
        assertEquals("hostLogic", huge.field)

        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(batch("remove", 1, RemoveHostLogicMutationV1)),
          ),
        )
        assertEquals(null, currentDocument(service).hostLogic)
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              UiBuilderSubmission.Undo("design", "undo-remove", "browser", 2, "remove"),
            ),
          ),
        )
        assertEquals(logic, currentDocument(service).hostLogic)
      }

      test("a host action is stored, and one no lane could send is refused") {
        val service = service()
        create(service)
        val key = HostActionV1.Builder("calc.key").apply { value = JsonPrimitive("7") }.build()
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "key",
                0,
                InsertNodeMutationV1(textNode("node"), NodeLocationV1()),
                SetEventBindingMutationV1("node", "click", listOf(key)),
              ),
            ),
          ),
        )
        assertEquals(listOf(key), currentNode(service, "node").eventBindings.getValue("click"))

        val flag =
          rejected(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch(
                  "flag",
                  1,
                  SetEventBindingMutationV1(
                    "node",
                    "click",
                    listOf(
                      HostActionV1.Builder("lights.on")
                        .apply { value = JsonPrimitive(true) }
                        .build(),
                    ),
                  ),
                ),
              ),
            ),
          )
        assertEquals(RejectionCodeV1.INVALID_DOCUMENT, flag.code)
        assertEquals("eventBindings.click", flag.field)
        assertContains(flag.message, "send 1 or 0")
      }

      test("navigation actions name another design held by the project") {
        val service = service()
        create(service)
        assertIs<UiBuilderServiceResponse.Snapshot>(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.CreateDesign(
              document().copy(id = "confirmation", title = "Confirmation"),
            ),
          ),
        )
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("seed", 0, InsertNodeMutationV1(textNode("node"), NodeLocationV1())),
            ),
          ),
        )

        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "navigate",
                1,
                SetEventBindingMutationV1(
                  "node",
                  "click",
                  listOf(NavigatePageActionV1("confirmation")),
                ),
              ),
            ),
          ),
        )
        assertEquals(
          listOf(NavigatePageActionV1("confirmation")),
          currentNode(service, "node").eventBindings.getValue("click"),
        )

        val dangling =
          rejected(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch(
                  "dangling",
                  2,
                  SetEventBindingMutationV1(
                    "node",
                    "click",
                    listOf(NavigatePageActionV1("missing")),
                  ),
                ),
              ),
            ),
          )
        assertEquals(RejectionCodeV1.INVALID_DOCUMENT, dangling.code)
        assertEquals("node", dangling.nodeId)
        assertEquals("eventBindings.click", dangling.field)
        assertContains(dangling.message, "unknown design missing")

        assertIs<UiBuilderServiceResponse.Snapshot>(
          execute(
            service,
            outsider,
            UiBuilderServiceRequest.CreateDesign(
              document().copy(id = "private", title = "Private sibling"),
            ),
          ),
        )
        val unreadable =
          rejected(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch(
                  "unreadable",
                  2,
                  SetEventBindingMutationV1(
                    "node",
                    "click",
                    listOf(NavigatePageActionV1("private")),
                  ),
                ),
              ),
            ),
          )
        assertEquals(RejectionCodeV1.INVALID_DOCUMENT, unreadable.code)
        assertContains(unreadable.message, "unknown design private")
      }

      test("an action is validated against the state it writes before it is committed") {
        val service = service()
        create(service)
        val text =
          StateVariableV1(
            type = StateVariableTypeV1.TEXT,
            initialValue = JsonPrimitive(""),
            persistence = StatePersistenceV1.PREVIEW,
          )
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "seed",
                0,
                SetStateVariableMutationV1("query", text),
                InsertNodeMutationV1(textNode("node"), NodeLocationV1()),
              ),
            ),
          ),
        )

        val undeclared =
          rejected(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch(
                  "undeclared",
                  1,
                  SetEventBindingMutationV1("node", "click", listOf(ToggleActionV1("absent"))),
                ),
              ),
            ),
          )
        assertEquals(RejectionCodeV1.INVALID_DOCUMENT, undeclared.code)
        assertEquals("node", undeclared.nodeId)
        assertEquals("eventBindings.click", undeclared.field)

        // `toggle` is `!x`. Against a text variable the renderer coerces and the exporter emits a
        // `TODO` that throws on the first press, so the design never gets to hold the action.
        val notAFlag =
          rejected(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch(
                  "not-a-flag",
                  1,
                  SetEventBindingMutationV1("node", "click", listOf(ToggleActionV1("query"))),
                ),
              ),
            ),
          )
        assertEquals(RejectionCodeV1.INVALID_DOCUMENT, notAFlag.code)

        // And `selectOrClear` writes null, which a variable that is not nullable cannot hold.
        val notNullable =
          rejected(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch(
                  "not-nullable",
                  1,
                  SetEventBindingMutationV1(
                    "node",
                    "click",
                    listOf(SelectOrClearActionV1("query", JsonPrimitive("a"))),
                  ),
                ),
              ),
            ),
          )
        assertEquals(RejectionCodeV1.INVALID_DOCUMENT, notNullable.code)
        assertEquals(emptyMap(), currentNode(service, "node").eventBindings)

        // A redefinition is a write against every reader too: taking the flag away from under a
        // `toggle` is refused for the same reason removing the declaration would be.
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "flag",
                1,
                SetStateVariableMutationV1(
                  "flag",
                  StateVariableV1(
                    type = StateVariableTypeV1.VALUE,
                    valueType = StateValueTypeV1.BOOLEAN,
                    initialValue = JsonPrimitive(false),
                    persistence = StatePersistenceV1.PREVIEW,
                  ),
                ),
              ),
            ),
          ),
        )
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "bind",
                2,
                SetEventBindingMutationV1("node", "click", listOf(ToggleActionV1("flag"))),
              ),
            ),
          ),
        )
        val narrowed =
          rejected(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch(
                  "narrow",
                  3,
                  SetStateVariableMutationV1(
                    "flag",
                    StateVariableV1(
                      type = StateVariableTypeV1.TEXT,
                      valueType = StateValueTypeV1.STRING,
                      initialValue = JsonPrimitive(""),
                      persistence = StatePersistenceV1.PREVIEW,
                    ),
                  ),
                ),
              ),
            ),
          )
        assertEquals(RejectionCodeV1.INVALID_DOCUMENT, narrowed.code)
        assertEquals("eventBindings.click", narrowed.field)
      }

      test("a blank typeface is rejected rather than stored as a face called nothing") {
        // Blank is not "the default" — reset is. A stored blank would be indistinguishable, at the
        // renderer, from a family it looked up and failed to find.
        val service = service()
        create(service)

        val outcome =
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "blank-typeface",
                0,
                UpdateEnvironmentMutationV1(listOf(SetTypefaceEnvironmentChangeV1("   "))),
              ),
            ),
          )

        val rejection = rejected(outcome)
        assertEquals(RejectionCodeV1.INVALID_DOCUMENT, rejection.code)
        assertNull(currentDocument(service).environment.typeface, "nothing may be committed")
      }

      test("environment update rejects duplicate and invalid fields without a partial commit") {
        val service = service()
        create(service)
        val original = currentDocument(service)

        val duplicate =
          rejected(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch(
                  "duplicate-environment",
                  0,
                  UpdateEnvironmentMutationV1(listOf(SetFontScaleEnvironmentChangeV1(1.2))),
                  UpdateEnvironmentMutationV1(listOf(SetFontScaleEnvironmentChangeV1(1.4))),
                ),
              ),
            ),
          )
        assertEquals(EnvironmentFieldV1.FONT_SCALE, duplicate.environmentField)

        val invalid =
          rejected(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch(
                  "invalid-environment",
                  0,
                  UpdateEnvironmentMutationV1(
                    listOf(
                      SetWidthDpEnvironmentChangeV1(412),
                      SetFontScaleEnvironmentChangeV1(0.0),
                    ),
                  ),
                ),
              ),
            ),
          )
        assertEquals(EnvironmentFieldV1.FONT_SCALE, invalid.environmentField)
        assertEquals(original, currentDocument(service))
      }

      test("stale environment conflicts are field granular") {
        val service = service()
        create(service)
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "dark-theme",
                0,
                UpdateEnvironmentMutationV1(listOf(SetThemeEnvironmentChangeV1(ThemeV1.DARK))),
              ),
            ),
          ),
        )

        val stale =
          accepted(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch(
                  "stale-environment",
                  0,
                  UpdateEnvironmentMutationV1(
                    listOf(
                      SetThemeEnvironmentChangeV1(ThemeV1.SYSTEM),
                      SetFontScaleEnvironmentChangeV1(1.4),
                    ),
                  ),
                ),
              ),
            ),
          )
        val conflict = assertIs<CommandConflictV1>(stale.conflicts.single())
        assertEquals(ConflictCodeV1.STALE_ENVIRONMENT_WRITE, conflict.code)
        assertEquals(EnvironmentFieldV1.THEME, conflict.environmentField)
        assertEquals(null, conflict.nodeId)
        assertEquals(1, conflict.overwrittenRevision)
      }

      test("private designs enforce access CAS and every request variant") {
        val exports = mutableListOf<RevisionPinnedUiBuilderExport>()
        val service = service(exportRequests = exports)

        assertIs<UiBuilderServiceResponse.Catalogs>(
          execute(service, owner, UiBuilderServiceRequest.ListCatalogs),
        )
        assertIs<UiBuilderServiceResponse.Snapshot>(
          execute(service, owner, UiBuilderServiceRequest.CreateDesign(document())),
        )
        assertEquals(
          emptyList(),
          assertIs<UiBuilderServiceResponse.Designs>(
              execute(service, outsider, UiBuilderServiceRequest.ListDesigns(null, 50)),
            )
            .designs,
        )
        assertEquals(
          ServiceErrorCodeV1.FORBIDDEN,
          error(execute(service, outsider, UiBuilderServiceRequest.OpenDesign("design"))).code,
        )
        assertEquals(
          ServiceErrorCodeV1.FORBIDDEN,
          error(execute(service, viewer, UiBuilderServiceRequest.GetDesignAccess("design"))).code,
        )

        val access =
          assertIs<UiBuilderServiceResponse.DesignAccess>(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.UpdateDesignAccess(
                designId = "design",
                baseAccessRevision = 0,
                mutations =
                  listOf(
                    GrantActorAccessMutationV1(
                      viewer.actorId,
                      DesignAccessRoleV1.VIEWER,
                      listOf(DesignAccessActionV1.READ),
                    ),
                  ),
              ),
            ),
          )
        assertEquals(1, access.access.accessRevision)
        assertIs<UiBuilderServiceResponse.Snapshot>(
          execute(service, viewer, UiBuilderServiceRequest.OpenDesign("design")),
        )
        assertEquals(
          ServiceErrorCodeV1.FORBIDDEN,
          error(
              execute(
                service,
                viewer,
                UiBuilderServiceRequest.ApplyOperation(
                  batch(
                    "viewer-write",
                    0,
                    InsertNodeMutationV1(textNode("denied"), NodeLocationV1()),
                  ),
                ),
              ),
            )
            .code,
        )
        assertEquals(
          ServiceErrorCodeV1.FORBIDDEN,
          error(
              execute(
                service,
                viewer,
                UiBuilderServiceRequest.ExportDesign("design", null, ExportFormatV1.SVG),
              ),
            )
            .code,
        )

        assertEquals(
          ServiceErrorCodeV1.ACCESS_REVISION_MISMATCH,
          error(
              execute(
                service,
                owner,
                UiBuilderServiceRequest.UpdateDesignAccess(
                  "design",
                  0,
                  listOf(RevokeActorAccessMutationV1(viewer.actorId)),
                ),
              ),
            )
            .code,
        )
        assertEquals(
          ServiceErrorCodeV1.BAD_REQUEST,
          error(
              execute(
                service,
                owner,
                UiBuilderServiceRequest.UpdateDesignAccess(
                  "design",
                  1,
                  listOf(
                    CreateDesignShareLinkMutationV1(
                      DesignAccessRoleV1.VIEWER,
                      listOf(DesignAccessActionV1.READ),
                    ),
                  ),
                ),
              ),
            )
            .code,
        )

        val accepted =
          accepted(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch("insert", 0, InsertNodeMutationV1(textNode("node"), NodeLocationV1())),
              ),
            ),
          )
        assertEquals(1, accepted.sequence)
        assertEquals(1_000L, accepted.documentUpdatedAtEpochMillis)
        assertIs<UiBuilderServiceResponse.Snapshot>(
          execute(service, owner, UiBuilderServiceRequest.GetSnapshot("design", 1)),
        )
        val committed =
          assertIs<UiBuilderServiceResponse.Delta>(
              execute(service, owner, UiBuilderServiceRequest.GetDelta("design", 0, 50)),
            )
            .delta
            .operations
        assertEquals(listOf("insert"), committed.map { it.outcome.operationId })
        assertEquals(listOf(1_000L), committed.map { it.outcome.documentUpdatedAtEpochMillis })
        assertIs<UiBuilderServiceResponse.PresenceAccepted>(
          execute(
            service,
            viewer,
            UiBuilderServiceRequest.UpdatePresence(
              "design",
              UiBuilderPresence(
                "browser",
                "Viewer",
                "#FF112233",
                listOf("node"),
                10.0,
                20.0,
                1,
              ),
            ),
          ),
        )

        val ownerAccess =
          assertIs<UiBuilderServiceResponse.DesignAccess>(
            execute(service, owner, UiBuilderServiceRequest.GetDesignAccess("design")),
          )
        assertEquals("owner", ownerAccess.access.ownerActorId)
        assertEquals(
          listOf("design"),
          assertIs<UiBuilderServiceResponse.Designs>(
              execute(service, owner, UiBuilderServiceRequest.ListDesigns(null, 50)),
            )
            .designs
            .map { it.designId },
        )

        grant(
          service,
          owner,
          viewer,
          baseRevision = 1,
          actions = listOf(DesignAccessActionV1.READ, DesignAccessActionV1.EXPORT),
        )
        val exported =
          assertIs<UiBuilderServiceResponse.Export>(
            execute(
              service,
              viewer,
              UiBuilderServiceRequest.ExportDesign("design", 1, ExportFormatV1.SVG),
            ),
          )
        assertEquals("<svg data-revision=\"1\"/>", exported.artifact.content)
        assertEquals(viewer, exports.single().actor)
        assertEquals(1, exports.single().revision)
      }

      test("retry rejection presence and compaction preserve the durable cursor") {
        val service = service(retained = 2)
        create(service)

        val firstRequest =
          UiBuilderServiceRequest.ApplyOperation(
            batch("one", 0, InsertNodeMutationV1(textNode("one"), NodeLocationV1())),
          )
        val first = accepted(execute(service, owner, firstRequest))
        val retry = accepted(execute(service, owner, firstRequest))
        assertEquals(1, first.sequence)
        assertEquals(1, retry.sequence)
        assertTrue(retry.idempotentReplay)

        val rejectedRequest =
          UiBuilderServiceRequest.ApplyOperation(
            batch("bad", 1, SetPropertyMutationV1("missing", "text", StringValueV1("bad"))),
          )
        val rejected = rejected(execute(service, owner, rejectedRequest))
        val rejectedRetry = rejected(execute(service, owner, rejectedRequest))
        assertEquals(rejected, rejectedRetry)
        assertEquals(1, rejected.currentRevision)

        execute(
          service,
          owner,
          UiBuilderServiceRequest.UpdatePresence(
            "design",
            UiBuilderPresence("browser", "Owner", "#FF000000", listOf("one"), null, null, 1),
          ),
        )
        assertEquals(
          1,
          snapshot(execute(service, owner, UiBuilderServiceRequest.OpenDesign("design")))
            .state
            .lastSequence,
        )

        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "two",
                1,
                InsertNodeMutationV1(
                  textNode("two"),
                  NodeLocationV1(ParentSlotV1("one", "content")),
                ),
              ),
            ),
          ),
        )
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "three",
                2,
                InsertNodeMutationV1(
                  textNode("three"),
                  NodeLocationV1(ParentSlotV1("one", "content"), afterNodeId = "two"),
                ),
              ),
            ),
          ),
        )
        val compacted = execute(service, owner, UiBuilderServiceRequest.GetDelta("design", 0, 50))
        assertEquals(ServiceErrorCodeV1.SNAPSHOT_REQUIRED, error(compacted).code)

        val updates = mutableListOf<UiBuilderServiceUpdate>()
        service.subscribe(UiBuilderSubscriptionCall(owner, "design", 0), updates::add).close()
        assertIs<UiBuilderServiceUpdate.Snapshot>(updates.single())
      }

      test("presence expires without persistence or durable sequence advancement") {
        val mutableClock = PersistentUiBuilderServiceMutableClock(1_000)
        val service =
          PersistentUiBuilderService(
            storage = PersistentUiBuilderServiceMemoryStorage(),
            catalogs = PersistentUiBuilderServiceTestCatalogs,
            exporter = validExporter(),
            clock = mutableClock,
            limits = UiBuilderServiceLimits(presenceTtlMillis = 30_000),
          )
        create(service)
        grant(
          service,
          owner,
          viewer,
          baseRevision = 0,
          actions = listOf(DesignAccessActionV1.READ),
        )
        val updates = mutableListOf<UiBuilderServiceUpdate>()
        val subscription =
          service.subscribe(UiBuilderSubscriptionCall(owner, "design", 0), updates::add)
        execute(
          service,
          owner,
          UiBuilderServiceRequest.UpdatePresence(
            "design",
            UiBuilderPresence("owner-browser", "Owner", "#FF000000", emptyList(), null, null, 0),
          ),
        )

        mutableClock.nowMillis += 30_000
        execute(
          service,
          viewer,
          UiBuilderServiceRequest.UpdatePresence(
            "design",
            UiBuilderPresence("viewer-browser", "Viewer", "#FFFFFFFF", emptyList(), null, null, 0),
          ),
        )

        val presence = updates.filterIsInstance<UiBuilderServiceUpdate.Presence>().map { it.update }
        assertIs<PresenceUpsertV1>(presence[0])
        assertEquals(owner.actorId, assertIs<PresenceLeaveV1>(presence[1]).actorId)
        assertIs<PresenceUpsertV1>(presence[2])
        val snapshot =
          snapshot(execute(service, owner, UiBuilderServiceRequest.OpenDesign("design")))
        assertEquals(listOf(viewer.actorId), snapshot.presence.map { it.actorId })
        assertEquals(0, snapshot.state.lastSequence)
        subscription.close()
      }

      test("atomic mixed batches and compensating undo redo never overwrite later work") {
        val service = service()
        create(service)

        val failed =
          rejected(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                UiBuilderSubmission.Batch(
                  "design",
                  "atomic-fail",
                  "browser",
                  0,
                  listOf(
                    InsertNodeMutationV1(textNode("temporary"), NodeLocationV1()),
                    SetPropertyMutationV1("missing", "text", StringValueV1("bad")),
                  ),
                ),
              ),
            ),
          )
        assertEquals(RejectionCodeV1.UNKNOWN_NODE, failed.code)
        assertFalse(
          "temporary" in
            snapshot(execute(service, owner, UiBuilderServiceRequest.OpenDesign("design")))
              .state
              .document
              .nodes,
        )

        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("insert", 0, InsertNodeMutationV1(textNode("node"), NodeLocationV1())),
            ),
          ),
        )
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("set", 1, SetPropertyMutationV1("node", "text", StringValueV1("First"))),
            ),
          ),
        )
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              UiBuilderSubmission.Undo("design", "undo-set", "browser", 2, "set"),
            ),
          ),
        )
        assertNull(currentNode(service, "node").properties["text"])
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              UiBuilderSubmission.Redo("design", "redo-set", "browser", 3, "undo-set"),
            ),
          ),
        )
        assertEquals(StringValueV1("First"), currentNode(service, "node").properties["text"])

        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("later", 4, SetPropertyMutationV1("node", "text", StringValueV1("Later"))),
            ),
          ),
        )
        val unsafe =
          rejected(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                UiBuilderSubmission.Undo("design", "undo-set-again", "browser", 5, "set"),
              ),
            ),
          )
        assertEquals(RejectionCodeV1.UNSAFE_COMPENSATION, unsafe.code)
        assertEquals(StringValueV1("Later"), currentNode(service, "node").properties["text"])

        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("delete", 5, DeleteNodeMutationV1("node")),
            ),
          ),
        )
        assertFalse("node" in currentDocument(service).nodes)
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("restore", 6, RestoreNodeMutationV1("node")),
            ),
          ),
        )
        assertTrue("node" in currentDocument(service).nodes)
      }

      test("stale concurrent inserts at the same anchors converge independent of arrival order") {
        val firstOrder = service()
        val secondOrder = service()
        create(firstOrder)
        create(secondOrder)
        // The anchor both clients insert at is a slot rather than the root list, because a design
        // has
        // at most one root (yschimke/compose-preview-server#429). The convergence question is the
        // same
        // one: two inserts at the same anchor, arriving in either order.
        val root =
          UiBuilderServiceRequest.ApplyOperation(
            batch("root", 0, InsertNodeMutationV1(textNode("root"), NodeLocationV1())),
          )
        val alpha =
          UiBuilderServiceRequest.ApplyOperation(
            batch(
              "client-a-insert",
              1,
              InsertNodeMutationV1(
                textNode("alpha"),
                NodeLocationV1(ParentSlotV1("root", "content")),
              ),
            ),
          )
        val beta =
          UiBuilderServiceRequest.ApplyOperation(
            batch(
              "client-b-insert",
              1,
              InsertNodeMutationV1(
                textNode("beta"),
                NodeLocationV1(ParentSlotV1("root", "content")),
              ),
            ),
          )

        accepted(execute(firstOrder, owner, root))
        accepted(execute(secondOrder, owner, root))
        accepted(execute(firstOrder, owner, alpha))
        val firstFinal = accepted(execute(firstOrder, owner, beta))
        accepted(execute(secondOrder, owner, beta))
        val secondFinal = accepted(execute(secondOrder, owner, alpha))

        assertEquals(currentDocument(firstOrder), currentDocument(secondOrder))
        assertEquals(firstFinal.documentHash, secondFinal.documentHash)
        assertEquals(
          listOf("alpha", "beta"),
          currentDocument(firstOrder).nodes.getValue("root").slots.getValue("content"),
        )
        assertTrue(accepted(execute(firstOrder, owner, alpha)).idempotentReplay)
        assertEquals(currentDocument(firstOrder), currentDocument(secondOrder))
      }

      test(
        "captured catch up is delivered before concurrent live commit without holding service lock",
      ) {
        val service = service()
        create(service)
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("one", 0, InsertNodeMutationV1(textNode("one"), NodeLocationV1())),
            ),
          ),
        )

        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val subscribed = CountDownLatch(1)
        val delivered = mutableListOf<Long>()
        val activeCallbacks = AtomicInteger()
        val maximumCallbacks = AtomicInteger()
        var subscription: Closeable? = null
        val subscriberThread = thread {
          subscription =
            service.subscribe(UiBuilderSubscriptionCall(owner, "design", 0)) { update ->
              val active = activeCallbacks.incrementAndGet()
              maximumCallbacks.updateAndGet { maxOf(it, active) }
              try {
                delivered += update.sequence()
                if (delivered.size == 1) {
                  entered.countDown()
                  assertTrue(release.await(5, TimeUnit.SECONDS))
                }
              } finally {
                activeCallbacks.decrementAndGet()
              }
            }
          subscribed.countDown()
        }
        assertTrue(entered.await(5, TimeUnit.SECONDS))

        val committed = CountDownLatch(1)
        thread {
          accepted(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch(
                  "two",
                  1,
                  InsertNodeMutationV1(
                    textNode("two"),
                    NodeLocationV1(ParentSlotV1("one", "content")),
                  ),
                ),
              ),
            ),
          )
          committed.countDown()
        }
        assertTrue(
          committed.await(5, TimeUnit.SECONDS),
          "commit must not wait for subscriber callback",
        )
        assertEquals(listOf(1L), delivered)
        release.countDown()
        assertTrue(subscribed.await(5, TimeUnit.SECONDS))
        subscriberThread.join(5_000)
        assertEquals(listOf(1L, 2L), delivered)
        assertEquals(1, maximumCallbacks.get())
        subscription?.close()
      }

      test("oversized batches reject before reduction without advancing durable state") {
        val service = service(limits = UiBuilderServiceLimits(maximumOperationsPerBatch = 1))
        create(service)
        val outcome =
          assertIs<RejectedOutcomeV1>(
            assertIs<UiBuilderServiceResponse.OperationOutcome>(
                execute(
                  service,
                  owner,
                  UiBuilderServiceRequest.ApplyOperation(
                    batch(
                      "too-many",
                      0,
                      InsertNodeMutationV1(textNode("one"), NodeLocationV1()),
                      InsertNodeMutationV1(textNode("two"), NodeLocationV1()),
                    ),
                  ),
                ),
              )
              .outcome,
          )
        assertEquals(RejectionCodeV1.INVALID_COMMAND, outcome.code)
        assertEquals(0, currentDocument(service).revision)
        assertEquals(1, service.diagnostics().rejectedBatchLimit)
      }

      test("subscriber and presence limits reject without durable sequence changes") {
        val service =
          service(
            limits =
              UiBuilderServiceLimits(
                maximumSubscribers = 1,
                maximumSubscribersPerDesign = 2,
                maximumPresenceSelections = 1,
              ),
          )
        create(service)
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("one", 0, InsertNodeMutationV1(textNode("one"), NodeLocationV1())),
            ),
          ),
        )
        val first = service.subscribe(UiBuilderSubscriptionCall(owner, "design", null)) {}
        val rejected =
          assertFailsWith<UiBuilderSubscriptionRejectedException> {
            service.subscribe(UiBuilderSubscriptionCall(owner, "design", null)) {}
          }
        assertEquals(ServiceErrorCodeV1.BAD_REQUEST, rejected.error.code)
        assertEquals(
          ServiceErrorCodeV1.BAD_REQUEST,
          error(
              execute(
                service,
                owner,
                UiBuilderServiceRequest.UpdatePresence(
                  "design",
                  UiBuilderPresence(
                    "browser",
                    "Owner",
                    "#FF000000",
                    listOf("one", "one"),
                    null,
                    null,
                    1,
                  ),
                ),
              ),
            )
            .code,
        )
        val diagnostics = service.diagnostics()
        assertEquals(1, diagnostics.activeSubscribers)
        assertEquals(1, diagnostics.peakSubscribers)
        assertEquals(1, diagnostics.rejectedSubscriberLimit)
        assertEquals(1, diagnostics.rejectedPresenceLimit)
        assertEquals(
          1,
          snapshot(execute(service, owner, UiBuilderServiceRequest.OpenDesign("design")))
            .state
            .lastSequence,
        )
        first.close()
        assertEquals(0, service.diagnostics().activeSubscribers)
      }

      test("slow subscriber is closed at its mailbox bound without affecting durable commits") {
        val service = service(limits = UiBuilderServiceLimits(subscriberQueueCapacity = 1))
        create(service)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val subscriberThread = thread {
          service.subscribe(UiBuilderSubscriptionCall(owner, "design", null)) {
            entered.countDown()
            assertTrue(release.await(5, TimeUnit.SECONDS))
          }
        }
        assertTrue(entered.await(5, TimeUnit.SECONDS))

        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("one", 0, InsertNodeMutationV1(textNode("one"), NodeLocationV1())),
            ),
          ),
        )
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "two",
                1,
                InsertNodeMutationV1(
                  textNode("two"),
                  NodeLocationV1(ParentSlotV1("one", "content")),
                ),
              ),
            ),
          ),
        )

        assertEquals(2, currentDocument(service).revision)
        assertEquals(
          2,
          snapshot(execute(service, owner, UiBuilderServiceRequest.OpenDesign("design")))
            .state
            .lastSequence,
        )
        assertEquals(0, service.diagnostics().activeSubscribers)
        assertEquals(1, service.diagnostics().slowSubscribersClosed)
        release.countDown()
        subscriberThread.join(5_000)
        assertFalse(subscriberThread.isAlive)
      }

      test(
        "concurrent exports reject before audit or exporter work and expose aggregate pressure",
      ) {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val exporter = UiBuilderExportExecutor { request ->
          entered.countDown()
          assertTrue(release.await(5, TimeUnit.SECONDS))
          validExporter().export(request)
        }
        val service =
          service(
            limits = UiBuilderServiceLimits(maximumConcurrentExports = 1),
            exporter = exporter,
          )
        create(service)
        val completed = CountDownLatch(1)
        thread {
          assertIs<UiBuilderServiceResponse.Export>(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ExportDesign("design", 0, ExportFormatV1.SVG),
            ),
          )
          completed.countDown()
        }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val rejected =
          error(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ExportDesign("design", 0, ExportFormatV1.SVG),
            ),
          )
        assertEquals(ServiceErrorCodeV1.BAD_REQUEST, rejected.code)
        assertTrue(rejected.retryable)
        assertEquals(1, service.diagnostics().activeExports)
        assertEquals(1, service.diagnostics().peakExports)
        assertEquals(1, service.diagnostics().rejectedExportLimit)
        release.countDown()
        assertTrue(completed.await(5, TimeUnit.SECONDS))
        assertEquals(0, service.diagnostics().activeExports)
      }

      test(
        "mutation token bucket is isolated by actor and design and refills from injected clock",
      ) {
        val clock = PersistentUiBuilderServiceMutableClock(1_000)
        val service =
          service(
            clock = clock,
            limits =
              UiBuilderServiceLimits(
                mutationBurstCapacity = 1,
                mutationRefillAmount = 1,
                mutationRefillIntervalMillis = 1_000,
              ),
          )
        create(service)
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("one", 0, InsertNodeMutationV1(textNode("one"), NodeLocationV1())),
            ),
          ),
        )

        val rejected =
          assertIs<RejectedOutcomeV1>(
            assertIs<UiBuilderServiceResponse.OperationOutcome>(
                execute(
                  service,
                  owner,
                  UiBuilderServiceRequest.ApplyOperation(
                    batch(
                      "two",
                      1,
                      InsertNodeMutationV1(
                        textNode("two"),
                        NodeLocationV1(ParentSlotV1("one", "content")),
                      ),
                    ),
                  ),
                ),
              )
              .outcome,
          )
        assertEquals(RejectionCodeV1.INVALID_COMMAND, rejected.code)
        assertEquals(1, currentDocument(service).revision)
        assertEquals(1, service.diagnostics().rejectedMutationRate)

        clock.nowMillis += 1_000
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "three",
                1,
                InsertNodeMutationV1(
                  textNode("three"),
                  NodeLocationV1(ParentSlotV1("one", "content")),
                ),
              ),
            ),
          ),
        )
        assertEquals(2, currentDocument(service).revision)
      }

      test("document and embedded asset byte limits reject before persistence") {
        val documentLimited =
          service(limits = UiBuilderServiceLimits(maximumSerializedDocumentBytes = 1_000))
        create(documentLimited)
        accepted(
          execute(
            documentLimited,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("insert", 0, InsertNodeMutationV1(textNode("node"), NodeLocationV1())),
            ),
          ),
        )
        val oversized =
          assertIs<RejectedOutcomeV1>(
            assertIs<UiBuilderServiceResponse.OperationOutcome>(
                execute(
                  documentLimited,
                  owner,
                  UiBuilderServiceRequest.ApplyOperation(
                    batch(
                      "oversized",
                      1,
                      SetPropertyMutationV1("node", "text", StringValueV1("x".repeat(2_000))),
                    ),
                  ),
                ),
              )
              .outcome,
          )
        assertContains(oversized.message, "serialized document byte limit")
        assertEquals(1, currentDocument(documentLimited).revision)
        assertEquals(1, documentLimited.diagnostics().rejectedDocumentBytes)

        val assetLimited = service(limits = UiBuilderServiceLimits(maximumEmbeddedAssetBytes = 3))
        val response =
          execute(
            assetLimited,
            owner,
            UiBuilderServiceRequest.CreateDesign(
              document()
                .copy(
                  assets =
                    mapOf(
                      "large" to
                        AssetBindingV1(
                          mediaType = "image/png",
                          contentDigest = "sha256:unused",
                          source = EmbeddedAssetSourceV1("AAAAAAAA"),
                        ),
                    ),
                ),
            ),
          )
        assertEquals(ServiceErrorCodeV1.BAD_REQUEST, error(response).code)
        assertEquals(1, assetLimited.diagnostics().rejectedAssetBytes)
        assertEquals(
          ServiceErrorCodeV1.NOT_FOUND,
          error(execute(assetLimited, owner, UiBuilderServiceRequest.OpenDesign("design"))).code,
        )
      }

      /**
       * Production renders every thumbnail as an export. Each export's audit record used to commit,
       * forcing every part to disk under the service lock, so on a saturated disk every read of
       * every design queued behind thumbnails. The record now stays in memory and rides the next
       * commit.
       */
      test(
        "an export audit record is not committed under the lock and lands with the next commit",
      ) {
        val root = temporaryDirectory.resolve("v3")
        val store = GatedStore(UiBuilderDesignStateStore.open(root).store)
        val service = gatedService(root, store)
        create(service)
        val commitsBefore = store.commits.get()

        // A store whose every write would hang: an export and a read must still both answer.
        store.blocked = true
        val answered = CountDownLatch(1)
        val reader = thread {
          assertIs<UiBuilderServiceResponse.Export>(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ExportDesign("design", 0, ExportFormatV1.SVG),
            ),
          )
          snapshot(execute(service, owner, UiBuilderServiceRequest.GetSnapshot("design", null)))
          answered.countDown()
        }
        val prompt = answered.await(5, TimeUnit.SECONDS)
        store.blocked = false
        reader.join(5_000)
        assertTrue(prompt, "an export and a read must not wait on the store")
        assertEquals(commitsBefore, store.commits.get(), "an export must not commit")

        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("insert", 0, InsertNodeMutationV1(textNode("node"), NodeLocationV1())),
            ),
          ),
        )
        val stored = UiBuilderDesignStateStore.open(root).store.load().designs.getValue("design")
        assertEquals(
          listOf(AuditKindV1.EXPORT),
          stored.audit.filter { it.kind == AuditKindV1.EXPORT }.map { it.kind },
          "the held audit record reaches disk with the design's next commit",
        )
      }

      /**
       * The production stall: on a saturated disk one design's commit takes tens of seconds, and
       * every read of every design used to queue behind it on the service lock. Reads now take the
       * lock only to compute, and see the state committed before the write in flight.
       */
      test("reads answer while another write is stuck in the store") {
        val root = temporaryDirectory.resolve("v3")
        val store = GatedStore(UiBuilderDesignStateStore.open(root).store)
        val service = gatedService(root, store)
        create(service)
        assertIs<UiBuilderServiceResponse.Snapshot>(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.CreateDesign(document().copy(id = "other")),
          ),
        )

        store.blocked = true
        val writer = thread {
          accepted(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch("insert", 0, InsertNodeMutationV1(textNode("node"), NodeLocationV1())),
              ),
            ),
          )
        }
        try {
          assertTrue(store.parked.tryAcquire(5, TimeUnit.SECONDS), "the write reached the store")
          val answered = CountDownLatch(1)
          lateinit var ownDesign: ServiceSnapshotV1
          val reader = thread {
            snapshot(execute(service, owner, UiBuilderServiceRequest.GetSnapshot("other", null)))
            ownDesign =
              snapshot(execute(service, owner, UiBuilderServiceRequest.GetSnapshot("design", null)))
            assertIs<UiBuilderServiceResponse.Export>(
              execute(
                service,
                owner,
                UiBuilderServiceRequest.ExportDesign("design", 0, ExportFormatV1.SVG),
              ),
            )
            assertIs<UiBuilderServiceResponse.Designs>(
              execute(service, owner, UiBuilderServiceRequest.ListDesigns(null, 10)),
            )
            answered.countDown()
          }
          assertTrue(
            answered.await(5, TimeUnit.SECONDS),
            "reads must not wait on another write's I/O",
          )
          reader.join(5_000)
          assertEquals(0, ownDesign.state.document.revision, "a read sees the last committed state")
          assertTrue(writer.isAlive, "the write is still in the store")
        } finally {
          store.blocked = false
          writer.join(5_000)
        }
        assertFalse(writer.isAlive)
        assertEquals(1, currentDocument(service).revision)

        // The export's audit record landed on the value the write replaced; it must survive it.
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("edit", 1, SetPropertyMutationV1("node", "text", StringValueV1("edited"))),
            ),
          ),
        )
        val stored = UiBuilderDesignStateStore.open(root).store.load().designs.getValue("design")
        assertEquals(1, stored.audit.count { it.kind == AuditKindV1.EXPORT })
      }

      /**
       * An export that finishes while the design's move to the trash is on its way to disk keeps
       * its audit record: it lands on the trashed design, and the restore writes it.
       */
      test("an export audit record held during a delete survives the restore") {
        val root = temporaryDirectory.resolve("v3")
        val store = GatedStore(UiBuilderDesignStateStore.open(root).store)
        val service = gatedService(root, store)
        create(service)

        store.blocked = true
        val deleter = thread {
          assertIs<UiBuilderServiceResponse.DesignDeleted>(
            execute(service, owner, UiBuilderServiceRequest.DeleteDesign("design")),
          )
        }
        try {
          assertTrue(store.parked.tryAcquire(5, TimeUnit.SECONDS), "the delete reached the store")
          assertIs<UiBuilderServiceResponse.Export>(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ExportDesign("design", 0, ExportFormatV1.SVG),
            ),
          )
        } finally {
          store.blocked = false
          deleter.join(5_000)
        }
        assertFalse(deleter.isAlive)
        assertIs<UiBuilderServiceResponse.DesignRestored>(
          execute(service, owner, UiBuilderServiceRequest.RestoreDesign("design")),
        )
        val stored = UiBuilderDesignStateStore.open(root).store.load().designs.getValue("design")
        assertEquals(1, stored.audit.count { it.kind == AuditKindV1.EXPORT })
      }

      /**
       * Held records obey the same retention as committed ones, so none comes back after eviction.
       */
      test("held export audit records are bounded by audit retention") {
        val root = temporaryDirectory.resolve("v3")
        val clock = PersistentUiBuilderServiceMutableClock(1_000)
        val service =
          PersistentUiBuilderService(
            designStore = UiBuilderDesignStateStore.open(root),
            catalogs = PersistentUiBuilderServiceTestCatalogs,
            exporter = validExporter(),
            clock = clock,
            limits = UiBuilderServiceLimits(retainedAuditRecords = 2),
          )
        create(service)
        repeat(3) {
          clock.nowMillis += 1
          assertIs<UiBuilderServiceResponse.Export>(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ExportDesign("design", 0, ExportFormatV1.SVG),
            ),
          )
        }
        clock.nowMillis += 1
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("insert", 0, InsertNodeMutationV1(textNode("node"), NodeLocationV1())),
            ),
          ),
        )
        val stored = UiBuilderDesignStateStore.open(root).store.load().designs.getValue("design")
        assertEquals(2, stored.audit.size)
        assertEquals(
          listOf(AuditKindV1.EXPORT, AuditKindV1.COMMIT),
          stored.audit.map { it.kind },
          "the newest export, then the commit; the evicted exports stay evicted",
        )
        assertEquals(1_004L, stored.audit.last().atEpochMillis)
        assertEquals(1_003L, stored.audit.first().atEpochMillis)

        // And the next write does not bring an evicted export back.
        clock.nowMillis += 1
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("edit", 1, SetPropertyMutationV1("node", "text", StringValueV1("edited"))),
            ),
          ),
        )
        val next = UiBuilderDesignStateStore.open(root).store.load().designs.getValue("design")
        assertEquals(listOf(1_004L, 1_005L), next.audit.map { it.atEpochMillis })
      }

      /** Writers still go one at a time: the second computes against what the first committed. */
      test("a second write waits for the write in flight") {
        val root = temporaryDirectory.resolve("v3")
        val store = GatedStore(UiBuilderDesignStateStore.open(root).store)
        val service = gatedService(root, store)
        create(service)

        store.blocked = true
        val first = thread {
          accepted(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch("first", 0, InsertNodeMutationV1(textNode("first"), NodeLocationV1())),
              ),
            ),
          )
        }
        val secondDone = CountDownLatch(1)
        val second: Thread
        try {
          assertTrue(store.parked.tryAcquire(5, TimeUnit.SECONDS))
          second = thread {
            accepted(
              execute(
                service,
                owner,
                UiBuilderServiceRequest.ApplyOperation(
                  batch(
                    "second",
                    1,
                    SetPropertyMutationV1("first", "text", StringValueV1("second")),
                  ),
                ),
              ),
            )
            secondDone.countDown()
          }
          assertFalse(secondDone.await(200, TimeUnit.MILLISECONDS), "a writer waits for the first")
        } finally {
          store.blocked = false
        }
        first.join(5_000)
        assertTrue(secondDone.await(5, TimeUnit.SECONDS))
        second.join(5_000)
        assertEquals(2, currentDocument(service).revision)
        val stored = UiBuilderDesignStateStore.open(root).store.load().designs.getValue("design")
        assertEquals(2, stored.document.revision, "the second write committed on top of the first")
      }

      test("timed out exporter is interrupted and cannot write a success audit") {
        val storage = PersistentUiBuilderServiceMemoryStorage()
        val entered = CountDownLatch(1)
        val interrupted = CountDownLatch(1)
        val service =
          PersistentUiBuilderService(
            storage = storage,
            catalogs = PersistentUiBuilderServiceTestCatalogs,
            exporter =
              UiBuilderExportExecutor {
                entered.countDown()
                try {
                  CountDownLatch(1).await()
                } catch (failure: InterruptedException) {
                  interrupted.countDown()
                  throw failure
                }
                error("unreachable")
              },
            clock = Clock.fixed(Instant.ofEpochMilli(1_000), ZoneOffset.UTC),
            limits = UiBuilderServiceLimits(exportTimeoutMillis = 50),
          )
        create(service)

        val failure =
          error(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ExportDesign("design", 0, ExportFormatV1.SVG),
            ),
          )

        assertTrue(entered.await(1, TimeUnit.SECONDS))
        assertTrue(interrupted.await(1, TimeUnit.SECONDS))
        assertEquals(ServiceErrorCodeV1.INTERNAL, failure.code)
        assertTrue(failure.retryable)
        assertFalse(storage.bytes!!.decodeToString().contains("\"EXPORT\""))
        assertEquals(1, service.diagnostics().timedOutExports)
        assertEquals(0, service.diagnostics().activeExports)
      }

      test(
        "file restart preserves document access outcomes and sequence while presence disappears",
      ) {
        val storage = FileUiBuilderStateStorage(temporaryDirectory)
        var service = service(storage = storage)
        create(service)
        grant(
          service,
          owner,
          viewer,
          baseRevision = 0,
          actions = listOf(DesignAccessActionV1.READ),
        )
        val request =
          UiBuilderServiceRequest.ApplyOperation(
            batch("insert", 0, InsertNodeMutationV1(textNode("node"), NodeLocationV1())),
          )
        accepted(execute(service, owner, request))
        execute(
          service,
          owner,
          UiBuilderServiceRequest.UpdatePresence(
            "design",
            UiBuilderPresence("browser", "Owner", "#FF000000", listOf("node"), null, null, 1),
          ),
        )
        val before = snapshot(execute(service, owner, UiBuilderServiceRequest.OpenDesign("design")))

        service = service(storage = FileUiBuilderStateStorage(temporaryDirectory))
        val after = snapshot(execute(service, owner, UiBuilderServiceRequest.OpenDesign("design")))
        assertEquals(before.state, after.state)
        assertEquals(before.access, after.access)
        assertEquals(emptyList(), after.presence)
        assertIs<UiBuilderServiceResponse.Snapshot>(
          execute(service, viewer, UiBuilderServiceRequest.OpenDesign("design")),
        )
        val retry = accepted(execute(service, owner, request))
        assertTrue(retry.idempotentReplay)
        assertEquals(1, retry.sequence)
      }

      test("checksum corruption fails closed while an orphan partial temporary file is ignored") {
        val storage = FileUiBuilderStateStorage(temporaryDirectory)
        create(service(storage = storage))
        Files.writeString(
          temporaryDirectory.resolve(".${FileUiBuilderStateStorage.STATE_FILE}.partial.tmp"),
          "partial",
        )
        assertNotNull(service(storage = FileUiBuilderStateStorage(temporaryDirectory)))

        val stateFile = temporaryDirectory.resolve(FileUiBuilderStateStorage.STATE_FILE)
        val bytes = Files.readAllBytes(stateFile)
        bytes[bytes.lastIndex / 2] = (bytes[bytes.lastIndex / 2].toInt() xor 1).toByte()
        Files.write(stateFile, bytes)
        assertFailsWith<UiBuilderPersistenceException> {
          service(storage = FileUiBuilderStateStorage(temporaryDirectory))
        }
      }

      test("a state file written before the model grew a field still loads") {
        val storage = FileUiBuilderStateStorage(temporaryDirectory)
        create(service(storage = storage))
        val stateFile = temporaryDirectory.resolve(FileUiBuilderStateStorage.STATE_FILE)

        // A state file predating `DesignEnvironmentV1.typeface`: intact but missing a now-defaulted
        // field. Checksumming the stored tree accepts it; a re-encode checksum would reject it.
        val root = persistenceJson.parseToJsonElement(Files.readString(stateFile)).jsonObject
        val aged = withoutTypeface(root.getValue("payload"))
        assertNotEquals(root.getValue("payload"), aged, "the fixture must actually drop the field")
        val rewritten =
          JsonObject(
            root +
              mapOf(
                "checksumSha256" to
                  JsonPrimitive(sha256(canonicalPersistenceJson(aged).encodeToByteArray())),
                "payload" to aged,
              ),
          )
        Files.writeString(stateFile, rewritten.toString())

        val reopened = service(storage = FileUiBuilderStateStorage(temporaryDirectory))
        assertNull(currentDocument(reopened).environment.typeface)
      }

      test("an edited payload still fails closed when the checksum is left behind") {
        val storage = FileUiBuilderStateStorage(temporaryDirectory)
        create(service(storage = storage))
        val stateFile = temporaryDirectory.resolve(FileUiBuilderStateStorage.STATE_FILE)

        // Verifying the stored tree must still catch tampering that decodes cleanly.
        val root = persistenceJson.parseToJsonElement(Files.readString(stateFile)).jsonObject
        val payload = root.getValue("payload").jsonObject
        val serviceObject = payload.getValue("service").jsonObject
        val designs = serviceObject.getValue("designs").jsonObject
        val design = designs.getValue("design").jsonObject
        val document = design.getValue("document").jsonObject
        val tampered =
          JsonObject(
            payload +
              ("service" to
                JsonObject(
                  serviceObject +
                    ("designs" to
                      JsonObject(
                        designs +
                          ("design" to
                            JsonObject(
                              design +
                                ("document" to
                                  JsonObject(document + ("title" to JsonPrimitive("tampered")))),
                            )),
                      )),
                )),
          )
        Files.writeString(stateFile, JsonObject(root + ("payload" to tampered)).toString())

        val failure =
          assertFailsWith<UiBuilderPersistenceException> {
            service(storage = FileUiBuilderStateStorage(temporaryDirectory))
          }
        assertContains(failure.message.orEmpty(), "checksum mismatch")
      }

      test("explicit backup restore recovers the previous acknowledged snapshot") {
        val storage = FileUiBuilderStateStorage(temporaryDirectory)
        var service = service(storage = storage)
        create(service)
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("insert", 0, InsertNodeMutationV1(textNode("node"), NodeLocationV1())),
            ),
          ),
        )
        assertTrue(Files.exists(temporaryDirectory.resolve(FileUiBuilderStateStorage.BACKUP_FILE)))

        val stateFile = temporaryDirectory.resolve(FileUiBuilderStateStorage.STATE_FILE)
        Files.writeString(stateFile, "truncated")
        assertFailsWith<UiBuilderPersistenceException> {
          service(storage = FileUiBuilderStateStorage(temporaryDirectory))
        }

        assertTrue(FileUiBuilderStateStorage(temporaryDirectory).restoreBackup())
        service = service(storage = FileUiBuilderStateStorage(temporaryDirectory))
        val restored =
          snapshot(execute(service, owner, UiBuilderServiceRequest.OpenDesign("design")))
        assertEquals(0, restored.state.document.revision)
        assertTrue(restored.state.document.nodes.isEmpty())
        assertFalse(FileUiBuilderStateStorage(temporaryDirectory.resolve("empty")).restoreBackup())
      }

      test("unsupported persistence schema fails with a migration diagnostic") {
        val storage = FileUiBuilderStateStorage(temporaryDirectory)
        create(service(storage = storage))
        val stateFile = temporaryDirectory.resolve(FileUiBuilderStateStorage.STATE_FILE)
        Files.writeString(
          stateFile,
          Files.readString(stateFile)
            .replace(
              "compose-preview-ui-builder-service/v2",
              "compose-preview-ui-builder-service/v99",
            ),
        )

        val failure =
          assertFailsWith<UiBuilderPersistenceException> {
            service(storage = FileUiBuilderStateStorage(temporaryDirectory))
          }
        assertContains(failure.message.orEmpty(), "unsupported UI-builder persistence format")
        assertContains(failure.message.orEmpty(), "compose-preview-ui-builder-service/v99")
      }

      test("explicit v1 migration preflights and retains an exact rollback generation") {
        val storage = FileUiBuilderStateStorage(temporaryDirectory)
        create(service(storage = storage))
        val stateFile = temporaryDirectory.resolve(FileUiBuilderStateStorage.STATE_FILE)
        val legacy = legacyV1(Files.readAllBytes(stateFile))
        Files.write(stateFile, legacy)

        val migrating = service(storage = FileUiBuilderStateStorage(temporaryDirectory))
        assertContentEquals(legacy, Files.readAllBytes(stateFile), "startup must not rewrite v1")
        accepted(
          execute(
            migrating,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("pre-migration", 0, InsertNodeMutationV1(textNode("node"), NodeLocationV1())),
            ),
          ),
        )
        val preMigration = Files.readAllBytes(stateFile)
        assertContains(preMigration.decodeToString(), "compose-preview-ui-builder-service/v1")
        val result = migrating.migratePersistenceToLatest()

        assertTrue(result.migrated)
        assertEquals("compose-preview-ui-builder-service/v1", result.fromFormat)
        assertEquals("compose-preview-ui-builder-service/v2", result.toFormat)
        assertEquals(1, migrating.diagnostics().persistenceMigrations)
        assertContains(Files.readString(stateFile), "compose-preview-ui-builder-service/v2")
        assertContentEquals(
          preMigration,
          Files.readAllBytes(temporaryDirectory.resolve(FileUiBuilderStateStorage.BACKUP_FILE)),
        )
        assertEquals(1, currentDocument(migrating).revision)
        assertFalse(migrating.migratePersistenceToLatest().migrated)
        assertEquals(1, migrating.diagnostics().persistenceMigrations)

        val fileStorage = FileUiBuilderStateStorage(temporaryDirectory)
        assertTrue(fileStorage.restoreMigrationBackup())
        assertContentEquals(preMigration, Files.readAllBytes(stateFile))
        val rolledBack = service(storage = FileUiBuilderStateStorage(temporaryDirectory))
        assertEquals(1, currentDocument(rolledBack).revision)
        assertContentEquals(
          preMigration,
          Files.readAllBytes(stateFile),
          "rollback stays v1 until explicit retry",
        )
      }

      test("failed migrated readback restores v1 and reports no successful migration") {
        val seed = PersistentUiBuilderServiceMemoryStorage()
        create(service(storage = seed))
        val legacy = legacyV1(assertNotNull(seed.bytes))
        val storage = CorruptingMigrationStorage(legacy)
        val migrating = service(storage = storage)

        val failure =
          assertFailsWith<UiBuilderPersistenceException> { migrating.migratePersistenceToLatest() }

        assertContains(failure.message.orEmpty(), "v1 backup was restored")
        assertContentEquals(legacy, storage.bytes)
        assertEquals(1, storage.restoreCalls)
        assertEquals(0, migrating.diagnostics().persistenceMigrations)
        assertEquals(0, currentDocument(migrating).revision)
      }

      test("v2 catalog pin manifest mismatch fails closed even with a valid checksum") {
        val storage = FileUiBuilderStateStorage(temporaryDirectory)
        create(service(storage = storage))
        val stateFile = temporaryDirectory.resolve(FileUiBuilderStateStorage.STATE_FILE)
        val root = persistenceJson.parseToJsonElement(Files.readString(stateFile)).jsonObject
        val payload = root.getValue("payload").jsonObject
        val mismatchedPayload = JsonObject(payload + ("catalogPins" to JsonObject(emptyMap())))
        val rewritten =
          JsonObject(
            root +
              mapOf(
                "checksumSha256" to
                  JsonPrimitive(
                    sha256(canonicalPersistenceJson(mismatchedPayload).encodeToByteArray()),
                  ),
                "payload" to mismatchedPayload,
              ),
          )
        Files.writeString(stateFile, rewritten.toString())

        val failure =
          assertFailsWith<UiBuilderPersistenceException> {
            service(storage = FileUiBuilderStateStorage(temporaryDirectory))
          }
        assertContains(failure.message.orEmpty(), "catalog pin manifest mismatch")
      }

      test("durable write failure cannot publish or partially expose a command") {
        val storage = FailingStorage()
        val failures = mutableListOf<Throwable>()
        val service =
          PersistentUiBuilderService(
            storage = storage,
            catalogs = PersistentUiBuilderServiceTestCatalogs,
            exporter = validExporter(),
            subscriberFailureHandler = UiBuilderSubscriberFailureHandler(failures::add),
            clock = Clock.fixed(Instant.ofEpochMilli(1_000), ZoneOffset.UTC),
          )
        create(service)
        val updates = mutableListOf<UiBuilderServiceUpdate>()
        val subscription =
          service.subscribe(UiBuilderSubscriptionCall(owner, "design", 0), updates::add)
        updates.clear()
        storage.failWrites = true

        assertFailsWith<UiBuilderPersistenceException> {
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("not-durable", 0, InsertNodeMutationV1(textNode("node"), NodeLocationV1())),
            ),
          )
        }
        storage.failWrites = false
        assertEquals(0, currentDocument(service).revision)
        assertFalse("node" in currentDocument(service).nodes)
        assertEquals(emptyList(), updates)
        assertEquals(emptyList(), failures)
        subscription.close()
      }

      test("access revoke transfer subscription denial and export verification fail closed") {
        val service = service()
        create(service)
        assertFailsWith<UiBuilderSubscriptionRejectedException> {
          service.subscribe(UiBuilderSubscriptionCall(outsider, "design", null)) {}
        }
        grant(
          service,
          owner,
          viewer,
          baseRevision = 0,
          actions = listOf(DesignAccessActionV1.READ),
        )
        assertIs<UiBuilderServiceResponse.DesignAccess>(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.UpdateDesignAccess(
              "design",
              1,
              listOf(RevokeActorAccessMutationV1(viewer.actorId)),
            ),
          ),
        )
        assertEquals(
          ServiceErrorCodeV1.FORBIDDEN,
          error(execute(service, viewer, UiBuilderServiceRequest.OpenDesign("design"))).code,
        )
        grant(
          service,
          owner,
          viewer,
          baseRevision = 2,
          actions = listOf(DesignAccessActionV1.READ),
        )
        val transferred =
          assertIs<UiBuilderServiceResponse.DesignAccess>(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.UpdateDesignAccess(
                "design",
                3,
                listOf(TransferDesignOwnershipMutationV1(viewer.actorId)),
              ),
            ),
          )
        assertEquals(viewer.actorId, transferred.access.ownerActorId)
        assertEquals(
          ServiceErrorCodeV1.FORBIDDEN,
          error(execute(service, owner, UiBuilderServiceRequest.GetDesignAccess("design"))).code,
        )
        assertIs<UiBuilderServiceResponse.DesignAccess>(
          execute(service, viewer, UiBuilderServiceRequest.GetDesignAccess("design")),
        )

        val invalidExportService =
          PersistentUiBuilderService(
            storage = PersistentUiBuilderServiceMemoryStorage(),
            catalogs = PersistentUiBuilderServiceTestCatalogs,
            exporter =
              UiBuilderExportExecutor {
                ExportArtifactV1(
                  ExportFormatV1.SVG,
                  "image/svg+xml",
                  ExportEncodingV1.UTF8,
                  "<svg/>",
                  "not-the-content-digest",
                )
              },
            clock = Clock.fixed(Instant.ofEpochMilli(1_000), ZoneOffset.UTC),
          )
        create(invalidExportService)
        assertEquals(
          ServiceErrorCodeV1.INTERNAL,
          error(
              execute(
                invalidExportService,
                owner,
                UiBuilderServiceRequest.ExportDesign("design", 0, ExportFormatV1.SVG),
              ),
            )
            .code,
        )
      }

      /**
       * The administrator sees every design, whoever owns it, and a delete is durable, closes the
       * design's streams, and leaves nothing an actor can open or a restart can bring back.
       */
      test(
        "an administrator lists every owner's designs and a delete is durable and closes streams",
      ) {
        val storage = PersistentUiBuilderServiceMemoryStorage()
        var service = service(storage = storage)
        create(service)
        assertIs<UiBuilderServiceResponse.Snapshot>(
          execute(
            service,
            viewer,
            UiBuilderServiceRequest.CreateDesign(document().copy(id = "other", title = "Other")),
          ),
        )
        val subscription = service.subscribe(UiBuilderSubscriptionCall(owner, "design", 0)) {}

        val listed = service.adminListDesigns()
        assertEquals(listOf("design", "other"), listed.map { it.designId })
        assertEquals(listOf("owner", "viewer"), listed.map { it.ownerActorId })
        assertEquals(listOf(1, 0), listed.map { it.activeSubscribers })
        assertEquals("Discover", listed.first().title)
        assertEquals(CATALOG_REFERENCE, listed.first().catalogPin)

        assertTrue(service.adminDeleteDesign("design"))
        assertFalse(service.adminDeleteDesign("design"), "a second delete finds nothing")
        assertFalse(service.adminDeleteDesign("never-existed"))
        assertEquals(listOf("other"), service.adminListDesigns().map { it.designId })
        assertEquals(
          ServiceErrorCodeV1.NOT_FOUND,
          error(execute(service, owner, UiBuilderServiceRequest.OpenDesign("design"))).code,
        )
        assertEquals(0, service.diagnostics().activeSubscribers)
        subscription.close()

        service = service(storage = storage)
        assertEquals(listOf("other"), service.adminListDesigns().map { it.designId })
        assertEquals(
          ServiceErrorCodeV1.NOT_FOUND,
          error(execute(service, owner, UiBuilderServiceRequest.OpenDesign("design"))).code,
        )
        // The id is free again: the same design can be created afresh after its delete.
        create(service)
        assertEquals(
          setOf("design", "other"),
          service.adminListDesigns().map { it.designId }.toSet(),
        )
      }

      test("setting a property to null unsets it and the change undoes and redoes") {
        val service = service()
        create(service)
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("insert", 0, InsertNodeMutationV1(textNode("node"), NodeLocationV1())),
            ),
          ),
        )
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("set", 1, SetPropertyMutationV1("node", "text", StringValueV1("First"))),
            ),
          ),
        )
        // The node keeps its id, its place and everything else; only the property goes.
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("unset", 2, SetPropertyMutationV1("node", "text", NullValueV1)),
            ),
          ),
        )
        assertFalse("text" in currentNode(service, "node").properties)
        assertTrue("node" in currentDocument(service).nodes)

        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              UiBuilderSubmission.Undo("design", "undo-unset", "browser", 3, "unset"),
            ),
          ),
        )
        assertEquals(StringValueV1("First"), currentNode(service, "node").properties["text"])
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              UiBuilderSubmission.Redo("design", "redo-unset", "browser", 4, "undo-unset"),
            ),
          ),
        )
        assertFalse("text" in currentNode(service, "node").properties)

        // Unsetting what is not set is accepted and changes nothing: the state asked for is the
        // state
        // the node is in, and a retry of an unset must not be refused.
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("unset-again", 5, SetPropertyMutationV1("node", "text", NullValueV1)),
            ),
          ),
        )
        assertFalse("text" in currentNode(service, "node").properties)
      }

      test("removeNodeProperty is the null write in its own words, on the same path") {
        // compose-preview-contracts 2.10.0 gave the unset its own mutation (#480). It has to land
        // exactly where the null `setProperty` lands: property gone, undo restores, redo removes.
        val service = service()
        create(service)
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "insert",
                0,
                InsertNodeMutationV1(
                  textNode("node").copy(properties = mapOf("text" to StringValueV1("First"))),
                  NodeLocationV1(),
                ),
              ),
            ),
          ),
        )
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("remove", 1, RemoveNodePropertyMutationV1("node", "text")),
            ),
          ),
        )
        assertEquals(emptyMap(), currentNode(service, "node").properties)
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              UiBuilderSubmission.Undo("design", "undo-remove", "browser", 2, "remove"),
            ),
          ),
        )
        assertEquals(
          mapOf("text" to StringValueV1("First")),
          currentNode(service, "node").properties,
        )
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              UiBuilderSubmission.Redo("design", "redo-remove", "browser", 3, "undo-remove"),
            ),
          ),
        )
        assertEquals(emptyMap(), currentNode(service, "node").properties)
      }

      test("unsetting a required property is refused with the catalog's located message") {
        val service = service()
        create(service)
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch(
                "insert",
                0,
                InsertNodeMutationV1(
                  DesignNodeV1(
                    id = "button",
                    componentId = "m3.Button",
                    properties = mapOf("label" to StringValueV1("Go")),
                  ),
                  NodeLocationV1(),
                ),
              ),
            ),
          ),
        )
        val refused =
          rejected(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch("unset", 1, SetPropertyMutationV1("button", "label", NullValueV1)),
              ),
            ),
          )
        assertEquals(RejectionCodeV1.INVALID_DOCUMENT, refused.code)
        assertEquals("required property label is missing", refused.message)
        assertEquals("button", refused.nodeId)
        assertEquals("label", refused.field)
        // Nothing landed: the batch is atomic and the node still carries its label.
        assertEquals(StringValueV1("Go"), currentNode(service, "button").properties["label"])

        // The explicit mutation is refused the same way, with the same words.
        val explicitlyRefused =
          rejected(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch("remove", 1, RemoveNodePropertyMutationV1("button", "label")),
              ),
            ),
          )
        assertEquals(refused.copy(operationId = "remove"), explicitlyRefused)
        assertEquals(StringValueV1("Go"), currentNode(service, "button").properties["label"])
      }

      test("anybody who may write a design may rename it, and nobody else") {
        val service = service()
        create(service)
        val editor = AuthenticatedUiBuilderActor("editor")
        grant(
          service,
          owner,
          editor,
          0,
          listOf(DesignAccessActionV1.READ, DesignAccessActionV1.WRITE),
        )
        grant(service, owner, viewer, 1, listOf(DesignAccessActionV1.READ))

        val renamed =
          assertIs<UiBuilderServiceResponse.DesignRenamed>(
            execute(service, editor, UiBuilderServiceRequest.RenameDesign("design", "  Library  ")),
          )
        assertEquals("Library", renamed.design.title)
        assertEquals("editor", renamed.design.requesterAccess.actorId)
        // The revision is not a rename's to advance: it identifies the design, which did not
        // change.
        assertEquals(0, renamed.design.revision)
        assertEquals("Library", currentDocument(service).title)
        // Reading the design at its current revision agrees with reading it plainly.
        assertEquals(
          "Library",
          snapshot(execute(service, owner, UiBuilderServiceRequest.GetSnapshot("design", 0)))
            .state
            .document
            .title,
        )
        val listed =
          assertIs<UiBuilderServiceResponse.Designs>(
            execute(service, viewer, UiBuilderServiceRequest.ListDesigns(null, 10)),
          )
        assertEquals("Library", listed.designs.single().title)

        assertEquals(
          ServiceErrorCodeV1.FORBIDDEN,
          error(execute(service, viewer, UiBuilderServiceRequest.RenameDesign("design", "Mine")))
            .code,
        )
        assertEquals(
          ServiceErrorCodeV1.FORBIDDEN,
          error(execute(service, outsider, UiBuilderServiceRequest.RenameDesign("design", "Mine")))
            .code,
        )
        assertEquals(
          ServiceErrorCodeV1.BAD_REQUEST,
          error(execute(service, owner, UiBuilderServiceRequest.RenameDesign("design", "   ")))
            .code,
        )
        assertEquals(
          ServiceErrorCodeV1.NOT_FOUND,
          error(execute(service, owner, UiBuilderServiceRequest.RenameDesign("missing", "Mine")))
            .code,
        )
        assertEquals("Library", currentDocument(service).title)
      }

      test("only the owner may delete a design, and a delete closes every stream on it") {
        val service = service()
        create(service)
        val editor = AuthenticatedUiBuilderActor("editor")
        // Even a grant that spells out `delete` does not make a grantee the owner.
        grant(service, owner, editor, 0, DesignAccessActionV1.entries)
        assertEquals(
          ServiceErrorCodeV1.FORBIDDEN,
          error(execute(service, editor, UiBuilderServiceRequest.DeleteDesign("design"))).code,
        )
        assertEquals(
          ServiceErrorCodeV1.FORBIDDEN,
          error(execute(service, outsider, UiBuilderServiceRequest.DeleteDesign("design"))).code,
        )
        assertTrue(
          "design" in
            assertIs<UiBuilderServiceResponse.Designs>(
                execute(service, owner, UiBuilderServiceRequest.ListDesigns(null, 10)),
              )
              .designs
              .map { it.designId },
        )

        val updates = mutableListOf<UiBuilderServiceUpdate>()
        val subscription =
          service.subscribe(UiBuilderSubscriptionCall(editor, "design", 0), updates::add)
        // Acting for the owner is not being the owner: a delegate may edit, and deletes only what
        // it
        // created itself.
        val delegate = AuthenticatedUiBuilderActor("agent:abc", onBehalfOfActorId = "owner")
        assertEquals(
          ServiceErrorCodeV1.FORBIDDEN,
          error(execute(service, delegate, UiBuilderServiceRequest.DeleteDesign("design"))).code,
        )
        assertEquals(
          UiBuilderServiceResponse.DesignDeleted("design", RESTORABLE_UNTIL),
          execute(service, owner, UiBuilderServiceRequest.DeleteDesign("design")),
        )
        subscription.close()
        assertEquals(
          ServiceErrorCodeV1.NOT_FOUND,
          error(execute(service, owner, UiBuilderServiceRequest.OpenDesign("design"))).code,
        )
        assertEquals(
          ServiceErrorCodeV1.NOT_FOUND,
          error(execute(service, owner, UiBuilderServiceRequest.DeleteDesign("design"))).code,
        )
        assertEquals(emptyList(), service.adminListDesigns())
      }

      test("a delete survives a reload of the same storage") {
        val storage = PersistentUiBuilderServiceMemoryStorage()
        val first = service(storage)
        create(first)
        assertEquals(
          UiBuilderServiceResponse.DesignDeleted("design", RESTORABLE_UNTIL),
          execute(first, owner, UiBuilderServiceRequest.DeleteDesign("design")),
        )
        val second = service(storage)
        assertEquals(
          ServiceErrorCodeV1.NOT_FOUND,
          error(execute(second, owner, UiBuilderServiceRequest.OpenDesign("design"))).code,
        )
        // The trash holds the id until the design is restored or purged; the operator's delete
        // empties
        // it, and then the id is free again for the next design.
        assertEquals(
          ServiceErrorCodeV1.BAD_REQUEST,
          error(execute(second, owner, UiBuilderServiceRequest.CreateDesign(document()))).code,
        )
        assertTrue(second.adminDeleteDesign("design"))
        create(second)
      }

      test("listing catalogs reports the pin a document must carry for each") {
        val listed =
          assertIs<UiBuilderServiceResponse.Catalogs>(
            execute(service(), owner, UiBuilderServiceRequest.ListCatalogs),
          )
        assertEquals(mapOf("m3" to CATALOG_REFERENCE), listed.pins)
      }

      test("an insert whose slots name a child is refused by name rather than failing internally") {
        // yschimke/wear-m3-catalog#683: the parent listed a child inserted later in the same batch,
        // and the snapshot walked to an id that did not exist yet — an `internal`, retryable error
        // for
        // a batch that can never succeed.
        val service = service()
        create(service)
        val parent = textNode("parent").copy(slots = mapOf("content" to listOf("child")))
        val forward =
          rejected(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch(
                  "forward",
                  0,
                  InsertNodeMutationV1(parent, NodeLocationV1()),
                  InsertNodeMutationV1(
                    textNode("child"),
                    NodeLocationV1(ParentSlotV1("parent", "content")),
                  ),
                ),
              ),
            ),
          )
        assertEquals(RejectionCodeV1.INVALID_COMMAND, forward.code)
        assertEquals("parent", forward.nodeId)
        assertEquals("slots.content", forward.field)
        assertEquals(0, forward.operationIndex)
        assertTrue("`child`, which does not exist" in forward.message, forward.message)
        assertTrue(currentDocument(service).nodes.isEmpty())

        // An existing node is not a placement either: it would be held by two parents.
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("existing", 0, InsertNodeMutationV1(textNode("child"), NodeLocationV1())),
            ),
          ),
        )
        val twice =
          rejected(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch("twice", 1, InsertNodeMutationV1(parent, NodeLocationV1())),
              ),
            ),
          )
        assertEquals(RejectionCodeV1.INVALID_COMMAND, twice.code)
        assertTrue("already placed elsewhere" in twice.message, twice.message)
      }

      test("a write is checked against the catalog's value rules where the value is chosen") {
        // The catalog decides what a valid value looks like
        // (`UiBuilderCatalogExecutor.validateWrite`);
        // the service must ask on every write (`setProperty` and each `insertNode` property) and
        // name
        // the node, field and operation.
        val checked = mutableListOf<Pair<String, String>>()
        val catalogs =
          object : UiBuilderCatalogExecutor by PersistentUiBuilderServiceTestCatalogs {
            override fun validateWrite(
              catalog: CatalogCapabilityV1,
              document: DesignDocumentV1,
              node: DesignNodeV1,
              property: String,
            ): UiBuilderCatalogIssue? {
              checked += node.id to property
              val value = node.properties[property]
              return if (value is StringValueV1 && value.value == "refused")
                UiBuilderCatalogIssue("INVALID_PROPERTY", "text is refused", node.id, property)
              else null
            }
          }
        val service = service(catalogs = catalogs)
        create(service)

        val refusedNode = textNode("t").copy(properties = mapOf("text" to StringValueV1("refused")))
        val insert =
          rejected(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch(
                  "insert-refused",
                  0,
                  InsertNodeMutationV1(textNode("keep"), NodeLocationV1()),
                  InsertNodeMutationV1(refusedNode, NodeLocationV1()),
                ),
              ),
            ),
          )
        assertEquals(RejectionCodeV1.INVALID_PROPERTY, insert.code)
        assertEquals("t", insert.nodeId)
        assertEquals("text", insert.field)
        assertEquals(1, insert.operationIndex)
        assertEquals("text is refused", insert.message)
        // The batch is atomic: the node that was fine did not land either.
        assertTrue(currentDocument(service).nodes.isEmpty())

        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("insert", 0, InsertNodeMutationV1(textNode("t"), NodeLocationV1())),
            ),
          ),
        )
        val write =
          rejected(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch(
                  "write-refused",
                  1,
                  SetPropertyMutationV1("t", "text", StringValueV1("refused")),
                ),
              ),
            ),
          )
        assertEquals(RejectionCodeV1.INVALID_PROPERTY, write.code)
        assertEquals("t", write.nodeId)
        assertEquals("text", write.field)
        assertEquals(0, write.operationIndex)
        assertEquals(emptyMap(), currentNode(service, "t").properties)

        // Asked of the written field and of nothing else — never document-wide.
        checked.clear()
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("write", 1, SetPropertyMutationV1("t", "text", StringValueV1("fine"))),
            ),
          ),
        )
        assertEquals(listOf("t" to "text"), checked)
      }

      test("an export failure reaches the client without a Java exception class name") {
        // The render daemon says `IllegalStateException: unsupported asset …`, the render host adds
        // `render failed: `, and the lot used to arrive under `internal`. The class name is the one
        // part of that a client cannot use (#484).
        val service =
          service(
            exporter =
              UiBuilderExportExecutor {
                throw IllegalStateException(
                  "render failed: IllegalStateException: unsupported asset 'avatar-lain' on photo",
                )
              },
          )
        create(service)

        val failure =
          error(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ExportDesign("design", null, ExportFormatV1.PNG),
            ),
          )
        assertEquals(ServiceErrorCodeV1.INTERNAL, failure.code)
        assertEquals(
          "export failed: render failed: unsupported asset 'avatar-lain' on photo",
          failure.message,
        )

        assertEquals(
          "Java heap space",
          RuntimeException("java.lang.OutOfMemoryError: Java heap space").clientMessage(),
        )
        assertEquals("the exporter threw", RuntimeException("UnsatisfiedLinkError").clientMessage())
        assertEquals("the exporter threw without a message", RuntimeException().clientMessage())
        assertEquals("timed out after 30s", RuntimeException("timed out after 30s").clientMessage())
      }

      test("retention depth follows the byte budget, and never cuts below its floor") {
        // A budget too small for even one copy of the document: the floor is what is left, and the
        // floor is what a client rebasing on a recent revision needs.
        val service =
          service(
            limits =
              UiBuilderServiceLimits(
                retainedCommittedOperations = 64,
                retainedRevisionSnapshots = 64,
                retainedRevisionBytes = 64,
                minimumRetainedRevisionSnapshots = 2,
              ),
          )
        create(service)
        editFourTimes(service)

        assertIs<UiBuilderServiceResponse.Snapshot>(
          execute(service, owner, UiBuilderServiceRequest.GetSnapshot("design", 4)),
          "the current revision is retained",
        )
        assertIs<UiBuilderServiceResponse.Snapshot>(
          execute(service, owner, UiBuilderServiceRequest.GetSnapshot("design", 3)),
          "the floor keeps one revision behind the current one",
        )
        assertEquals(
          ServiceErrorCodeV1.SNAPSHOT_REQUIRED,
          error(execute(service, owner, UiBuilderServiceRequest.GetSnapshot("design", 2))).code,
          "anything below the floor is dropped rather than kept for a thousand revisions",
        )
      }

      test("a dropped revision reports the snapshot floor, not the operation log's") {
        val service =
          service(
            limits =
              UiBuilderServiceLimits(
                // The operation log keeps everything; only the whole-document snapshots are
                // shallow.
                retainedCommittedOperations = 64,
                retainedRevisionSnapshots = 64,
                retainedRevisionBytes = 64,
                minimumRetainedRevisionSnapshots = 2,
              ),
          )
        create(service)
        editFourTimes(service)

        val refused =
          error(execute(service, owner, UiBuilderServiceRequest.GetSnapshot("design", 1)))

        assertEquals(ServiceErrorCodeV1.SNAPSHOT_REQUIRED, refused.code)
        // The delta path still reports 0 here, because every operation is retained. Quoting that
        // floor
        // for a missing snapshot would send the client back for a revision that is still gone.
        assertEquals(
          3,
          refused.retainedFromSequence,
          "the floor quoted is the oldest revision still retained",
        )
        assertEquals(
          0,
          delta(execute(service, owner, UiBuilderServiceRequest.GetDelta("design", 0, 50)))
            .retainedFromSequence,
          "the operation log's own floor is unchanged, and is what a delta answers with",
        )
      }

      test("the file storage reports what it holds against the ceiling that would refuse it") {
        val storage = FileUiBuilderStateStorage(temporaryDirectory, maximumBytes = 4_096)

        val empty = assertNotNull(storage.usage())
        assertEquals(0, empty.bytes, "nothing stored yet")
        assertEquals(4_096, empty.maximumBytes)
        assertEquals(0.0, empty.usedFraction)

        storage.replace(ByteArray(1_024) { '.'.code.toByte() })

        val used = assertNotNull(storage.usage())
        assertEquals(1_024, used.bytes)
        assertEquals(0.25, used.usedFraction)
      }

      test("diagnostics carry the storage headroom, and omit it when nothing bounds the store") {
        val bounded =
          service(storage = FileUiBuilderStateStorage(temporaryDirectory, maximumBytes = 1_048_576))
        create(bounded)

        val measured = bounded.diagnostics()
        assertEquals(1_048_576, measured.storageMaximumBytes)
        assertTrue(measured.storageBytes > 0, "a created design is bytes on disk")
        assertTrue(measured.storageBytes < measured.storageMaximumBytes)

        val unbounded = service()
        create(unbounded)

        assertEquals(
          0,
          unbounded.diagnostics().storageMaximumBytes,
          "a storage that bounds nothing reports no ceiling rather than a made-up one",
        )
      }

      test("undo records are bounded by bytes, and undoing past the floor is refused not broken") {
        // A budget too small for the records this design produces: the floor is all that survives.
        val service =
          service(
            limits =
              UiBuilderServiceLimits(
                retainedCommittedOperations = 64,
                retainedOperationOutcomes = 64,
                retainedRevisionSnapshots = 64,
                retainedUndoBytes = 1,
                minimumRetainedUndoOperations = 2,
              ),
          )
        create(service)
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("insert-root", 0, InsertNodeMutationV1(textNode("root"), NodeLocationV1())),
            ),
          ),
        )
        repeat(5) { index ->
          accepted(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch(
                  "insert-$index",
                  index + 1L,
                  InsertNodeMutationV1(
                    textNode("node-$index"),
                    NodeLocationV1(ParentSlotV1("root", "content")),
                  ),
                ),
              ),
            ),
          )
        }

        // The newest operation is still undoable: the floor keeps the most recent records.
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              UiBuilderSubmission.Undo("design", "undo-latest", "browser", 6, "insert-4"),
            ),
          ),
        )

        // The first one has aged out of the budget, and says so rather than failing some other way.
        val refused =
          rejected(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                UiBuilderSubmission.Undo("design", "undo-oldest", "browser", 7, "insert-root"),
              ),
            ),
          )
        assertEquals(RejectionCodeV1.UNKNOWN_OPERATION, refused.code)
      }

      test("an operation stays redoable the moment it is undone, at the budget floor") {
        // An undo keeps its target at its original (old) position, so undoing the oldest retained
        // operation must not evict the target and break the immediate redo.
        val service =
          service(
            limits =
              UiBuilderServiceLimits(
                retainedCommittedOperations = 64,
                retainedOperationOutcomes = 64,
                retainedRevisionSnapshots = 64,
                // A budget nothing fits in, so the floor is the whole window: exactly three
                // records.
                retainedUndoBytes = 1,
                minimumRetainedUndoOperations = 3,
              ),
          )
        create(service)
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("insert-root", 0, InsertNodeMutationV1(textNode("root"), NodeLocationV1())),
            ),
          ),
        )
        repeat(4) { index ->
          accepted(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch(
                  "insert-$index",
                  index + 1L,
                  InsertNodeMutationV1(
                    textNode("node-$index"),
                    NodeLocationV1(ParentSlotV1("root", "content")),
                  ),
                ),
              ),
            ),
          )
        }

        // Retained at this point: insert-1, insert-2, insert-3. Undo the oldest of the three.
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              UiBuilderSubmission.Undo("design", "undo-oldest-kept", "browser", 5, "insert-1"),
            ),
          ),
        )

        // Without the target being pinned this is UNKNOWN_OPERATION: the undo record displaced the
        // very operation it names.
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              UiBuilderSubmission.Redo(
                "design",
                "redo-oldest-kept",
                "browser",
                6,
                "undo-oldest-kept",
              ),
            ),
          ),
        )
      }

      test("a stale write is reported even after its record has left the undo budget") {
        // Acceptance is bounded by retained position snapshots (a count) while `acceptedOperations`
        // is
        // bounded by bytes; staleness must not read the smaller window and report overwrites as
        // clean.
        val service =
          service(
            limits =
              UiBuilderServiceLimits(
                retainedCommittedOperations = 64,
                retainedOperationOutcomes = 64,
                // Deep enough that every revision below stays acceptable…
                retainedRevisionSnapshots = 64,
                retainedRevisionBytes = 8L * 1024 * 1024,
                // …while the undo records themselves are pruned to three.
                retainedUndoBytes = 1,
                minimumRetainedUndoOperations = 3,
              ),
          )
        create(service)
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("insert-root", 0, InsertNodeMutationV1(textNode("root"), NodeLocationV1())),
            ),
          ),
        )
        // The write a later submission is going to be stale against, at revision 2.
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              batch("set-text", 1, SetPropertyMutationV1("root", "text", StringValueV1("first"))),
            ),
          ),
        )
        // Four more commits, which push `set-text` out of the three-record undo window while its
        // revision stays perfectly acceptable as a base.
        repeat(4) { index ->
          accepted(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch(
                  "insert-$index",
                  index + 2L,
                  InsertNodeMutationV1(
                    textNode("node-$index"),
                    NodeLocationV1(ParentSlotV1("root", "content")),
                  ),
                ),
              ),
            ),
          )
        }

        // Submitted against revision 1 — before `set-text` — so this write is stale and must say
        // so.
        val outcome =
          accepted(
            execute(
              service,
              owner,
              UiBuilderServiceRequest.ApplyOperation(
                batch(
                  "set-text-again",
                  1,
                  SetPropertyMutationV1("root", "text", StringValueV1("second")),
                ),
              ),
            ),
          )

        assertEquals(
          listOf(ConflictCodeV1.STALE_PROPERTY_WRITE),
          outcome.conflicts.map { it.code },
          "the overwritten write is outside the undo budget but inside the accepted window",
        )
        assertEquals("text", outcome.conflicts.single().field)
      }

      test("the undo budget counts the bytes the file receives, not UTF-16 units") {
        // Same character count on both sides; only the UTF-8 encoded cost differs, so the budget
        // must
        // bound bytes, not UTF-16 code units.
        val ascii = retentionDepthForText("a".repeat(200))
        val wide = retentionDepthForText("あ".repeat(200))

        assertTrue(
          wide > ascii,
          "three-byte characters must exhaust the byte budget sooner: ascii kept from $ascii, " +
            "wide from $wide",
        )
      }

      test("a generous undo budget retains every record") {
        val service =
          service(
            limits =
              UiBuilderServiceLimits(
                retainedCommittedOperations = 64,
                retainedOperationOutcomes = 64,
                retainedRevisionSnapshots = 64,
                retainedUndoBytes = 8L * 1024 * 1024,
                minimumRetainedUndoOperations = 2,
              ),
          )
        create(service)
        editFourTimes(service)

        // The oldest of the four is still undoable when nothing forced it out.
        accepted(
          execute(
            service,
            owner,
            UiBuilderServiceRequest.ApplyOperation(
              UiBuilderSubmission.Undo("design", "undo-oldest", "browser", 4, "insert-2"),
            ),
          ),
        )
      }

      test("a github grant matches its actor whatever case it was shared in") {
        val storage = PersistentUiBuilderServiceMemoryStorage()
        var service = service(storage = storage)
        // The owner signs in, so the host presents the lowercased login it signs its session over.
        val ghOwner = AuthenticatedUiBuilderActor("github:yschimke")
        val ghCollaborator = AuthenticatedUiBuilderActor("github:ashleyingram")
        assertIs<UiBuilderServiceResponse.Snapshot>(
          execute(service, ghOwner, UiBuilderServiceRequest.CreateDesign(document())),
        )

        // Shared the way a human spells the login on GitHub, which is not how the login arrives.
        val access =
          assertIs<UiBuilderServiceResponse.DesignAccess>(
            execute(
              service,
              ghOwner,
              UiBuilderServiceRequest.UpdateDesignAccess(
                "design",
                0,
                listOf(
                  GrantActorAccessMutationV1(
                    "github:AshleyIngram",
                    DesignAccessRoleV1.VIEWER,
                    listOf(DesignAccessActionV1.READ),
                  ),
                ),
              ),
            ),
          )
        // Stored canonical, so the owner reading the access record sees the id that will match.
        assertEquals(listOf("github:ashleyingram"), access.access.actorGrants.map { it.actorId })
        assertIs<UiBuilderServiceResponse.Snapshot>(
          execute(service, ghCollaborator, UiBuilderServiceRequest.OpenDesign("design")),
        )
        assertEquals(
          listOf("design"),
          assertIs<UiBuilderServiceResponse.Designs>(
              execute(service, ghCollaborator, UiBuilderServiceRequest.ListDesigns(null, 50)),
            )
            .designs
            .map { it.designId },
        )

        // A mis-cased revoke still finds the grant it names.
        assertIs<UiBuilderServiceResponse.DesignAccess>(
          execute(
            service,
            ghOwner,
            UiBuilderServiceRequest.UpdateDesignAccess(
              "design",
              1,
              listOf(RevokeActorAccessMutationV1("github:ASHLEYINGRAM")),
            ),
          ),
        )
        assertEquals(
          ServiceErrorCodeV1.FORBIDDEN,
          error(execute(service, ghCollaborator, UiBuilderServiceRequest.OpenDesign("design")))
            .code,
        )

        // Survives a reload, and a non-github actor is still compared exactly: case is meaningful
        // in
        // an agent fingerprint, so folding one would make two distinct agents equal.
        service = service(storage = storage)
        assertEquals(
          ServiceErrorCodeV1.FORBIDDEN,
          error(
              execute(
                service,
                AuthenticatedUiBuilderActor("agent:ABCD"),
                UiBuilderServiceRequest.OpenDesign("design"),
              ),
            )
            .code,
        )
        assertIs<UiBuilderServiceResponse.DesignAccess>(
          execute(service, ghOwner, UiBuilderServiceRequest.GetDesignAccess("design")),
        )
      }
    }
}

/**
 * Counts commits, and while [blocked] parks each one until it is cleared; [parked] gains a permit
 * as each parked commit starts waiting.
 */
private class GatedStore(private val delegate: UiBuilderDesignStore) :
  UiBuilderDesignStore by delegate {
  val commits = AtomicInteger()
  val parked = java.util.concurrent.Semaphore(0)
  @Volatile var blocked = false

  override fun commit(designId: String, previous: PersistedDesignV1?, next: PersistedDesignV1) {
    commits.incrementAndGet()
    if (blocked) parked.release()
    while (blocked) Thread.sleep(10)
    delegate.commit(designId, previous, next)
  }
}

private class PersistentUiBuilderServiceMutableClock(var nowMillis: Long) : Clock() {
  override fun getZone(): ZoneId = ZoneOffset.UTC

  override fun withZone(zone: ZoneId): Clock = this

  override fun instant(): Instant = Instant.ofEpochMilli(nowMillis)

  override fun millis(): Long = nowMillis
}

private class PersistentUiBuilderServiceMemoryStorage : UiBuilderStateStorage {
  var bytes: ByteArray? = null

  override fun load(): ByteArray? = bytes?.copyOf()

  override fun replace(value: ByteArray) {
    bytes = value.copyOf()
  }
}

private class CorruptingMigrationStorage(initial: ByteArray) :
  RecoverableUiBuilderMigrationStorage {
  var bytes: ByteArray = initial.copyOf()
  private var backup: ByteArray? = null
  var restoreCalls: Int = 0

  override fun load(): ByteArray = bytes.copyOf()

  override fun replace(value: ByteArray) {
    bytes = value.copyOf()
  }

  override fun replaceForMigration(value: ByteArray) {
    backup = bytes.copyOf()
    bytes = "corrupt migrated readback".encodeToByteArray()
  }

  override fun restoreMigrationBackup(): Boolean {
    restoreCalls += 1
    val value = backup ?: return false
    bytes = value.copyOf()
    return true
  }
}

private class FailingStorage : UiBuilderStateStorage {
  private var bytes: ByteArray? = null
  var failWrites: Boolean = false

  override fun load(): ByteArray? = bytes?.copyOf()

  override fun replace(value: ByteArray) {
    if (failWrites) throw UiBuilderPersistenceException("injected durable write failure")
    bytes = value.copyOf()
  }
}

private object PersistentUiBuilderServiceTestCatalogs : UiBuilderCatalogExecutor {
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
  ): UiBuilderCatalogIssue? {
    document.nodes.values.forEach { node ->
      if (node.componentId == "m3.Button") {
        if ("label" !in node.properties) {
          return UiBuilderCatalogIssue(
            "MISSING_REQUIRED_PROPERTY",
            "required property label is missing",
            node.id,
            "label",
          )
        }
        return@forEach
      }
      // `design/component-instance` is a document construct no catalog declares; exempt it as the
      // real validation does.
      if (node.componentId == DESIGN_COMPONENT_INSTANCE_COMPONENT_ID) return@forEach
      if (node.componentId != "m3.Text") {
        return UiBuilderCatalogIssue("UNKNOWN_COMPONENT", "unknown component", node.id)
      }
      val unknownProperty = node.properties.keys.firstOrNull { it != "text" }
      if (unknownProperty != null) {
        return UiBuilderCatalogIssue(
          "UNKNOWN_PROPERTY",
          "unknown property",
          node.id,
          unknownProperty,
        )
      }
      val text = node.properties["text"]
      // A binding is a component body reading its placement's argument; the real catalog
      // validation resolves it against every placement, which this stub does not attempt.
      if (text != null && text !is StringValueV1 && text !is BindingValueV1) {
        return UiBuilderCatalogIssue("INVALID_PROPERTY", "text must be a string", node.id, "text")
      }
    }
    return null
  }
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
          .also {
            it.properties =
              listOf(
                PropertyCapabilityV1.Builder("text", JsonPrimitive("string"))
                  .also { it.required = false }
                  .build(),
              )
          }
          .build(),
        ComponentCapabilityV1.Builder(
            "m3.Button",
            "Button",
            "action",
            WasmCapabilityV1.Builder(JsonPrimitive(true), WasmAdapterStatusV1.SUPPORTED).build(),
          )
          .also {
            it.properties =
              listOf(
                PropertyCapabilityV1.Builder("label", JsonPrimitive("string"))
                  .also { it.required = true }
                  .build(),
              )
          }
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

private val viewer = AuthenticatedUiBuilderActor("viewer")

private val outsider = AuthenticatedUiBuilderActor("outsider")

private fun gatedService(root: Path, store: GatedStore): PersistentUiBuilderService =
  PersistentUiBuilderService(
    designStore = UiBuilderDesignStateStore(store),
    catalogs = PersistentUiBuilderServiceTestCatalogs,
    exporter = validExporter(),
    clock = Clock.fixed(Instant.ofEpochMilli(1_000), ZoneOffset.UTC),
  )

/**
 * How far back the undo budget reaches, as the index of the oldest undoable operation (higher means
 * shallower). Refused undos commit nothing, so probing forwards leaves the design untouched.
 */
private fun retentionDepthForText(text: String): Int {
  val service =
    service(
      limits =
        UiBuilderServiceLimits(
          retainedCommittedOperations = 64,
          retainedOperationOutcomes = 64,
          retainedRevisionSnapshots = 64,
          // Sized so several — but not all — of the records below fit when they are ASCII.
          retainedUndoBytes = 5_000,
          minimumRetainedUndoOperations = 1,
        ),
    )
  create(service)
  accepted(
    execute(
      service,
      owner,
      UiBuilderServiceRequest.ApplyOperation(
        batch("insert-root", 0, InsertNodeMutationV1(textNode("root"), NodeLocationV1())),
      ),
    ),
  )
  // Distinct nodes rather than repeated writes to one property: a second write to the same
  // property is refused for reasons of its own, which would measure that instead of retention.
  repeat(8) { index ->
    accepted(
      execute(
        service,
        owner,
        UiBuilderServiceRequest.ApplyOperation(
          batch(
            "insert-$index",
            index + 1L,
            InsertNodeMutationV1(
              textNode("node-$index")
                .copy(properties = mapOf("text" to StringValueV1("$text$index"))),
              NodeLocationV1(ParentSlotV1("root", "content")),
            ),
          ),
        ),
      ),
    )
  }

  for (index in 0 until 8) {
    val outcome =
      execute(
        service,
        owner,
        UiBuilderServiceRequest.ApplyOperation(
          UiBuilderSubmission.Undo("design", "undo-probe-$index", "browser", 9, "insert-$index"),
        ),
      )
    if (
      outcome is UiBuilderServiceResponse.OperationOutcome && outcome.outcome is AcceptedOutcomeV1
    ) {
      return index
    }
  }
  return 8
}

/** A root and three children, so the design reaches revision 4 through four accepted commits. */
private fun editFourTimes(service: PersistentUiBuilderService) {
  accepted(
    execute(
      service,
      owner,
      UiBuilderServiceRequest.ApplyOperation(
        batch("insert-root", 0, InsertNodeMutationV1(textNode("root"), NodeLocationV1())),
      ),
    ),
  )
  repeat(3) { index ->
    accepted(
      execute(
        service,
        owner,
        UiBuilderServiceRequest.ApplyOperation(
          batch(
            "insert-$index",
            index + 1L,
            InsertNodeMutationV1(
              textNode("node-$index"),
              NodeLocationV1(ParentSlotV1("root", "content")),
            ),
          ),
        ),
      ),
    )
  }
}

private fun service(
  storage: UiBuilderStateStorage = PersistentUiBuilderServiceMemoryStorage(),
  retained: Int = 16,
  exportRequests: MutableList<RevisionPinnedUiBuilderExport> = mutableListOf(),
  limits: UiBuilderServiceLimits? = null,
  exporter: UiBuilderExportExecutor = validExporter(exportRequests),
  clock: Clock = Clock.fixed(Instant.ofEpochMilli(1_000), ZoneOffset.UTC),
  catalogs: UiBuilderCatalogExecutor = PersistentUiBuilderServiceTestCatalogs,
): PersistentUiBuilderService =
  PersistentUiBuilderService(
    storage = storage,
    catalogs = catalogs,
    exporter = exporter,
    clock = clock,
    limits =
      limits
        ?: UiBuilderServiceLimits(
          retainedCommittedOperations = retained,
          retainedRevisionSnapshots = retained + 1,
        ),
  )

private fun validExporter(
  exportRequests: MutableList<RevisionPinnedUiBuilderExport> = mutableListOf(),
): UiBuilderExportExecutor = UiBuilderExportExecutor { request ->
  exportRequests += request
  val content = "<svg data-revision=\"${request.revision}\"/>"
  ExportArtifactV1(
    request.format,
    "image/svg+xml",
    ExportEncodingV1.UTF8,
    content,
    sha256(content.encodeToByteArray()),
  )
}

private fun create(service: PersistentUiBuilderService) {
  assertIs<UiBuilderServiceResponse.Snapshot>(
    execute(service, owner, UiBuilderServiceRequest.CreateDesign(document())),
  )
}

private fun grant(
  service: PersistentUiBuilderService,
  grantingActor: AuthenticatedUiBuilderActor,
  actor: AuthenticatedUiBuilderActor,
  baseRevision: Long,
  actions: List<DesignAccessActionV1>,
) {
  assertIs<UiBuilderServiceResponse.DesignAccess>(
    execute(
      service,
      grantingActor,
      UiBuilderServiceRequest.UpdateDesignAccess(
        "design",
        baseRevision,
        listOf(GrantActorAccessMutationV1(actor.actorId, DesignAccessRoleV1.VIEWER, actions)),
      ),
    ),
  )
}

private fun document(): DesignDocumentV1 =
  DesignDocumentV1(
    schema = "compose-ui-builder/v1",
    id = "design",
    title = "Discover",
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

private fun textNode(id: String): DesignNodeV1 = DesignNodeV1(id = id, componentId = "m3.Text")

private fun batch(
  operationId: String,
  baseRevision: Long,
  vararg mutations: DesignMutationV1,
): UiBuilderSubmission.Batch =
  UiBuilderSubmission.Batch("design", operationId, "browser", baseRevision, mutations.toList())

private fun currentDocument(service: PersistentUiBuilderService): DesignDocumentV1 =
  snapshot(execute(service, owner, UiBuilderServiceRequest.OpenDesign("design"))).state.document

private fun currentNode(service: PersistentUiBuilderService, nodeId: String): DesignNodeV1 =
  currentDocument(service).nodes.getValue(nodeId)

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
  return completion?.getOrThrow() ?: error("synchronous service call suspended unexpectedly")
}

private fun error(response: UiBuilderServiceResponse): UiBuilderServiceError =
  assertIs<UiBuilderServiceResponse.Error>(response).error

private fun delta(response: UiBuilderServiceResponse): ServiceDeltaV1 =
  assertIs<UiBuilderServiceResponse.Delta>(response).delta

private fun accepted(response: UiBuilderServiceResponse): AcceptedOutcomeV1 =
  assertIs<AcceptedOutcomeV1>(assertIs<UiBuilderServiceResponse.OperationOutcome>(response).outcome)

private fun rejected(response: UiBuilderServiceResponse): RejectedOutcomeV1 =
  assertIs<RejectedOutcomeV1>(assertIs<UiBuilderServiceResponse.OperationOutcome>(response).outcome)

private fun snapshot(response: UiBuilderServiceResponse): ServiceSnapshotV1 =
  assertIs<UiBuilderServiceResponse.Snapshot>(response).snapshot

private fun UiBuilderServiceUpdate.sequence(): Long =
  when (this) {
    is UiBuilderServiceUpdate.Snapshot -> snapshot.state.lastSequence
    is UiBuilderServiceUpdate.Delta -> delta.throughSequence
    is UiBuilderServiceUpdate.Presence -> error("presence has no durable sequence")
    is UiBuilderServiceUpdate.Outcome ->
      (outcome as? AcceptedOutcomeV1)?.sequence ?: error("rejection has no durable sequence")
  }

private fun sha256(bytes: ByteArray): String =
  MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

private val persistenceJson = Json { encodeDefaults = true }

private fun legacyV1(v2: ByteArray): ByteArray {
  val root = persistenceJson.parseToJsonElement(v2.decodeToString()).jsonObject
  val service = root.getValue("payload").jsonObject.getValue("service")
  val checksum = sha256(canonicalPersistenceJson(service).encodeToByteArray())
  return JsonObject(
      mapOf(
        "format" to JsonPrimitive("compose-preview-ui-builder-service/v1"),
        "checksumSha256" to JsonPrimitive(checksum),
        "payload" to service,
      ),
    )
    .toString()
    .encodeToByteArray()
}

/** Drop `environment.typeface` everywhere it appears, ageing a payload back past that field. */
private fun withoutTypeface(element: JsonElement): JsonElement =
  when (element) {
    is JsonObject ->
      JsonObject(
        element
          .filterKeys { it != "typeface" || "widthDp" !in element }
          .mapValues { (_, value) -> withoutTypeface(value) },
      )
    is JsonArray -> JsonArray(element.map(::withoutTypeface))
    is JsonPrimitive -> element
  }

private fun canonicalPersistenceJson(element: JsonElement): String =
  when (element) {
    is JsonObject ->
      element.entries
        .sortedBy { it.key }
        .joinToString(",", "{", "}") { (key, value) ->
          "${JsonPrimitive(key)}:${canonicalPersistenceJson(value)}"
        }
    is JsonArray -> element.joinToString(",", "[", "]", transform = ::canonicalPersistenceJson)
    is JsonPrimitive -> element.toString()
  }
