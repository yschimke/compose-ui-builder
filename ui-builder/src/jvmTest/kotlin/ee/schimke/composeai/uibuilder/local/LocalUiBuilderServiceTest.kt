package ee.schimke.composeai.uibuilder.local

import de.infix.testBalloon.framework.core.TestConfig
import de.infix.testBalloon.framework.core.testScope
import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.client.MonotonicUiBuilderRequestIds
import ee.schimke.composeai.uibuilder.client.UiBuilderHttpResult
import ee.schimke.composeai.uibuilder.client.UiBuilderProtocolHttpClient
import ee.schimke.composeai.uibuilder.client.toProtocolSubmission
import ee.schimke.composeai.uibuilder.editor.EditorSubmission
import ee.schimke.composeai.uibuilder.protocol.AcceptedOutcomeV1
import ee.schimke.composeai.uibuilder.protocol.ApplyOperationRequestV1
import ee.schimke.composeai.uibuilder.protocol.CatalogBenchmarkV1
import ee.schimke.composeai.uibuilder.protocol.CatalogCapabilityV1
import ee.schimke.composeai.uibuilder.protocol.CatalogsResponseV1
import ee.schimke.composeai.uibuilder.protocol.ComponentCapabilityV1
import ee.schimke.composeai.uibuilder.protocol.ErrorResponseV1
import ee.schimke.composeai.uibuilder.protocol.ListCatalogsRequestV1
import ee.schimke.composeai.uibuilder.protocol.OpenDesignRequestV1
import ee.schimke.composeai.uibuilder.protocol.OperationOutcomeResponseV1
import ee.schimke.composeai.uibuilder.protocol.ServiceErrorCodeV1
import ee.schimke.composeai.uibuilder.protocol.SlotCapabilityV1
import ee.schimke.composeai.uibuilder.protocol.SlotCardinalityV1
import ee.schimke.composeai.uibuilder.protocol.SnapshotResponseV1
import ee.schimke.composeai.uibuilder.protocol.WasmAdapterStatusV1
import ee.schimke.composeai.uibuilder.protocol.WasmCapabilityV1
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive

/**
 * The editor's own client, talking to the service in the page, driven through
 * [UiBuilderProtocolHttpClient] so the envelope, request-id correlation and strict codec are
 * covered offline. On the JVM only because common tests lack a coroutine runner; the code is
 * common.
 */
