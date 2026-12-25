package ee.schimke.composeai.uibuilder.local

import de.infix.testBalloon.framework.core.TestConfig
import de.infix.testBalloon.framework.core.testScope
import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.protocol.CatalogBenchmarkV1
import ee.schimke.composeai.uibuilder.protocol.CatalogCapabilityV1
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The one thing an offline session can't derive: the catalog that gives a design's ids and values
 * meaning. Without a remembered copy, an offline reload has a document it can't draw.
 */
val CachingLocalCatalogSourceTest by
  testSuite(testConfig = TestConfig.testScope(isEnabled = false)) {
    testFixture {
      object {
        val storage = InMemoryLocalDesignStorage()

        var online = true

        val source =
          CachingLocalCatalogSource(
            storage,
            { if (online) listOf(catalog) else throw IllegalStateException("no network") },
          )
      }
    } asContextForEach
      {
        test("the network answer is preferred and remembered, and serves the next offline open") {
          assertEquals(listOf(catalog), source.catalogs())
          assertFalse(source.servedFromStorage)

          online = false

          assertEquals(listOf(catalog), source.catalogs())
          assertTrue(source.servedFromStorage)
        }

        test("a browser that never saw a catalog says so rather than pretending") {
          online = false

          val failure = assertFailsWith<LocalDesignStorageException> { source.catalogs() }

          assertTrue(failure.message!!.contains("no stored catalog"))
        }

        test("an answer already stored from the same bytes is not encoded and written again") {
          val writes = mutableListOf<String>()
          val counting =
            object : LocalDesignStorage by storage {
              override fun write(key: String, value: String) {
                writes += key
                storage.write(key, value)
              }
            }
          var print: String? = "answer-1"
          val fingerprinted = CachingLocalCatalogSource(counting, { listOf(catalog) }) { print }

          fingerprinted.catalogs()
          assertEquals(listOf(CachingLocalCatalogSource.CATALOG_KEY), writes)

          writes.clear()
          fingerprinted.catalogs()
          assertEquals(emptyList(), writes, "an unchanged answer is not rewritten")

          print = "answer-2"
          fingerprinted.catalogs()
          assertEquals(listOf(CachingLocalCatalogSource.CATALOG_KEY), writes)

          // An answer with no fingerprint (the POST fallback) is written without one, so a later
          // answer cannot match a fingerprint the stored list no longer carries.
          writes.clear()
          print = null
          fingerprinted.catalogs()
          assertEquals(listOf(CachingLocalCatalogSource.CATALOG_KEY), writes)
          writes.clear()
          print = "answer-2"
          fingerprinted.catalogs()
          assertEquals(listOf(CachingLocalCatalogSource.CATALOG_KEY), writes)

          online = false
          assertEquals(
            listOf(catalog),
            source.catalogs(),
            "a fingerprinted entry still serves offline",
          )
        }

        test("the fingerprint is stored in the same write as the list it describes") {
          // A refused write leaves the old entry whole, fingerprint included, so the next launch
          // retries rather than skipping a list that was never stored.
          val refusing =
            object : LocalDesignStorage by storage {
              var refuse = false

              override fun write(key: String, value: String) {
                if (refuse) throw LocalDesignStorageException("quota")
                storage.write(key, value)
              }
            }
          var print = "answer-1"
          val fingerprinted = CachingLocalCatalogSource(refusing, { listOf(catalog) }) { print }
          fingerprinted.catalogs()
          val before = storage.read(CachingLocalCatalogSource.CATALOG_KEY)

          refusing.refuse = true
          print = "answer-2"
          fingerprinted.catalogs()

          assertEquals(before, storage.read(CachingLocalCatalogSource.CATALOG_KEY))
          assertTrue(
            before!!.startsWith("${CachingLocalCatalogSource.FINGERPRINT_PREFIX}answer-1\n"),
          )
        }

        test("an entry stored as plain JSON by an earlier build still serves offline") {
          CachingLocalCatalogSource(storage, { listOf(catalog) }).catalogs()
          assertTrue(storage.read(CachingLocalCatalogSource.CATALOG_KEY)!!.startsWith("["))

          online = false
          assertEquals(listOf(catalog), source.catalogs())
        }
      }
  }

private val catalog =
  CatalogCapabilityV1.Builder(
      "compose-ui-builder-catalog/v1",
      CatalogBenchmarkV1.Builder("test", "test", "m3-catalog", "test", "test").build(),
      emptyList(),
    )
    .build()