val LocalUiBuilderServiceTest by
  testSuite(testConfig = TestConfig.testScope(isEnabled = false)) {
    testFixture {
      object {
        val storage = InMemoryLocalDesignStorage()

        val store = LocalDesignStore(storage)

        var catalogsAvailable = true

        val service =
          LocalUiBuilderService(
            store = store,
            catalogs = {
              if (catalogsAvailable) listOf(catalog)
              else throw LocalDesignStorageException("the network is gone")
            },
            clock = { 1_700_000_000_000 },
          )

        val client =
          UiBuilderProtocolHttpClient(
            actorId = "tester",
            endpoint = "local",
            transport = LocalUiBuilderHttpTransport(service),
            requestIds = MonotonicUiBuilderRequestIds("test-client"),
          )

        suspend fun seed() = service.create(LocalDesignFixtures.document())
      }
    } asContextForEach
      {
        test("a design this browser does not hold is not found") {
          val result = client.execute(OpenDesignRequestV1("nothing-here"))

          val error = assertIs<UiBuilderHttpResult.ServiceError>(result)
          assertEquals(ServiceErrorCodeV1.NOT_FOUND, error.error.code)
        }

        test("a created design opens with the catalog it is pinned to") {
          seed()

          val result = client.execute(OpenDesignRequestV1(LocalDesignFixtures.DESIGN_ID))

          val response = assertIs<UiBuilderHttpResult.Response>(result)
          val snapshot = assertIs<SnapshotResponseV1>(response.response).snapshot
          assertEquals(LocalDesignFixtures.DESIGN_ID, snapshot.designId)
          assertEquals(0, snapshot.state.lastSequence)
          assertEquals(
            LocalDesignFixtures.CATALOG_SYSTEM_ID,
            snapshot.catalog.benchmark.catalogSystemId,
          )
        }

        test("a stored design the protocol cannot read is refused rather than thrown") {
          seed()
          // `number` is no UiValueV1 tag (the numeric ones are `int` and `float`). The record still
          // decodes, because a node's properties are stored as JSON; only the protocol projection
          // fails.
          val key = LocalDesignStore.DESIGN_KEY_PREFIX + LocalDesignFixtures.DESIGN_ID
          val stored = requireNotNull(storage.read(key))
          val unreadable =
            stored.replaceFirst(
              "\"componentId\":\"m3/column\"",
              "\"componentId\":\"m3/column\",\"properties\":{\"gap\":{\"type\":\"number\",\"value\":1}}",
            )
          assertTrue(unreadable != stored, "the fixture's root is no longer an m3/column")
          storage.write(key, unreadable)
          val reopened =
            UiBuilderProtocolHttpClient(
              actorId = "tester",
              endpoint = "local",
              transport =
                LocalUiBuilderHttpTransport(
                  LocalUiBuilderService(
                    store = LocalDesignStore(storage),
                    catalogs = { listOf(catalog) },
                    clock = { 1_700_000_000_000 },
                  ),
                ),
              requestIds = MonotonicUiBuilderRequestIds("reopen"),
            )

          val result = reopened.execute(OpenDesignRequestV1(LocalDesignFixtures.DESIGN_ID))

          val error = assertIs<UiBuilderHttpResult.ServiceError>(result).error
          assertEquals(ServiceErrorCodeV1.INTERNAL, error.code)
          assertTrue("cannot be read" in error.message, error.message)
        }

        test("creating a design that already exists is refused rather than overwriting it") {
          seed()

          val second = service.create(LocalDesignFixtures.document())

          assertIs<ErrorResponseV1>(second)
          Unit
        }

        test("an edit commits, is stored, and the next snapshot shows it") {
          seed()

          val applied =
            client.execute(
              ApplyOperationRequestV1(
                EditorSubmission.Batch(
                    LocalDesignFixtures.insert("text-1", baseRevision = 0).command,
                  )
                  .toProtocolSubmission(
                    actorId = "tester",
                    clientId = "test-client",
                    authoritativeRevision = 0,
                  ),
              ),
            )

          val response = assertIs<UiBuilderHttpResult.Response>(applied)
          val outcome = assertIs<OperationOutcomeResponseV1>(response.response).outcome
          val accepted = assertIs<AcceptedOutcomeV1>(outcome)
          assertEquals(1, accepted.committedRevision)
          assertEquals(1, accepted.sequence)
          assertTrue(accepted.documentHash.isNotEmpty())
          assertEquals(LocalPersistence.Stored, service.lastPersistence)

          val reopened = client.execute(OpenDesignRequestV1(LocalDesignFixtures.DESIGN_ID))
          val snapshot =
            assertIs<SnapshotResponseV1>(assertIs<UiBuilderHttpResult.Response>(reopened).response)
          assertTrue("text-1" in snapshot.snapshot.state.document.nodes)
          // Not just in memory: a page that reloads reads this and replays it.
          assertTrue(store.read(LocalDesignFixtures.DESIGN_ID)!!.log.isNotEmpty())
        }

        test(
          "a rename keeps the id, survives edits and a reload, and refuses what the server refuses",
        ) {
          seed()
          val id = LocalDesignFixtures.DESIGN_ID

          assertNull(service.rename(id, "  Order summary  "))
          assertEquals("Order summary", store.read(id)!!.seed.title)
          assertEquals("Order summary", store.list().single { it.designId == id }.title)

          // An edit after the rename neither reverts nor drops it.
          client.execute(
            ApplyOperationRequestV1(
              EditorSubmission.Batch(LocalDesignFixtures.insert("text-1", baseRevision = 0).command)
                .toProtocolSubmission(
                  actorId = "tester",
                  clientId = "test-client",
                  authoritativeRevision = 0,
                ),
            ),
          )
          val reloaded =
            LocalUiBuilderService(store = store, catalogs = { listOf(catalog) }, clock = { 1 })
          val snapshot =
            assertIs<SnapshotResponseV1>(reloaded.execute(OpenDesignRequestV1(id))).snapshot
          assertEquals("Order summary", snapshot.state.document.title)
          assertEquals(id, snapshot.state.document.id)
          assertTrue("text-1" in snapshot.state.document.nodes)

          assertEquals("design title is blank", service.rename(id, "   "))
          assertTrue(service.rename(id, "x".repeat(201))!!.contains("exceeds 200"))
          assertTrue(service.rename("nothing-here", "Mine")!!.contains("no design called"))
          assertEquals("Order summary", store.read(id)!!.seed.title)
        }

        test("the catalog list is what the editor gets, and its absence is named") {
          val listed = client.execute(ListCatalogsRequestV1)
          assertIs<CatalogsResponseV1>(assertIs<UiBuilderHttpResult.Response>(listed).response)

          catalogsAvailable = false
          val refused = client.execute(ListCatalogsRequestV1)

          val error = assertIs<UiBuilderHttpResult.ServiceError>(refused)
          assertEquals(ServiceErrorCodeV1.CATALOG_UNAVAILABLE, error.error.code)
        }
      }
  }

/** The two components the fixture design uses, and nothing else. */
private val catalog =
  CatalogCapabilityV1.Builder(
      "compose-ui-builder-catalog/v1",
      CatalogBenchmarkV1.Builder(
          "test",
          "test",
          LocalDesignFixtures.CATALOG_SYSTEM_ID,
          "test",
          "test",
        )
        .build(),
      listOf(
        ComponentCapabilityV1.Builder(
            "m3/column",
            "Column",
            "container",
            WasmCapabilityV1.Builder(JsonPrimitive(true), WasmAdapterStatusV1.SUPPORTED).build(),
          )
          .also {
            it.slots =
              listOf(
                SlotCapabilityV1.Builder("content", SlotCardinalityV1.Builder().build(), true)
                  .build(),
              )
          }
          .build(),
        ComponentCapabilityV1.Builder(
            "m3/text",
            "Text",
            "leaf",
            WasmCapabilityV1.Builder(JsonPrimitive(true), WasmAdapterStatusV1.SUPPORTED).build(),
          )
          .build(),
      ),
    )
    .build()
